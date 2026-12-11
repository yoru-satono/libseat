package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Bounded SQL confirmation across sizes/depths; no application setting is changed. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_ONLINE_CANDIDATE_ROBUSTNESS",matches="true")
class OnlineCandidateRobustnessTest {
    record Dataset(String name,int segments,int depth){
        Dataset {if(segments<1000 || segments%50!=0 || depth<1 || 1800%depth!=0 || segments/5<depth)throw new IllegalArgumentException("Invalid robustness dataset");}
        int roots(){return segments*4/5;}
        int children(){return segments/5;}
        int childSeconds(){return 1800/depth;}
        long checkedChildren(){long n=0;for(int i=0;i<children();i++)if((i/depth)%10>=2)n++;return n;}
        long seconds(){return roots()*4L/5*3600+checkedChildren()*childSeconds();}
        long users(){return Math.min(roots(),1000)*4L/5;}
    }
    static final List<Dataset> CASES=List.of(new Dataset("small25k",25000,1),new Dataset("large200k",200000,1),new Dataset("deep4",100000,4),new Dataset("deep12",100000,12));
    static final List<String> QUERIES=List.of("comparison","annualDAY");
    final OnlineSqlProjectionBenchmarkTest helper=new OnlineSqlProjectionBenchmarkTest();
    void seed(OnlineFixture f,Dataset d){
        f.reset();
        f.writer.execute("insert into libraries(library_id,name) select md5('library-'||n)::uuid,'Library '||n from generate_series(0,9)n");
        f.writer.execute("insert into users(user_id,user_no,real_name,password_hash,email,status) select md5('user-'||n)::uuid,'u'||n,'fixture','fixture','u'||n||'@fixture.invalid','ACTIVE' from generate_series(0,999)n");
        f.writer.execute("insert into seats(seat_id,library_id,seat_no,floor,area,status) select md5('seat-'||n)::uuid,md5('library-'||(n%10))::uuid,'s'||n,n%5,'QUIET','AVAILABLE' from generate_series(0,999)n");
        f.writer.execute("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at) select md5('robust-root-'||n)::uuid,md5('user-'||(n%1000))::uuid,md5('seat-'||(n%1000))::uuid,date '2025-12-07'+(n%365),time '10:00',time '11:00',(case when n%10=0 then 'CANCELLED' when n%10=1 then 'NO_SHOW' else 'COMPLETED' end)::reservation_status,case when n%10>=2 then ((date '2025-12-07'+(n%365))+time '10:00') at time zone 'Asia/Shanghai' end,case when n%10>=2 then ((date '2025-12-07'+(n%365))+time '11:00') at time zone 'Asia/Shanghai' end from generate_series(0,"+(d.roots()-1)+")n");
        String start="time '11:00'+(n%"+d.depth()+")*interval '"+d.childSeconds()+" seconds'",end="time '11:00'+(n%"+d.depth()+"+1)*interval '"+d.childSeconds()+" seconds'";
        f.writer.execute("insert into reservations(reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at) select md5('robust-child-'||n)::uuid,case when n%"+d.depth()+"=0 then r.reservation_id else md5('robust-child-'||(n-1))::uuid end,r.user_id,r.seat_id,r.date,"+start+","+end+",r.status,case when r.checkin_at is not null then (r.date+("+start+")) at time zone 'Asia/Shanghai' end,case when r.completed_at is not null then (r.date+("+end+")) at time zone 'Asia/Shanghai' end from generate_series(0,"+(d.children()-1)+")n join reservations r on r.reservation_id=md5('robust-root-'||(n/"+d.depth()+"))::uuid");
        f.writer.execute("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at) select md5('robust-wait-'||n)::uuid,r.user_id,r.seat_id,r.date,time '10:00',time '11:00',(case when n%2=0 then 'CONVERTED' else 'EXPIRED' end)::waitlist_status,(r.date+time '11:00') at time zone 'Asia/Shanghai' from generate_series(0,"+(d.segments()/10-1)+")n join reservations r on r.reservation_id=md5('robust-root-'||n)::uuid");
        f.writer.execute("analyze");assertThat(f.writer.queryForObject("select count(*) from reservations",Long.class)).isEqualTo(d.segments());
    }
    Map<String,Object> verify(OnlineFixture f,Dataset d,Map<String,OnlineSqlProjectionBenchmarkTest.Variant> variants)throws Exception {
        var hashes=new TreeMap<String,Object>();
        for(String name:OnlineSqlProjectionBenchmarkTest.NAMES)for(boolean scoped:List.of(false,true)){
            var args=helper.args(name);args.put("hours",name.equals("annualDAY") || name.equals("dashboard"));
            if(scoped){args.put("library",f.writer.queryForObject("select md5('library-2')::uuid",UUID.class));args.put("floor",2);args.put("area","QUIET");}
            var text=helper.sql(f,variants.get("baseline"),args,false).result();var expected=helper.facts(text);
            for(var v:variants.entrySet())if(!v.getKey().equals("baseline"))assertThat(helper.facts(helper.sql(f,v.getValue(),args,false).result())).as(d.name()+":"+name+":"+v.getKey()+":"+scoped).isEqualTo(expected);
            hashes.put(name+":"+scoped,OnlineSqlProjectionBenchmarkTest.hash(helper.json.writeValueAsString(expected)));
            var tree=helper.json.readTree(text);assertThat(tree.path("issues").isEmpty()).isTrue();
            if(name.startsWith("annual") && !scoped){
                long roots=0,seconds=0,hours=0;for(var row:tree.path("daily")){roots+=row.path("roots").asLong();seconds+=row.path("seconds").asLong();}for(var row:tree.path("hours"))hours+=row.path("seconds").asLong();
                assertThat(roots).isEqualTo(d.roots());assertThat(seconds).isEqualTo(d.seconds());if(name.equals("annualDAY"))assertThat(hours).isEqualTo(seconds);
                assertThat(tree.path("userCounts").valueStream().anyMatch(x->x.path("library_id").isNull() && x.path("date").isNull() && x.path("bucket_date").isNull() && x.path("users").asLong()==d.users())).isTrue();
            }
        }
        return hashes;
    }
    Map<String,Object> adversarial(OnlineFixture f,Map<String,OnlineSqlProjectionBenchmarkTest.Variant> variants)throws Exception {
        seed(f,new Dataset("adversarial",1000,12));var args=helper.args("annualDAY");args.put("hours",true);var out=new TreeMap<String,Object>();
        for(String scenario:List.of("healthy","outsideWindow","cycle")){
            if(scenario.equals("outsideWindow")){f.writer.execute("update reservations set date=date+1 where reservation_id=md5('robust-child-35')::uuid");args.put("from",LocalDate.parse("2025-12-10"));args.put("to",LocalDate.parse("2025-12-10"));}
            if(scenario.equals("cycle")){f.writer.execute("update reservations set date=date-1 where reservation_id=md5('robust-child-35')::uuid");f.writer.execute("update reservations set parent_id=md5('robust-child-35')::uuid where reservation_id=md5('robust-root-2')::uuid");args=helper.args("annualDAY");args.put("hours",true);}
            Object expected=null;String text=null;
            for(var entry:variants.entrySet()){String current=helper.sql(f,entry.getValue(),args,false).result();Object facts=helper.facts(current);if(expected==null){expected=facts;text=current;}else assertThat(facts).as(scenario+":"+entry.getKey()).isEqualTo(expected);}
            var tree=helper.json.readTree(text);String required=scenario.equals("outsideWindow")?"CHAIN_IDENTITY_MISMATCH":"RENEWAL_CYCLE";
            if(!scenario.equals("healthy"))assertThat(tree.path("issues").valueStream().anyMatch(x->x.path("code").asString().equals(required) && x.path("count").asLong()>0)).isTrue();else assertThat(tree.path("issues").isEmpty()).isTrue();
            out.put(scenario,OnlineSqlProjectionBenchmarkTest.hash(helper.json.writeValueAsString(expected)));
        }
        return out;
    }
    Map<String,Object> measure(OnlineFixture f,OnlineSqlProjectionBenchmarkTest.Variant variant,int clients)throws Exception {
        var values=new ConcurrentHashMap<String,List<Double>>();for(String q:QUERIES)values.put(q,Collections.synchronizedList(new ArrayList<>()));long started=System.nanoTime();
        try(var jobs=Executors.newVirtualThreadPerTaskExecutor()){
            var barrier=new CyclicBarrier(clients);var futures=new ArrayList<Future<?>>();
            for(int n=0;n<clients;n++)futures.add(jobs.submit(()->{barrier.await();for(int sample=0;sample<3;sample++)for(String q:QUERIES)values.get(q).add(helper.sql(f,variant,helper.args(q),false).executeMs());return null;}));
            for(var job:futures)job.get();
        }
        var rows=new TreeMap<String,Object>();for(var e:values.entrySet()){assertThat(e.getValue()).hasSize(3*clients);rows.put(e.getKey(),Map.of("attempts",e.getValue().size(),"errors",0,"executeMs",List.copyOf(e.getValue()),"execute",helper.summary(e.getValue().stream().sorted().toList())));}
        return Map.of("queries",rows,"elapsedMs",(System.nanoTime()-started)/1e6);
    }
    @Test void confirm()throws Exception {
        Path out=Path.of(System.getenv().getOrDefault("LIBSEAT_ONLINE_CANDIDATE_ROBUSTNESS_OUTPUT","target/candidate-robustness-"+System.currentTimeMillis()));AcceptancePolicy.reserveOutput(out);
        String baseline=new org.springframework.core.io.ClassPathResource("analytics/online.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8),candidate=Files.readString(Path.of(Objects.requireNonNull(System.getenv("LIBSEAT_ONLINE_CANDIDATE_ROBUSTNESS_SQL"))));
        var q=OnlineSqlProjectionBenchmarkTest.Projection.QUALITY_PARENT;var s=OnlineSqlProjectionBenchmarkTest.Projection.SESSIONS;
        assertThat(baseline).containsOnlyOnce(q.before).containsOnlyOnce(s.before);assertThat(candidate).isEqualTo(baseline.replace(q.before,q.after).replace(s.before,s.after));
        Files.writeString(out.resolve("baseline.sql"),baseline);Files.writeString(out.resolve("candidate.sql"),candidate);
        var variants=new LinkedHashMap<String,OnlineSqlProjectionBenchmarkTest.Variant>();variants.put("baseline",new OnlineSqlProjectionBenchmarkTest.Variant(baseline,10));variants.put("candidate",new OnlineSqlProjectionBenchmarkTest.Variant(candidate,1));variants.put("candidateFactor10",new OnlineSqlProjectionBenchmarkTest.Variant(candidate,10));
        var result=new LinkedHashMap<String,Object>();result.put("profile","CANDIDATE_SIZE_DEPTH_CONFIRMATION");result.put("measurementStatus","INCOMPLETE");result.put("businessAcceptanceStatus","PENDING_CALIBRATION");result.put("performanceGatePassed",false);result.put("retirementEligible",false);result.put("startedAt",Instant.now());result.put("baselineHash",OnlineSqlProjectionBenchmarkTest.hash(baseline));result.put("candidateHash",OnlineSqlProjectionBenchmarkTest.hash(candidate));
        result.put("protocol",Map.of("datasets",CASES,"rounds",2,"warmupPerQuery",1,"samplesPerClientPerQuery",3,"clients",List.of(1,2),"queries",QUERIES,"statementTimeoutSeconds",5,"deepControl","identical candidate SQL with factor10; round2 reverses variant order"));
        result.put("variantFactors",Map.of("baseline",10,"candidate",1,"candidateFactor10",10));Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        var failures=new ArrayList<String>();
        try(var f=new OnlineFixture()){
            result.put("goldenEquivalence",helper.goldenEquivalence(f,variants.get("baseline"),variants.get("candidate")));result.put("adversarial",adversarial(f,variants));
            for(var dataset:CASES){
                var data=new LinkedHashMap<String,Object>();result.put(dataset.name(),data);String stage="seed";
                try{
                    seed(f,dataset);data.put("distribution",Map.of("segments",dataset.segments(),"roots",dataset.roots(),"depth",dataset.depth(),"childSeconds",dataset.childSeconds(),"expectedSeconds",dataset.seconds(),"expectedUsers",dataset.users()));
                    stage="factsBefore";data.put("factsBefore",verify(f,dataset,variants));
                    var names=new ArrayList<>(dataset.depth()>1?variants.keySet():List.of("baseline","candidate"));
                    for(int round=1;round<=2;round++){
                        if(round==2)Collections.reverse(names);
                        for(String name:names){
                            for(int clients:List.of(1,2)){
                                stage="round"+round+":"+name+"@"+clients;for(String query:QUERIES)helper.sql(f,variants.get(name),helper.args(query),false);
                                data.put(stage,measure(f,variants.get(name),clients));Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));System.out.println("CANDIDATE_ROBUSTNESS "+dataset.name()+":"+stage+" complete");
                            }
                            if(round==2){stage="explain:"+name;Files.writeString(out.resolve(dataset.name()+"-"+name+"-annualDAY.json"),helper.sql(f,variants.get(name),helper.args("annualDAY"),true).result());}
                        }
                    }
                    stage="factsAfter";data.put("factsAfter",verify(f,dataset,variants));assertThat(data.get("factsAfter")).isEqualTo(data.get("factsBefore"));data.put("status","DIAGNOSTIC");
                }catch(Exception|AssertionError failure){data.put("status","FAILED");data.put("failedStage",stage);data.put("failureType",failure.getClass().getSimpleName());failures.add(dataset.name()+":"+stage+":"+failure.getClass().getSimpleName());}
                assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));System.out.println("CANDIDATE_ROBUSTNESS "+dataset.name()+" status="+data.get("status"));
            }
        }
        result.put("failures",failures);result.put("measurementStatus",failures.isEmpty()?"DIAGNOSTIC":"DIAGNOSTIC_WITH_FAILURES");result.put("completedAt",Instant.now());Files.writeString(out.resolve("result.json"),helper.json.writerWithDefaultPrettyPrinter().writeValueAsString(result));assertThat(failures).isEmpty();
    }
}
