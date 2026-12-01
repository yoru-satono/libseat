package com.libseat.scheduler;

import com.libseat.common.Messages;
import com.libseat.entity.*;
import com.libseat.repository.*;
import com.libseat.service.*;
import com.libseat.common.BusinessTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.util.EnumSet;
@Slf4j @Component @RequiredArgsConstructor
public class ReservationScheduler extends BusinessTime {
    private final ReservationRepository reservations;
    private final ReservationService service;
    private final WaitlistRepository waitlists;
    private final WaitlistService queue;
    private final EmailTokenRepository tokens;
    @Scheduled(fixedDelay = 300_000)
    public void processExpiredReservations() {
        var ids = reservations.findByStatusInAndDateLessThanEqual(EnumSet.of(ReservationStatus.ACTIVE, ReservationStatus.CHECKED_IN, ReservationStatus.IN_USE), today()).stream().map(Reservation::getId).toList();
        for (var id : ids) {
            try { service.processExpiry(id); } catch (Exception e) { log.error(Messages.text("reservationScheduler.message"), id, e); }
        }
    }
    @Scheduled(fixedDelay = 60_000)
    public void processWaitlists() {
        var ids = waitlists.findByStatusInAndExpiresAtLessThanEqual(EnumSet.of(WaitlistStatus.WAITING, WaitlistStatus.NOTIFIED), timestamp()).stream().map(Waitlist::getId).toList();
        for (var id : ids) {
            try { queue.expire(id); } catch (Exception e) { log.error(Messages.text("reservationScheduler.message2"), id, e); }
        }
    }
    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Shanghai") @Transactional
    public void cleanExpiredTokens() { tokens.deleteExpired(timestamp()); }
}
