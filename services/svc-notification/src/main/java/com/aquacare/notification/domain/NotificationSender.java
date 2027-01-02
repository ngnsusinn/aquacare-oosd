package com.aquacare.notification.domain;

/** Strategy interface for sending an alert through one delivery channel (SRS B.5.2). */
public interface NotificationSender {

  NotifyChannel channel();

  DeliveryResult send(NotificationRecipient recipient, AlertRecord alert);
}
