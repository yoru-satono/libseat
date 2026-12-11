package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.ObjectMapper;

/** Opt-in, same-database A/B experiment. The baseline must be supplied explicitly. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_SQL_PROJECTION_BENCHMARK",matches="true")
class OnlineSqlProjectionBenchmarkTest {
    enum Profile { FULL,QUICK }
    enum Projection {
        SEGMENTS("select s.*,c.root_id,","select c.root_id,s.parent_id,"),
        SESSIONS("select r.*,coalesce(d.usage_ranges,","select r.reservation_id,r.user_id,r.library_id,r.date,r.status,r.checkin_at,coalesce(d.usage_ranges,"),
        QUALITY_PARENT("where row(s.user_id,s.seat_id,s.library_id,s.date) is distinct from row(p.user_id,p.seat_id,p.library_id,p.date)","where s.parent_id is not null and row(s.user_id,s.seat_id,s.library_id,s.date) is distinct from row(p.user_id,p.seat_id,p.library_id,p.date)"),
        RECURSIVE_ESTIMATE("with recursive","with recursive"),
        QUALITY_AND_ESTIMATE(QUALITY_PARENT.before,QUALITY_PARENT.after),
        SESSIONS_ON_COMBINED(SESSIONS.before,SESSIONS.after);
        final String before,after;
        Projection(String before,String after){this.before=before;this.after=after;}
        void verify(String baseline,String candidate){if(this==SESSIONS_ON_COMBINED)assertThat(baseline).containsOnlyOnce(QUALITY_PARENT.after);assertThat(baseline).containsOnlyOnce(before);assertThat(candidate).isEqualTo(baseline.replace(before,after));}
        Integer recursiveFactor(boolean candidate){if(this==SESSIONS_ON_COMBINED)return 1;return this==RECURSIVE_ESTIMATE || this==QUALITY_AND_ESTIMATE?(candidate?1:10):null;}
    }
    static final List<String> NAMES=List.of("dashboard","comparison","annualDAY","annualWEEK","annualMONTH");
    static final Instant CUTOFF=OnlineAcceptanceHarness.CUTOFF;
    final ObjectMapper json=new ObjectMapper();
    final Map<String,Object> evidence=new LinkedHashMap<>();
    record Execution(String result,double acquireMs,double executeMs) {}
    record Variant(String text,Integer recursiveFactor) {Variant(String text){this(text,null);}}
    int setting(String key,int fallback){return Integer.parseInt(System.getenv().getOrDefault("LIBSEAT_ONLINE_SQL_PROJECTION_"+key,Integer.toString(fallback)));}
    static String measurementStatus(Profile profile,int rounds,int warmup,int samples){return profile==Profile.FULL && rounds==3 && warmup==5 && samples==30?"COMPLETE_AB_MEASUREMENT":"DIAGNOSTIC";}
    void save(Path out)throws Exception {Files.writeString(out.resolve("result.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));}
    static String hash(String value){return com.libseat.ai.knowledge.KnowledgeCatalog.hash(value);}
    Map<String,Object> args(String name){
        boolean annual=name.startsWith("annual");var p=new HashMap<String,Object>();
        p.put("from",LocalDate.parse(annual?"2025-12-07":"2026-11-30"));p.put("to",LocalDate.parse("2026-12-06"));
        p.put("previousFrom",name.equals("comparison")?LocalDate.parse("2026-11-23"):null);p.put("previousTo",name.equals("comparison")?LocalDate.parse("2026-11-29"):null);
        p.put("library",null);p.put("floor",null);p.put("area",null);p.put("grain",annual?name.substring(6).toLowerCase(Locale.ROOT):"day");p.put("hours",false);p.put("asOf",CUTOFF.atOffset(ZoneOffset.UTC));return p;
    }
    Execution sql(OnlineFixture f,String text,Map<String,Object> params,boolean explain)throws Exception {return sql(f,new Variant(text),params,explain);}
    Execution sql(OnlineFixture f,Variant variant,Map<String,Object> params,boolean explain)throws Exception {
        long acquire=System.nanoTime();
        try(var c=f.reader.getConnection()){
            double acquireMs=(System.nanoTime()-acquire)/1e6;
            var result=onConnection(c,variant,params,explain);return new Execution(result.result(),acquireMs,result.executeMs());
        }
    }
    Execution onConnection(java.sql.Connection c,Variant variant,Map<String,Object> params,boolean explain)throws Exception {
            c.setAutoCommit(false);c.setReadOnly(true);c.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
            try{
                var jdbc=new JdbcTemplate(new SingleConnectionDataSource(c,true));
                jdbc.execute("set local statement_timeout='5s';set local jit=off;set local work_mem='32MB';set local plan_cache_mode=force_custom_plan");
                if(variant.recursiveFactor()!=null){assertThat(variant.recursiveFactor()).isIn(1,10);jdbc.execute("set local recursive_worktable_factor="+variant.recursiveFactor());}
                long started=System.nanoTime();
                String result=new NamedParameterJdbcTemplate(jdbc).queryForObject((explain?"explain(analyze,buffers,settings,format json) ":"")+variant.text(),params,String.class);
                double executeMs=(System.nanoTime()-started)/1e6;c.commit();return new Execution(result,0,executeMs);
            }finally{c.rollback();}
    }
    // SQL emits unordered bags of aggregate rows. Preserve every field, null, number and duplicate.
    Object canonical(Object value){
        if(value instanceof Map<?,?> map){var result=new TreeMap<String,Object>();map.forEach((k,v)->result.put((String)k,canonical(v)));return result;}
        if(value instanceof List<?> list){var result=new ArrayList<>(list.stream().map(this::canonical).toList());result.sort(Comparator.comparing(json::writeValueAsString));return result;}
        return value;
    }
    Object facts(String result){return canonical(json.readValue(result,Object.class));}
    Map<String,Object> goldenEquivalence(OnlineFixture f,Variant baseline,Variant candidate)throws Exception {
        var verified=new TreeMap<String,Object>();
        for(String file:List.of("cases.json","extensions.json"))for(var fixture:f.document(file).path("cases")){
            f.load(fixture);var p=args("dashboard");var day=LocalDate.parse(fixture.path("business_date").asString());
            p.put("from",day);p.put("to",day);p.put("hours",true);p.put("asOf",OffsetDateTime.parse(fixture.path("as_of").asString()));
            Object expected=facts(sql(f,baseline,p,false).result());
            assertThat(facts(sql(f,candidate,p,false).result())).as(fixture.path("case_id").asString()).isEqualTo(expected);
            verified.put(fixture.path("case_id").asString(),hash(json.writeValueAsString(expected)));
            f.writer.execute("update reservations set checkin_at=null where parent_id is null");
            Object invalid=facts(sql(f,baseline,p,false).result());
            assertThat(facts(sql(f,candidate,p,false).result())).as("quality "+fixture.path("case_id").asString()).isEqualTo(invalid);
            verified.put("quality:"+fixture.path("case_id").asString(),hash(json.writeValueAsString(invalid)));
        }
        return verified;
    }
    Map<String,Object> equivalence(OnlineFixture f,Variant baseline,Variant candidate)throws Exception {
        var verified=new TreeMap<String,Object>();
        for(String name:NAMES)for(boolean scoped:List.of(false,true)){
            var p=args(name);p.put("hours",true);
            if(scoped){p.put("library",f.writer.queryForObject("select md5('library-2')::uuid",UUID.class));p.put("floor",2);p.put("area","QUIET");}
            Object expected=facts(sql(f,baseline,p,false).result());
            assertThat(facts(sql(f,candidate,p,false).result())).as(name+" scoped="+scoped).isEqualTo(expected);
            verified.put(name+" scoped="+scoped,hash(json.writeValueAsString(expected)));
            if(name.startsWith("annual") && !scoped){
                var tree=json.valueToTree(expected);long roots=0,seconds=0,hours=0;
                for(var row:tree.path("daily")){roots+=row.path("roots").asLong();seconds+=row.path("seconds").asLong();}
                for(var row:tree.path("hours"))hours+=row.path("seconds").asLong();
                assertThat(roots).isEqualTo(80000);assertThat(seconds).isEqualTo(259200000);assertThat(hours).isEqualTo(seconds);
                assertThat(tree.path("userCounts").valueStream().anyMatch(r->r.path("library_id").isNull() && r.path("date").isNull() && r.path("bucket_date").isNull() && r.path("users").asLong()==800)).isTrue();
            }
        }
        return verified;
    }
    Map<String,Object> measure(OnlineFixture f,Variant sql,int clients,int samples)throws Exception {
        var values=new ConcurrentHashMap<String,List<Execution>>();for(String name:NAMES)values.put(name,Collections.synchronizedList(new ArrayList<>()));
        long started=System.nanoTime();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var barrier=new CyclicBarrier(clients);var jobs=new ArrayList<Future<?>>();
            for(int worker=0;worker<clients;worker++)jobs.add(executor.submit(()->{barrier.await();for(int n=0;n<samples;n++)for(String name:NAMES){var result=sql(f,sql,args(name),false);values.get(name).add(new Execution(null,result.acquireMs(),result.executeMs()));}return null;}));
            for(var job:jobs)job.get();
        }
        var rows=new TreeMap<String,Object>();
        for(String name:NAMES){var list=values.get(name);assertThat(list).hasSize(clients*samples);
            var execution=list.stream().map(Execution::executeMs).sorted().toList();var acquire=list.stream().map(Execution::acquireMs).sorted().toList();
            rows.put(name,Map.of("attempts",list.size(),"errors",0,"execute",summary(execution),"acquire",summary(acquire),"executeMs",execution,"acquireMs",acquire));}
        return Map.of("elapsedMs",(System.nanoTime()-started)/1e6,"queries",rows);
    }
    Map<String,Double> summary(List<Double> v){return Map.of("p50Ms",OnlineAcceptanceHarness.Samples.percentile(v,.5),"p95Ms",OnlineAcceptanceHarness.Samples.percentile(v,.95));}
    @Test void compareProjection()throws Exception {
        var profile=Profile.valueOf(System.getenv().getOrDefault("LIBSEAT_ONLINE_SQL_PROJECTION_PROFILE","FULL").toUpperCase(Locale.ROOT));
        var projection=Projection.valueOf(System.getenv().getOrDefault("LIBSEAT_ONLINE_SQL_PROJECTION_TRIAL","SEGMENTS").toUpperCase(Locale.ROOT));
        boolean quick=profile==Profile.QUICK;
        int rounds=setting("ROUNDS",quick?2:3),warmup=setting("WARMUP",quick?2:5),samples=setting("SAMPLES",quick?5:30);
        assertThat(rounds).isPositive();assertThat(warmup).isPositive();assertThat(samples).isPositive();
        String baseline=Files.readString(Path.of(Objects.requireNonNull(System.getenv("LIBSEAT_ONLINE_SQL_PROJECTION_BASELINE"),"Explicit baseline SQL path required")));
        String candidatePath=System.getenv("LIBSEAT_ONLINE_SQL_PROJECTION_CANDIDATE");
        String candidate=candidatePath==null?new ClassPathResource("analytics/online.sql").getContentAsString(StandardCharsets.UTF_8):Files.readString(Path.of(candidatePath));
        projection.verify(baseline,candidate);
        boolean estimates=projection.recursiveFactor(false)!=null;
        var baselineVariant=new Variant(baseline,projection.recursiveFactor(false));var candidateVariant=new Variant(candidate,projection.recursiveFactor(true));
        Path out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_SQL_PROJECTION_OUTPUT","target/sql-projection-"+System.currentTimeMillis()));AcceptancePolicy.reserveOutput(out);
        Files.writeString(out.resolve("baseline.sql"),baseline);Files.writeString(out.resolve("candidate.sql"),candidate);
        evidence.put("profile",quick?"SQL_PROJECTION_QUICK":"SQL_PROJECTION_AB");evidence.put("projection",projection);evidence.put("candidateSource",candidatePath==null?"application resource":"explicit trial file");evidence.put("measurementStatus","INCOMPLETE");evidence.put("businessAcceptanceStatus","PENDING_CALIBRATION");evidence.put("performanceGatePassed",false);evidence.put("retirementEligible",false);
        evidence.put("startedAt",Instant.now());evidence.put("baselineHash",hash(baseline));evidence.put("candidateHash",hash(candidate));
        if(estimates)evidence.put("recursiveWorktableFactor",Map.of("baseline",baselineVariant.recursiveFactor(),"candidate",candidateVariant.recursiveFactor()));
        var explainNames=quick?List.of("comparison","annualDAY"):NAMES;int planSamples=quick?1:3;
        evidence.put("protocol",Map.of("rounds",rounds,"warmupPerQuery",warmup,"samplesPerClientPerQuery",samples,"clients",List.of(1,2),"order","baseline/candidate, candidate/baseline, alternating","cache","warm; no cache clearing","cutoff",CUTOFF,"explainQueries",explainNames,"plansPerQueryPerVariant",quick?1:rounds*planSamples));save(out);
        try(var f=new OnlineFixture()){
            f.writer.execute("alter system set track_io_timing=on");f.writer.execute("select pg_reload_conf()");
            evidence.put("goldenEquivalence",goldenEquivalence(f,baselineVariant,candidateVariant));OnlineAnalyticsBenchmarkTest.seed(f);
            evidence.put("environment",Map.of("java",System.getProperty("java.version"),"processors",Runtime.getRuntime().availableProcessors(),"heap",Runtime.getRuntime().maxMemory(),"postgres",f.writer.queryForObject("select version()",String.class)));
            evidence.put("distribution",f.writer.queryForMap("select count(*) segments,count(*) filter(where parent_id is null) roots,count(distinct user_id) users,count(distinct seat_id) seats,min(date)::text first_date,max(date)::text last_date from reservations"));
            evidence.put("settings",f.writer.queryForList("select name,setting,unit from pg_settings where name in('track_io_timing','shared_buffers','work_mem','max_connections')"));
            evidence.put("equivalenceBefore",equivalence(f,baselineVariant,candidateVariant));save(out);
            var variants=Map.of("baseline",baselineVariant,"candidate",candidateVariant);var sampler=new ResourceSampler(f,out);
            try(sampler){
                for(int round=1;round<=rounds;round++)for(String variant:round%2==1?List.of("baseline","candidate"):List.of("candidate","baseline")){
                    String prefix="round"+round+":"+variant;var text=variants.get(variant);
                    for(int clients:List.of(1,2)){
                        sampler.mark(prefix+"@"+clients+":warmup");for(String name:NAMES)for(int n=0;n<warmup;n++)sql(f,text,args(name),false);
                        sampler.mark(prefix+"@"+clients+":sample");evidence.put(prefix+"@"+clients,measure(f,text,clients,samples));save(out);
                        System.out.println("SQL_PROJECTION "+prefix+"@"+clients+" complete");
                    }
                    if(!quick || round==rounds){sampler.mark(prefix+":explain");for(String name:explainNames)for(int n=0;n<planSamples;n++)Files.writeString(out.resolve(prefix.replace(':','-')+"-"+name+"-explain-"+n+".json"),sql(f,text,args(name),true).result());}
                }
            }
            assertThat(sampler.thread.isAlive()).isFalse();assertThat(Files.exists(out.resolve("sampler-error.txt"))).isFalse();
            evidence.put("equivalenceAfter",equivalence(f,baselineVariant,candidateVariant));assertThat(evidence.get("equivalenceAfter")).isEqualTo(evidence.get("equivalenceBefore"));
            evidence.put("measurementStatus",measurementStatus(profile,rounds,warmup,samples));evidence.put("completedAt",Instant.now());save(out);
        }
    }
}
