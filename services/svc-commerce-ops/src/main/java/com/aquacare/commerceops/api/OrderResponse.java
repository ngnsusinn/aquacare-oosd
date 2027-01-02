package com.aquacare.commerceops.api;

import com.aquacare.commerceops.domain.Order;
import com.aquacare.commerceops.domain.OrderStatus;
import com.aquacare.commerceops.domain.PaymentMethod;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * OpenAPI Order response DTO (contracts/openapi.yaml v0.2.6).
 */
public record OrderResponse(
    UUID id,
    String orderCode,
    UUID customerId,
    OrderStatus status,
    String recipientName,
    String recipientPhone,
    String shippingAddress,
    PaymentMethod paymentMethod,
    String notes,
    String cancelReason,
    BigDecimal totalAmount,
    List<OrderItemResponse> items,
    Instant createdAt,
    Instant updatedAt,
    Instant cancelledAt) {

  public static OrderResponse from(Order order) {
    List<OrderItemResponse> mappedItems =
        order.items().stream().map(OrderItemResponse::from).toList();
    return new OrderResponse(
        order.id(),
        order.orderCode(),
        order.customerId(),
        order.status(),
        order.recipientName(),
        order.recipientPhone(),
        order.shippingAddress(),
        order.paymentMethod(),
        order.notes(),
        order.cancelReason(),
        order.totalAmount(),
        mappedItems,
        order.createdAt(),
        order.updatedAt(),
        order.cancelledAt());
  }
}
