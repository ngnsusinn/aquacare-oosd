package com.aquacare.commerceops.domain;

import java.util.Optional;

/**
 * State pattern contract governing valid order lifecycle transitions (SRS B.5.2).
 */
public interface OrderState {

  OrderStatus status();

  Optional<OrderState> next(OrderAction action);
}
