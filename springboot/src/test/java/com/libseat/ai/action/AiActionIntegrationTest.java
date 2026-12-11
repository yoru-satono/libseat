package com.libseat.ai.action;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.ai.*;
import com.libseat.dto.reservation.*;
import com.libseat.dto.waitlist.JoinWaitlistRequest;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.TestcontainersConfig;
import com.libseat.service.*;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.enabled=true","ai.api-key=fixture-key","ai.knowledge.enabled=false"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiActionIntegrationTest {
    @Autowired FixtureRows fixtures;
    @Autowired AiActionService actions;
    @Autowired AiQueryTools queries;
    @Autowired ReservationService reservations;
    @Autowired WaitlistService waitlists;
    @Autowired TransactionTemplate tx;

    @Autowired JdbcTemplate jdbc;
    @MockitoBean Clock clock;
    final AtomicReference<Instant> now = new AtomicReference<>();
    UserRow owner, other;
    LibraryRow library;
    SeatRow seat;
    UUID conversation;
    final LocalDate date=LocalDate.of(2026,11,27);

    @BeforeEach void setup() {
        now.set(Instant.parse("2026-11-26T02:00:00Z"));
        when(clock.instant()).thenAnswer(ignored -> now.get()); when(clock.getZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        conversation=UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            owner=user(); other=user(); library=new LibraryRow(); library.setName("AI3-"+UUID.randomUUID()); fixtures.insert(library);
            seat=new SeatRow(); seat.setLibraryId(library.getId()); seat.setSeatNo("0-Q-001"); seat.setFloor((short)0); seat.setArea(SeatArea.QUIET);
            seat.setHasPower(true); seat.setQrToken(UUID.randomUUID().toString()); fixtures.insert(seat);
            var rules=new SystemRulesRow(); rules.setLibraryId(library.getId()); fixtures.insert(rules);
        });
    }
    @AfterEach void cleanup() {
        jdbc.execute("drop trigger if exists ai3_fail_receipt on ai_actions"); jdbc.execute("drop function if exists ai3_fail_receipt()");
        tx.executeWithoutResult(status -> {
            for(String table:List.of("ai_actions","waitlists","notifications","reservations"))
                jdbc.update("delete from "+table+" where "+(table.equals("ai_actions")?"owner_id":"user_id")+" in (?,?)",owner.getId(),other.getId());
            jdbc.update("delete from system_rules where library_id=?",library.getId());
            jdbc.update("delete from seats where library_id=?",library.getId()); jdbc.update("delete from libraries where library_id=?",library.getId());
            jdbc.update("delete from users where user_id in (?,?)",owner.getId(),other.getId());
        });
    }
    UserRow user() {
        var user=new UserRow(); String suffix=UUID.randomUUID().toString().substring(0,12);
        user.setUserNo("AI3"+suffix); user.setRealName("测试读者"); user.setEmail(suffix+"@example.test");
        user.setPasswordHash("fixture-hash"); user.setRole(UserRole.STUDENT); user.setStatus(UserStatus.ACTIVE); fixtures.insert(user); return user;
    }
    CreateReservationRequest request() {
        var request=new CreateReservationRequest(); request.setSeatId(seat.getId()); request.setDate(date);
        request.setStartTime(LocalTime.of(14,0)); request.setEndTime(LocalTime.of(16,0)); return request;
    }
    AiActionView prepare() { return prepare(LocalTime.of(16,0)); }
    AiActionView prepare(LocalTime end) {
        var query=new AiQueryTools.SeatQuery(library.getId(),date,LocalTime.of(14,0),end,null,null,null,null,null,1);
        var source=new AiQueryResult(UUID.randomUUID(),"searchAvailableSeats",query,OffsetDateTime.now(clock),queries.searchAvailableSeats(query));
        return actions.prepare(owner.getId(),UserRole.STUDENT,conversation,UUID.randomUUID(),source.id(),
                AiActionSelection.resolve("CREATE",source,seat.getId()),() -> true);
    }
    AiActionView prepareCancel(UUID reservationId) {
        var source=new AiQueryResult(UUID.randomUUID(),"getMyReservation",new AiQueryTools.ReservationQuery(reservationId),
                OffsetDateTime.now(clock),queries.getMyReservation(owner.getId(),new AiQueryTools.ReservationQuery(reservationId)));
        return actions.prepare(owner.getId(),UserRole.STUDENT,conversation,UUID.randomUUID(),source.id(),AiActionSelection.resolve("CANCEL",source,reservationId),() -> true);
    }
    long reservationsCount(){return jdbc.queryForObject("select count(*) from reservations where user_id in (?,?)",Long.class,owner.getId(),other.getId());}
    long notificationsCount(){return jdbc.queryForObject("select count(*) from notifications where user_id in (?,?)",Long.class,owner.getId(),other.getId());}

    @Test void preparingDoesNotWriteBusinessAndRepeatedConfirmationReturnsSameReceipt() {
        var action=prepare(); assertThat(action.status()).isEqualTo("PENDING"); assertThat(reservationsCount()).isZero(); assertThat(notificationsCount()).isZero();
        assertThat(prepare().id()).isEqualTo(action.id());
        var first=actions.confirm(owner.getId(),action.id()); var second=actions.confirm(owner.getId(),action.id());
        assertThat(first.status()).isEqualTo("SUCCEEDED"); assertThat(second).isEqualTo(first);
        assertThat(reservationsCount()).isEqualTo(1); assertThat(notificationsCount()).isEqualTo(1);
        assertThat(actions.get(owner.getId(),action.id()).result()).isEqualTo(first.result());
        assertThat(actions.history(owner.getId(),UserRole.STUDENT,conversation).getFirst().status()).isEqualTo("SUCCEEDED");
    }
    @Test void concurrentConfirmationCreatesExactlyOneReservationAndNotification() throws Exception {
        var action=prepare(); var start=new CountDownLatch(1); var futures=new ArrayList<Future<AiActionView>>();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            for(int i=0;i<8;i++) futures.add(executor.submit(() -> {start.await();return actions.confirm(owner.getId(),action.id());}));
            start.countDown(); var ids=new HashSet<UUID>();
            for(var future:futures){var result=future.get(15,TimeUnit.SECONDS); assertThat(result.status()).isEqualTo("SUCCEEDED");ids.add(result.result().id());}
            assertThat(ids).hasSize(1);
        }
        assertThat(reservationsCount()).isEqualTo(1); assertThat(notificationsCount()).isEqualTo(1);
    }
    @Test void expirationAtExactDeadlinePreventsWrites() {
        var action=prepare(); now.set(action.expiresAt());
        assertThat(actions.confirm(owner.getId(),action.id()).status()).isEqualTo("EXPIRED");
        assertThat(actions.confirm(owner.getId(),action.id()).status()).isEqualTo("EXPIRED"); assertThat(reservationsCount()).isZero();
    }
    @Test void crossUserCannotReadConfirmOrDismissAction() {
        var action=prepare();
        for(Runnable operation:List.<Runnable>of(() -> actions.get(other.getId(),action.id()),() -> actions.confirm(other.getId(),action.id()),() -> actions.dismiss(other.getId(),action.id())))
            assertThatThrownBy(operation::run).isInstanceOfSatisfying(BusinessException.class,e -> assertThat(e.getErrorCode().getCode()).isEqualTo("A0410"));
        assertThat(actions.get(owner.getId(),action.id()).status()).isEqualTo("PENDING"); assertThat(reservationsCount()).isZero();
    }
    @Test void anotherUsersBookingCanTakeSeatBeforeConfirmation() {
        var action=prepare(); reservations.createReservation(other.getId(),request());
        var result=actions.confirm(owner.getId(),action.id());
        assertThat(result.status()).isEqualTo("FAILED"); assertThat(result.error().code()).isEqualTo("B0200");
        assertThat(actions.confirm(owner.getId(),action.id())).isEqualTo(result); assertThat(reservationsCount()).isEqualTo(1);
    }
    @Test void changedSeatDetailsRequireNewConfirmation() {
        var action=prepare(); tx.executeWithoutResult(status -> fixtures.change(SeatRow.class,seat.getId(),row -> row.setHasPower(false)));
        var result=actions.confirm(owner.getId(),action.id());
        assertThat(result.status()).isEqualTo("FAILED"); assertThat(result.error().message()).contains("信息已变化"); assertThat(reservationsCount()).isZero();
    }
    @Test void currentRulesAreRechecked() {
        var action=prepare(); tx.executeWithoutResult(status -> jdbc.update("update system_rules set single_max_hours=1 where library_id=?",library.getId()));
        var result=actions.confirm(owner.getId(),action.id()); assertThat(result.status()).isEqualTo("FAILED"); assertThat(result.error().code()).isEqualTo("B0202");
        assertThat(result.error().reason()).isEqualTo("RESERVATION_TOO_LONG");
        assertThat(actions.get(owner.getId(), action.id()).error()).isEqualTo(result.error());
        assertThat(reservationsCount()).isZero();
    }
    @Test void suspendedAccountCannotCreateButCanCancelExistingBooking() {
        var action=prepare(); tx.executeWithoutResult(status -> fixtures.change(UserRow.class,owner.getId(),row -> row.setStatus(UserStatus.SUSPENDED)));
        assertThat(actions.confirm(owner.getId(),action.id()).error().code()).isEqualTo("A0602");
        tx.executeWithoutResult(status -> fixtures.change(UserRow.class,owner.getId(),row -> row.setStatus(UserStatus.ACTIVE)));
        var reservation=reservations.createReservation(owner.getId(),request()); var cancel=prepareCancel(reservation.id());
        tx.executeWithoutResult(status -> fixtures.change(UserRow.class,owner.getId(),row -> row.setStatus(UserStatus.SUSPENDED)));
        assertThat(actions.confirm(owner.getId(),cancel.id()).result().status()).isEqualTo(ReservationStatus.CANCELLED);
    }
    @Test void cancellationAndWaitlistNotificationHappenOnce() {
        var reservation=reservations.createReservation(owner.getId(),request());
        var wait=new JoinWaitlistRequest();wait.setSeatId(seat.getId());wait.setDate(date);wait.setStartTime(LocalTime.of(14,0));wait.setEndTime(LocalTime.of(16,0));
        var waiting=waitlists.joinWaitlist(other.getId(),wait); var action=prepareCancel(reservation.id());
        var receipt=actions.confirm(owner.getId(),action.id()); assertThat(receipt.status()).isEqualTo("SUCCEEDED");
        assertThat(receipt.result().status()).isEqualTo(ReservationStatus.CANCELLED); assertThat(actions.confirm(owner.getId(),action.id())).isEqualTo(receipt);
        assertThat(jdbc.queryForObject("select status::text from waitlists where waitlist_id=?",String.class,waiting.id())).isEqualTo("NOTIFIED");
        assertThat(jdbc.queryForObject("select count(*) from notifications where user_id=? and type='WAITLIST_AVAILABLE'",Long.class,other.getId())).isEqualTo(1);
        assertThat(notificationsCount()).isEqualTo(3);
    }
    @Test void cancellationRechecksCurrentReservationState() {
        var reservation=reservations.createReservation(owner.getId(),request()); var action=prepareCancel(reservation.id());
        reservations.cancelReservation(owner.getId(),reservation.id(),null);
        var result=actions.confirm(owner.getId(),action.id()); assertThat(result.status()).isEqualTo("FAILED"); assertThat(result.error().code()).isEqualTo("B0300");
        assertThat(notificationsCount()).isEqualTo(2);
    }
    @Test void replacementDismissalAndClosingConversationNeverCancelBusinessReservations() {
        var first=prepare(); var second=prepare(LocalTime.of(17,0));
        assertThat(actions.get(owner.getId(),first.id()).status()).isEqualTo("CANCELLED"); assertThat(actions.dismiss(owner.getId(),second.id()).status()).isEqualTo("CANCELLED");
        var third=prepare();actions.closeConversation(owner.getId(),conversation);
        assertThat(actions.confirm(owner.getId(),third.id()).status()).isEqualTo("CANCELLED");assertThat(reservationsCount()).isZero();
    }
    @Test void receiptWriteFailureRollsBackReservationAndSameActionCanBeRetried() {
        var action=prepare();
        jdbc.execute("create function ai3_fail_receipt() returns trigger language plpgsql as $$ begin if NEW.status='SUCCEEDED' then raise exception 'fixture receipt failure'; end if; return NEW; end $$");
        jdbc.execute("create trigger ai3_fail_receipt before update on ai_actions for each row execute function ai3_fail_receipt()");
        assertThatThrownBy(() -> actions.confirm(owner.getId(),action.id())).isInstanceOf(RuntimeException.class);
        assertThat(reservationsCount()).isZero(); assertThat(notificationsCount()).isZero(); assertThat(actions.get(owner.getId(),action.id()).status()).isEqualTo("PENDING");
        jdbc.execute("drop trigger ai3_fail_receipt on ai_actions"); jdbc.execute("drop function ai3_fail_receipt()");
        assertThat(actions.confirm(owner.getId(),action.id()).status()).isEqualTo("SUCCEEDED"); assertThat(reservationsCount()).isEqualTo(1);
    }
    @Test void audienceChangeClosesPendingActionPermanently() {
        var action=prepare();tx.executeWithoutResult(status -> fixtures.change(UserRow.class,owner.getId(),row -> row.setRole(UserRole.ADMIN)));
        assertThat(actions.get(owner.getId(),action.id()).status()).isEqualTo("CANCELLED");
        tx.executeWithoutResult(status -> fixtures.change(UserRow.class,owner.getId(),row -> row.setRole(UserRole.STUDENT)));
        assertThat(actions.confirm(owner.getId(),action.id()).status()).isEqualTo("CANCELLED");assertThat(reservationsCount()).isZero();
    }
    @Test void lostGenerationAndInventedTargetsCannotPrepareWrites() {
        assertThatThrownBy(() -> actions.prepare(owner.getId(),UserRole.STUDENT,conversation,UUID.randomUUID(),UUID.randomUUID(),
                new AiActionSelection("CREATE",seat.getId(),null,date,LocalTime.of(14,0),LocalTime.of(16,0)),() -> false)).isInstanceOf(CancellationException.class);
        assertThatThrownBy(() -> AiActionSelection.resolve("CREATE",new AiQueryResult(UUID.randomUUID(),"listLibraries",Map.of(),OffsetDateTime.now(clock),Map.of()),seat.getId()))
                .isInstanceOf(BusinessException.class);
        assertThat(jdbc.queryForObject("select count(*) from ai_actions where owner_id=?",Long.class,owner.getId())).isZero(); assertThat(reservationsCount()).isZero();
    }
}
