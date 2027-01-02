package com.aquacare.pondconfig.application;

/**
 * One-time result returned only when a camera is newly issued or its publish key is rotated.
 */
public record IssuedCameraResult(CameraSummary camera, String publishKey) {

  @Override
  public String toString() {
    return "IssuedCameraResult{camera=" + camera + ", publishKey=[REDACTED]}";
  }
}
