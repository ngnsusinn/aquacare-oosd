package com.aquacare.commerceops.application;

import org.springframework.http.HttpStatus;

/**
 * Validation error (HTTP 422) for malformed or missing commerce request fields.
 */
public class CommerceValidationException extends CommerceException {

  public CommerceValidationException(String message) {
    super(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", message);
  }
}
