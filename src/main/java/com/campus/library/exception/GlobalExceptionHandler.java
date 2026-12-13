package com.campus.library.exception;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;
import org.springframework.beans.BeanWrapper;
import org.springframework.beans.PropertyAccessorFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.Nullable;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 全局异常处理：统一返回 error_code、message、request_id（详设 2.4 节）。
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final String REQUEST_ID_HEADER = "X-Request-Id";
    private static final int UUID_LENGTH = 36;

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> handleApiException(ApiException ex, WebRequest request) {
        return errorResponse(ex, ex.getStatus(), HttpHeaders.EMPTY, request,
                new ErrorMessage(ex.getErrorCode(), ex.getMessage()), canonicalRequestId(ex.getRequestId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        return handleExceptionInternal(ex, null, HttpHeaders.EMPTY, HttpStatus.INTERNAL_SERVER_ERROR, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, @Nullable Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request
    ) {
        return errorResponse(ex, status, headers, request, frameworkError(ex, status), null);
    }

    private ResponseEntity<Object> errorResponse(
            Exception ex, HttpStatusCode status, HttpHeaders headers, WebRequest request,
            ErrorMessage error, String requestId
    ) {
        if (requestId == null) {
            requestId = canonicalRequestId(request.getHeader(REQUEST_ID_HEADER));
        }
        if (requestId == null && ex instanceof MethodArgumentNotValidException validation) {
            requestId = validatedBodyRequestId(validation.getBindingResult().getTarget());
        }
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
        }
        if (status.is5xxServerError()) {
            logger.error("请求处理失败 request_id=%s status=%d exception=%s"
                    .formatted(requestId, status.value(), ex.getClass().getName()));
        }

        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.putAll(headers);
        responseHeaders.setContentType(MediaType.APPLICATION_JSON);
        responseHeaders.set(REQUEST_ID_HEADER, requestId);
        ApiError errorBody = new ApiError(error.code(), error.message(), requestId);
        return super.handleExceptionInternal(ex, errorBody, responseHeaders, status, request);
    }

    private static ErrorMessage frameworkError(Exception ex, HttpStatusCode status) {
        if (ex instanceof MethodArgumentNotValidException validation) {
            FieldError field = validation.getBindingResult().getFieldError();
            String message = field == null ? null : field.getDefaultMessage();
            return new ErrorMessage("INVALID_ARGUMENT", message != null ? message : "请求参数校验失败");
        }
        if (ex instanceof HttpMessageNotReadableException) {
            return new ErrorMessage("INVALID_PAYLOAD", "请求体格式不正确");
        }
        return switch (status.value()) {
            case 400 -> new ErrorMessage("INVALID_ARGUMENT", "请求参数缺失或类型不正确");
            case 401 -> new ErrorMessage("UNAUTHENTICATED", "请先登录");
            case 403 -> new ErrorMessage("FORBIDDEN", "无权执行该操作");
            case 404 -> new ErrorMessage("NOT_FOUND", "请求的资源不存在");
            case 405 -> new ErrorMessage("METHOD_NOT_ALLOWED", "该接口不支持此请求方法");
            case 406 -> new ErrorMessage("NOT_ACCEPTABLE", "该接口不支持请求的响应格式");
            case 413 -> new ErrorMessage("PAYLOAD_TOO_LARGE", "请求内容超过大小限制");
            case 415 -> new ErrorMessage("UNSUPPORTED_MEDIA_TYPE", "该接口不支持此请求内容类型");
            case 500 -> new ErrorMessage("INTERNAL_ERROR", "系统处理失败，请稍后重试");
            case 503 -> new ErrorMessage("SERVICE_UNAVAILABLE", "服务暂不可用，请稍后重试");
            default -> new ErrorMessage("REQUEST_FAILED", "请求处理失败");
        };
    }

    private static String validatedBodyRequestId(Object body) {
        if (body == null) {
            return null;
        }
        BeanWrapper properties = PropertyAccessorFactory.forBeanPropertyAccess(body);
        if (properties.isReadableProperty("requestId") && properties.getPropertyValue("requestId") instanceof UUID id) {
            return id.toString();
        }
        return null;
    }

    private static String canonicalRequestId(String value) {
        if (value == null || value.length() != UUID_LENGTH) {
            return null;
        }
        try {
            String canonical = UUID.fromString(value).toString();
            return canonical.equalsIgnoreCase(value) ? canonical : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private record ErrorMessage(String code, String message) {}

    private record ApiError(
            @JsonProperty("error_code") String errorCode,
            String message,
            @JsonProperty("request_id") String requestId
    ) {
    }
}
