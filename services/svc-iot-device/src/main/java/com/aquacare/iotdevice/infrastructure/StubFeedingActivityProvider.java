package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.application.FeedingActivityProvider;
import com.aquacare.iotdevice.domain.DeviceMac;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Bản giả lập {@link FeedingActivityProvider} trước khi tích hợp S5-04: cấu hình các MAC đang xả
 * thức ăn qua biến {@code OTA_MOCK_FEEDING_ACTIVE_MACS} (mặc định rỗng).
 */
@Component
public class StubFeedingActivityProvider implements FeedingActivityProvider {

  private final Set<String> feedingActiveMacs;

  public StubFeedingActivityProvider(IotProperties properties) {
    String raw = properties.ota().mockFeedingActiveMacs();
    if (raw == null || raw.isBlank()) {
      this.feedingActiveMacs = Set.of();
    } else {
      this.feedingActiveMacs =
          Arrays.stream(raw.split(","))
              .map(String::trim)
              .filter(entry -> !entry.isEmpty())
              .map(StubFeedingActivityProvider::normalizeMac)
              .collect(Collectors.toUnmodifiableSet());
    }
  }

  @Override
  public boolean isFeedingActive(String compactMac, UUID pondId) {
    return feedingActiveMacs.contains(compactMac);
  }

  private static String normalizeMac(String raw) {
    if (DeviceMac.isValidCompactFormat(raw)) {
      return raw;
    }
    return DeviceMac.parseColonFormat(raw).compact();
  }
}
