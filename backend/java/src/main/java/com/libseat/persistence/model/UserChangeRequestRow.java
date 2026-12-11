package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="user_change_requests", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class UserChangeRequestRow {
    @TableId(value="request_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private UUID userId;
    private String fieldName;
    private String oldValue;
    private String newValue;
    private ChangeRequestStatus status = ChangeRequestStatus.PENDING;
    @TableField("handled_by") private UUID handledById;
    private String handleNote;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
    private OffsetDateTime handledAt;
}
