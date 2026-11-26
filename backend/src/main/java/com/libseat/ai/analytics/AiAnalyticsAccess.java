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
    public void requireAdmin(UUID owner) {
        if(owner==null) throw new BusinessException(ErrorCode.NOT_LOGGED_IN);
        var users=jdbc.query("select role::text,status::text,locked_until from users where user_id=?", (r,n) -> {
            var user=new User(); user.setRole(UserRole.valueOf(r.getString(1))); user.setStatus(UserStatus.valueOf(r.getString(2)));
            if(r.getTimestamp(3)!=null) user.setLockedUntil(r.getTimestamp(3).toInstant().atOffset(ZoneOffset.UTC)); return user;
        },owner);
        if(users.isEmpty()) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        var error=AccountPolicy.loginError(users.getFirst(),OffsetDateTime.now(clock));
        if(error!=null) throw new BusinessException(error);
        if(users.getFirst().getRole()!=UserRole.ADMIN) throw new BusinessException(ErrorCode.FORBIDDEN);
    }
}
