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
    @Bean
    @ConditionalOnMissingBean(MeterRegistry.class)
    MeterRegistry aiMeterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Bean
    @Conditional(Enabled.class)
    AiGateway aiGateway(ChatModel model) {
        var client = ChatClient.builder(model).defaultSystem("""
                你是 LibSeat 的中文助手。当前阶段只提供一般问答，尚未接入座位、预约、规则或运营数据库。
                不得声称已查询实时空位、账号或预约，不得声称已执行预约或取消。
                涉及实际业务数据时，引导用户使用现有页面。不要索要密码、验证码或密钥。
                """).build();
        return new SpringAiGateway(client);
    }

    static final class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Binder.get(context.getEnvironment()).bind("ai", AiProperties.class)
                    .orElseGet(AiProperties::new).isActive();
        }
    }
}
