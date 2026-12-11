package com.libseat.ai.analytics;

import com.libseat.common.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import java.time.*;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Fresh business-account check, without extending a business transaction across warehouse reads. */
@Service @RequiredArgsConstructor
public class AiAnalyticsAccess {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private record Account(UserRole role, UserStatus status, OffsetDateTime lockedUntil) {}
    public void requireAdmin(UUID owner) {
        if(owner==null) throw new BusinessException(ErrorCode.NOT_LOGGED_IN);
        var users=jdbc.query("select role::text,status::text,locked_until from users where user_id=?", (r,n) -> {
            return new Account(UserRole.valueOf(r.getString(1)),UserStatus.valueOf(r.getString(2)),
                    r.getTimestamp(3)==null?null:r.getTimestamp(3).toInstant().atOffset(ZoneOffset.UTC));
        },owner);
        if(users.isEmpty()) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        var error=AccountPolicy.loginError(users.getFirst().status(),users.getFirst().lockedUntil(),OffsetDateTime.now(clock));
        if(error!=null) throw new BusinessException(error);
        if(users.getFirst().role()!=UserRole.ADMIN) throw new BusinessException(ErrorCode.FORBIDDEN);
    }
}
