package com.aquacare.iotdevice.api;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.common.web.CorrelationIdFilter;
import com.aquacare.iotdevice.application.DeviceException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Translates application and framework exceptions into safe OpenAPI Error responses. */
@RestControllerAdvice
public class DeviceExceptionHandler {

  private static final Logger LOGGER = LoggerFactory.getLogger(DeviceExceptionHandler.class);
  private static final Pattern SAFE_HEADER_PATTERN = Pattern.compile("^[\\x21-\\x7E]{1,128}$");

  @ExceptionHandler(DeviceException.class)
  public ResponseEntity<ErrorResponse> handleDeviceException(
      DeviceException ex, HttpServletRequest request) {
    return build(ex.getStatus(), ex.getCode(), ex.getMessage(), request);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ErrorResponse> handleUnreadableBody(
      HttpMessageNotReadableException ex, HttpServletRequest request) {
    return build(
        HttpStatus.BAD_REQUEST,
        "BAD_REQUEST",
        "Nội dung yêu cầu không đúng định dạng JSON.",
        request);
  }

  @ExceptionHandler({
    MissingServletRequestParameterException.class,
    MethodArgumentTypeMismatchException.class
  })
  public ResponseEntity<ErrorResponse> handleInvalidParameter(
      Exception ex, HttpServletRequest request) {
    return build(
        HttpStatus.UNPROCESSABLE_ENTITY,
        "VALIDATION_ERROR",
        "Tham số yêu cầu không hợp lệ.",
        request);
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  public ResponseEntity<ErrorResponse> handleUnsupportedMediaType(
      HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
    return build(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        "UNSUPPORTED_MEDIA_TYPE",
        "Định dạng Content-Type không được hỗ trợ.",
        request);
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<ErrorResponse> handleMethodNotAllowed(
      HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
    return build(
        HttpStatus.METHOD_NOT_ALLOWED,
        "METHOD_NOT_ALLOWED",
        "Phương thức HTTP không được hỗ trợ cho tài nguyên này.",
        request);
  }

  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<ErrorResponse> handleNotFound(
      NoResourceFoundException ex, HttpServletRequest request) {
    return build(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy tài nguyên yêu cầu.", request);
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorResponse> handleUnexpected(
      Exception ex, HttpServletRequest request) {
    LOGGER.error("Unhandled error while processing device request: {}", ex.getMessage(), ex);
    return build(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "INTERNAL_ERROR",
        "Hệ thống đang gặp sự cố tạm thời, vui lòng thử lại sau.",
        request);
  }

  private ResponseEntity<ErrorResponse> build(
      HttpStatus status, String code, String message, HttpServletRequest request) {
    String correlationId = resolveCorrelationId(request);
    return ResponseEntity.status(status).body(new ErrorResponse(code, message, correlationId));
  }

  private String resolveCorrelationId(HttpServletRequest request) {
    return CorrelationIdContext.current()
        .orElseGet(
            () -> {
              Object attr = request.getAttribute(CorrelationIdFilter.REQUEST_ATTRIBUTE_NAME);
              if (attr instanceof String value && !value.isBlank()) {
                return value;
              }
              String header = request.getHeader(CorrelationIdContext.HEADER_NAME);
              if (header != null) {
                String trimmed = header.trim();
                if (SAFE_HEADER_PATTERN.matcher(trimmed).matches()) {
                  return trimmed;
                }
              }
              return null;
            });
  }
}
