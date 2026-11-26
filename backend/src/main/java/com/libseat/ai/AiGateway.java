package com.libseat.ai;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import reactor.core.publisher.Flux;

/** Provider boundary; no entities, credentials or user-selected system messages cross it. */
public interface AiGateway {
    record Turn(String role, String content, List<AiQueryResult> results) {
        public Turn(String role, String content) { this(role, content, List.of()); }
        public Turn { results = results == null ? List.of() : List.copyOf(results); }
    }
    record Request(UUID owner, List<Turn> turns, BooleanSupplier active) {
        public Request { turns = List.copyOf(turns); }
    }
    record Chunk(String text, int inputTokens, int outputTokens, AiQueryResult result) {
        public Chunk(String text, int inputTokens, int outputTokens) { this(text, inputTokens, outputTokens, null); }
    }
    default Flux<Chunk> stream(List<Turn> turns) { return stream(new Request(null, turns, () -> true)); }
    Flux<Chunk> stream(Request request);
}
