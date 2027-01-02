package com.aquacare.commerceops.domain;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Line item snapshot stored on an AquaCare hardware order (FR-COM-001).
 */
public record OrderItem(
    UUID id,
    UUID packageId,
    String packageCode,
    String packageName,
    BigDecimal unitPrice,
    int quantity,
    BigDecimal lineTotal) {}
