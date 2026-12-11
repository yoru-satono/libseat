package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="waitlist_events", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class WaitlistEventRow {
    @TableId(value="event_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private UUID waitlistId;
    private OffsetDateTime occurredAt;
    private WaitlistStatus fromStatus;
    private WaitlistStatus toStatus;
    private WaitlistEventType eventType;
    private WaitlistTerminalReason terminalReason;
    private LocalTime offeredStartTime;
    private LocalTime offeredEndTime;
    private OffsetDateTime notificationDeadline;
    private UUID reservationId;
    private WaitlistConversionSource conversionSource;
}
