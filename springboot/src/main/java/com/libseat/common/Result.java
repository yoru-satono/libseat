package com.libseat.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;

import java.util.List;
import java.util.Map;

@Getter
public class Result<T> {

    private final String code;
    private final String message;
    @JsonInclude(JsonInclude.Include.ALWAYS) // 错误时显示 "data": null，不受全局 NON_NULL 影响
    private final T data;
    private final String timestamp;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String reason;
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private final Map<String, Object> details;
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private final List<FieldIssue> fieldErrors;

    public record FieldIssue(String field, String reason, String message,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Object> details) {}


    private Result(String code, String message, T data) {
        this(code, message, data, null, null, null);
    }

    private Result(String code, String message, T data, String reason,
                   Map<String, Object> details, List<FieldIssue> fieldErrors) {
        this.reason = reason;
        this.details = details;
        this.fieldErrors = fieldErrors;
        this.code = code;
        this.message = message;
        this.data = data;
        this.timestamp = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    public static <T> Result<T> success(T data) {
        return new Result<>(ErrorCode.SUCCESS.getCode(), ErrorCode.SUCCESS.getMessage(), data);
    }

    public static Result<Void> success() {
        return new Result<>(ErrorCode.SUCCESS.getCode(), ErrorCode.SUCCESS.getMessage(), null);
    }

    public static <T> Result<T> fail(ErrorCode errorCode) {
        return new Result<>(errorCode.getCode(), errorCode.getMessage(), null);
    }

    public static Result<Void> failure(ErrorCode code, String message, String reason, Map<String, Object> details) {
        return new Result<>(code.getCode(), message, null, reason, details, null);
    }

    public static Result<Void> validation(String message, List<FieldIssue> fields) {
        return new Result<>(ErrorCode.PARAM_INVALID.getCode(), message, null, null, null, fields);
    }

    /** 用于需要覆盖默认错误描述的场景，如参数校验时携带具体字段信息 */
    public static <T> Result<T> fail(ErrorCode errorCode, String message) {
        return new Result<>(errorCode.getCode(), message, null);
    }
}
