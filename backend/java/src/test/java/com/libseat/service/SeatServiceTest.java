package com.libseat.service;

import com.libseat.persistence.BusinessMybatisConfiguration;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;

import com.libseat.common.ErrorCode;
import com.libseat.dto.seat.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.sql.DataSource;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SeatServiceTest {

    @BeforeAll
    static void initializeSeatMapping() throws Exception {
        new BusinessMybatisConfiguration().businessSqlSessionFactory(mock(DataSource.class));
    }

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

    @Mock SeatMapper seatRepository;
    @Mock com.libseat.persistence.mapper.ReservationMapper reservations;
    @Mock com.libseat.persistence.mapper.WaitlistMapper waitlists;
    @Mock LibraryMapper libraryRepository;
    @InjectMocks SeatService seatService;

    private UUID seatId;
    private SeatRow seat;
    private LibraryRow library;

    @BeforeEach
    void setUp() {
        org.springframework.test.util.ReflectionTestUtils.setField(seatService, "reservations", reservations);
        org.springframework.test.util.ReflectionTestUtils.setField(seatService, "waitlists", waitlists);
        seatId = UUID.randomUUID();
        library = new LibraryRow();
        library.setId(UUID.randomUUID()); library.setName("总馆");

        seat = new SeatRow();
        seat.setId(seatId); seat.setLibraryId(library.getId());
        seat.setSeatNo("3F-001"); seat.setFloor((short) 3);
        seat.setArea(SeatArea.QUIET); seat.setStatus(SeatStatus.AVAILABLE);
        seat.setHasComputer(false); seat.setHasPower(true); seat.setHasWindow(false);

        lenient().when(seatRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,SeatRow> inserted_seatRepository=new java.util.HashMap<>();
        lenient().when(seatRepository.insert(any(SeatRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,SeatRow.class);inserted_seatRepository.put(row.getId(),row);return 1;});
        lenient().when(seatRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_seatRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==SeatRow.class).map(f->{try{f.setAccessible(true);return (SeatRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(seatRepository.lockById(any())).thenAnswer(inv->seatRepository.findById(inv.getArgument(0)));
        lenient().when(libraryRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,LibraryRow> inserted_libraryRepository=new java.util.HashMap<>();
        lenient().when(libraryRepository.insert(any(LibraryRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,LibraryRow.class);inserted_libraryRepository.put(row.getId(),row);return 1;});
        lenient().when(libraryRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_libraryRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==LibraryRow.class).map(f->{try{f.setAccessible(true);return (LibraryRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
}

    @Test
    @SuppressWarnings("unchecked")
    void listSeats_noFilter_returnsPage() {
        var expected=com.libseat.dto.PageResult.of(List.of(seatService.toResponse(seat)),1,1,20);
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



        CreateSeatRequest req = new CreateSeatRequest();
        req.setLibraryId(library.getId()); req.setSeatNo("3F-001");
        req.setFloor((short) 3); req.setArea(SeatArea.QUIET);

        SeatResponse resp = seatService.createSeat(req);
        assertThat(resp).isNotNull();
        verify(seatRepository).insert(any(SeatRow.class));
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
        verify(seatRepository).deleteById(seat.getId());
    }
}
