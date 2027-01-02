package com.aquacare.commerceops.application;

import org.springframework.http.HttpStatus;

/**
 * Raised when an Idempotency-Key is reused with a different request payload (HTTP 409, V-46).
 */
public class IdempotencyConflictException extends CommerceException {

  public IdempotencyConflictException() {
    super(
        HttpStatus.CONFLICT,
        "IDEMPOTENCY_KEY_REUSED",
        "Khóa Idempotency-Key đã được sử dụng cho một yêu cầu có nội dung khác.");
  }
}
