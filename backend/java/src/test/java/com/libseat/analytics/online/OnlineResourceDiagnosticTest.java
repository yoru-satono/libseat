package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","analytics.mode=online","analytics.enabled=true","ai.enabled=true","ai.provider=deepseek","ai.api-key=fixture","ai.knowledge.enabled=false","logging.level.com.libseat=WARN"})
@ActiveProfiles("prod") @Import({OnlineAcceptanceHarness.Time.class,OnlineAcceptanceHarness.DiagnosticConfiguration.class})
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_RESOURCE_DIAGNOSTIC",matches="true")
class OnlineResourceDiagnosticTest extends OnlineAcceptanceHarness {
    static final Set<String> WRITE_OPERATIONS=Set.of("create","cancel","checkin","checkout","renew","checkoutRenewalRoot","joinWaitlist","releaseAndNotify","waitlistConfirm","reservationMatch");
    record WriteEvent(String phase,String operation,long startNano,long endNano,double millis,boolean success,String reason) {}
    final ConcurrentLinkedQueue<WriteEvent> writeEvents=new ConcurrentLinkedQueue<>();
    volatile String tracePhase="setup";
    @Override void timed(Map<String,Samples> samples,String name,Checked action,boolean measured)throws Exception {
        long start=System.nanoTime();Throwable failure=null;
        try{action.run();}catch(Exception e){failure=e;}
        long end=System.nanoTime();
        if(measured){
            var value=new Sample((end-start)/1e6,failure==null,failure==null?"":Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()));
            samples.computeIfAbsent(name,k->new Samples()).values.add(value);
            if(WRITE_OPERATIONS.contains(name))
                writeEvents.add(new WriteEvent(tracePhase,name,start,end,value.millis(),value.success(),value.reason()));
        }
    }
    void saveWriteEvents(Path out)throws Exception {
        try(var output=Files.newBufferedWriter(out.resolve("write-events.jsonl"),StandardOpenOption.CREATE,StandardOpenOption.APPEND)){
            for(WriteEvent event;(event=writeEvents.poll())!=null;){output.write(json.writeValueAsString(event));output.newLine();}
        }
    }
    final int recursiveFactor=Integer.parseInt(System.getenv().getOrDefault("LIBSEAT_ONLINE_RESOURCE_RECURSIVE_FACTOR","10"));
    final boolean httpOnly=Boolean.parseBoolean(System.getenv().getOrDefault("LIBSEAT_ONLINE_RESOURCE_HTTP_ONLY","false"));
    final ConcurrentHashMap<String,Samples> sqlStages=new ConcurrentHashMap<>();
    final Map<String,Object> evidence=new LinkedHashMap<>();
    void save(Path out)throws Exception {Files.writeString(out.resolve("result.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));}
    Map<String,Object> httpFacts()throws Exception {
        var hashes=new TreeMap<String,Object>();
        for(String grain:List.of("DAY","WEEK","MONTH")){
            var response=request("GET","/admin/analytics/dashboard?dateFrom=2025-12-07&dateTo=2026-12-06&granularity="+grain,null,admins.getFirst());var metrics=response.path("period").path("summary");
            assertThat(metrics.path("rootReservationCount").asLong()).isEqualTo(80000);assertThat(metrics.path("usageSeconds").asLong()).isEqualTo(259200000);assertThat(metrics.path("checkedInUserCount").asLong()).isEqualTo(800);
            assertThat(Instant.parse(response.path("metadata").path("asOf").asString())).isEqualTo(CUTOFF);
            hashes.put(grain,com.libseat.ai.knowledge.KnowledgeCatalog.hash(json.writeValueAsString(response.path("period"))));
        }
        return hashes;
    }
    Map<String,Object> args(String name){
        boolean annual=name.startsWith("annual");var p=new HashMap<String,Object>();p.put("from",LocalDate.parse(annual?"2025-12-07":"2026-11-30"));p.put("to",LocalDate.parse("2026-12-06"));p.put("previousFrom",name.equals("comparison")?LocalDate.parse("2026-11-23"):null);p.put("previousTo",name.equals("comparison")?LocalDate.parse("2026-11-29"):null);
        p.put("library",null);p.put("floor",null);p.put("area",null);p.put("grain",annual?name.substring(6).toLowerCase(Locale.ROOT):"day");p.put("hours",false);p.put("asOf",CUTOFF.atOffset(ZoneOffset.UTC));return p;
    }
    String sql(String name,boolean explain)throws Exception {
        long acquire=System.nanoTime();
        try(var c=poolBean.getConnection()){
            sqlStages.computeIfAbsent(name+":acquire",k->new Samples()).add(acquire,null);
            c.setAutoCommit(false);c.setReadOnly(true);c.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
            try{
                var jdbc=new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(c,true));jdbc.execute("set local statement_timeout='5s';set local jit=off;set local work_mem='32MB';set local plan_cache_mode=force_custom_plan");
                assertThat(recursiveFactor).isIn(1,10);jdbc.execute("set local recursive_worktable_factor="+recursiveFactor);
                String text=new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                long execution=System.nanoTime();
                String result=new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).queryForObject((explain?"explain(analyze,buffers,settings,format json) ":"")+text,args(name),String.class);
                sqlStages.computeIfAbsent(name+":execute",k->new Samples()).add(execution,null);
                if(!explain && name.startsWith("annual")){
                    var tree=json.readTree(result);long roots=0,seconds=0;for(var day:tree.path("daily")){roots+=day.path("roots").asLong();seconds+=day.path("seconds").asLong();}
                    assertThat(roots).isEqualTo(80000);assertThat(seconds).isEqualTo(259200000);
                    boolean users=false;for(var row:tree.path("userCounts"))if(row.path("library_id").isNull() && row.path("date").isNull() && row.path("bucket_date").isNull() && row.path("users").asLong()==800)users=true;assertThat(users).isTrue();
                }
                c.commit();return result;
            }finally{c.rollback();}
        }
    }
    int setting(String name,int fallback){return Integer.parseInt(System.getenv().getOrDefault("LIBSEAT_ONLINE_RESOURCE_"+name,Integer.toString(fallback)));}
    @Test void diagnose()throws Exception {
        int warmup=setting("WARMUP_SECONDS",60),seconds=setting("SAMPLE_SECONDS",120),sqlSamples=setting("SQL_SAMPLES",30),sqlWarmup=setting("SQL_WARMUP",5);
        assertThat(warmup).isPositive();assertThat(seconds).isGreaterThanOrEqualTo(10);assertThat(sqlSamples).isPositive();assertThat(sqlWarmup).isPositive();
        var out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_RESOURCE_OUTPUT","target/resource-diagnostic-"+System.currentTimeMillis()));AcceptancePolicy.reserveOutput(out);
        evidence.put("profile","RESOURCE_DIAGNOSTIC");evidence.put("measurementStatus","INCOMPLETE");evidence.put("businessAcceptanceStatus","PENDING_CALIBRATION");evidence.put("performanceGatePassed",false);evidence.put("retirementEligible",false);evidence.put("startedAt",Instant.now());evidence.put("protocol",Map.of("warmupSeconds",warmup,"sampleSeconds",seconds,"sqlSamplesPerClient",sqlSamples,"sqlWarmup",sqlWarmup));save(out);
        evidence.put("instrumentation",Map.of("hostProcesses",true,"hostProcessIdentity",true,"allFixtureClientWaits",true,"gcCounters",true,"timestampedWrites",true,"intervalSeconds",1));save(out);
        assertThat(recursiveFactor).isIn(1,10);evidence.put("directSqlRecursiveFactor",recursiveFactor);evidence.put("scope",httpOnly?"HTTP_ONLY":"HTTP_AND_SQL");save(out);
        f.writer.execute("alter system set track_io_timing=on");f.writer.execute("select pg_reload_conf()");seed();
        evidence.put("environment",Map.of("java",System.getProperty("java.version"),"processors",Runtime.getRuntime().availableProcessors(),"heap",Runtime.getRuntime().maxMemory(),"postgres",f.writer.queryForObject("select version()",String.class),"cutoff",CUTOFF,"cache","warm; no cache clearing; fake models"));
        evidence.put("settings",f.writer.queryForList("select name,setting,unit from pg_settings where name in('track_io_timing','shared_buffers','work_mem','max_connections')"));evidence.put("sqlHash",com.libseat.ai.knowledge.KnowledgeCatalog.hash(new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
        evidence.put("httpFactsBefore",httpFacts());save(out);
        var sampler=new ResourceSampler(f,out,true);
        try(sampler){
            for(String phase:List.of("writes","analysis@4","mixed@4","analysis@8","mixed@8")){
                String mode=phase.split("@")[0];int rate=phase.contains("@")?Integer.parseInt(phase.split("@")[1]):0;
                tracePhase=phase+":warmup";sampler.mark(tracePhase);run(mode,rate,warmup,false);tracePhase=phase+":sample";sampler.mark(tracePhase);var result=run(mode,rate,seconds,true);evidence.put(phase,result);saveWriteEvents(out);save(out);
            }
            if(!httpOnly){
            var names=List.of("dashboard","comparison","annualDAY","annualWEEK","annualMONTH");
            for(int concurrent:List.of(1,2)){
                sampler.mark("sql@"+concurrent+":warmup");for(String name:names)for(int n=0;n<sqlWarmup;n++)sql(name,false);
                sqlStages.clear();var samples=new ConcurrentHashMap<String,Samples>();sampler.mark("sql@"+concurrent+":sample");
                try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
                    var barrier=new CyclicBarrier(concurrent);var jobs=new ArrayList<Future<?>>();
                    for(int worker=0;worker<concurrent;worker++)jobs.add(executor.submit(()->{barrier.await();for(int n=0;n<sqlSamples;n++)for(String name:names)timed(samples,name,()->sql(name,false),true);return null;}));for(var job:jobs)job.get();
                }
                var rows=new TreeMap<String,Object>();samples.forEach((k,v)->rows.put(k,v.summary()));evidence.put("sql@"+concurrent,rows);var stages=new TreeMap<String,Object>();sqlStages.forEach((k,v)->stages.put(k,v.summary()));evidence.put("sqlStages@"+concurrent,stages);save(out);
            }
            sampler.mark("explain");for(String name:names)for(int n=0;n<3;n++)Files.writeString(out.resolve(name+"-explain-"+n+".json"),sql(name,true));
            }
            sampler.mark("httpFacts:verify");evidence.put("httpFactsAfter",httpFacts());assertThat(evidence.get("httpFactsAfter")).isEqualTo(evidence.get("httpFactsBefore"));
            sampler.mark("complete");
        }finally{saveWriteEvents(out);}
        assertThat(sampler.thread.isAlive()).isFalse();assertThat(Files.exists(out.resolve("sampler-error.txt"))).isFalse();
        evidence.put("measurementStatus","DIAGNOSTIC");evidence.put("completedAt",Instant.now());save(out);
    }
}
