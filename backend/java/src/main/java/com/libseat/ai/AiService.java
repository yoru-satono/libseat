package com.libseat.ai;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.libseat.persistence.model.UserRow;
import com.libseat.entity.UserRole;
import com.libseat.ai.knowledge.KnowledgeEvidence;
import com.libseat.ai.action.AiActionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
@RequiredArgsConstructor
@Slf4j
public class AiService {
    private final AiProperties properties;
    private final AiConversations conversations;
    private final ObjectProvider<AiGateway> gateways;
    private final MeterRegistry meters;
    private final ObjectProvider<AiActionService> actions;
    private final ObjectProvider<com.libseat.ai.analytics.AiAnalyticsAccess> analyticsAccess;

    public void authorizeAnalytics(UUID owner) {
        try { analyticsAccess.getObject().requireAdmin(owner); }
        catch(BusinessException denied){conversations.invalidateAnalytics(owner);throw denied;}
    }
    public AiConversations.View createAnalytics(UserRow user){requireEnabled();authorizeAnalytics(user.getId());return conversations.create(user.getId(),UserRole.ADMIN,AiConversations.Purpose.ANALYTICS);}
    public AiConversations.View getAnalytics(UserRow user,UUID id){checkAnalytics(user,id);return conversations.get(user.getId(),id);}
    public void deleteAnalytics(UserRow user,UUID id){checkAnalytics(user,id);conversations.delete(user.getId(),id);}
    public void cancelAnalytics(UserRow user,UUID id,UUID request){checkAnalytics(user,id);conversations.cancel(user.getId(),id,request);}
    public SseEmitter streamAnalytics(UserRow user,UUID id,String message){checkAnalytics(user,id);return stream(user.getId(),id,message,UserRole.ADMIN);}
    private void checkAnalytics(UserRow user,UUID id){requireEnabled();authorizeAnalytics(user.getId());conversations.checkPurpose(user.getId(),id,AiConversations.Purpose.ANALYTICS);}

    public boolean enabled() { return properties.isActive(); }
    public AiConversations.View create(UserRow user) { requireEnabled(); return conversations.create(user.getId(), user.getRole()); }
    public AiConversations.View get(UserRow user, UUID id) {
        checkAudience(user,id); var view=conversations.get(user.getId(),id); var service=actions.getIfAvailable();
        return new AiConversations.View(view.id(),view.expiresAt(),view.messages(),view.generating(),
                service==null?java.util.List.of():service.history(user.getId(),user.getRole(),id));
    }
    public void delete(UserRow user, UUID id) { checkAudience(user, id); delete(user.getId(), id); }
    public void cancel(UserRow user, UUID id, UUID requestId) { checkAudience(user, id); cancel(user.getId(), id, requestId); }
    public SseEmitter stream(UserRow user, UUID id, String message) { checkAudience(user, id); return stream(user.getId(), id, message, user.getRole()); }
    private void checkAudience(UserRow user, UUID id) {
        requireEnabled();
        conversations.checkPurpose(user.getId(),id,AiConversations.Purpose.PERSONAL);
        try { conversations.checkAudience(user.getId(), id, user.getRole()); }
        catch (AiConversations.AudienceChangedException invalid) {
            var service=actions.getIfAvailable(); if(service!=null) service.closeConversation(user.getId(),id); throw invalid;
        }
    }
    public AiConversations.View create(UUID owner) { requireEnabled(); return conversations.create(owner); }
    public AiConversations.View get(UUID owner, UUID id) { requireEnabled();conversations.checkPurpose(owner,id,AiConversations.Purpose.PERSONAL); return conversations.get(owner, id); }
    public void delete(UUID owner, UUID id) {
        requireEnabled(); conversations.checkPurpose(owner,id,AiConversations.Purpose.PERSONAL);conversations.delete(owner,id);
        var service=actions.getIfAvailable(); if(service!=null) service.closeConversation(owner,id);
    }
    public void cancel(UUID owner, UUID id, UUID requestId) { requireEnabled(); conversations.cancel(owner, id, requestId); }

