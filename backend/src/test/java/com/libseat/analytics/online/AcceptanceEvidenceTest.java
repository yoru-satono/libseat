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
}
