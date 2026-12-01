package com.libseat.exception;

import com.libseat.common.ErrorCode;
import lombok.Getter;
import java.util.Map;

@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;
    private final String reason;
    private final Map<String, Object> details;

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, errorCode.getMessage());
    }

    /** 覆盖默认错误描述，用于携带具体上下文，如"座位 3F-A-012 不可用" */
    public BusinessException(ErrorCode errorCode, String message) {
        this(errorCode, message, null, null);
    }

    public BusinessException(ErrorCode errorCode, String message, String reason, Map<String, Object> details) {
        super(message);
        this.reason = reason;
        this.details = details;
        this.errorCode = errorCode;
    }
}
