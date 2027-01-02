package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * Supported checkout payment methods (V-46, FR-COM-001).
 */
public enum PaymentMethod {
  COD,
  BANK_TRANSFER;

  public static Optional<PaymentMethod> parse(String raw) {
    if (raw == null || raw.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(PaymentMethod.valueOf(raw.trim()));
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }
  }
}
