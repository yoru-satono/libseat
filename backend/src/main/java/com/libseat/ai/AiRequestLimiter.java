package com.libseat.ai;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import java.util.*;
import org.springframework.stereotype.Component;

/** Single-instance admission shared by chat and durable report workers. */
@Component
public final class AiRequestLimiter {
    private final AiProperties properties;
    private final Map<UUID, Permit> active = new HashMap<>();
    public AiRequestLimiter(AiProperties properties) { this.properties = properties; }
    public synchronized Permit acquire(UUID owner) {
        if (active.containsKey(owner)) throw rejected("AI_OWNER_BUSY");
        if (active.size() >= properties.getMaxConcurrent()) throw rejected("AI_CONCURRENCY_LIMIT");
        var permit = new Permit(owner); active.put(owner, permit); return permit;
    }
    private BusinessException rejected(String reason) {
        return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,Messages.message("aiRequestLimiter.message"),reason,Map.of());
    }
    public final class Permit implements AutoCloseable {
        private final UUID owner;
        private Permit(UUID owner) { this.owner = owner; }
        @Override public void close() { synchronized (AiRequestLimiter.this) { active.remove(owner, this); } }
    }
}
