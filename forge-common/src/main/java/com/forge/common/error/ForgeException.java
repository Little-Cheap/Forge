package com.forge.common.error;

import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * 业务异常基类。所有对外错误都必须带稳定 code，便于客户端编程处理；
 * detail 面向用户，不包含堆栈、SQL 或内部地址。
 */
public class ForgeException extends RuntimeException {

    private final String code;
    private final HttpStatus status;
    private final List<ApiFieldError> errors;

    public ForgeException(String code, HttpStatus status, String message) {
        this(code, status, message, List.of(), null);
    }

    public ForgeException(String code, HttpStatus status, String message, List<ApiFieldError> errors) {
        this(code, status, message, errors, null);
    }

    public ForgeException(String code, HttpStatus status, String message, List<ApiFieldError> errors, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.status = status;
        this.errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public String getCode() {
        return code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public List<ApiFieldError> getErrors() {
        return errors;
    }

    public static ForgeException badRequest(String code, String message) {
        return new ForgeException(code, HttpStatus.BAD_REQUEST, message);
    }

    public static ForgeException notFound(String code, String message) {
        return new ForgeException(code, HttpStatus.NOT_FOUND, message);
    }

    public static ForgeException unauthorized(String message) {
        return new ForgeException(ErrorCodes.UNAUTHORIZED, HttpStatus.UNAUTHORIZED, message);
    }

    public static ForgeException forbidden(String message) {
        return new ForgeException(ErrorCodes.FORBIDDEN, HttpStatus.FORBIDDEN, message);
    }

    /** P0 未实现的能力统一返回 501，避免客户端把占位接口当作可用功能。 */
    public static ForgeException notImplemented(String message) {
        return new ForgeException(ErrorCodes.NOT_IMPLEMENTED, HttpStatus.NOT_IMPLEMENTED, message);
    }

    /** 应用构建与部署在 P0 只冻结契约（见 07 文档）。 */
    public static ForgeException featureNotEnabled(String message) {
        return new ForgeException(ErrorCodes.FEATURE_NOT_ENABLED, HttpStatus.NOT_IMPLEMENTED, message);
    }

    public static ForgeException internal(String code, String message, Throwable cause) {
        return new ForgeException(code, HttpStatus.INTERNAL_SERVER_ERROR, message, List.of(), cause);
    }
}
