package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="waitlists", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class WaitlistRow {
    @TableId(value="waitlist_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private UUID userId;
    private UUID seatId;
    private LocalDate date;
    private LocalTime startTime;
    private LocalTime endTime;
    private WaitlistStatus status = WaitlistStatus.WAITING;
    private LocalTime offeredStartTime;
    private LocalTime offeredEndTime;
    private OffsetDateTime notifiedAt;
    private OffsetDateTime expiresAt;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
}
