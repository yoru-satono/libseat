package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.common.Messages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.UUID;

import com.libseat.dto.PageResult;
import com.libseat.dto.seat.*;
import com.libseat.entity.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class SeatService {
    private final com.libseat.persistence.query.CatalogQueries reads;


    private final SeatMapper seatRepository;
    private final LibraryMapper libraryRepository;

    @org.springframework.beans.factory.annotation.Autowired private com.libseat.persistence.mapper.ReservationMapper reservations;
    @org.springframework.beans.factory.annotation.Autowired private com.libseat.persistence.mapper.WaitlistMapper waitlists;

    public PageResult<SeatResponse> listSeats(Short floor, SeatArea area,
                                              Boolean hasComputer, Boolean hasPower,
                                              LocalDate date, LocalTime startTime, LocalTime endTime,
                                              int page, int pageSize) {
        return listSeats(null, floor, area, hasComputer, hasPower, null, date, startTime, endTime, true, false, null, page, pageSize);
    }
    public PageResult<SeatResponse> listSeats(UUID libraryId, Short floor, SeatArea area, Boolean computer, Boolean power, Boolean window,
        LocalDate date, LocalTime start, LocalTime end, boolean availableOnly, boolean admin, SeatStatus status, int page, int size) {
        return reads.seats(libraryId,floor,area,computer,power,window,date,start,end,availableOnly,admin,status,page,size);
    }
    public String qrToken(UUID id) { return findSeat(id).getQrToken(); }

    public SeatResponse getSeat(UUID seatId) {
        return toResponse(findSeat(seatId));
    }

    @Transactional
    public SeatResponse createSeat(CreateSeatRequest req) {
        LibraryRow library = libraryRepository.findById(req.getLibraryId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("seatService.message2")));

        SeatRow seat = new SeatRow();
        seat.setLibraryId(library.getId());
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
        if (seatRepository.existsByLibraryIdAndSeatNo(seat.getLibraryId(), seat.getSeatNo())) throw new BusinessException(ErrorCode.SEAT_NO_DUPLICATE);
        seatRepository.insert(seat);

        return toResponse(seat);
    }

    @Transactional
    public SeatResponse updateSeat(UUID seatId, UpdateSeatRequest req) {
        if (req.getSeatNo() != null && req.getSeatNo().isBlank()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("seatService.message3"));
        }
        seatRepository.lockById(seatId);
        SeatRow seat = findSeat(seatId);
        if (req.getSeatNo() != null && !req.getSeatNo().equals(seat.getSeatNo()) && seatRepository.existsByLibraryIdAndSeatNo(seat.getLibraryId(), req.getSeatNo())) throw new BusinessException(ErrorCode.SEAT_NO_DUPLICATE);

        if (req.getSeatNo() != null) seat.setSeatNo(req.getSeatNo());
        if (req.getFloor() != null) seat.setFloor(req.getFloor());
        if (req.getArea() != null) seat.setArea(req.getArea());
        if (req.getHasComputer() != null) seat.setHasComputer(req.getHasComputer());
        if (req.getHasPower() != null) seat.setHasPower(req.getHasPower());
        if (req.getHasWindow() != null) seat.setHasWindow(req.getHasWindow());
        if (req.getStatus() != null) seat.setStatus(req.getStatus());
        if (req.getPosX() != null) seat.setPosX(req.getPosX());
        if (req.getPosY() != null) seat.setPosY(req.getPosY());

        var patch=Wrappers.<SeatRow>lambdaUpdate().eq(SeatRow::getId,seatId)
            .set(req.getSeatNo()!=null,SeatRow::getSeatNo,seat.getSeatNo()).set(req.getFloor()!=null,SeatRow::getFloor,seat.getFloor()).set(req.getArea()!=null,SeatRow::getArea,seat.getArea())
            .set(req.getHasComputer()!=null,SeatRow::getHasComputer,seat.getHasComputer()).set(req.getHasPower()!=null,SeatRow::getHasPower,seat.getHasPower()).set(req.getHasWindow()!=null,SeatRow::getHasWindow,seat.getHasWindow())
            .set(req.getStatus()!=null,SeatRow::getStatus,seat.getStatus()).set(req.getPosX()!=null,SeatRow::getPosX,seat.getPosX()).set(req.getPosY()!=null,SeatRow::getPosY,seat.getPosY());
        if(patch.getSqlSet()!=null && !patch.getSqlSet().isEmpty())seatRepository.update(null,patch);
        return toResponse(seat);
    }

    @Transactional
    public void deleteSeat(UUID seatId) {
        SeatRow seat = findSeat(seatId);
        seatRepository.lockById(seatId);
        if (reservations.existsBySeatId(seatId) || waitlists.existsBySeatId(seatId)) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("seatService.message4"));
        seatRepository.deleteById(seat.getId());
    }

    private SeatRow findSeat(UUID seatId) {
        return seatRepository.findById(seatId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("seatService.message5")));
    }

    SeatResponse toResponse(SeatRow s) {
        return new SeatResponse(
                s.getId(),
                s.getLibraryId(),
                libraryRepository.findById(s.getLibraryId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getName(),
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
