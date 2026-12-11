package com.libseat.exception;

import com.libseat.common.ErrorCode;
import lombok.Getter;
import java.util.Map;

@Getter
public class BusinessException extends RuntimeException {

    private String templateId;
    private Object[] templateArgs;
    private final ErrorCode errorCode;
    private final String reason;
    private final Map<String, Object> details;

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, com.libseat.common.Messages.message("error." + errorCode.getCode()));
    }

    public BusinessException(ErrorCode code, com.libseat.common.Messages.Localized message) {
        this(code, message, null, null);
    }
    public BusinessException(ErrorCode code, com.libseat.common.Messages.Localized message, String reason, Map<String, Object> details) {
        this(code, message.render(), reason, details);
        this.templateId = message.key(); this.templateArgs = message.arguments();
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
