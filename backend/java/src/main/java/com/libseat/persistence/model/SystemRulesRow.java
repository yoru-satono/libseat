package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="system_rules", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class SystemRulesRow {
    @TableId(value="rule_id", type=IdType.AUTO) private Long id;
    private UUID libraryId;
    private LocalTime openTimeStart = LocalTime.of(7, 0);
    private LocalTime openTimeEnd = LocalTime.of(22, 0);
    private Short advanceDaysMax = 7;
    private Short singleMinMinutes = 30;
    private Short singleMaxHours = 4;
    private Short dailyMaxHours = 8;
    private Short checkinEarlyMinutes = 10;
    private Short checkinLateMinutes = 15;
    private Short noShowThreshold = 3;
    private Short suspendDays = 7;
    @TableField("updated_by") private UUID updatedById;
    @TableField(value="updated_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime updatedAt;
}
