package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="notifications", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class NotificationRow {
    @TableId(value="notification_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private UUID userId;
    private NotificationType type;
    private String title;
    private String content;
    private String templateId;
    @TableField(value="template_args", typeHandler=StringMapJsonbTypeHandler.class) private java.util.Map<String, String> templateArgs;
    private UUID relatedId;
    private Boolean isRead = false;
    private OffsetDateTime readAt;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
}
