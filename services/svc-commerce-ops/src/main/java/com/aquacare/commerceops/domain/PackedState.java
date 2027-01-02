package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * Packed order state awaiting delivery and field installation assignment.
 */
public final class PackedState implements OrderState {

  public static final PackedState INSTANCE = new PackedState();

  private PackedState() {}

  @Override
  public OrderStatus status() {
    return OrderStatus.PACKED;
  }

  @Override
  public Optional<OrderState> next(OrderAction action) {
    if (action == OrderAction.START_DELIVERY) {
      return Optional.of(DeliveringState.INSTANCE);
    }
    return Optional.empty();
  }
}
