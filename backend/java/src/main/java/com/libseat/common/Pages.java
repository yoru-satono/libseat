package com.libseat.common;
import com.libseat.exception.BusinessException;
public final class Pages {
    private Pages() {}
    public static void validate(int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw new BusinessException(ErrorCode.PARAM_INVALID, "page >= 1, 1 <= pageSize <= 100");
    }
}
