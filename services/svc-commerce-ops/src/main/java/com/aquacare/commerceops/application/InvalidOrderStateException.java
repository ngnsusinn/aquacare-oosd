package com.aquacare.commerceops.application;

import com.aquacare.commerceops.domain.OrderStatus;
import org.springframework.http.HttpStatus;

/**
 * Raised when an order lifecycle transition is forbidden in its current state (HTTP 409, V-46).
 */
public class InvalidOrderStateException extends CommerceException {

  public InvalidOrderStateException(OrderStatus currentStatus, String actionDescription) {
    super(
        HttpStatus.CONFLICT,
        "INVALID_ORDER_STATE",
        "Không thể "
            + actionDescription
            + " vì đơn hàng đang ở trạng thái "
            + currentStatus.name()
            + ".");
  }
}
