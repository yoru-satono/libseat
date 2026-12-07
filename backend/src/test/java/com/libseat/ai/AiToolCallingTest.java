package com.libseat.ai;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.exception.BusinessException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.metadata.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AiToolCallingTest {
    final Clock clock = Clock.fixed(Instant.parse("2026-11-26T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
    final UUID owner = UUID.randomUUID();
    final AiQueryTools tools = mock(AiQueryTools.class);
    final ChatModel model = mock(ChatModel.class);
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final ObjectMapper json = new ObjectMapper();

    AiGateway gateway() {
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().model("fixture").build());
        return new SpringAiGateway(ChatClient.builder(model).defaultSystem(AiConfig.SYSTEM_PROMPT).build(), tools, clock, meters);
    }
    ChatResponse response(String text, List<AssistantMessage.ToolCall> calls, int input, int output) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(text).toolCalls(calls).build())),
                ChatResponseMetadata.builder().usage(new DefaultUsage(input, output)).build());
    }
    AssistantMessage.ToolCall call(String name, String args) {
        return new AssistantMessage.ToolCall(UUID.randomUUID().toString(), "function", name, args);
    }
    AiGateway.Request request() { return new AiGateway.Request(owner, List.of(new AiGateway.Turn("user", "查我的预约")), () -> true); }

    @Test void toolsUseTrustedOwnerAndStreamCardsAndAccumulateAllRoundUsage() {
        when(tools.listMyReservations(eq(owner), any())).thenReturn(PageResult.of(List.of(), 0, 1, 10));
        when(model.stream(any(Prompt.class))).thenReturn(
                Flux.just(response("", List.of(call("listMyReservations", "{}")), 10, 3)),
                Flux.just(response("没有预约", List.of(), 20, 5)));
        var chunks = gateway().stream(request()).collectList().block(Duration.ofSeconds(5));
        assertThat(chunks).filteredOn(c -> c.result() != null).hasSize(1);
        assertThat(chunks.getFirst().result().type()).isEqualTo("listMyReservations");
        assertThat(chunks.getFirst().result().queriedAt().getHour()).isEqualTo(10);
        assertThat(chunks.getLast().inputTokens()).isEqualTo(30);
        assertThat(chunks.getLast().outputTokens()).isEqualTo(8);
        assertThat(meters.get("libseat.ai.model.calls").counter().count()).isEqualTo(2);
        verify(tools).listMyReservations(eq(owner), any());
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).stream(prompt.capture());
        var options = (ToolCallingChatOptions) prompt.getAllValues().getFirst().getOptions();
        assertThat(options.getToolCallbacks()).extracting(t -> t.getToolDefinition().name()).containsExactly(
                "listLibraries", "searchAvailableSeats", "getEffectiveRules", "listMyReservations", "getMyReservation", "listMyWaitlists");
        assertThat(options.getToolCallbacks().toString()).doesNotContain(owner.toString());
        assertThat(prompt.getAllValues().getFirst().getSystemMessage().getText()).contains("2026-11-26", "Asia/Shanghai");
        assertThat(prompt.getAllValues().getLast().getInstructions()).anyMatch(m -> m instanceof ToolResponseMessage);
    }

    @Test void identityInjectionAndUnknownArgumentsAreRejectedBeforeBusinessExecution() {
        when(model.stream(any(Prompt.class))).thenReturn(
                Flux.just(response("", List.of(call("listMyReservations", "{\"userId\":\"" + UUID.randomUUID() + "\"}")), 1, 1)),
                Flux.just(response("参数不支持指定他人", List.of(), 1, 1)));
        assertThat(gateway().stream(request()).collectList().block(Duration.ofSeconds(5))).allMatch(c -> c.result() == null);
        verifyNoInteractions(tools);
        assertThat(meters.get("libseat.ai.tools").tag("outcome", "invalid").counter().count()).isEqualTo(1);
    }

    @Test void ownedDetailFailureReturnsNoCardOrPrivateData() {
        when(tools.getMyReservation(eq(owner), any())).thenThrow(new BusinessException(ErrorCode.FORBIDDEN));
        when(model.stream(any(Prompt.class))).thenReturn(
                Flux.just(response("", List.of(call("getMyReservation", "{\"reservationId\":\"" + UUID.randomUUID() + "\"}")), 1, 1)),
                Flux.just(response("无权访问", List.of(), 1, 1)));
        assertThat(gateway().stream(request()).collectList().block(Duration.ofSeconds(5))).allMatch(c -> c.result() == null);
        verify(tools).getMyReservation(eq(owner), any());
    }

    @Test void seventhModelRoundIsNeverStarted() {
        when(tools.listLibraries(any())).thenReturn(PageResult.of(List.of(), 0, 1, 20));
        when(model.stream(any(Prompt.class))).thenAnswer(invocation -> Flux.just(response("", List.of(call("listLibraries", "{}")), 1, 1)));
        assertThatThrownBy(() -> gateway().stream(request()).collectList().block(Duration.ofSeconds(5)))
                .hasMessageContaining("Model round limit");
        verify(model, times(6)).stream(any(Prompt.class));
    }

    @Test void ninthToolInParallelBatchIsNeverExecuted() {
        when(tools.listLibraries(any())).thenReturn(PageResult.of(List.of(), 0, 1, 20));
        var calls = java.util.stream.IntStream.range(0, 9).mapToObj(i -> call("listLibraries", "{}")).toList();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("", calls, 1, 1)));
        assertThatThrownBy(() -> gateway().stream(request()).collectList().block(Duration.ofSeconds(5)))
                .hasMessageContaining("Tool call limit");
        verify(tools, times(8)).listLibraries(any());
        verify(model).stream(any(Prompt.class));
    }

    @Test void cancellationDuringToolPreventsResultAndNextModelCall() {
        var active = new AtomicBoolean(true);
        when(tools.listLibraries(any())).thenAnswer(invocation -> { active.set(false); return PageResult.of(List.of(), 0, 1, 20); });
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("", List.of(call("listLibraries", "{}")), 1, 1)));
        assertThatThrownBy(() -> gateway().stream(new AiGateway.Request(owner, request().turns(), active::get))
                .collectList().block(Duration.ofSeconds(5))).isInstanceOf(java.util.concurrent.CancellationException.class);
        verify(model).stream(any(Prompt.class));
    }

    @Test void historicalCardsReachModelAsDatedSnapshotsAndDoNotInvokeToolsAutomatically() {
        var result = new AiQueryResult(UUID.randomUUID(), "listLibraries", Map.of(), OffsetDateTime.now(clock),
                PageResult.of(List.of(new AiQueryTools.LibraryItem(UUID.randomUUID(), "中心馆", "北区")), 1, 1, 20));
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("请提供时段", List.of(), 1, 1)));
        gateway().stream(new AiGateway.Request(owner, List.of(new AiGateway.Turn("assistant", "第二个馆", List.of(result)),
                new AiGateway.Turn("user", "第二个怎么样")), () -> true)).collectList().block(Duration.ofSeconds(5));
        var prompt = ArgumentCaptor.forClass(Prompt.class); verify(model).stream(prompt.capture());
        assertThat(prompt.getValue().getInstructions().get(1).getText()).contains("历史查询快照", "中心馆", "2026-11-26");
        verifyNoInteractions(tools);
    }

    @Test void onlineBusyAbortsActualToolLoopAndOnlyExposesOnlineCallbacks() {
        var analytics=mock(com.libseat.ai.analytics.AiAnalyticsTools.class);
        when(analytics.online()).thenReturn(true);
        var busy=new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,"busy","ANALYTICS_BUSY",Map.of());
        when(analytics.query(eq(owner),any())).thenThrow(busy);
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().model("fixture").build());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("",List.of(call("queryMetrics","{}")),1,1)));
        var gateway=new SpringAiGateway(ChatClient.builder(model).build(),tools,clock,meters,null,null,analytics);
        var request=new AiGateway.Request(owner,request().turns(),()->true,com.libseat.entity.UserRole.ADMIN,null,null,List.of(),AiConversations.Purpose.ANALYTICS);
        assertThatThrownBy(()->gateway.stream(request).collectList().block(Duration.ofSeconds(5)))
                .satisfies(error->{Throwable cause=error;while(cause.getCause()!=null)cause=cause.getCause();assertThat(cause).isSameAs(busy);});
        var prompt=ArgumentCaptor.forClass(Prompt.class);verify(model).stream(prompt.capture());
        assertThat(((ToolCallingChatOptions)prompt.getValue().getOptions()).getToolCallbacks())
                .extracting(t->t.getToolDefinition().name()).containsExactly("getAnalyticsFilters","queryMetrics","comparePeriods","getAnalyticsStatus","getWaitlistProcess","queryTrends");
        assertThat(prompt.getValue().getSystemMessage().getText()).contains("在线业务库","手动重试");
        verify(analytics).query(eq(owner),any());verifyNoInteractions(tools);
    }
}
