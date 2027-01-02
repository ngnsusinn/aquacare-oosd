package com.aquacare.commerceops.application;

import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * Raised when a requested order does not exist (HTTP 404).
 */
public class OrderNotFoundException extends CommerceException {

  public OrderNotFoundException(UUID orderId) {
    super(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng " + orderId + ".");
  }
}
