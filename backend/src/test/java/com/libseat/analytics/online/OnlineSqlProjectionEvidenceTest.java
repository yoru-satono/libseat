package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class OnlineSqlProjectionEvidenceTest {
    final OnlineSqlProjectionBenchmarkTest benchmark=new OnlineSqlProjectionBenchmarkTest();
    @Test void incrementalSessionsTrialRequiresCombinedBaselineAndKeepsBothPlannerFactorsAtOne(){
        var trial=OnlineSqlProjectionBenchmarkTest.Projection.SESSIONS_ON_COMBINED;var quality=OnlineSqlProjectionBenchmarkTest.Projection.QUALITY_PARENT;
        assertThat(trial.recursiveFactor(false)).isEqualTo(1);assertThat(trial.recursiveFactor(true)).isEqualTo(1);
        assertThatCode(()->trial.verify(quality.after+trial.before,quality.after+trial.after)).doesNotThrowAnyException();
        assertThatThrownBy(()->trial.verify(trial.before,trial.after)).isInstanceOf(AssertionError.class);
        assertThatThrownBy(()->trial.verify(quality.after+trial.before,trial.after)).isInstanceOf(AssertionError.class);
    }
    @Test void combinedTrialRequiresTheQualityPredicateAndChangesOnlyItsOwnPlannerSetting(){
        var combo=OnlineSqlProjectionBenchmarkTest.Projection.QUALITY_AND_ESTIMATE;
        assertThat(combo.recursiveFactor(false)).isEqualTo(10);assertThat(combo.recursiveFactor(true)).isEqualTo(1);
        assertThat(OnlineSqlProjectionBenchmarkTest.Projection.QUALITY_PARENT.recursiveFactor(true)).isNull();
        assertThatThrownBy(()->combo.verify(combo.before,combo.before)).isInstanceOf(AssertionError.class);
        assertThatCode(()->combo.verify(combo.before,combo.after)).doesNotThrowAnyException();
    }
    @Test void quickMeasurementsRemainDiagnosticEvenWhenSampleCountsAreOverridden(){
        assertThat(OnlineSqlProjectionBenchmarkTest.measurementStatus(OnlineSqlProjectionBenchmarkTest.Profile.QUICK,3,5,30)).isEqualTo("DIAGNOSTIC");
        assertThat(OnlineSqlProjectionBenchmarkTest.measurementStatus(OnlineSqlProjectionBenchmarkTest.Profile.FULL,3,5,30)).isEqualTo("COMPLETE_AB_MEASUREMENT");
        assertThat(OnlineSqlProjectionBenchmarkTest.measurementStatus(OnlineSqlProjectionBenchmarkTest.Profile.FULL,2,2,5)).isEqualTo("DIAGNOSTIC");
    }
    @Test void bothProjectionTrialsRejectUnrelatedSqlChanges(){
        for(var projection:OnlineSqlProjectionBenchmarkTest.Projection.values()){
            String prefix="prefix "+(projection==OnlineSqlProjectionBenchmarkTest.Projection.SESSIONS_ON_COMBINED?OnlineSqlProjectionBenchmarkTest.Projection.QUALITY_PARENT.after:"");
            String baseline=prefix+projection.before+" suffix",candidate=prefix+projection.after+" suffix";
            assertThatCode(()->projection.verify(baseline,candidate)).doesNotThrowAnyException();
            assertThatThrownBy(()->projection.verify(baseline,candidate+" changed formula")).isInstanceOf(AssertionError.class);
        }
    }
    @Test void equivalenceIgnoresAggregateRowOrderAndPreservesDuplicateRows(){
        var a=benchmark.facts("{\"daily\":[{\"date\":null,\"seconds\":1},{\"date\":\"2026-12-06\",\"seconds\":2},{\"date\":null,\"seconds\":1}],\"issues\":[]}");
        var b=benchmark.facts("{\"issues\":[],\"daily\":[{\"seconds\":2,\"date\":\"2026-12-06\"},{\"seconds\":1,\"date\":null},{\"seconds\":1,\"date\":null}]}");
        assertThat(a).isEqualTo(b);
        assertThat(a).isNotEqualTo(benchmark.facts("{\"daily\":[{\"date\":null,\"seconds\":1},{\"date\":\"2026-12-06\",\"seconds\":2}],\"issues\":[]}"));
    }
    @Test void changedNumbersNullsAndQualityFactsCannotPassEquivalence(){
        String facts="{\"userCounts\":[{\"users\":800,\"date\":null}],\"issues\":[{\"code\":\"MISSING_CHECKIN\",\"count\":1}]}";
        var expected=benchmark.facts(facts);
        for(String changed:new String[]{facts.replace("800","801"),facts.replace("null","\"2026-12-06\""),facts.replace("MISSING_CHECKIN","MISSING_ROOT"),facts.replace("\"count\":1","\"count\":2")})assertThat(benchmark.facts(changed)).isNotEqualTo(expected);
    }
}
