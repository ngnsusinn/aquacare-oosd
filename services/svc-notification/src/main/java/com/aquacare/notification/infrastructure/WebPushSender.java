package com.aquacare.notification.infrastructure;

import com.aquacare.notification.application.AlertLiveHub;
import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.DeliveryResult;
import com.aquacare.notification.domain.NotificationRecipient;
import com.aquacare.notification.domain.NotificationSender;
import com.aquacare.notification.domain.NotifyChannel;
import org.springframework.stereotype.Component;

/** Delivers alerts immediately over in-app WebSocket connections ({@code WEB_PUSH}). */
@Component
public class WebPushSender implements NotificationSender {

  private final AlertLiveHub liveHub;

  public WebPushSender(AlertLiveHub liveHub) {
    this.liveHub = liveHub;
  }

  @Override
  public NotifyChannel channel() {
    return NotifyChannel.WEB_PUSH;
  }

  @Override
  public DeliveryResult send(NotificationRecipient recipient, AlertRecord alert) {
    // Alerts are persisted in notification_schema.alerts even when no tab is currently open, so
    // pushing to 0 active sessions is still considered delivered cleanly for in-app web push.
    liveHub.broadcastToUser(recipient.ownerUserId(), alert);
    return DeliveryResult.sent();
  }
}
