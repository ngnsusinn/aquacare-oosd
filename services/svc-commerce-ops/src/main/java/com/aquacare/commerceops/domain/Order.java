package com.aquacare.commerceops.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Customer hardware order aggregate enforcing lifecycle transitions via {@link OrderState}
 * (SRS FR-COM-001, B.5.2).
 */
public record Order(
    UUID id,
    String orderCode,
    UUID customerId,
    OrderState state,
    String recipientName,
    String recipientPhone,
    String shippingAddress,
    PaymentMethod paymentMethod,
    String notes,
    String cancelReason,
    BigDecimal totalAmount,
    List<OrderItem> items,
    Instant createdAt,
    Instant updatedAt,
    Instant cancelledAt) {

  public Order {
    items = items == null ? List.of() : List.copyOf(items);
  }

  public OrderStatus status() {
    return state.status();
  }

  /**
   * Transitions this order to CANCELLED if allowed by its current state; returns empty if illegal.
   */
  public Optional<Order> tryCancel(String reason, Instant now) {
    return state
        .next(OrderAction.CANCEL)
        .map(
            nextState ->
                new Order(
                    id,
                    orderCode,
                    customerId,
                    nextState,
                    recipientName,
                    recipientPhone,
                    shippingAddress,
                    paymentMethod,
                    notes,
                    reason,
                    totalAmount,
                    items,
                    createdAt,
                    now,
                    now));
  }
}
