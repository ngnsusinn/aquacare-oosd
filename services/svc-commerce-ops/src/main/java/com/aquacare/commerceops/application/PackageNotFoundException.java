package com.aquacare.commerceops.application;

import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * Raised when a requested hardware package does not exist or is inactive (HTTP 404).
 */
public class PackageNotFoundException extends CommerceException {

  public PackageNotFoundException(UUID packageId) {
    super(
        HttpStatus.NOT_FOUND,
        "PACKAGE_NOT_FOUND",
        "Không tìm thấy gói thiết bị có mã " + packageId + ".");
  }
}
