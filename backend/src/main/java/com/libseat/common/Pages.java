package com.libseat.common;
import org.springframework.data.domain.*;
import com.libseat.exception.BusinessException;
public final class Pages {
    private Pages() {}
    public static PageRequest of(int page, int size) { return of(page, size, Sort.unsorted()); }
    public static PageRequest of(int page, int size, Sort sort) {
        validate(page, size);
        return PageRequest.of(page - 1, size, sort);
    }
    public static void validate(int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw new BusinessException(ErrorCode.PARAM_INVALID, "page >= 1, 1 <= pageSize <= 100");
    }
}
