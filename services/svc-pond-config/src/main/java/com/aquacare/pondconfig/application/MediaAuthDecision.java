package com.aquacare.pondconfig.application;

import org.springframework.http.HttpStatus;

/**
 * Authorization outcome returned to MediaMTX external HTTP authentication webhook (OOP-82).
 */
public enum MediaAuthDecision {
  ALLOWED(HttpStatus.OK),
  UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
  FORBIDDEN(HttpStatus.FORBIDDEN);

  private final HttpStatus status;

  MediaAuthDecision(HttpStatus status) {
    this.status = status;
  }

  public HttpStatus httpStatus() {
    return status;
  }
}
