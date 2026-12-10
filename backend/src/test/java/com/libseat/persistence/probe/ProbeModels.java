package com.libseat.persistence.probe;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

public final class ProbeModels {
    private ProbeModels() {}
    @TableName("users") @Getter @Setter @NoArgsConstructor
    public static class UserRow {
        @TableId(value="user_id", type=IdType.INPUT) private UUID id;
        private String userNo, realName, passwordHash, email, pendingEmail;
        private UserRole role;
        private UserStatus status;
        private OffsetDateTime lockedUntil;
        @TableField(insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
        @TableField(insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime updatedAt;
    }
    @TableName(value="notifications", autoResultMap=true) @Getter @Setter @NoArgsConstructor
    public static class NotificationRow {
        @TableId(value="notification_id",type=IdType.INPUT) private UUID id;
        private UUID userId;
        private NotificationType type;
        private String title, content;
        @TableField(typeHandler=StringMapJsonbTypeHandler.class) private Map<String,String> templateArgs;
    }
    @TableName(value="audit_logs", autoResultMap=true) @Getter @Setter @NoArgsConstructor
    public static class AuditLogRow {
        @TableId(value="log_id",type=IdType.AUTO) private Long id;
        private UUID adminId;
        private String actionType, targetType, targetId;
        @TableField(typeHandler=ObjectMapJsonbTypeHandler.class) private Map<String,Object> detail;
        @TableField(insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
    }
    @TableName("waitlist_events") @Getter @Setter @NoArgsConstructor
    public static class WaitlistEventRow {
        @TableId(value="event_id",type=IdType.INPUT) private UUID id;
        private UUID waitlistId;
        private OffsetDateTime occurredAt;
        private WaitlistStatus fromStatus, toStatus;
        private WaitlistEvent.Type eventType;
    }
}
