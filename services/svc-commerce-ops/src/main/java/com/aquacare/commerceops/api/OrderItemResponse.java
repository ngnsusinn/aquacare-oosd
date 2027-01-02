package com.aquacare.commerceops.api;

import com.aquacare.commerceops.domain.OrderItem;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * OpenAPI OrderItem response DTO (contracts/openapi.yaml v0.2.6).
 */
public record OrderItemResponse(
    UUID id,
    UUID packageId,
    String packageCode,
    String packageName,
    BigDecimal unitPrice,
    int quantity,
    BigDecimal lineTotal) {

  public static OrderItemResponse from(OrderItem item) {
    return new OrderItemResponse(
        item.id(),
        item.packageId(),
        item.packageCode(),
        item.packageName(),
        item.unitPrice(),
        item.quantity(),
        item.lineTotal());
  }
}
