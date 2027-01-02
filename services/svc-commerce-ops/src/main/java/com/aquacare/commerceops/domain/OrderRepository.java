package com.aquacare.commerceops.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for customer orders and order line items.
 */
public interface OrderRepository {

  long nextOrderSequence();

  void insertOrder(Order order);

  List<Order> findAll();

  List<Order> findByCustomerId(UUID customerId);

  Optional<Order> findById(UUID orderId);

  Optional<Order> findByIdForUpdate(UUID orderId);

  void updateCancellation(Order cancelledOrder);
}
