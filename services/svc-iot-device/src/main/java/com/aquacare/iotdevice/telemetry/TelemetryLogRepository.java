package com.aquacare.iotdevice.telemetry;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Bảng iot_device_schema.telemetry_logs (OOP-3). */
@Repository
public class TelemetryLogRepository {

    private final JdbcTemplate jdbc;

    public TelemetryLogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Lưu mỗi kênh thành một dòng trong một câu lệnh. Dòng trùng idempotency_key bị bỏ qua, không báo lỗi.
     *
     * @return số dòng thực sự được thêm (0 nghĩa là bản tin đã lưu trước đó)
     */
    public int insertIgnoringDuplicates(String mac, UUID pondId, TelemetryRecord record) {
        StringJoiner rows = new StringJoiner(", ");
        List<Object> args = new ArrayList<>();
        OffsetDateTime recordedAt = record.recordedAt().atOffset(ZoneOffset.UTC);
        for (Map.Entry<SensorChannel, Double> reading : record.readings().entrySet()) {
            rows.add("(?, ?, ?, ?, false, ?, ?)");
            args.addAll(List.of(mac, pondId, reading.getKey().name(), reading.getValue(),
                    record.idempotencyKey(mac, reading.getKey()), recordedAt));
        }
        String sql = "INSERT INTO iot_device_schema.telemetry_logs"
                + " (device_mac, logical_pond_id, channel_code, measured_value, is_offline_synced, idempotency_key, recorded_at)"
                + " VALUES " + rows + " ON CONFLICT (idempotency_key) DO NOTHING";
        return jdbc.update(sql, args.toArray());
    }
}
