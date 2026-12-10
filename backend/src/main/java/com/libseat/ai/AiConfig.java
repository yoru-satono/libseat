package com.libseat.ai;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiProperties.class)
public class AiConfig {
    static final String ANALYTICS_PROMPT = com.libseat.ai.AiText.prompt("analytics-online-prompt");
    static final String SYSTEM_PROMPT = com.libseat.ai.AiText.prompt("system-prompt");
    @Bean
    @ConditionalOnMissingBean(MeterRegistry.class)
    MeterRegistry aiMeterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Bean
    @Conditional(Enabled.class)
    AiGateway aiGateway(ChatModel model, org.springframework.beans.factory.ObjectProvider<AiQueryTools> tools,
            org.springframework.beans.factory.ObjectProvider<java.time.Clock> clocks, MeterRegistry meters,
            org.springframework.beans.factory.ObjectProvider<com.libseat.ai.knowledge.KnowledgeService> knowledge,
            org.springframework.beans.factory.ObjectProvider<com.libseat.ai.action.AiActionService> actions,
            org.springframework.beans.factory.ObjectProvider<com.libseat.ai.analytics.AiAnalyticsTools> analytics) {
        return new SpringAiGateway(ChatClient.builder(model).defaultSystem(SYSTEM_PROMPT).build(), tools.getIfAvailable(),
                clocks.getIfAvailable(() -> java.time.Clock.system(java.time.ZoneId.of("Asia/Shanghai"))), meters, knowledge.getIfAvailable(),actions.getIfAvailable(),analytics.getIfAvailable());
    }

    AiGateway aiGateway(ChatModel model) {
        return new SpringAiGateway(ChatClient.builder(model).defaultSystem(SYSTEM_PROMPT).build());
    }

    static final class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Binder.get(context.getEnvironment()).bind("ai", AiProperties.class)
                    .orElseGet(AiProperties::new).isActive();
        }
    }
}
