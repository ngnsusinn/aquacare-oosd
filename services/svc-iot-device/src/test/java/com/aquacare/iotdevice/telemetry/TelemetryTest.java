package com.aquacare.iotdevice.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.events.TelemetryEventPublisher;
import com.aquacare.iotdevice.live.LiveTelemetryHub;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TelemetryTest {
  private final ObjectMapper json = new ObjectMapper();
  private final String mac = "A1B2C3D4E5F6";
  private final UUID pond = UUID.randomUUID();

  private TelemetryRecord parse(String faults) throws Exception {
    return TelemetryRecord.from(
        json.readTree(
            """
            {"seq":7,"recordedAt":"2026-01-01T07:00:00+07:00","readings":{"TEMP":25},"faults":%s}
            """
                .formatted(faults)));
  }

  @Test
  void rejectsMalformedFaults() {
    assertThrows(IllegalArgumentException.class, () -> parse("[]"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            parse(
                """
                {"PH":true}
                """));
  }

  @Test
  void publishesOnceForMappedDeviceAndPreservesSensorFaults() throws Exception {
    var record =
        parse(
            """
            {"PH":"DISCONNECTED"}
            """);
    assertEquals(mac + ":7:TEMP", record.idempotencyKey(mac, SensorChannel.TEMP));
    var repo = mock(TelemetryLogRepository.class);
    var live = mock(LiveTelemetryHub.class);
    var events = mock(TelemetryEventPublisher.class);
    var service =
        new TelemetryIngestor(new IotProperties(null, null, Map.of(mac, pond)), repo, live, events);
    var at = record.recordedAt().atOffset(ZoneOffset.UTC);
    var row =
        new TelemetryLog(
            1, mac, pond, SensorChannel.TEMP, 25, false, mac + ":7:TEMP", at, at);
    var retry =
        new TelemetryRecord(
            7, record.recordedAt(), Map.of(SensorChannel.PH, 8.0, SensorChannel.TEMP, 25.0),
            0, record.faults());
    when(repo.insertIgnoringDuplicates(mac, pond, retry))
        .thenReturn(List.of(row))
        .thenReturn(List.of());
    service.onTelemetry("000000000000", record);
    service.onTelemetry(mac, retry);
    service.onTelemetry(mac, retry);
    verify(live)
        .publish(
            pond,
            Map.of(
                "type",
                "telemetry",
                "pondId",
                pond,
                "deviceMac",
                mac,
                "seq",
                7L,
                "recordedAt",
                record.recordedAt(),
                "readings",
                Map.of(SensorChannel.TEMP, 25.0),
                "faults",
                Map.of("PH", "DISCONNECTED")));
    verify(events).telemetryIngested(pond, mac, record);
    verifyNoMoreInteractions(live, events);
  }
}
