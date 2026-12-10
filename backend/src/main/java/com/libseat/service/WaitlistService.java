package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.WriteSupport;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.common.Messages;
import java.util.UUID;

import com.libseat.dto.PageResult;
import com.libseat.dto.waitlist.JoinWaitlistRequest;
import com.libseat.dto.waitlist.WaitlistResponse;
import com.libseat.entity.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.EnumSet;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class WaitlistService extends com.libseat.common.BusinessTime {
    private final LibraryMapper rowLibraries;
    private final com.libseat.persistence.query.ActivityQueries reads;


    private final WaitlistMapper waitlistRepository;
    private final SeatMapper seatRepository;
    private final UserMapper userRepository;
    private final NotificationMapper notificationRepository;
    private final WaitlistEventService events;

    @Transactional
    public WaitlistResponse joinWaitlist(UUID userId, JoinWaitlistRequest req) {
        UserRow user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        checkUserCanReserve(user);

        SeatRow seat = seatRepository.findById(req.getSeatId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("waitlistService.message")));

        LocalDate date = req.getDate();
        LocalTime startTime = req.getStartTime();
        LocalTime endTime = req.getEndTime();

        if(locks!=null) {var locked=locks.acquire(userId,seat.getId());user=locked.user();seat=locked.seat();}
        checkUserCanReserve(user);
        reservationService.validateSlot(user, seat, date, startTime, endTime, true);

        boolean alreadyWaiting = waitlistRepository
                .existsByUserIdAndSeatIdAndDateAndStartTimeAndEndTimeAndStatusIn(
                        userId, req.getSeatId(), date, startTime, endTime,
                        EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED));
        if (alreadyWaiting) {
            throw new BusinessException(ErrorCode.WAITLIST_DUPLICATE);
        }

        WaitlistRow w = new WaitlistRow();
        w.setUserId(user.getId());
        w.setSeatId(seat.getId());
        w.setDate(date);
        w.setStartTime(startTime);
        w.setEndTime(endTime);
        w.setStatus(WaitlistStatus.WAITING);
        w.setExpiresAt(LocalDateTime.of(date, endTime).minusMinutes(reservationService.rulesFor(seat.getLibraryId()).getSingleMinMinutes())
                .atOffset(timestamp().getOffset()));
        waitlistRepository.insert(w);
        events.created(w, timestamp());

        return toResponse(waitlistRepository.findById(w.getId()).orElseThrow());
    }

    public PageResult<WaitlistResponse> listMyWaitlist(
            UUID userId, WaitlistStatus status, int page, int pageSize) {
        return reads.waitlists(userId,status,page,pageSize);
    }

    @Transactional
    public void cancelWaitlist(UUID userId, UUID waitlistId) {
        WaitlistRow w = waitlistRepository.findById(waitlistId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!w.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (locks != null) { locks.acquire(userId, w.getSeatId()); w=waitlistRepository.lockById(w.getId()).orElseThrow(); }
        if (!EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED).contains(w.getStatus())) {
            throw new BusinessException(ErrorCode.WAITLIST_NOT_CANCELLABLE);
        }
        boolean wasNotified = w.getStatus() == WaitlistStatus.NOTIFIED;
        events.terminate(w, WaitlistTerminalReason.CANCELLED, null, null, timestamp());
        if (wasNotified) {
            notifyNextInQueue(w.getSeatId(), w.getDate(),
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
            try { checkUserCanReserve(userRepository.findById(first.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND))); } catch (BusinessException e) { events.terminate(first, WaitlistTerminalReason.INELIGIBLE, null, null, timestamp()); continue; }
            var seat = seatRepository.findById(first.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
            int min = reservationService.rulesFor(seat.getLibraryId()).getSingleMinMinutes();
            LocalDateTime from = LocalDateTime.of(date, first.getStartTime().isAfter(startTime) ? first.getStartTime() : startTime);
            var earliest = com.libseat.common.BusinessTime.ceilMinute(now());
            if (from.isBefore(earliest)) from = earliest;
            LocalTime until = first.getEndTime().isBefore(endTime) ? first.getEndTime() : endTime;
            var stop = LocalDateTime.of(date, until);
            // Find the earliest genuinely free continuous portion, including overlapping releases.
            var conflicts = reservationService.conflicts(seatId, date, first.getStartTime(), until).stream()
                .sorted(java.util.Comparator.comparing(ReservationRow::getStartTime)).toList();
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
            WriteSupport.update(waitlistRepository,"waitlist_id",first.getId(),"status",first.getStatus(),"notified_at",first.getNotifiedAt(),"offered_start_time",first.getOfferedStartTime(),"offered_end_time",first.getOfferedEndTime(),"expires_at",first.getExpiresAt());
            NotificationRow notif = new NotificationRow(); notif.setUserId(first.getUserId()); notif.setType(NotificationType.WAITLIST_AVAILABLE);
            notif.setTitle(Messages.text(Messages.language(userRepository.findById(notif.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getPreferredLocale()), "waitlistService.setTitle"));
            com.libseat.common.NotificationText.prepare(notif, userRepository.findById(notif.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), seat.getSeatNo(), date, from.toLocalTime(), offerEnd.toLocalTime());
            notif.setRelatedId(first.getId()); notificationRepository.insert(notif);
            events.notified(first, WaitlistStatus.WAITING, first.getNotifiedAt()); return;
        }
    }

    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private ReservationService reservationService;
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.common.BookingLocks locks;

    @Transactional
    public com.libseat.dto.reservation.ReservationResponse convert(UUID userId, UUID id) {
        var w = waitlistRepository.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!w.getUserId().equals(userId)) throw new BusinessException(ErrorCode.FORBIDDEN);
        if (locks != null) { locks.acquire(userId, w.getSeatId()); w=waitlistRepository.lockById(w.getId()).orElseThrow(); }
        if (w.getStatus() != WaitlistStatus.NOTIFIED || !w.getExpiresAt().isAfter(timestamp())) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("waitlistService.message2"));
        var start = LocalDateTime.of(w.getDate(), w.getOfferedStartTime());
        var earliest = com.libseat.common.BusinessTime.ceilMinute(now()); if (earliest.isAfter(start)) start = earliest;
        var req = new com.libseat.dto.reservation.CreateReservationRequest(); req.setSeatId(w.getSeatId()); req.setDate(w.getDate());
        req.setStartTime(start.toLocalTime()); req.setEndTime(w.getOfferedEndTime());
        return reservationService.createFromWaitlist(userId, req, w.getId());
    }

    @Transactional
    public void expire(UUID id) {
        var snapshot = waitlistRepository.findById(id).orElse(null); if (snapshot == null) return;
        seatRepository.lockById(snapshot.getSeatId());
        var w = waitlistRepository.lockById(id).orElseThrow();
        if (!EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED).contains(w.getStatus()) || w.getExpiresAt().isAfter(timestamp())) return;
        events.terminate(w, w.getStatus() == WaitlistStatus.NOTIFIED ? WaitlistTerminalReason.OFFER_EXPIRED : WaitlistTerminalReason.WAIT_EXPIRED, null, null, timestamp());
        notifyNextInQueue(w.getSeatId(), w.getDate(), w.getOfferedStartTime() == null ? w.getStartTime() : w.getOfferedStartTime(), w.getOfferedEndTime() == null ? w.getEndTime() : w.getOfferedEndTime());
    }

    private void checkUserCanReserve(UserRow user) {
        com.libseat.common.AccountPolicy.reserve(user, timestamp());
    }

    private WaitlistResponse toResponse(WaitlistRow w) {
        SeatRow seat = seatRepository.findById(w.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        return new WaitlistResponse(
                w.getId(), seat.getId(), seat.getSeatNo(), rowLibraries.findById(seat.getLibraryId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getName(),
                seat.getFloor(), seat.getArea(), w.getDate(), w.getStartTime(), w.getEndTime(),
                w.getStatus(), w.getNotifiedAt(), w.getExpiresAt(), w.getCreatedAt(), w.getOfferedStartTime(), w.getOfferedEndTime());
    }
}
