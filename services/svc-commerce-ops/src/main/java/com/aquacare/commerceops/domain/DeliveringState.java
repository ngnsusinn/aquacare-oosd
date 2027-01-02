package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * In-delivery / on-site installation state.
 */
public final class DeliveringState implements OrderState {

  public static final DeliveringState INSTANCE = new DeliveringState();

  private DeliveringState() {}

  @Override
  public OrderStatus status() {
    return OrderStatus.DELIVERING;
  }

  @Override
  public Optional<OrderState> next(OrderAction action) {
    if (action == OrderAction.MARK_INSTALLED) {
      return Optional.of(InstalledState.INSTANCE);
    }
    return Optional.empty();
  }
}
