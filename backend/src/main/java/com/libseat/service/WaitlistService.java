package com.libseat.service;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.waitlist.JoinWaitlistRequest;
import com.libseat.dto.waitlist.WaitlistResponse;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
public class WaitlistService extends com.libseat.common.BusinessTime {

    private final WaitlistRepository waitlistRepository;
    private final SeatRepository seatRepository;
    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final WaitlistEventService events;

    @Transactional
    public WaitlistResponse joinWaitlist(UUID userId, JoinWaitlistRequest req) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        checkUserCanReserve(user);

        Seat seat = seatRepository.findById(req.getSeatId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("waitlistService.message")));

        LocalDate date = req.getDate();
        LocalTime startTime = req.getStartTime();
        LocalTime endTime = req.getEndTime();

        if (locks != null) locks.acquire(userId, seat.getId());
        checkUserCanReserve(user);
        reservationService.validateSlot(user, seat, date, startTime, endTime, true);

        boolean alreadyWaiting = waitlistRepository
                .existsByUserIdAndSeatIdAndDateAndStartTimeAndEndTimeAndStatusIn(
                        userId, req.getSeatId(), date, startTime, endTime,
                        EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED));
        if (alreadyWaiting) {
            throw new BusinessException(ErrorCode.WAITLIST_DUPLICATE);
        }

        Waitlist w = new Waitlist();
        w.setUser(user);
        w.setSeat(seat);
        w.setDate(date);
        w.setStartTime(startTime);
        w.setEndTime(endTime);
        w.setStatus(WaitlistStatus.WAITING);
        w.setExpiresAt(LocalDateTime.of(date, endTime).minusMinutes(reservationService.rulesFor(seat.getLibrary().getId()).getSingleMinMinutes())
                .atOffset(timestamp().getOffset()));
        waitlistRepository.save(w);
        events.created(w, timestamp());

        return toResponse(w);
    }

    public PageResult<WaitlistResponse> listMyWaitlist(
            UUID userId, WaitlistStatus status, int page, int pageSize) {
        PageRequest pageable = com.libseat.common.Pages.of(page, pageSize);
        Page<Waitlist> pg = status != null
                ? waitlistRepository.findByUserIdAndStatusOrderByCreatedAtDesc(userId, status, pageable)
                : waitlistRepository.findByUserIdOrderByCreatedAtDesc(userId, pageable);
        return PageResult.of(
                pg.getContent().stream().map(WaitlistService::toResponse).toList(),
                pg.getTotalElements(), page, pageSize);
    }

    @Transactional
    public void cancelWaitlist(UUID userId, UUID waitlistId) {
        Waitlist w = waitlistRepository.findById(waitlistId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!w.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (locks != null) { locks.acquire(userId, w.getSeat().getId()); locks.refresh(w); }
        if (!EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED).contains(w.getStatus())) {
            throw new BusinessException(ErrorCode.WAITLIST_NOT_CANCELLABLE);
        }
        boolean wasNotified = w.getStatus() == WaitlistStatus.NOTIFIED;
        events.terminate(w, WaitlistEvent.Reason.CANCELLED, null, null, timestamp());
        if (wasNotified) {
            waitlistRepository.flush();
            notifyNextInQueue(w.getSeat().getId(), w.getDate(),
                    w.getOfferedStartTime() == null ? w.getStartTime() : w.getOfferedStartTime(),
                    w.getOfferedEndTime() == null ? w.getEndTime() : w.getOfferedEndTime());
        }
    }

    /**
     * 某时段预约释放（取消/爽约）时，通知等待队列中的第一位用户。
     * 由 ReservationService 和 ReservationScheduler 调用。
     */
    @Transactional
    public void notifyNextInQueue(UUID seatId, LocalDate date, LocalTime startTime, LocalTime endTime) {
        seatRepository.lockById(seatId);
        var queue = waitlistRepository.findWaitingQueue(seatId, date, startTime, endTime);
        var notified = waitlistRepository.findBySeatIdAndDateAndStatusIn(seatId, date, EnumSet.of(WaitlistStatus.NOTIFIED));
        for (var existing : notified) {
            if (existing.getExpiresAt().isAfter(timestamp()) && existing.getOfferedStartTime() != null
                && existing.getOfferedStartTime().isBefore(endTime) && existing.getOfferedEndTime().isAfter(startTime)) return;
        }
        for (var first : queue) {
            try { checkUserCanReserve(first.getUser()); } catch (BusinessException e) { events.terminate(first, WaitlistEvent.Reason.INELIGIBLE, null, null, timestamp()); continue; }
            var seat = first.getSeat();
            int min = reservationService.rulesFor(seat.getLibrary().getId()).getSingleMinMinutes();
            LocalDateTime from = LocalDateTime.of(date, first.getStartTime().isAfter(startTime) ? first.getStartTime() : startTime);
            var earliest = com.libseat.common.BusinessTime.ceilMinute(now());
            if (from.isBefore(earliest)) from = earliest;
            LocalTime until = first.getEndTime().isBefore(endTime) ? first.getEndTime() : endTime;
            var stop = LocalDateTime.of(date, until);
            // Find the earliest genuinely free continuous portion, including overlapping releases.
            var conflicts = reservationService.conflicts(seatId, date, first.getStartTime(), until).stream()
                .sorted(java.util.Comparator.comparing(Reservation::getStartTime)).toList();
            LocalDateTime offerEnd = stop;
            for (var r : conflicts) {
                var rs = LocalDateTime.of(date, r.getStartTime()); var re = LocalDateTime.of(date, r.getEndTime());
                if (!re.isAfter(from)) continue;
                if (java.time.Duration.between(from, rs).toMinutes() >= min) { offerEnd = rs.isBefore(stop) ? rs : stop; break; }
                if (re.isAfter(from)) from = re;
            }
            if (java.time.Duration.between(from, offerEnd).toMinutes() < min) continue;
            first.setStatus(WaitlistStatus.NOTIFIED); first.setNotifiedAt(timestamp());
            first.setOfferedStartTime(from.toLocalTime()); first.setOfferedEndTime(offerEnd.toLocalTime());
            var deadline = offerEnd.minusMinutes(min).atZone(clock.getZone()).toOffsetDateTime();
            if (!deadline.isAfter(timestamp())) { first.setStatus(WaitlistStatus.WAITING); first.setNotifiedAt(null); first.setOfferedStartTime(null); first.setOfferedEndTime(null); continue; }
            first.setExpiresAt(timestamp().plusMinutes(5).isBefore(deadline) ? timestamp().plusMinutes(5) : deadline);
            Notification notif = new Notification(); notif.setUser(first.getUser()); notif.setType(NotificationType.WAITLIST_AVAILABLE);
            notif.setTitle(Messages.text(Messages.language(notif.getUser().getPreferredLocale()), "waitlistService.setTitle"));
            com.libseat.common.NotificationText.prepare(notif, seat.getSeatNo(), date, from.toLocalTime(), offerEnd.toLocalTime());
            notif.setRelatedId(first.getId()); notificationRepository.save(notif);
            events.notified(first, WaitlistStatus.WAITING, first.getNotifiedAt()); return;
        }
    }

    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private ReservationService reservationService;
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.common.BookingLocks locks;

    @Transactional
    public com.libseat.dto.reservation.ReservationResponse convert(UUID userId, UUID id) {
        var w = waitlistRepository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!w.getUser().getId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN);
        if (locks != null) { locks.acquire(userId, w.getSeat().getId()); locks.refresh(w); }
        if (w.getStatus() != WaitlistStatus.NOTIFIED || !w.getExpiresAt().isAfter(timestamp())) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("waitlistService.message2"));
        var start = LocalDateTime.of(w.getDate(), w.getOfferedStartTime());
        var earliest = com.libseat.common.BusinessTime.ceilMinute(now()); if (earliest.isAfter(start)) start = earliest;
        var req = new com.libseat.dto.reservation.CreateReservationRequest(); req.setSeatId(w.getSeat().getId()); req.setDate(w.getDate());
        req.setStartTime(start.toLocalTime()); req.setEndTime(w.getOfferedEndTime());
        return reservationService.createFromWaitlist(userId, req, w.getId());
    }

    @Transactional
    public void expire(UUID id) {
        var snapshot = waitlistRepository.findById(id).orElse(null); if (snapshot == null) return;
        seatRepository.lockById(snapshot.getSeat().getId());
        var w = waitlistRepository.lockById(id).orElseThrow();
        if (locks != null) locks.refresh(w);
        if (!EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED).contains(w.getStatus()) || w.getExpiresAt().isAfter(timestamp())) return;
        events.terminate(w, w.getStatus() == WaitlistStatus.NOTIFIED ? WaitlistEvent.Reason.OFFER_EXPIRED : WaitlistEvent.Reason.WAIT_EXPIRED, null, null, timestamp()); waitlistRepository.flush();
        notifyNextInQueue(w.getSeat().getId(), w.getDate(), w.getOfferedStartTime() == null ? w.getStartTime() : w.getOfferedStartTime(), w.getOfferedEndTime() == null ? w.getEndTime() : w.getOfferedEndTime());
    }

    private void checkUserCanReserve(User user) {
        com.libseat.common.AccountPolicy.reserve(user, timestamp());
    }

    private static WaitlistResponse toResponse(Waitlist w) {
        Seat seat = w.getSeat();
        return new WaitlistResponse(
                w.getId(), seat.getId(), seat.getSeatNo(), seat.getLibrary().getName(),
                seat.getFloor(), seat.getArea(), w.getDate(), w.getStartTime(), w.getEndTime(),
                w.getStatus(), w.getNotifiedAt(), w.getExpiresAt(), w.getCreatedAt(), w.getOfferedStartTime(), w.getOfferedEndTime());
    }
}
