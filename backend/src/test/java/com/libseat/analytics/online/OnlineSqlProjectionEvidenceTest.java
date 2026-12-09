package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;

class OnlineSqlProjectionEvidenceTest {
    final OnlineSqlProjectionBenchmarkTest benchmark=new OnlineSqlProjectionBenchmarkTest();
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
