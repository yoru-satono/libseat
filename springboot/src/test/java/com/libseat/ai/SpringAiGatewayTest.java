package com.libseat.ai;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SpringAiGatewayTest {
    private ChatModel model() {
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().model("fixture-model").build());
        return model;
    }

    private ChatResponse response(String text, Integer input, Integer output) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(input, output)).build());
    }

    @Test void commonConfigurationWorksWithDifferentChatModelsWithoutProviderConfiguration() {
        for (String answer : List.of("模型甲", "模型乙")) {
            var model = model();
            when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response(answer, 12, 3)));
            new ApplicationContextRunner().withUserConfiguration(AiConfig.class)
                    .withBean(ChatModel.class, () -> model).withPropertyValues("ai.api-key=fixture-key")
                    .run(context -> {
                        assertThat(context).hasNotFailed().hasSingleBean(AiGateway.class);
                        assertThat(context.getBean(AiGateway.class)).isInstanceOf(SpringAiGateway.class);
                        var chunks = context.getBean(AiGateway.class).stream(List.of(new AiGateway.Turn("user", "你好")))
                                .collectList().block(Duration.ofSeconds(5));
                        assertThat(chunks).extracting(AiGateway.Chunk::text).containsExactly(answer);
                    });
        }
    }

    @Test void preservesPromptRolesAndStreamingTextAndUsage() {
        var model = model();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("你好", 0, 0), response("，读者", 15, 4)));
        var gateway = new AiConfig().aiGateway(model);
        var chunks = gateway.stream(List.of(new AiGateway.Turn("user", "第一问"),
                new AiGateway.Turn("assistant", "第一答"), new AiGateway.Turn("user", "第二问")))
                .collectList().block(Duration.ofSeconds(5));
        assertThat(chunks).extracting(AiGateway.Chunk::text).containsExactly("你好", "，读者");
        assertThat(chunks.getLast().inputTokens()).isEqualTo(15);
        assertThat(chunks.getLast().outputTokens()).isEqualTo(4);
        var prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(model).stream(prompt.capture());
        assertThat(prompt.getValue().getInstructions()).extracting(message -> message.getMessageType())
                .containsExactly(MessageType.SYSTEM, MessageType.USER, MessageType.ASSISTANT, MessageType.USER);
        assertThat(prompt.getValue().getInstructions().getFirst().getText()).contains("业务查询助手");
        assertThat(prompt.getValue().getInstructions().subList(1, 4)).extracting(message -> message.getText())
                .containsExactly("第一问", "第一答", "第二问");
    }

    @Test void missingTextAndNullableUsageDoNotBreakTheStream() {
        var model = model();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(
                new ChatResponse(List.of()), response("正文", null, null)));
        var chunks = new AiConfig().aiGateway(model).stream(List.of(new AiGateway.Turn("user", "你好")))
                .collectList().block(Duration.ofSeconds(5));
        assertThat(chunks).extracting(AiGateway.Chunk::text).containsExactly("", "正文");
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.inputTokens()).isZero();
            assertThat(chunk.outputTokens()).isZero();
        });
    }

    @Test void providerFailurePropagatesWithoutRetry() {
        var model = model();
        var failure = new IllegalStateException("fixture failure");
        when(model.stream(any(Prompt.class))).thenReturn(Flux.error(failure));
        assertThatThrownBy(() -> new AiConfig().aiGateway(model).stream(List.of(new AiGateway.Turn("user", "你好")))
                .collectList().block(Duration.ofSeconds(5))).isSameAs(failure);
        verify(model, times(1)).stream(any(Prompt.class));
    }

    @Test void cancellingGatewaySubscriptionCancelsTheModelStream() {
        var model = model();
        var cancelled = new AtomicBoolean();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.<ChatResponse>never().doOnCancel(() -> cancelled.set(true)));
        var subscription = new AiConfig().aiGateway(model).stream(List.of(new AiGateway.Turn("user", "你好"))).subscribe();
        assertThat(cancelled).isFalse();
        subscription.dispose();
        assertThat(cancelled).isTrue();
    }
}
