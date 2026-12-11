package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AcceptanceEvidenceTest {
    @Test void fastFailuresCannotImproveSuccessfulLatencyAndAreCountedSeparately(){
        var samples=new OnlineAcceptanceBenchmarkTest.Samples();
        samples.values.add(new OnlineAcceptanceBenchmarkTest.Sample(1,false,"ANALYTICS_BUSY"));
        samples.values.add(new OnlineAcceptanceBenchmarkTest.Sample(400,true,""));
        samples.values.add(new OnlineAcceptanceBenchmarkTest.Sample(600,true,""));
        var result=new ObjectMapper().valueToTree(samples.summary());
        assertThat(result.path("attempts").asInt()).isEqualTo(3);assertThat(result.path("errors").asInt()).isEqualTo(1);
        assertThat(result.path("successful").path("p50Ms").asDouble()).isEqualTo(400);
        assertThat(result.path("successful").path("p95Ms").asDouble()).isEqualTo(600);
        assertThat(result.path("failures").path("ANALYTICS_BUSY").asInt()).isEqualTo(1);
    }
    @Test void driverDropsAndServerRejectionsBothRemainInTheOfferedTrafficDenominator(){
        var offers=new OnlineAcceptanceBenchmarkTest.Offers();offers.offered=4;
        offers.drop("DRIVER_SATURATED");offers.drop("SCHEDULE_LATE");
        var samples=new OnlineAcceptanceBenchmarkTest.Samples();
        samples.values.add(new OnlineAcceptanceBenchmarkTest.Sample(1,false,"ANALYTICS_BUSY"));
        samples.values.add(new OnlineAcceptanceBenchmarkTest.Sample(400,true,""));
        var row=new ObjectMapper().valueToTree(offers.summary(samples));
        assertThat(row.path("offered").asInt()).isEqualTo(4);assertThat(row.path("attempts").asInt()).isEqualTo(2);
        assertThat(row.path("errors").asInt()).isEqualTo(1);assertThat(row.path("driverDropped").asInt()).isEqualTo(2);
        assertThat(row.path("failureRate").asDouble()).isEqualTo(.5);assertThat(row.path("unservedRate").asDouble()).isEqualTo(.75);
        assertThat(row.path("successful").path("count").asInt()).isEqualTo(1);
    }
    @Test void structuredHttpAndSseReasonsRemainFailuresAndDoNotFallBackToUnclassifiedCodes(){
        var json=new ObjectMapper();
        assertThat(OnlineAcceptanceBenchmarkTest.failureReason(json.readTree("{\"code\":\"C0002\",\"reason\":\"AI_CONCURRENCY_LIMIT\"}"),"HTTP_503")).isEqualTo("AI_CONCURRENCY_LIMIT");
        for(String reason:List.of("ANALYTICS_BUSY","ANALYTICS_TIMEOUT","AI_OWNER_BUSY","AI_CONCURRENCY_LIMIT")) {
            String body="event:error\ndata:{\"code\":\"C0002\",\n"+"data:\"reason\":\""+reason+"\"}\n\n";
            assertThatThrownBy(()->OnlineAcceptanceBenchmarkTest.verifyTrendStream(body)).hasMessage(reason);
        }
        assertThatThrownBy(()->OnlineAcceptanceBenchmarkTest.verifyTrendStream("{\"code\":\"C0002\",\"reason\":\"AI_OWNER_BUSY\"}")).hasMessage("AI_OWNER_BUSY");
        String result="event:tool_result\ndata:{\"type\":\"queryTrends\"}\n\n";
        assertThatThrownBy(()->OnlineAcceptanceBenchmarkTest.verifyTrendStream(result)).hasMessage("SSE_INCOMPLETE");
        assertThatCode(()->OnlineAcceptanceBenchmarkTest.verifyTrendStream(result+"event: done\ndata:{}\n\n")).doesNotThrowAnyException();
    }
}
