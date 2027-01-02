package com.aquacare.pondconfig.application;

import org.springframework.http.HttpStatus;

/**
 * HTTP authorization decision returned to MediaMTX external authentication webhook.
 */
public enum MediaAuthDecision {
  OK(HttpStatus.OK),
  UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
  FORBIDDEN(HttpStatus.FORBIDDEN);

  private final HttpStatus httpStatus;

  MediaAuthDecision(HttpStatus httpStatus) {
    this.httpStatus = httpStatus;
  }

  public HttpStatus httpStatus() {
    return httpStatus;
  }
}
