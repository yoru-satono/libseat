package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.libseat.ai.*;
import com.libseat.ai.analytics.*;
import com.libseat.ai.report.*;
import com.libseat.entity.*;
import com.libseat.repository.UserRepository;
import com.libseat.service.JwtService;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;
import tools.jackson.databind.*;

/** Opt-in acceptance evidence from real loopback HTTP and isolated PostgreSQL, never paid models. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false",
    "analytics.mode=online","analytics.enabled=true","ai.enabled=true","ai.provider=deepseek","ai.api-key=fixture","ai.knowledge.enabled=false","logging.level.com.libseat=WARN"})
@ActiveProfiles("prod") @Import({OnlineAcceptanceBenchmarkTest.Time.class,OnlineAcceptanceBenchmarkTest.DiagnosticConfiguration.class})
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_ACCEPTANCE",matches="true")
class OnlineAcceptanceBenchmarkTest extends OnlineAcceptanceHarness {
    @Test void acceptance()throws Exception {
        var profile=AcceptancePolicy.Profile.parse(System.getenv("LIBSEAT_ONLINE_ACCEPTANCE_PROFILE"));
        int warmup=Integer.parseInt(System.getenv().getOrDefault("LIBSEAT_ONLINE_WARMUP_SECONDS","60")),seconds=Integer.parseInt(System.getenv().getOrDefault("LIBSEAT_ONLINE_SAMPLE_SECONDS","300"));
        if(warmup<=0 || seconds<10)throw new IllegalArgumentException("Use positive warmup and at least ten sample seconds to cover all operations");
        var out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_ACCEPTANCE_OUTPUT","target/analytics-"+profile.name().toLowerCase(Locale.ROOT)+"-v1"));
        Path output=AcceptancePolicy.reserveOutput(out);var evidence=new LinkedHashMap<String,Object>();
        evidence.put("diagnosticVersion","diagnostics-v1");evidence.put("policyVersion",AcceptancePolicy.VERSION);evidence.put("profile",profile);
        evidence.put("businessTrafficProfile",null);evidence.put("businessAcceptanceStatus","PENDING_CALIBRATION");
        evidence.put("performanceGatePassed",false);evidence.put("retirementEligible",false);evidence.put("measurementStatus","INCOMPLETE");
        evidence.put("capacityProtocol",Map.of("ratesPerSecond",AcceptancePolicy.RATES,"operationMix","equal round-robin of ten operations; synthetic, not a business peak",
            "unit","analysis workflows per second; auxiliary HTTP calls excluded","driverClients",5,"queueCapacity",0,"latencyOrigin","scheduled tick for CAPACITY; dispatch for LEGACY_STRESS",
            "driverDrops","counted as unserved; never counted as a server attempt or a success"));
        Files.writeString(output,json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
        assertThat(poolBean.getMaximumPoolSize()).as("Fixed analysis connection budget").isEqualTo(2);
        assertThat(poolBean.getConnectionTimeout()).as("Fixed connection acquisition deadline").isEqualTo(1000);
        seed();
        evidence.put("environment",Map.of("java",System.getProperty("java.version"),"os",System.getProperty("os.name"),"processors",Runtime.getRuntime().availableProcessors(),"maxHeap",Runtime.getRuntime().maxMemory(),"postgres",f.writer.queryForObject("select version()",String.class),"cutoff",CUTOFF,"transport","real loopback HTTP; fake model and embedding disabled"));
        var os=(com.sun.management.OperatingSystemMXBean)java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        evidence.put("host",Map.of("totalMemoryBytes",os.getTotalMemorySize(),"availableMemoryBytes",os.getFreeMemorySize(),"systemCpuLoadAtStart",os.getCpuLoad(),"loadAverageAtStart",os.getSystemLoadAverage()));
        evidence.put("limits",Map.of("analysisClients",5,"writeClients",5,"analysisPool",poolBean.getMaximumPoolSize(),"connectionTimeoutMs",poolBean.getConnectionTimeout(),"transactionSeconds",5,"statementSeconds",5,"betweenAnalysisMs",profile==AcceptancePolicy.Profile.LEGACY_STRESS?100:0,"betweenWriteWorkflowsMs",50));
        evidence.put("sqlHash",com.libseat.ai.knowledge.KnowledgeCatalog.hash(new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8)));
        try(var code=OnlineAnalyticsService.class.getResourceAsStream("OnlineAnalyticsService.class")){evidence.put("kernelClassHash",java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(code.readAllBytes())));}
        try(var connection=poolBean.getConnection()){evidence.put("readerSettings",new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true)).queryForList("select name,setting,unit from pg_settings where name in('work_mem','statement_timeout','jit','plan_cache_mode') order by name"));}
        evidence.put("distribution",f.writer.queryForMap("select count(*) segments,count(*) filter(where parent_id is null) roots,count(distinct user_id) users,count(distinct seat_id) seats,min(date)::text first_date,max(date)::text last_date from reservations"));
        evidence.put("counts",f.writer.queryForMap("select (select count(*) from waitlists) waitlists,(select count(*) from waitlist_events) events,(select count(*) from libraries) libraries"));
        evidence.put("dbSettings",f.writer.queryForList("select name,setting,unit from pg_settings where name in('shared_buffers','work_mem','max_connections','jit') order by name"));
        evidence.put("warmupSeconds",warmup);evidence.put("sampleSeconds",seconds);evidence.put("cache","no application cache; warmed PostgreSQL buffers");evidence.put("startedAt",Instant.now());
        var cold=new TreeMap<String,Samples>();for(String op:operations)timed(cold,op,()->analysis(op,admins.getFirst()),true);var first=new TreeMap<String,Object>();cold.forEach((k,v)->first.put(k,v.summary()));evidence.put("firstRequests",first);
        var fixtures=out.resolve("ui");Files.createDirectories(fixtures);
        for(String grain:List.of("DAY","WEEK","MONTH"))Files.writeString(fixtures.resolve("annual"+grain+".json"),json.writeValueAsString(request("GET","/admin/analytics/dashboard?dateFrom=2025-12-07&dateTo=2026-12-06&granularity="+grain,null,admins.getFirst())));
        var annual=json.readTree(Files.readString(fixtures.resolve("annualDAY.json"))).path("period").path("summary");assertThat(annual.path("rootReservationCount").asLong()).isEqualTo(80000);assertThat(annual.path("checkedInUserCount").asLong()).isEqualTo(800);assertThat(annual.path("usageSeconds").asLong()).isEqualTo(259200000);
        Files.writeString(fixtures.resolve("seven.json"),json.writeValueAsString(request("GET","/admin/analytics/dashboard?dateFrom=2026-11-30&dateTo=2026-12-06",null,admins.getFirst())));
        Files.writeString(fixtures.resolve("process.json"),json.writeValueAsString(request("GET","/admin/analytics/waitlist-process?dateFrom=2025-12-07&dateTo=2026-12-06",null,admins.getFirst())));
        Files.writeString(fixtures.resolve("processSeven.json"),json.writeValueAsString(request("GET","/admin/analytics/waitlist-process?dateFrom=2026-11-30&dateTo=2026-12-06",null,admins.getFirst())));
        Files.writeString(fixtures.resolve("filters.json"),json.writeValueAsString(request("GET","/admin/analytics/filters",null,admins.getFirst())));
        for(String phase:AcceptancePolicy.phases(profile)){
            String mode=phase.contains("@")?phase.substring(0,phase.indexOf('@')):phase;
            int rate=phase.contains("@")?Integer.parseInt(phase.substring(phase.indexOf('@')+1)):0;
            run(mode,rate,warmup,false);evidence.put(phase,run(mode,rate,seconds,true));
            Files.writeString(output,json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
        }
        var evaluation=AcceptancePolicy.evaluate(json.valueToTree(evidence),profile,warmup,seconds);
        evidence.put("formal",warmup>=60 && seconds>=300);evidence.put("evaluation",evaluation);
        evidence.put("measurementStatus",evaluation.measurementStatus());
        evidence.put("safetyValidationPassed",evaluation.safetyFailures().isEmpty() && evaluation.evidenceFailures().isEmpty());
        if(profile==AcceptancePolicy.Profile.LEGACY_STRESS){
            var legacy=AcceptancePolicy.legacyFailures(json.valueToTree(evidence));evidence.put("legacyZeroFailureGateFailures",legacy);
            evidence.put("legacyZeroFailureGatePassed",warmup>=60 && seconds>=300 && legacy.isEmpty());
        }
        evidence.put("completedAt",Instant.now());evidence.put("hostAtEnd",Map.of("availableMemoryBytes",os.getFreeMemorySize(),"systemCpuLoad",os.getCpuLoad(),"loadAverage",os.getSystemLoadAverage()));
        var timings=new TreeMap<String,Object>();for(var timer:meters.find("libseat.analytics.duration").timers())timings.put(timer.getId().getTags().toString(),Map.of("count",timer.count(),"totalMs",timer.totalTime(TimeUnit.MILLISECONDS),"maxMs",timer.max(TimeUnit.MILLISECONDS)));evidence.put("factReadTimers",timings);
        evidence.put("stageTimers",stageSnapshot());evidence.put("diagnosticFailures",List.copyOf(diagnostics.failures));
        Files.writeString(output,json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
        for(boolean annualQuery:List.of(false,true)){
            var args=new HashMap<String,Object>();args.put("from",LocalDate.parse(annualQuery?"2025-12-07":"2026-11-30"));args.put("to",LocalDate.parse("2026-12-06"));args.put("previousFrom",annualQuery?null:LocalDate.parse("2026-11-23"));args.put("previousTo",annualQuery?null:LocalDate.parse("2026-11-29"));args.put("library",null);args.put("floor",null);args.put("area",null);args.put("grain","day");args.put("hours",false);args.put("asOf",CUTOFF.atOffset(ZoneOffset.UTC));
            try(var connection=poolBean.getConnection()) {var source=new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true);var jdbc=new org.springframework.jdbc.core.JdbcTemplate(source);jdbc.execute("set work_mem='32MB'; set plan_cache_mode=force_custom_plan; set jit=off");String sql=new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);Files.write(out.resolve(annualQuery?"annual-explain.txt":"seven-explain.txt"),new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc).queryForList("explain(analyze,buffers,format text) "+sql,args,String.class));}
        }
        assertThat(evaluation.evidenceFailures()).as("Complete measurement accounting").isEmpty();
        assertThat(evaluation.safetyFailures()).as("Business safety and recovery; business acceptance remains pending").isEmpty();
    }
}
