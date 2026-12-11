package com.libseat.repository;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.entity.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;



import static org.assertj.core.api.Assertions.assertThat;

class SeatRepositoryTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;

    @Autowired SeatMapper    seatRepository;
    @Autowired LibraryMapper libraryRepository;

    private LibraryRow library;

    @BeforeEach
    void setUp() {
        library = fixtures.insert(library("中心图书馆"));

        fixtures.insert(seat(library, "2F-Q-001", (short) 2, SeatArea.QUIET,  qr(1)));
        fixtures.insert(seat(library, "2F-Q-002", (short) 2, SeatArea.QUIET,  qr(2)));
        fixtures.insert(seat(library, "3F-C-001", (short) 3, SeatArea.COMPUTER, qr(3)));
    }

    @Test
    void findByQrToken_existingToken_returnsSeat() {
        assertThat(findQr(qr(1)))
                .isPresent()
                .hasValueSatisfying(s -> assertThat(s.getSeatNo()).isEqualTo("2F-Q-001"));
    }

    @Test
    void findByQrToken_unknownToken_returnsEmpty() {
        assertThat(findQr("no_such_token_0000000000000000000000000000000000000000000000000")).isEmpty();
    }

    @Test
    void findByFilters_noFilters_returnsAllSeatsInLibrary() {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow> result = seatRepository.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow>(1,10),spec(null, null, null));
        assertThat(result.getTotal()).isEqualTo(3);
    }

    @Test
    void findByFilters_withFloor_returnsOnlyThatFloor() {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow> result = seatRepository.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow>(1,10),spec((short) 2, null, null));
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getRecords()).allMatch(s -> s.getFloor() == 2);
    }

    @Test
    void findByFilters_withArea_returnsOnlyThatArea() {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow> result = seatRepository.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow>(1,10),spec(null, SeatArea.COMPUTER, null));
        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getRecords().get(0).getSeatNo()).isEqualTo("3F-C-001");
    }

    @Test
    void findByFilters_withFloorAndArea_returnsMatchingSeats() {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow> result = seatRepository.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<SeatRow>(1,10),spec((short) 2, SeatArea.QUIET, null));
        assertThat(result.getTotal()).isEqualTo(2);
    }

    // ---- helpers ----

    private java.util.Optional<SeatRow> findQr(String token) {return java.util.Optional.ofNullable(seatRepository.selectOne(com.baomidou.mybatisplus.core.toolkit.Wrappers.<SeatRow>lambdaQuery().eq(SeatRow::getQrToken,token)));}
    private com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SeatRow> spec(Short floor,SeatArea area,SeatStatus status) {
        return com.baomidou.mybatisplus.core.toolkit.Wrappers.<SeatRow>lambdaQuery().eq(SeatRow::getLibraryId,library.getId()).eq(floor!=null,SeatRow::getFloor,floor).eq(area!=null,SeatRow::getArea,area).eq(status!=null,SeatRow::getStatus,status);
    }

    private String qr(int n) {
        return String.format("%064d", n);
    }

    private LibraryRow library(String name) {
        LibraryRow l = new LibraryRow();
        l.setName(name);
        l.setAddress("测试地址");
        return l;
    }

    private SeatRow seat(LibraryRow lib, String seatNo, short floor, SeatArea area, String qrToken) {
        SeatRow s = new SeatRow();
        s.setLibraryId(lib.getId());
        s.setSeatNo(seatNo);
        s.setFloor(floor);
        s.setArea(area);
        s.setQrToken(qrToken);
        return s;
    }
}
