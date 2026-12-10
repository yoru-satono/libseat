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
    private String provider = "ollama";
    private String model;
    private String geminiApiKey;
    private String geminiBaseUrl;

    public String selectedProvider() {
        String selected = provider == null || provider.isBlank() ? "ollama" : provider.strip().toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("ollama", "gemini").contains(selected))
            throw new IllegalArgumentException("AI_EMBEDDING_PROVIDER must be ollama or gemini");
        return selected;
    }
    public String getModel() {
        return model == null || model.isBlank()
                ? (selectedProvider().equals("gemini") ? "gemini-embedding-001" : "bge-m3:567m") : model.strip();
    }
    public void validateEmbedding() {
        if (selectedProvider().equals("gemini") && (geminiApiKey == null || geminiApiKey.isBlank()))
            throw new IllegalArgumentException("Gemini embeddings require GEMINI_API_KEY");
    }
    private double threshold = 0.45;
    private Duration timeout = Duration.ofSeconds(12);
}
