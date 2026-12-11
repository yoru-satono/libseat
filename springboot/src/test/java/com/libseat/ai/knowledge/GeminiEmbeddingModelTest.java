package com.libseat.ai.knowledge;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.*;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;

class GeminiEmbeddingModelTest {
    final ObjectMapper json = new ObjectMapper();
    KnowledgeProperties properties() {
        var p = new KnowledgeProperties(); p.setProvider("gemini"); p.setGeminiApiKey("fixture-key"); return p;
    }
    @Test void defaultsValidationAndDisabledConfiguration() {
        var p = new KnowledgeProperties();
        assertThat(p.selectedProvider()).isEqualTo("ollama");
        assertThat(p.getModel()).isEqualTo("bge-m3:567m");
        p.setProvider("gemini");
        assertThat(p.getModel()).isEqualTo("gemini-embedding-001");
        assertThatThrownBy(p::validateEmbedding).hasMessageContaining("GEMINI_API_KEY");
        p.setProvider("invalid");
        assertThatThrownBy(p::validateEmbedding).hasMessageContaining("AI_EMBEDDING_PROVIDER");
        new ApplicationContextRunner().withUserConfiguration(KnowledgeConfiguration.class)
                .withPropertyValues("ai.knowledge.enabled=false", "ai.knowledge.provider=gemini")
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(KnowledgeInfrastructure.class));
        new ApplicationContextRunner().withUserConfiguration(KnowledgeConfiguration.class)
                .withPropertyValues("ai.knowledge.provider=gemini")
                .run(context -> assertThat(context).hasFailed());
    }
    @Test void indexerAndBackendUseTheSameProviderDefaults() {
        assertThat(KnowledgeCli.properties(Map.of()).getModel()).isEqualTo(new KnowledgeProperties().getModel());
        var p = KnowledgeCli.properties(Map.of("AI_EMBEDDING_PROVIDER", "gemini", "GEMINI_API_KEY", "fixture"));
        assertThat(p.getModel()).isEqualTo(properties().getModel());
        assertThat(KnowledgeCli.properties(Map.of("AI_EMBEDDING_PROVIDER", "gemini", "GEMINI_API_KEY", "fixture",
                "AI_EMBEDDING_MODEL", "custom-model")).getModel()).isEqualTo("custom-model");
        assertThatThrownBy(() -> KnowledgeCli.properties(Map.of("AI_EMBEDDING_PROVIDER", "gemini")))
                .hasMessageContaining("GEMINI_API_KEY");
    }
    @Test void queryTimeoutDoesNotRetry() throws Exception {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            try { Thread.sleep(9000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        }); server.start(); var p = properties(); p.setGeminiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        try (var model = new GeminiEmbeddingModel(p, false)) {
            assertThatThrownBy(() -> model.embed("timeout")).isInstanceOf(RuntimeException.class);
            assertThat(calls.get()).isEqualTo(1);
        } finally { server.stop(0); }
    }
    @Test void nativeRequestsDistinguishDocumentBatchesAndQueries() throws Exception {
        var captured = new ArrayList<JsonNode>(); var keys = new ArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var request = json.readTree(exchange.getRequestBody().readAllBytes());
            captured.add(request); keys.add(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            assertThat(exchange.getRequestURI().getPath()).endsWith("/models/gemini-embedding-001:batchEmbedContents");
            var vector = new ArrayList<Float>(Collections.nCopies(1024, 0f)); vector.set(0, 3f); vector.set(1, 4f);
            var embeddings = new ArrayList<Map<String,Object>>();
            for (var ignored : request.path("requests")) embeddings.add(Map.of("values", vector));
            byte[] body = json.writeValueAsBytes(Map.of("embeddings", embeddings));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.start(); var p = properties(); p.setGeminiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        try (var model = new GeminiEmbeddingModel(p, false)) {
            var query = model.embed("查询"); assertThat(query[0]).isCloseTo(.6f, within(.00001f));
            assertThat(query[1]).isCloseTo(.8f, within(.00001f));
            assertThat(model.embed(new Document("资料"))).hasSize(1024);
            assertThat(model.embed(List.of(new Document("甲"), new Document("乙")),
                    EmbeddingOptions.builder().build(), docs -> List.of(docs))).hasSize(2);
            assertThat(captured).hasSize(3);
            assertThat(captured.getFirst().path("requests").get(0).path("taskType").asString()).isEqualTo("RETRIEVAL_QUERY");
            for (var request : captured.subList(1, 3)) for (var item : request.path("requests")) {
                assertThat(item.path("taskType").asString()).isEqualTo("RETRIEVAL_DOCUMENT");
                assertThat(item.path("outputDimensionality").asInt()).isEqualTo(1024);
            }
            assertThat(keys).containsOnly("fixture-key");
        } finally { server.stop(0); }
    }
    @Test void malformedResponsesAndRateLimitsAreNotRetried() throws Exception {
        for (int status : new int[]{200, 429, 503}) {
            var calls = new AtomicInteger();
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
                byte[] body = (status == 200 ? "{\"embeddings\":[]}" : "{\"error\":{\"code\":" + status + ",\"message\":\"fixture\"}}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length); exchange.getResponseBody().write(body); exchange.close();
            }); server.start(); var p = properties(); p.setGeminiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            try (var model = new GeminiEmbeddingModel(p, false)) {
                assertThatThrownBy(() -> model.embed("问题")).isInstanceOf(RuntimeException.class);
                assertThat(calls.get()).isEqualTo(1);
            } finally { server.stop(0); }
        }
    }
    @Test void rejectsWrongDimensionsZeroAndNonFiniteVectors() {
        assertThatThrownBy(() -> GeminiEmbeddingModel.normalize(List.of(1f))).hasMessageContaining("1024");
        var values = new ArrayList<Float>(Collections.nCopies(1024, 0f));
        assertThatThrownBy(() -> GeminiEmbeddingModel.normalize(values)).hasMessageContaining("Zero");
        for (Float invalid : Arrays.asList(Float.NaN, Float.POSITIVE_INFINITY, null)) {
            values.set(0, invalid);
            assertThatThrownBy(() -> GeminiEmbeddingModel.normalize(values)).hasMessageContaining("Invalid");
        }
    }
}
