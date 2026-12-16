package com.aquacare.iotdevice.telemetry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.events.TelemetryEventPublisher;
import com.aquacare.iotdevice.live.LiveTelemetryHub;

/** Nhận một bản tin telemetry đã hợp lệ: lưu, đẩy tới client đang xem ao, rồi phát TelemetryIngested. */
@Service
public class TelemetryIngestor {

    private static final Logger log = LoggerFactory.getLogger(TelemetryIngestor.class);

    private final IotProperties properties;
    private final TelemetryLogRepository repository;
    private final LiveTelemetryHub liveHub;
    private final TelemetryEventPublisher events;

    public TelemetryIngestor(IotProperties properties, TelemetryLogRepository repository,
                             LiveTelemetryHub liveHub, TelemetryEventPublisher events) {
        this.properties = properties;
        this.repository = repository;
        this.liveHub = liveHub;
        this.events = events;
    }

    public void onTelemetry(String mac, TelemetryRecord record) {
        Optional<UUID> pond = properties.pondOf(mac);
        if (pond.isEmpty()) {
            log.warn("Bỏ telemetry seq={} từ MAC {}: MAC chưa gắn ao trong aquacare.pond-by-mac", record.seq(), mac);
            return;
        }
        UUID pondId = pond.get();
        if (record.ignoredChannels() > 0) {
            log.warn("MAC {} seq={}: bỏ {} kênh không thuộc PH, TDS, TEMP, LEVEL", mac, record.seq(), record.ignoredChannels());
        }

        int inserted = repository.insertIgnoringDuplicates(mac, pondId, record);
        if (inserted == 0) {
            log.info("Bỏ telemetry trùng: MAC {} seq={} đã được lưu", mac, record.seq());
            return;
        }

        liveHub.publish(pondId, livePayload(pondId, mac, record));
        events.telemetryIngested(pondId, mac, record);
    }

    /** Bản tin gửi xuống WebSocket /ws/v1/ponds/{pondId}/live (định dạng ghi trong README của service). */
    private static Map<String, Object> livePayload(UUID pondId, String mac, TelemetryRecord record) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "telemetry");
        payload.put("pondId", pondId);
        payload.put("deviceMac", mac);
        payload.put("seq", record.seq());
        payload.put("recordedAt", record.recordedAt());
        payload.put("readings", record.readings());
        return payload;
    }
}
