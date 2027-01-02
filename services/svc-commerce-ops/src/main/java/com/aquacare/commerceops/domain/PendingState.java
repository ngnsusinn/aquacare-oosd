package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * Initial order state awaiting admin approval; can be approved or cancelled.
 */
public final class PendingState implements OrderState {

  public static final PendingState INSTANCE = new PendingState();

  private PendingState() {}

  @Override
  public OrderStatus status() {
    return OrderStatus.PENDING;
  }

  @Override
  public Optional<OrderState> next(OrderAction action) {
    if (action == OrderAction.APPROVE) {
      return Optional.of(ApprovedState.INSTANCE);
    }
    if (action == OrderAction.CANCEL) {
      return Optional.of(CancelledState.INSTANCE);
    }
    return Optional.empty();
  }
}
