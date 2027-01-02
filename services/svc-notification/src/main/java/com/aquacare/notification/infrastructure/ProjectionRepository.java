package com.aquacare.notification.infrastructure;

import com.aquacare.notification.domain.NotifyChannel;
import com.aquacare.notification.domain.PondNotificationProjection;
import com.aquacare.notification.domain.SensorChannel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Repository for local pond/user projections inside {@code notification_schema} (V-36). */
@Repository
public class ProjectionRepository {

  private static final TypeReference<Map<String, List<String>>> CHANNELS_MAP_TYPE =
      new TypeReference<>() {};

  private final JdbcTemplate jdbc;
  private final ObjectMapper objectMapper;

  public ProjectionRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
    this.jdbc = jdbc;
    this.objectMapper = objectMapper;
  }

  public void upsertPondProfile(
      UUID pondId,
      UUID ownerUserId,
      String pondName,
      Map<SensorChannel, List<NotifyChannel>> channelsByChannel,
      boolean deleted,
      Instant sourceUpdatedAt,
      Instant now) {
    String json = encodeChannels(channelsByChannel);
    OffsetDateTime sourceUtc = toUtc(sourceUpdatedAt);
    OffsetDateTime nowUtc = toUtc(now);
    OffsetDateTime deletedAt = deleted ? sourceUtc : null;

    jdbc.update(
        "INSERT INTO notification_schema.pond_notification_projection "
            + "(pond_id, owner_user_id, pond_name, notify_channels_by_channel, is_deleted, "
            + "deleted_at, source_updated_at, updated_at) "
            + "VALUES (?, ?, ?, ?::jsonb, ?, ?, ?, ?) "
            + "ON CONFLICT (pond_id) DO UPDATE SET "
            + "owner_user_id = EXCLUDED.owner_user_id, "
            + "pond_name = EXCLUDED.pond_name, "
            + "notify_channels_by_channel = EXCLUDED.notify_channels_by_channel, "
            + "is_deleted = CASE WHEN EXCLUDED.is_deleted THEN TRUE ELSE FALSE END, "
            + "deleted_at = CASE WHEN EXCLUDED.is_deleted THEN EXCLUDED.deleted_at ELSE NULL END, "
            + "source_updated_at = EXCLUDED.source_updated_at, "
            + "updated_at = EXCLUDED.updated_at "
            + "WHERE notification_schema.pond_notification_projection.source_updated_at "
            + "<= EXCLUDED.source_updated_at "
            + "AND (NOT notification_schema.pond_notification_projection.is_deleted "
            + "OR EXCLUDED.is_deleted)",
        pondId,
        ownerUserId,
        pondName,
        json,
        deleted,
        deletedAt,
        sourceUtc,
        nowUtc);
  }

  public Optional<PondNotificationProjection> findPond(UUID pondId) {
    List<PondNotificationProjection> rows =
        jdbc.query(
            "SELECT pond_id, owner_user_id, pond_name, notify_channels_by_channel::text AS channels, "
                + "is_deleted, deleted_at, source_updated_at "
                + "FROM notification_schema.pond_notification_projection WHERE pond_id = ?",
            this::mapPond,
            pondId);
    return rows.stream().findFirst();
  }

  public void upsertUserContact(
      UUID userId, String fullName, String email, Instant sourceUpdatedAt, Instant now) {
    jdbc.update(
        "INSERT INTO notification_schema.user_contact_projection "
            + "(user_id, full_name, email, source_updated_at, updated_at) "
            + "VALUES (?, ?, ?, ?, ?) "
            + "ON CONFLICT (user_id) DO UPDATE SET "
            + "full_name = EXCLUDED.full_name, "
            + "email = EXCLUDED.email, "
            + "source_updated_at = EXCLUDED.source_updated_at, "
            + "updated_at = EXCLUDED.updated_at "
            + "WHERE notification_schema.user_contact_projection.source_updated_at "
            + "<= EXCLUDED.source_updated_at",
        userId,
        fullName,
        email,
        toUtc(sourceUpdatedAt),
        toUtc(now));
  }

  public Optional<UserContactRow> findUserContact(UUID userId) {
    List<UserContactRow> rows =
        jdbc.query(
            "SELECT user_id, full_name, email FROM notification_schema.user_contact_projection "
                + "WHERE user_id = ?",
            (rs, rowNum) ->
                new UserContactRow(
                    rs.getObject("user_id", UUID.class),
                    rs.getString("full_name"),
                    rs.getString("email")),
            userId);
    return rows.stream().findFirst();
  }

  private PondNotificationProjection mapPond(ResultSet rs, int rowNum) throws SQLException {
    return new PondNotificationProjection(
        rs.getObject("pond_id", UUID.class),
        rs.getObject("owner_user_id", UUID.class),
        rs.getString("pond_name"),
        decodeChannels(rs.getString("channels")),
        rs.getBoolean("is_deleted"),
        toInstant(rs.getObject("deleted_at", OffsetDateTime.class)),
        toInstant(rs.getObject("source_updated_at", OffsetDateTime.class)));
  }

  private String encodeChannels(Map<SensorChannel, List<NotifyChannel>> channelsByChannel) {
    Map<String, List<String>> raw = new java.util.LinkedHashMap<>();
    for (Map.Entry<SensorChannel, List<NotifyChannel>> entry : channelsByChannel.entrySet()) {
      raw.put(entry.getKey().name(), entry.getValue().stream().map(NotifyChannel::name).toList());
    }
    try {
      return objectMapper.writeValueAsString(raw);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không thể mã hóa notifyChannelsByChannel", ex);
    }
  }

  private Map<SensorChannel, List<NotifyChannel>> decodeChannels(String json) {
    try {
      Map<String, List<String>> raw = objectMapper.readValue(json, CHANNELS_MAP_TYPE);
      Map<SensorChannel, List<NotifyChannel>> result = new EnumMap<>(SensorChannel.class);
      if (raw != null) {
        for (Map.Entry<String, List<String>> entry : raw.entrySet()) {
          SensorChannel sensor = SensorChannel.valueOf(entry.getKey());
          List<NotifyChannel> list =
              entry.getValue() == null
                  ? List.of()
                  : entry.getValue().stream().map(NotifyChannel::valueOf).toList();
          result.put(sensor, list);
        }
      }
      return Map.copyOf(result);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không thể giải mã notifyChannelsByChannel", ex);
    }
  }

  private static OffsetDateTime toUtc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime ts) {
    return ts == null ? null : ts.toInstant();
  }

  public record UserContactRow(UUID userId, String fullName, String email) {}
}
