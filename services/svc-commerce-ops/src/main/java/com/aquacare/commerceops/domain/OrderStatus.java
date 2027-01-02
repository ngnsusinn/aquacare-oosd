package com.aquacare.commerceops.domain;

/**
 * Lifecycle statuses of an AquaCare hardware order (SRS B.3.3, contracts/openapi.yaml).
 */
public enum OrderStatus {
  PENDING,
  APPROVED,
  PACKED,
  DELIVERING,
  INSTALLED,
  CANCELLED;

  /**
   * Returns the State-pattern implementation corresponding to this status (SRS B.5.2).
   */
  public OrderState toState() {
    return stateFor(this);
  }

  private static OrderState stateFor(OrderStatus status) {
    return switch (status) {
      case PENDING -> PendingState.INSTANCE;
      case APPROVED -> ApprovedState.INSTANCE;
      case PACKED -> PackedState.INSTANCE;
      case DELIVERING -> DeliveringState.INSTANCE;
      case INSTALLED -> InstalledState.INSTANCE;
      case CANCELLED -> CancelledState.INSTANCE;
    };
  }
}
