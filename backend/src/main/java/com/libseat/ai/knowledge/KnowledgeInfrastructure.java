package com.libseat.ai.knowledge;

import com.zaxxer.hikari.*;
import java.time.Duration;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

public final class KnowledgeInfrastructure implements AutoCloseable {
    private final HikariDataSource dataSource;
    private final KnowledgeStore store;
    private GeminiEmbeddingModel gemini;
    public KnowledgeInfrastructure(KnowledgeProperties p, boolean writer) {
        p.validateEmbedding();
        var config = new HikariConfig();
        config.setJdbcUrl(p.getUrl()); config.setUsername(p.getUser()); config.setPassword(p.getPassword());
        config.setPoolName(writer ? "knowledge-indexer" : "knowledge-reader");
        config.setMaximumPoolSize(2); config.setMinimumIdle(0); config.setInitializationFailTimeout(-1);
        config.setConnectionTimeout(1500); config.setValidationTimeout(1000); config.setReadOnly(!writer);
        dataSource = new HikariDataSource(config);
        var jdbc = new JdbcTemplate(dataSource); jdbc.setQueryTimeout(5);
        if (p.selectedProvider().equals("gemini")) {
            try {
                gemini = new GeminiEmbeddingModel(p, writer);
                store = new KnowledgeStore(jdbc, gemini, () -> "gemini:" + p.getModel()
                        + ":1024:retrieval-query-document:l2-v1:" + KnowledgeCatalog.SPLITTER_VERSION);
            } catch (RuntimeException failure) { dataSource.close(); throw failure; }
            return;
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(writer ? Duration.ofMinutes(2) : Duration.ofSeconds(8));
        var rest = RestClient.builder().requestFactory(factory);
        var api = OllamaApi.builder().baseUrl(p.getOllamaUrl()).restClientBuilder(rest.clone()).build();
        var embedding = OllamaEmbeddingModel.builder().ollamaApi(api).options(OllamaEmbeddingOptions.builder()
                .model(p.getModel()).keepAlive("10m").truncate(false).build()).build();
        var tags = rest.clone().baseUrl(p.getOllamaUrl()).build();
        store = new KnowledgeStore(jdbc, embedding, () -> {
            var models = new ObjectMapper().readTree(tags.get().uri("/api/tags").retrieve().body(String.class)).path("models");
            for (var model : models) if (p.getModel().equals(model.path("name").asString()))
                return p.getModel() + ":" + model.path("digest").asString() + ":1024:" + KnowledgeCatalog.SPLITTER_VERSION;
            throw new IllegalStateException("Pull the configured embedding model before indexing");
        });
    }
    public KnowledgeStore store() { return store; }
    @Override public void close() { try { if (gemini != null) gemini.close(); } finally { dataSource.close(); } }
}
