package com.libseat.ai;

import java.util.List;
import reactor.core.publisher.Flux;

/** Provider boundary; no entities, credentials or user-selected system messages cross it. */
public interface AiGateway {
    record Turn(String role, String content) {}
    record Chunk(String text, int inputTokens, int outputTokens) {}
    Flux<Chunk> stream(List<Turn> turns);
}
