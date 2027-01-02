package com.aquacare.iotdevice.application;

import java.util.UUID;

/**
 * Nguồn kiểm tra xem mạch có đang trong xung xả thức ăn hay không (FR-DEV-003). S5-04 sẽ thay thế
 * adapter giả lập bằng trạng thái lệnh cho ăn thật.
 */
public interface FeedingActivityProvider {

  boolean isFeedingActive(String compactMac, UUID pondId);
}
