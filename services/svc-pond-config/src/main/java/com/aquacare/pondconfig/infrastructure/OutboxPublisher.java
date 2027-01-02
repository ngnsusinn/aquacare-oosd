package com.aquacare.pondconfig.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.pondconfig.application.NotifyChannelJson;
import com.aquacare.pondconfig.domain.NotifyChannel;
import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.RelayCode;
import com.aquacare.pondconfig.domain.RelaySchedule;
import com.aquacare.pondconfig.domain.SensorChannel;
import com.aquacare.pondconfig.domain.SensorChannelConfig;
import com.aquacare.pondconfig.domain.ThresholdRule;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Appends domain and audit events to pond_config_schema.outbox_events inside the active database
 * transaction (Transactional Outbox pattern, SRS 3.5.1, NFR-SEC-004, OOP-25 AsyncAPI).
 */
@Component
public class OutboxPublisher {

  public static final String AGGREGATE_TYPE_POND = "POND";
  public static final String ROUTING_MAC_BOUND = "pond.mac.bound";
  public static final String ROUTING_MAC_UNBOUND = "pond.mac.unbound";
  public static final String ROUTING_THRESHOLD_UPDATED = "pond.threshold.updated";
  public static final String ROUTING_POND_NOTIFICATION_PROFILE_UPDATED =
      "pond.notification-profile.updated";
  public static final String ROUTING_RELAY_SCHEDULE_CHANGED = "pond.relay-schedule.changed";
  public static final String ROUTING_AUDIT_SENSITIVE_ACTION = "audit.sensitive-action.performed";
  public static final String EVENT_MAC_BOUND = "MacBound";
  public static final String EVENT_MAC_UNBOUND = "MacUnbound";
  public static final String EVENT_THRESHOLD_UPDATED = "ThresholdUpdated";
  public static final String EVENT_POND_NOTIFICATION_PROFILE_UPDATED =
      "PondNotificationProfileUpdated";
  public static final String EVENT_RELAY_SCHEDULE_CHANGED = "RelayScheduleChanged";
  public static final String EVENT_SENSITIVE_ACTION = "SensitiveActionPerformed";
  public static final String AUDIT_ACTION_MAC_BOUND = "MAC_BOUND";
  public static final String AUDIT_ACTION_MAC_UNBOUND = "MAC_UNBOUND";

  private static final Comparator<SensorChannelConfig> SENSOR_CHANNEL_ORDER =
      Comparator.comparingInt(sensor -> sensor.getChannelCode().ordinal());

  private static final Logger LOGGER = LoggerFactory.getLogger(OutboxPublisher.class);

  private final OutboxEventRepository outboxEventRepository;
  private final OutboxRelay outboxRelay;
  private final ObjectMapper objectMapper;

  public OutboxPublisher(
      OutboxEventRepository outboxEventRepository,
      OutboxRelay outboxRelay,
      ObjectMapper objectMapper) {
    this.outboxEventRepository = outboxEventRepository;
    this.outboxRelay = outboxRelay;
    this.objectMapper = objectMapper;
  }

  public void appendMacBound(
      UUID pondId, String deviceMac, UUID actorUserId, String source, Instant occurredAt) {
    String correlationId = resolveCorrelationId();
    appendPondMacEvent(
        pondId, deviceMac, EVENT_MAC_BOUND, ROUTING_MAC_BOUND, correlationId, occurredAt);
    appendSensitiveActionAudit(
        pondId,
        deviceMac,
        actorUserId,
        AUDIT_ACTION_MAC_BOUND,
        source,
        correlationId,
        occurredAt);
    LOGGER.info(
        "Audit recorded: action={} actorUserId={} pondId={} deviceMac={} source={}",
        AUDIT_ACTION_MAC_BOUND,
        actorUserId,
        pondId,
        deviceMac,
        source);
    scheduleRelayAfterCommit();
  }

