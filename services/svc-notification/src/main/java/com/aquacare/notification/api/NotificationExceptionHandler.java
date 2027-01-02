package com.aquacare.notification.api;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.notification.application.NotificationApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Maps service exceptions to OpenAPI {@code Error {code, message, correlationId}} responses. */
@RestControllerAdvice
public class NotificationExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(NotificationExceptionHandler.class);

  @ExceptionHandler(NotificationApiException.class)
  public ResponseEntity<ErrorResponse> handleApi(NotificationApiException ex) {
    return ResponseEntity.status(ex.httpStatus())
        .body(new ErrorResponse(ex.code(), ex.getMessage(), correlationId()));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<ErrorResponse> handleMismatch(MethodArgumentTypeMismatchException ex) {
    return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
        .body(
            new ErrorResponse(
                "VALIDATION_ERROR",
                "Tham số không đúng định dạng yêu cầu.",
                correlationId()));
  }

  @ExceptionHandler(AuthenticationException.class)
  public ResponseEntity<ErrorResponse> handleAuth(AuthenticationException ex) {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .body(
            new ErrorResponse(
                "UNAUTHORIZED", "Phiên đăng nhập thiếu hoặc không hợp lệ.", correlationId()));
  }

  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<ErrorResponse> handleDenied(AccessDeniedException ex) {
    return ResponseEntity.status(HttpStatus.FORBIDDEN)
        .body(
            new ErrorResponse(
                "FORBIDDEN",
                "Bạn không có quyền thực hiện thao tác này.",
                correlationId()));
  }

  @ExceptionHandler(RuntimeException.class)
  public ResponseEntity<ErrorResponse> handleUnexpected(RuntimeException ex) {
    LOG.error("Lỗi nội bộ tại svc-notification: {}", ex.getClass().getSimpleName());
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(
            new ErrorResponse(
                "INTERNAL_ERROR", "Hệ thống thông báo tạm thời gặp sự cố.", correlationId()));
  }

  private static String correlationId() {
    return CorrelationIdContext.current().orElse(null);
  }

  public record ErrorResponse(String code, String message, String correlationId) {}
}
