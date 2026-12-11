package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.WriteSupport;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.common.Messages;
import java.util.UUID;

import com.libseat.dto.PageResult;
import com.libseat.dto.reservation.*;
import com.libseat.entity.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.List;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class ReservationService extends com.libseat.common.BusinessTime {
    private final LibraryMapper rowLibraries;
    private final com.libseat.persistence.query.ReservationQueries reads;

    public static final int CANCEL_BEFORE_MINUTES = com.libseat.common.ReservationCapabilities.CANCEL_BEFORE_MINUTES;
    public static final int RENEW_BEFORE_MINUTES = com.libseat.common.ReservationCapabilities.RENEW_BEFORE_MINUTES;

    private final ReservationMapper reservationRepository;
    private final SeatMapper seatRepository;
    private final SystemRulesMapper systemRulesRepository;
    private final UserMapper userRepository;
    private final NotificationMapper notificationRepository;
    private final WaitlistService waitlistService;
    private final WaitlistEventService events;

    public PageResult<ReservationResponse> listMyReservations(
            UUID userId, ReservationStatus status,
            LocalDate dateFrom, LocalDate dateTo, int page, int pageSize) {
        return reads.personal(userId,status,dateFrom,dateTo,page,pageSize);
    }

    public List<ReservationResponse> listMyReservationsForExport(
            UUID userId, ReservationStatus status, LocalDate dateFrom, LocalDate dateTo) {
        return reads.personalExport(userId,status,dateFrom,dateTo);
    }

    public ReservationResponse getReservation(UUID userId, UUID reservationId) {
        ReservationRow r = findReservation(reservationId);
        if (!r.getUserId().equals(userId)) {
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
        UserRow user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        SeatRow seat = seatRepository.findById(req.getSeatId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("reservationService.message")));
        if(locks!=null) {var locked=locks.acquire(userId,seat.getId());user=locked.user();seat=locked.seat();}
        validateCreation(user, seat, req);
        LocalDate date = req.getDate();
        LocalTime startTime = req.getStartTime();
        LocalTime endTime = req.getEndTime();

        ReservationRow reservation = new ReservationRow();
        reservation.setUserId(user.getId());
        reservation.setSeatId(seat.getId());
        reservation.setDate(date);
        reservation.setStartTime(startTime);
        reservation.setEndTime(endTime);
        reservation.setStatus(ReservationStatus.ACTIVE);
        reservationRepository.insert(reservation);

        NotificationRow notif = new NotificationRow();
        notif.setUserId(user.getId());
        notif.setType(NotificationType.RESERVATION_SUCCESS);
        notif.setTitle(Messages.text(Messages.language(user.getPreferredLocale()), "reservationService.setTitle"));
        com.libseat.common.NotificationText.prepare(notif, userRepository.findById(notif.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), rowLibraries.findById(seat.getLibraryId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getName(), date, startTime, endTime, seat.getSeatNo());
        notif.setRelatedId(reservation.getId());
        notificationRepository.insert(notif);

        convertMatching(reservation, confirmedWaitlist);
        return toResponse(reservationRepository.findById(reservation.getId()).orElseThrow());
    }

    public void validateCreateReservation(UUID userId, CreateReservationRequest req) {
        UserRow user = userRepository.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        SeatRow seat = seatRepository.findById(req.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("reservationService.message")));
        validateCreation(user, seat, req);
    }

    private void validateCreation(UserRow user, SeatRow seat, CreateReservationRequest req) {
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
        SystemRulesRow rules = loadRules(seat.getLibraryId());

        validateAdvanceDays(date, rules);
        validateOpenHours(startTime, endTime, rules);
        validateDuration(startTime, endTime, rules);
        validateDailyLimit(user.getId(), date, startTime, endTime, rules);

        List<ReservationRow> conflicts = reservationRepository.findConflicting(
                seat.getId(), date, startTime, endTime,
                EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED));
        if (!conflicts.isEmpty()) {
            throw new BusinessException(ErrorCode.RESERVATION_CONFLICT);
        }

    }

    @Transactional
    public void cancelReservation(UUID userId, UUID reservationId, CancelReservationRequest req) {
        ReservationRow r = ownedLocked(userId, reservationId);
        if (!r.getUserId().equals(userId)) {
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

        NotificationRow notif = new NotificationRow();
        notif.setUserId(r.getUserId());
        notif.setType(NotificationType.RESERVATION_CANCELLED);
        notif.setTitle(Messages.text(Messages.language(userRepository.findById(r.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getPreferredLocale()), "reservationService.setTitle2"));
        com.libseat.common.NotificationText.prepare(notif, userRepository.findById(notif.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), rowLibraries.findById(seatRepository.findById(r.getSeatId()).orElseThrow().getLibraryId()).orElseThrow().getName(), r.getDate(),
                r.getStartTime(), r.getEndTime(), seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getSeatNo());
        notif.setRelatedId(r.getId());
        notificationRepository.insert(notif);

        release(r, r.getStartTime(), r.getEndTime());
    }

    @Transactional
    public void checkIn(UUID userId, UUID reservationId, CheckInRequest req) {
        ReservationRow r = ownedLocked(userId, reservationId);
        if (!r.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (r.getStatus() != ReservationStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.CHECKIN_WINDOW_CLOSED);
        }

        SeatRow seat = seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!req.getQrToken().equals(seat.getQrToken())) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("reservationService.message3"));
        }

        SystemRulesRow rules = loadRules(seat.getLibraryId());
        if (!inCheckinWindow(r, rules, now())) {
            throw new BusinessException(ErrorCode.CHECKIN_WINDOW_CLOSED);
        }

        r.setStatus(ReservationStatus.CHECKED_IN);
        r.setCheckinAt(timestamp());
        persistState(r);
    }

    @Transactional
    public ReservationResponse renew(UUID userId, UUID reservationId, RenewRequest req) {
        ReservationRow current = ownedLocked(userId, reservationId);
        if (!current.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (!canRenew(current)) throw new BusinessException(ErrorCode.RENEW_WINDOW_CLOSED);

        LocalTime newEndTime = req.getNewEndTime();
        if (!current.getEndTime().isBefore(newEndTime)) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, Messages.message("reservationService.message4"));
        }

        validateSlot(userRepository.findById(current.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), seatRepository.findById(current.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), current.getDate(), current.getEndTime(), newEndTime, true);
        var rules = loadRules(seatRepository.findById(current.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getLibraryId());
        validateDailyLimit(userId, current.getDate(), current.getEndTime(), newEndTime, rules);
        ReservationRow root = current; while (root.getParentId() != null) root = reservationRepository.findById(root.getParentId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        long maxMinutes = rules.getSingleMaxHours() * 60L;
        if (Duration.between(root.getStartTime(), newEndTime).toMinutes() > maxMinutes) {
            throw new BusinessException(ErrorCode.RESERVATION_DURATION_INVALID,
                    Messages.message("reservation.chainTooLong"), "RENEWAL_CHAIN_TOO_LONG",
                    java.util.Map.of("maxMinutes", maxMinutes));
        }

        List<ReservationRow> conflicts = reservationRepository.findConflicting(
                current.getSeatId(), current.getDate(),
                current.getEndTime(), newEndTime,
                EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED));
        if (!conflicts.isEmpty()) {
            throw new BusinessException(ErrorCode.RENEW_SEAT_OCCUPIED);
        }

        ReservationRow renewed = new ReservationRow();
        renewed.setUserId(current.getUserId());
        renewed.setSeatId(current.getSeatId());
        renewed.setDate(current.getDate());
        renewed.setStartTime(current.getEndTime());
        renewed.setEndTime(newEndTime);
        renewed.setStatus(ReservationStatus.CHECKED_IN);
        renewed.setCheckinAt(timestamp());
        renewed.setParentId(current.getId());
        reservationRepository.insert(renewed);

        NotificationRow notif = new NotificationRow();
        notif.setUserId(current.getUserId());
        notif.setType(NotificationType.RENEWAL_SUCCESS);
        notif.setTitle(Messages.text(Messages.language(userRepository.findById(current.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getPreferredLocale()), "reservationService.setTitle3"));
        com.libseat.common.NotificationText.prepare(notif, userRepository.findById(notif.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), rowLibraries.findById(seatRepository.findById(current.getSeatId()).orElseThrow().getLibraryId()).orElseThrow().getName(), current.getDate(),
                seatRepository.findById(current.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getSeatNo(), newEndTime);
        notif.setRelatedId(renewed.getId());
        notificationRepository.insert(notif);

        return toResponse(reservationRepository.findById(renewed.getId()).orElseThrow());
    }

    private static final EnumSet<ReservationStatus> OCCUPYING = EnumSet.of(ReservationStatus.ACTIVE, ReservationStatus.CHECKED_IN, ReservationStatus.IN_USE);
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.common.BookingLocks locks;
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.persistence.mapper.WaitlistMapper waitlists;
    private void lock(UserRow user, SeatRow seat) { if (locks != null) locks.acquire(user.getId(), seat.getId()); }
    private ReservationRow ownedLocked(UUID userId, UUID id) {
        ReservationRow r = findReservation(id);
        if (!r.getUserId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN);
        lock(userRepository.findById(r.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)));
        r=reservationRepository.lockById(id).orElseThrow();
        return r;
    }
    private boolean checked(ReservationRow r) { return com.libseat.common.ReservationCapabilities.checked(r.getStatus()); }
    private boolean canCheckout(ReservationRow r) {
        if (!checked(r) || r.getParentId() != null && now().isBefore(LocalDateTime.of(r.getDate(), r.getStartTime()))) return false;
        return com.libseat.common.ReservationCapabilities.checkout(r.getStatus(),r.getParentId()!=null,LocalDateTime.of(r.getDate(),r.getStartTime()),reservationRepository.findByParentId(r.getId()).stream().anyMatch(child -> OCCUPYING.contains(child.getStatus()) && !now().isBefore(LocalDateTime.of(child.getDate(),child.getStartTime()))),now());
    }
    private boolean canRenew(ReservationRow r) {
        if (seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getStatus() != SeatStatus.AVAILABLE) return false;
        try { checkUserCanReserve(userRepository.findById(r.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND))); } catch (BusinessException e) { return false; }
        var end = LocalDateTime.of(r.getDate(), r.getEndTime());
        return com.libseat.common.ReservationCapabilities.renew(r.getStatus(),seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getStatus(),true,end,reservationRepository.existsByParentIdAndStatusIn(r.getId(), OCCUPYING),now());
    }
    private boolean canCheckin(ReservationRow r) {
        if (r.getStatus() != ReservationStatus.ACTIVE) return false;
        var rules = loadRules(seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getLibraryId());
        return inCheckinWindow(r, rules, now());
    }
    private boolean inCheckinWindow(ReservationRow r, SystemRulesRow rules, LocalDateTime at) {
        var start = LocalDateTime.of(r.getDate(), r.getStartTime());
        return com.libseat.common.ReservationCapabilities.checkin(r.getStatus(),start,LocalDateTime.of(r.getDate(),r.getEndTime()),rules.getCheckinEarlyMinutes(),rules.getCheckinLateMinutes(),at);
    }
    public SystemRulesRow rulesFor(UUID libraryId) { return loadRules(libraryId); }
    public void validateSlot(UserRow user, SeatRow seat, LocalDate date, LocalTime start, LocalTime end, boolean requireFuture) {
        checkUserCanReserve(user);
        if (seat.getStatus() != SeatStatus.AVAILABLE) throw new BusinessException(ErrorCode.SEAT_UNAVAILABLE);
        if (!start.isBefore(end) || start.getSecond() != 0 || end.getSecond() != 0 || start.getNano() != 0 || end.getNano() != 0)
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, Messages.message("reservationService.message5"));
        if (requireFuture && LocalDateTime.of(date, start).isBefore(now())) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("reservationService.message6"));
        var rules = loadRules(seat.getLibraryId());
        validateAdvanceDays(date, rules); validateOpenHours(start, end, rules); validateDuration(start, end, rules);
    }
    public List<ReservationRow> conflicts(UUID seat, LocalDate date, LocalTime start, LocalTime end) {
        return reservationRepository.findConflicting(seat, date, start, end, EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED));
    }
    public boolean available(UUID seat, LocalDate date, LocalTime start, LocalTime end) {
        return reservationRepository.findConflicting(seat, date, start, end, EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED)).isEmpty();
    }
    private void convertMatching(ReservationRow r, UUID confirmedWaitlist) {
        if (waitlists == null) return;
        for (var w : waitlists.findBySeatIdAndDateAndStatusIn(r.getSeatId(), r.getDate(), EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED))) {
            if (w.getUserId().equals(r.getUserId()) && !r.getStartTime().isBefore(w.getStartTime()) && !r.getEndTime().isAfter(w.getEndTime())) events.terminate(w, WaitlistTerminalReason.CONVERTED, r, w.getId().equals(confirmedWaitlist) ? WaitlistConversionSource.WAITLIST_CONFIRM : WaitlistConversionSource.RESERVATION_MATCH, timestamp());
        }
    }
    public void release(ReservationRow r, LocalTime start, LocalTime end) {
        persistState(r);
        if (start.isBefore(end)) waitlistService.notifyNextInQueue(r.getSeatId(), r.getDate(), start, end);
    }
    @Transactional
    public ReservationResponse checkout(UUID userId, UUID id) {
        ReservationRow r = ownedLocked(userId, id);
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
        var r = ownedLocked(snapshot.getUserId(), id);
        var rules = loadRules(seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getLibraryId());
        var start = LocalDateTime.of(r.getDate(), r.getStartTime());
        var end = LocalDateTime.of(r.getDate(), r.getEndTime());
        var at = now();
        if (r.getStatus() == ReservationStatus.ACTIVE
                && (at.isAfter(start.plusMinutes(rules.getCheckinLateMinutes())) || !at.isBefore(end))) {
            r.setStatus(ReservationStatus.NO_SHOW);
            var user = userRepository.findById(r.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)); user.setNoShowCount((short)(user.getNoShowCount() + 1));
            NotificationRow n = new NotificationRow(); n.setUserId(user.getId()); n.setRelatedId(id); n.setType(NotificationType.NO_SHOW_WARNING); n.setTitle(Messages.text(Messages.language(user.getPreferredLocale()), "reservationService.setTitle4")); com.libseat.common.NotificationText.prepare(n, userRepository.findById(n.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND))); notificationRepository.insert(n);
            if (user.getNoShowCount() >= rules.getNoShowThreshold()) {
                user.setNoShowCount((short)0); user.setSuspendedUntil(timestamp().plusDays(rules.getSuspendDays()));
                NotificationRow blocked = new NotificationRow(); blocked.setUserId(user.getId()); blocked.setRelatedId(id); blocked.setType(NotificationType.ACCOUNT_SUSPENDED); blocked.setTitle(Messages.text(Messages.language(user.getPreferredLocale()), "reservationService.setTitle5")); com.libseat.common.NotificationText.prepare(blocked, userRepository.findById(blocked.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), user.getSuspendedUntil()); notificationRepository.insert(blocked);
            }
            WriteSupport.update(userRepository,"user_id",user.getId(),"no_show_count",user.getNoShowCount(),"suspended_until",user.getSuspendedUntil());
            release(r, r.getStartTime(), r.getEndTime());
        } else if (checked(r) && !now().isBefore(end)) {
            r.setStatus(ReservationStatus.COMPLETED); r.setCompletedAt(end.atZone(clock.getZone()).toOffsetDateTime());
            persistState(r);
        }
    }

    private LocalTime cancelDescendants(ReservationRow parent, OffsetDateTime at) {
        LocalTime lastEnd = parent.getEndTime();
        for (var child : reservationRepository.findByParentId(parent.getId())) {
            if (OCCUPYING.contains(child.getStatus())) {
                if (LocalDateTime.of(child.getDate(), child.getStartTime()).isBefore(now())) {
                    child.setStatus(ReservationStatus.COMPLETED);
                    var end = LocalDateTime.of(child.getDate(), child.getEndTime()).atZone(clock.getZone()).toOffsetDateTime();
                    child.setCompletedAt(at.isBefore(end) ? at : end);
                } else { child.setStatus(ReservationStatus.CANCELLED); child.setCancelledAt(at); child.setCancelReasonType("CHECKOUT_UNUSED_RENEWAL"); child.setCancelReason(Messages.text("reservationService.setCancelReason")); }
                persistState(child);
            }
            var childEnd = cancelDescendants(child, at);
            if (childEnd.isAfter(lastEnd)) lastEnd = childEnd;
        }
        return lastEnd;
    }
    @Transactional
    public void adminCancel(UUID id) {
        var snapshot = findReservation(id);
        var r = ownedLocked(snapshot.getUserId(), id);
        if (r.getStatus() != ReservationStatus.ACTIVE) throw new BusinessException(ErrorCode.RESERVATION_ALREADY_STARTED);
        r.setStatus(ReservationStatus.CANCELLED); r.setCancelledAt(timestamp()); r.setCancelReasonType("ADMIN"); r.setCancelReason(Messages.text("reservationService.setCancelReason2"));
        NotificationRow n = new NotificationRow(); n.setUserId(r.getUserId()); n.setType(NotificationType.RESERVATION_CANCELLED); n.setTitle(Messages.text(Messages.language(userRepository.findById(r.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getPreferredLocale()), "reservationService.setTitle2")); com.libseat.common.NotificationText.prepare(n, userRepository.findById(n.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND))); n.setRelatedId(id); notificationRepository.insert(n);
        release(r, r.getStartTime(), r.getEndTime());
    }

    private void checkUserCanReserve(UserRow user) {
        com.libseat.common.AccountPolicy.reserve(user, timestamp());
    }

    private void validateAdvanceDays(LocalDate date, SystemRulesRow rules) {
        long daysAhead = java.time.temporal.ChronoUnit.DAYS.between(today(), date);
        if (daysAhead < 0 || daysAhead > rules.getAdvanceDaysMax()) {
            throw new BusinessException(ErrorCode.RESERVATION_TOO_EARLY);
        }
    }

    private void validateOpenHours(LocalTime startTime, LocalTime endTime, SystemRulesRow rules) {
        if (startTime.isBefore(rules.getOpenTimeStart()) || endTime.isAfter(rules.getOpenTimeEnd())) {
            throw new BusinessException(ErrorCode.RESERVATION_OUT_OF_HOURS);
        }
    }

    private void validateDuration(LocalTime startTime, LocalTime endTime, SystemRulesRow rules) {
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
                                    LocalTime startTime, LocalTime endTime, SystemRulesRow rules) {
        List<ReservationRow> existing = reservationRepository.findByUserIdAndDate(userId, date);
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

    private SystemRulesRow loadRules(UUID libraryId) {
        return systemRulesRepository.findByLibraryId(libraryId)
                .orElseGet(() -> systemRulesRepository.findByLibraryIsNull()
                        .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, Messages.message("reservationService.message7"))));
    }

    private ReservationRow findReservation(UUID reservationId) {
        return reservationRepository.findById(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("reservationService.message8")));
    }

    public ReservationResponse toResponse(ReservationRow r) {
        return reads.view(r);
    }

    private void persistState(ReservationRow r) {
        WriteSupport.update(reservationRepository,"reservation_id",r.getId(),"status",r.getStatus(),"checkin_at",r.getCheckinAt(),"cancelled_at",r.getCancelledAt(),"cancel_reason",r.getCancelReason(),"cancel_reason_type",r.getCancelReasonType(),"completed_at",r.getCompletedAt());
    }
}
