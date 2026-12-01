package com.libseat.ai;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.libseat.entity.UserRole;
import com.libseat.ai.knowledge.KnowledgeEvidence;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.Disposables;

/** Atomic ownership, capacity and history management for this single-instance AI0. */
@Component
public class AiConversations {
    public enum Purpose { PERSONAL, ANALYTICS }
    public static final class AudienceChangedException extends BusinessException {
        public AudienceChangedException() { super(ErrorCode.RESOURCE_NOT_FOUND, Messages.text("aiConversations.message")); }
    }
    public record View(UUID id, Instant expiresAt, List<AiGateway.Turn> messages, boolean generating,
            List<com.libseat.ai.action.AiActionView> actions) {
        public View(UUID id, Instant expiresAt, List<AiGateway.Turn> messages, boolean generating) { this(id,expiresAt,messages,generating,List.of()); }
    }

    private static final class Conversation {
        final UUID id = UUID.randomUUID();
        final UUID owner;
        final boolean administrator;
        final Purpose purpose;
        final List<AiGateway.Turn> turns = new ArrayList<>();
        Instant touched;
        Lease active;
        Conversation(UUID owner, Instant touched, UserRole role,Purpose purpose) { this.owner = owner; this.touched = touched; this.administrator = role == UserRole.ADMIN;this.purpose=purpose; }
    }

    public final class Lease {
        private final UUID requestId = UUID.randomUUID();
        private final Conversation conversation;
        private final String message;
        private final List<AiGateway.Turn> prompt;
        private final AiRequestLimiter.Permit permit;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final Disposable.Swap subscription = Disposables.swap();
        private volatile Runnable onCancel = () -> {};

        private Lease(Conversation conversation, String message, AiRequestLimiter.Permit permit) {
            this.permit = permit;
            this.conversation = conversation;
            this.message = message;
            var messages = new ArrayList<>(conversation.turns);
            messages.add(new AiGateway.Turn("user", message));
            this.prompt = List.copyOf(messages);
        }
        public List<AiGateway.Turn> prompt() { return prompt; }
        public UUID id() { return conversation.id; }
        public UUID requestId() { return requestId; }
        public Purpose purpose() { return conversation.purpose; }
        public boolean isClosed() { return closed.get(); }
        public void subscribe(Disposable disposable) { subscription.update(disposable); }
        public void onCancel(Runnable callback) {
            onCancel = callback;
            if (isClosed()) callback.run();
        }
        public boolean complete(String answer) { return complete(answer, List.of()); }
        public boolean complete(String answer, List<AiQueryResult> results) { return complete(answer, results, null); }
        public boolean complete(String answer, List<AiQueryResult> results, KnowledgeEvidence knowledge) { return release(this, answer, results, knowledge); }
        public void cancel() {
            if (release(this, null, List.of(), null)) {
                subscription.dispose();
                onCancel.run();
            }
        }
    }

    private final AiProperties properties;
    private final Clock clock;
    private final AiRequestLimiter limiter;
    private final Map<UUID, Conversation> conversations = new HashMap<>();
    private final Map<UUID, Lease> activeUsers = new HashMap<>();

    public AiConversations(AiProperties properties, Clock clock) { this(properties, clock, new AiRequestLimiter(properties)); }
    @org.springframework.beans.factory.annotation.Autowired
    public AiConversations(AiProperties properties, Clock clock, AiRequestLimiter limiter) {
        this.properties = properties; this.clock = clock; this.limiter = limiter;
    }

    public synchronized View create(UUID owner) {
        return create(owner, UserRole.STUDENT);
    }
    public synchronized View create(UUID owner, UserRole role) {
        return create(owner,role,Purpose.PERSONAL);
    }
    public synchronized View create(UUID owner,UserRole role,Purpose purpose) {
        expire();
        if (conversations.size() >= properties.getMaxSessions()
                || conversations.values().stream().filter(c -> c.owner.equals(owner)).count() >= properties.getMaxSessionsPerUser()) {
            throw unavailable(Messages.text("aiConversations.message2"));
        }
        var conversation = new Conversation(owner, clock.instant(), role,purpose);
        conversations.put(conversation.id, conversation);
        return view(conversation);
    }

    public synchronized View get(UUID owner, UUID id) { return view(owned(owner, id)); }
    public synchronized void checkPurpose(UUID owner,UUID id,Purpose purpose) {
        if(owned(owner,id).purpose!=purpose) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
    }
    public synchronized void invalidateAnalytics(UUID owner) {
        var ids=conversations.values().stream().filter(c -> c.owner.equals(owner) && c.purpose==Purpose.ANALYTICS).map(c -> c.id).toList();
        for(var id:ids){var c=conversations.remove(id);if(c.active!=null)c.active.cancel();}
    }

    public synchronized void checkAudience(UUID owner, UUID id, UserRole role) {
        var conversation = owned(owner, id);
        if (conversation.administrator != (role == UserRole.ADMIN)) {
            conversations.remove(id);
            if (conversation.active != null) conversation.active.cancel();
            throw new AudienceChangedException();
        }
    }

    public synchronized void delete(UUID owner, UUID id) {
        var conversation = owned(owner, id);
        conversations.remove(id);
        if (conversation.active != null) conversation.active.cancel();
    }

    public synchronized void cancel(UUID owner, UUID id, UUID requestId) {
        var conversation = owned(owner, id);
        if (conversation.active != null && conversation.active.requestId().equals(requestId)) conversation.active.cancel();
    }

    public synchronized Lease begin(UUID owner, UUID id, String message) {
        var conversation = owned(owner, id);
        var lease = new Lease(conversation, message, limiter.acquire(owner));
        conversation.active = lease;
        conversation.touched = clock.instant();
        activeUsers.put(owner, lease);
        return lease;
    }

    private synchronized boolean release(Lease lease, String answer, List<AiQueryResult> results, KnowledgeEvidence knowledge) {
        if (!lease.closed.compareAndSet(false, true)) return false;
        var conversation = lease.conversation;
        if (answer != null && conversations.get(conversation.id) == conversation) {
            conversation.turns.add(new AiGateway.Turn("user", lease.message));
            conversation.turns.add(new AiGateway.Turn("assistant", answer, results, knowledge));
            if (conversation.turns.size() > 20) conversation.turns.subList(0, conversation.turns.size() - 20).clear();
        }
        conversation.active = null;
        conversation.touched = clock.instant();
        activeUsers.remove(conversation.owner, lease);
        lease.permit.close();
        return true;
    }

    private Conversation owned(UUID owner, UUID id) {
        expire();
        var conversation = conversations.get(id);
        if (conversation == null || !conversation.owner.equals(owner)) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        return conversation;
    }

    private void expire() {
        var expired = conversations.values().stream()
                .filter(c -> !c.touched.plus(properties.getSessionTtl()).isAfter(clock.instant())).toList();
        for (var conversation : expired) {
            conversations.remove(conversation.id);
            if (conversation.active != null) conversation.active.cancel();
        }
    }

    private View view(Conversation conversation) {
        return new View(conversation.id, conversation.touched.plus(properties.getSessionTtl()),
                List.copyOf(conversation.turns), conversation.active != null);
    }

    private static BusinessException unavailable(String message) { return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE, message); }
}
