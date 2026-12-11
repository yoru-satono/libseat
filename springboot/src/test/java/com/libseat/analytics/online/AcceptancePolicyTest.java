package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class AcceptancePolicyTest {
    final ObjectMapper json=new ObjectMapper();
    ObjectNode fixture(AcceptancePolicy.Profile profile,int seconds){
        var root=json.createObjectNode();
        for(String phase:AcceptancePolicy.phases(profile)){
            var data=root.putObject(phase);data.putObject("pool").put("peakActive",2).put("peakInflight",5);
            data.putObject("recovery").put("passed",true);
            if(phase.equals("writes") || phase.startsWith("mixed"))for(String op:AcceptancePolicy.WRITES)row(data,op,20);
            if(phase.equals("writes"))continue;
            for(int index=0;index<AcceptancePolicy.OPERATIONS.size();index++){
                int count=profile==AcceptancePolicy.Profile.CAPACITY?(int)new AcceptancePolicy.Schedule(Integer.parseInt(phase.split("@")[1]),seconds).offeredFor(index):30;
                var row=row(data,AcceptancePolicy.OPERATIONS.get(index),count);
                if(profile==AcceptancePolicy.Profile.CAPACITY){row.put("offered",count).put("driverDropped",0);row.putObject("driverFailures");}
            }
        }
        return root;
    }
    ObjectNode row(ObjectNode data,String op,int count){
        var row=data.putObject(op).put("attempts",count).put("errors",0);
        row.putObject("failures");row.putObject("successful").put("count",count).put("p95Ms",100);
        row.putObject("all").put("p95Ms",100);return row;
    }
    ObjectNode row(ObjectNode root,String phase,String op){return (ObjectNode)root.path(phase).path(op);}
    void reject(ObjectNode row,String reason,int count){
        row.put("errors",count);((ObjectNode)row.path("failures")).put(reason,count);
        ((ObjectNode)row.path("successful")).put("count",row.path("attempts").asInt()-count);
    }
    @Test void evenPerfectFormalCapacityAndLegacyMeasurementsCannotEstablishBusinessAcceptance(){
        for(var profile:AcceptancePolicy.Profile.values()){
            var evaluation=AcceptancePolicy.evaluate(fixture(profile,300),profile,60,300);
            assertThat(evaluation.measurementStatus()).isEqualTo("COMPLETE");
            assertThat(evaluation.businessAcceptanceStatus()).isEqualTo("PENDING_CALIBRATION");
            assertThat(evaluation.performanceGatePassed()).isFalse();
            assertThat(evaluation.safetyFailures()).isEmpty();assertThat(evaluation.evidenceFailures()).isEmpty();
        }
    }
    @Test void allCapacityRejectionsRemainErrorsWithoutInventingAFailureRateCutoff(){
        var root=fixture(AcceptancePolicy.Profile.CAPACITY,300);
        for(String reason:AcceptancePolicy.CAPACITY_REJECTIONS){
            var row=row(root,"analysis@8","report");reject(row,reason,row.path("attempts").asInt());
            var evaluation=AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.CAPACITY,60,300);
            assertThat(evaluation.safetyFailures()).isEmpty();assertThat(evaluation.evidenceFailures()).isEmpty();
            assertThat(row.path("errors").asInt()).isEqualTo(row.path("attempts").asInt());
            assertThat(row.path("successful").path("count").asInt()).isZero();assertThat(evaluation.performanceGatePassed()).isFalse();
            ((ObjectNode)row.path("failures")).removeAll();
        }
    }
    @Test void timeoutUnavailableIncompleteStreamUnknownErrorAndDataQualityAreSafetyFailures(){
        for(String reason:List.of("ANALYTICS_TIMEOUT","ANALYTICS_UNAVAILABLE","SSE_INCOMPLETE","C0002","ANALYTICS_DATA_INVALID")){
            var root=fixture(AcceptancePolicy.Profile.CAPACITY,300);reject(row(root,"mixed@2","trends"),reason,1);
            var evaluation=AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.CAPACITY,60,300);
            assertThat(evaluation.safetyFailures()).contains("mixed@2:trends:"+reason);assertThat(evaluation.performanceGatePassed()).isFalse();
        }
    }
    @Test void writeSafetyResourceBoundsAndRecoveryStayHardRequirements(){
        var root=fixture(AcceptancePolicy.Profile.CAPACITY,300);
        reject(row(root,"mixed@1","create"),"ANALYTICS_BUSY",1);
        ((ObjectNode)row(root,"mixed@2","renew").path("successful")).put("p95Ms",121);
        ((ObjectNode)root.path("analysis@4").path("pool")).put("peakActive",3).put("peakInflight",6);
        ((ObjectNode)root.path("mixed@8").path("recovery")).put("passed",false);
        root.withObject("mixed@4").putObject("workflowSetup").put("errors",1);
        assertThat(AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.CAPACITY,60,300).safetyFailures()).contains(
            "mixed@1:create:business_error","mixed@2:renew:write_impact","analysis@4:resource_bound","mixed@8:recovery","mixed@4:workflow_setup");
    }
    @Test void offeredTrafficIncludesDriverSaturationAndMissedTicksAndCannotDisappear(){
        var root=fixture(AcceptancePolicy.Profile.CAPACITY,300);var row=row(root,"analysis@1","annualDAY");
        row.put("attempts",0).put("driverDropped",30);((ObjectNode)row.path("successful")).put("count",0);
        ((ObjectNode)row.path("driverFailures")).put("DRIVER_SATURATED",20).put("SCHEDULE_LATE",10);
        var evaluation=AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.CAPACITY,60,300);
        assertThat(evaluation.evidenceFailures()).isEmpty();assertThat(evaluation.performanceGatePassed()).isFalse();
        row.put("offered",29);
        assertThat(AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.CAPACITY,60,300).evidenceFailures()).contains(
            "analysis@1:annualDAY:accounting","analysis@1:annualDAY:offered_schedule");
    }
    @Test void missingPhasesMissingInstrumentationAndUnclassifiedErrorsInvalidateEvidence(){
        var root=fixture(AcceptancePolicy.Profile.CAPACITY,300);root.remove("analysis@2");
        ((ObjectNode)root.path("mixed@1")).remove("pool");((ObjectNode)root.path("mixed@1")).remove("recovery");
        row(root,"mixed@4","report").put("errors",1);
        var evaluation=AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.CAPACITY,60,300);
        assertThat(evaluation.measurementStatus()).isEqualTo("INCOMPLETE");
        assertThat(evaluation.evidenceFailures()).contains("analysis@2:missing","mixed@1:resource_evidence","mixed@1:recovery_evidence","mixed@4:report:unclassified_errors");
    }
    @Test void shortRunsAreDiagnosticAndLatencyReferencesAreNotLowered(){
        var root=fixture(AcceptancePolicy.Profile.CAPACITY,15);
        ((ObjectNode)row(root,"mixed@1","sevenDayComparison").path("successful")).put("p95Ms",1001);
        ((ObjectNode)row(root,"mixed@8","annualDAY").path("all")).put("p95Ms",3001);
        var evaluation=AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.CAPACITY,1,15);
        assertThat(evaluation.measurementStatus()).isEqualTo("DIAGNOSTIC");assertThat(evaluation.performanceGatePassed()).isFalse();
        assertThat(evaluation.latencyObservations()).contains("mixed@1:sevenDayComparison:successful_latency","mixed@8:annualDAY:attempted_latency");
    }
    @Test void historicalZeroRejectionVerdictRemainsSeparateAndFailed(){
        var root=fixture(AcceptancePolicy.Profile.LEGACY_STRESS,300);reject(row(root,"analysis","report"),"BUSY",1);
        assertThat(AcceptancePolicy.legacyFailures(root)).contains("analysis:report:availability");
        assertThat(AcceptancePolicy.evaluate(root,AcceptancePolicy.Profile.LEGACY_STRESS,60,300).performanceGatePassed()).isFalse();
    }
    @Test void geometricScheduleIsFixedOpenLoopAndNeverDependsOnCompletion(){
        assertThat(AcceptancePolicy.RATES).containsExactly(1,2,4,8);
        for(int rate:AcceptancePolicy.RATES){
            var schedule=new AcceptancePolicy.Schedule(rate,300);
            assertThat(schedule.count()).isEqualTo(rate*300);assertThat(schedule.due(123,1)).isEqualTo(123+1_000_000_000L/rate);
            assertThat(schedule.late(123,123+schedule.interval()-1)).isFalse();assertThat(schedule.late(123,123+schedule.interval())).isTrue();
        }
        assertThat(AcceptancePolicy.Profile.parse(null)).isEqualTo(AcceptancePolicy.Profile.LEGACY_STRESS);
        assertThatThrownBy(()->AcceptancePolicy.Profile.parse("normal")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new AcceptancePolicy.Schedule(3,300)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void outputReservationPreventsOverwritingHistoricalEvidence(@TempDir Path directory)throws Exception {
        var output=AcceptancePolicy.reserveOutput(directory);Files.writeString(output,"original failing evidence");
        assertThatThrownBy(()->AcceptancePolicy.reserveOutput(directory)).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(output)).isEqualTo("original failing evidence");
    }
}
