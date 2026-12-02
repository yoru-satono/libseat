package com.libseat.ai.action;

import com.libseat.common.Messages;

import com.libseat.ai.AiQueryResult;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import java.time.*;
import java.util.UUID;
import tools.jackson.databind.*;

/** Resolves targets only from an actual result in the current user's conversation/tool execution. */
public record AiActionSelection(String type, UUID seatId, UUID reservationId, LocalDate date, LocalTime startTime, LocalTime endTime) {
    public static AiActionSelection resolve(String type, AiQueryResult source, UUID targetId) {
        try {
            var json = new ObjectMapper(); var data = json.valueToTree(source.data());
            if ("CREATE".equals(type) && source.type().equals("searchAvailableSeats")) {
                for (var seat : data.path("items")) if (seat.path("id").asString().equals(targetId.toString())) {
                    var query = json.valueToTree(source.query());
                    return new AiActionSelection(type, targetId, null, LocalDate.parse(query.path("date").asString()),
                            LocalTime.parse(query.path("startTime").asString()), LocalTime.parse(query.path("endTime").asString()));
                }
            }
            if ("CANCEL".equals(type) && (source.type().equals("listMyReservations") || source.type().equals("getMyReservation"))) {
                var rows = source.type().equals("getMyReservation") ? java.util.List.of(data) : data.path("items");
                for (var row : rows) if (row.path("id").asString().equals(targetId.toString()))
                    return new AiActionSelection(type, UUID.fromString(row.path("seatId").asString()), targetId,
                            LocalDate.parse(row.path("date").asString()), LocalTime.parse(row.path("startTime").asString()),
                            LocalTime.parse(row.path("endTime").asString()));
            }
        } catch (RuntimeException invalid) { /* uniformly reject untrusted or incomplete references */ }
        throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("aiActionSelection.message"));
    }
}
