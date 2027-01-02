package com.aquacare.notification.application;

import com.aquacare.notification.domain.NotificationSender;
import com.aquacare.notification.domain.NotifyChannel;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Factory mapping each {@link NotifyChannel} to its {@link NotificationSender} strategy. */
@Component
public class SenderFactory {

  private final Map<NotifyChannel, NotificationSender> senders =
      new EnumMap<>(NotifyChannel.class);

  public SenderFactory(List<NotificationSender> implementations) {
    for (NotificationSender sender : implementations) {
      if (senders.put(sender.channel(), sender) != null) {
        throw new IllegalStateException(
            "Duplicate NotificationSender registered for channel " + sender.channel());
      }
    }
  }

  public NotificationSender forChannel(NotifyChannel channel) {
    NotificationSender sender = senders.get(channel);
    if (sender == null) {
      throw new IllegalStateException("No NotificationSender registered for channel " + channel);
    }
    return sender;
  }
}
