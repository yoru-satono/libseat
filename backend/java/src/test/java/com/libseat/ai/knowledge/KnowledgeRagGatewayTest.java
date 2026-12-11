package com.libseat.ai.knowledge;

import com.libseat.ai.*;
import com.libseat.entity.UserRole;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import reactor.core.publisher.Flux;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;

class KnowledgeRagGatewayTest {
    @Test void serverRoleAndFreshSourcesReachModelOnceAndStaleKnowledgeIsNotReused() {
        var service = mock(KnowledgeService.class); var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().model("fixture").build());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("规则说明[1]"))))));
        var evidence = new KnowledgeEvidence("available", "new-generation", List.of(new KnowledgeEvidence.Source(1,
                "user-guide", "cancel-booking", "用户说明", "取消规则", "new-version", "用户取消需提前30分钟", "/ai/knowledge/user-guide/cancel-booking?version=new-version", .9)));
        when(service.search(anyString(), eq(UserRole.ADMIN))).thenReturn(evidence);
        when(service.timeout()).thenReturn(Duration.ofSeconds(2));
        var gateway = new SpringAiGateway(ChatClient.builder(model).build(), null, Clock.systemUTC(), new SimpleMeterRegistry(), service);
        var turns = List.of(new AiGateway.Turn("user", "怎样取消"), new AiGateway.Turn("assistant", "旧规则提前99分钟", List.of(), evidence), new AiGateway.Turn("user", "现在呢"));
        var chunks = gateway.stream(new AiGateway.Request(UUID.randomUUID(), turns, () -> true, UserRole.ADMIN)).collectList().block(Duration.ofSeconds(5));
        assertThat(chunks.getFirst().knowledge()).isEqualTo(evidence);
        var prompt = ArgumentCaptor.forClass(Prompt.class); verify(model).stream(prompt.capture());
        String text = prompt.getValue().getInstructions().toString();
        assertThat(text).contains("new-version", "提前30分钟").doesNotContain("提前99分钟");
        verify(service).search(contains("怎样取消"), eq(UserRole.ADMIN));
    }
    @Test void retrievalFailureStillAllowsModelAndBusinessTools() {
        var service = mock(KnowledgeService.class); var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(org.springframework.ai.model.tool.ToolCallingChatOptions.builder().model("fixture").build());
        var call = new AssistantMessage.ToolCall("fixture", "function", "getEffectiveRules", "{}");
        when(model.stream(any(Prompt.class))).thenReturn(
                Flux.just(new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(call)).build())))),
                Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("知识库暂不可用，仍可查空位"))))));
        when(service.search(anyString(), any())).thenThrow(new IllegalStateException("private database error"));
        when(service.timeout()).thenReturn(Duration.ofSeconds(1));
        var tools = mock(AiQueryTools.class);
        when(tools.getEffectiveRules(any())).thenReturn(new AiQueryTools.EffectiveRules(null, null, "GLOBAL", null, 30, 15));
        var gateway = new SpringAiGateway(ChatClient.builder(model).build(), tools, Clock.systemUTC(), new SimpleMeterRegistry(), service);
        var chunks = gateway.stream(List.of(new AiGateway.Turn("user", "查询空位"))).collectList().block(Duration.ofSeconds(5));
        assertThat(chunks.getFirst().knowledge().status()).isEqualTo("unavailable");
        assertThat(chunks.getLast().text()).contains("仍可查空位");
        verify(model, times(2)).stream(any(Prompt.class));
        verify(tools).getEffectiveRules(any());
        verify(service).search(anyString(), any());
        assertThat(chunks).anyMatch(c -> c.result() != null && c.result().type().equals("getEffectiveRules"));
    }
}
