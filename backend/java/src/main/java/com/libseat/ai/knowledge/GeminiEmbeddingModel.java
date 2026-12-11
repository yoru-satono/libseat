package com.libseat.ai.knowledge;

import com.google.genai.Client;
import com.google.genai.types.*;
import java.util.*;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.*;

/** Native Developer API embeddings; document and query tasks share a fixed vector space. */
final class GeminiEmbeddingModel implements EmbeddingModel, AutoCloseable {
    private final Client client;
    private final String model;

    GeminiEmbeddingModel(KnowledgeProperties properties, boolean writer) {
        properties.validateEmbedding();
        model = properties.getModel();
        var http = HttpOptions.builder().timeout(writer ? 120000 : 8000)
                .retryOptions(HttpRetryOptions.builder().attempts(1).build());
        if (properties.getGeminiBaseUrl() != null && !properties.getGeminiBaseUrl().isBlank())
            http.baseUrl(properties.getGeminiBaseUrl());
        client = Client.builder().apiKey(properties.getGeminiApiKey()).vertexAI(false).httpOptions(http.build()).build();
    }

    @Override public int dimensions() { return 1024; }
    @Override public EmbeddingResponse call(EmbeddingRequest request) {
        var vectors = generate(request.getInstructions(), "RETRIEVAL_QUERY");
        var results = new ArrayList<Embedding>();
        for (int i = 0; i < vectors.size(); i++) results.add(new Embedding(vectors.get(i), i));
        return new EmbeddingResponse(results);
    }
    @Override public float[] embed(Document document) {
        return generate(List.of(getEmbeddingContent(document)), "RETRIEVAL_DOCUMENT").getFirst();
    }
    @Override public List<float[]> embed(List<Document> documents, EmbeddingOptions options, BatchingStrategy batching) {
        var result = new ArrayList<float[]>();
        for (var batch : batching.batch(documents))
            result.addAll(generate(batch.stream().map(this::getEmbeddingContent).toList(), "RETRIEVAL_DOCUMENT"));
        return result;
    }
    private List<float[]> generate(List<String> texts, String task) {
        if (texts.isEmpty()) return List.of();
        var response = client.models.embedContent(model, texts, EmbedContentConfig.builder()
                .taskType(task).outputDimensionality(dimensions()).build());
        var embeddings = response.embeddings().orElseThrow(() -> new IllegalStateException("Missing Gemini embeddings"));
        if (embeddings.size() != texts.size()) throw new IllegalStateException("Invalid Gemini embedding count");
        return embeddings.stream().map(e -> normalize(e.values().orElseThrow(
                () -> new IllegalStateException("Missing Gemini embedding values")))).toList();
    }
    static float[] normalize(List<Float> values) {
        if (values.size() != 1024) throw new IllegalStateException("Expected 1024 embedding dimensions");
        double squared = 0;
        for (Float value : values) {
            if (value == null || !Float.isFinite(value)) throw new IllegalStateException("Invalid embedding value");
            squared += (double) value * value;
        }
        if (squared == 0) throw new IllegalStateException("Zero embedding vector");
        double norm = Math.sqrt(squared);
        float[] result = new float[values.size()];
        for (int i = 0; i < result.length; i++) result[i] = (float) (values.get(i) / norm);
        return result;
    }
    @Override public void close() { client.close(); }
}
