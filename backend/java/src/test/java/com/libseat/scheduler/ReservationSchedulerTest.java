package com.libseat.scheduler;

import com.libseat.persistence.mapper.*;
import com.libseat.service.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;

class ReservationSchedulerTest {
    @Test void reservationFailureDoesNotStopRemainingIds() {
        var rows=mock(ReservationMapper.class);var service=mock(ReservationService.class);
        var first=UUID.randomUUID();var second=UUID.randomUUID();
        when(rows.expiryIds(any())).thenReturn(List.of(first,second));
        doThrow(new IllegalStateException("injected")).when(service).processExpiry(first);
        new ReservationScheduler(rows,service,mock(WaitlistMapper.class),mock(WaitlistService.class),mock(EmailTokenMapper.class)).processExpiredReservations();
        verify(service).processExpiry(second);
    }
    @Test void waitlistFailureDoesNotStopRemainingIds() {
        var rows=mock(WaitlistMapper.class);var service=mock(WaitlistService.class);
        var first=UUID.randomUUID();var second=UUID.randomUUID();
        when(rows.expiryIds(any())).thenReturn(List.of(first,second));
        doThrow(new IllegalStateException("injected")).when(service).expire(first);
        new ReservationScheduler(mock(ReservationMapper.class),mock(ReservationService.class),rows,service,mock(EmailTokenMapper.class)).processWaitlists();
        verify(service).expire(second);
    }
}
