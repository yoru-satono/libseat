package com.libseat.ai.knowledge;

import java.util.List;

public record KnowledgeEvidence(String status, String indexVersion, List<Source> sources) {
    public KnowledgeEvidence { sources = List.copyOf(sources); }
    public record Source(int number, String sourceId, String sectionId, String title, String heading,
            String version, String excerpt, String url, double score) {}
    public static KnowledgeEvidence unavailable() { return new KnowledgeEvidence("unavailable", null, List.of()); }
}
