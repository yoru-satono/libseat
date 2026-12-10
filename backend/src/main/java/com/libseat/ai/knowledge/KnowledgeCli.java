package com.libseat.ai.knowledge;

import tools.jackson.databind.ObjectMapper;

/** Small indexing entry point; never starts the business application, JPA, schedulers or chat model. */
public final class KnowledgeCli {
    public static void main(String[] args) {
        String action = args.length == 0 ? "status" : args[0];
        if (!java.util.Set.of("status", "sync", "rebuild").contains(action)) throw new IllegalArgumentException("Use status, sync or rebuild");
        var p = properties(System.getenv());
        try (var backend = new KnowledgeInfrastructure(p, true)) {
            Object result = action.equals("status") ? backend.store().active() : backend.store().sync(new KnowledgeCatalog().load(), action.equals("rebuild"));
            System.out.println(new ObjectMapper().writeValueAsString(result));
        }
    }
    static KnowledgeProperties properties(java.util.Map<String, String> environment) {
        var p = new KnowledgeProperties();
        p.setProvider(env(environment, "AI_EMBEDDING_PROVIDER", p.getProvider()));
        p.setModel(env(environment, "AI_EMBEDDING_MODEL", ""));
        p.setUrl(env(environment, "AI_KNOWLEDGE_URL", p.getUrl()));
        p.setUser(env(environment, "AI_KNOWLEDGE_INDEX_USER", "knowledge_owner"));
        p.setPassword(env(environment, "AI_KNOWLEDGE_DB_PASSWORD", p.getPassword()));
        p.setOllamaUrl(env(environment, "OLLAMA_BASE_URL", p.getOllamaUrl()));
        p.setGeminiApiKey(env(environment, "GEMINI_API_KEY", ""));
        p.setGeminiBaseUrl(env(environment, "GEMINI_BASE_URL", ""));
        p.validateEmbedding();
        return p;
    }
    private static String env(java.util.Map<String, String> environment, String name, String fallback) {
        String value = environment.get(name); return value == null || value.isBlank() ? fallback : value;
    }
}
