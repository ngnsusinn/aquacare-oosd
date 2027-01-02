package com.aquacare.commerceops.application;

import org.springframework.http.HttpStatus;

/**
 * Raised when an order cannot be fulfilled because stock is insufficient (HTTP 409, no backorder).
 */
public class InsufficientStockException extends CommerceException {

  public InsufficientStockException(String packageName, int requestedQty, int availableQty) {
    super(
        HttpStatus.CONFLICT,
        "INSUFFICIENT_STOCK",
        buildMessage(packageName, requestedQty, availableQty));
  }

  private static String buildMessage(String packageName, int requestedQty, int availableQty) {
    if (availableQty <= 0) {
      return "Gói \""
          + packageName
          + "\" hiện đã hết hàng (khả dụng: 0 bộ). Không hỗ trợ đặt trước.";
    }
    return "Gói \""
        + packageName
        + "\" không đủ tồn kho: yêu cầu "
        + requestedQty
        + " bộ, hiện chỉ còn "
        + availableQty
        + " bộ khả dụng.";
  }
}
