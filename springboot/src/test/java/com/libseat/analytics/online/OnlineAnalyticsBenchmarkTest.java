package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import com.libseat.ai.analytics.AiAnalyticsAccess;
import com.libseat.dto.reservation.CreateReservationRequest;
import com.libseat.service.ReservationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.test.context.*;
import tools.jackson.databind.ObjectMapper;

/** Explicit, isolated load test. No daily business DB, HTTP service or model is used. */
@SpringBootTest(properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","analytics.enabled=false",
    "ai.enabled=false","ai.knowledge.enabled=false","logging.level.com.libseat=WARN"})
@ActiveProfiles("prod")
@Import(OnlineAnalyticsBenchmarkTest.Time.class)
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_BENCHMARK",matches="true")
class OnlineAnalyticsBenchmarkTest {
    static OnlineFixture f;
    static final Instant CUTOFF=Instant.parse("2026-12-07T01:00:00Z");
    @TestConfiguration static class Time { @Bean @Primary Clock benchmarkClock(){return Clock.fixed(CUTOFF,ZoneId.of("Asia/Shanghai"));} }
    @DynamicPropertySource static void props(DynamicPropertyRegistry r) {
        f=new OnlineFixture();r.add("spring.datasource.url",f.db::getJdbcUrl);r.add("spring.datasource.username",f.db::getUsername);r.add("spring.datasource.password",f.db::getPassword);
    }
    @Autowired ReservationService reservations;
    @Autowired AiAnalyticsAccess access;
    record Client(List<UUID> users,UUID seat) {}
    record Stats(long attempts,long errors,double p50Ms,double p95Ms,Map<String,Long> failures) {}
    static class Samples {
        final List<Double> durations=Collections.synchronizedList(new ArrayList<>());
        final ConcurrentMap<String,AtomicLong> failures=new ConcurrentHashMap<>();
        void record(double ms,Throwable error){durations.add(ms);if(error!=null)failures.computeIfAbsent(error instanceof com.libseat.exception.BusinessException e?e.getReason()==null?e.getErrorCode().name():e.getReason():error.getClass().getSimpleName(),k->new AtomicLong()).incrementAndGet();}
        Stats stats(){var sorted=durations.stream().sorted().toList();var counts=new TreeMap<String,Long>();failures.forEach((k,v)->counts.put(k,v.get()));return new Stats(sorted.size(),counts.values().stream().mapToLong(Long::longValue).sum(),percentile(sorted,.5),percentile(sorted,.95),counts);}
        static double percentile(List<Double> v,double p){return v.isEmpty()?0:v.get(Math.max(0,(int)Math.ceil(v.size()*p)-1));}
    }
    @AfterAll static void close(){if(f!=null)f.close();}
    @Test void isolatedHundredThousandRows() throws Exception {
        seed(); var service=f.service(Clock.fixed(CUTOFF,ZoneId.of("Asia/Shanghai")),access::requireAdmin);
        var clients=new ArrayList<Client>();
        for(int i=0;i<5;i++){
            UUID seat=UUID.randomUUID();var users=new ArrayList<UUID>();
            for(int n=0;n<64;n++) {UUID user=UUID.randomUUID();users.add(user);
                f.writer.update("insert into users(user_id,user_no,real_name,password_hash,email,status) values(?,?,'benchmark','fixture',?,'ACTIVE')",user,"bench-"+i+"-"+n,user+"@fixture.invalid");}
            f.writer.update("insert into seats(seat_id,library_id,seat_no,floor,area,status) select ?,library_id,?,0,'QUIET','AVAILABLE' from libraries order by library_id limit 1",seat,"writer-"+i);
            clients.add(new Client(List.copyOf(users),seat));
        }
        f.writer.update("insert into users(user_id,user_no,real_name,password_hash,email,role,status) values(?,'bench-admin','benchmark','fixture',?,'ADMIN','ACTIVE')",f.owner,f.owner+"@fixture.invalid");
        var results=new LinkedHashMap<String,Object>();
        results.put("environment",Map.of("java",System.getProperty("java.version"),"os",System.getProperty("os.name"),"processors",Runtime.getRuntime().availableProcessors(),"maxHeap",Runtime.getRuntime().maxMemory(),"postgres",f.writer.queryForObject("select version()",String.class),"cutoff",CUTOFF.toString()));
        results.put("distribution",f.writer.queryForMap("select count(*) segments,count(*) filter(where parent_id is null) roots,count(distinct user_id) users,count(distinct seat_id) seats,min(date)::text first_date,max(date)::text last_date from reservations"));
        var counts=new LinkedHashMap<String,Object>(); for(String name:List.of("waitlists","libraries")) counts.put(name,f.writer.queryForObject("select count(*) from "+name,Long.class));results.put("otherCounts",counts);
        results.put("annualGrain",System.getenv().getOrDefault("LIBSEAT_ONLINE_BENCHMARK_GRAIN","DAY"));
        results.put("readerSettings",new org.springframework.jdbc.core.JdbcTemplate(f.reader).queryForList("select name,setting,unit from pg_settings where name in('work_mem','statement_timeout','jit','plan_cache_mode') order by name"));
        results.put("dbSettings",f.writer.queryForList("select name,setting,unit from pg_settings where name in('shared_buffers','work_mem','max_connections','jit') order by name"));
        int warmup=Integer.parseInt(System.getenv().getOrDefault("LIBSEAT_ONLINE_WARMUP_SECONDS","60"));
        int seconds=Integer.parseInt(System.getenv().getOrDefault("LIBSEAT_ONLINE_SAMPLE_SECONDS","300"));
        results.put("warmupSeconds",warmup);results.put("sampleSeconds",seconds);results.put("cache","no application cache; warmed PostgreSQL buffers");
        Path out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_BENCHMARK_OUTPUT","target/online-analytics-benchmark"));Files.createDirectories(out);var json=new ObjectMapper();
        var modes=List.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_BENCHMARK_MODES","writes,analysis,mixed").split(","));
        if(modes.isEmpty() || !List.of("writes","analysis","mixed").containsAll(modes))throw new IllegalArgumentException("Invalid benchmark modes");
        results.put("modes",modes);results.put("startedAt",Instant.now().toString());
        for(String mode:modes) {
            f.writer.execute("delete from reservations where date=date '2026-12-07'");f.writer.execute("truncate notifications");
            run(mode,warmup,service,clients,false);results.put(mode,run(mode,seconds,service,clients,true));
            Files.writeString(out.resolve("result.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(results));
            System.out.println("ONLINE_BENCHMARK phase="+mode+" complete");
        }
        // Representative aggregate plan, using the exact SQL and bindings used by the service.
        var params=new HashMap<String,Object>();params.put("from",LocalDate.of(2025,12,7));params.put("to",LocalDate.of(2026,12,6));params.put("previousFrom",null);params.put("previousTo",null);params.put("library",null);params.put("floor",null);params.put("area",null);params.put("grain",System.getenv().getOrDefault("LIBSEAT_ONLINE_BENCHMARK_GRAIN","DAY").toLowerCase(Locale.ROOT));params.put("hours",false);params.put("asOf",CUTOFF.atOffset(ZoneOffset.UTC));
        String sql=new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var plan=new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(f.reader).queryForList("explain (analyze,buffers,format text) "+sql,params,String.class);
        Files.write(out.resolve("annual-explain.txt"),plan);
    }
    Map<String,Object> run(String mode,int seconds,OnlineAnalyticsService service,List<Client> clients,boolean measured) throws Exception {
        var samples=new ConcurrentHashMap<String,Samples>();
        var registry=(io.micrometer.core.instrument.MeterRegistry)f.reader.getMetricRegistry();
        var acquire=registry.find("hikaricp.connections.acquire").timer();
        long beforeCount=acquire==null?0:acquire.count();double beforeMillis=acquire==null?0:acquire.totalTime(TimeUnit.MILLISECONDS);
        var peakWaiting=new AtomicInteger();var peakActive=new AtomicInteger();
        long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(seconds);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs=new ArrayList<Future<?>>();
            jobs.add(pool.submit(()->{long next=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);while(System.nanoTime()<end){
                if(System.nanoTime()>=next){System.out.println("ONLINE_BENCHMARK mode="+mode+" measured="+measured+" attempts="+samples.values().stream().mapToInt(v->v.durations.size()).sum());next+=TimeUnit.SECONDS.toNanos(30);}
                var mx=f.reader.getHikariPoolMXBean();peakWaiting.accumulateAndGet(mx.getThreadsAwaitingConnection(),Math::max);peakActive.accumulateAndGet(mx.getActiveConnections(),Math::max);
                java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
            }}));
            if(!mode.equals("analysis")) for(var client:clients) jobs.add(pool.submit(()->{int iteration=0;
                while(System.nanoTime()<end){long start=System.nanoTime();Throwable failure=null;
                    try {UUID user=client.users().get(iteration++%client.users().size());var q=new CreateReservationRequest();q.setSeatId(client.seat());q.setDate(LocalDate.of(2026,12,7));q.setStartTime(LocalTime.of(10,0));q.setEndTime(LocalTime.of(11,0));
                        var created=reservations.createReservation(user,q);reservations.cancelReservation(user,created.id(),null);
                    }catch(Throwable e){failure=e;}
                    if(measured)samples.computeIfAbsent("createAndCancel",k->new Samples()).record((System.nanoTime()-start)/1e6,failure);
                    java.util.concurrent.locks.LockSupport.parkNanos(50_000_000);
                }
            }));
            if(!mode.equals("writes")) for(int i=0;i<5;i++) jobs.add(pool.submit(()->{
                int iteration=0;
                while(System.nanoTime()<end){boolean annual=(iteration++%2)==1;String key=annual?"annual":"sevenDayComparison";long start=System.nanoTime();Throwable failure=null;
                    try {var q=new Query(annual?LocalDate.of(2025,12,7):LocalDate.of(2026,11,30),LocalDate.of(2026,12,6),null,null,null,annual?Granularity.valueOf(System.getenv().getOrDefault("LIBSEAT_ONLINE_BENCHMARK_GRAIN","DAY")):Granularity.DAY);
                        if(annual)service.dashboard(f.owner,q,false);else service.compare(f.owner,q,null,null,null,Group.LIBRARY,null);
                    }catch(Throwable e){failure=e;}
                    if(measured)samples.computeIfAbsent(key,k->new Samples()).record((System.nanoTime()-start)/1e6,failure);
                    java.util.concurrent.locks.LockSupport.parkNanos(100_000_000);
                }
            }));
            for(var job:jobs)job.get();
        }
        var result=new TreeMap<String,Object>();samples.forEach((k,v)->result.put(k,v.stats()));
        var timer=registry.find("hikaricp.connections.acquire").timer();
        result.put("pool",Map.of("peakWaiters",peakWaiting.get(),"peakActive",peakActive.get(),"acquisitions",timer==null?0:timer.count()-beforeCount,
            "averageAcquireMs",timer==null?0:(timer.totalTime(TimeUnit.MILLISECONDS)-beforeMillis)/Math.max(1,timer.count()-beforeCount)));
        return result;
    }
    void seed() { seed(f); }
    static void seed(OnlineFixture f) {
        f.reset();
        f.writer.execute("insert into libraries(library_id,name) select md5('library-'||n)::uuid,'Library '||n from generate_series(0,9)n");
        f.writer.execute("insert into users(user_id,user_no,real_name,password_hash,email,status) select md5('user-'||n)::uuid,'u'||n,'fixture','fixture','u'||n||'@fixture.invalid','ACTIVE' from generate_series(0,999)n");
        f.writer.execute("insert into seats(seat_id,library_id,seat_no,floor,area,status) select md5('seat-'||n)::uuid,md5('library-'||(n%10))::uuid,'s'||n,n%5,'QUIET','AVAILABLE' from generate_series(0,999)n");
        f.writer.execute("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at) select md5('root-'||n)::uuid,md5('user-'||(n%1000))::uuid,md5('seat-'||(n%1000))::uuid,date '2025-12-07'+(n%365),time '10:00',time '11:00',(case when n%10=0 then 'CANCELLED' when n%10=1 then 'NO_SHOW' else 'COMPLETED' end)::reservation_status,case when n%10>=2 then ((date '2025-12-07'+(n%365))+time '10:00') at time zone 'Asia/Shanghai' end,case when n%10>=2 then ((date '2025-12-07'+(n%365))+time '11:00') at time zone 'Asia/Shanghai' end from generate_series(0,79999)n");
        f.writer.execute("insert into reservations(reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at) select md5('child-'||n)::uuid,reservation_id,user_id,seat_id,date,time '11:00',time '11:30',status,case when checkin_at is not null then (date+time '11:00') at time zone 'Asia/Shanghai' end,case when completed_at is not null then (date+time '11:30') at time zone 'Asia/Shanghai' end from generate_series(0,19999)n join reservations on reservation_id=md5('root-'||n)::uuid");
        f.writer.execute("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at) select md5('wait-'||n)::uuid,user_id,seat_id,date,time '10:00',time '11:00',(case when n%2=0 then 'CONVERTED' else 'EXPIRED' end)::waitlist_status,(date+time '11:00') at time zone 'Asia/Shanghai' from generate_series(0,9999)n join reservations on reservation_id=md5('root-'||n)::uuid");
        f.writer.execute("insert into system_rules(library_id) values(null)");
        f.writer.execute("analyze");
    }
}
