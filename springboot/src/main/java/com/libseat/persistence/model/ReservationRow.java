package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="reservations", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class ReservationRow {
    @TableId(value="reservation_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private UUID userId;
    private UUID seatId;
    private LocalDate date;
    private LocalTime startTime;
    private LocalTime endTime;
    private ReservationStatus status = ReservationStatus.ACTIVE;
    private UUID parentId;
    private OffsetDateTime checkinAt;
    private OffsetDateTime cancelledAt;
    private String cancelReason;
    private String cancelReasonType;
    private OffsetDateTime completedAt;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
    @TableField(value="updated_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime updatedAt;
}
