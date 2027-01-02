package com.aquacare.commerceops.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Hardware package offered in the AquaCare storefront catalog (FR-COM-001).
 */
public record HardwarePackage(
    UUID id,
    String packageCode,
    String name,
    String description,
    List<String> specs,
    int warrantyMonths,
    BigDecimal unitPrice,
    int stockQty,
    boolean active) {

  public HardwarePackage {
    specs = specs == null ? List.of() : List.copyOf(specs);
  }
}
