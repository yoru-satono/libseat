package com.libseat.ai.knowledge;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter @Setter @ConfigurationProperties("ai.knowledge")
public class KnowledgeProperties {
    private boolean enabled = true;
    private String url = "jdbc:postgresql://localhost:55432/libseat_knowledge";
    private String user = "knowledge_reader";
    private String password = "libseat-ai-local";
    private String ollamaUrl = "http://localhost:11434";
    private String model = "bge-m3:567m";
    private double threshold = 0.45;
    private Duration timeout = Duration.ofSeconds(12);
}
