package com.libseat.analytics.online;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** Test-only policy: measuring synthetic capacity cannot establish a business traffic SLO. */
final class AcceptancePolicy {
    static final String VERSION="capacity-v1";
    // Fixed before measurement, independently of earlier rejection rates.
    static final List<Integer> RATES=List.of(1,2,4,8);
    static final List<String> OPERATIONS=List.of("sevenDayDashboard","sevenDayComparison","ranking","hours","trends","process","report","annualDAY","annualWEEK","annualMONTH");
    static final List<String> WRITES=List.of("create","cancel","checkin","checkout","renew","checkoutRenewalRoot","joinWaitlist","releaseAndNotify","waitlistConfirm","reservationMatch");
    static final Set<String> CAPACITY_REJECTIONS=Set.of("ANALYTICS_BUSY","AI_OWNER_BUSY","AI_CONCURRENCY_LIMIT","BUSY");
    enum Profile { LEGACY_STRESS, CAPACITY;
        static Profile parse(String value){return value==null?LEGACY_STRESS:Profile.valueOf(value.toUpperCase(Locale.ROOT));}
    }
    record Evaluation(String measurementStatus,String businessAcceptanceStatus,boolean performanceGatePassed,
                      List<String> safetyFailures,List<String> evidenceFailures,List<String> latencyObservations) {}
    record Schedule(int rate,int seconds) {
        Schedule {if(!RATES.contains(rate) || seconds<=0)throw new IllegalArgumentException("Invalid capacity schedule");}
        int count(){return Math.multiplyExact(rate,seconds);}
        long interval(){return 1_000_000_000L/rate;}
        long due(long start,int tick){if(tick<0 || tick>=count())throw new IllegalArgumentException("Invalid tick");return Math.addExact(start,Math.multiplyExact(tick,interval()));}
        boolean late(long due,long now){return now-due>=interval();}
        long offeredFor(int operation){return count()/OPERATIONS.size()+(operation<count()%OPERATIONS.size()?1:0);}
    }
    /** Reserve a new evidence file before seeding; never replace an earlier run. */
    static Path reserveOutput(Path directory)throws IOException {
        Files.createDirectories(directory);
        return Files.createFile(directory.resolve("result.json"));
    }
    static List<String> phases(Profile profile){
        if(profile==Profile.LEGACY_STRESS)return List.of("writes","analysis","mixed");
        var names=new ArrayList<String>();names.add("writes");
        for(int rate:RATES)for(String mode:List.of("analysis","mixed"))names.add(mode+"@"+rate);
        return List.copyOf(names);
    }
    static double latencyLimit(String op){return op.startsWith("annual")?3000:op.equals("sevenDayDashboard") || op.equals("sevenDayComparison")?1000:Double.POSITIVE_INFINITY;}
    static Evaluation evaluate(JsonNode root,Profile profile,int warmup,int seconds){
        var safety=new ArrayList<String>();var invalid=new ArrayList<String>();var latency=new ArrayList<String>();
        var baseline=root.path("writes");
        for(String phase:phases(profile)){
            var data=root.path(phase);if(!data.isObject()){invalid.add(phase+":missing");continue;}
            var pool=data.path("pool");
            if(!pool.has("peakActive") || !pool.has("peakInflight"))invalid.add(phase+":resource_evidence");
            if(pool.path("peakActive").asInt()>2 || pool.path("peakInflight").asInt()>5)safety.add(phase+":resource_bound");
            if(!data.path("recovery").has("passed"))invalid.add(phase+":recovery_evidence");
            else if(!data.path("recovery").path("passed").asBoolean())safety.add(phase+":recovery");
            boolean writes=phase.equals("writes") || phase.startsWith("mixed");
            if(writes)for(String op:WRITES){
                var row=data.path(op);if(row.path("attempts").asLong()==0)invalid.add(phase+":"+op+":missing");
                if(row.path("errors").asLong()>0)safety.add(phase+":"+op+":business_error");
                if(phase.startsWith("mixed") && baseline.path(op).path("attempts").asLong()>0 && row.path("successful").path("p95Ms").asDouble()>baseline.path(op).path("successful").path("p95Ms").asDouble()*1.2)safety.add(phase+":"+op+":write_impact");
            }
            if(data.path("workflowSetup").path("errors").asLong()>0)safety.add(phase+":workflow_setup");
            if(phase.equals("writes"))continue;
            Schedule schedule=profile==Profile.CAPACITY?new Schedule(Integer.parseInt(phase.substring(phase.indexOf('@')+1)),seconds):null;
            for(int index=0;index<OPERATIONS.size();index++){
                String op=OPERATIONS.get(index);var row=data.path(op);
                long attempts=row.path("attempts").asLong(),errors=row.path("errors").asLong();
                long offered=schedule==null?attempts:row.path("offered").asLong();
                long dropped=schedule==null?0:row.path("driverDropped").asLong();
                if(offered<=0 || attempts<0 || dropped<0 || attempts+dropped!=offered || errors<0 || errors>attempts || row.path("successful").path("count").asLong()!=attempts-errors)invalid.add(phase+":"+op+":accounting");
                if(schedule!=null && offered!=schedule.offeredFor(index))invalid.add(phase+":"+op+":offered_schedule");
                long classified=0;
                for(var entry:row.path("failures").propertyStream().toList()){
                    long count=entry.getValue().asLong();classified+=count;
                    if(count<0)invalid.add(phase+":"+op+":negative_errors");
                    if(!CAPACITY_REJECTIONS.contains(entry.getKey()) && count>0)safety.add(phase+":"+op+":"+entry.getKey());
                }
                if(classified!=errors)invalid.add(phase+":"+op+":unclassified_errors");
                if(schedule!=null){
                    long driverCount=row.path("driverFailures").propertyStream().mapToLong(e->e.getValue().asLong()).sum();
                    if(driverCount!=dropped)invalid.add(phase+":"+op+":unclassified_driver_drops");
                }
                // Rejections remain errors/unserved requests, never successful latency samples.
                if(attempts>errors && row.path("successful").path("p95Ms").asDouble()>latencyLimit(op))latency.add(phase+":"+op+":successful_latency");
                if(row.path("all").path("p95Ms").asDouble()>latencyLimit(op))latency.add(phase+":"+op+":attempted_latency");
            }
        }
        boolean formal=warmup>=60 && seconds>=300;
        return new Evaluation(!invalid.isEmpty()?"INCOMPLETE":formal?"COMPLETE":"DIAGNOSTIC",
            "PENDING_CALIBRATION",false,List.copyOf(safety),List.copyOf(invalid),List.copyOf(latency));
    }
    /** Historical criterion kept separately, never a new business acceptance verdict. */
    static List<String> legacyFailures(JsonNode root){
        var failures=new ArrayList<String>();
        for(String mode:List.of("analysis","mixed"))for(String op:OPERATIONS){
            var row=root.path(mode).path(op);
            if(row.path("attempts").asLong()==0 || row.path("errors").asLong()>0)failures.add(mode+":"+op+":availability");
            if(row.path("successful").path("p95Ms").asDouble()>latencyLimit(op))failures.add(mode+":"+op+":latency");
        }
        for(String op:WRITES){
            var baseline=root.path("writes").path(op);var mixed=root.path("mixed").path(op);
            if(baseline.path("attempts").asLong()==0 || mixed.path("attempts").asLong()==0 || baseline.path("errors").asLong()>0 || mixed.path("errors").asLong()>0)failures.add("writes:"+op+":availability");
            if(mixed.path("successful").path("p95Ms").asDouble()>baseline.path("successful").path("p95Ms").asDouble()*1.2)failures.add("writes:"+op+":impact");
        }
        return List.copyOf(failures);
    }
}
