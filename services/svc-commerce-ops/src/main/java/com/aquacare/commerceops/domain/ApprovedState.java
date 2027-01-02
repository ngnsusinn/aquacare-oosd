package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * Approved order state awaiting warehouse barcode packing.
 */
public final class ApprovedState implements OrderState {

  public static final ApprovedState INSTANCE = new ApprovedState();

  private ApprovedState() {}

  @Override
  public OrderStatus status() {
    return OrderStatus.APPROVED;
  }

  @Override
  public Optional<OrderState> next(OrderAction action) {
    if (action == OrderAction.MARK_PACKED) {
      return Optional.of(PackedState.INSTANCE);
    }
    return Optional.empty();
  }
}
