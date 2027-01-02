package com.aquacare.identity.infrastructure;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Coordinates post-commit dispatch and periodic polling for {@code identity_schema.outbox_events}
 * on a single serialized worker thread per instance.
 */
@Component
public class IdentityOutboxRelay {

  private static final Logger LOGGER = LoggerFactory.getLogger(IdentityOutboxRelay.class);
  private static final int MAX_BATCHES_PER_TICK = 20;

  private final IdentityOutboxRelayProcessor processor;
  private final IdentityOutboxProperties properties;
  private final AtomicBoolean triggerQueued = new AtomicBoolean(false);
  private final ExecutorService executor =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("identity-outbox-relay").factory());

  public IdentityOutboxRelay(
      IdentityOutboxRelayProcessor processor, IdentityOutboxProperties properties) {
    this.processor = processor;
    this.properties = properties;
  }

  @Scheduled(fixedDelayString = "${aquacare.outbox.poll-delay-ms:500}")
  public void pollPending() {
    if (!properties.relayEnabled()) {
      return;
    }
    triggerAsync();
  }

  public void triggerAsync() {
    if (!properties.relayEnabled()) {
      return;
    }
    if (triggerQueued.compareAndSet(false, true)) {
      try {
        executor.execute(this::drainQueued);
      } catch (RejectedExecutionException ex) {
        triggerQueued.set(false);
        LOGGER.debug("Outbox relay executor rejected task during shutdown: {}", ex.getMessage());
      }
    }
  }

  private void drainQueued() {
    try {
      while (triggerQueued.getAndSet(false)) {
        publishAllAvailable();
      }
    } catch (RuntimeException ex) {
      LOGGER.warn("Identity outbox relay encountered an error: {}", ex.getMessage());
    }
  }

  private void publishAllAvailable() {
    for (int i = 0; i < MAX_BATCHES_PER_TICK; i++) {
      try {
        IdentityOutboxRelayProcessor.BatchResult result = processor.processBatch();
        if (!result.shouldContinue()) {
          return;
        }
      } catch (RuntimeException ex) {
        LOGGER.warn(
            "Identity outbox relay batch failed; will retry on next poll: {}", ex.getMessage());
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
