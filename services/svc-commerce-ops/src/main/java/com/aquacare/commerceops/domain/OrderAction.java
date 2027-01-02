package com.aquacare.commerceops.domain;

/**
 * Lifecycle transition actions on an order (SRS B.5.2).
 */
public enum OrderAction {
  APPROVE,
  MARK_PACKED,
  START_DELIVERY,
  MARK_INSTALLED,
  CANCEL
}
