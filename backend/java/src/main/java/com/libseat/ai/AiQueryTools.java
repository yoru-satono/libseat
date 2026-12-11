package com.libseat.ai;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.admin.SystemRulesResponse;
import com.libseat.dto.reservation.ReservationResponse;
import com.libseat.dto.waitlist.WaitlistResponse;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.service.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Only these read operations are exposed to the assistant. Identity is supplied separately. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, timeout = 5)
public class AiQueryTools {
    private final SeatService seats;
    private final LibraryService libraries;
    private final ReservationService reservations;
    private final WaitlistService waitlists;
    private final Clock clock;

    public record LibrariesQuery(String name, Integer page) {}
    public record SeatQuery(UUID libraryId, LocalDate date, LocalTime startTime, LocalTime endTime,
            Short floor, SeatArea area, Boolean hasPower, Boolean hasComputer, Boolean hasWindow, Integer page) {}
    public record RulesQuery(UUID libraryId) {}
    public record ReservationsQuery(ReservationStatus status, LocalDate dateFrom, LocalDate dateTo, Integer page) {}
    public record ReservationQuery(UUID reservationId) {}
    public record WaitlistsQuery(WaitlistStatus status, Integer page) {}
    public record LibraryItem(UUID id, String name, String address) {}
    public record SeatItem(UUID id, UUID libraryId, String libraryName, String seatNo, short floor,
            SeatArea area, boolean hasPower, boolean hasComputer, boolean hasWindow, Boolean availableForPeriod) {}

    public PageResult<LibraryItem> listLibraries(LibrariesQuery q) {
        int page = page(q.page());
        String name = q.name() == null ? "" : q.name().trim().toLowerCase(Locale.ROOT);
        var matches = libraries.listLibraries().stream()
                .filter(l -> l.name().toLowerCase(Locale.ROOT).contains(name))
                .sorted(Comparator.comparing(l -> l.name())).toList();
        return PageResult.of(matches.stream().skip((page - 1L) * 20).limit(20)
                .map(l -> new LibraryItem(l.id(), l.name(), l.address())).toList(), matches.size(), page, 20);
    }

    public PageResult<SeatItem> searchAvailableSeats(SeatQuery q) {
        require(q.date() != null && q.startTime() != null && q.endTime() != null, Messages.text("aiQueryTools.message"));
        require(q.startTime().isBefore(q.endTime()), Messages.text("aiQueryTools.message2"));
        require(q.startTime().getSecond() == 0 && q.endTime().getSecond() == 0
                && q.startTime().getNano() == 0 && q.endTime().getNano() == 0, Messages.text("aiQueryTools.message3"));
        require(!LocalDateTime.of(q.date(), q.startTime()).isBefore(LocalDateTime.now(clock)), Messages.text("aiQueryTools.message4"));
        if (q.libraryId() != null) libraries.getLibrary(q.libraryId());
        var rows = seats.listSeats(q.libraryId(), q.floor(), q.area(), q.hasComputer(), q.hasPower(),
                q.hasWindow(), q.date(), q.startTime(), q.endTime(), true, false, null, page(q.page()), 5);
        return PageResult.of(rows.items().stream().map(s -> new SeatItem(s.id(), s.libraryId(), s.libraryName(),
                s.seatNo(), s.floor(), s.area(), s.hasPower(), s.hasComputer(), s.hasWindow(), s.availableForPeriod())).toList(),
                rows.total(), rows.page(), rows.pageSize());
    }

    public record EffectiveRules(UUID requestedLibraryId, String requestedLibraryName, String source,
            SystemRulesResponse rules, int cancelBeforeMinutes, int renewBeforeMinutes) {}

    public EffectiveRules getEffectiveRules(RulesQuery q) {
        String requestedName = q.libraryId() == null ? null : libraries.getLibrary(q.libraryId()).name();
        var rules = reservations.rulesFor(q.libraryId());
        var library = rules.getLibraryId()==null?null:libraries.getLibrary(rules.getLibraryId());
        var dto = new SystemRulesResponse(rules.getId(), library == null ? null : library.id(),
                library == null ? null : library.name(), rules.getOpenTimeStart(), rules.getOpenTimeEnd(),
                rules.getAdvanceDaysMax(), rules.getSingleMinMinutes(), rules.getSingleMaxHours(), rules.getDailyMaxHours(),
                rules.getCheckinEarlyMinutes(), rules.getCheckinLateMinutes(), rules.getNoShowThreshold(),
                rules.getSuspendDays(), rules.getUpdatedAt());
        return new EffectiveRules(q.libraryId(), requestedName, library == null ? "GLOBAL" : "LIBRARY", dto,
                ReservationService.CANCEL_BEFORE_MINUTES, ReservationService.RENEW_BEFORE_MINUTES);
    }

    public PageResult<ReservationResponse> listMyReservations(UUID owner, ReservationsQuery q) {
        require(q.dateFrom() == null || q.dateTo() == null || !q.dateFrom().isAfter(q.dateTo()), Messages.text("aiQueryTools.message5"));
        return reservations.listMyReservations(owner, q.status(), q.dateFrom(), q.dateTo(), page(q.page()), 10);
    }
    public ReservationResponse getMyReservation(UUID owner, ReservationQuery q) {
        require(q.reservationId() != null, Messages.text("aiQueryTools.message6"));
        return reservations.getReservation(owner, q.reservationId());
    }
    public PageResult<WaitlistResponse> listMyWaitlists(UUID owner, WaitlistsQuery q) {
        return waitlists.listMyWaitlist(owner, q.status(), page(q.page()), 10);
    }
    private static int page(Integer page) {
        require(page == null || page >= 1 && page <= 1000, Messages.text("aiQueryTools.message7"));
        return page == null ? 1 : page;
    }
    private static void require(boolean valid, String message) {
        if (!valid) throw new BusinessException(ErrorCode.PARAM_INVALID, message);
    }
}
