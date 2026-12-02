package com.libseat.service;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.seat.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.LibraryRepository;
import com.libseat.repository.SeatRepository;
import com.libseat.repository.SeatSpecifications;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class SeatService {

    private final SeatRepository seatRepository;
    private final LibraryRepository libraryRepository;

    @org.springframework.beans.factory.annotation.Autowired private com.libseat.repository.ReservationRepository reservations;
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.repository.WaitlistRepository waitlists;

    public PageResult<SeatResponse> listSeats(Short floor, SeatArea area,
                                              Boolean hasComputer, Boolean hasPower,
                                              LocalDate date, LocalTime startTime, LocalTime endTime,
                                              int page, int pageSize) {
        return listSeats(null, floor, area, hasComputer, hasPower, null, date, startTime, endTime, true, false, null, page, pageSize);
    }
    public PageResult<SeatResponse> listSeats(UUID libraryId, Short floor, SeatArea area, Boolean computer, Boolean power, Boolean window,
        LocalDate date, LocalTime start, LocalTime end, boolean availableOnly, boolean admin, SeatStatus status, int page, int size) {
        int count = (date == null ? 0 : 1) + (start == null ? 0 : 1) + (end == null ? 0 : 1);
        if (count != 0 && count != 3 || start != null && !start.isBefore(end)) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("seatService.message"));
        Specification<Seat> spec = Specification.where(SeatSpecifications.withStatus(admin ? status : SeatStatus.AVAILABLE))
            .and(SeatSpecifications.withFloor(floor)).and(SeatSpecifications.withArea(area))
            .and(SeatSpecifications.hasComputer(computer)).and(SeatSpecifications.hasPower(power));
        if (libraryId != null) spec = spec.and(SeatSpecifications.inLibrary(libraryId));
        if (window != null) spec = spec.and((r,q,cb) -> cb.equal(r.get("hasWindow"), window));
        if (availableOnly) spec = spec.and(SeatSpecifications.availableAt(date, start, end));
        var pg = seatRepository.findAll(spec, com.libseat.common.Pages.of(page, size, Sort.by("floor", "seatNo")));
        var rows = pg.getContent().stream().map(seat -> {
            var r = toResponse(seat);
            Boolean free = date == null ? null : reservations.findConflicting(seat.getId(), date, start, end, java.util.EnumSet.of(ReservationStatus.CANCELLED, ReservationStatus.NO_SHOW, ReservationStatus.COMPLETED)).isEmpty();
            return new SeatResponse(r.id(), r.libraryId(), r.libraryName(), r.seatNo(), r.floor(), r.area(), r.hasComputer(), r.hasPower(), r.hasWindow(), r.status(), r.posX(), r.posY(), free);
        }).toList();
        return PageResult.of(rows, pg.getTotalElements(), page, size);
    }
    public String qrToken(UUID id) { return findSeat(id).getQrToken(); }

    public SeatResponse getSeat(UUID seatId) {
        return toResponse(findSeat(seatId));
    }

    @Transactional
    public SeatResponse createSeat(CreateSeatRequest req) {
        Library library = libraryRepository.findById(req.getLibraryId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("seatService.message2")));

        Seat seat = new Seat();
        seat.setLibrary(library);
        seat.setSeatNo(req.getSeatNo());
        seat.setFloor(req.getFloor());
        seat.setArea(req.getArea());
        seat.setHasComputer(Boolean.TRUE.equals(req.getHasComputer()));
        seat.setHasPower(Boolean.TRUE.equals(req.getHasPower()));
        seat.setHasWindow(Boolean.TRUE.equals(req.getHasWindow()));
        seat.setStatus(SeatStatus.AVAILABLE);
        seat.setPosX(req.getPosX());
        seat.setPosY(req.getPosY());
        byte[] token = new byte[32]; new java.security.SecureRandom().nextBytes(token);
        seat.setQrToken(java.util.HexFormat.of().formatHex(token));
        if (seatRepository.existsByLibraryIdAndSeatNo(seat.getLibrary().getId(), seat.getSeatNo())) throw new BusinessException(ErrorCode.SEAT_NO_DUPLICATE);
        seatRepository.saveAndFlush(seat);

        return toResponse(seat);
    }

    @Transactional
    public SeatResponse updateSeat(UUID seatId, UpdateSeatRequest req) {
        if (req.getSeatNo() != null && req.getSeatNo().isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("seatService.message3"));
        }
        seatRepository.lockById(seatId);
        Seat seat = findSeat(seatId);
        if (req.getSeatNo() != null && !req.getSeatNo().equals(seat.getSeatNo()) && seatRepository.existsByLibraryIdAndSeatNo(seat.getLibrary().getId(), req.getSeatNo())) throw new BusinessException(ErrorCode.SEAT_NO_DUPLICATE);

        if (req.getSeatNo() != null) seat.setSeatNo(req.getSeatNo());
        if (req.getFloor() != null) seat.setFloor(req.getFloor());
        if (req.getArea() != null) seat.setArea(req.getArea());
        if (req.getHasComputer() != null) seat.setHasComputer(req.getHasComputer());
        if (req.getHasPower() != null) seat.setHasPower(req.getHasPower());
        if (req.getHasWindow() != null) seat.setHasWindow(req.getHasWindow());
        if (req.getStatus() != null) seat.setStatus(req.getStatus());
        if (req.getPosX() != null) seat.setPosX(req.getPosX());
        if (req.getPosY() != null) seat.setPosY(req.getPosY());

        return toResponse(seat);
    }

    @Transactional
    public void deleteSeat(UUID seatId) {
        Seat seat = findSeat(seatId);
        seatRepository.lockById(seatId);
        if (reservations.existsBySeatId(seatId) || waitlists.existsBySeatId(seatId)) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("seatService.message4"));
        seatRepository.delete(seat);
    }

    private Seat findSeat(UUID seatId) {
        return seatRepository.findById(seatId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("seatService.message5")));
    }

    static SeatResponse toResponse(Seat s) {
        return new SeatResponse(
                s.getId(),
                s.getLibrary().getId(),
                s.getLibrary().getName(),
                s.getSeatNo(),
                s.getFloor(),
                s.getArea(),
                s.getHasComputer(),
                s.getHasPower(),
                s.getHasWindow(),
                s.getStatus(),
                s.getPosX(),
                s.getPosY());
    }
}
