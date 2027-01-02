package com.aquacare.notification.domain;

import java.util.UUID;

/** Contact targets resolved from local projections inside {@code notification_schema}. */
public record NotificationRecipient(
    UUID ownerUserId, String fullName, String email, Long telegramChatId) {}
