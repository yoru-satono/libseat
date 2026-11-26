package com.libseat.ai;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {
    @Bean
    @ConditionalOnMissingBean(MeterRegistry.class)
    MeterRegistry aiMeterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Bean
    @Conditional(Enabled.class)
    AiGateway deepSeekGateway(AiProperties properties) {
        if (properties.getApiKey().isBlank()) {
            throw new IllegalStateException("AI_ENABLED=true requires DEEPSEEK_API_KEY");
        }
        var api = DeepSeekApi.builder().baseUrl(properties.getBaseUrl()).apiKey(properties.getApiKey()).build();
        var model = DeepSeekChatModel.builder().deepSeekApi(api)
                .options(DeepSeekChatOptions.builder().model(properties.getModel())
                        .disableThinking().maxTokens(properties.getMaxOutputTokens()).build())
                .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0))).build();
        var client = ChatClient.builder(model).defaultSystem("""
                你是 LibSeat 的中文助手。当前阶段只提供一般问答，尚未接入座位、预约、规则或运营数据库。
                不得声称已查询实时空位、账号或预约，不得声称已执行预约或取消。
                涉及实际业务数据时，引导用户使用现有页面。不要索要密码、验证码或密钥。
                """).build();
        return turns -> {
            var messages = turns.stream().map(turn -> (Message) (turn.role().equals("user")
                    ? new UserMessage(turn.content()) : new AssistantMessage(turn.content()))).toList();
            return client.prompt().messages(messages).stream().chatResponse().map(response -> {
                var usage = response.getMetadata().getUsage();
                String text = response.getResult() == null ? "" : response.getResult().getOutput().getText();
                return new AiGateway.Chunk(text == null ? "" : text,
                        usage == null ? 0 : usage.getPromptTokens(), usage == null ? 0 : usage.getCompletionTokens());
            });
        };
    }

    static final class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Binder.get(context.getEnvironment()).bind("ai", AiProperties.class)
                    .orElseGet(AiProperties::new).isActive();
        }
    }
}
