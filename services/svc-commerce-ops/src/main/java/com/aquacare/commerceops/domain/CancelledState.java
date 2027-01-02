package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * Terminal cancelled state (stock restored).
 */
public final class CancelledState implements OrderState {

  public static final CancelledState INSTANCE = new CancelledState();

  private CancelledState() {}

  @Override
  public OrderStatus status() {
    return OrderStatus.CANCELLED;
  }

  @Override
  public Optional<OrderState> next(OrderAction action) {
    return Optional.empty();
  }
}
