package com.aquacare.iotdevice.telemetry;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Một bản tin MqttTelemetry (contracts/asyncapi.yaml) đã kiểm tra hợp lệ.
 *
 * @param readings chỉ gồm các kênh trong {@link SensorChannel}; kênh lạ bị bỏ (xem {@link #ignoredChannels}).
 */
public record TelemetryRecord(long seq, Instant recordedAt, Map<SensorChannel, Double> readings, int ignoredChannels) {

    /**
     * Đọc và kiểm tra payload theo MqttTelemetry: {@code seq} số nguyên, {@code recordedAt} date-time có múi giờ,
     * {@code readings} là object các số hữu hạn. {@code faults} (không bắt buộc) chưa dùng ở Sprint 1.
     *
     * @throws IllegalArgumentException khi payload sai định dạng, kèm lý do
     */
    public static TelemetryRecord from(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("payload không phải JSON object");
        }
        JsonNode seq = root.get("seq");
        if (seq == null || !seq.isIntegralNumber() || !seq.canConvertToLong()) {
            throw new IllegalArgumentException("seq phải là số nguyên");
        }
        JsonNode recordedAt = root.get("recordedAt");
        if (recordedAt == null || !recordedAt.isTextual()) {
            throw new IllegalArgumentException("thiếu recordedAt");
        }
        Instant at;
        try {
            at = OffsetDateTime.parse(recordedAt.asText()).toInstant();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("recordedAt không đúng date-time: " + recordedAt.asText());
        }
        JsonNode readings = root.get("readings");
        if (readings == null || !readings.isObject()) {
            throw new IllegalArgumentException("readings phải là object");
        }
        Map<SensorChannel, Double> values = new EnumMap<>(SensorChannel.class);
        int ignored = 0;
        for (Iterator<Map.Entry<String, JsonNode>> it = readings.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> entry = it.next();
            JsonNode value = entry.getValue();
            if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
                throw new IllegalArgumentException("readings." + entry.getKey() + " phải là số hữu hạn");
            }
            SensorChannel channel;
            try {
                channel = SensorChannel.valueOf(entry.getKey());
            } catch (IllegalArgumentException e) {
                ignored++;
                continue;
            }
            values.put(channel, value.asDouble());
        }
        if (values.isEmpty()) {
            throw new IllegalArgumentException("readings không có kênh nào trong PH, TDS, TEMP, LEVEL");
        }
        return new TelemetryRecord(seq.asLong(), at, values, ignored);
    }

    /** Khóa lũy đẳng của một kênh: {mac}:{seq}:{channel_code}. */
    public String idempotencyKey(String mac, SensorChannel channel) {
        return mac + ":" + seq + ":" + channel;
    }
}