  public void appendMacUnbound(
      UUID pondId, String deviceMac, UUID actorUserId, String source, Instant occurredAt) {
    String correlationId = resolveCorrelationId();
    appendPondMacEvent(
        pondId, deviceMac, EVENT_MAC_UNBOUND, ROUTING_MAC_UNBOUND, correlationId, occurredAt);
    appendSensitiveActionAudit(
        pondId,
        deviceMac,
        actorUserId,
        AUDIT_ACTION_MAC_UNBOUND,
        source,
        correlationId,
        occurredAt);
    LOGGER.info(
        "Audit recorded: action={} actorUserId={} pondId={} deviceMac={} source={}",
        AUDIT_ACTION_MAC_UNBOUND,
        actorUserId,
        pondId,
        deviceMac,
        source);
    scheduleRelayAfterCommit();
  }

  private void appendPondMacEvent(
      UUID pondId,
      String deviceMac,
      String eventType,
      String routingKey,
      String correlationId,
      Instant occurredAt) {
    UUID eventId = UUID.randomUUID();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("eventId", eventId.toString());
    payload.put("eventType", eventType);
    payload.put("occurredAt", occurredAt.toString());
    payload.put("correlationId", correlationId);
    payload.put("pondId", pondId.toString());
    payload.put("deviceMac", deviceMac);

    saveOutboxRecord(
        eventId, pondId, eventType, routingKey, correlationId, serializeJson(payload), occurredAt);
  }

  private void appendSensitiveActionAudit(
      UUID pondId,
      String deviceMac,
      UUID actorUserId,
      String actionCode,
      String source,
      String correlationId,
      Instant occurredAt) {
    UUID eventId = UUID.randomUUID();
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("pondId", pondId.toString());
    detail.put("deviceMac", deviceMac);
    detail.put("source", source);
    writeAudit(pondId, actorUserId, actionCode, correlationId, occurredAt, eventId, detail);
  }

  private void writeAudit(
      UUID pondId, UUID actorUserId, String actionCode, String correlationId,
      Instant occurredAt, UUID eventId, Map<String, Object> detail) {

    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("eventId", eventId.toString());
    payload.put("eventType", EVENT_SENSITIVE_ACTION);
    payload.put("occurredAt", occurredAt.toString());
    payload.put("correlationId", correlationId);
    payload.put("actorUserId", actorUserId.toString());
    payload.put("actionCode", actionCode);
    payload.put("detail", detail);

    saveOutboxRecord(
        eventId,
        pondId,
        EVENT_SENSITIVE_ACTION,
        ROUTING_AUDIT_SENSITIVE_ACTION,
        correlationId,
        serializeJson(payload),
        occurredAt);
  }

  private void saveOutboxRecord(
      UUID eventId,
      UUID aggregateId,
      String eventType,
      String routingKey,
      String correlationId,
      String payloadJson,
      Instant occurredAt) {
    OutboxEvent record =
        new OutboxEvent(
            eventId,
            AGGREGATE_TYPE_POND,
            aggregateId,
            eventType,
            routingKey,
            correlationId,
            payloadJson,
            occurredAt);
    outboxEventRepository.save(record);
  }

