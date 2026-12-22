package com.aquacare.iotdevice.infrastructure;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Coordinates low-latency post-commit dispatch and periodic polling for iot outbox events. */
@Component
public class DeviceOutboxRelay {

  private static final Logger LOGGER = LoggerFactory.getLogger(DeviceOutboxRelay.class);
  private static final int MAX_BATCHES_PER_TICK = 20;

  private final DeviceOutboxRelayProcessor processor;
  private final DeviceOutboxProperties properties;
  private final AtomicBoolean triggerQueued = new AtomicBoolean(false);
  private final ExecutorService executor =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("iot-outbox-relay").factory());

  public DeviceOutboxRelay(
      DeviceOutboxRelayProcessor processor, DeviceOutboxProperties properties) {
    this.processor = processor;
    this.properties = properties;
  }

  @Scheduled(fixedDelayString = "${aquacare.outbox.poll-delay-ms:500}")
  public void pollPending() {
    if (!properties.relayEnabled()) {
      return;
    }
    publishAllAvailable();
  }

  public void triggerAsync() {
    if (!properties.relayEnabled()) {
      return;
    }
    if (triggerQueued.compareAndSet(false, true)) {
      executor.execute(this::drainQueued);
    }
  }

  private void drainQueued() {
    try {
      while (triggerQueued.getAndSet(false)) {
        publishAllAvailable();
      }
    } catch (RuntimeException ex) {
      LOGGER.warn("Outbox immediate relay encountered an error: {}", ex.getMessage());
    }
  }

  private void publishAllAvailable() {
    for (int i = 0; i < MAX_BATCHES_PER_TICK; i++) {
      try {
        int claimed = processor.processBatch();
        if (claimed < properties.batchSize()) {
          return;
        }
      } catch (RuntimeException ex) {
        LOGGER.warn("Outbox relay batch failed; will retry on next poll: {}", ex.getMessage());
        return;
      }
    }
  }

  @PreDestroy
  void shutdown() {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
        executor.shutdownNow();
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      executor.shutdownNow();
    }
  }
}
