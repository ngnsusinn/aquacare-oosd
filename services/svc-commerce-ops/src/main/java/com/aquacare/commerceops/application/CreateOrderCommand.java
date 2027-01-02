package com.aquacare.commerceops.application;

import com.aquacare.commerceops.domain.PaymentMethod;
import java.util.List;
import java.util.UUID;

/**
 * Validated command for creating a hardware package order (FR-COM-001, V-46).
 */
public record CreateOrderCommand(
    List<LineRequest> items,
    String recipientName,
    String recipientPhone,
    String shippingAddress,
    PaymentMethod paymentMethod,
    String notes) {

  public CreateOrderCommand {
    items = items == null ? List.of() : List.copyOf(items);
  }

  /**
   * Requested package and quantity line.
   */
  public record LineRequest(UUID packageId, int quantity) {}
}
