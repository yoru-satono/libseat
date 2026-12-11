package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.sql.Connection;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Real SQL, controlled dispatcher prototype; this does not replace the HTTP capacity protocol. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_SCHEDULING_SCREEN",matches="true")
class OnlineSchedulingScreenTest {
    static final List<String> ORDER=List.of("dashboard","comparison","dashboard","comparison","dashboard","comparison","dashboard","annualDAY","annualWEEK","annualMONTH");
    static final long AGING=TimeUnit.MILLISECONDS.toNanos(500),BUDGET=TimeUnit.SECONDS.toNanos(1);
    record Ticket(boolean shortQuery,long arrived) {}
    record Lease(Connection connection,double waitedMs) {}
    static final class Busy extends Exception {}
    static Ticket choose(List<Ticket> pending,boolean priority,long now){
        if(pending.isEmpty())return null;
        if(!priority)return pending.getFirst();
        for(var ticket:pending)if(now-ticket.arrived()>=AGING)return ticket;
        for(var ticket:pending)if(ticket.shortQuery())return ticket;
        return pending.getFirst();
    }
    static class Dispatcher {
        final boolean priority;final ArrayDeque<Connection> free=new ArrayDeque<>();final List<Ticket> pending=new ArrayList<>();int peakRunning,peakWaiting;
        Dispatcher(boolean priority,Connection one,Connection two){this.priority=priority;free.add(one);free.add(two);}
        synchronized Lease acquire(boolean shortQuery)throws Exception {
            long started=System.nanoTime(),deadline=started+BUDGET;var ticket=new Ticket(shortQuery,started);pending.add(ticket);peakWaiting=Math.max(peakWaiting,pending.size());
            try{
                while(free.isEmpty() || choose(pending,priority,System.nanoTime())!=ticket){long left=deadline-System.nanoTime();if(left<=0)throw new Busy();TimeUnit.NANOSECONDS.timedWait(this,left);}
                if(System.nanoTime()>deadline)throw new Busy();
                var c=free.removeFirst();peakRunning=Math.max(peakRunning,2-free.size());return new Lease(c,(System.nanoTime()-started)/1e6);
            }finally{pending.removeIf(x->x==ticket);notifyAll();}
        }
        synchronized void release(Connection c){free.addLast(c);notifyAll();}
    }
    record Observation(double totalMs,double waitedMs,boolean success,String reason) {}
    static class Ledger {
        int offered,dropped,late,saturated;final List<Observation> values=Collections.synchronizedList(new ArrayList<>());
        Map<String,Object> summary(){
            var good=values.stream().filter(Observation::success).toList();var failures=new TreeMap<String,Long>();values.stream().filter(x->!x.success()).forEach(x->failures.merge(x.reason(),1L,Long::sum));
            return Map.of("offered",offered,"attempts",values.size(),"errors",values.size()-good.size(),"driverDropped",dropped,"unservedRate",(dropped+values.size()-good.size())/(double)offered,
                "failures",failures,"successfulLatency",stats(good.stream().map(Observation::totalMs).toList()),"successfulWait",stats(good.stream().map(Observation::waitedMs).toList()),"observations",List.copyOf(values),"driverFailures",Map.of("SCHEDULE_LATE",late,"DRIVER_SATURATED",saturated));
        }
    }
    static Map<String,Object> stats(List<Double> values){var v=values.stream().sorted().toList();return Map.of("count",v.size(),"p50Ms",OnlineAcceptanceHarness.Samples.percentile(v,.5),"p95Ms",OnlineAcceptanceHarness.Samples.percentile(v,.95));}
    final OnlineSqlProjectionBenchmarkTest helper=new OnlineSqlProjectionBenchmarkTest();
    Map<String,Object> run(OnlineFixture f,String text,boolean priority,int seconds)throws Exception {
        var ledgers=new TreeMap<String,Ledger>();for(String name:ORDER)ledgers.putIfAbsent(name,new Ledger());var clients=new Semaphore(5);long started=System.nanoTime();int ticks=seconds*8;
        Map<String,Object> resources;
        // Both policies lease the same two real connections; their only waiting stage has a 1s budget.
        try(var one=f.reader.getConnection();var two=f.reader.getConnection();var jobs=Executors.newVirtualThreadPerTaskExecutor()){
            var dispatcher=new Dispatcher(priority,one,two);var futures=new ArrayList<Future<?>>();
            for(int tick=0;tick<ticks;tick++){
                long due=started+tick*125_000_000L,left;while((left=due-System.nanoTime())>0)TimeUnit.NANOSECONDS.sleep(left);
                String name=ORDER.get(tick%ORDER.size());var ledger=ledgers.get(name);ledger.offered++;
                if(System.nanoTime()-due>=125_000_000L){ledger.dropped++;ledger.late++;continue;}
                if(!clients.tryAcquire()){ledger.dropped++;ledger.saturated++;continue;}
                futures.add(jobs.submit(()->{
                    Lease lease=null;String error="";double wait=0;long began=System.nanoTime();
                    try{lease=dispatcher.acquire(!name.startsWith("annual"));wait=lease.waitedMs();helper.onConnection(lease.connection(),new OnlineSqlProjectionBenchmarkTest.Variant(text),helper.args(name),false);}
                    catch(Exception e){if(lease==null)wait=(System.nanoTime()-began)/1e6;error=e instanceof Busy?"DISPATCH_BUSY":e.getClass().getSimpleName();}
                    finally{if(lease!=null)dispatcher.release(lease.connection());clients.release();ledger.values.add(new Observation((System.nanoTime()-due)/1e6,wait,error.isEmpty(),error));}
                }));
            }
            for(var future:futures)future.get();
            assertThat(dispatcher.pending).isEmpty();assertThat(dispatcher.free).hasSize(2);assertThat(dispatcher.peakRunning).isLessThanOrEqualTo(2);assertThat(clients.availablePermits()).isEqualTo(5);
            resources=Map.of("peakRunning",dispatcher.peakRunning,"peakWaiting",dispatcher.peakWaiting,"clientLimit",5,"connectionLimit",2);
        }
        assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();assertThat(new org.springframework.jdbc.core.JdbcTemplate(f.reader).queryForObject("select true",Boolean.class)).isTrue();
        var rows=new TreeMap<String,Object>();for(var e:ledgers.entrySet()){
            var x=e.getValue();assertThat(x.offered).isEqualTo(x.values.size()+x.dropped);assertThat(x.values.stream().filter(v->!v.success()).map(Observation::reason)).allMatch("DISPATCH_BUSY"::equals);rows.put(e.getKey(),x.summary());
        }
        return Map.of("queries",rows,"resources",resources,"recovery",true,"elapsedMs",(System.nanoTime()-started)/1e6);
    }
    @Test void screen()throws Exception {
        Path out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_SCHEDULING_SCREEN_OUTPUT","target/scheduling-screen-"+System.currentTimeMillis()));AcceptancePolicy.reserveOutput(out);
        String text=new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);Files.writeString(out.resolve("baseline.sql"),text);
        var result=new LinkedHashMap<String,Object>();result.put("profile","SCHEDULING_PROTOTYPE_QUICK");result.put("measurementStatus","INCOMPLETE");result.put("startedAt",Instant.now());result.put("sqlHash",OnlineSqlProjectionBenchmarkTest.hash(text));
        result.put("businessAcceptanceStatus","PENDING_CALIBRATION");result.put("performanceGatePassed",false);result.put("retirementEligible",false);
        result.put("protocol",Map.of("rounds",2,"warmupSeconds",5,"sampleSeconds",20,"rate",8,"order",ORDER,"connectionLimit",2,"clientLimit",5,"waitBudgetMs",1000,"agingMs",500,"scope","real SQL; FIFO versus short-first prototype; not HTTP/native Hikari scheduling"));
        Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        try(var f=new OnlineFixture()){
            OnlineAnalyticsBenchmarkTest.seed(f);var variant=new OnlineSqlProjectionBenchmarkTest.Variant(text);
            result.put("facts",helper.equivalence(f,variant,variant));
            for(int round=1;round<=2;round++)for(boolean priority:round==1?List.of(false,true):List.of(true,false)){
                String key="round"+round+":"+(priority?"shortFirst":"fifo");run(f,text,priority,5);result.put(key,run(f,text,priority,20));
                Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));System.out.println("SCHEDULING_SCREEN "+key+" complete");
            }
        }
        result.put("measurementStatus","DIAGNOSTIC");result.put("completedAt",Instant.now());Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));
    }
}
