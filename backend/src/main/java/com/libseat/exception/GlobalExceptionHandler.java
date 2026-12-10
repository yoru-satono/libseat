package com.libseat.exception;

import com.libseat.common.ErrorCode;
import com.libseat.common.Messages;
import com.libseat.common.Result;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;
import java.util.stream.Collectors;

// Spring Security 的 AuthenticationException(401) 和 AccessDeniedException(403)
// 在过滤器层抛出，不经过此处——由 SecurityConfig 中的
// AuthenticationEntryPoint 和 AccessDeniedHandler 统一返回 Result 格式。
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 业务异常：直接取 errorCode 和 message 返回 */
    @ExceptionHandler(BusinessException.class)
    public Result<?> handleBusiness(BusinessException e) {
        return Result.failure(e.getErrorCode(), e.getMessage(), e.getReason(), e.getDetails());
    }

    /** @Valid 注解触发的请求体校验失败，拼接所有字段错误描述 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<?> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        return Result.validation(message, e.getBindingResult().getFieldErrors().stream()
                .map(error -> fieldIssue(error.getField(), error.getCode(), error.getDefaultMessage(),
                        error.contains(ConstraintViolation.class)
                                ? error.unwrap(ConstraintViolation.class).getConstraintDescriptor().getAttributes()
                                : Map.of()))
                .toList());
    }

    /** @Validated 注解触发的方法参数（如路径变量、查询参数）校验失败 */
    @ExceptionHandler(ConstraintViolationException.class)
    public Result<?> handleConstraintViolation(ConstraintViolationException e) {
        String message = e.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage())
                .collect(Collectors.joining("; "));
        return Result.validation(message, e.getConstraintViolations().stream().map(violation -> {
            String path = violation.getPropertyPath().toString();
            var descriptor = violation.getConstraintDescriptor();
            return fieldIssue(path.substring(path.indexOf('.') + 1),
                    descriptor == null ? null : descriptor.getAnnotation().annotationType().getSimpleName(),
                    violation.getMessage(), descriptor == null ? Map.of() : descriptor.getAttributes());
        }).toList());
    }

    private Result.FieldIssue fieldIssue(String field, String constraint, String message, Map<String, Object> attributes) {
        String reason = switch (constraint == null ? "" : constraint) {
            case "NotNull", "NotBlank", "NotEmpty" -> "REQUIRED";
            case "Email", "Pattern" -> "INVALID_FORMAT";
            case "Size" -> "SIZE_OUT_OF_RANGE";
            default -> "INVALID_VALUE";
        };
        Map<String, Object> details = Map.of();
        if ("Size".equals(constraint) && attributes.containsKey("min") && attributes.containsKey("max")) {
            details = Map.of("minLength", attributes.get("min"), "maxLength", attributes.get("max"));
        }
        return new Result.FieldIssue(field, reason, message, details);
    }

    /** 请求体 JSON 格式错误或无法反序列化 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<?> handleNotReadable(HttpMessageNotReadableException e) {
        return Result.fail(ErrorCode.PARAM_FORMAT_ERROR);
    }

    /** 路径变量或请求参数类型不匹配，如传入字符串却期望 UUID */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<?> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return Result.fail(ErrorCode.PARAM_FORMAT_ERROR);
    }

    /** 请求路径不存在 */
    @ExceptionHandler(NoResourceFoundException.class)
    public Result<?> handleNoResource(NoResourceFoundException e) {
        return Result.fail(ErrorCode.RESOURCE_NOT_FOUND);
    }

    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public Result<?> handleIntegrity(org.springframework.dao.DataIntegrityViolationException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.postgresql.util.PSQLException violation
                    && violation.getServerErrorMessage()!=null
                    && "23505".equals(violation.getSQLState())
                    && "uq_user_change_requests_pending".equals(violation.getServerErrorMessage().getConstraint())) {
                return Result.failure(ErrorCode.PARAM_INVALID, Messages.text("changeRequest.pending"),
                        "CHANGE_REQUEST_ALREADY_PENDING", null);
            }
        }
        String message = e.getMostSpecificCause().getMessage();
        if (message != null && message.contains("seat_no")) return Result.fail(ErrorCode.SEAT_NO_DUPLICATE);
        return Result.fail(ErrorCode.PARAM_INVALID, Messages.text("globalExceptionHandler.message"));
    }
    @ExceptionHandler({java.time.DateTimeException.class, IllegalArgumentException.class, org.springframework.web.HttpRequestMethodNotSupportedException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class})
    public Result<?> handleBadRequest(Exception e) { return Result.fail(ErrorCode.PARAM_FORMAT_ERROR); }

    /** 兜底：记录完整堆栈，返回服务端错误，不向客户端泄露内部信息 */
    @ExceptionHandler(Exception.class)
    public Result<?> handleException(Exception e) {
        log.error("Unexpected error", e);
        return Result.fail(ErrorCode.INTERNAL_ERROR);
    }
}
