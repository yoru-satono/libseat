package com.libseat.ai;

import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.*;
import com.libseat.service.*;
import jakarta.persistence.EntityManager;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {"spring.docker.compose.enabled=false", "app.scheduling.enabled=false", "ai.enabled=false"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class) @Transactional("legacyJpaTransactionManager")
class AiQueryIntegrationTest {
    @Autowired EntityManager em;
    @Autowired AiQueryTools tools;
    @Autowired SeatService seats;
    @Autowired ReservationService reservations;
    @Autowired WaitlistService waitlists;
    @Autowired Clock clock;
    @Autowired ObjectMapper json;
    Library library;
    User owner, stranger;
    Seat occupied, free;
    Reservation reservation;
    LocalDate date;

    @BeforeEach void fixtures() {
        date = LocalDate.now(clock).plusDays(1);
        library = new Library(); library.setName("AI1-" + UUID.randomUUID()); library.setAddress("测试馆"); em.persist(library);
        owner = user(); stranger = user();
        free = seat("B1-001", (short)-1); occupied = seat("0-001", (short)0);
        for (int i = 0; i < 7; i++) seat("1-00" + i, (short)1);
        reservation = new Reservation(); reservation.setUser(owner); reservation.setSeat(occupied);
        reservation.setDate(date); reservation.setStartTime(LocalTime.of(14, 0)); reservation.setEndTime(LocalTime.of(16, 0)); em.persist(reservation);
        var rules = new SystemRules(); rules.setLibrary(library); rules.setAdvanceDaysMax((short)3); em.persist(rules);
        var waitlist = new Waitlist(); waitlist.setUser(owner); waitlist.setSeat(occupied); waitlist.setDate(date);
        waitlist.setStartTime(LocalTime.of(14, 0)); waitlist.setEndTime(LocalTime.of(16, 0));
        waitlist.setExpiresAt(date.atTime(15, 30).atZone(clock.getZone()).toOffsetDateTime()); em.persist(waitlist);
        em.flush();
        // Compare database-backed projections, rather than JPA creation-time offsets in memory.
        em.clear();
    }

    @Test void paginatedSeatResultsMatchExistingServiceAndExcludeConflicts() {
        for (int page : List.of(1, 2)) {
            var actual = tools.searchAvailableSeats(new AiQueryTools.SeatQuery(library.getId(), date,
                    LocalTime.of(14, 0), LocalTime.of(16, 0), null, null, true, null, null, page));
            var expected = seats.listSeats(library.getId(), null, null, null, true, null, date,
                    LocalTime.of(14, 0), LocalTime.of(16, 0), true, false, null, page, 5);
            assertThat(actual.total()).isEqualTo(8);
            assertThat(actual.items()).extracting(AiQueryTools.SeatItem::id).containsExactlyElementsOf(expected.items().stream().map(s -> s.id()).toList());
            assertThat(actual.items()).noneMatch(s -> s.id().equals(occupied.getId()));
            assertThat(json.writeValueAsString(actual)).doesNotContain("qrToken", "posX");
        }
        assertThat(tools.searchAvailableSeats(new AiQueryTools.SeatQuery(library.getId(), date,
                LocalTime.of(14, 0), LocalTime.of(16, 0), (short)-1, null, null, null, null, 1)).items())
                .extracting(AiQueryTools.SeatItem::id).containsExactly(free.getId());
        assertThat(tools.searchAvailableSeats(new AiQueryTools.SeatQuery(library.getId(), date,
                LocalTime.of(14, 0), LocalTime.of(16, 0), (short)0, null, null, null, null, 1)).items()).isEmpty();
    }

    @Test void reservationActionsMatchExistingServiceAndForeignDetailIsDenied() {
        var actual = tools.listMyReservations(owner.getId(), new AiQueryTools.ReservationsQuery(null, date, date, 1));
        assertThat(actual).isEqualTo(reservations.listMyReservations(owner.getId(), null, date, date, 1, 10));
        assertThat(actual.items()).hasSize(1);
        assertThat(actual.items().getFirst().canCancel()).isTrue();
        assertThat(tools.getMyReservation(owner.getId(), new AiQueryTools.ReservationQuery(reservation.getId()))).isEqualTo(actual.items().getFirst());
        assertThatThrownBy(() -> tools.getMyReservation(stranger.getId(), new AiQueryTools.ReservationQuery(reservation.getId())))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getErrorCode().getCode()).isEqualTo("A0301"));
        assertThat(tools.listMyReservations(stranger.getId(), new AiQueryTools.ReservationsQuery(null, null, null, 1)).items()).isEmpty();
    }

    @Test void waitlistResultsMatchExistingServiceAndNeverIncludeOtherUsers() {
        assertThat(tools.listMyWaitlists(owner.getId(), new AiQueryTools.WaitlistsQuery(null, 1)))
                .isEqualTo(waitlists.listMyWaitlist(owner.getId(), null, 1, 10));
        assertThat(tools.listMyWaitlists(owner.getId(), new AiQueryTools.WaitlistsQuery(null, 1)).items()).hasSize(1);
        assertThat(tools.listMyWaitlists(stranger.getId(), new AiQueryTools.WaitlistsQuery(null, 1)).items()).isEmpty();
    }

    @Test void effectiveRulesIdentifyLibraryOverrideAndGlobalFallback() {
        var specific = tools.getEffectiveRules(new AiQueryTools.RulesQuery(library.getId()));
        assertThat(specific.source()).isEqualTo("LIBRARY");
        assertThat(specific.rules().advanceDaysMax()).isEqualTo((short)3);
        assertThat(specific.rules().libraryId()).isEqualTo(library.getId());
        var second = new Library(); second.setName("AI1-fallback-" + UUID.randomUUID()); em.persist(second); em.flush();
        var global = tools.getEffectiveRules(new AiQueryTools.RulesQuery(null));
        var fallback = tools.getEffectiveRules(new AiQueryTools.RulesQuery(second.getId()));
        assertThat(fallback.source()).isEqualTo("GLOBAL");
        assertThat(fallback.rules()).isEqualTo(global.rules());
        assertThat(fallback.requestedLibraryId()).isEqualTo(second.getId());
        assertThat(json.writeValueAsString(fallback)).doesNotContain("updatedBy", "password");
    }

    User user() {
        var user = new User(); String suffix = UUID.randomUUID().toString().substring(0, 12);
        user.setUserNo("AI1" + suffix); user.setRealName("测试读者"); user.setEmail(suffix + "@example.test");
        user.setPasswordHash("fixture-hash"); user.setRole(UserRole.STUDENT); user.setStatus(UserStatus.ACTIVE); em.persist(user); return user;
    }
    Seat seat(String number, short floor) {
        var seat = new Seat(); seat.setLibrary(library); seat.setSeatNo(number); seat.setFloor(floor);
        seat.setArea(SeatArea.QUIET); seat.setHasPower(true); seat.setQrToken(UUID.randomUUID().toString()); em.persist(seat); return seat;
    }
}
