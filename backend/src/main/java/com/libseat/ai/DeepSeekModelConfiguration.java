package com.libseat.ai;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.util.StringUtils;

/** The only production configuration that knows DeepSeek's SDK and defaults. */
@Configuration(proxyBeanMethods = false)
@Conditional(DeepSeekModelConfiguration.Selected.class)
public class DeepSeekModelConfiguration {
    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    private static final String DEFAULT_MODEL = "deepseek-flash";

    @Bean
    ChatModel aiChatModel(AiProperties properties) {
        if (properties.getApiKey().isBlank()) {
            throw new IllegalStateException("AI_ENABLED=true requires DEEPSEEK_API_KEY");
        }
        String baseUrl = StringUtils.hasText(properties.getBaseUrl()) ? properties.getBaseUrl() : DEFAULT_BASE_URL;
        String model = StringUtils.hasText(properties.getModel()) ? properties.getModel() : DEFAULT_MODEL;
        var api = DeepSeekApi.builder().baseUrl(baseUrl).apiKey(properties.getApiKey()).build();
        org.slf4j.LoggerFactory.getLogger(DeepSeekModelConfiguration.class).info("AI provider=deepseek model={}",model);
        return DeepSeekChatModel.builder().deepSeekApi(api)
                .options(DeepSeekChatOptions.builder().model(model)
                        .disableThinking().maxTokens(properties.getMaxOutputTokens()).build())
                .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0))).build();
    }
    static final class Selected implements org.springframework.context.annotation.Condition {
        @Override public boolean matches(org.springframework.context.annotation.ConditionContext context,org.springframework.core.type.AnnotatedTypeMetadata metadata) {
            var properties=org.springframework.boot.context.properties.bind.Binder.get(context.getEnvironment()).bind("ai",AiProperties.class).orElseGet(AiProperties::new);
            return properties.isActive() && properties.selectedProvider().equals("deepseek");
        }
    }
}
