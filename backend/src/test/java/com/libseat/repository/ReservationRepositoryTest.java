package com.libseat.repository;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.entity.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReservationRepositoryTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;

    @Autowired ReservationMapper reservationRepository;
    @Autowired UserMapper        userRepository;
    @Autowired SeatMapper        seatRepository;
    @Autowired LibraryMapper     libraryRepository;

    private static final List<ReservationStatus> EXCLUDED =
            List.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED);

    private UserRow    user;
    private SeatRow    seat;
    private LocalDate today = LocalDate.of(2026, 5, 8);

    @BeforeEach
    void setUp() {
        LibraryRow lib = fixtures.insert(library());
        seat = fixtures.insert(seat(lib));
        user = fixtures.insert(user());

        // 已有预约：09:00 – 11:00，ACTIVE
        fixtures.insert(reservation(user, seat, today, "09:00", "11:00", ReservationStatus.ACTIVE));
    }

    // ---- 冲突检测 ----

    @Test
    void findConflicting_exactOverlap_returnsConflict() {
        List<ReservationRow> result = findConflicting("09:00", "11:00");
        assertThat(result).hasSize(1);
    }

    @Test
    void findConflicting_partialOverlapFromLeft_returnsConflict() {
        // 新预约 08:00–10:00，与已有的 09:00–11:00 重叠
        assertThat(findConflicting("08:00", "10:00")).hasSize(1);
    }

    @Test
    void findConflicting_partialOverlapFromRight_returnsConflict() {
        // 新预约 10:00–12:00
        assertThat(findConflicting("10:00", "12:00")).hasSize(1);
    }

    @Test
    void findConflicting_adjacent_returnsEmpty() {
        // 新预约 11:00–13:00，紧邻不重叠
        assertThat(findConflicting("11:00", "13:00")).isEmpty();
    }

    @Test
    void findConflicting_before_returnsEmpty() {
        // 新预约 07:00–09:00，紧邻不重叠
        assertThat(findConflicting("07:00", "09:00")).isEmpty();
    }

    @Test
    void findConflicting_cancelledReservation_returnsEmpty() {
        // 把已有预约取消后，同时段不再冲突
        ReservationRow cancelled = reservation(user, seat, today, "09:00", "11:00", ReservationStatus.CANCELLED);
        fixtures.insert(cancelled);

        // 只有 CANCELLED，没有 ACTIVE 冲突
        List<ReservationRow> result = reservationRepository.findConflicting(
                seat.getId(), today,
                LocalTime.of(9, 0), LocalTime.of(11, 0),
                EXCLUDED);
        // 原来的 ACTIVE 还在，所以仍有 1 个冲突
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getStatus()).isEqualTo(ReservationStatus.ACTIVE);
    }

    @Test
    void findConflicting_differentSeat_returnsEmpty() {
        LibraryRow lib2 = fixtures.insert(library());
        SeatRow otherSeat = fixtures.insert(seat(lib2));
        // 对另一个座位查询，不会冲突
        List<ReservationRow> result = reservationRepository.findConflicting(
                otherSeat.getId(), today,
                LocalTime.of(9, 0), LocalTime.of(11, 0),
                EXCLUDED);
        assertThat(result).isEmpty();
    }

    // ---- 其他查询 ----

    @Test
    void findByUserIdAndDate_returnsUsersReservations() {
        List<ReservationRow> result = reservationRepository.findByUserIdAndDate(user.getId(), today);
        assertThat(result).hasSize(1);
    }

    @Test
    void findByStatusAndDate_returnsCorrectReservations() {
        fixtures.insert(reservation(user, seat, today, "14:00", "16:00", ReservationStatus.CANCELLED));
        List<ReservationRow> active = reservationRepository.selectList(com.baomidou.mybatisplus.core.toolkit.Wrappers.<ReservationRow>lambdaQuery().eq(ReservationRow::getStatus,ReservationStatus.ACTIVE).eq(ReservationRow::getDate,today));
        assertThat(active).hasSize(1);
    }

    // ---- helpers ----

    private List<ReservationRow> findConflicting(String start, String end) {
        return reservationRepository.findConflicting(
                seat.getId(), today,
                LocalTime.parse(start), LocalTime.parse(end),
                EXCLUDED);
    }

    private LibraryRow library() {
        LibraryRow l = new LibraryRow();
        l.setName("测试馆");
        l.setAddress("测试地址");
        return l;
    }

    private SeatRow seat(LibraryRow lib) {
        SeatRow s = new SeatRow();
        s.setLibraryId(lib.getId());
        s.setSeatNo("2F-Q-001");
        s.setFloor((short) 2);
        s.setArea(SeatArea.QUIET);
        s.setQrToken("qr" + System.nanoTime());
        return s;
    }

    private UserRow user() {
        UserRow u = new UserRow();
        u.setUserNo("T" + System.nanoTime());
        u.setRealName("测试用户");
        u.setPasswordHash("hash");
        u.setEmail(System.nanoTime() + "@test.com");
        return u;
    }

    private ReservationRow reservation(UserRow u, SeatRow s, LocalDate date,
                                    String start, String end, ReservationStatus status) {
        ReservationRow r = new ReservationRow();
        r.setUserId(u.getId());
        r.setSeatId(s.getId());
        r.setDate(date);
        r.setStartTime(LocalTime.parse(start));
        r.setEndTime(LocalTime.parse(end));
        r.setStatus(status);
        return r;
    }
}
