package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Fixed-cutoff aggregate snapshots only. Freshness semantics remain an open product constraint. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_PREAGGREGATION_SCREEN",matches="true")
class OnlinePreaggregationScreenTest {
    final OnlineSqlProjectionBenchmarkTest helper=new OnlineSqlProjectionBenchmarkTest();
    static final String LOOKUP="select payload::text from screening_snapshot where query_key=:queryKey and as_of=:asOf::timestamptz";
    String key(String sql,Map<String,Object> params){return OnlineSqlProjectionBenchmarkTest.hash(sql+helper.json.writeValueAsString(helper.canonical(params)));}
    Map<String,Object> cachedParams(String sql,Map<String,Object> params){var p=new HashMap<>(params);p.put("queryKey",key(sql,params));return p;}
    double refresh(OnlineFixture f,String text)throws Exception {
        long started=System.nanoTime();
        try(var c=f.writer.getDataSource().getConnection()){
            c.setAutoCommit(false);c.setTransactionIsolation(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
            try{
                var jdbc=new JdbcTemplate(new SingleConnectionDataSource(c,true));jdbc.execute("set local statement_timeout='5s';set local jit=off;set local work_mem='32MB';set local plan_cache_mode=force_custom_plan");
                var named=new NamedParameterJdbcTemplate(jdbc);
                for(String name:OnlineSqlProjectionBenchmarkTest.NAMES){
                    var args=helper.args(name);String payload=named.queryForObject(text,args,String.class);
                    jdbc.update("insert into screening_snapshot(query_key,as_of,payload) values(?,?,?::jsonb) on conflict(query_key) do update set as_of=excluded.as_of,payload=excluded.payload",key(text,args),args.get("asOf"),payload);
                }
                c.commit();
            }finally{c.rollback();}
        }
        return (System.nanoTime()-started)/1e6;
    }
    String cached(OnlineFixture f,String text,Map<String,Object> args)throws Exception {return helper.sql(f,LOOKUP,cachedParams(text,args),false).result();}
    Map<String,Object> verify(OnlineFixture f,String text)throws Exception {
        var hashes=new TreeMap<String,Object>();
        for(String name:OnlineSqlProjectionBenchmarkTest.NAMES){var args=helper.args(name);var expected=helper.facts(helper.sql(f,text,args,false).result());assertThat(helper.facts(cached(f,text,args))).as(name).isEqualTo(expected);hashes.put(name,OnlineSqlProjectionBenchmarkTest.hash(helper.json.writeValueAsString(expected)));}
        return hashes;
    }
    Map<String,Object> measure(OnlineFixture f,String text,int clients)throws Exception {
        var values=new ConcurrentHashMap<String,List<Double>>();for(String name:OnlineSqlProjectionBenchmarkTest.NAMES)values.put(name,Collections.synchronizedList(new ArrayList<>()));
        long started=System.nanoTime();
        try(var jobs=Executors.newVirtualThreadPerTaskExecutor()){
            var barrier=new CyclicBarrier(clients);var futures=new ArrayList<Future<?>>();
            for(int n=0;n<clients;n++)futures.add(jobs.submit(()->{barrier.await();for(int sample=0;sample<5;sample++)for(String name:OnlineSqlProjectionBenchmarkTest.NAMES){var execution=helper.sql(f,LOOKUP,cachedParams(text,helper.args(name)),false);values.get(name).add(execution.executeMs());}return null;}));
            for(var future:futures)future.get();
        }
        var result=new TreeMap<String,Object>();for(var e:values.entrySet()){assertThat(e.getValue()).hasSize(clients*5);result.put(e.getKey(),Map.of("attempts",e.getValue().size(),"errors",0,"execute",helper.summary(e.getValue().stream().sorted().toList()),"executeMs",List.copyOf(e.getValue())));}
        return Map.of("queries",result,"elapsedMs",(System.nanoTime()-started)/1e6);
    }
    @Test void screen()throws Exception {
        var out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_PREAGGREGATION_SCREEN_OUTPUT","target/preaggregation-screen-"+System.currentTimeMillis()));AcceptancePolicy.reserveOutput(out);
        String text=new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);Files.writeString(out.resolve("baseline.sql"),text);Files.writeString(out.resolve("lookup.sql"),LOOKUP);
        var result=new LinkedHashMap<String,Object>();result.put("profile","PREAGGREGATION_FIXED_SNAPSHOT_QUICK");result.put("measurementStatus","INCOMPLETE");result.put("startedAt",Instant.now());result.put("sqlHash",OnlineSqlProjectionBenchmarkTest.hash(text));result.put("businessAcceptanceStatus","PENDING_CALIBRATION");result.put("performanceGatePassed",false);result.put("retirementEligible",false);
        result.put("protocol",Map.of("rounds",2,"samplesPerClientPerQuery",5,"warmupPerQuery",2,"clients",List.of(1,2),"scope","exact SQL+all bindings+asOf key; whole-period user dedup preserved; no TTL accepted","freshnessAcceptance","PENDING"));
        Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        try(var f=new OnlineFixture()){
            OnlineAnalyticsBenchmarkTest.seed(f);f.writer.execute("create table screening_snapshot(query_key text primary key,as_of timestamptz not null,payload jsonb not null);grant select on screening_snapshot to online_test_reader");
            result.put("initialBuildMs",refresh(f,text));result.put("factsBefore",verify(f,text));
            for(int round=1;round<=2;round++)for(String variant:round==1?List.of("baseline","snapshot"):List.of("snapshot","baseline"))for(int clients:List.of(1,2)){
                String name="round"+round+":"+variant+"@"+clients;double build=variant.equals("snapshot")?refresh(f,text):0;
                for(String query:OnlineSqlProjectionBenchmarkTest.NAMES)for(int n=0;n<2;n++)if(variant.equals("snapshot"))cached(f,text,helper.args(query));else helper.sql(f,text,helper.args(query),false);
                var row=new LinkedHashMap<>(variant.equals("snapshot")?measure(f,text,clients):helper.measure(f,new OnlineSqlProjectionBenchmarkTest.Variant(text),clients,5));row.put("refreshMs",build);row.put("elapsedIncludingRefreshMs",build+((Number)row.get("elapsedMs")).doubleValue());result.put(name,row);
                Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));System.out.println("PREAGGREGATION_SCREEN "+name+" complete");
            }
            result.put("factsAfter",verify(f,text));assertThat(result.get("factsAfter")).isEqualTo(result.get("factsBefore"));
            for(String field:List.of("library","floor","area","hours","asOf","from")){
                var args=helper.args("annualDAY");args.put(field,switch(field){case "library"->UUID.randomUUID();case "floor"->1;case "area"->"DISCUSSION";case "hours"->true;case "from"->LocalDate.parse("2025-12-06");default->OnlineAcceptanceHarness.CUTOFF.plusNanos(1000).atOffset(ZoneOffset.UTC);});
                assertThatThrownBy(()->cached(f,text,args)).as("cache miss: "+field).isInstanceOf(org.springframework.dao.EmptyResultDataAccessException.class);
            }
            var args=helper.args("annualDAY");var before=helper.facts(cached(f,text,args));
            assertThat(f.writer.update("update reservations set status='CANCELLED' where reservation_id=md5('root-364')::uuid")).isEqualTo(1);
            var fresh=helper.facts(helper.sql(f,text,args,false).result());assertThat(fresh).isNotEqualTo(before);assertThat(helper.facts(cached(f,text,args))).isEqualTo(before);
            result.put("staleAfterSourceCorrection",true);result.put("correctionRefreshMs",refresh(f,text));assertThat(helper.facts(cached(f,text,args))).isEqualTo(fresh);result.put("correctAfterRefresh",true);
            var tree=helper.json.readTree(cached(f,text,args));assertThat(tree.path("userCounts").valueStream().anyMatch(r->r.path("library_id").isNull() && r.path("date").isNull() && r.path("bucket_date").isNull() && r.path("users").asLong()==800)).isTrue();
            result.put("cacheEntries",f.writer.queryForObject("select count(*) from screening_snapshot",Long.class));assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();
        }
        result.put("measurementStatus","DIAGNOSTIC");result.put("completedAt",Instant.now());Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));
    }
}
