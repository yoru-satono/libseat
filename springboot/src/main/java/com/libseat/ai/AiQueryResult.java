package com.libseat.ai;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A server-produced snapshot, shared by tool responses, SSE and conversation history. */
public record AiQueryResult(UUID id, String type, Object query, OffsetDateTime queriedAt, Object data) {}
