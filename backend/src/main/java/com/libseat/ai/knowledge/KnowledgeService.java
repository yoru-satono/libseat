package com.libseat.ai.knowledge;

import com.libseat.common.Messages;

import com.libseat.entity.UserRole;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service @RequiredArgsConstructor @Slf4j
public class KnowledgeService {
    private final ObjectProvider<KnowledgeInfrastructure> infrastructure;
    private final KnowledgeProperties properties;
    private final MeterRegistry meters;

    public KnowledgeEvidence search(String query, UserRole role) {
        return search(query, role, Messages.DEFAULT_LOCALE);
    }

    public KnowledgeEvidence search(String query, UserRole role, java.util.Locale locale) {
        long started = System.nanoTime();
        KnowledgeEvidence result = KnowledgeEvidence.unavailable();
        try {
            var backend = infrastructure.getIfAvailable();
            if (backend != null) result = backend.store().search(query, role, properties.getThreshold(), locale);
            return result;
        } catch (RuntimeException error) { meters.counter("libseat.ai.knowledge.failures", "reason", "backend").increment(); return result; }
        finally {
            meters.counter("libseat.ai.knowledge.searches", "status", result.status()).increment();
            meters.summary("libseat.ai.knowledge.hits").record(result.sources().size());
            meters.timer("libseat.ai.knowledge.duration").record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            log.debug("Knowledge generation={} status={} hits={}", result.indexVersion(), result.status(), result.sources().size());
        }
    }
    public KnowledgeStore.SectionView section(String source, String section, String version, UserRole role) {
        var backend = infrastructure.getIfAvailable();
        if (backend == null) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, Messages.message("knowledgeService.message"));
        try { return backend.store().section(source, section, version, role); }
        catch (BusinessException e) { throw e; }
        catch (RuntimeException e) { throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, Messages.message("knowledgeService.message2")); }
    }
    public java.time.Duration timeout() { return properties.getTimeout(); }
    public void failed(Throwable error) { meters.counter("libseat.ai.knowledge.failures", "reason", "timeout").increment(); }
}
