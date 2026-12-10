package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;

import com.libseat.common.ErrorCode;
import com.libseat.dto.library.CreateLibraryRequest;
import com.libseat.dto.library.LibraryResponse;
import com.libseat.dto.library.UpdateLibraryRequest;
import com.libseat.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LibraryServiceTest {
    @Mock com.libseat.persistence.query.CatalogQueries reads;


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"", " ", "\t\r\n", "\u2003"})
    void updateLibrary_rejectsBlankNameWithoutChangingLibrary(String blank) {
        var req = new UpdateLibraryRequest(); req.setName(blank);
        assertThatThrownBy(() -> libraryService.updateLibrary(libraryId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_INVALID);
        assertThat(library.getName()).isEqualTo("总馆");
        verifyNoInteractions(libraryRepository);
    }

    @Test
    void updateLibrary_nullNameAllowsPartialUpdate() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(library));
        var req = new UpdateLibraryRequest(); req.setName(null); req.setAddress("新地址");
        var result = libraryService.updateLibrary(libraryId, req);
        assertThat(result.name()).isEqualTo("总馆");
        assertThat(result.address()).isEqualTo("新地址");
    }

    @Mock LibraryMapper libraryRepository;
    @Mock SeatMapper seatRepository;
    @Mock com.libseat.persistence.mapper.SystemRulesMapper rules;
    @InjectMocks LibraryService libraryService;

    private UUID libraryId;
    private LibraryRow library;

    @BeforeEach
    void setUp() {
        org.springframework.test.util.ReflectionTestUtils.setField(libraryService, "rules", rules);
        libraryId = UUID.randomUUID();
        library = new LibraryRow();
        library.setId(libraryId);
        library.setName("总馆");
        library.setAddress("校园路1号");

        lenient().when(libraryRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,LibraryRow> inserted_libraryRepository=new java.util.HashMap<>();
        lenient().when(libraryRepository.insert(any(LibraryRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,LibraryRow.class);inserted_libraryRepository.put(row.getId(),row);return 1;});
        lenient().when(libraryRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_libraryRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==LibraryRow.class).map(f->{try{f.setAccessible(true);return (LibraryRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(seatRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,SeatRow> inserted_seatRepository=new java.util.HashMap<>();
        lenient().when(seatRepository.insert(any(SeatRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,SeatRow.class);inserted_seatRepository.put(row.getId(),row);return 1;});
        lenient().when(seatRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_seatRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==SeatRow.class).map(f->{try{f.setAccessible(true);return (SeatRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(seatRepository.lockById(any())).thenAnswer(inv->seatRepository.findById(inv.getArgument(0)));
}

    // ── listLibraries ─────────────────────────────────────────────────────

    @Test
    void listLibraries_returnsAll() {
        when(reads.libraries()).thenReturn(List.of(LibraryService.toResponse(library)));
        var result=libraryService.listLibraries();assertThat(result).hasSize(1);assertThat(result.getFirst().name()).isEqualTo("总馆");verify(reads).libraries();
    }

    // ── getLibrary ────────────────────────────────────────────────────────

    @Test
    void getLibrary_success() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(library));

        LibraryResponse resp = libraryService.getLibrary(libraryId);

        assertThat(resp.id()).isEqualTo(libraryId);
    }

    @Test
    void getLibrary_notFound_throws() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> libraryService.getLibrary(libraryId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESOURCE_NOT_FOUND);
    }

    // ── createLibrary ─────────────────────────────────────────────────────

    @Test
    void createLibrary_success() {
        when(libraryRepository.existsByName("新馆")).thenReturn(false);



        CreateLibraryRequest req = new CreateLibraryRequest();
        req.setName("新馆"); req.setAddress("东区");

        LibraryResponse resp = libraryService.createLibrary(req);

        assertThat(resp.name()).isEqualTo("新馆");
        verify(libraryRepository).insert(any(LibraryRow.class));
    }

    @Test
    void createLibrary_duplicateName_throws() {
        when(libraryRepository.existsByName("总馆")).thenReturn(true);

        CreateLibraryRequest req = new CreateLibraryRequest();
        req.setName("总馆");

        assertThatThrownBy(() -> libraryService.createLibrary(req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.LIBRARY_NAME_DUPLICATE);
    }

    // ── updateLibrary ─────────────────────────────────────────────────────

    @Test
    void updateLibrary_nameChanged_success() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(library));
        when(libraryRepository.existsByName("分馆")).thenReturn(false);

        UpdateLibraryRequest req = new UpdateLibraryRequest();
        req.setName("分馆");

        LibraryResponse resp = libraryService.updateLibrary(libraryId, req);

        assertThat(resp.name()).isEqualTo("分馆");
    }

    @Test
    void updateLibrary_sameNameNotChecked() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(library));

        UpdateLibraryRequest req = new UpdateLibraryRequest();
        req.setName("总馆"); // 名称不变，不需要重复性校验

        libraryService.updateLibrary(libraryId, req);

        verify(libraryRepository, never()).existsByName(any());
    }

    @Test
    void updateLibrary_duplicateName_throws() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(library));
        when(libraryRepository.existsByName("分馆")).thenReturn(true);

        UpdateLibraryRequest req = new UpdateLibraryRequest();
        req.setName("分馆");

        assertThatThrownBy(() -> libraryService.updateLibrary(libraryId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.LIBRARY_NAME_DUPLICATE);
    }

    // ── deleteLibrary ─────────────────────────────────────────────────────

    @Test
    void deleteLibrary_success() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(library));
        when(seatRepository.existsByLibraryId(libraryId)).thenReturn(false);

        libraryService.deleteLibrary(libraryId);

        verify(libraryRepository).deleteById(library.getId());
    }

    @Test
    void deleteLibrary_hasSeats_throws() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.of(library));
        when(seatRepository.existsByLibraryId(libraryId)).thenReturn(true);

        assertThatThrownBy(() -> libraryService.deleteLibrary(libraryId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_INVALID);
    }

    @Test
    void deleteLibrary_notFound_throws() {
        when(libraryRepository.findById(libraryId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> libraryService.deleteLibrary(libraryId))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RESOURCE_NOT_FOUND);
    }
}
