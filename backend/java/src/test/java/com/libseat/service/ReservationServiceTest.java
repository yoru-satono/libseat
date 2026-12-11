package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;

import com.libseat.common.ErrorCode;
import com.libseat.dto.reservation.CancelReservationRequest;
import com.libseat.dto.reservation.CheckInRequest;
import com.libseat.dto.reservation.CreateReservationRequest;
import com.libseat.dto.reservation.RenewRequest;
import com.libseat.dto.reservation.ReservationResponse;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.service.WaitlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReservationServiceTest {
    @Mock LibraryMapper rowLibraries;


    @Mock com.libseat.persistence.query.ReservationQueries reads;
    @Mock ReservationMapper reservationRepository;
    @Mock SeatMapper seatRepository;
    @Mock SystemRulesMapper systemRulesRepository;
    @Mock UserMapper userRepository;
    @Mock NotificationMapper notificationRepository;
    @Mock WaitlistEventService events;
    @Mock WaitlistService waitlistService;
    @InjectMocks ReservationService reservationService;

    private UserRow user;
    private SeatRow seat;
    private SystemRulesRow rules;
    private UUID userId, seatId, reservationId;

    @BeforeEach
    void setUp() {
        org.springframework.test.util.ReflectionTestUtils.setField(reservationService, "clock", java.time.Clock.fixed(java.time.LocalDate.now().atTime(8, 0).atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant(), java.time.ZoneId.of("Asia/Shanghai")));
        userId = UUID.randomUUID();
        seatId = UUID.randomUUID();
        reservationId = UUID.randomUUID();

        LibraryRow lib = new LibraryRow(); lib.setId(UUID.randomUUID()); lib.setName("总馆");

        user = new UserRow();
        user.setId(userId); user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.STUDENT);
        user.setFailedLoginCount((short) 0); user.setNoShowCount((short) 0);

        seat = new SeatRow();
        seat.setId(seatId); seat.setLibraryId(lib.getId());
        seat.setSeatNo("3F-001"); seat.setFloor((short) 3);
        seat.setStatus(SeatStatus.AVAILABLE); seat.setQrToken("q".repeat(64));

        rules = new SystemRulesRow();
        rules.setOpenTimeStart(LocalTime.of(7, 0));
        rules.setOpenTimeEnd(LocalTime.of(22, 0));
        rules.setAdvanceDaysMax((short) 7);
        rules.setSingleMinMinutes((short) 30);
        rules.setSingleMaxHours((short) 4);
        rules.setDailyMaxHours((short) 8);
        rules.setCheckinEarlyMinutes((short) 10);
        rules.setCheckinLateMinutes((short) 15);
        rules.setNoShowThreshold((short) 3);
        rules.setSuspendDays((short) 7);

        lenient().when(rowLibraries.update(any(),any())).thenReturn(1);
        java.util.Map<Object,LibraryRow> inserted_rowLibraries=new java.util.HashMap<>();
        lenient().when(rowLibraries.insert(any(LibraryRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,LibraryRow.class);inserted_rowLibraries.put(row.getId(),row);return 1;});
        lenient().when(rowLibraries.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_rowLibraries.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==LibraryRow.class).map(f->{try{f.setAccessible(true);return (LibraryRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(reservationRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,ReservationRow> inserted_reservationRepository=new java.util.HashMap<>();
        lenient().when(reservationRepository.insert(any(ReservationRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,ReservationRow.class);inserted_reservationRepository.put(row.getId(),row);return 1;});
        lenient().when(reservationRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_reservationRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==ReservationRow.class).map(f->{try{f.setAccessible(true);return (ReservationRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(reservationRepository.lockById(any())).thenAnswer(inv->reservationRepository.findById(inv.getArgument(0)));
        lenient().when(seatRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,SeatRow> inserted_seatRepository=new java.util.HashMap<>();
        lenient().when(seatRepository.insert(any(SeatRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,SeatRow.class);inserted_seatRepository.put(row.getId(),row);return 1;});
        lenient().when(seatRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_seatRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==SeatRow.class).map(f->{try{f.setAccessible(true);return (SeatRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(seatRepository.lockById(any())).thenAnswer(inv->seatRepository.findById(inv.getArgument(0)));
        lenient().when(systemRulesRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,SystemRulesRow> inserted_systemRulesRepository=new java.util.HashMap<>();
        lenient().when(systemRulesRepository.insert(any(SystemRulesRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,SystemRulesRow.class);inserted_systemRulesRepository.put(row.getId(),row);return 1;});
        lenient().when(systemRulesRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_systemRulesRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==SystemRulesRow.class).map(f->{try{f.setAccessible(true);return (SystemRulesRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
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
        lenient().when(reads.view(any())).thenAnswer(inv->{var r=inv.getArgument(0,ReservationRow.class);return new ReservationResponse(r.getId(),r.getSeatId(),seat.getSeatNo(),"总馆",seat.getFloor(),seat.getArea(),r.getDate(),r.getStartTime(),r.getEndTime(),r.getStatus(),r.getCheckinAt(),r.getCancelledAt(),r.getCancelReason(),r.getCreatedAt());});
}

    // ── createReservation ─────────────────────────────────────────────────

    @Test
    void createReservation_success() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));
        when(reservationRepository.findByUserIdAndDate(userId, reservationService.today())).thenReturn(List.of());
        when(reservationRepository.findConflicting(any(), any(), any(), any(), any())).thenReturn(List.of());



        CreateReservationRequest req = new CreateReservationRequest();
        req.setSeatId(seatId); req.setDate(reservationService.today());
        req.setStartTime(LocalTime.of(9, 0)); req.setEndTime(LocalTime.of(11, 0));

        ReservationResponse resp = reservationService.createReservation(userId, req);
        assertThat(resp.seatId()).isEqualTo(seatId);
        verify(notificationRepository).insert(argThat((NotificationRow n) ->
                n.getType() == NotificationType.RESERVATION_SUCCESS
                && n.getUserId().equals(userId)));
    }

    @Test
    void createReservation_conflict_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));
        when(reservationRepository.findByUserIdAndDate(userId, reservationService.today())).thenReturn(List.of());

        ReservationRow existing = new ReservationRow();
        when(reservationRepository.findConflicting(any(), any(), any(), any(), any()))
                .thenReturn(List.of(existing));

        CreateReservationRequest req = new CreateReservationRequest();
        req.setSeatId(seatId); req.setDate(reservationService.today());
        req.setStartTime(LocalTime.of(9, 0)); req.setEndTime(LocalTime.of(11, 0));

        assertThatThrownBy(() -> reservationService.createReservation(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESERVATION_CONFLICT);
    }

    @Test
    void createReservation_dailyLimitExceeded_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));

        // 已预约 7 小时（420 分钟），再预约 2 小时超出每日 8 小时上限
        ReservationRow existing = new ReservationRow();
        existing.setStatus(ReservationStatus.ACTIVE);
        existing.setDate(reservationService.today());
        existing.setStartTime(LocalTime.of(7, 0)); existing.setEndTime(LocalTime.of(14, 0));
        when(reservationRepository.findByUserIdAndDate(userId, reservationService.today()))
                .thenReturn(List.of(existing));

        CreateReservationRequest req = new CreateReservationRequest();
        req.setSeatId(seatId); req.setDate(reservationService.today());
        req.setStartTime(LocalTime.of(15, 0)); req.setEndTime(LocalTime.of(17, 0));

        assertThatThrownBy(() -> reservationService.createReservation(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DAILY_LIMIT_EXCEEDED);
    }

    @Test
    void createReservation_durationTooShort_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));

        CreateReservationRequest req = new CreateReservationRequest();
        req.setSeatId(seatId); req.setDate(reservationService.today());
        req.setStartTime(LocalTime.of(9, 0)); req.setEndTime(LocalTime.of(9, 15)); // 15 min < 30

        assertThatThrownBy(() -> reservationService.createReservation(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESERVATION_DURATION_INVALID)
                .hasFieldOrPropertyWithValue("reason", "RESERVATION_TOO_SHORT")
                .hasFieldOrPropertyWithValue("details", java.util.Map.of("minMinutes", 30));
    }

    @Test
    void createReservation_durationTooLongExposesMinutesAndKeepsHoursInMessage() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));

        CreateReservationRequest req = new CreateReservationRequest();
        req.setSeatId(seatId);
        req.setDate(reservationService.today());
        req.setStartTime(LocalTime.of(9, 0));
        req.setEndTime(LocalTime.of(14, 0));

        assertThatThrownBy(() -> reservationService.createReservation(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasMessage("单次预约时长不得超过 4 小时")
                .hasFieldOrPropertyWithValue("reason", "RESERVATION_TOO_LONG")
                .hasFieldOrPropertyWithValue("details", java.util.Map.of("maxMinutes", 240L));
    }

    @Test
    void createReservation_outOfHours_throws() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));

        CreateReservationRequest req = new CreateReservationRequest();
        req.setSeatId(seatId); req.setDate(reservationService.today());
        req.setDate(reservationService.today().plusDays(1)); req.setStartTime(LocalTime.of(6, 0)); req.setEndTime(LocalTime.of(8, 0)); // 开始时间 < 7:00

        assertThatThrownBy(() -> reservationService.createReservation(userId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESERVATION_OUT_OF_HOURS);
    }

    // ── cancelReservation ─────────────────────────────────────────────────

    @Test
    void cancelReservation_success() {
        ReservationRow r = activeReservation(reservationService.today().plusDays(1), LocalTime.of(9, 0), LocalTime.of(11, 0));
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        reservationService.cancelReservation(userId, reservationId, null);

        assertThat(r.getStatus()).isEqualTo(ReservationStatus.CANCELLED);
        assertThat(r.getCancelledAt()).isNotNull();
    }

    @Test
    void cancelReservation_withReason_savesCancelReason() {
        ReservationRow r = activeReservation(reservationService.today().plusDays(1), LocalTime.of(9, 0), LocalTime.of(11, 0));
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        CancelReservationRequest req = new CancelReservationRequest();
        req.setCancelReason("临时有事");
        reservationService.cancelReservation(userId, reservationId, req);

        assertThat(r.getCancelReason()).isEqualTo("临时有事");
    }

    @Test
    void cancelReservation_alreadyStarted_throws() {
        // 昨天的预约：时间已远超开始前30分钟
        ReservationRow r = activeReservation(reservationService.today().minusDays(1), LocalTime.of(9, 0), LocalTime.of(11, 0));
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        assertThatThrownBy(() -> reservationService.cancelReservation(userId, reservationId, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESERVATION_CANCEL_TOO_LATE);
    }

    @Test
    void cancelReservation_withinThirtyMinutes_throws() {
        // 今天、10分钟后开始：在30分钟截止窗口内
        LocalTime start = reservationService.now().toLocalTime().plusMinutes(10).withSecond(0).withNano(0);
        ReservationRow r = activeReservation(reservationService.today(), start, start.plusHours(2));
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        assertThatThrownBy(() -> reservationService.cancelReservation(userId, reservationId, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESERVATION_CANCEL_TOO_LATE);
    }

    @Test
    void cancelReservation_notActive_throws() {
        ReservationRow r = activeReservation(reservationService.today().plusDays(1), LocalTime.of(9, 0), LocalTime.of(11, 0));
        r.setStatus(ReservationStatus.CANCELLED);
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        assertThatThrownBy(() -> reservationService.cancelReservation(userId, reservationId, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESERVATION_ALREADY_STARTED);
    }

    @Test
    void cancelReservation_wrongUser_throws() {
        ReservationRow r = activeReservation(reservationService.today().plusDays(1), LocalTime.of(9, 0), LocalTime.of(11, 0));
        r.setUserId(UUID.randomUUID()); // 不同 userId
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        assertThatThrownBy(() -> reservationService.cancelReservation(userId, reservationId, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
    }

    // ── checkIn ───────────────────────────────────────────────────────────

    @Test
    void checkIn_success() {
        // Use now as start time so the check-in window (start-10min to start+15min) always includes now
        LocalTime start = reservationService.now().toLocalTime().truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        ReservationRow r = activeReservation(reservationService.today(), start, start.plusHours(1));
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));

        CheckInRequest req = new CheckInRequest(); req.setQrToken("q".repeat(64));
        reservationService.checkIn(userId, reservationId, req);

        assertThat(r.getStatus()).isEqualTo(ReservationStatus.CHECKED_IN);
        assertThat(r.getCheckinAt()).isNotNull();
    }

    @Test
    void checkIn_wrongQrToken_throws() {
        ReservationRow r = activeReservation(reservationService.today(), reservationService.now().toLocalTime().minusMinutes(5), reservationService.now().toLocalTime().plusHours(1));
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        CheckInRequest req = new CheckInRequest(); req.setQrToken("wrong");
        assertThatThrownBy(() -> reservationService.checkIn(userId, reservationId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_INVALID);
    }

    @Test
    void checkIn_outsideWindow_throws() {
        // 预约开始时间 1 小时后，还未到签到窗口
        ReservationRow r = activeReservation(reservationService.today(), reservationService.now().toLocalTime().plusHours(1), reservationService.now().toLocalTime().plusHours(3));
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));

        CheckInRequest req = new CheckInRequest(); req.setQrToken("q".repeat(64));
        assertThatThrownBy(() -> reservationService.checkIn(userId, reservationId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.CHECKIN_WINDOW_CLOSED);
    }

    // ── renew ─────────────────────────────────────────────────────────────

    @Test
    void renew_success() {
        LocalTime end = reservationService.now().toLocalTime().plusMinutes(10).withSecond(0).withNano(0); // 还有 10 分钟结束，在续约窗口内
        ReservationRow r = checkedInReservation(reservationService.today(), reservationService.now().toLocalTime().minusHours(1), end);
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));
        when(reservationRepository.findConflicting(any(), any(), any(), any(), any())).thenReturn(List.of());



        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));
        RenewRequest req = new RenewRequest(); req.setNewEndTime(end.plusHours(1));
        ReservationResponse resp = reservationService.renew(userId, reservationId, req);

        assertThat(resp).isNotNull();
    }

    @Test
    void renew_chainTooLongExposesChainLimit() {
        LocalTime end = LocalTime.of(8, 10);
        ReservationRow reservation = checkedInReservation(reservationService.today(), LocalTime.of(7, 0), end);
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(reservation));
        when(systemRulesRepository.findByLibraryId(any())).thenReturn(Optional.of(rules));

        RenewRequest req = new RenewRequest();
        req.setNewEndTime(LocalTime.of(11, 30));

        assertThatThrownBy(() -> reservationService.renew(userId, reservationId, req))
                .isInstanceOf(BusinessException.class)
                .hasMessage("单次预约时长不合规")
                .hasFieldOrPropertyWithValue("reason", "RENEWAL_CHAIN_TOO_LONG")
                .hasFieldOrPropertyWithValue("details", java.util.Map.of("maxMinutes", 240L));
    }

    @Test
    void renew_outsideWindow_throws() {
        // 距结束还有 30 分钟，不在续约窗口（< 15 分钟前）
        LocalTime end = reservationService.now().toLocalTime().plusMinutes(30);
        ReservationRow r = activeReservation(reservationService.today(), reservationService.now().toLocalTime().minusHours(1), end);
        when(reservationRepository.findById(reservationId)).thenReturn(Optional.of(r));

        RenewRequest req = new RenewRequest(); req.setNewEndTime(end.plusHours(1));
        assertThatThrownBy(() -> reservationService.renew(userId, reservationId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RENEW_WINDOW_CLOSED);
    }

    // ── helpers ───────────────────────────────────────────────────────────

    private ReservationRow activeReservation(LocalDate date, LocalTime start, LocalTime end) {
        ReservationRow r = new ReservationRow();
        r.setId(reservationId); r.setUserId(user.getId()); r.setSeatId(seat.getId());
        r.setDate(date); r.setStartTime(start); r.setEndTime(end);
        r.setStatus(ReservationStatus.ACTIVE);
        return r;
    }

    private ReservationRow checkedInReservation(LocalDate date, LocalTime start, LocalTime end) {
        ReservationRow r = activeReservation(date, start, end);
        r.setStatus(ReservationStatus.CHECKED_IN);
        r.setCheckinAt(reservationService.timestamp());
        return r;
    }
}
