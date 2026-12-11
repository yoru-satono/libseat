package com.libseat.ai.knowledge;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(KnowledgeProperties.class)
public class KnowledgeConfiguration {
    @Bean @ConditionalOnProperty(name="ai.knowledge.enabled", havingValue="true", matchIfMissing=true)
    KnowledgeInfrastructure knowledgeInfrastructure(KnowledgeProperties properties) {
        return new KnowledgeInfrastructure(properties, false);
    }
}