  private void scheduleRelayAfterCommit() {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              outboxRelay.triggerAsync();
            }
          });
    } else {
      outboxRelay.triggerAsync();
    }
  }

  private String resolveCorrelationId() {
    return CorrelationIdContext.current().orElseGet(() -> UUID.randomUUID().toString());
  }

  private String serializeJson(Map<String, Object> payload) {
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Failed to serialize outbox event payload", ex);
    }
  }

  public void appendSensorChange(
      UUID pondId, String mac, UUID actor, SensorChannel channel, boolean enabled, Instant now) {
    String correlation = resolveCorrelationId();
    UUID id = UUID.randomUUID();
    Map<String, Object> detail = Map.of(
        "pondId", pondId.toString(), "deviceMac", mac,
        "channel", channel.name(), "samplingEnabled", enabled);
    Map<String, Object> payload = new LinkedHashMap<>(detail);
    payload.put("eventId", id.toString());
    payload.put("eventType", "SensorMaskChanged");
    payload.put("occurredAt", now.toString());
    payload.put("correlationId", correlation);
    saveOutboxRecord(id, pondId, "SensorMaskChanged", "pond.sensor-mask.changed",
        correlation, serializeJson(payload), now);
    if (!enabled) {
      writeAudit(pondId, actor, "SENSOR_DISABLED", correlation, now, UUID.randomUUID(), detail);
    }
    if (channel == SensorChannel.PH || channel == SensorChannel.TEMP) {
      Map<String, Object> audit = new LinkedHashMap<>(detail);
      audit.put("confirmedDisable", !enabled);
      writeAudit(pondId, actor, "SAFETY_PROFILE_CHANGED", correlation, now, UUID.randomUUID(), audit);
    }
    LOGGER.info(
        "Sensor mask changed: actorUserId={} pondId={} channel={} samplingEnabled={}",
        actor,
        pondId,
        channel,
        enabled);
    scheduleRelayAfterCommit();
  }

  /** Appends {@code ThresholdUpdated} matching contracts/asyncapi.yaml inside the active TX. */
  public void appendThresholdUpdated(
      UUID pondId, SensorChannel channel, ThresholdRule rule, Instant now) {
    appendThresholdSnapshot(pondId, channel, rule, now, now);
    LOGGER.info(
        "Threshold updated: pondId={} channel={} min={} max={} holdSeconds={}",
        pondId,
        channel,
        rule.getMin(),
        rule.getMax(),
        rule.getHoldSeconds());
    scheduleRelayAfterCommit();
  }

  /**
   * Appends a {@code SensorMaskChanged} snapshot without creating user audit entries; caller must
   * invoke {@link #triggerRelayAfterCommit()} once after batching snapshots.
   */
  public void appendSensorMaskSnapshot(
      UUID pondId,
      String mac,
      SensorChannel channel,
      boolean enabled,
      Instant occurredAt,
      Instant enqueueAt) {
    String correlation = resolveCorrelationId();
    UUID eventId = UUID.randomUUID();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("eventId", eventId.toString());
    payload.put("eventType", "SensorMaskChanged");
    payload.put("occurredAt", occurredAt.toString());
    payload.put("correlationId", correlation);
    payload.put("pondId", pondId.toString());
    payload.put("deviceMac", mac);
    payload.put("channel", channel.name());
    payload.put("samplingEnabled", enabled);
    saveOutboxRecord(
        eventId,
        pondId,
        "SensorMaskChanged",
        "pond.sensor-mask.changed",
        correlation,
        serializeJson(payload),
        enqueueAt);
  }

  /**
   * Appends a {@code ThresholdUpdated} snapshot using {@code occurredAt} in the payload and {@code
   * enqueueAt} for outbox scheduling; caller must invoke {@link #triggerRelayAfterCommit()} once.
   */
  public void appendThresholdSnapshot(
      UUID pondId,
      SensorChannel channel,
      ThresholdRule rule,
      Instant occurredAt,
      Instant enqueueAt) {
    String correlation = resolveCorrelationId();
    UUID eventId = UUID.randomUUID();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("eventId", eventId.toString());
    payload.put("eventType", EVENT_THRESHOLD_UPDATED);
    payload.put("occurredAt", occurredAt.toString());
    payload.put("correlationId", correlation);
    payload.put("pondId", pondId.toString());
    payload.put("channel", channel.name());
    payload.put("min", rule.getMin());
    payload.put("max", rule.getMax());
    payload.put("holdSeconds", rule.getHoldSeconds());
    saveOutboxRecord(
        eventId,
        pondId,
        EVENT_THRESHOLD_UPDATED,
        ROUTING_THRESHOLD_UPDATED,
        correlation,
        serializeJson(payload),
        enqueueAt);
  }

  /** Appends {@code PondNotificationProfileUpdated} for an active pond in the current TX. */
  public void appendPondNotificationProfileUpdated(
      Pond pond, List<SensorChannelConfig> sensors, Instant now) {
    appendPondNotificationProfileSnapshot(pond, sensors, now, now);
    LOGGER.info(
        "Notification profile updated: pondId={} ownerUserId={} deleted=false",
        pond.getId(),
        pond.getOwnerUserId());
    scheduleRelayAfterCommit();
  }

  /** Appends {@code PondNotificationProfileUpdated} marking the pond as deleted. */
  public void appendPondNotificationProfileDeleted(
      UUID pondId, UUID ownerUserId, String pondName, Instant now) {
    writePondNotificationProfile(pondId, ownerUserId, pondName, true, Map.of(), now, now);
    LOGGER.info(
        "Notification profile updated: pondId={} ownerUserId={} deleted=true",
        pondId,
        ownerUserId);
    scheduleRelayAfterCommit();
  }

  /**
   * Appends a {@code PondNotificationProfileUpdated} snapshot without scheduling the relay;
   * caller must invoke {@link #triggerRelayAfterCommit()} once after batching snapshots.
   */
  public void appendPondNotificationProfileSnapshot(
      Pond pond, List<SensorChannelConfig> sensors, Instant occurredAt, Instant enqueueAt) {
    Map<String, List<String>> channelsByCode = new LinkedHashMap<>();
    sensors.stream()
        .sorted(SENSOR_CHANNEL_ORDER)
        .forEach(
            sensor -> {
              List<String> codes =
                  NotifyChannelJson.decode(objectMapper, sensor.getNotifyChannelsJson()).stream()
                      .map(NotifyChannel::name)
                      .toList();
              channelsByCode.put(sensor.getChannelCode().name(), codes);
            });
    writePondNotificationProfile(
        pond.getId(),
        pond.getOwnerUserId(),
        pond.getPondName(),
        false,
        channelsByCode,
        occurredAt,
        enqueueAt);
  }

  private void writePondNotificationProfile(
      UUID pondId,
      UUID ownerUserId,
      String pondName,
      boolean deleted,
      Map<String, List<String>> notifyChannelsByChannel,
      Instant occurredAt,
      Instant enqueueAt) {
    String correlation = resolveCorrelationId();
    UUID eventId = UUID.randomUUID();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("eventId", eventId.toString());
    payload.put("eventType", EVENT_POND_NOTIFICATION_PROFILE_UPDATED);
    payload.put("occurredAt", occurredAt.toString());
    payload.put("correlationId", correlation);
    payload.put("pondId", pondId.toString());
    payload.put("ownerUserId", ownerUserId.toString());
    payload.put("pondName", pondName);
    payload.put("deleted", deleted);
    payload.put("notifyChannelsByChannel", notifyChannelsByChannel);
    saveOutboxRecord(
        eventId,
        pondId,
        EVENT_POND_NOTIFICATION_PROFILE_UPDATED,
        ROUTING_POND_NOTIFICATION_PROFILE_UPDATED,
        correlation,
        serializeJson(payload),
        enqueueAt);
  }

  /**
   * Appends {@code RelayScheduleChanged} matching contracts/asyncapi.yaml inside the active TX and
   * triggers outbox relay after commit (OOP-87, FR-DEV-001).
   */
  public void appendRelayScheduleChanged(
      UUID pondId,
      String deviceMac,
      RelayCode relay,
      List<RelaySchedule> schedules,
      Instant now) {
    appendRelayScheduleSnapshot(pondId, deviceMac, relay, schedules, now, now);
    LOGGER.info(
        "Relay schedule changed: pondId={} deviceMac={} relay={} count={}",
        pondId,
        deviceMac,
        relay,
        schedules == null ? 0 : schedules.size());
    scheduleRelayAfterCommit();
  }

  /**
   * Appends a {@code RelayScheduleChanged} snapshot without triggering relay immediately; caller
   * must ensure {@link #triggerRelayAfterCommit()} is invoked in the same transaction.
   */
  public void appendRelayScheduleSnapshot(
      UUID pondId,
      String deviceMac,
      RelayCode relay,
      List<RelaySchedule> schedules,
      Instant occurredAt,
      Instant enqueueAt) {
    String correlation = resolveCorrelationId();
    UUID eventId = UUID.randomUUID();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("eventId", eventId.toString());
    payload.put("eventType", EVENT_RELAY_SCHEDULE_CHANGED);
    payload.put("occurredAt", occurredAt.toString());
    payload.put("correlationId", correlation);
    payload.put("pondId", pondId.toString());
    payload.put("deviceMac", deviceMac);
    payload.put("relay", relay.name());
    payload.put("schedules", schedules == null ? List.of() : schedules);
    saveOutboxRecord(
        eventId,
        pondId,
        EVENT_RELAY_SCHEDULE_CHANGED,
        ROUTING_RELAY_SCHEDULE_CHANGED,
        correlation,
        serializeJson(payload),
        enqueueAt);
  }

  public void triggerRelayAfterCommit() {
    scheduleRelayAfterCommit();
  }
}
