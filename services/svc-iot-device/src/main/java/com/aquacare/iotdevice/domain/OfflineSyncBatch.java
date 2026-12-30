package com.aquacare.iotdevice.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Lô bản ghi gửi bù {@code MqttOfflineBatch} nhận từ topic {@code
 * aquacare/nodes/{mac}/offline-sync} (contracts/asyncapi.yaml v0.2.2, OOP-42).
 *
 * @param batchId định danh lũy đẳng của lô (1..128 ký tự)
 * @param overflowed cờ báo bộ đệm vòng trên bo đã từng ghi đè mẫu cũ
 * @param records danh sách bản ghi hợp lệ đã khử trùng nội bộ theo {@code (seq, recordedAt)}
 * @param intraBatchDuplicates số bản ghi trùng lặp ngay bên trong lô
 */
public record OfflineSyncBatch(
    String batchId,
    boolean overflowed,
    List<TelemetryRecord> records,
    int intraBatchDuplicates) {

  public static final int MAX_BATCH_ID_LENGTH = 128;
  public static final int MAX_RECORDS_PER_BATCH = 5_000;

  private record RecordKey(long seq, Instant recordedAt) {}

  public static OfflineSyncBatch from(JsonNode root) {
    if (root == null || !root.isObject()) {
      throw new IllegalArgumentException("payload offline-sync không phải JSON object");
    }
    JsonNode batchIdNode = root.get("batchId");
    if (batchIdNode == null || !batchIdNode.isTextual()) {
      throw new IllegalArgumentException("thiếu hoặc sai kiểu batchId");
    }
    String batchId = batchIdNode.asText().trim();
    if (batchId.isEmpty() || batchId.length() > MAX_BATCH_ID_LENGTH) {
      throw new IllegalArgumentException(
          "batchId phải có từ 1 đến " + MAX_BATCH_ID_LENGTH + " ký tự");
    }

    boolean overflowed = false;
    JsonNode overflowNode = root.get("overflowed");
    if (overflowNode != null && !overflowNode.isNull()) {
      if (!overflowNode.isBoolean()) {
        throw new IllegalArgumentException("overflowed phải là boolean");
      }
      overflowed = overflowNode.asBoolean();
    }

    JsonNode recordsNode = root.get("records");
    if (recordsNode == null || !recordsNode.isArray() || recordsNode.isEmpty()) {
      throw new IllegalArgumentException("records phải là mảng JSON không rỗng");
    }
    if (recordsNode.size() > MAX_RECORDS_PER_BATCH) {
      throw new IllegalArgumentException(
          "số bản ghi trong một lô không được vượt quá " + MAX_RECORDS_PER_BATCH);
    }

    List<TelemetryRecord> uniqueRecords = new ArrayList<>(recordsNode.size());
    Set<RecordKey> seen = new HashSet<>(recordsNode.size());
    int intraDuplicates = 0;
    for (int i = 0; i < recordsNode.size(); i++) {
      TelemetryRecord parsed;
      try {
        parsed = TelemetryRecord.from(recordsNode.get(i));
      } catch (IllegalArgumentException ex) {
        throw new IllegalArgumentException("records[" + i + "]: " + ex.getMessage(), ex);
      }
      RecordKey key = new RecordKey(parsed.seq(), parsed.recordedAt());
      if (seen.add(key)) {
        uniqueRecords.add(parsed);
      } else {
        intraDuplicates++;
      }
    }
    return new OfflineSyncBatch(
        batchId, overflowed, List.copyOf(uniqueRecords), intraDuplicates);
  }

  public int totalRecordCount() {
    return records.size() + intraBatchDuplicates;
  }
}
