package com.libseat.repository;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.common.ErrorCode;
import com.libseat.dto.admin.HandleChangeRequestRequest;
import com.libseat.dto.auth.ResetPasswordRequest;
import com.libseat.dto.reservation.*;
import com.libseat.dto.seat.CreateSeatRequest;
import com.libseat.dto.waitlist.JoinWaitlistRequest;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.lang.reflect.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** Real committed transactions; barriers surround unlocked reads, never protected reads. */
@Import(BookingWorkflowIntegrationTest.TimeConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class BusinessErrorRegressionIntegrationTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;
    @Autowired BookingWorkflowIntegrationTest.MutableClock clock;
    @Autowired AuthService auth;
    @Autowired AdminService admin;
    @Autowired ReservationService booking;
    @Autowired WaitlistService queue;
    @Autowired SeatService seats;
    @Autowired UserMapper users;
    @Autowired EmailTokenMapper tokens;
    @Autowired com.libseat.persistence.mapper.EmailTokenMapper tokenWrites;
    @Autowired com.libseat.persistence.mapper.UserChangeRequestMapper requestWrites;
    @Autowired UserChangeRequestMapper requests;
    @Autowired ReservationMapper reservations;
    @Autowired WaitlistMapper waitlists;
    @Autowired LibraryMapper libraries;
    @Autowired SystemRulesMapper rules;
    @Autowired PasswordEncoder passwords;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean EmailService email;
    TransactionTemplate tx;
    UserRow owner, guest, reviewer;
    UUID libraryId, seatId;
    String qr;
    final LocalDate date = LocalDate.of(2026,11,19);
    final List<UUID> userIds = new ArrayList<>();

    @BeforeEach void seed() {
        tx = new TransactionTemplate(manager); clock.at("09:50");
        tx.executeWithoutResult(s -> {
            owner = user(UserRole.STUDENT); guest = user(UserRole.STUDENT); reviewer = user(UserRole.ADMIN);
            var library = new LibraryRow(); library.setName("regression-"+UUID.randomUUID()); fixtures.insert(library); libraryId=library.getId();
            var rule = new SystemRulesRow(); rule.setLibraryId(library.getId()); rule.setSingleMinMinutes((short)15); rule.setCheckinLateMinutes((short)30); fixtures.insert(rule);
            var req = new CreateSeatRequest(); req.setLibraryId(libraryId); req.setSeatNo("01"); req.setFloor((short)1); req.setArea(SeatArea.QUIET);
            seatId=seats.createSeat(req).id(); qr=seats.qrToken(seatId);
        });
    }
    UserRow user(UserRole role) {
        var u=new UserRow(); u.setUserNo(UUID.randomUUID().toString().substring(0,18)); u.setEmail(UUID.randomUUID()+"@example.test");
        u.setRealName("Before"); u.setStatus(UserStatus.ACTIVE); u.setRole(role); u.setPasswordHash(passwords.encode("Original123"));
        fixtures.insert(u); userIds.add(u.getId()); return u;
    }
    @AfterEach void cleanup() {
        tx.executeWithoutResult(s -> {
            for (UUID id:userIds) {
                jdbc.update("DELETE FROM audit_logs WHERE admin_id=?",id);
                jdbc.update("DELETE FROM notifications WHERE user_id=?",id);
                jdbc.update("DELETE FROM email_tokens WHERE user_id=?",id);
                jdbc.update("DELETE FROM user_change_requests WHERE user_id=?",id);
                jdbc.update("DELETE FROM waitlists WHERE user_id=?",id);
                jdbc.update("DELETE FROM reservations WHERE user_id=?",id);
            }
            jdbc.update("DELETE FROM system_rules WHERE library_id=?",libraryId);
            jdbc.update("DELETE FROM seats WHERE library_id=?",libraryId);
            jdbc.update("DELETE FROM libraries WHERE library_id=?",libraryId);
            for(UUID id:userIds) jdbc.update("DELETE FROM users WHERE user_id=?",id);
        });
    }
    EmailTokenRow token(TokenType type) {
        return tx.execute(s -> {
            var t=new EmailTokenRow(); t.setUserId(users.findById(owner.getId()).orElseThrow().getId()); t.setType(type);
            t.setToken(UUID.randomUUID().toString()); t.setExpiresAt(booking.timestamp().plusDays(1)); return fixtures.insert(t);
        });
    }
    void error(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("errorCode",code);
    }
    @Test void lockedAccountCannotActivateOrConsumeToken() {
        var t=token(TokenType.ACTIVATION);
        tx.executeWithoutResult(s -> fixtures.change(UserRow.class,owner.getId(),row -> row.setStatus(UserStatus.LOCKED)));
        error(() -> auth.activate(t.getToken()),ErrorCode.ACCOUNT_LOCKED);
        var stored=users.findById(owner.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(UserStatus.LOCKED); assertThat(stored.getEmailVerifiedAt()).isNull();
        assertThat(tokens.findById(t.getId()).orElseThrow().getUsedAt()).isNull();
    }
    @Test void timedLoginLockAlsoPreventsActivation() {
        var t=token(TokenType.ACTIVATION);
        tx.executeWithoutResult(s -> fixtures.change(UserRow.class,owner.getId(),row -> row.setLockedUntil(booking.timestamp().plusMinutes(30))));
        error(() -> auth.activate(t.getToken()),ErrorCode.ACCOUNT_LOCKED);
        assertThat(tokens.findById(t.getId()).orElseThrow().getUsedAt()).isNull();
    }
    @ParameterizedTest @EnumSource(value=UserStatus.class,names={"INACTIVE","ACTIVE","SUSPENDED"})
    void activationPreservesExistingRestrictions(UserStatus status) {
        var until=booking.timestamp().plusDays(1);
        tx.executeWithoutResult(s -> { var u=users.findById(owner.getId()).orElseThrow(); u.setStatus(status); u.setSuspendedUntil(until); com.libseat.persistence.WriteSupport.update(users,"user_id",u.getId(),"status",status,"suspended_until",until); });
        var t=token(TokenType.ACTIVATION); auth.activate(t.getToken());
        var stored=users.findById(owner.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(status==UserStatus.INACTIVE ? UserStatus.ACTIVE : status);
        assertThat(stored.getSuspendedUntil()).isEqualTo(until); assertThat(stored.getEmailVerifiedAt()).isNotNull();
        error(() -> auth.activate(t.getToken()),ErrorCode.TOKEN_INVALID);
    }
    @Test void cancellingNotifiedCandidateImmediatelyNotifiesNextOnlyOnce() {
        var req=new JoinWaitlistRequest(); req.setSeatId(seatId); req.setDate(date); req.setStartTime(LocalTime.of(11,0)); req.setEndTime(LocalTime.of(12,0));
        var first=queue.joinWaitlist(owner.getId(),req); var second=queue.joinWaitlist(guest.getId(),req);
        queue.notifyNextInQueue(seatId,date,req.getStartTime(),req.getEndTime());
        queue.cancelWaitlist(owner.getId(),first.id());
        assertThat(waitlists.findById(first.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.EXPIRED);
        assertThat(waitlists.findById(second.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        error(() -> queue.cancelWaitlist(owner.getId(),first.id()),ErrorCode.WAITLIST_NOT_CANCELLABLE);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id=? AND type='WAITLIST_AVAILABLE'",Long.class,guest.getId())).isEqualTo(1L);
    }
    ReservationResponse reserve(String end) {
        var req=new CreateReservationRequest(); req.setSeatId(seatId); req.setDate(date); req.setStartTime(LocalTime.of(10,0)); req.setEndTime(LocalTime.parse(end));
        return booking.createReservation(owner.getId(),req);
    }
    void checkin(UUID id) { var req=new CheckInRequest(); req.setQrToken(qr); booking.checkIn(owner.getId(),id,req); }
    @ParameterizedTest @ValueSource(strings={"10:15","10:20"})
    void endedReservationsCannotCheckInAndCountOneNoShow(String at) {
        var r=reserve("10:15"); clock.at(at);
        assertThat(booking.getReservation(owner.getId(),r.id()).canCheckin()).isFalse();
        error(() -> checkin(r.id()),ErrorCode.CHECKIN_WINDOW_CLOSED);
        booking.processExpiry(r.id()); booking.processExpiry(r.id());
        assertThat(reservations.findById(r.id()).orElseThrow().getStatus()).isEqualTo(ReservationStatus.NO_SHOW);
        assertThat(users.findById(owner.getId()).orElseThrow().getNoShowCount()).isEqualTo((short)1);
    }
    @Test void checkinJustBeforeEndStillSucceeds() {
        var r=reserve("10:15"); clock.at("10:14:59");
        assertThat(booking.getReservation(owner.getId(),r.id()).canCheckin()).isTrue(); checkin(r.id());
    }
    @Test void graceDeadlineIsInclusiveWhenReservationHasNotEnded() {
        var r=reserve("11:00"); clock.at("10:30"); booking.processExpiry(r.id()); checkin(r.id());
        assertThat(reservations.findById(r.id()).orElseThrow().getStatus()).isEqualTo(ReservationStatus.CHECKED_IN);
    }

    /** Pause actual unlocked repository reads, retaining their managed entities in separate transactions. */
    @SuppressWarnings("unchecked")
    <T> T gated(Class<T> type,T real,String methodName,Object key,CyclicBarrier bothRead,CountDownLatch firstCommitted,Set<Integer> pids) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args) -> {
            Object result;
            try { result=method.invoke(real,args); } catch(InvocationTargetException e) { throw e.getCause(); }
            if(method.getName().equals(methodName) && Objects.equals(args[0],key)) {
                pids.add(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class));
                bothRead.await(15,TimeUnit.SECONDS);
                if(Thread.currentThread().getName().equals("regression-second")) assertThat(firstCommitted.await(15,TimeUnit.SECONDS)).isTrue();
            }
            return result;
        });
    }
    List<String> race(Runnable first,Runnable second,CountDownLatch committed) throws Exception {
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(() -> { Thread.currentThread().setName("regression-first"); try { return outcome(first); } finally { committed.countDown(); } });
            var b=pool.submit(() -> { Thread.currentThread().setName("regression-second"); return outcome(second); });
            return List.of(a.get(30,TimeUnit.SECONDS),b.get(30,TimeUnit.SECONDS));
        }
    }
    String outcome(Runnable call) {
        try { tx.executeWithoutResult(s -> call.run()); return "ok"; }
        catch(BusinessException e) { return e.getErrorCode().getCode(); }
    }
    @ParameterizedTest @EnumSource(value=ChangeRequestStatus.class,names={"APPROVED","REJECTED"})
    void concurrentReviewCommitsOnlyFirstDecision(ChangeRequestStatus firstAction) throws Exception {
        UUID id=tx.execute(s -> {
            var cr=new UserChangeRequestRow(); cr.setUserId(users.findById(owner.getId()).orElseThrow().getId()); cr.setFieldName("realName");
            cr.setOldValue("Before"); cr.setNewValue("After"); return fixtures.insert(cr).getId();
        });
        var first=new HandleChangeRequestRequest(); first.setAction(firstAction);
        var second=new HandleChangeRequestRequest(); second.setAction(firstAction==ChangeRequestStatus.APPROVED ? ChangeRequestStatus.REJECTED : ChangeRequestStatus.APPROVED);
        var done=new CountDownLatch(1); var pids=ConcurrentHashMap.<Integer>newKeySet();
        Object target=AopTestUtils.getUltimateTargetObject(admin);
        var gate=gated(com.libseat.persistence.mapper.UserChangeRequestMapper.class,requestWrites,"findById",id,new CyclicBarrier(2),done,pids);
        ReflectionTestUtils.setField(target,"changeRequestRepository",gate);
        List<String> result;
        try { result=race(() -> admin.handleChangeRequest(id,reviewer.getId(),first),() -> admin.handleChangeRequest(id,reviewer.getId(),second),done); }
        finally { ReflectionTestUtils.setField(target,"changeRequestRepository",requestWrites); }
        assertThat(result).containsExactly("ok",ErrorCode.PARAM_INVALID.getCode()); assertThat(pids).hasSize(2);
        assertThat(requests.findById(id).orElseThrow().getStatus()).isEqualTo(firstAction);
        assertThat(users.findById(owner.getId()).orElseThrow().getRealName()).isEqualTo(firstAction==ChangeRequestStatus.APPROVED ? "After":"Before");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE target_id=?",Long.class,id.toString())).isEqualTo(1L);
    }
    @RepeatedTest(3) void concurrentResetConsumesTokenOnlyOnce() throws Exception {
        var t=token(TokenType.PASSWORD_RESET);
        var first=new ResetPasswordRequest(); first.setToken(t.getToken()); first.setNewPassword("FirstPass123");
        var second=new ResetPasswordRequest(); second.setToken(t.getToken()); second.setNewPassword("SecondPass123");
        var done=new CountDownLatch(1); var pids=ConcurrentHashMap.<Integer>newKeySet();
        Object target=AopTestUtils.getUltimateTargetObject(auth);
        var gate=gated(com.libseat.persistence.mapper.EmailTokenMapper.class,tokenWrites,"findByToken",t.getToken(),new CyclicBarrier(2),done,pids);
        ReflectionTestUtils.setField(target,"emailTokenRepository",gate);
        List<String> result;
        try { result=race(() -> auth.resetPassword(first),() -> auth.resetPassword(second),done); }
        finally { ReflectionTestUtils.setField(target,"emailTokenRepository",tokenWrites); }
        assertThat(result).containsExactly("ok",ErrorCode.TOKEN_INVALID.getCode()); assertThat(pids).hasSize(2);
        assertThat(passwords.matches("FirstPass123",users.findById(owner.getId()).orElseThrow().getPasswordHash())).isTrue();
        assertThat(tokens.findById(t.getId()).orElseThrow().getUsedAt()).isNotNull();
        error(() -> auth.resetPassword(second),ErrorCode.TOKEN_INVALID);
    }
}
