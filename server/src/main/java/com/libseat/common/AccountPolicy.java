package com.libseat.common;
import java.time.OffsetDateTime;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
public final class AccountPolicy {
    private AccountPolicy() {}
    public static ErrorCode loginError(User user, OffsetDateTime now) {
        if (user.getStatus() == UserStatus.INACTIVE) return ErrorCode.ACCOUNT_INACTIVE;
        if (user.getStatus() == UserStatus.LOCKED || user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) return ErrorCode.ACCOUNT_LOCKED;
        return null;
    }
    public static void reserve(User user, OffsetDateTime now) {
        var error = loginError(user, now);
        if (error != null) throw new BusinessException(error);
        if (user.getStatus() == UserStatus.SUSPENDED || user.getSuspendedUntil() != null && user.getSuspendedUntil().isAfter(now)) throw new BusinessException(ErrorCode.ACCOUNT_SUSPENDED);
    }
}
