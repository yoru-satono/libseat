package com.libseat.ai.analytics;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import com.libseat.service.AnalyticsService;
import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Bounded facts only. Every compound answer uses one snapshot of the startup-selected source. */
@Service @RequiredArgsConstructor
public class AiAnalyticsTools {
    public enum Metric {
        ROOT_RESERVATIONS("rootReservationCount",null,null), CHECKIN_RATE("checkinRate","checkinNumerator","checkinDenominator"),
        NO_SHOW_RATE("noShowRate","noShowNumerator","noShowDenominator"), USAGE_MINUTES("usageMinutes",null,null),
        WAITLIST_CONVERSION_RATE("waitlistConversionRate","waitlistNumerator","waitlistDenominator"),
        CHECKED_IN_USERS("checkedInUserCount",null,null), USAGE_MINUTES_PER_CHECKED_IN_USER("usageMinutesPerCheckedInUser",null,null),
        ROOT_CANCELLATION_RATE("rootCancellationRate","rootCancellationNumerator","rootCancellationDenominator");
        public final String key,numerator,denominator;
        Metric(String key,String numerator,String denominator){this.key=key;this.numerator=numerator;this.denominator=denominator;}
    }
    public static final List<Metric> WEEKLY_METRICS=List.of(Metric.ROOT_RESERVATIONS,Metric.CHECKIN_RATE,Metric.NO_SHOW_RATE,Metric.USAGE_MINUTES,Metric.WAITLIST_CONVERSION_RATE);
    public enum Group { TOTAL, LIBRARY }
    public enum Direction { ASC, DESC }
    public record Filters(String name,Integer page) {}
    public record Query(LocalDate dateFrom,LocalDate dateTo,UUID libraryId,Integer floor,String area,Metric metric,Group groupBy,Direction direction) {}
    public record Comparison(LocalDate dateFrom,LocalDate dateTo,LocalDate previousFrom,LocalDate previousTo,
            UUID libraryId,Integer floor,String area,Metric metric,Group groupBy,Direction direction) {}
    public record Publication(LocalDate dateFrom,LocalDate dateTo) {}
    private static final String[] COUNTS={"root_reservation_count","checked_root_count","no_show_root_count","active_root_count",
        "cancelled_root_count","usage_seconds","converted_waitlist_count","expired_waitlist_count","pending_waitlist_count"};
    private final AnalyticsService analytics;
    private final AiAnalyticsAccess access;
    private final Clock clock;
    private com.libseat.analytics.AnalyticsFacade facade;
    @org.springframework.beans.factory.annotation.Autowired
    public void setFacade(com.libseat.analytics.AnalyticsFacade facade){this.facade=facade;}
    public boolean online(){return facade!=null && facade.isOnline();}
    public record Status() {}
    public record TrendQuery(LocalDate dateFrom,LocalDate dateTo,UUID libraryId,Integer floor,String area,Metric metric) {}
    public Map<String,Object> trends(UUID owner,TrendQuery q){var r=range(q.dateFrom(),q.dateTo());return facade.trends(owner,onlineQuery(r,q.libraryId(),q.floor(),q.area()),onlineMetric(q.metric()));}
    public Map<String,Object> reportV2(UUID owner,LocalDate monday,UUID library,Integer floor,String area){return facade.reportV2(owner,monday,library,floor,area);}
    public record ProcessQuery(LocalDate dateFrom,LocalDate dateTo,UUID libraryId,Integer floor,String area) {}
    public Map<String,Object> waitlistProcess(UUID owner,ProcessQuery q) {
        var r=range(q.dateFrom(),q.dateTo());return facade.waitlistProcess(owner,onlineQuery(r,q.libraryId(),q.floor(),q.area()));
    }
    private void requireOfflineMetric(UUID owner,Metric metric) {
        if(metric!=null && !WEEKLY_METRICS.contains(metric)) {
            access.requireAdmin(owner); throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.text("online.only"),"ANALYTICS_ONLINE_ONLY",Map.of());
        }
    }
    public Map<String,Object> status(UUID owner,Status query){return facade.status(owner);}
    private com.libseat.analytics.online.OnlineAnalytics.Query onlineQuery(Range r,UUID library,Integer floor,String area){return new com.libseat.analytics.online.OnlineAnalytics.Query(r.from(),r.to(),library,floor,area);}
    private com.libseat.analytics.online.OnlineAnalytics.Metric onlineMetric(Metric m){return m==null?null:com.libseat.analytics.online.OnlineAnalytics.Metric.valueOf(m.name());}
    private com.libseat.analytics.online.OnlineAnalytics.Group onlineGroup(Group g){return g==null?null:com.libseat.analytics.online.OnlineAnalytics.Group.valueOf(g.name());}
    private com.libseat.analytics.online.OnlineAnalytics.Direction onlineDirection(Direction d){return d==null?null:com.libseat.analytics.online.OnlineAnalytics.Direction.valueOf(d.name());}
    private record Range(LocalDate from,LocalDate to) {}
    private record Where(String sql,List<Object> args) {}

    public Map<String,Object> filters(UUID owner,Filters q) {
        if(online())return facade.toolFilters(owner,q.name(),q.page());
        return authorized(owner,() -> analytics.readSnapshot(jdbc -> {
            int page=q.page()==null?1:q.page(); require(page>=1 && page<=1000,Messages.text("aiAnalyticsTools.message"));
            String name=q.name()==null?"":q.name().strip().toLowerCase(Locale.ROOT);
            var all=jdbc.queryForList("select library_id as id,name from dim.library order by name,library_id").stream()
                    .filter(row -> row.get("name").toString().toLowerCase(Locale.ROOT).contains(name)).toList();
            var items=all.stream().skip((page-1L)*20).limit(20).toList();
            var locations=new ArrayList<Map<String,Object>>();
            for(var item:items) locations.addAll(jdbc.queryForList("select distinct library_id as \"libraryId\",floor,area from dws.library_day where library_id=? order by floor,area",item.get("id")));
            return map("items",items,"total",all.size(),"page",page,"pageSize",20,"locations",locations);
        }));
    }
    public Map<String,Object> query(UUID owner,Query q) {
        var range=range(q.dateFrom(),q.dateTo()); validate(range,q.libraryId(),q.floor(),q.area());
        if(online())return facade.toolQuery(owner,onlineQuery(range,q.libraryId(),q.floor(),q.area()),onlineMetric(q.metric()),onlineGroup(q.groupBy()),onlineDirection(q.direction()));
        requireOfflineMetric(owner,q.metric());
        return authorized(owner,() -> analytics.readSnapshot(jdbc -> result(jdbc,range,null,q.libraryId(),q.floor(),q.area(),
                metric(q.metric()),q.groupBy()==null?Group.TOTAL:q.groupBy(),q.direction()==null?Direction.DESC:q.direction())));
    }
    public Map<String,Object> compare(UUID owner,Comparison q) {
        var current=range(q.dateFrom(),q.dateTo()); validate(current,q.libraryId(),q.floor(),q.area());
        if(online())return facade.toolCompare(owner,onlineQuery(current,q.libraryId(),q.floor(),q.area()),q.previousFrom(),q.previousTo(),onlineMetric(q.metric()),onlineGroup(q.groupBy()),onlineDirection(q.direction()));
        requireOfflineMetric(owner,q.metric());
        long days=ChronoUnit.DAYS.between(current.from(),current.to())+1;
        var previous=q.previousFrom()==null && q.previousTo()==null ? new Range(current.from().minusDays(days),current.from().minusDays(1)) : range(q.previousFrom(),q.previousTo());
        validate(previous,q.libraryId(),q.floor(),q.area());
        require(ChronoUnit.DAYS.between(previous.from(),previous.to())+1==days,Messages.text("aiAnalyticsTools.message2"));
        return authorized(owner,() -> analytics.readSnapshot(jdbc -> result(jdbc,current,previous,q.libraryId(),q.floor(),q.area(),
                metric(q.metric()),q.groupBy()==null?Group.TOTAL:q.groupBy(),q.direction()==null?Direction.DESC:q.direction())));
    }
    public Map<String,Object> publication(UUID owner,Publication q) {
        var range=range(q.dateFrom(),q.dateTo()); validate(range,null,null,null);
        return authorized(owner,() -> analytics.readSnapshot(jdbc -> map("kind","PUBLICATION","current",publication(jdbc,range))));
    }
    /** Both weeks, all metrics and publication evidence belong to the same repeatable-read snapshot. */
    public Map<String,Object> report(UUID owner, LocalDate monday, UUID library, Integer floor, String area) {
        if(online())return facade.report(owner,monday,library,floor,area);
        var today=LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
        require(monday!=null && monday.getDayOfWeek()==DayOfWeek.MONDAY && monday.plusDays(6).isBefore(today),Messages.text("aiAnalyticsTools.message3"));
        validate(new Range(monday,monday.plusDays(6)),library,floor,area);
        return authorized(owner,() -> analytics.readSnapshot(jdbc -> {
            if(library!=null && jdbc.queryForObject("select count(*) from dim.library where library_id=?",Long.class,library)==0)
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,Messages.message("aiAnalyticsTools.message4"));
            var current=period(jdbc,new Range(monday,monday.plusDays(6)),library,floor,area,Metric.ROOT_RESERVATIONS,true);
            var previous=period(jdbc,new Range(monday.minusDays(7),monday.minusDays(1)),library,floor,area,Metric.ROOT_RESERVATIONS,true);
            boolean complete="COMPLETE".equals(current.get("coverage")) && "COMPLETE".equals(previous.get("coverage"));
            var changes=new LinkedHashMap<String,Object>();
            if(complete) for(var metric:WEEKLY_METRICS) changes.put(metric.name(),change(cast(current.get("summary")),cast(previous.get("summary")),metric));
            return map("filter",map("libraryId",library,"libraryName",library==null?Messages.text("aiAnalyticsTools.message5"):jdbc.queryForObject("select name from dim.library where library_id=?",String.class,library),"floor",floor,"area",area),
                    "current",current,"previous",previous,"comparable",complete,"changes",changes,"queriedAt",clock.instant().toString());
        }));
    }
    private Map<String,Object> result(JdbcTemplate jdbc,Range current,Range previous,UUID library,Integer floor,String area,Metric metric,Group group,Direction direction) {
        if(library!=null && jdbc.queryForObject("select count(*) from dim.library where library_id=?",Long.class,library)==0)
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,Messages.message("aiAnalyticsTools.message4"));
        var a=period(jdbc,current,library,floor,area,metric); var b=previous==null?null:period(jdbc,previous,library,floor,area,metric);
        boolean complete="COMPLETE".equals(a.get("coverage")) && (b==null || "COMPLETE".equals(b.get("coverage")));
        var ranking=new ArrayList<Map<String,Object>>(); int excluded=0,total=0;
        if(group==Group.LIBRARY && complete) {
            var libraries=jdbc.queryForList("select library_id as id,name from dim.library"+(library==null?"":" where library_id=?"),library==null?new Object[]{}:new Object[]{library});
            var values=aggregate(jdbc,current,library,floor,area,"library_id");
            var old=previous==null?List.<Map<String,Object>>of():aggregate(jdbc,previous,library,floor,area,"library_id");
            Map<String,Map<String,Object>> byId=new HashMap<>(),oldById=new HashMap<>();
            values.forEach(row -> byId.put(row.get("library_id").toString(),AnalyticsService.metrics(row)));
            old.forEach(row -> oldById.put(row.get("library_id").toString(),AnalyticsService.metrics(row)));
            total=libraries.size();
            for(var l:libraries) {
                var value=byId.getOrDefault(l.get("id").toString(),AnalyticsService.metrics(Map.of()));
                var baseline=previous==null?null:oldById.getOrDefault(l.get("id").toString(),AnalyticsService.metrics(Map.of()));
                if(value.get(metric.key)==null){excluded++;continue;}
                ranking.add(map("libraryId",l.get("id"),"libraryName",l.get("name"),"value",value.get(metric.key),
                        "numerator",metric.numerator==null?null:value.get(metric.numerator),"denominator",metric.denominator==null?null:value.get(metric.denominator),
                        "previousValue",baseline==null?null:baseline.get(metric.key),"change",baseline==null?null:change(value,baseline,metric)));
            }
            Comparator<Map<String,Object>> comparator=Comparator.comparing(row -> decimal(row.get("value")));
            if(direction==Direction.DESC) comparator=comparator.reversed();
            ranking.sort(comparator.thenComparing(row -> row.get("libraryName").toString()).thenComparing(row -> row.get("libraryId").toString()));
            BigDecimal last=null; int rank=0;
            for(int i=0;i<ranking.size();i++){var value=decimal(ranking.get(i).get("value"));if(last==null || value.compareTo(last)!=0)rank=i+1;ranking.get(i).put("rank",rank);last=value;}
        }
        var summary=cast(a.get("summary")); var baseline=b==null?null:cast(b.get("summary"));
        return map("kind",previous==null?"METRICS":"COMPARISON","metric",metric.name(),"groupBy",group.name(),"direction",direction.name(),
                "filter",map("libraryId",library,"libraryName",library==null?null:jdbc.queryForObject("select name from dim.library where library_id=?",String.class,library),"floor",floor,"area",area),"current",a,"previous",b,"comparable",complete,
                "comparisonReason",complete?null:Messages.text("analytics.incompletePublication"), "change",previous!=null && complete?change(summary,baseline,metric):null,
                "ranking",ranking.stream().limit(10).toList(),"excludedLibraries",excluded,"totalLibraries",total);
    }
    private Map<String,Object> period(JdbcTemplate jdbc,Range range,UUID library,Integer floor,String area,Metric metric) {
        return period(jdbc,range,library,floor,area,metric,false);
    }
    private Map<String,Object> period(JdbcTemplate jdbc,Range range,UUID library,Integer floor,String area,Metric metric,boolean fullDaily) {
        var result=publication(jdbc,range); var rows=aggregate(jdbc,range,library,floor,area,"business_date");
        var published=new HashSet<>((List<String>)result.get("publishedDates")); var byDate=new HashMap<String,Map<String,Object>>();
        var total=new HashMap<String,Object>(); for(String c:COUNTS)total.put(c,0L);
        for(var row:rows) if(published.contains(row.get("business_date").toString())) {
            byDate.put(row.get("business_date").toString(),row);
            for(String c:COUNTS)total.put(c,((Number)total.get(c)).longValue()+((Number)row.get(c)).longValue());
        }
        var daily=new ArrayList<Map<String,Object>>();
        for(LocalDate day=range.from();!day.isAfter(range.to());day=day.plusDays(1)){
            boolean present=published.contains(day.toString());var m=AnalyticsService.metrics(byDate.getOrDefault(day.toString(),Map.of()));
            var point=map("businessDate",day.toString(),"published",present,"value",present?m.get(metric.key):null,
                    "numerator",present && metric.numerator!=null?m.get(metric.numerator):null,"denominator",present && metric.denominator!=null?m.get(metric.denominator):null);
            if(fullDaily)point.put("metrics",present?m:null);
            daily.add(point);
        }
        result.put("summary",published.isEmpty()?null:AnalyticsService.metrics(total));result.put("daily",daily); return result;
    }
    private Map<String,Object> publication(JdbcTemplate jdbc,Range range) {
        var partitions=jdbc.queryForList("select business_date as \"businessDate\",run_id as \"modelRunId\",input_run_id as \"inputRunId\",as_of as \"asOf\",quality_status as quality,generated_at as \"generatedAt\" from meta.analytics_partitions where business_date between ? and ? order by business_date",range.from(),range.to());
        var present=partitions.stream().map(p -> p.get("businessDate").toString()).toList();var missing=new ArrayList<String>();
        for(LocalDate day=range.from();!day.isAfter(range.to());day=day.plusDays(1))if(!present.contains(day.toString()))missing.add(day.toString());
        var cutoffs=partitions.stream().map(p -> ((java.sql.Timestamp)p.get("asOf")).toInstant().toString()).sorted().toList();
        return map("dateFrom",range.from().toString(),"dateTo",range.to().toString(),"publishedDates",present,"publishedDays",present.size(),
                "asOfFrom",cutoffs.isEmpty()?null:cutoffs.getFirst(),"asOfTo",cutoffs.isEmpty()?null:cutoffs.getLast(),
                "missingDates",missing,"partitions",partitions,"coverage",present.isEmpty()?"NONE":missing.isEmpty()?"COMPLETE":"PARTIAL",
                "quality",present.isEmpty()?null:partitions.stream().anyMatch(p -> "WARN".equals(p.get("quality")))?"WARN":"PASS");
    }
    private List<Map<String,Object>> aggregate(JdbcTemplate jdbc,Range range,UUID library,Integer floor,String area,String group) {
        var where=where(range,library,floor,area);var fields=new StringJoiner(",");
        for(String c:COUNTS)fields.add("coalesce(sum("+c+"),0)::bigint as "+c);
        return jdbc.queryForList("select "+group+","+fields+" from dws.library_day"+where.sql()+" group by "+group,where.args().toArray());
    }
    private Where where(Range range,UUID library,Integer floor,String area){
        var sql=new StringBuilder(" where business_date between ? and ?");var args=new ArrayList<Object>(List.of(range.from(),range.to()));
        if(library!=null){sql.append(" and library_id=?");args.add(library);}if(floor!=null){sql.append(" and floor=?");args.add(floor);}if(area!=null){sql.append(" and area=?");args.add(area);}return new Where(sql.toString(),args);
    }
    public static Map<String,Object> change(Map<String,Object> current,Map<String,Object> previous,Metric metric){
        var a=current==null?null:current.get(metric.key);var b=previous==null?null:previous.get(metric.key);
        if(a==null || b==null)return map("delta",null,"percentagePoints",null,"relativeChange",null,"reason",Messages.text("analytics.zeroDenominator"),"reasonCode","ZERO_DENOMINATOR");
        var delta=decimal(a).subtract(decimal(b));var base=decimal(b);
        var result=map("delta",delta,"percentagePoints",metric.numerator==null?null:delta.multiply(BigDecimal.valueOf(100)),
                "relativeChange",base.signum()==0?null:delta.divide(base,8,RoundingMode.HALF_UP),"reason",base.signum()==0?Messages.text("analytics.zeroBaseline"):null);
        if(base.signum()==0) result.put("reasonCode","ZERO_BASELINE");
        return result;
    }
    private Map<String,Object> authorized(UUID owner,Supplier<Map<String,Object>> work){access.requireAdmin(owner);var result=work.get();access.requireAdmin(owner);return result;}
    private Range range(LocalDate from,LocalDate to){
        if(from==null && to==null){var today=LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));return new Range(today.minusDays(7),today.minusDays(1));}
        require(from!=null && to!=null,Messages.text("aiAnalyticsTools.message6"));return new Range(from,to);
    }
    private static void validate(Range range,UUID library,Integer floor,String area){AnalyticsService.validate(range.from(),range.to(),floor,area);}
    private static Metric metric(Metric metric){return metric==null?Metric.ROOT_RESERVATIONS:metric;}
    private static BigDecimal decimal(Object value){return new BigDecimal(value.toString());}
    @SuppressWarnings("unchecked") private static Map<String,Object> cast(Object value){return (Map<String,Object>)value;}
    private static void require(boolean valid,String message){if(!valid)throw new BusinessException(ErrorCode.PARAM_INVALID,message);}
    private static Map<String,Object> map(Object... values){var result=new LinkedHashMap<String,Object>();for(int i=0;i<values.length;i+=2)result.put(values[i].toString(),values[i+1]);return result;}
    /** Keep full evidence in UI/history, but don't spend model context on hundreds of batch IDs. */
    public static Object forModel(Object value){
        var json=new tools.jackson.databind.ObjectMapper();var tree=json.valueToTree(value);
        compact(tree);return tree;
    }
    private static void compact(tools.jackson.databind.JsonNode node){
        if(node instanceof tools.jackson.databind.node.ObjectNode object){
            object.remove(List.of("daily","buckets","partitions","publishedDates"));
            if("TREND".equals(object.path("kind").asString()))object.remove("period");
            for(String key:List.of("dates","spans","samples")){
                var list=object.get(key);if(list!=null && list.isArray() && list.size()>10){object.put(key+"Total",list.size());object.put(key+"Truncated",true);var shortList=object.putArray(key);for(int i=0;i<10;i++)shortList.add(list.get(i));}
            }
            var missing=object.get("missingDates");if(missing!=null && missing.isArray() && missing.size()>31){object.put("missingDateCount",missing.size());var days=object.putArray("missingDates");for(int i=0;i<31;i++)days.add(missing.get(i));}
            object.propertyStream().forEach(e -> compact(e.getValue()));
        } else if(node.isArray())node.forEach(AiAnalyticsTools::compact);
    }
}
