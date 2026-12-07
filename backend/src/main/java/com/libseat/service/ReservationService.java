package com.libseat.service;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.reservation.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ReservationService extends com.libseat.common.BusinessTime {
    public static final int CANCEL_BEFORE_MINUTES = 30;
    public static final int RENEW_BEFORE_MINUTES = 15;

    private final ReservationRepository reservationRepository;
    private final SeatRepository seatRepository;
    private final SystemRulesRepository systemRulesRepository;
    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final WaitlistService waitlistService;
    private final WaitlistEventService events;

    public PageResult<ReservationResponse> listMyReservations(
            UUID userId, ReservationStatus status,
            LocalDate dateFrom, LocalDate dateTo, int page, int pageSize) {
        Specification<Reservation> spec = Specification
                .where(ReservationSpecifications.forUser(userId))
                .and(ReservationSpecifications.withStatus(status))
                .and(ReservationSpecifications.fromDate(dateFrom))
                .and(ReservationSpecifications.toDate(dateTo));
        Page<Reservation> pg = reservationRepository.findAll(
                spec, com.libseat.common.Pages.of(page, pageSize, Sort.by(Sort.Direction.DESC, "createdAt")));
        return PageResult.of(
                pg.getContent().stream().map(this::toResponse).toList(),
                pg.getTotalElements(), page, pageSize);
    }

    public List<ReservationResponse> listMyReservationsForExport(
            UUID userId, ReservationStatus status, LocalDate dateFrom, LocalDate dateTo) {
        Specification<Reservation> spec = Specification
                .where(ReservationSpecifications.forUser(userId))
                .and(ReservationSpecifications.withStatus(status))
                .and(ReservationSpecifications.fromDate(dateFrom))
                .and(ReservationSpecifications.toDate(dateTo));
        List<Reservation> rows = reservationRepository.findAll(
                spec, PageRequest.of(0, 5001, Sort.by(Sort.Direction.DESC, "createdAt"))).getContent();
        if (rows.size() > 5000) {
            throw new BusinessException(ErrorCode.EXPORT_LIMIT_EXCEEDED);
        }
        return rows.stream().map(this::toResponse).toList();
    }

    public ReservationResponse getReservation(UUID userId, UUID reservationId) {
        Reservation r = findReservation(reservationId);
        if (!r.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return toResponse(r);
    }

    @Transactional
    public ReservationResponse createReservation(UUID userId, CreateReservationRequest req) {
        return create(userId, req, null);
    }

    /** Trusted confirmation context, never accepted in a client DTO. */
    @Transactional
    ReservationResponse createFromWaitlist(UUID userId, CreateReservationRequest req, UUID confirmedWaitlist) {
        return create(userId, req, confirmedWaitlist);
    }

    private ReservationResponse create(UUID userId, CreateReservationRequest req, UUID confirmedWaitlist) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        Seat seat = seatRepository.findById(req.getSeatId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("reservationService.message")));
        lock(user, seat);
        validateCreation(user, seat, req);
        LocalDate date = req.getDate();
        LocalTime startTime = req.getStartTime();
        LocalTime endTime = req.getEndTime();

        Reservation reservation = new Reservation();
        reservation.setUser(user);
        reservation.setSeat(seat);
        reservation.setDate(date);
        reservation.setStartTime(startTime);
        reservation.setEndTime(endTime);
        reservation.setStatus(ReservationStatus.ACTIVE);
        reservationRepository.save(reservation);

        Notification notif = new Notification();
        notif.setUser(user);
        notif.setType(NotificationType.RESERVATION_SUCCESS);
        notif.setTitle(Messages.text(Messages.language(user.getPreferredLocale()), "reservationService.setTitle"));
        com.libseat.common.NotificationText.prepare(notif, seat.getLibrary().getName(), date, startTime, endTime, seat.getSeatNo());
        notif.setRelatedId(reservation.getId());
        notificationRepository.save(notif);

        convertMatching(reservation, confirmedWaitlist);
        return toResponse(reservation);
    }

    public void validateCreateReservation(UUID userId, CreateReservationRequest req) {
        User user = userRepository.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        Seat seat = seatRepository.findById(req.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("reservationService.message")));
        validateCreation(user, seat, req);
    }

    private void validateCreation(User user, Seat seat, CreateReservationRequest req) {
        checkUserCanReserve(user);
        if (seat.getStatus() != SeatStatus.AVAILABLE) {
            throw new BusinessException(ErrorCode.SEAT_UNAVAILABLE);
        }

        LocalDate date = req.getDate();
        LocalTime startTime = req.getStartTime();
        LocalTime endTime = req.getEndTime();
        if (!startTime.isBefore(endTime)) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, Messages.message("reservationService.message2"));
        }

        validateSlot(user, seat, date, startTime, endTime, true);
        SystemRules rules = loadRules(seat.getLibrary().getId());

        validateAdvanceDays(date, rules);
        validateOpenHours(startTime, endTime, rules);
        validateDuration(startTime, endTime, rules);
        validateDailyLimit(user.getId(), date, startTime, endTime, rules);

        List<Reservation> conflicts = reservationRepository.findConflicting(
                seat.getId(), date, startTime, endTime,
                EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED));
        if (!conflicts.isEmpty()) {
            throw new BusinessException(ErrorCode.RESERVATION_CONFLICT);
        }

    }

    @Transactional
    public void cancelReservation(UUID userId, UUID reservationId, CancelReservationRequest req) {
        Reservation r = ownedLocked(userId, reservationId);
        if (!r.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (r.getStatus() != ReservationStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.RESERVATION_ALREADY_STARTED);
        }

        LocalDateTime now = now();
        LocalDateTime startDateTime = LocalDateTime.of(r.getDate(), r.getStartTime());
        if (now.isAfter(startDateTime.minusMinutes(CANCEL_BEFORE_MINUTES))) {
            throw new BusinessException(ErrorCode.RESERVATION_CANCEL_TOO_LATE);
        }

        r.setCancelReasonType("USER");
        r.setStatus(ReservationStatus.CANCELLED);
        r.setCancelledAt(timestamp());
        if (req != null && req.getCancelReason() != null) {
            r.setCancelReason(req.getCancelReason());
        }

        Notification notif = new Notification();
        notif.setUser(r.getUser());
        notif.setType(NotificationType.RESERVATION_CANCELLED);
        notif.setTitle(Messages.text(Messages.language(r.getUser().getPreferredLocale()), "reservationService.setTitle2"));
        com.libseat.common.NotificationText.prepare(notif, r.getSeat().getLibrary().getName(), r.getDate(),
                r.getStartTime(), r.getEndTime(), r.getSeat().getSeatNo());
        notif.setRelatedId(r.getId());
        notificationRepository.save(notif);

        release(r, r.getStartTime(), r.getEndTime());
    }

    @Transactional
    public void checkIn(UUID userId, UUID reservationId, CheckInRequest req) {
        Reservation r = ownedLocked(userId, reservationId);
        if (!r.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (r.getStatus() != ReservationStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.CHECKIN_WINDOW_CLOSED);
        }

        Seat seat = r.getSeat();
        if (!req.getQrToken().equals(seat.getQrToken())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("reservationService.message3"));
        }

        SystemRules rules = loadRules(seat.getLibrary().getId());
        if (!inCheckinWindow(r, rules, now())) {
            throw new BusinessException(ErrorCode.CHECKIN_WINDOW_CLOSED);
        }

        r.setStatus(ReservationStatus.CHECKED_IN);
        r.setCheckinAt(timestamp());
    }

    @Transactional
    public ReservationResponse renew(UUID userId, UUID reservationId, RenewRequest req) {
        Reservation current = ownedLocked(userId, reservationId);
        if (!current.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (!canRenew(current)) throw new BusinessException(ErrorCode.RENEW_WINDOW_CLOSED);

        LocalTime newEndTime = req.getNewEndTime();
        if (!current.getEndTime().isBefore(newEndTime)) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, Messages.message("reservationService.message4"));
        }

        validateSlot(current.getUser(), current.getSeat(), current.getDate(), current.getEndTime(), newEndTime, true);
        var rules = loadRules(current.getSeat().getLibrary().getId());
        validateDailyLimit(userId, current.getDate(), current.getEndTime(), newEndTime, rules);
        Reservation root = current; while (root.getParent() != null) root = root.getParent();
        long maxMinutes = rules.getSingleMaxHours() * 60L;
        if (Duration.between(root.getStartTime(), newEndTime).toMinutes() > maxMinutes) {
            throw new BusinessException(ErrorCode.RESERVATION_DURATION_INVALID,
                    Messages.message("reservation.chainTooLong"), "RENEWAL_CHAIN_TOO_LONG",
                    java.util.Map.of("maxMinutes", maxMinutes));
        }

        List<Reservation> conflicts = reservationRepository.findConflicting(
                current.getSeat().getId(), current.getDate(),
                current.getEndTime(), newEndTime,
                EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED));
        if (!conflicts.isEmpty()) {
            throw new BusinessException(ErrorCode.RENEW_SEAT_OCCUPIED);
        }

        Reservation renewed = new Reservation();
        renewed.setUser(current.getUser());
        renewed.setSeat(current.getSeat());
        renewed.setDate(current.getDate());
        renewed.setStartTime(current.getEndTime());
        renewed.setEndTime(newEndTime);
        renewed.setStatus(ReservationStatus.CHECKED_IN);
        renewed.setCheckinAt(timestamp());
        renewed.setParent(current);
        reservationRepository.save(renewed);

        Notification notif = new Notification();
        notif.setUser(current.getUser());
        notif.setType(NotificationType.RENEWAL_SUCCESS);
        notif.setTitle(Messages.text(Messages.language(current.getUser().getPreferredLocale()), "reservationService.setTitle3"));
        com.libseat.common.NotificationText.prepare(notif, current.getSeat().getLibrary().getName(), current.getDate(),
                current.getSeat().getSeatNo(), newEndTime);
        notif.setRelatedId(renewed.getId());
        notificationRepository.save(notif);

        return toResponse(renewed);
    }

    private static final EnumSet<ReservationStatus> OCCUPYING = EnumSet.of(ReservationStatus.ACTIVE, ReservationStatus.CHECKED_IN, ReservationStatus.IN_USE);
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.common.BookingLocks locks;
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.repository.WaitlistRepository waitlists;
    private void lock(User user, Seat seat) { if (locks != null) locks.acquire(user.getId(), seat.getId()); }
    private Reservation ownedLocked(UUID userId, UUID id) {
        Reservation r = findReservation(id);
        if (!r.getUser().getId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN);
        lock(r.getUser(), r.getSeat());
        if (locks != null) locks.refresh(r);
        return r;
    }
    private boolean checked(Reservation r) { return r.getStatus() == ReservationStatus.CHECKED_IN || r.getStatus() == ReservationStatus.IN_USE; }
    private boolean canCheckout(Reservation r) {
        if (!checked(r) || r.getParent() != null && now().isBefore(LocalDateTime.of(r.getDate(), r.getStartTime()))) return false;
        return reservationRepository.findByParentId(r.getId()).stream().noneMatch(child ->
            OCCUPYING.contains(child.getStatus()) && !now().isBefore(LocalDateTime.of(child.getDate(), child.getStartTime())));
    }
    private boolean canRenew(Reservation r) {
        if (r.getSeat().getStatus() != SeatStatus.AVAILABLE) return false;
        try { checkUserCanReserve(r.getUser()); } catch (BusinessException e) { return false; }
        var end = LocalDateTime.of(r.getDate(), r.getEndTime());
        return checked(r) && !now().isBefore(end.minusMinutes(RENEW_BEFORE_MINUTES)) && now().isBefore(end)
            && !reservationRepository.existsByParentIdAndStatusIn(r.getId(), OCCUPYING);
    }
    private boolean canCheckin(Reservation r) {
        if (r.getStatus() != ReservationStatus.ACTIVE) return false;
        var rules = loadRules(r.getSeat().getLibrary().getId());
        return inCheckinWindow(r, rules, now());
    }
    private boolean inCheckinWindow(Reservation r, SystemRules rules, LocalDateTime at) {
        var start = LocalDateTime.of(r.getDate(), r.getStartTime());
        return !at.isBefore(start.minusMinutes(rules.getCheckinEarlyMinutes()))
                && !at.isAfter(start.plusMinutes(rules.getCheckinLateMinutes()))
                && at.isBefore(LocalDateTime.of(r.getDate(), r.getEndTime()));
    }
    public SystemRules rulesFor(UUID libraryId) { return loadRules(libraryId); }
    public void validateSlot(User user, Seat seat, LocalDate date, LocalTime start, LocalTime end, boolean requireFuture) {
        checkUserCanReserve(user);
        if (seat.getStatus() != SeatStatus.AVAILABLE) throw new BusinessException(ErrorCode.SEAT_UNAVAILABLE);
        if (!start.isBefore(end) || start.getSecond() != 0 || end.getSecond() != 0 || start.getNano() != 0 || end.getNano() != 0)
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, Messages.message("reservationService.message5"));
        if (requireFuture && LocalDateTime.of(date, start).isBefore(now())) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("reservationService.message6"));
        var rules = loadRules(seat.getLibrary().getId());
        validateAdvanceDays(date, rules); validateOpenHours(start, end, rules); validateDuration(start, end, rules);
    }
    public List<Reservation> conflicts(UUID seat, LocalDate date, LocalTime start, LocalTime end) {
        return reservationRepository.findConflicting(seat, date, start, end, EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED));
    }
    public boolean available(UUID seat, LocalDate date, LocalTime start, LocalTime end) {
        return reservationRepository.findConflicting(seat, date, start, end, EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED)).isEmpty();
    }
    private void convertMatching(Reservation r, UUID confirmedWaitlist) {
        if (waitlists == null) return;
        for (var w : waitlists.findBySeatIdAndDateAndStatusIn(r.getSeat().getId(), r.getDate(), EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED))) {
            if (w.getUser().getId().equals(r.getUser().getId()) && !r.getStartTime().isBefore(w.getStartTime()) && !r.getEndTime().isAfter(w.getEndTime())) events.terminate(w, WaitlistEvent.Reason.CONVERTED, r, w.getId().equals(confirmedWaitlist) ? WaitlistEvent.Source.WAITLIST_CONFIRM : WaitlistEvent.Source.RESERVATION_MATCH, timestamp());
        }
    }
    public void release(Reservation r, LocalTime start, LocalTime end) {
        reservationRepository.flush();
        if (start.isBefore(end)) waitlistService.notifyNextInQueue(r.getSeat().getId(), r.getDate(), start, end);
    }
    @Transactional
    public ReservationResponse checkout(UUID userId, UUID id) {
        Reservation r = ownedLocked(userId, id);
        if (r.getStatus() == ReservationStatus.COMPLETED) return toResponse(r);
        if (!canCheckout(r)) throw new BusinessException(ErrorCode.CHECKOUT_INVALID);
        var at = timestamp();
        var end = LocalDateTime.of(r.getDate(), r.getEndTime());
        r.setStatus(ReservationStatus.COMPLETED);
        r.setCompletedAt(now().isAfter(end) ? end.atZone(clock.getZone()).toOffsetDateTime() : at);
        var releasedEnd = cancelDescendants(r, at);
        release(r, r.getStartTime(), releasedEnd);
        return toResponse(r);
    }
    @Transactional
    public void processExpiry(UUID id) {
        var snapshot = findReservation(id);
        var r = ownedLocked(snapshot.getUser().getId(), id);
        var rules = loadRules(r.getSeat().getLibrary().getId());
        var start = LocalDateTime.of(r.getDate(), r.getStartTime());
        var end = LocalDateTime.of(r.getDate(), r.getEndTime());
        var at = now();
        if (r.getStatus() == ReservationStatus.ACTIVE
                && (at.isAfter(start.plusMinutes(rules.getCheckinLateMinutes())) || !at.isBefore(end))) {
            r.setStatus(ReservationStatus.NO_SHOW);
            var user = r.getUser(); user.setNoShowCount((short)(user.getNoShowCount() + 1));
            Notification n = new Notification(); n.setUser(user); n.setRelatedId(id); n.setType(NotificationType.NO_SHOW_WARNING); n.setTitle(Messages.text(Messages.language(user.getPreferredLocale()), "reservationService.setTitle4")); com.libseat.common.NotificationText.prepare(n); notificationRepository.save(n);
            if (user.getNoShowCount() >= rules.getNoShowThreshold()) {
                user.setNoShowCount((short)0); user.setSuspendedUntil(timestamp().plusDays(rules.getSuspendDays()));
                Notification blocked = new Notification(); blocked.setUser(user); blocked.setRelatedId(id); blocked.setType(NotificationType.ACCOUNT_SUSPENDED); blocked.setTitle(Messages.text(Messages.language(user.getPreferredLocale()), "reservationService.setTitle5")); com.libseat.common.NotificationText.prepare(blocked, user.getSuspendedUntil()); notificationRepository.save(blocked);
            }
            release(r, r.getStartTime(), r.getEndTime());
        } else if (checked(r) && !now().isBefore(end)) {
            r.setStatus(ReservationStatus.COMPLETED); r.setCompletedAt(end.atZone(clock.getZone()).toOffsetDateTime());
        }
    }

    private LocalTime cancelDescendants(Reservation parent, OffsetDateTime at) {
        LocalTime lastEnd = parent.getEndTime();
        for (var child : reservationRepository.findByParentId(parent.getId())) {
            if (OCCUPYING.contains(child.getStatus())) {
                if (LocalDateTime.of(child.getDate(), child.getStartTime()).isBefore(now())) {
                    child.setStatus(ReservationStatus.COMPLETED);
                    var end = LocalDateTime.of(child.getDate(), child.getEndTime()).atZone(clock.getZone()).toOffsetDateTime();
                    child.setCompletedAt(at.isBefore(end) ? at : end);
                } else { child.setStatus(ReservationStatus.CANCELLED); child.setCancelledAt(at); child.setCancelReasonType("CHECKOUT_UNUSED_RENEWAL"); child.setCancelReason(Messages.text("reservationService.setCancelReason")); }
            }
            var childEnd = cancelDescendants(child, at);
            if (childEnd.isAfter(lastEnd)) lastEnd = childEnd;
        }
        return lastEnd;
    }
    @Transactional
    public void adminCancel(UUID id) {
        var snapshot = findReservation(id);
        var r = ownedLocked(snapshot.getUser().getId(), id);
        if (r.getStatus() != ReservationStatus.ACTIVE) throw new BusinessException(ErrorCode.RESERVATION_ALREADY_STARTED);
        r.setStatus(ReservationStatus.CANCELLED); r.setCancelledAt(timestamp()); r.setCancelReasonType("ADMIN"); r.setCancelReason(Messages.text("reservationService.setCancelReason2"));
        Notification n = new Notification(); n.setUser(r.getUser()); n.setType(NotificationType.RESERVATION_CANCELLED); n.setTitle(Messages.text(Messages.language(r.getUser().getPreferredLocale()), "reservationService.setTitle2")); com.libseat.common.NotificationText.prepare(n); n.setRelatedId(id); notificationRepository.save(n);
        release(r, r.getStartTime(), r.getEndTime());
    }

    private void checkUserCanReserve(User user) {
        com.libseat.common.AccountPolicy.reserve(user, timestamp());
    }

    private void validateAdvanceDays(LocalDate date, SystemRules rules) {
        long daysAhead = java.time.temporal.ChronoUnit.DAYS.between(today(), date);
        if (daysAhead < 0 || daysAhead > rules.getAdvanceDaysMax()) {
            throw new BusinessException(ErrorCode.RESERVATION_TOO_EARLY);
        }
    }

    private void validateOpenHours(LocalTime startTime, LocalTime endTime, SystemRules rules) {
        if (startTime.isBefore(rules.getOpenTimeStart()) || endTime.isAfter(rules.getOpenTimeEnd())) {
            throw new BusinessException(ErrorCode.RESERVATION_OUT_OF_HOURS);
        }
    }

    private void validateDuration(LocalTime startTime, LocalTime endTime, SystemRules rules) {
        long minutes = Duration.between(startTime, endTime).toMinutes();
        if (minutes < rules.getSingleMinMinutes()) {
            throw new BusinessException(ErrorCode.RESERVATION_DURATION_INVALID,
                    Messages.message("reservation.tooShort", rules.getSingleMinMinutes()), "RESERVATION_TOO_SHORT",
                    java.util.Map.of("minMinutes", (int) rules.getSingleMinMinutes()));
        }
        if (minutes > (long) rules.getSingleMaxHours() * 60) {
            throw new BusinessException(ErrorCode.RESERVATION_DURATION_INVALID,
                    Messages.message("reservation.tooLong", rules.getSingleMaxHours()), "RESERVATION_TOO_LONG",
                    java.util.Map.of("maxMinutes", rules.getSingleMaxHours() * 60L));
        }
    }

    private void validateDailyLimit(UUID userId, LocalDate date,
                                    LocalTime startTime, LocalTime endTime, SystemRules rules) {
        List<Reservation> existing = reservationRepository.findByUserIdAndDate(userId, date);
        long usedSeconds = existing.stream().mapToLong(r -> {
            if (r.getStatus() == ReservationStatus.CANCELLED || r.getStatus() == ReservationStatus.NO_SHOW) return 0;
            LocalDateTime start = LocalDateTime.of(r.getDate(), r.getStartTime());
            LocalDateTime end = LocalDateTime.of(r.getDate(), r.getEndTime());
            if (r.getStatus() == ReservationStatus.COMPLETED && r.getCompletedAt() != null && r.getCompletedAt().atZoneSameInstant(clock.getZone()).toLocalDateTime().isBefore(end)) end = r.getCompletedAt().atZoneSameInstant(clock.getZone()).toLocalDateTime();
            return Math.max(0, Duration.between(start, end).toSeconds());
        }).sum();
        long newSeconds = Duration.between(startTime, endTime).toSeconds();
        if (usedSeconds + newSeconds > (long) rules.getDailyMaxHours() * 3600) {
            throw new BusinessException(ErrorCode.DAILY_LIMIT_EXCEEDED);
        }
    }

    private SystemRules loadRules(UUID libraryId) {
        return systemRulesRepository.findByLibraryId(libraryId)
                .orElseGet(() -> systemRulesRepository.findByLibraryIsNull()
                        .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, Messages.message("reservationService.message7"))));
    }

    private Reservation findReservation(UUID reservationId) {
        return reservationRepository.findById(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("reservationService.message8")));
    }

    public ReservationResponse toResponse(Reservation r) {
        Seat seat = r.getSeat();
        return new ReservationResponse(
                r.getId(),
                seat.getId(),
                seat.getSeatNo(),
                seat.getLibrary().getName(),
                seat.getFloor(),
                seat.getArea(),
                r.getDate(),
                r.getStartTime(),
                r.getEndTime(),
                r.getStatus(),
                r.getCheckinAt(),
                r.getCancelledAt(),
                r.localizedCancelReason(),
                r.getCreatedAt(), r.getCompletedAt(), r.getParent() == null ? null : r.getParent().getId(),
                r.getStatus() == ReservationStatus.ACTIVE && !now().isAfter(LocalDateTime.of(r.getDate(), r.getStartTime()).minusMinutes(CANCEL_BEFORE_MINUTES)),
                canCheckin(r), canRenew(r), canCheckout(r), r.getCancelReasonType());
    }
}
