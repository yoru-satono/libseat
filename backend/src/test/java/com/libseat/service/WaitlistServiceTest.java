package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.waitlist.JoinWaitlistRequest;
import com.libseat.dto.waitlist.WaitlistResponse;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WaitlistServiceTest {
    @Mock LibraryMapper rowLibraries;

    @Mock com.libseat.persistence.query.ActivityQueries reads;


    @Mock WaitlistMapper waitlistRepository;
    @Mock SeatMapper seatRepository;
    @Mock UserMapper userRepository;
    @Mock NotificationMapper notificationRepository;
    @org.mockito.Spy WaitlistEventService events = new WaitlistEventService(mock(WaitlistEventMapper.class),mock(WaitlistMapper.class, invocation -> invocation.getMethod().getName().equals("update")?1:org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation)));
    @Mock ReservationService reservationService;
    @InjectMocks WaitlistService waitlistService;

    private UUID userId, seatId, waitlistId;
    private UserRow user;
    private SeatRow seat;

    @BeforeEach
    void setUp() {
        org.springframework.test.util.ReflectionTestUtils.setField(waitlistService, "clock", java.time.Clock.fixed(java.time.LocalDate.now().atTime(8, 0).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant(), java.time.ZoneId.of("Asia/Shanghai")));
        lenient().when(reservationService.rulesFor(any())).thenReturn(new SystemRulesRow());
        lenient().doAnswer(i -> {
            var date = i.getArgument(2, java.time.LocalDate.class); var start = i.getArgument(3, LocalTime.class); var end = i.getArgument(4, LocalTime.class);
            if (date.isBefore(waitlistService.today()) || !start.isBefore(end)) throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR);
            return null;
        }).when(reservationService).validateSlot(any(), any(), any(), any(), any(), anyBoolean());
        org.springframework.test.util.ReflectionTestUtils.setField(waitlistService, "reservationService", reservationService);
        userId     = UUID.randomUUID();
        seatId     = UUID.randomUUID();
        waitlistId = UUID.randomUUID();

        LibraryRow lib = new LibraryRow();
        lib.setId(UUID.randomUUID()); lib.setName("总馆");

        user = new UserRow();
        user.setId(userId); user.setStatus(UserStatus.ACTIVE);
        user.setFailedLoginCount((short) 0); user.setNoShowCount((short) 0);

        seat = new SeatRow();
        seat.setId(seatId); seat.setLibraryId(lib.getId());
        seat.setSeatNo("3F-001"); seat.setFloor((short) 3);
        seat.setStatus(SeatStatus.AVAILABLE);

        lenient().when(rowLibraries.update(any(),any())).thenReturn(1);
        java.util.Map<Object,LibraryRow> inserted_rowLibraries=new java.util.HashMap<>();
        lenient().when(rowLibraries.insert(any(LibraryRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,LibraryRow.class);inserted_rowLibraries.put(row.getId(),row);return 1;});
        lenient().when(rowLibraries.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_rowLibraries.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==LibraryRow.class).map(f->{try{f.setAccessible(true);return (LibraryRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(waitlistRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,WaitlistRow> inserted_waitlistRepository=new java.util.HashMap<>();
        lenient().when(waitlistRepository.insert(any(WaitlistRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,WaitlistRow.class);inserted_waitlistRepository.put(row.getId(),row);return 1;});
        lenient().when(waitlistRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_waitlistRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==WaitlistRow.class).map(f->{try{f.setAccessible(true);return (WaitlistRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(waitlistRepository.lockById(any())).thenAnswer(inv->waitlistRepository.findById(inv.getArgument(0)));
        lenient().when(seatRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,SeatRow> inserted_seatRepository=new java.util.HashMap<>();
        lenient().when(seatRepository.insert(any(SeatRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,SeatRow.class);inserted_seatRepository.put(row.getId(),row);return 1;});
        lenient().when(seatRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_seatRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==SeatRow.class).map(f->{try{f.setAccessible(true);return (SeatRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(seatRepository.lockById(any())).thenAnswer(inv->seatRepository.findById(inv.getArgument(0)));
        lenient().when(userRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,UserRow> inserted_userRepository=new java.util.HashMap<>();
        lenient().when(userRepository.insert(any(UserRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,UserRow.class);inserted_userRepository.put(row.getId(),row);return 1;});
        lenient().when(userRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_userRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==UserRow.class).map(f->{try{f.setAccessible(true);return (UserRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(userRepository.lockById(any())).thenAnswer(inv->userRepository.findById(inv.getArgument(0)));
        lenient().when(notificationRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,NotificationRow> inserted_notificationRepository=new java.util.HashMap<>();
        lenient().when(notificationRepository.insert(any(NotificationRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,NotificationRow.class);inserted_notificationRepository.put(row.getId(),row);return 1;});
        lenient().when(notificationRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_notificationRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==NotificationRow.class).map(f->{try{f.setAccessible(true);return (NotificationRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(rowLibraries.findById(any())).thenReturn(Optional.of(lib));
}

    // ── joinWaitlist ──────────────────────────────────────────────────────

    @Test
    void joinWaitlist_success() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(waitlistRepository.existsByUserIdAndSeatIdAndDateAndStartTimeAndEndTimeAndStatusIn(
                any(), any(), any(), any(), any(), any())).thenReturn(false);



        JoinWaitlistRequest req = buildRequest(LocalDate.now(), LocalTime.of(9, 0), LocalTime.of(11, 0));
        WaitlistResponse resp = waitlistService.joinWaitlist(userId, req);

        assertThat(resp.seatId()).isEqualTo(seatId);
        assertThat(resp.status()).isEqualTo(WaitlistStatus.WAITING);
        verify(waitlistRepository).insert(any(WaitlistRow.class));
    }

    @Test
    void joinWaitlist_duplicate_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(waitlistRepository.existsByUserIdAndSeatIdAndDateAndStartTimeAndEndTimeAndStatusIn(
                any(), any(), any(), any(), any(), any())).thenReturn(true);

        assertThatThrownBy(() -> waitlistService.joinWaitlist(userId, buildRequest(
                LocalDate.now(), LocalTime.of(9, 0), LocalTime.of(11, 0))))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WAITLIST_DUPLICATE);
    }

    @Test
    void joinWaitlist_pastDate_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));

        assertThatThrownBy(() -> waitlistService.joinWaitlist(userId, buildRequest(
                LocalDate.now().minusDays(1), LocalTime.of(9, 0), LocalTime.of(11, 0))))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_FORMAT_ERROR);
    }

    @Test
    void joinWaitlist_startAfterEnd_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));

        assertThatThrownBy(() -> waitlistService.joinWaitlist(userId, buildRequest(
                LocalDate.now(), LocalTime.of(11, 0), LocalTime.of(9, 0))))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_FORMAT_ERROR);
    }

    @Test
    void joinWaitlist_suspendedUser_throws() {
        user.setStatus(UserStatus.SUSPENDED);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> waitlistService.joinWaitlist(userId, buildRequest(
                LocalDate.now(), LocalTime.of(9, 0), LocalTime.of(11, 0))))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ACCOUNT_SUSPENDED);
    }

    // ── listMyWaitlist ────────────────────────────────────────────────────

    @Test
    void listMyWaitlist_noFilter_returnsAll() {
        var w=waitingEntry();var seat=this.seat;
        var response=new WaitlistResponse(w.getId(),seat.getId(),seat.getSeatNo(),"总馆",seat.getFloor(),seat.getArea(),w.getDate(),w.getStartTime(),w.getEndTime(),w.getStatus(),w.getNotifiedAt(),w.getExpiresAt(),w.getCreatedAt());
        when(reads.waitlists(userId,null,1,20)).thenReturn(PageResult.of(List.of(response),1,1,20));
        var result=waitlistService.listMyWaitlist(userId,null,1,20);assertThat(result.items()).hasSize(1);verify(reads).waitlists(userId,null,1,20);
    }

    @Test
    void listMyWaitlist_withStatusFilter_usesFilteredQuery() {
        var w=waitingEntry();var seat=this.seat;
        var response=new WaitlistResponse(w.getId(),seat.getId(),seat.getSeatNo(),"总馆",seat.getFloor(),seat.getArea(),w.getDate(),w.getStartTime(),w.getEndTime(),w.getStatus(),w.getNotifiedAt(),w.getExpiresAt(),w.getCreatedAt());
        when(reads.waitlists(userId,WaitlistStatus.WAITING,1,20)).thenReturn(PageResult.of(List.of(response),1,1,20));
        var result=waitlistService.listMyWaitlist(userId,WaitlistStatus.WAITING,1,20);assertThat(result.items()).hasSize(1);verify(reads).waitlists(userId,WaitlistStatus.WAITING,1,20);
    }

    // ── cancelWaitlist ────────────────────────────────────────────────────

    @Test
    void cancelWaitlist_success() {
        WaitlistRow w = waitingEntry();
        when(waitlistRepository.findById(waitlistId)).thenReturn(Optional.of(w));

        waitlistService.cancelWaitlist(userId, waitlistId);

        assertThat(w.getStatus()).isEqualTo(WaitlistStatus.EXPIRED);
    }

    @Test
    void cancelWaitlist_notFound_throws() {
        when(waitlistRepository.findById(waitlistId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> waitlistService.cancelWaitlist(userId, waitlistId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void cancelWaitlist_wrongUser_throws() {
        WaitlistRow w = waitingEntry();
        w.setUserId(UUID.randomUUID()); // 不同 user
        when(waitlistRepository.findById(waitlistId)).thenReturn(Optional.of(w));

        assertThatThrownBy(() -> waitlistService.cancelWaitlist(userId, waitlistId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
    }

    @Test
    void cancelWaitlist_alreadyExpired_throws() {
        WaitlistRow w = waitingEntry();
        w.setStatus(WaitlistStatus.EXPIRED);
        when(waitlistRepository.findById(waitlistId)).thenReturn(Optional.of(w));

        assertThatThrownBy(() -> waitlistService.cancelWaitlist(userId, waitlistId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WAITLIST_NOT_CANCELLABLE);
    }

    @Test
    void cancelWaitlist_alreadyConverted_throws() {
        WaitlistRow w = waitingEntry();
        w.setStatus(WaitlistStatus.CONVERTED);
        when(waitlistRepository.findById(waitlistId)).thenReturn(Optional.of(w));

        assertThatThrownBy(() -> waitlistService.cancelWaitlist(userId, waitlistId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.WAITLIST_NOT_CANCELLABLE);
    }

    // ── notifyNextInQueue ─────────────────────────────────────────────────

    @Test
    void notifyNextInQueue_hasWaiting_notifiesFirst() {
        WaitlistRow w = waitingEntry();
        when(waitlistRepository.findWaitingQueue(seatId, LocalDate.now(),
                LocalTime.of(9, 0), LocalTime.of(11, 0))).thenReturn(List.of(w));

        waitlistService.notifyNextInQueue(seatId, LocalDate.now(), LocalTime.of(9, 0), LocalTime.of(11, 0));

        assertThat(w.getStatus()).isEqualTo(WaitlistStatus.NOTIFIED);
        assertThat(w.getNotifiedAt()).isNotNull();
        verify(notificationRepository).insert(argThat((NotificationRow n) ->
                n.getType() == NotificationType.WAITLIST_AVAILABLE
                && n.getUserId().equals(userId)));
    }

    @Test
    void notifyNextInQueue_emptyQueue_noOp() {
        when(waitlistRepository.findWaitingQueue(any(), any(), any(), any())).thenReturn(List.of());

        waitlistService.notifyNextInQueue(seatId, LocalDate.now(), LocalTime.of(9, 0), LocalTime.of(11, 0));

        verify(notificationRepository, never()).insert(any(NotificationRow.class));
    }

    // ── helpers ───────────────────────────────────────────────────────────

    private JoinWaitlistRequest buildRequest(LocalDate date, LocalTime start, LocalTime end) {
        JoinWaitlistRequest req = new JoinWaitlistRequest();
        req.setSeatId(seatId); req.setDate(date);
        req.setStartTime(start); req.setEndTime(end);
        return req;
    }

    private WaitlistRow waitingEntry() {
        WaitlistRow w = new WaitlistRow();
        w.setId(waitlistId); w.setUserId(user.getId()); w.setSeatId(seat.getId());
        w.setDate(LocalDate.now());
        w.setStartTime(LocalTime.of(9, 0)); w.setEndTime(LocalTime.of(11, 0));
        w.setStatus(WaitlistStatus.WAITING);
        w.setExpiresAt(OffsetDateTime.now().plusHours(2));
        return w;
    }
}
