package com.libseat.persistence.model;

import com.baomidou.mybatisplus.annotation.*;
import com.libseat.entity.*;
import com.libseat.persistence.*;
import java.time.*;
import java.util.*;
import lombok.*;

@TableName(value="users", autoResultMap=true)
@Getter @Setter @NoArgsConstructor
public class UserRow {
    @TableId(value="user_id", type=IdType.INPUT) private UUID id = UUID.randomUUID();
    private String userNo;
    private String realName;
    private String passwordHash;
    private String email;
    private String pendingEmail;
    private String phone;
    private String department;
    private String preferredLocale;
    private UserRole role = UserRole.STUDENT;
    private UserStatus status = UserStatus.INACTIVE;
    private Short failedLoginCount = 0;
    private OffsetDateTime lockedUntil;
    private OffsetDateTime suspendedUntil;
    private Short noShowCount = 0;
    private OffsetDateTime emailVerifiedAt;
    private OffsetDateTime lastLoginAt;
    @TableField(value="created_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime createdAt;
    @TableField(value="updated_at", insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private OffsetDateTime updatedAt;
}
