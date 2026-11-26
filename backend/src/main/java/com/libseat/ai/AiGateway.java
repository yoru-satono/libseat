package com.libseat.ai;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import com.libseat.entity.UserRole;
import com.libseat.ai.knowledge.KnowledgeEvidence;
import reactor.core.publisher.Flux;

/** Provider boundary; no entities, credentials or user-selected system messages cross it. */
public interface AiGateway {
    record Turn(String role, String content, List<AiQueryResult> results, KnowledgeEvidence knowledge) {
        public Turn(String role, String content) { this(role, content, List.of(), null); }
        public Turn(String role, String content, List<AiQueryResult> results) { this(role, content, results, null); }
        public Turn { results = results == null ? List.of() : List.copyOf(results); }
    }
    record Request(UUID owner, List<Turn> turns, BooleanSupplier active, UserRole userRole) {
        public Request(UUID owner, List<Turn> turns, BooleanSupplier active) { this(owner, turns, active, UserRole.STUDENT); }
        public Request { turns = List.copyOf(turns); }
    }
    record Chunk(String text, int inputTokens, int outputTokens, AiQueryResult result, KnowledgeEvidence knowledge) {
        public Chunk(String text, int inputTokens, int outputTokens) { this(text, inputTokens, outputTokens, null, null); }
        public Chunk(String text, int inputTokens, int outputTokens, AiQueryResult result) { this(text, inputTokens, outputTokens, result, null); }
    }
    default Flux<Chunk> stream(List<Turn> turns) { return stream(new Request(null, turns, () -> true)); }
    Flux<Chunk> stream(Request request);
}
