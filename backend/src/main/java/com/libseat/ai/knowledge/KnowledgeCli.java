package com.libseat.ai.knowledge;

import tools.jackson.databind.ObjectMapper;

/** Small indexing entry point; never starts the business application, JPA, schedulers or chat model. */
public final class KnowledgeCli {
    public static void main(String[] args) {
        String action = args.length == 0 ? "status" : args[0];
        if (!java.util.Set.of("status", "sync", "rebuild").contains(action)) throw new IllegalArgumentException("Use status, sync or rebuild");
        var p = new KnowledgeProperties();
        p.setUrl(env("AI_KNOWLEDGE_URL", p.getUrl()));
        p.setUser(env("AI_KNOWLEDGE_INDEX_USER", "knowledge_owner"));
        p.setPassword(env("AI_KNOWLEDGE_DB_PASSWORD", p.getPassword()));
        p.setOllamaUrl(env("OLLAMA_BASE_URL", p.getOllamaUrl())); p.setModel(env("AI_EMBEDDING_MODEL", p.getModel()));
        try (var backend = new KnowledgeInfrastructure(p, true)) {
            Object result = action.equals("status") ? backend.store().active() : backend.store().sync(new KnowledgeCatalog().load(), action.equals("rebuild"));
            System.out.println(new ObjectMapper().writeValueAsString(result));
        }
    }
    private static String env(String name, String fallback) {
        String value = System.getenv(name); return value == null || value.isBlank() ? fallback : value;
    }
}
