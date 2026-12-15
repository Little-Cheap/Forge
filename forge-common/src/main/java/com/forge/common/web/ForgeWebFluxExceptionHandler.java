package com.forge.common.web;

import com.forge.common.error.ApiFieldError;
import com.forge.common.error.ErrorCodes;
import com.forge.common.error.ForgeException;
import com.forge.common.error.ForgeProblems;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;

/**
 * WebFlux 服务的统一错误处理：RFC 9457 + 稳定 code + traceId，不返回堆栈与内部地址。
 */
@RestControllerAdvice
public class ForgeWebFluxExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ForgeWebFluxExceptionHandler.class);

    @ExceptionHandler(ForgeException.class)
    public ResponseEntity<ProblemDetail> handleForge(ForgeException ex, ServerWebExchange exchange) {
        log.warn("请求失败 code={} path={} message={}", ex.getCode(), path(exchange), ex.getMessage());
        return ResponseEntity.status(ex.getStatus())
                .body(ForgeProblems.of(ex, path(exchange), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(WebExchangeBindException.class)
    public ResponseEntity<ProblemDetail> handleValidation(WebExchangeBindException ex, ServerWebExchange exchange) {
        List<ApiFieldError> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(this::toFieldError)
                .toList();
        ForgeException forgeException = new ForgeException(ErrorCodes.VALIDATION_FAILED, HttpStatus.BAD_REQUEST,
                "请求参数校验失败", errors);
        return ResponseEntity.badRequest()
                .body(ForgeProblems.of(forgeException, path(exchange), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<ProblemDetail> handleInput(ServerWebInputException ex, ServerWebExchange exchange) {
        ForgeException forgeException = ForgeException.badRequest(ErrorCodes.VALIDATION_FAILED,
                "请求体不是合法 JSON 或字段类型不匹配");
        return ResponseEntity.badRequest()
                .body(ForgeProblems.of(forgeException, path(exchange), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ProblemDetail> handleResponseStatus(ResponseStatusException ex,
                                                              ServerWebExchange exchange) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode().value());
        status = status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status;
        String code = status == HttpStatus.NOT_FOUND ? ErrorCodes.NOT_FOUND : ErrorCodes.INTERNAL_ERROR;
        ForgeException forgeException = new ForgeException(code, status,
                ex.getReason() == null ? status.getReasonPhrase() : ex.getReason());
        return ResponseEntity.status(status)
                .body(ForgeProblems.of(forgeException, path(exchange), RequestContextHolder.traceId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, ServerWebExchange exchange) {
        log.error("未处理异常 path={}", path(exchange), ex);
        ForgeException forgeException = new ForgeException(ErrorCodes.INTERNAL_ERROR,
                HttpStatus.INTERNAL_SERVER_ERROR, "服务内部错误，请稍后重试");
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ForgeProblems.of(forgeException, path(exchange), RequestContextHolder.traceId()));
    }

    private ApiFieldError toFieldError(FieldError fieldError) {
        return new ApiFieldError(fieldError.getField(), fieldError.getDefaultMessage());
    }

    private String path(ServerWebExchange exchange) {
        return exchange.getRequest().getPath().value();
    }
}
