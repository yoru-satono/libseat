package com.libseat.repository;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.common.ErrorCode;
import com.libseat.dto.auth.*;
import com.libseat.dto.reservation.*;
import com.libseat.dto.seat.CreateSeatRequest;
import com.libseat.dto.user.UpdateProfileRequest;
import com.libseat.dto.waitlist.JoinWaitlistRequest;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.service.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

/** Real committed transactions, separate connections, no sleeps or shared seed accounts. */
@Import(BookingWorkflowIntegrationTest.TimeConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class BookingWorkflowIntegrationTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;
    static class MutableClock extends Clock {
        final AtomicReference<Instant> current = new AtomicReference<>();
        void at(String time) { current.set(LocalDate.of(2026, 11, 19).atTime(LocalTime.parse(time)).atZone(getZone()).toInstant()); }
        public ZoneId getZone() { return ZoneId.of("Asia/Shanghai"); }
        public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        public Instant instant() { return current.get(); }
    }
    @TestConfiguration static class TimeConfiguration {
        @Bean @Primary MutableClock mutableClock() { var c = new MutableClock(); c.at("10:00"); return c; }
    }
    @Autowired MutableClock time;
    @Autowired ReservationService booking;
    @Autowired WaitlistService queue;
    @Autowired AuthService auth;
    @Autowired UserService profiles;
    @Autowired SeatService seatService;
    @Autowired UserMapper users;
    @Autowired LibraryMapper libraries;
    @Autowired SystemRulesMapper rules;
    @Autowired ReservationMapper reservations;
    @Autowired WaitlistMapper waitlists;
    @Autowired EmailTokenMapper tokens;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean EmailService email;
    UserRow owner, guest;
    UUID libraryId, seatId;
    String qr;
    final LocalDate date = LocalDate.of(2026, 11, 19);

    @BeforeEach void seed() {
        time.at("10:00");
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            var lib = new LibraryRow(); lib.setName("integration-" + UUID.randomUUID()); fixtures.insert(lib); libraryId = lib.getId();
            owner = user(); guest = user();
            var rule = new SystemRulesRow(); rule.setLibraryId(lib.getId()); fixtures.insert(rule);
            var req = new CreateSeatRequest(); req.setLibraryId(libraryId); req.setSeatNo("01"); req.setFloor((short)1); req.setArea(SeatArea.QUIET);
            seatId = seatService.createSeat(req).id(); qr = seatService.qrToken(seatId);
        });
    }
    UserRow user() {
        var u = new UserRow(); u.setUserNo(UUID.randomUUID().toString().substring(0, 18)); u.setRealName("测试");
        u.setEmail(UUID.randomUUID()+"@example.test"); u.setPasswordHash(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("Password123"));
        u.setStatus(UserStatus.ACTIVE); u.setRole(UserRole.STUDENT); return fixtures.insert(u);
    }
    @AfterEach void cleanup() {
        if (owner == null) return;
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            jdbc.update("DELETE FROM notifications WHERE user_id IN (?,?)", owner.getId(), guest.getId());
            jdbc.update("DELETE FROM waitlists WHERE user_id IN (?,?)", owner.getId(), guest.getId());
            jdbc.update("DELETE FROM reservations WHERE user_id IN (?,?)", owner.getId(), guest.getId());
            jdbc.update("DELETE FROM system_rules WHERE library_id=?", libraryId);
            jdbc.update("DELETE FROM seats WHERE library_id=?", libraryId);
            jdbc.update("DELETE FROM libraries WHERE library_id=?", libraryId);
            jdbc.update("DELETE FROM users WHERE user_id IN (?,?)", owner.getId(), guest.getId());
        });
    }
    ReservationResponse reserve(UserRow u, String start, String end) {
        var req = new CreateReservationRequest(); req.setSeatId(seatId); req.setDate(date); req.setStartTime(LocalTime.parse(start)); req.setEndTime(LocalTime.parse(end));
        return booking.createReservation(u.getId(), req);
    }
    void checkin(UserRow u, UUID id) { var req = new CheckInRequest(); req.setQrToken(qr); booking.checkIn(u.getId(), id, req); }
    void error(Runnable call, ErrorCode code) { assertThatThrownBy(call::run).isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("errorCode", code); }
    void changeRules(java.util.function.Consumer<SystemRulesRow> change) {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {var row=rules.findByLibraryId(libraryId).orElseThrow();change.accept(row);fixtures.update(row);});
    }

    @Test void newSeatHasUsablePrivateQrToken() {
        assertThat(qr).matches("[0-9a-f]{64}");
        var r = reserve(owner, "10:00", "11:00"); checkin(owner, r.id());
        assertThat(booking.getReservation(owner.getId(), r.id()).status()).isEqualTo(ReservationStatus.CHECKED_IN);
    }
    @Test void checkoutIsIdempotentAndReleasesTheUnusedInterval() {
        var r = reserve(owner, "10:00", "12:00"); checkin(owner, r.id()); time.at("10:30");
        var result = booking.checkout(owner.getId(), r.id());
        assertThat(result.status()).isEqualTo(ReservationStatus.COMPLETED);
        assertThat(result.startTime()).isEqualTo(LocalTime.of(10,0)); assertThat(result.endTime()).isEqualTo(LocalTime.of(12,0));
        assertThat(booking.checkout(owner.getId(), r.id()).completedAt()).isEqualTo(result.completedAt());
        assertThat(reserve(guest, "10:30", "12:00").status()).isEqualTo(ReservationStatus.ACTIVE);
    }
    @Test void checkoutRequiresOwnershipAndCheckin() {
        var r = reserve(owner, "10:00", "12:00");
        error(() -> booking.checkout(guest.getId(), r.id()), ErrorCode.FORBIDDEN);
        error(() -> booking.checkout(owner.getId(), r.id()), ErrorCode.CHECKOUT_INVALID);
    }
    @Test void checkoutRefundsOnlyUnusedQuota() {
        changeRules(r -> { r.setSingleMaxHours((short)2); r.setDailyMaxHours((short)2); });
        var r = reserve(owner, "10:00", "12:00"); checkin(owner, r.id()); time.at("10:30"); booking.checkout(owner.getId(), r.id());
        reserve(owner, "13:00", "14:30");
        error(() -> reserve(owner, "15:00", "15:30"), ErrorCode.DAILY_LIMIT_EXCEEDED);
    }
    @Test void renewalInheritsCheckinAndCheckoutCancelsFutureContinuation() {
        var r = reserve(owner, "10:00", "11:00"); checkin(owner, r.id()); time.at("10:50");
        var req = new RenewRequest(); req.setNewEndTime(LocalTime.of(12,0)); var next = booking.renew(owner.getId(), r.id(), req);
        assertThat(next.status()).isEqualTo(ReservationStatus.CHECKED_IN); assertThat(next.parentId()).isEqualTo(r.id());
        assertThat(booking.getReservation(owner.getId(), r.id()).canRenew()).isFalse();
        booking.checkout(owner.getId(), r.id());
        assertThat(booking.getReservation(owner.getId(), next.id()).status()).isEqualTo(ReservationStatus.CANCELLED);
        reserve(guest, "11:00", "12:00");
    }
    @Test void checkoutOffersOneContinuousIntervalAcrossRenewalChain() {
        var original = reserve(owner, "10:00", "11:00");
        var waiting = new JoinWaitlistRequest(); waiting.setSeatId(seatId); waiting.setDate(date); waiting.setStartTime(LocalTime.of(10,0)); waiting.setEndTime(LocalTime.of(12,0));
        var candidate = queue.joinWaitlist(guest.getId(), waiting); checkin(owner, original.id()); time.at("10:50");
        var req = new RenewRequest(); req.setNewEndTime(LocalTime.of(12,0)); booking.renew(owner.getId(), original.id(), req);
        booking.checkout(owner.getId(), original.id());
        var offered = waitlists.findById(candidate.id()).orElseThrow();
        assertThat(offered.getOfferedStartTime()).isEqualTo(LocalTime.of(10,50));
        assertThat(offered.getOfferedEndTime()).isEqualTo(LocalTime.of(12,0));
    }
    @Test void unCheckedOrExpiredReservationsCannotRenew() {
        var r = reserve(owner, "10:00", "11:00"); time.at("10:50");
        var req = new RenewRequest(); req.setNewEndTime(LocalTime.of(12,0));
        error(() -> booking.renew(owner.getId(), r.id(), req), ErrorCode.RENEW_WINDOW_CLOSED);
        time.at("10:00"); checkin(owner, r.id()); time.at("11:00");
        error(() -> booking.renew(owner.getId(), r.id(), req), ErrorCode.RENEW_WINDOW_CLOSED);
    }
    @Test void signupFailuresReallyCommitAndFifthFailureLocksAccount() {
        var req = new LoginRequest(); req.setUserNo(owner.getUserNo()); req.setPassword("incorrect");
        for (int i = 1; i <= 5; i++) {
            error(() -> auth.login(req), ErrorCode.WRONG_CREDENTIALS);
            var stored = users.findById(owner.getId()).orElseThrow();
            assertThat(stored.getFailedLoginCount()).isEqualTo((short)(i == 5 ? 0 : i));
        }
        assertThat(users.findById(owner.getId()).orElseThrow().getLockedUntil()).isNotNull();
        req.setPassword("Password123"); error(() -> auth.login(req), ErrorCode.ACCOUNT_LOCKED);
    }
    @Test void oldEmailTokenCannotConfirmAnotherTarget() {
        var req = new UpdateProfileRequest(); req.setEmail("first-"+UUID.randomUUID()+"@example.test"); profiles.updateProfile(owner.getId(), req);
        var old = java.util.Optional.ofNullable(tokens.selectOne(com.baomidou.mybatisplus.core.toolkit.Wrappers.<EmailTokenRow>lambdaQuery().eq(EmailTokenRow::getUserId,owner.getId()).eq(EmailTokenRow::getType,TokenType.EMAIL_CHANGE).isNull(EmailTokenRow::getUsedAt).orderByDesc(EmailTokenRow::getCreatedAt).last("LIMIT 1"))).orElseThrow();
        req.setEmail("second-"+UUID.randomUUID()+"@example.test"); profiles.updateProfile(owner.getId(), req);
        error(() -> auth.confirmEmailChange(old.getToken()), ErrorCode.TOKEN_INVALID);
        var current = java.util.Optional.ofNullable(tokens.selectOne(com.baomidou.mybatisplus.core.toolkit.Wrappers.<EmailTokenRow>lambdaQuery().eq(EmailTokenRow::getUserId,owner.getId()).eq(EmailTokenRow::getType,TokenType.EMAIL_CHANGE).isNull(EmailTokenRow::getUsedAt).orderByDesc(EmailTokenRow::getCreatedAt).last("LIMIT 1"))).orElseThrow();
        auth.confirmEmailChange(current.getToken()); assertThat(users.findById(owner.getId()).orElseThrow().getEmail()).isEqualTo(req.getEmail());
    }
    @Test void concurrentBookingHasExactlyOneWinner() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var jobs = List.of(owner, guest).stream().map(u -> pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try { reserve(u, "11:00", "12:00"); return "ok"; } catch (BusinessException e) { return e.getErrorCode().getCode(); }
            })).toList();
            assertThat(List.of(jobs.get(0).get(20, TimeUnit.SECONDS), jobs.get(1).get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder("ok", "B0200");
        }
    }
    @Test void checkoutOffersRemainingTimeAndConfirmConvertsQueue() {
        var r = reserve(owner, "10:00", "12:00");
        var req = new JoinWaitlistRequest(); req.setSeatId(seatId); req.setDate(date); req.setStartTime(LocalTime.of(10,0)); req.setEndTime(LocalTime.of(12,0));
        var w = queue.joinWaitlist(guest.getId(), req); checkin(owner, r.id()); time.at("10:30"); booking.checkout(owner.getId(), r.id());
        var notified = waitlists.findById(w.id()).orElseThrow();
        assertThat(notified.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED); assertThat(notified.getOfferedStartTime()).isEqualTo(LocalTime.of(10,30));
        var converted = queue.convert(guest.getId(), w.id()); assertThat(converted.startTime()).isEqualTo(LocalTime.of(10,30));
        assertThat(waitlists.findById(w.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.CONVERTED);
        error(() -> queue.convert(guest.getId(), w.id()), ErrorCode.PARAM_INVALID);
    }
    @Test void notifiedUserHasNoExclusiveHoldAndOfferExpires() {
        var r = reserve(owner, "11:00", "12:00");
        var req = new JoinWaitlistRequest(); req.setSeatId(seatId); req.setDate(date); req.setStartTime(LocalTime.of(11,0)); req.setEndTime(LocalTime.of(12,0));
        var w = queue.joinWaitlist(guest.getId(), req); booking.cancelReservation(owner.getId(), r.id(), null);
        assertThat(waitlists.findById(w.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        reserve(owner, "11:00", "12:00"); error(() -> queue.convert(guest.getId(), w.id()), ErrorCode.RESERVATION_CONFLICT);
        time.at("10:06"); queue.expire(w.id()); assertThat(waitlists.findById(w.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.EXPIRED);
    }
    @Test void libraryCheckinGraceOverridesGlobalForNoShow() {
        changeRules(r -> r.setCheckinLateMinutes((short)30)); var r = reserve(owner, "10:00", "12:00"); time.at("10:20");
        booking.processExpiry(r.id()); assertThat(booking.getReservation(owner.getId(), r.id()).status()).isEqualTo(ReservationStatus.ACTIVE);
        time.at("10:31"); booking.processExpiry(r.id()); assertThat(booking.getReservation(owner.getId(), r.id()).status()).isEqualTo(ReservationStatus.NO_SHOW);
    }
    @Test void migrationCanRunTwiceAndBackfillsLegacySeatTokens() {
        jdbc.update("UPDATE seats SET qr_token=NULL WHERE seat_id=?", seatId);
        var source = jdbc.getDataSource();
        var script = new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource("db/migrations/20261119_api_fixes.sql"));
        script.execute(source); var first = seatService.qrToken(seatId); script.execute(source);
        assertThat(first).matches("[0-9a-f]{64}"); assertThat(seatService.qrToken(seatId)).isEqualTo(first);
    }
    @Test void lockedAccountCannotRefreshPreviouslyIssuedToken() {
        var login = new LoginRequest(); login.setUserNo(owner.getUserNo()); login.setPassword("Password123");
        var token = auth.login(login).refreshToken();
        new TransactionTemplate(manager).executeWithoutResult(tx -> fixtures.change(UserRow.class,owner.getId(),row -> row.setStatus(UserStatus.LOCKED)));
        var req = new RefreshTokenRequest(); req.setRefreshToken(token);
        error(() -> auth.refresh(req), ErrorCode.ACCOUNT_LOCKED);
    }
    @Test void renewalCannotExceedDailyQuota() {
        changeRules(r -> { r.setSingleMaxHours((short)2); r.setDailyMaxHours((short)2); });
        var original = reserve(owner, "10:00", "11:00"); checkin(owner, original.id()); time.at("10:50");
        var req = new RenewRequest(); req.setNewEndTime(LocalTime.of(13,0));
        error(() -> booking.renew(owner.getId(), original.id(), req), ErrorCode.DAILY_LIMIT_EXCEEDED);
        assertThat(reservations.findByParentId(original.id())).isEmpty();
    }
    @Test void concurrentReservationsShareOneUserQuotaAcrossSeats() throws Exception {
        changeRules(r -> { r.setSingleMaxHours((short)1); r.setDailyMaxHours((short)1); });
        var req = new CreateSeatRequest(); req.setLibraryId(libraryId); req.setSeatNo("02"); req.setFloor((short)1); req.setArea(SeatArea.QUIET);
        var second = seatService.createSeat(req).id();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var jobs = java.util.stream.IntStream.range(0,2).mapToObj(i -> pool.submit(() -> {
                var create = new CreateReservationRequest(); create.setSeatId(i==0 ? seatId : second); create.setDate(date);
                create.setStartTime(LocalTime.of(13 + i*2,0)); create.setEndTime(LocalTime.of(14 + i*2,0));
                barrier.await(10, TimeUnit.SECONDS);
                try { booking.createReservation(owner.getId(), create); return "ok"; } catch (BusinessException e) { return e.getErrorCode().getCode(); }
            })).toList();
            assertThat(List.of(jobs.get(0).get(20, TimeUnit.SECONDS),jobs.get(1).get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder("ok", "B0210");
        }
    }
    @Test void concurrentRenewalCreatesOnlyOneContinuation() throws Exception {
        var r = reserve(owner,"10:00","11:00"); checkin(owner,r.id()); time.at("10:50");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var barrier = new CyclicBarrier(2);
            var jobs = java.util.stream.IntStream.range(0,2).mapToObj(i -> pool.submit(() -> {
                var req = new RenewRequest(); req.setNewEndTime(LocalTime.of(12,0)); barrier.await(10,TimeUnit.SECONDS);
                try { booking.renew(owner.getId(),r.id(),req); return "ok"; } catch(BusinessException e) { return e.getErrorCode().getCode(); }
            })).toList();
            assertThat(List.of(jobs.get(0).get(20,TimeUnit.SECONDS),jobs.get(1).get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("ok","B0501");
        }
        assertThat(reservations.findByParentId(r.id())).hasSize(1);
    }
    @Test void pastTimesAndInvalidPagesAreBusinessErrors() {
        error(() -> reserve(owner, "09:00", "10:00"), ErrorCode.PARAM_INVALID);
        error(() -> booking.listMyReservations(owner.getId(), null, null, null, 0, 20), ErrorCode.PARAM_INVALID);
        error(() -> booking.listMyReservations(owner.getId(), null, null, null, 1, 101), ErrorCode.PARAM_INVALID);
    }
    com.libseat.dto.waitlist.WaitlistResponse joinGuest() {
        var req=new JoinWaitlistRequest();req.setSeatId(seatId);req.setDate(date);req.setStartTime(LocalTime.of(11,0));req.setEndTime(LocalTime.of(12,0));
        return queue.joinWaitlist(guest.getId(),req);
    }
    long eventCount(UUID id,String type) { return jdbc.queryForObject("select count(*) from waitlist_events where waitlist_id=? and event_type=?",Long.class,id,type); }
    String terminalReason(UUID id) { return jdbc.queryForObject("select terminal_reason from waitlist_events where waitlist_id=? and event_type='TERMINATED'",String.class,id); }
    @Test void recordsCreationAndAllTerminalReasonsWithoutGuessingLegacyHistory() {
        var cancelled=joinGuest();queue.cancelWaitlist(guest.getId(),cancelled.id());
        assertThat(eventCount(cancelled.id(),"CREATED")).isEqualTo(1);assertThat(terminalReason(cancelled.id())).isEqualTo("CANCELLED");
        var waiting=joinGuest();time.at("11:31");queue.expire(waiting.id());
        assertThat(terminalReason(waiting.id())).isEqualTo("WAIT_EXPIRED");
        time.at("10:00");var reservation=reserve(owner,"11:00","12:00");var offered=joinGuest();
        booking.cancelReservation(owner.getId(),reservation.id(),null);
        assertThat(eventCount(offered.id(),"NOTIFIED")).isEqualTo(1);
        var notification=jdbc.queryForMap("select offered_start_time,offered_end_time,notification_deadline from waitlist_events where waitlist_id=? and event_type='NOTIFIED'",offered.id());
        assertThat(notification.values()).doesNotContainNull();
        time.at("10:06");queue.expire(offered.id());assertThat(terminalReason(offered.id())).isEqualTo("OFFER_EXPIRED");
        time.at("10:00");var occupied=reserve(owner,"13:00","14:00");var ineligible=joinGuest();
        jdbc.update("update users set status='LOCKED' where user_id=?",guest.getId());
        queue.notifyNextInQueue(seatId,date,LocalTime.of(11,0),LocalTime.of(12,0));
        assertThat(terminalReason(ineligible.id())).isEqualTo("INELIGIBLE");
        jdbc.update("update users set status='ACTIVE' where user_id=?",guest.getId());
        var legacy=joinGuest();jdbc.update("delete from waitlist_events where waitlist_id=?",legacy.id());queue.cancelWaitlist(guest.getId(),legacy.id());
        assertThat(eventCount(legacy.id(),"CREATED")).isZero();assertThat(eventCount(legacy.id(),"TERMINATED")).isEqualTo(1);
    }
    @Test void confirmationAndOrdinaryMatchingRecordExactlyOneConversionWithReservationLink() {
        var normal=joinGuest();var booked=reserve(guest,"11:00","12:00");
        assertThat(jdbc.queryForObject("select conversion_source from waitlist_events where waitlist_id=? and event_type='TERMINATED'",String.class,normal.id())).isEqualTo("RESERVATION_MATCH");
        assertThat(jdbc.queryForObject("select reservation_id from waitlist_events where waitlist_id=? and event_type='TERMINATED'",UUID.class,normal.id())).isEqualTo(booked.id());
        booking.cancelReservation(guest.getId(),booked.id(),null);
        var occupied=reserve(owner,"11:00","12:00");var confirmed=joinGuest();booking.cancelReservation(owner.getId(),occupied.id(),null);
        queue.convert(guest.getId(),confirmed.id());
        assertThat(eventCount(confirmed.id(),"TERMINATED")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select conversion_source from waitlist_events where waitlist_id=? and event_type='TERMINATED'",String.class,confirmed.id())).isEqualTo("WAITLIST_CONFIRM");
    }
    @Test void eventWriteFailureRollsBackReservationStatusAndNotificationsTogether() {
        var occupied=reserve(owner,"11:00","12:00");var candidate=joinGuest();booking.cancelReservation(owner.getId(),occupied.id(),null);
        long before=jdbc.queryForObject("select count(*) from notifications where user_id=?",Long.class,guest.getId());
        var occupiedLater=reserve(owner,"13:00","14:00");
        var req=new JoinWaitlistRequest();req.setSeatId(seatId);req.setDate(date);req.setStartTime(LocalTime.of(13,0));req.setEndTime(LocalTime.of(14,0));
        var later=queue.joinWaitlist(guest.getId(),req);
        // An injected database failure verifies the real commit boundary, including business writes and event insertion.
        jdbc.execute("CREATE FUNCTION phase4_fail_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'injected event failure'; END $$");
        jdbc.execute("CREATE TRIGGER phase4_fail_event BEFORE INSERT ON waitlist_events FOR EACH ROW EXECUTE FUNCTION phase4_fail_event()");
        try {
            assertThatThrownBy(()->queue.convert(guest.getId(),candidate.id())).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(waitlists.findById(candidate.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
            assertThat(reservations.findByUserIdAndDate(guest.getId(),date)).isEmpty();
            assertThat(jdbc.queryForObject("select count(*) from notifications where user_id=?",Long.class,guest.getId())).isEqualTo(before);
            assertThat(eventCount(candidate.id(),"TERMINATED")).isZero();
            // A failed notification event rolls back the reservation release, state and station notification.
            assertThatThrownBy(()->booking.cancelReservation(owner.getId(),occupiedLater.id(),null)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(booking.getReservation(owner.getId(),occupiedLater.id()).status()).isEqualTo(ReservationStatus.ACTIVE);
            assertThat(waitlists.findById(later.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.WAITING);
            assertThat(eventCount(later.id(),"NOTIFIED")).isZero();
            assertThatThrownBy(()->queue.cancelWaitlist(guest.getId(),candidate.id())).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(waitlists.findById(candidate.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
            req.setStartTime(LocalTime.of(15,0));req.setEndTime(LocalTime.of(16,0));
            assertThatThrownBy(()->queue.joinWaitlist(guest.getId(),req)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("select count(*) from waitlists where user_id=? and start_time='15:00'",Long.class,guest.getId())).isZero();
        } finally {
            jdbc.execute("DROP TRIGGER phase4_fail_event ON waitlist_events");jdbc.execute("DROP FUNCTION phase4_fail_event()");
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"cancel-match","cancel-confirm","expire-match","confirm-match","cancel-expire"})
    void racingTerminationsHaveOneCommittedEvent(String scenario) throws Exception {
        var occupied=reserve(owner,"11:00","12:00");var candidate=joinGuest();booking.cancelReservation(owner.getId(),occupied.id(),null);
        if(scenario.contains("expire"))time.at("10:06");
        Runnable first=scenario.startsWith("cancel")?()->queue.cancelWaitlist(guest.getId(),candidate.id()):scenario.startsWith("expire")?()->queue.expire(candidate.id()):()->queue.convert(guest.getId(),candidate.id());
        Runnable second=scenario.endsWith("match")?()->reserve(guest,"11:00","12:00"):scenario.endsWith("confirm")?()->queue.convert(guest.getId(),candidate.id()):()->queue.expire(candidate.id());
        try(var pool=Executors.newFixedThreadPool(2)) {
            var barrier=new CyclicBarrier(2);
            var jobs=List.of(first,second).stream().map(action->pool.submit(()->{barrier.await(10,TimeUnit.SECONDS);try{action.run();}catch(BusinessException expected){}return true;})).toList();
            for(var job:jobs)assertThat(job.get(20,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(eventCount(candidate.id(),"TERMINATED")).isEqualTo(1);
        var stored=waitlists.findById(candidate.id()).orElseThrow();
        assertThat(stored.getStatus()).isIn(WaitlistStatus.CONVERTED,WaitlistStatus.EXPIRED);
        assertThat(terminalReason(candidate.id()).equals("CONVERTED")).isEqualTo(stored.getStatus()==WaitlistStatus.CONVERTED);
    }

    @Test void withdrawnTemporaryNotificationDoesNotProduceAnEvent() {
        var candidate=joinGuest();time.at("11:30");
        queue.notifyNextInQueue(seatId,date,LocalTime.of(11,0),LocalTime.of(12,0));
        assertThat(waitlists.findById(candidate.id()).orElseThrow().getStatus()).isEqualTo(WaitlistStatus.WAITING);
        assertThat(eventCount(candidate.id(),"NOTIFIED")).isZero();
    }

}
