package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import com.libseat.common.*;
import com.libseat.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.*;
import com.libseat.analytics.online.OnlineAnalytics.Period;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.*;
import javax.sql.DataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.*;

/** Trusted internal entrypoint: authorization before and after each short read snapshot. */
public final class OnlineAnalyticsService {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private static final String SQL=sql();
    private final DataSource source;
    private final PlatformTransactionManager manager;
    private final Clock clock;
    private final Consumer<UUID> authorize;
    private final MeterRegistry meters;
    private final int threshold;
    private final OnlineAnalyticsDiagnostics diagnostics;
    private final Semaphore admission=new Semaphore(5);
    private final ObjectMapper json=new ObjectMapper();
    record Fact(UUID library,LocalDate day,Counts counts) {}
    record HourFact(LocalDate day,int hour,long seconds) {}
    record UserKey(LocalDate from,LocalDate to,UUID library,LocalDate day,LocalDate bucket) {}
    record DatedIssue(LocalDate day,Issue issue) {}
    record Snapshot(Instant asOf,List<Library> libraries,Set<UUID> eligible,List<Fact> facts,List<HourFact> hours,List<DatedIssue> warnings,Map<UserKey,Long> users) {}
    public OnlineAnalyticsService(DataSource source,PlatformTransactionManager manager,Clock clock,
        Consumer<UUID> authorize,MeterRegistry meters,int threshold) {
        this(source,manager,clock,authorize,meters,threshold,new OnlineAnalyticsDiagnostics(meters,failure->{}));
    }
    OnlineAnalyticsService(DataSource source,PlatformTransactionManager manager,Clock clock,
        Consumer<UUID> authorize,MeterRegistry meters,int threshold,OnlineAnalyticsDiagnostics diagnostics) {
        this.diagnostics=diagnostics;
        if(threshold<1) throw new IllegalArgumentException("analytics.small-sample-threshold must be positive");
        this.source=source; this.manager=manager; this.clock=clock; this.authorize=authorize; this.meters=meters; this.threshold=threshold;
        DataSource raw=source instanceof OnlineAnalyticsDataSource observed?observed.getTargetDataSource():source;
        if(raw instanceof com.zaxxer.hikari.HikariDataSource pool && pool.getMetricRegistry()==null) pool.setMetricRegistry(meters);
        meters.gauge("libseat.analytics.inflight",admission,s->5-s.availablePermits());
    }
    private static String sql() {
        try { return new ClassPathResource("analytics/online.sql").getContentAsString(StandardCharsets.UTF_8); }
        catch(java.io.IOException e) { throw new ExceptionInInitializerError(e); }
    }
    public boolean probe(UUID owner) { return read(owner,"probe",jdbc -> Boolean.TRUE.equals(jdbc.queryForObject("select true",Boolean.class))); }
    public Filters filters(UUID owner) {
        return read(owner,"filters",jdbc -> new Filters(libraries(jdbc),jdbc.query(
            "select distinct library_id,floor,area::text from seats order by library_id,floor,area::text",
            (r,n)->new Location(r.getObject(1,UUID.class),r.getInt(2),r.getString(3)))));
    }
    public Dashboard dashboard(UUID owner,Query query,boolean includeHours) {
        return read(owner,"dashboard",jdbc -> {
            Snapshot s=load(jdbc,query,null,includeHours);
            return new Dashboard(metadata(s),filter(s,query),period(s,query,null),includeHours?hours(s,query):List.of());
        });
    }
    public WaitlistProcess waitlistProcess(UUID owner,Query q) {
        return read(owner,"waitlistProcess",jdbc -> process(jdbc,q,recordSnapshot(jdbc,q)));
    }
    private WaitlistProcess process(JdbcTemplate jdbc,Query q,Snapshot s) {
            var asOf=s.asOf();
            var args=new HashMap<String,Object>(); args.put("from",q.dateFrom()); args.put("to",q.dateTo()); args.put("library",q.libraryId());
            args.put("floor",q.floor()); args.put("area",q.area()); args.put("asOf",asOf.atOffset(ZoneOffset.UTC));
            var tree=json.readTree(new NamedParameterJdbcTemplate(jdbc).queryForObject(processSql(),args,String.class));
            Instant start=tree.path("startedAt").isNull()?null:OffsetDateTime.parse(tree.path("startedAt").asString()).toInstant();
            long complete=n(tree,"complete"),incomplete=n(tree,"incomplete"); var reasons=new ArrayList<String>();
            if(start==null || q.dateFrom().atStartOfDay(ZONE).toInstant().isBefore(start)) reasons.add("BEFORE_COLLECTION");
            if(incomplete>0) reasons.add("INCOMPLETE_PROCESS"); if(complete==0) reasons.add("NO_COMPLETE_SAMPLES");
            var distribution=new ArrayList<ReasonCount>();
            if(complete>0) for(var reason:com.libseat.entity.WaitlistTerminalReason.values()) distribution.add(new ReasonCount(reason.name(),tree.path("reasons").has(reason.name())?n(tree.path("reasons"),reason.name()):0));
            long numerator=n(tree,"convertedNotified"),denominator=n(tree,"terminalNotified");
            return new WaitlistProcess(metadata(s),filter(s,q),q.dateFrom(),q.dateTo(),status(q.dateTo(),asOf),
                new ProcessCoverage(start,complete,incomplete,reasons.isEmpty()?"SUFFICIENT":"INSUFFICIENT",List.copyOf(reasons)),List.copyOf(distribution),
                new NotifiedConversion(numerator,denominator,divide(numerator,denominator),new ConversionSources(n(tree,"confirm"),n(tree,"match"))),n(tree,"pendingNotified"),
                new WaitingDuration(decimal(tree,"terminationMinutes"),n(tree,"terminalSamples")),new WaitingDuration(decimal(tree,"conversionMinutes"),n(tree,"conversionSamples")));
    }
    private static String processSql() {
        try { return new ClassPathResource("analytics/waitlist-process.sql").getContentAsString(StandardCharsets.UTF_8); }
        catch(java.io.IOException e) { throw new IllegalStateException(e); }
    }
    private java.math.BigDecimal decimal(JsonNode tree,String key) { return tree.path(key).isNull()?null:tree.path(key).decimalValue().setScale(8,java.math.RoundingMode.HALF_UP); }
    public Comparison compare(UUID owner,Query current,LocalDate previousFrom,LocalDate previousTo,
                              Metric metric,Group group,Direction direction) {
        return compare(owner,current,previousFrom,previousTo,metric,group,direction,false);
    }
    public Comparison compare(UUID owner,Query current,LocalDate previousFrom,LocalDate previousTo,Metric metric,Group group,Direction direction,boolean excludeSmallSamples) {
        return read(owner,"compare",jdbc -> {
            validate(current,clock.instant());
            if((previousFrom==null)!=(previousTo==null)) throw invalid("ANALYTICS_INVALID_QUERY");
            long days=ChronoUnit.DAYS.between(current.dateFrom(),current.dateTo())+1;
            Query previous=new Query(previousFrom==null?current.dateFrom().minusDays(days):previousFrom,
                previousTo==null?current.dateFrom().minusDays(1):previousTo,current.libraryId(),current.floor(),current.area(),current.granularity());
            if(ChronoUnit.DAYS.between(previous.dateFrom(),previous.dateTo())+1!=days) throw invalid("ANALYTICS_INVALID_QUERY");
            var s=load(jdbc,current,previous,false);
            return comparison(s,current,previous,metric==null?Metric.ROOT_RESERVATIONS:metric,
                group==null?Group.TOTAL:group,direction==null?Direction.DESC:direction,excludeSmallSamples);
        });
    }
    public Comparison report(UUID owner,LocalDate monday,UUID library,Integer floor,String area) {
        if(monday==null || monday.getDayOfWeek()!=DayOfWeek.MONDAY || !monday.plusDays(6).isBefore(LocalDate.now(clock.withZone(ZONE))))
            throw invalid("ANALYTICS_INVALID_QUERY");
        return compare(owner,new Query(monday,monday.plusDays(6),library,floor,area),monday.minusDays(7),monday.minusDays(1),Metric.ROOT_RESERVATIONS,Group.TOTAL,Direction.DESC);
    }
    public TrendAnalysis.Result trends(UUID owner,Query q,Metric metric) {
        return read(owner,"trends",jdbc->{var s=load(jdbc,q,null,false);return TrendAnalysis.compute(metadata(s),filter(s,q),period(s,q,null),metric==null?Metric.ROOT_RESERVATIONS:metric,threshold);});
    }
    public Map<String,Object> reportV2(UUID owner,LocalDate monday,UUID library,Integer floor,String area) {
        if(monday==null || monday.getDayOfWeek()!=DayOfWeek.MONDAY || !monday.plusDays(6).isBefore(LocalDate.now(clock.withZone(ZONE))))throw invalid("ANALYTICS_INVALID_QUERY");
        return read(owner,"reportV2",jdbc->{
            var q=new Query(monday,monday.plusDays(6),library,floor,area);var previous=new Query(monday.minusDays(7),monday.minusDays(1),library,floor,area);
            var s=load(jdbc,q,previous,false);var result=comparison(s,q,previous,Metric.ROOT_RESERVATIONS,Group.TOTAL,Direction.DESC,false);
            @SuppressWarnings("unchecked") var out=new LinkedHashMap<String,Object>(json.convertValue(result,Map.class));
            // All evidence below reads the same established snapshot and fixed cutoff.
            var meta=result.metadata();var currentProcess=process(jdbc,q,s);var previousProcess=process(jdbc,previous,s);
            var currentTrends=new ArrayList<TrendAnalysis.Result>();var previousTrends=new ArrayList<TrendAnalysis.Result>();
            for(var metric:Metric.values()){
                currentTrends.add(TrendAnalysis.compute(meta,result.filter(),result.current(),metric,threshold));
                previousTrends.add(TrendAnalysis.compute(meta,result.filter(),result.previous(),metric,threshold));
            }
            out.put("smallSampleThreshold",threshold);out.put("currentWaitlist",currentProcess);out.put("previousWaitlist",previousProcess);out.put("currentTrends",currentTrends);out.put("previousTrends",previousTrends);
            var completed=new Metadata(meta.contractVersion(),meta.metricVersion(),meta.source(),meta.timezone(),meta.asOf(),clock.instant());
            out.put("metadata",completed);out.put("queriedAt",completed.queriedAt().toString());return out;
        });
    }
    public Comparison query(UUID owner,Query query,Metric metric,Group group,Direction direction) {
        return query(owner,query,metric,group,direction,false);
    }
    public Comparison query(UUID owner,Query query,Metric metric,Group group,Direction direction,boolean excludeSmallSamples) {
        return read(owner,"query",jdbc -> comparison(load(jdbc,query,null,false),query,null,
            metric==null?Metric.ROOT_RESERVATIONS:metric,group==null?Group.TOTAL:group,direction==null?Direction.DESC:direction,excludeSmallSamples));
    }
    public Records reservationRecords(UUID owner,Query q,ReservationCohort cohort,int page,int size) {
        return read(owner,"reservationRecords",jdbc->{var s=recordSnapshot(jdbc,q);var values=OnlineRecords.reservations(jdbc,q,cohort,page,size);
            return new Records(metadata(s),filter(s,q),q.dateFrom(),q.dateTo(),values.total(),page,size,values.items());});
    }
    public Records waitlistRecords(UUID owner,Query q,WaitlistCohort cohort,String state,String reason,String conversion,int page,int size) {
        return read(owner,"waitlistRecords",jdbc->{var s=recordSnapshot(jdbc,q);var values=OnlineRecords.waitlists(jdbc,q,s.asOf(),cohort,state,reason,conversion,page,size);
            return new Records(metadata(s),filter(s,q),q.dateFrom(),q.dateTo(),values.total(),page,size,values.items());});
    }
    public Events waitlistEvents(UUID owner,UUID id,int page,int size) {
        return read(owner,"waitlistEvents",jdbc->{jdbc.queryForObject("select count(*) from waitlists where waitlist_id=?",Long.class,id);
            var asOf=clock.instant().truncatedTo(ChronoUnit.MICROS);var values=OnlineRecords.events(jdbc,id,asOf,page,size);
            var s=new Snapshot(asOf,List.of(),Set.of(),List.of(),List.of(),List.of(),Map.of());
            return new Events(metadata(s),id,values.complete(),values.total(),page,size,values.items());});
    }
    private Snapshot recordSnapshot(JdbcTemplate jdbc,Query q) {
        var libraries=libraries(jdbc);var asOf=clock.instant().truncatedTo(ChronoUnit.MICROS);validate(q,asOf);
        if(q.libraryId()!=null && libraries.stream().noneMatch(l->l.id().equals(q.libraryId())))throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        return new Snapshot(asOf,libraries,Set.of(),List.of(),List.of(),List.of(),Map.of());
    }
    private <T> T read(UUID owner,String operation,Function<JdbcTemplate,T> action) {
        authorize.accept(owner);
        long started=System.nanoTime();
        try(var observation=diagnostics.begin(operation)) {
            if(!admission.tryAcquire()) {
                observation.failedStage=OnlineAnalyticsDiagnostics.Stage.ADMISSION;observation.failure("ANALYTICS_BUSY",null);
                recordRequest(operation,"busy","ANALYTICS_BUSY",started);throw failure("ANALYTICS_BUSY");
            }
            String outcome="failed",reason="NONE";
            try {
                var tx=new TransactionTemplate(manager); tx.setReadOnly(true);
                tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ); tx.setTimeout(5);
                // Never accidentally reuse a caller's writable/default-isolation transaction.
                tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                T value=tx.execute(status -> {
                    var jdbc=new JdbcTemplate(source); jdbc.setQueryTimeout(5);
                    jdbc.execute("SET LOCAL statement_timeout = '5s'");
                    jdbc.execute("SET LOCAL jit=off");
                    jdbc.execute("SET LOCAL plan_cache_mode=force_custom_plan");
                    jdbc.execute("SET LOCAL work_mem='32MB'");
                    jdbc.execute("SET LOCAL recursive_worktable_factor=1");
                    return action.apply(jdbc);
                });
                authorize.accept(owner); outcome="success"; return value;
            } catch(BusinessException e) { outcome="rejected";reason=e.getReason()==null?e.getErrorCode().name():e.getReason();observation.failure(reason,e);throw e; }
            catch(RuntimeException e) {
                reason=OnlineAnalyticsDiagnostics.reason(e,observation);
                outcome=switch(reason){case "ANALYTICS_TIMEOUT"->"timeout";case "ANALYTICS_BUSY"->"busy";default->"unavailable";};
                observation.failure(reason,e);
                var error=failure(reason); error.initCause(e); throw error;
            } finally {
                admission.release();recordRequest(operation,outcome,reason,started);
            }
        }
    }
    private void recordRequest(String operation,String outcome,String reason,long started) {
        String[] tags={"operation",operation,"outcome",outcome,"reason",reason};
        meters.counter("libseat.analytics.requests",tags).increment();
        meters.timer("libseat.analytics.duration",tags).record(System.nanoTime()-started,java.util.concurrent.TimeUnit.NANOSECONDS);
    }
    private Snapshot load(JdbcTemplate jdbc,Query q,Query previous,boolean hours) {
        // This first read establishes the repeatable-read snapshot, then the server clock fixes its cutoff.
        var libraries=libraries(jdbc); Instant asOf=clock.instant().truncatedTo(ChronoUnit.MICROS);
        validate(q,asOf); if(previous!=null) validate(previous,asOf);
        if(q.libraryId()!=null && libraries.stream().noneMatch(l -> l.id().equals(q.libraryId())))
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,Messages.message("error.A0410"),"LIBRARY_NOT_FOUND",Map.of());
        var args=new HashMap<String,Object>(); args.put("from",q.dateFrom()); args.put("to",q.dateTo());
        args.put("previousFrom",previous==null?null:previous.dateFrom()); args.put("previousTo",previous==null?null:previous.dateTo());
        args.put("library",q.libraryId()); args.put("floor",q.floor()); args.put("area",q.area());
        args.put("grain",q.granularity().name().toLowerCase(Locale.ROOT)); args.put("hours",hours); args.put("asOf",asOf.atOffset(ZoneOffset.UTC));
        var tree=json.readTree(new NamedParameterJdbcTemplate(jdbc).queryForObject(SQL,args,String.class));
        var warnings=new ArrayList<DatedIssue>(); var errors=new TreeMap<String,Long>();
        for(var i:tree.path("issues")) {
            String code=i.path("code").asString(); long count=i.path("count").asLong();
            if(i.path("severity").asString().equals("ERROR")) errors.merge(code,count,Long::sum); else warnings.add(new DatedIssue(LocalDate.parse(i.path("date").asString()),new Issue(code,count)));
        }
        if(!errors.isEmpty()) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("error.C0002"),"ANALYTICS_DATA_INVALID",Map.of("issues",errors));
        Set<UUID> eligible=new HashSet<>();
        if(q.floor()==null && q.area()==null) libraries.forEach(l->eligible.add(l.id()));
        else eligible.addAll(new NamedParameterJdbcTemplate(jdbc).query("select distinct library_id from seats where (:floor::integer is null or floor=:floor::integer) and (:area::text is null or area::text=:area)",args,(r,n)->r.getObject(1,UUID.class)));
        var facts=new ArrayList<Fact>(); var hourFacts=new ArrayList<HourFact>();
        for(var row:tree.path("daily")) facts.add(new Fact(UUID.fromString(row.path("library_id").asString()),LocalDate.parse(row.path("date").asString()),
            new Counts(n(row,"roots"),n(row,"checked"),n(row,"no_show"),n(row,"active"),n(row,"cancelled"),n(row,"seconds"),n(row,"converted"),n(row,"expired"),n(row,"pending"))));
        for(var row:tree.path("hours")) hourFacts.add(new HourFact(LocalDate.parse(row.path("date").asString()),row.path("slot").asInt(),n(row,"seconds")));
        var users=new HashMap<UserKey,Long>();
        for(var row:tree.path("userCounts")) users.put(new UserKey(LocalDate.parse(row.path("from_day").asString()),LocalDate.parse(row.path("to_day").asString()),
            row.path("library_id").isNull()?null:UUID.fromString(row.path("library_id").asString()),row.path("date").isNull()?null:LocalDate.parse(row.path("date").asString()),row.path("bucket_date").isNull()?null:LocalDate.parse(row.path("bucket_date").asString())),n(row,"users"));
        return new Snapshot(asOf,libraries,Set.copyOf(eligible),List.copyOf(facts),List.copyOf(hourFacts),List.copyOf(warnings),Map.copyOf(users));
    }
    private long n(JsonNode node,String field) {
        try { return safe(node.path(field).bigIntegerValue().longValueExact()); }
        catch(ArithmeticException e) { throw failure("ANALYTICS_NUMERIC_OVERFLOW"); }
    }
    private List<Library> libraries(JdbcTemplate jdbc) {
        return jdbc.query("select library_id,name from libraries order by name,library_id",(r,n)->new Library(r.getObject(1,UUID.class),r.getString(2)));
    }
    private Metadata metadata(Snapshot s) { return new Metadata("online-v1","2.0","BUSINESS_DB",ZONE.getId(),s.asOf(),clock.instant()); }
    private Filter filter(Snapshot s,Query q) { return new Filter(q.libraryId(),q.libraryId()==null?null:s.libraries().stream().filter(l->l.id().equals(q.libraryId())).findFirst().orElseThrow().name(),q.floor(),q.area()); }
    private static PeriodStatus status(LocalDate to,Instant asOf) { return to.equals(asOf.atZone(ZONE).toLocalDate())?PeriodStatus.IN_PROGRESS:PeriodStatus.COMPLETE; }
    private static DataStatus data(Counts c) { return c.roots()+c.converted()+c.expired()+c.pending()==0?DataStatus.EMPTY:DataStatus.HAS_RECORDS; }
    private Period period(Snapshot s,Query q,UUID library) {
        Map<LocalDate,Counts> days=new HashMap<>();
        for(var f:s.facts()) if(!f.day().isBefore(q.dateFrom()) && !f.day().isAfter(q.dateTo()) && (library==null || f.library().equals(library)))
            days.merge(f.day(),f.counts(),Counts::plus);
        var daily=new ArrayList<Day>(); Counts total=Counts.zero();
        for(var day=q.dateFrom();!day.isAfter(q.dateTo());day=day.plusDays(1)) {
            var c=days.getOrDefault(day,Counts.zero()); total=total.plus(c);
            daily.add(new Day(day,status(day,s.asOf()),data(c),c.metrics(users(s,q,library,day))));
        }
        var issues=new TreeMap<String,Long>();
        for(var warning:s.warnings()) if(!warning.day().isBefore(q.dateFrom()) && !warning.day().isAfter(q.dateTo())) issues.merge(warning.issue().code(),warning.issue().count(),Long::sum);
        var quality=new Quality(issues.isEmpty()?"PASS":"WARN",issues.entrySet().stream().map(e->new Issue(e.getKey(),e.getValue())).toList());
        var buckets=new ArrayList<Bucket>();
        for(var start=q.dateFrom();!start.isAfter(q.dateTo());) {
            var boundary=bucketStart(start,q.granularity());
            var end=switch(q.granularity()){case DAY->boundary;case WEEK->boundary.plusDays(6);case MONTH->boundary.plusMonths(1).minusDays(1);};
            if(end.isAfter(q.dateTo()))end=q.dateTo();
            Counts counts=Counts.zero();for(var d=start;!d.isAfter(end);d=d.plusDays(1))counts=counts.plus(days.getOrDefault(d,Counts.zero()));
            var bucketDay=boundary;
            long distinct=s.users().getOrDefault(new UserKey(q.dateFrom(),q.dateTo(),library,null,bucketDay),0L);
            buckets.add(new Bucket(start,end,status(end,s.asOf()),data(counts),counts.metrics(distinct))); start=end.plusDays(1);
        }
        return new Period(q.dateFrom(),q.dateTo(),status(q.dateTo(),s.asOf()),data(total),quality,total.metrics(users(s,q,library,null)),daily,q.granularity(),buckets);
    }
    private static LocalDate bucketStart(LocalDate date,Granularity grain) {
        return switch(grain){case DAY->date;case WEEK->date.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));case MONTH->date.withDayOfMonth(1);};
    }
    private long users(Snapshot s,Query q,UUID library,LocalDate day) {
        return s.users().getOrDefault(new UserKey(q.dateFrom(),q.dateTo(),library,day,null),0L);
    }
    private Metrics summary(Snapshot s,Query q,UUID library) {
        Counts total=Counts.zero();
        for(var fact:s.facts())if(!fact.day().isBefore(q.dateFrom()) && !fact.day().isAfter(q.dateTo()) && fact.library().equals(library))total=total.plus(fact.counts());
        return total.metrics(users(s,q,library,null));
    }
    private List<Hour> hours(Snapshot s,Query q) {
        Map<LocalDate,long[]> values=new HashMap<>();
        for(var h:s.hours()) { var slots=values.computeIfAbsent(h.day(),d->new long[24]); slots[h.hour()]=safe(slots[h.hour()]+h.seconds()); }
        var out=new ArrayList<Hour>();
        for(var day=q.dateFrom();!day.isAfter(q.dateTo());day=day.plusDays(1)) for(int h=0;h<24;h++) out.add(new Hour(day,h,values.getOrDefault(day,new long[24])[h]));
        return out;
    }
    private Comparison comparison(Snapshot s,Query q,Query previous,Metric metric,Group group,Direction direction,boolean excludeSmallSamples) {
        var current=period(s,q,null); var old=previous==null?null:period(s,previous,null);
        boolean comparable=current.periodStatus()==PeriodStatus.COMPLETE && (old==null || old.periodStatus()==PeriodStatus.COMPLETE);
        var changes=new EnumMap<Metric,Change>(Metric.class);
        for(var m:Metric.values()) changes.put(m,comparable && old!=null?change(current.summary(),old.summary(),m):null);
        var ranking=new ArrayList<RankingItem>(); int excluded=0,total=0;
        if(group==Group.LIBRARY && (previous==null || comparable)) {
            for(var l:s.libraries()) if((q.libraryId()==null || l.id().equals(q.libraryId())) && s.eligible().contains(l.id())) {
                total++; var a=summary(s,q,l.id()); var b=previous==null?null:summary(s,previous,l.id());
                if(a.value(metric)==null) {excluded++; continue;}
                Long denominator=a.denominator(metric);
                if(excludeSmallSamples && denominator!=null && denominator>0 && denominator<threshold){excluded++;continue;}
                ranking.add(new RankingItem(0,l.id(),l.name(),a.value(metric),a.numerator(metric),denominator,
                    denominator!=null && denominator>0 && denominator<threshold,b==null?null:b.value(metric),b==null?null:change(a,b,metric)));
            }
            Comparator<RankingItem> cmp=Comparator.comparing(RankingItem::value);
            if(direction==Direction.DESC) cmp=cmp.reversed();
            ranking.sort(cmp.thenComparing(RankingItem::libraryName).thenComparing(r->r.libraryId().toString()));
            int rank=0;
            for(int i=0;i<ranking.size();i++) {
                var r=ranking.get(i); if(i==0 || r.value().compareTo(ranking.get(i-1).value())!=0) rank=i+1;
                ranking.set(i,new RankingItem(rank,r.libraryId(),r.libraryName(),r.value(),r.numerator(),r.denominator(),r.smallSample(),r.previousValue(),r.change()));
            }
        }
        return new Comparison(metadata(s),filter(s,q),current,old,comparable,comparable?null:"PERIOD_IN_PROGRESS",changes,ranking.stream().limit(10).toList(),excluded,total);
    }
    static void validate(Query q,Instant asOf) {
        if(q==null || q.dateFrom()==null || q.dateTo()==null || q.dateTo().isBefore(q.dateFrom()) || ChronoUnit.DAYS.between(q.dateFrom(),q.dateTo())>=366
            || (q.floor()!=null && (q.floor()<Short.MIN_VALUE || q.floor()>Short.MAX_VALUE)) || (q.area()!=null && !Set.of("QUIET","DISCUSSION","COMPUTER").contains(q.area()))) throw invalid("ANALYTICS_INVALID_QUERY");
        if(q.dateTo().isAfter(asOf.atZone(ZONE).toLocalDate())) throw invalid("FUTURE_BUSINESS_DATE");
    }
    private static BusinessException invalid(String reason) { return new BusinessException(ErrorCode.PARAM_INVALID,Messages.message("error.A0400"),reason,Map.of()); }
}
