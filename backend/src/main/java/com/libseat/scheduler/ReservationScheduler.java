package com.libseat.scheduler;

import com.libseat.common.Messages;
import com.libseat.entity.*;
import com.libseat.persistence.mapper.*;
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
    private final ReservationMapper reservations;
    private final ReservationService service;
    private final WaitlistMapper waitlists;
    private final WaitlistService queue;
    private final EmailTokenMapper tokens;
    @Scheduled(fixedDelay = 300_000)
    public void processExpiredReservations() {
        var ids = reservations.expiryIds(today());
        for (var id : ids) {
            try { service.processExpiry(id); } catch (Exception e) { log.error(Messages.text("reservationScheduler.message"), id, e); }
        }
    }
    @Scheduled(fixedDelay = 60_000)
    public void processWaitlists() {
        var ids = waitlists.expiryIds(timestamp());
        for (var id : ids) {
            try { queue.expire(id); } catch (Exception e) { log.error(Messages.text("reservationScheduler.message2"), id, e); }
        }
    }
    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Shanghai") @Transactional
    public void cleanExpiredTokens() { tokens.deleteExpired(timestamp()); }
}
