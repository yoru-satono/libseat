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
class OnlineAcceptanceBenchmarkTest {
    static OnlineFixture f;
    static final Instant CUTOFF=Instant.parse("2026-12-07T01:00:00Z");
    @TestConfiguration static class Time {@Bean @Primary Clock acceptanceClock(){return Clock.fixed(CUTOFF,ZoneId.of("Asia/Shanghai"));}}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
        f=new OnlineFixture();r.add("spring.datasource.url",f.db::getJdbcUrl);r.add("spring.datasource.username",f.db::getUsername);r.add("spring.datasource.password",f.db::getPassword);
        r.add("analytics.url",f.db::getJdbcUrl);r.add("analytics.user",()->"online_test_reader");r.add("analytics.password",()->"fixture-only");
    }
    @AfterAll static void close(){if(f!=null)f.close();}
    static class DiagnosticCapture {
        final java.util.concurrent.ConcurrentLinkedQueue<OnlineAnalyticsDiagnostics.Failure> failures=new java.util.concurrent.ConcurrentLinkedQueue<>();
        @org.springframework.context.event.EventListener void capture(OnlineAnalyticsDiagnostics.Failure failure){failures.add(failure);}
    }
    @TestConfiguration static class DiagnosticConfiguration {@Bean DiagnosticCapture diagnosticCapture(){return new DiagnosticCapture();}}
    @Autowired DiagnosticCapture diagnostics;
    @Autowired JwtService jwt;@Autowired UserRepository users;@Autowired AiAnalyticsTools tools;@Autowired MeterRegistry meters;
    @MockitoBean AiReportWriter writer;@MockitoBean AiGateway gateway;
    @LocalServerPort int port;
    final ObjectMapper json=new ObjectMapper();final HttpClient http=HttpClient.newHttpClient();
    final List<Client> clients=new ArrayList<>();final List<String> admins=new ArrayList<>();
    record Client(UUID user,UUID guest,UUID seat,String token,String guestToken) {}
    record Sample(double millis,boolean success,String reason) {}
    static class Samples {
        final List<Sample> values=Collections.synchronizedList(new ArrayList<>());
        void add(long start,Throwable error){values.add(new Sample((System.nanoTime()-start)/1e6,error==null,error==null?"":Objects.toString(error.getMessage(),error.getClass().getSimpleName())));}
        Map<String,Object> summary(){
            var all=values.stream().map(Sample::millis).sorted().toList();var good=values.stream().filter(Sample::success).map(Sample::millis).sorted().toList();var reasons=new TreeMap<String,Long>();
            values.stream().filter(s->!s.success()).forEach(s->reasons.merge(s.reason(),1L,Long::sum));
            return Map.of("attempts",all.size(),"errors",all.size()-good.size(),"failureRate",all.isEmpty()?0:(all.size()-good.size())/(double)all.size(),"failures",reasons,
                "all",Map.of("p50Ms",percentile(all,.5),"p95Ms",percentile(all,.95)),"successful",Map.of("count",good.size(),"p50Ms",percentile(good,.5),"p95Ms",percentile(good,.95)));
        }
        static double percentile(List<Double> v,double p){return v.isEmpty()?0:v.get(Math.max(0,(int)Math.ceil(v.size()*p)-1));}
    }
    static class Rejected extends RuntimeException {Rejected(String code){super(code);}}
    static String failureReason(JsonNode result,String fallback) {
        for(String field:List.of("reason","code"))if(result.path(field).isString() && !result.path(field).asString().isBlank())return result.path(field).asString();
        return fallback;
    }
    static void verifyTrendStream(String stream) {
        var parser=new ObjectMapper();boolean done=false,trend=false;
        if(stream.stripLeading().startsWith("{"))throw new Rejected(failureReason(parser.readTree(stream),"SSE_FAILED"));
        for(String block:stream.split("\\r?\\n\\r?\\n")) {
            String event="";var data=new StringBuilder();
            for(String line:block.split("\\r?\\n")){
                if(line.startsWith("event:"))event=line.substring(6).strip();
                else if(line.startsWith("data:"))data.append(line.substring(5)).append('\n');
            }
            if(event.equals("error"))throw new Rejected(failureReason(parser.readTree(data.toString()),"SSE_FAILED"));
            if(event.equals("done"))done=true;
            if(event.equals("tool_result") && parser.readTree(data.toString()).path("type").asString().equals("queryTrends"))trend=true;
        }
        if(!done || !trend)throw new Rejected("SSE_INCOMPLETE");
    }
    JsonNode request(String method,String path,Object body,String token)throws Exception {
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(15)).header("Authorization","Bearer "+token).header("Accept-Language","en-US").header("Content-Type","application/json");
        var r=http.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        var result=json.readTree(r.body());if(r.statusCode()!=200 || !result.path("code").asString().equals("00000"))throw new Rejected(failureReason(result,"HTTP_"+r.statusCode()));
        return result.path("data");
    }
    String token(UUID id){return jwt.generateAccessToken(users.findById(id).orElseThrow());}
    void seed(){
        OnlineAnalyticsBenchmarkTest.seed(f);
        f.writer.update("update waitlist_collection_config set started_at='2025-12-07T00:00:00+08:00'");
        f.writer.execute("insert into waitlist_events(waitlist_id,occurred_at,to_status,event_type) select waitlist_id,(date+time '08:00') at time zone 'Asia/Shanghai','WAITING','CREATED' from waitlists");
        f.writer.execute("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,offered_start_time,offered_end_time,notification_deadline) select waitlist_id,(date+time '08:10') at time zone 'Asia/Shanghai','WAITING','NOTIFIED','NOTIFIED','10:00','11:00',(date+time '08:15') at time zone 'Asia/Shanghai' from waitlists");
        f.writer.execute("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason,conversion_source) select waitlist_id,(date+time '08:12') at time zone 'Asia/Shanghai','NOTIFIED',status::text,'TERMINATED',case when status='CONVERTED' then 'CONVERTED' else 'OFFER_EXPIRED' end,case when status='CONVERTED' then case when row_number() over(order by waitlist_id)%3=0 then 'WAITLIST_CONFIRM' else 'RESERVATION_MATCH' end end from waitlists");
        for(int i=0;i<5;i++){
            UUID admin=UUID.nameUUIDFromBytes(("accept-admin-"+i).getBytes()),user=UUID.nameUUIDFromBytes(("accept-user-"+i).getBytes()),guest=UUID.nameUUIDFromBytes(("accept-guest-"+i).getBytes()),seat=UUID.nameUUIDFromBytes(("accept-seat-"+i).getBytes());
            for(var id:List.of(admin,user,guest))f.writer.update("insert into users(user_id,user_no,real_name,password_hash,email,role,status) values(?,?,'fixture','fixture',?,?::user_role,'ACTIVE')",id,id.toString().substring(0,20),id+"@fixture.invalid",id.equals(admin)?"ADMIN":"STUDENT");
            f.writer.update("insert into seats(seat_id,library_id,seat_no,floor,area,qr_token) select ?,library_id,?,0,'QUIET',? from libraries order by library_id limit 1",seat,"accept-"+i,seat.toString().replace("-","").repeat(2));
            clients.add(new Client(user,guest,seat,token(user),token(guest)));admins.add(token(admin));
        }
        when(writer.write(any(),any())).thenAnswer(call->{ReportContent.Document d=call.getArgument(0);return new AiReportWriter.Result(new ReportContent.Selection(List.of(d.facts().getFirst().id()),List.of(),List.of("REVIEW_DATA_QUALITY")),"fixture",1,1);});
        when(gateway.stream(any(AiGateway.Request.class))).thenAnswer(call->{AiGateway.Request r=call.getArgument(0);var facts=tools.trends(r.owner(),new AiAnalyticsTools.TrendQuery(LocalDate.of(2026,11,30),LocalDate.of(2026,12,6),null,null,null,AiAnalyticsTools.Metric.ROOT_RESERVATIONS));return Flux.just(new AiGateway.Chunk("",1,1,new AiQueryResult(UUID.randomUUID(),"queryTrends",Map.of(),OffsetDateTime.ofInstant(CUTOFF,ZoneOffset.UTC),facts)));});
        f.writer.execute("analyze");
    }
    final List<String> operations=AcceptancePolicy.OPERATIONS;
    void analysis(String op,String token)throws Exception {
        String dates="dateFrom=2026-11-30&dateTo=2026-12-06";
        switch(op){
            case "sevenDayDashboard"->request("GET","/admin/analytics/dashboard?"+dates,null,token);
            case "sevenDayComparison"->request("GET","/admin/analytics/comparison?"+dates,null,token);
            case "ranking"->request("GET","/admin/analytics/comparison?"+dates+"&compare=false&groupBy=LIBRARY&metric=CHECKED_IN_USERS",null,token);
            case "hours"->request("GET","/admin/analytics/dashboard?"+dates+"&includeHours=true",null,token);
            case "process"->request("GET","/admin/analytics/waitlist-process?"+dates,null,token);
            case "report"->{
                var task=request("POST","/admin/ai/reports",Map.of("requestId",UUID.randomUUID(),"weekStart","2026-11-30"),token);String path="/admin/ai/reports/"+task.path("id").asString();long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(65);
                while(task.path("status").asString().equals("GENERATING") && System.nanoTime()<until){Thread.sleep(20);task=request("GET",path,null,token);}
                if(!task.path("status").asString().equals("READY"))throw new Rejected(task.path("failureCode").asString("REPORT_TIMEOUT"));
                request("DELETE",path,null,token);
            }
            case "trends"->{
                var chat=request("POST","/admin/ai/conversations",null,token);String path="/admin/ai/conversations/"+chat.path("id").asString();
                var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path+"/messages")).timeout(Duration.ofSeconds(65)).header("Authorization","Bearer "+token).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"trends\"}"));
                String stream=http.send(b.build(),HttpResponse.BodyHandlers.ofString()).body();verifyTrendStream(stream);request("DELETE",path,null,token);
            }
            default->request("GET","/admin/analytics/dashboard?dateFrom=2025-12-07&dateTo=2026-12-06&granularity="+op.substring(6),null,token);
        }
    }
    interface Checked {void run()throws Exception;}
    void timed(Map<String,Samples> samples,String name,Checked action,boolean measured)throws Exception {long started=System.nanoTime();Throwable failure=null;try{action.run();}catch(Exception e){failure=e;}if(measured)samples.computeIfAbsent(name,k->new Samples()).add(started,failure);}
    Map<String,Object> slot(Client c,String start,String end){return Map.of("seatId",c.seat(),"date","2026-12-07","startTime",start,"endTime",end);}
    void writes(Client c,int iteration,Map<String,Samples> samples,boolean measured)throws Exception {
        try {
            switch(iteration%5){
                case 0->{final String[] id={null};timed(samples,"create",()->id[0]=request("POST","/reservations",slot(c,"10:00","11:00"),c.token()).path("id").asString(),measured);if(id[0]!=null)timed(samples,"cancel",()->request("DELETE","/reservations/"+id[0],null,c.token()),measured);}
                case 1->{var id=request("POST","/reservations",slot(c,"09:00","10:00"),c.token()).path("id").asString();timed(samples,"checkin",()->request("POST","/reservations/"+id+"/checkin",Map.of("qrToken",c.seat().toString().replace("-","").repeat(2)),c.token()),measured);timed(samples,"checkout",()->request("POST","/reservations/"+id+"/checkout",null,c.token()),measured);}
                case 2->{UUID id=UUID.randomUUID();f.writer.update("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status,checkin_at) values(?,?,?,'2026-12-07','08:40','09:10','CHECKED_IN','2026-12-07T08:40:00+08:00')",id,c.user(),c.seat());timed(samples,"renew",()->request("POST","/reservations/"+id+"/renew",Map.of("newEndTime","09:40"),c.token()),measured);timed(samples,"checkoutRenewalRoot",()->request("POST","/reservations/"+id+"/checkout",null,c.token()),measured);}
                default->{var blocker=request("POST","/reservations",slot(c,"10:00","11:00"),c.guestToken()).path("id").asString();final String[] wait={null};timed(samples,"joinWaitlist",()->wait[0]=request("POST","/waitlists",slot(c,"10:00","11:00"),c.token()).path("id").asString(),measured);timed(samples,"releaseAndNotify",()->request("DELETE","/reservations/"+blocker,null,c.guestToken()),measured);if(wait[0]!=null)timed(samples,iteration%5==3?"waitlistConfirm":"reservationMatch",()->{if(iteration%5==3)request("POST","/waitlists/"+wait[0]+"/convert",null,c.token());else request("POST","/reservations",slot(c,"10:00","11:00"),c.token());},measured);}
            }
        } catch(Exception setup){if(measured)samples.computeIfAbsent("workflowSetup",k->new Samples()).values.add(new Sample(0,false,setup.getMessage()));}
        finally {
            f.writer.update("delete from waitlists where user_id in (?,?)",c.user(),c.guest());
            f.writer.update("delete from reservations where user_id in (?,?)",c.user(),c.guest());
            f.writer.update("delete from notifications where user_id in (?,?)",c.user(),c.guest());
        }
    }
    static class Offers {
        int offered;
        final Map<String,Integer> dropped=new TreeMap<>();
        void drop(String reason){dropped.merge(reason,1,Integer::sum);}
        Map<String,Object> summary(Samples samples){
            var row=new TreeMap<String,Object>(samples.summary());
            int missing=dropped.values().stream().mapToInt(Integer::intValue).sum();
            row.put("offered",offered);row.put("driverDropped",missing);row.put("driverFailures",Map.copyOf(dropped));
            row.put("unservedRate",offered==0?0:(missing+((Number)row.get("errors")).longValue())/(double)offered);
            return row;
        }
    }
    int inflight(){var gauge=meters.find("libseat.analytics.inflight").gauge();if(gauge==null)throw new IllegalStateException("Missing inflight gauge");return (int)gauge.value();}
    Map<String,Object> recovery()throws Exception {
        long started=System.nanoTime(),deadline=started+TimeUnit.SECONDS.toNanos(5);
        while((poolBean.getHikariPoolMXBean().getActiveConnections()!=0 || inflight()!=0) && System.nanoTime()<deadline)Thread.sleep(10);
        boolean drained=poolBean.getHikariPoolMXBean().getActiveConnections()==0 && inflight()==0;
        String error="";try{request("GET","/admin/analytics/filters",null,admins.getFirst());}catch(Exception e){error=Objects.toString(e.getMessage(),e.getClass().getSimpleName());}
        return Map.of("passed",drained && error.isEmpty() && poolBean.getHikariPoolMXBean().getActiveConnections()==0 && inflight()==0,
            "drained",drained,"probeError",error,"elapsedMs",(System.nanoTime()-started)/1e6);
    }
    Map<String,Map<String,Number>> stageSnapshot(){
        var result=new TreeMap<String,Map<String,Number>>();
        for(var timer:meters.find("libseat.analytics.stage.duration").timers())result.put(timer.getId().getTags().toString(),Map.of("count",timer.count(),"totalMs",timer.totalTime(TimeUnit.MILLISECONDS)));
        return result;
    }
    Map<String,Object> stageDelta(Map<String,Map<String,Number>> before){
        var result=new TreeMap<String,Object>();stageSnapshot().forEach((key,row)->{
            var old=before.get(key);long count=row.get("count").longValue()-(old==null?0:old.get("count").longValue());
            double total=row.get("totalMs").doubleValue()-(old==null?0:old.get("totalMs").doubleValue());
            if(count>0)result.put(key,Map.of("count",count,"totalMs",total,"averageMs",total/count));
        });return result;
    }
    Map<String,Object> run(String mode,int rate,int seconds,boolean measured)throws Exception {
        var stagesBefore=stageSnapshot();var failuresBefore=diagnostics.failures.size();
        var samples=new ConcurrentHashMap<String,Samples>();var offered=new TreeMap<String,Offers>();
        long started=System.nanoTime(),until=started+TimeUnit.SECONDS.toNanos(seconds);var monitoring=new AtomicBoolean(true);
        var peak=new AtomicInteger();var waiters=new AtomicInteger();var peakInflight=new AtomicInteger();
        var acquire=meters.find("hikaricp.connections.acquire").tag("pool","libseat-online-analytics").timer();long count=acquire==null?0:acquire.count();double elapsed=acquire==null?0:acquire.totalTime(TimeUnit.MILLISECONDS);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var monitor=executor.submit(()->{long next=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);while(monitoring.get()){
                var mx=poolBean.getHikariPoolMXBean();if(mx!=null){peak.accumulateAndGet(mx.getActiveConnections(),Math::max);waiters.accumulateAndGet(mx.getThreadsAwaitingConnection(),Math::max);}
                peakInflight.accumulateAndGet(inflight(),Math::max);
                if(System.nanoTime()>next){System.out.println("ONLINE_ACCEPTANCE "+mode+" rate="+rate+" measured="+measured+" samples="+samples.values().stream().mapToInt(v->v.values.size()).sum());next+=TimeUnit.SECONDS.toNanos(30);}
                java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
            }});
            try {
                var jobs=new ArrayList<Future<?>>();
                if(!mode.equals("analysis"))for(var c:clients)jobs.add(executor.submit(()->{for(int n=0;System.nanoTime()<until;n++){writes(c,n,samples,measured);Thread.sleep(50);}return null;}));
                if(!mode.equals("writes")){
                    if(rate==0)for(int i=0;i<5;i++){final int worker=i;jobs.add(executor.submit(()->{for(int n=worker;System.nanoTime()<until;n++){String op=operations.get(n%operations.size());timed(samples,op,()->analysis(op,admins.get(worker)),measured);Thread.sleep(100);}return null;}));}
                    else {
                        var available=new ArrayBlockingQueue<Integer>(5);for(int i=0;i<5;i++)available.add(i);
                        var schedule=new AcceptancePolicy.Schedule(rate,seconds);
                        for(int tick=0;tick<schedule.count();tick++){
                            String op=operations.get(tick%operations.size());var ledger=offered.computeIfAbsent(op,k->new Offers());
                            long due=schedule.due(started,tick),remaining;
                            while((remaining=due-System.nanoTime())>0)TimeUnit.NANOSECONDS.sleep(remaining);
                            ledger.offered++;
                            // No catch-up bursts and no hidden queue: every scheduled request is accounted for.
                            if(schedule.late(due,System.nanoTime())){ledger.drop("SCHEDULE_LATE");continue;}
                            Integer worker=available.poll();if(worker==null){ledger.drop("DRIVER_SATURATED");continue;}
                            jobs.add(executor.submit(()->{
                                Throwable failure=null;try{analysis(op,admins.get(worker));}catch(Exception e){failure=e;}
                                finally{if(measured)samples.computeIfAbsent(op,k->new Samples()).add(due,failure);available.add(worker);}
                            }));
                        }
                    }
                }
                for(var job:jobs)job.get();
                long remaining=until-System.nanoTime();if(remaining>0)TimeUnit.NANOSECONDS.sleep(remaining);
            } finally {monitoring.set(false);monitor.get();}
        }
        var result=new TreeMap<String,Object>();samples.forEach((k,v)->result.put(k,v.summary()));
        if(rate>0 && measured)offered.forEach((k,v)->result.put(k,v.summary(samples.getOrDefault(k,new Samples()))));
        result.put("pool",Map.of("peakActive",peak.get(),"peakInflight",peakInflight.get(),"peakWaiters",waiters.get(),"acquisitions",acquire==null?0:acquire.count()-count,"averageAcquireMs",acquire==null?0:(acquire.totalTime(TimeUnit.MILLISECONDS)-elapsed)/Math.max(1,acquire.count()-count)));
        if(rate>0 && measured){
            long drops=offered.values().stream().flatMap(v->v.dropped.values().stream()).mapToLong(Integer::longValue).sum();
            result.put("load",Map.of("offeredRatePerSecond",rate,"scheduledRequests",rate*seconds,"driverLimited",drops>0,
                "driverDropped",drops,"elapsedSeconds",(System.nanoTime()-started)/1e9));
        }
        result.put("stageTimers",stageDelta(stagesBefore));
        result.put("diagnosticFailures",diagnostics.failures.stream().skip(failuresBefore).toList());
        result.put("recovery",recovery());return result;
    }
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("onlineAnalyticsDataSource") com.zaxxer.hikari.HikariDataSource poolBean;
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
