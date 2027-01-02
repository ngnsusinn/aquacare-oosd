package com.aquacare.notification.infrastructure;

import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.DeliveryResult;
import com.aquacare.notification.domain.NotificationRecipient;
import com.aquacare.notification.domain.NotificationSender;
import com.aquacare.notification.domain.NotifyChannel;
import org.springframework.stereotype.Component;

/** Sends alerts over Telegram Bot API under contract channel {@code MESSAGING} (V-42). */
@Component
public class MessagingSender implements NotificationSender {

  private final TelegramBotClient botClient;

  public MessagingSender(TelegramBotClient botClient) {
    this.botClient = botClient;
  }

  @Override
  public NotifyChannel channel() {
    return NotifyChannel.MESSAGING;
  }

  @Override
  public DeliveryResult send(NotificationRecipient recipient, AlertRecord alert) {
    if (recipient.telegramChatId() == null) {
      // Unlinked Telegram accounts must be skipped cleanly without failing other channels (V-42).
      return DeliveryResult.skipped(
          "TELEGRAM_NOT_LINKED", "Người dùng chưa liên kết tài khoản Telegram.");
    }
    TelegramBotClient.SendResult result =
        botClient.sendMessage(recipient.telegramChatId(), alert.message());
    if (result.ok()) {
      return DeliveryResult.sent();
    }
    return DeliveryResult.failed(result.errorCode(), result.safeErrorMessage());
  }
}
