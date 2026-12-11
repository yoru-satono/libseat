package com.libseat.ai.analytics;

import static org.assertj.core.api.Assertions.*;
import com.libseat.ai.AiQueryResult;
import com.libseat.common.Messages;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class AiAnalyticsAnswerTest {
    final ObjectMapper json=new ObjectMapper();
    AiQueryResult trend(String date,String cutoff){
        var data=json.readTree("""
            {"kind":"TREND","metric":"CHECKED_IN_USERS","metadata":{"asOf":"%s","queriedAt":"%s"},
             "filter":{"libraryName":"A","floor":0,"area":"QUIET"},"period":{"dateFrom":"%s","dateTo":"%s"},
             "validSampleCount":7,"reasonCodes":[],"facts":[{"id":"T_CHECKED_IN_USERS_MAXIMUM","text":"Maximum: 3"}]}
            """.formatted(cutoff,Instant.now(),date,date));
        return new AiQueryResult(UUID.randomUUID(),"queryTrends",Map.of(),OffsetDateTime.now(),data);
    }
    @Test void everyScopeAndCutoffKeepsItsIdentityWhileExactRepeatedFactsAreDeduplicated(){
        var a=trend("2026-11-19","2026-11-23T00:00:00Z");var duplicate=trend("2026-11-19","2026-11-23T00:00:00Z");
        var b=trend("2026-11-20","2026-11-23T00:00:00Z");var later=trend("2026-11-19","2026-11-23T01:00:00Z");
        var text=Messages.withLocale(Locale.US,()->AiAnalyticsAnswer.render(List.of(a,duplicate,b,later)));
        assertThat(text).contains(a.id().toString(),b.id().toString(),later.id().toString(),"A · 0 · QUIET","CHECKED_IN_USERS","T_CHECKED_IN_USERS_MAXIMUM","2026-11-20","2026-11-23T01:00:00Z").doesNotContain(duplicate.id().toString());
        assertThat(text.split("Maximum: 3",-1)).hasSize(4);
    }
}
