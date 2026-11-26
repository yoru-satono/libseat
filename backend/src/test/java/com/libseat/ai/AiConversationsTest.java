package com.libseat.ai;

import com.libseat.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.Disposables;
import static org.junit.jupiter.api.Assertions.*;

class AiConversationsTest {
    @Test void roleChangesInvalidateOldKnowledgeHistoryAndCancelActiveGeneration() {
        UUID reader = UUID.randomUUID();
        var id = store.create(reader, com.libseat.entity.UserRole.ADMIN).id();
        var lease = store.begin(reader, id, "管理员问题");
        assertThrows(BusinessException.class, () -> store.checkAudience(reader, id, com.libseat.entity.UserRole.STUDENT));
        assertTrue(lease.isClosed());
        assertThrows(BusinessException.class, () -> store.get(reader, id));
        var second = store.create(reader).id();
        store.checkAudience(reader, second, com.libseat.entity.UserRole.TEACHER);
        assertNotNull(store.get(reader, second));
    }
    @Test void successfulSnapshotsAreRestoredAndCancelledSnapshotsAreNotSaved() {
        var owner = UUID.randomUUID();
        var id = store.create(owner).id();
        var result = new AiQueryResult(UUID.randomUUID(), "listLibraries", java.util.Map.of(),
                java.time.OffsetDateTime.now(), java.util.Map.of("total", 0));
        store.begin(owner, id, "查馆").complete("没有匹配", java.util.List.of(result));
        assertEquals(java.util.List.of(result), store.get(owner, id).messages().getLast().results());
        var cancelled = store.begin(owner, id, "再查"); cancelled.cancel();
        assertFalse(cancelled.complete("晚到的回答", java.util.List.of(result)));
        assertEquals(2, store.get(owner, id).messages().size());
    }
    final AiProperties properties = new AiProperties();
    final UUID owner = UUID.randomUUID();
    final AiConversations store = new AiConversations(properties, Clock.systemUTC());

    @Test void otherUsersCannotReadDeleteOrGenerate() {
        var id = store.create(owner).id();
        UUID stranger = UUID.randomUUID();
        assertEquals("A0410", assertThrows(BusinessException.class, () -> store.get(stranger, id)).getErrorCode().getCode());
        assertThrows(BusinessException.class, () -> store.delete(stranger, id));
        assertThrows(BusinessException.class, () -> store.begin(stranger, id, "hello"));
        assertThrows(BusinessException.class, () -> store.cancel(stranger, id, UUID.randomUUID()));
        assertTrue(store.get(owner, id).messages().isEmpty());
    }

    @Test void storesOnlyTenCompletePairsAndCancelledTurnsNeverEnterContext() {
        var id = store.create(owner).id();
        for (int i = 0; i < 12; i++) assertTrue(store.begin(owner, id, "q" + i).complete("a" + i));
        var cancelled = store.begin(owner, id, "cancelled");
        cancelled.cancel();
        assertFalse(cancelled.complete("late completion"));
        var history = store.get(owner, id).messages();
        assertEquals(20, history.size());
        assertEquals("q2", history.getFirst().content());
        assertEquals("a11", history.getLast().content());
        var next = store.begin(owner, id, "next");
        assertEquals(21, next.prompt().size());
        assertTrue(next.prompt().stream().noneMatch(turn -> turn.content().contains("cancelled")));
        next.cancel();
    }

    @Test void cancellationDisposesProviderAndDoesNotCancelANewerRequest() {
        var id = store.create(owner).id();
        var lease = store.begin(owner, id, "first");
        var disposable = Disposables.single();
        lease.subscribe(disposable);
        store.cancel(owner, id, lease.requestId());
        assertTrue(disposable.isDisposed());
        var next = store.begin(owner, id, "second");
        store.cancel(owner, id, lease.requestId());
        assertFalse(next.isClosed());
        store.delete(owner, id);
        assertTrue(next.isClosed());
        assertThrows(BusinessException.class, () -> store.get(owner, id));
    }

    @Test void concurrentRequestsFromOneUserHaveExactlyOneWinner() throws Exception {
        var id = store.create(owner).id();
        var ready = new CountDownLatch(5);
        var start = new CountDownLatch(1);
        var wins = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = java.util.stream.IntStream.range(0, 5).mapToObj(i -> pool.submit(() -> {
                ready.countDown(); start.await();
                try { store.begin(owner, id, "q"); wins.incrementAndGet(); }
                catch (BusinessException expected) { assertEquals("C0002", expected.getErrorCode().getCode()); }
                return null;
            })).toList();
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)); start.countDown();
            for (var job : jobs) job.get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals(1, wins.get());
        store.delete(owner, id);
    }

    @Test void limitsApplyAcrossSessionsAndUsersAndSlotsAreReleased() {
        properties.setMaxConcurrent(1);
        var id = store.create(owner).id();
        var second = store.create(owner).id();
        var stranger = UUID.randomUUID();
        var other = store.create(stranger).id();
        var lease = store.begin(owner, id, "q");
        assertThrows(BusinessException.class, () -> store.begin(owner, second, "q"));
        assertThrows(BusinessException.class, () -> store.begin(stranger, other, "q"));
        lease.cancel();
        store.begin(stranger, other, "q").cancel();
        properties.setMaxSessionsPerUser(2);
        assertThrows(BusinessException.class, () -> store.create(owner));
        properties.setMaxSessions(3);
        assertThrows(BusinessException.class, () -> store.create(UUID.randomUUID()));
    }

    @Test void expiredSessionsAreRemovedAndCapacityReclaimed() {
        var time = new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-11-26T00:00:00Z"));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneId.of("UTC"); }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return time.get(); }
        };
        properties.setMaxSessions(1);
        var sessions = new AiConversations(properties, clock);
        var old = sessions.create(owner).id();
        time.set(time.get().plus(Duration.ofMinutes(30)));
        assertThrows(BusinessException.class, () -> sessions.get(owner, old));
        assertNotEquals(old, sessions.create(owner).id());
    }
}
