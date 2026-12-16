package com.aquacare.iotdevice.events;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

import com.aquacare.iotdevice.telemetry.TelemetryRecord;

/** Phát TelemetryIngested (contracts/asyncapi.yaml) lên exchange aquacare.events. */
@Component
public class TelemetryEventPublisher {

    static final String EXCHANGE = "aquacare.events";
    static final String ROUTING_KEY = "device.telemetry.ingested";

    private static final Logger log = LoggerFactory.getLogger(TelemetryEventPublisher.class);

    private final RabbitTemplate rabbit;

    // Một luồng gửi riêng, giữ thứ tự sự kiện: RabbitMQ chậm hoặc sập (mỗi lần thử kết nối chờ tới 2 giây)
    // không chặn luồng nhận MQTT, nên số đo vẫn lưu và lên WebSocket đúng hạn.
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(10_000), runnable -> new Thread(runnable, "telemetry-events"));

    public TelemetryEventPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        sender.shutdown();
        sender.awaitTermination(5, TimeUnit.SECONDS);
    }

    // shortcut: phát ngay sau khi lưu, RabbitMQ lỗi thì sự kiện này mất (số đo vẫn đã lưu);
    // chuyển sang Transactional Outbox khi OOP-3 có bảng outbox_events.
    public void telemetryIngested(UUID pondId, String mac, TelemetryRecord record) {
        Map<String, Object> event = new LinkedHashMap<>();
        UUID eventId = UUID.randomUUID();
        event.put("eventId", eventId);
        event.put("eventType", "TelemetryIngested");
        event.put("occurredAt", Instant.now());
        event.put("correlationId", eventId.toString());
        event.put("pondId", pondId);
        event.put("deviceMac", mac);
        event.put("recordedAt", record.recordedAt());
        event.put("isOfflineSynced", false);
        event.put("readings", record.readings());
        try {
            sender.execute(() -> send(event, mac, record.seq()));
        } catch (RejectedExecutionException e) {
            log.error("Hàng chờ sự kiện đầy, bỏ TelemetryIngested cho MAC {} seq={}", mac, record.seq());
        }
    }

    private void send(Map<String, Object> event, String mac, long seq) {
        try {
            rabbit.convertAndSend(EXCHANGE, ROUTING_KEY, event);
        } catch (AmqpException e) {
            log.error("Không phát được TelemetryIngested cho MAC {} seq={}: {}", mac, seq, e.getMessage());
        }
    }
}
