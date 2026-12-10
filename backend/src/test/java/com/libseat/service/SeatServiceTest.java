package com.libseat.service;

import com.libseat.common.ErrorCode;
import com.libseat.dto.seat.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.LibraryRepository;
import com.libseat.repository.SeatRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SeatServiceTest {
    @Mock com.libseat.persistence.query.CatalogQueries reads;


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", " ", "\t\r\n", "\u2003"})
    void updateSeat_rejectsBlankNumberWithoutChangingSeat(String blank) {
        var req = new UpdateSeatRequest(); req.setSeatNo(blank);
        assertThatThrownBy(() -> seatService.updateSeat(seatId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_INVALID);
        assertThat(seat.getSeatNo()).isEqualTo("3F-001");
        verifyNoInteractions(seatRepository);
    }

    @Test
    void updateSeat_nullNumberAllowsPartialUpdate() {
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        var req = new UpdateSeatRequest(); req.setSeatNo(null); req.setFloor((short) 0);
        var result = seatService.updateSeat(seatId, req);
        assertThat(result.seatNo()).isEqualTo("3F-001");
        assertThat(result.floor()).isZero();
    }

    @Mock SeatRepository seatRepository;
    @Mock com.libseat.repository.ReservationRepository reservations;
    @Mock com.libseat.repository.WaitlistRepository waitlists;
    @Mock LibraryRepository libraryRepository;
    @InjectMocks SeatService seatService;

    private UUID seatId;
    private Seat seat;
    private Library library;

    @BeforeEach
    void setUp() {
        org.springframework.test.util.ReflectionTestUtils.setField(seatService, "reservations", reservations);
        org.springframework.test.util.ReflectionTestUtils.setField(seatService, "waitlists", waitlists);
        seatId = UUID.randomUUID();
        library = new Library();
        library.setId(UUID.randomUUID()); library.setName("总馆");

        seat = new Seat();
        seat.setId(seatId); seat.setLibrary(library);
        seat.setSeatNo("3F-001"); seat.setFloor((short) 3);
        seat.setArea(SeatArea.QUIET); seat.setStatus(SeatStatus.AVAILABLE);
        seat.setHasComputer(false); seat.setHasPower(true); seat.setHasWindow(false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listSeats_noFilter_returnsPage() {
        var expected=com.libseat.dto.PageResult.of(List.of(SeatService.toResponse(seat)),1,1,20);
        when(reads.seats(null,null,null,null,null,null,null,null,null,true,false,null,1,20)).thenReturn(expected);
        var result=seatService.listSeats(null,null,null,null,null,null,null,1,20);
        assertThat(result).isSameAs(expected);assertThat(result.items().getFirst().seatNo()).isEqualTo("3F-001");
        verifyNoInteractions(seatRepository);
    }

    @Test
    void getSeat_success() {
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        SeatResponse resp = seatService.getSeat(seatId);
        assertThat(resp.seatNo()).isEqualTo("3F-001");
        assertThat(resp.libraryName()).isEqualTo("总馆");
    }

    @Test
    void getSeat_notFound_throws() {
        when(seatRepository.findById(seatId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> seatService.getSeat(seatId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void createSeat_success() {
        when(libraryRepository.findById(library.getId())).thenReturn(Optional.of(library));
        when(seatRepository.saveAndFlush(any())).thenReturn(seat);

        CreateSeatRequest req = new CreateSeatRequest();
        req.setLibraryId(library.getId()); req.setSeatNo("3F-001");
        req.setFloor((short) 3); req.setArea(SeatArea.QUIET);

        SeatResponse resp = seatService.createSeat(req);
        assertThat(resp).isNotNull();
        verify(seatRepository).saveAndFlush(any(Seat.class));
    }

    @Test
    void createSeat_libraryNotFound_throws() {
        when(libraryRepository.findById(any())).thenReturn(Optional.empty());

        CreateSeatRequest req = new CreateSeatRequest();
        req.setLibraryId(UUID.randomUUID()); req.setSeatNo("3F-001");
        req.setFloor((short) 3); req.setArea(SeatArea.QUIET);

        assertThatThrownBy(() -> seatService.createSeat(req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESOURCE_NOT_FOUND);
    }

    @Test
    void deleteSeat_success() {
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));
        seatService.deleteSeat(seatId);
        verify(seatRepository).delete(seat);
    }
}
