package com.libseat.dto.user;

import com.libseat.entity.UserRole;
import com.libseat.entity.UserStatus;

import java.time.OffsetDateTime;
import java.util.UUID;

public record UserProfileResponse(
        UUID id,
        String userNo,
        String realName,
        String email,
        String phone,
        String department,
        UserRole role,
        UserStatus status,
        short noShowCount,
        OffsetDateTime lastLoginAt,
        OffsetDateTime createdAt,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        String preferredLocale
) {
    public UserProfileResponse(UUID id, String userNo, String realName, String email, String phone,
            String department, UserRole role, UserStatus status, short noShowCount,
            OffsetDateTime lastLoginAt, OffsetDateTime createdAt) {
        this(id, userNo, realName, email, phone, department, role, status, noShowCount, lastLoginAt, createdAt, null);
    }
}
