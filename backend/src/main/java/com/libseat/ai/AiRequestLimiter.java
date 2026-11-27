package com.libseat.ai;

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
        if (active.containsKey(owner) || active.size() >= properties.getMaxConcurrent())
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,"已有回答或周报正在生成，或服务繁忙，请稍后重试");
        var permit = new Permit(owner); active.put(owner, permit); return permit;
    }
    public final class Permit implements AutoCloseable {
        private final UUID owner;
        private Permit(UUID owner) { this.owner = owner; }
        @Override public void close() { synchronized (AiRequestLimiter.this) { active.remove(owner, this); } }
    }
}
