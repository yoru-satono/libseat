package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class OnlineRobustnessDatasetTest {
    @Test void usageExpectationsCountRootsAndActualCheckedInChildSegmentsWithoutMultiplyingRenewalRoots(){
        var small=new OnlineCandidateRobustnessTest.Dataset("small",25000,1);assertThat(small.roots()).isEqualTo(20000);assertThat(small.seconds()).isEqualTo(64800000);
        assertThat(new OnlineCandidateRobustnessTest.Dataset("large",200000,1).seconds()).isEqualTo(518400000);
        assertThat(new OnlineCandidateRobustnessTest.Dataset("deep4",100000,4).seconds()).isEqualTo(237600000);
        var deep=new OnlineCandidateRobustnessTest.Dataset("deep12",100000,12);assertThat(deep.checkedChildren()).isEqualTo(15992);assertThat(deep.seconds()).isEqualTo(232798800);
    }
    @Test void invalidDatasetsCannotSilentlyTruncateIntervalsOrGenerateInvalidDepths(){
        for(int depth:new int[]{0,7,1801})assertThatThrownBy(()->new OnlineCandidateRobustnessTest.Dataset("bad",100000,depth)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new OnlineCandidateRobustnessTest.Dataset("bad",1001,1)).isInstanceOf(IllegalArgumentException.class);
    }
}
