package com.aquacare.commerceops.api;

import com.aquacare.commerceops.domain.HardwarePackage;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * OpenAPI HardwarePackage response DTO (contracts/openapi.yaml v0.2.6).
 */
public record HardwarePackageResponse(
    UUID id,
    String packageCode,
    String name,
    String description,
    List<String> specs,
    int warrantyMonths,
    BigDecimal unitPrice,
    int stockQty) {

  public static HardwarePackageResponse from(HardwarePackage pkg) {
    return new HardwarePackageResponse(
        pkg.id(),
        pkg.packageCode(),
        pkg.name(),
        pkg.description(),
        pkg.specs(),
        pkg.warrantyMonths(),
        pkg.unitPrice(),
        pkg.stockQty());
  }
}
