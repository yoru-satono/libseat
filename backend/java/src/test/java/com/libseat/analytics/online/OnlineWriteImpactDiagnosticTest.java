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

/** Short cause investigation, never a replacement for the full acceptance profile. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","analytics.mode=online","analytics.enabled=true","ai.enabled=true","ai.provider=deepseek","ai.api-key=fixture","ai.knowledge.enabled=false","logging.level.com.libseat=WARN"})
@ActiveProfiles("prod") @Import({OnlineAcceptanceHarness.Time.class,OnlineAcceptanceHarness.DiagnosticConfiguration.class})
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_WRITE_IMPACT_DIAGNOSTIC",matches="true")
class OnlineWriteImpactDiagnosticTest extends OnlineAcceptanceHarness {
    record WriteEvent(String phase,String operation,long startNano,long endNano,double millis,boolean success,String reason) {}
    final ConcurrentLinkedQueue<WriteEvent> events=new ConcurrentLinkedQueue<>();
    volatile String phase="setup";
    @Override void timed(Map<String,Samples> samples,String name,Checked action,boolean measured)throws Exception {
        long start=System.nanoTime();Throwable failure=null;
        try{action.run();}catch(Exception e){failure=e;}
        long end=System.nanoTime();
        if(measured){
            var value=new Sample((end-start)/1e6,failure==null,failure==null?"":Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()));
            samples.computeIfAbsent(name,k->new Samples()).values.add(value);
            events.add(new WriteEvent(phase,name,start,end,value.millis(),value.success(),value.reason()));
        }
    }
    Map<String,Object> facts()throws Exception {
        var hashes=new TreeMap<String,Object>();
        for(String grain:List.of("DAY","WEEK","MONTH")){
            var response=request("GET","/admin/analytics/dashboard?dateFrom=2025-12-07&dateTo=2026-12-06&granularity="+grain,null,admins.getFirst());var metrics=response.path("period").path("summary");
            assertThat(metrics.path("rootReservationCount").asLong()).isEqualTo(80000);assertThat(metrics.path("usageSeconds").asLong()).isEqualTo(259200000);assertThat(metrics.path("checkedInUserCount").asLong()).isEqualTo(800);
            assertThat(Instant.parse(response.path("metadata").path("asOf").asString())).isEqualTo(CUTOFF);
            hashes.put(grain,com.libseat.ai.knowledge.KnowledgeCatalog.hash(json.writeValueAsString(response.path("period"))));
        }
        return hashes;
    }
    @Test void diagnoseWriteImpact()throws Exception {
        int warmup=30,seconds=60;
        var out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_WRITE_IMPACT_OUTPUT","target/write-impact-"+System.currentTimeMillis()));AcceptancePolicy.reserveOutput(out);
        var evidence=new LinkedHashMap<String,Object>();evidence.put("profile","WRITE_IMPACT_CAUSE_DIAGNOSTIC");evidence.put("measurementStatus","INCOMPLETE");evidence.put("businessAcceptanceStatus","PENDING_CALIBRATION");evidence.put("performanceGatePassed",false);evidence.put("retirementEligible",false);evidence.put("startedAt",Instant.now());
        evidence.put("protocol",Map.of("warmupSeconds",warmup,"sampleSeconds",seconds,"analysisRate",4,"writeImpactLimitPct",20,"purpose","cause investigation; full-profile failure remains recorded"));
        Files.writeString(out.resolve("result.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
        f.writer.execute("alter system set track_io_timing=on");f.writer.execute("select pg_reload_conf()");seed();
        evidence.put("environment",Map.of("java",System.getProperty("java.version"),"processors",Runtime.getRuntime().availableProcessors(),"postgres",f.writer.queryForObject("select version()",String.class),"cutoff",CUTOFF));
        evidence.put("sqlHash",com.libseat.ai.knowledge.KnowledgeCatalog.hash(new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
        evidence.put("httpFactsBefore",facts());
        var sampler=new ResourceSampler(f,out,true);
        try(sampler){
            for(String group:List.of("writes","mixed@4")){
                String mode=group.equals("writes")?"writes":"mixed";int rate=group.equals("writes")?0:4;
                phase=group+":warmup";sampler.mark(phase);run(mode,rate,warmup,false);
                phase=group+":sample";sampler.mark(phase);evidence.put(group,run(mode,rate,seconds,true));
                Files.writeString(out.resolve("result.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
            }
            sampler.mark("httpFacts:verify");evidence.put("httpFactsAfter",facts());assertThat(evidence.get("httpFactsAfter")).isEqualTo(evidence.get("httpFactsBefore"));sampler.mark("complete");
        }finally{
            try(var output=Files.newBufferedWriter(out.resolve("write-events.jsonl"))){for(var event:events){output.write(json.writeValueAsString(event));output.newLine();}}
        }
        assertThat(sampler.thread.isAlive()).isFalse();assertThat(Files.exists(out.resolve("sampler-error.txt"))).isFalse();
        evidence.put("measurementStatus","DIAGNOSTIC");evidence.put("completedAt",Instant.now());Files.writeString(out.resolve("result.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }
}