    private void requireEnabled() {
        if (!enabled()) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, Messages.message("aiService.message"));
    }

    public SseEmitter stream(UUID owner, UUID id, String message) {
        conversations.checkPurpose(owner,id,AiConversations.Purpose.PERSONAL);
        return stream(owner, id, message, UserRole.STUDENT);
    }
    private SseEmitter stream(UUID owner, UUID id, String message, UserRole role) {
        requireEnabled();
        var gateway = gateways.getIfAvailable();
        if (gateway == null) throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        var locale = Messages.currentLocale();
        var lease = conversations.begin(owner, id, message);
        boolean analytics=lease.purpose()==AiConversations.Purpose.ANALYTICS;
        var emitter = new SseEmitter(properties.getTimeout().plusSeconds(5).toMillis());
        var finished = new AtomicBoolean();
        var answer = new StringBuilder();
        var results = new java.util.ArrayList<AiQueryResult>();
        var knowledge = new AtomicReference<KnowledgeEvidence>();
        var inputTokens = new AtomicInteger();
        var outputTokens = new AtomicInteger();
        var outcome = new AtomicReference<>("cancelled");
        long started = System.nanoTime();
        String requestId = lease.requestId().toString();

        Runnable cancel = () -> { lease.cancel(); emitter.complete(); };
        lease.onCancel(emitter::complete);
        emitter.onCompletion(lease::cancel);
        emitter.onTimeout(cancel);
        emitter.onError(error -> lease.cancel());

        // Every timeout publisher points at the same absolute deadline, even during output.
        long deadlineNanos = started + properties.getTimeout().toNanos();
        var subscription = Flux.defer(() -> lease.isClosed() ? Flux.<AiGateway.Chunk>empty() : gateway.stream(
                        new AiGateway.Request(owner, lease.prompt(), () -> !lease.isClosed() && System.nanoTime() < deadlineNanos, role,
                                id,lease.requestId(),analytics || actions.getIfAvailable()==null?java.util.List.of():Messages.withLocale(locale, () -> actions.getObject().history(owner,role,id)),lease.purpose(),locale)))
                .subscribeOn(Schedulers.boundedElastic())
                .doOnSubscribe(ignored -> send(emitter, "start", Map.of("requestId", requestId, "conversationId", id)))
                .timeout(Mono.delay(properties.getTimeout()), ignored -> Mono.delay(
                        Duration.ofNanos(Math.max(0, deadlineNanos - System.nanoTime()))))
                .doFinally(signal -> {
                    lease.cancel();
                    if (finished.compareAndSet(false, true)) {
                        meters.counter("libseat.ai.requests", "outcome", outcome.get()).increment();
                        meters.timer("libseat.ai.duration", "outcome", outcome.get())
                                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
                        boolean known = inputTokens.get() + outputTokens.get() > 0;
                        if (known) {
                            meters.counter("libseat.ai.tokens", "kind", "input").increment(inputTokens.get());
                            meters.counter("libseat.ai.tokens", "kind", "output").increment(outputTokens.get());
                        } else meters.counter("libseat.ai.usage.missing").increment();
                        log.info("AI request={} outcome={} durationMs={} inputTokens={} outputTokens={} usageKnown={}",
                                requestId, outcome.get(), Duration.ofNanos(System.nanoTime() - started).toMillis(),
                                inputTokens.get(), outputTokens.get(), known);
                    }
                }).subscribe(chunk -> {
                    if (lease.isClosed()) return;
                    if(analytics) authorizeAnalytics(owner);
                    if(chunk.action()!=null) send(emitter,"action_proposed",chunk.action());
                    if (chunk.knowledge() != null) {
                        knowledge.set(chunk.knowledge());
                        send(emitter, "knowledge_sources", chunk.knowledge());
                    }
                    if (chunk.result() != null) {
                        if (results.size() >= 8) throw new IllegalStateException("Too many query results");
                        results.add(chunk.result());
                        send(emitter, "tool_result", chunk.result());
                    }
                    if (chunk.inputTokens() + chunk.outputTokens() > 0) {
                        inputTokens.set(chunk.inputTokens()); outputTokens.set(chunk.outputTokens());
                    }
                    if (!chunk.text().isEmpty()) {
                        if (answer.length() + chunk.text().length() > 20000) throw new IllegalStateException("Response too long");
                        answer.append(chunk.text());
                        if(!analytics) send(emitter, "delta", Map.of("text", chunk.text()));
                    }
                }, error -> {
                    outcome.set(error instanceof TimeoutException ? "timeout" : "failed");
                    BusinessException analyticsError=null;
                    if(analytics)for(Throwable cause=error;cause!=null;cause=cause.getCause())if(cause instanceof BusinessException b && b.getReason()!=null && b.getReason().startsWith("ANALYTICS_")){analyticsError=b;break;}
                    String failureReason=analyticsError==null?(error instanceof TimeoutException?"AI_RESPONSE_TIMEOUT":"AI_GENERATION_FAILED"):analyticsError.getReason();
                    String failureMessage=analyticsError==null?(error instanceof TimeoutException?Messages.text(locale,"aiService.message2"):Messages.text(locale,"aiService.message3")):Messages.text(locale,"online.error."+failureReason);
                    if (!lease.isClosed()) {
                        try { send(emitter, "error", Map.of("code", "C0002", "message",
                                failureMessage,
                                "reason", failureReason)); }
                        catch (RuntimeException ignored) { /* disconnected client */ }
                    }
                    lease.cancel();
                }, () -> {
                    if(analytics){try{authorizeAnalytics(owner);}catch(BusinessException denied){lease.cancel();return;}}
                    if(analytics){
                        var verified=Messages.withLocale(locale, () -> com.libseat.ai.analytics.AiAnalyticsAnswer.render(results));
                        if(verified!=null){answer.setLength(0);answer.append(verified);}
                        if(!answer.isEmpty())send(emitter,"delta",Map.of("text",answer.toString()));
                    }
                    if (answer.isEmpty()) {
                        outcome.set("failed");
                        try { send(emitter, "error", Map.of("code", "C0002", "message", Messages.text(locale, "aiService.message4"),
                                "reason", "AI_EMPTY_RESPONSE")); }
                        finally { lease.cancel(); }
                    } else if (lease.complete(answer.toString(), results, knowledge.get())) {
                        outcome.set("succeeded");
                        try { send(emitter, "done", Map.of("inputTokens", inputTokens.get(), "outputTokens", outputTokens.get(),
                                "usageKnown", inputTokens.get() + outputTokens.get() > 0)); }
                        finally { emitter.complete(); }
                    }
                });
        lease.subscribe(subscription);
        return emitter;
    }

    private static void send(SseEmitter emitter, String event, Object data) {
        try { emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON)); }
        catch (IOException error) { throw new IllegalStateException("Stream disconnected"); }
    }
}
