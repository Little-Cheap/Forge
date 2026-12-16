package com.forge.api.web;

import com.forge.api.auth.AuthAuditService;
import com.forge.common.error.ApiFieldError;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.error.ForgeProblems;
import com.forge.common.tenant.TenantContext;
import com.forge.common.tenant.TenantContextHolder;
import com.forge.common.web.RequestContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** 控制面统一错误处理：RFC 9457 + 稳定 code + traceId，不返回堆栈与内部地址。 */
@RestControllerAdvice
public class ForgeMvcExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ForgeMvcExceptionHandler.class);

    private final AuthAuditService authAuditService;

    public ForgeMvcExceptionHandler(AuthAuditService authAuditService) {
        this.authAuditService = authAuditService;
    }

    @ExceptionHandler(ForgeException.class)
    public ResponseEntity<ProblemDetail> handleForge(ForgeException ex, HttpServletRequest request) {
        log.warn("请求失败 code={} path={} message={}", ex.getCode(), request.getRequestURI(), ex.getMessage());
        if (ex.getStatus() == HttpStatus.FORBIDDEN) {
            TenantContext context = TenantContextHolder.current();
            if (context != null) {
                authAuditService.denied(context, request.getRequestURI(), ex.getCode());
            }
        }
        return ResponseEntity.status(ex.getStatus())
                .body(ForgeProblems.of(ex, request.getRequestURI(), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException ex,
                                                          HttpServletRequest request) {
        List<ApiFieldError> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(this::toFieldError)
                .toList();
        ForgeException forgeException = new ForgeException(ErrorCodes.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                "请求参数校验失败", errors);
        return ResponseEntity.badRequest()
                .body(ForgeProblems.of(forgeException, request.getRequestURI(), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadable(HttpServletRequest request) {
        ForgeException forgeException = ForgeException.badRequest(ErrorCodes.VALIDATION_FAILED,
                "请求体不是合法 JSON 或字段类型不匹配");
        return ResponseEntity.badRequest()
                .body(ForgeProblems.of(forgeException, request.getRequestURI(), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFound(HttpServletRequest request) {
        ForgeException forgeException = ForgeException.notFound(ErrorCodes.NOT_FOUND, "接口不存在");
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ForgeProblems.of(forgeException, request.getRequestURI(), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("未处理异常 path={}", request.getRequestURI(), ex);
        ForgeException forgeException = new ForgeException(ErrorCodes.INTERNAL_ERROR,
                HttpStatus.INTERNAL_SERVER_ERROR, "服务内部错误，请稍后重试");
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ForgeProblems.of(forgeException, request.getRequestURI(), RequestContextHolder.traceId()));
    }

    private ApiFieldError toFieldError(FieldError fieldError) {
        return new ApiFieldError(fieldError.getField(), fieldError.getDefaultMessage());
    }
}
