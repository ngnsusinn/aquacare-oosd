package com.aquacare.notification.domain;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Local projection of pond ownership, name, and per-channel notification settings (V-36). */
public record PondNotificationProjection(
    UUID pondId,
    UUID ownerUserId,
    String pondName,
    Map<SensorChannel, List<NotifyChannel>> notifyChannelsByChannel,
    boolean deleted,
    Instant deletedAt,
    Instant sourceUpdatedAt) {

  public List<NotifyChannel> channelsFor(SensorChannel channel) {
    return notifyChannelsByChannel.getOrDefault(channel, List.of());
  }

  /**
   * Returns the normalized union of channels across all sensor channels for pond-level events such
   * as {@code DeviceOffline}. Empty if the user disabled all channels on all sensors.
   */
  public List<NotifyChannel> unionAllChannels() {
    Set<NotifyChannel> union = EnumSet.noneOf(NotifyChannel.class);
    notifyChannelsByChannel.values().forEach(union::addAll);
    return List.copyOf(union);
  }
}
