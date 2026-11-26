package com.libseat.ai.action;

import com.libseat.dto.reservation.ReservationResponse;
import com.libseat.dto.seat.SeatResponse;
import com.libseat.entity.SeatArea;
import java.time.*;
import java.util.UUID;

/** Complete confirmation display, always produced by the server and backed by an immutable record. */
public record AiActionView(UUID id, UUID conversationId, String type, String status, Target target,
        Instant createdAt, Instant expiresAt, Instant completedAt, ReservationResponse result, Failure error) {
    public record Failure(String code, String message) {}
    public record Seat(UUID id, UUID libraryId, String libraryName, String seatNo, short floor, SeatArea area,
            boolean hasPower, boolean hasComputer, boolean hasWindow) {
        public static Seat from(SeatResponse seat) {
            return new Seat(seat.id(), seat.libraryId(), seat.libraryName(), seat.seatNo(), seat.floor(), seat.area(),
                    seat.hasPower(), seat.hasComputer(), seat.hasWindow());
        }
    }
    public record Target(Seat seat, UUID reservationId, LocalDate date, LocalTime startTime, LocalTime endTime) {}
}
