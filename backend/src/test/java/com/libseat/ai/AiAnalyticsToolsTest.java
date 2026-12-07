package com.libseat.ai;

import com.libseat.ai.analytics.AiAnalyticsTools;
import com.libseat.entity.UserRole;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiAnalyticsToolsTest {
    final AiAnalyticsTools tools=mock(AiAnalyticsTools.class);final UUID owner=UUID.randomUUID();
    AiToolExecution execution(AiConversations.Purpose purpose,UserRole role){return new AiToolExecution(new AiGateway.Request(owner,List.of(),() -> true,role,null,null,List.of(),purpose),() -> true,r -> {},Clock.systemUTC(),new SimpleMeterRegistry());}
    @Test void comparisonReasonsDescribeUnavailableValues() {
        var metric = AiAnalyticsTools.Metric.ROOT_RESERVATIONS;
        var current = Map.<String, Object>of("rootReservationCount", 2);
        assertThat(AiAnalyticsTools.change(current, Map.of("rootReservationCount", 1), metric))
                .doesNotContainKey("reasonCode");
        assertThat(AiAnalyticsTools.change(current, Map.of("rootReservationCount", 0), metric))
                .containsEntry("reasonCode", "ZERO_BASELINE")
                .containsEntry("relativeChange", null);
        assertThat(AiAnalyticsTools.change(Map.of(), Map.of(), AiAnalyticsTools.Metric.NO_SHOW_RATE))
                .containsEntry("reasonCode", "ZERO_DENOMINATOR")
                .containsEntry("delta", null);
    }

    @Test void onlyAnalyticsModeAdminsReceiveFourReadTools(){
        var callbacks=execution(AiConversations.Purpose.ANALYTICS,UserRole.ADMIN).analyticsCallbacks(tools);
        assertThat(callbacks).extracting(c -> c.getToolDefinition().name()).containsExactly("getAnalyticsFilters","queryMetrics","comparePeriods","getPublicationStatus");
        assertThat(execution(AiConversations.Purpose.PERSONAL,UserRole.ADMIN).analyticsCallbacks(tools)).isEmpty();
        assertThat(execution(AiConversations.Purpose.ANALYTICS,UserRole.STUDENT).analyticsCallbacks(tools)).isEmpty();
    }
    @Test void injectedIdentitySqlAndUnknownEnumsAreRejectedBeforeExecution(){
        var execution=execution(AiConversations.Purpose.ANALYTICS,UserRole.ADMIN);var query=execution.analyticsCallbacks(tools).get(1);var context=new ToolContext(Map.of(AiToolExecution.CONTEXT_KEY,execution));var json=new ObjectMapper();
        for(String input:List.of("{\"userId\":\""+owner+"\"}","{\"sql\":\"delete from dim.library\"}","{\"metric\":\"ANY_SQL\"}","{\"groupBy\":\"USER\"}"))
            assertThat(json.readTree(query.call(input,context)).path("code").asString()).isEqualTo("A0400");
        verify(tools).online();
        verifyNoMoreInteractions(tools);
        assertThatThrownBy(() -> query.call("{}")).isInstanceOf(IllegalStateException.class);
    }
    @Test void identityIsServerOwnedAndReturnedFactsAreNotModelParameters(){
        var execution=execution(AiConversations.Purpose.ANALYTICS,UserRole.ADMIN);var query=execution.analyticsCallbacks(tools).get(1);var context=new ToolContext(Map.of(AiToolExecution.CONTEXT_KEY,execution));
        when(tools.query(eq(owner),any())).thenReturn(Map.of("kind","METRICS","current",Map.of("summary",Map.of("rootReservationCount",7),"daily",List.of(1,2),"partitions",List.of(3))));
        var response=new ObjectMapper().readTree(query.call("{}",context));assertThat(response.path("type").asString()).isEqualTo("queryMetrics");
        assertThat(response.path("data").path("current").has("daily")).isFalse();verify(tools).query(eq(owner),any());
    }
    @Test void onlineCardTimestampMatchesTheKernelQueryCompletion(){
        when(tools.online()).thenReturn(true);
        when(tools.query(eq(owner),any())).thenReturn(Map.of("metadata",Map.of("contractVersion","online-v1","queriedAt","2026-11-23T02:00:00Z")));
        var execution=execution(AiConversations.Purpose.ANALYTICS,UserRole.ADMIN);
        var result=new ObjectMapper().readTree(execution.analyticsCallbacks(tools).get(1).call("{}",new ToolContext(Map.of(AiToolExecution.CONTEXT_KEY,execution))));
        assertThat(java.time.OffsetDateTime.parse(result.path("queriedAt").asString()).toInstant()).isEqualTo(java.time.Instant.parse("2026-11-23T02:00:00Z"));
    }
}
