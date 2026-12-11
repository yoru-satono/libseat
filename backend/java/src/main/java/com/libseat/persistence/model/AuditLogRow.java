package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="audit_logs", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class AuditLogRow {
    @TableId(value="log_id", type=IdType.AUTO) private Long id;
    private UUID adminId;
    private String actionType;
    private String targetType;
    private String targetId;
    @TableField(value="detail", typeHandler=ObjectMapJsonbTypeHandler.class) private Map<String, Object> detail;
    private String ipAddress;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
}
