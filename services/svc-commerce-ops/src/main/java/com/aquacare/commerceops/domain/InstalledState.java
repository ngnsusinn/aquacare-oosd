package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * Terminal installed state (warranty active).
 */
public final class InstalledState implements OrderState {

  public static final InstalledState INSTANCE = new InstalledState();

  private InstalledState() {}

  @Override
  public OrderStatus status() {
    return OrderStatus.INSTALLED;
  }

  @Override
  public Optional<OrderState> next(OrderAction action) {
    return Optional.empty();
  }
}
