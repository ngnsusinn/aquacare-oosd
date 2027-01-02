package com.aquacare.commerceops.application;

import org.springframework.http.HttpStatus;

/**
 * Base business exception for svc-commerce-ops translated into OpenAPI Error payloads.
 */
public class CommerceException extends RuntimeException {

  private final HttpStatus status;
  private final String errorCode;

  public CommerceException(HttpStatus status, String errorCode, String message) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
  }

  public HttpStatus getStatus() {
    return status;
  }

  public String getErrorCode() {
    return errorCode;
  }
}
