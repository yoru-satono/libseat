package com.libseat.common;
import java.time.OffsetDateTime;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
public final class AccountPolicy {
    private AccountPolicy() {}
    private static ErrorCode loginError(UserStatus status,OffsetDateTime locked,OffsetDateTime now) {
        if(status==UserStatus.INACTIVE)return ErrorCode.ACCOUNT_INACTIVE;
        if(status==UserStatus.LOCKED || locked!=null && locked.isAfter(now))return ErrorCode.ACCOUNT_LOCKED;
        return null;
    }
    public static ErrorCode loginError(User user,OffsetDateTime now) {return loginError(user.getStatus(),user.getLockedUntil(),now);}
    private static ErrorCode reserveError(UserStatus status,OffsetDateTime locked,OffsetDateTime suspended,OffsetDateTime now) {
        var error=loginError(status,locked,now);if(error!=null)return error;
        return status==UserStatus.SUSPENDED || suspended!=null && suspended.isAfter(now)?ErrorCode.ACCOUNT_SUSPENDED:null;
    }
    public static boolean canReserve(UserStatus status,OffsetDateTime locked,OffsetDateTime suspended,OffsetDateTime now) {return reserveError(status,locked,suspended,now)==null;}
    public static void reserve(User user,OffsetDateTime now) {
        var error=reserveError(user.getStatus(),user.getLockedUntil(),user.getSuspendedUntil(),now);
        if(error!=null)throw new BusinessException(error);
    }
    public static ErrorCode loginError(com.libseat.persistence.model.UserRow user,OffsetDateTime now) {return loginError(user.getStatus(),user.getLockedUntil(),now);}
    public static void reserve(com.libseat.persistence.model.UserRow user,OffsetDateTime now) {
        var error=reserveError(user.getStatus(),user.getLockedUntil(),user.getSuspendedUntil(),now);
        if(error!=null)throw new BusinessException(error);
    }
}
