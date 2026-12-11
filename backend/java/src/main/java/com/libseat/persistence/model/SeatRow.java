package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import lombok.*;

@TableName(value="seats", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class SeatRow {
    @TableId(value="seat_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private UUID libraryId;
    private String seatNo;
    private Short floor;
    private SeatArea area;
    private Boolean hasComputer = false;
    private Boolean hasPower = false;
    private Boolean hasWindow = false;
    private SeatStatus status = SeatStatus.AVAILABLE;
    private BigDecimal posX;
    private BigDecimal posY;
    private String qrToken;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
    @TableField(value="updated_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime updatedAt;
}
