#include <Arduino.h>
#include <ArduinoJson.h>
#include <MQTT.h>
#include <WiFi.h>
#include <WiFiClient.h>
#include <WiFiClientSecure.h>
#include <esp_mac.h>
#include <esp_timer.h>
#include <math.h>
#include <sys/time.h>
#include <time.h>

#include "broker_ca.h"
#include "config_store.h"
#include "portal_web.h"
#include "protocol_contract.h"
#include "provisioning_logic.h"
#include "relay_scheduler.h"
#include "serial_cli.h"
#include "uart_bridge.h"

using namespace aquacare;

namespace {

// Offline PSRAM ring buffer for telemetry when WiFi/MQTT is unavailable
constexpr size_t kOfflineRingCapacity = 512;
constexpr size_t kOfflineBatchSize = 5;
constexpr uint32_t kPendingCmdTimeoutMs = 2500;
constexpr uint32_t kWifiApFallbackMs = 30000;
constexpr uint32_t kBootBtnHoldMs = 3000;
constexpr uint32_t kApIdleCloseMs = 180000;  // Đóng SoftAP khi đã có WiFi và 3 phút không ai dùng trang cài đặt
constexpr uint32_t kMqttMaxBackoffMs = 30000;
constexpr int64_t kNtpValidEpoch = 1700000000LL;  // 2023-11-14 UTC

struct OfflineRecord {
  uint64_t seq;
  char recordedAt[32];
  char readingsJson[192];
};

struct PendingUartCmd {
  bool active = false;
  String commandId;
  uint32_t sentAtMs = 0;
  bool isManualRelay = false;
  uint8_t relayIdx = 0;
  bool targetOn = false;
};

struct SimChannelState {
  double ph = 7.20;
  double tds = 350.0;
  double temp = 28.0;
  double level = 80.0;
};

ConfigStore gStore;
DeviceConfig gCfg;
RelayScheduler gScheduler;
UartBridge gUart;
PortalWeb gPortal;
SerialCli gCli;

WiFiClient gPlainNet;
WiFiClientSecure gTlsNet;
MQTTClient gMqtt(4096, 4096);
// Dedicated backing buffers because MQTTClient::begin() and WiFiClientSecure::setCACert() store raw pointers
String gActiveMqttHost;
String gActiveCaPem;

String gMacCompact;
String gMacColon;
String gApSsid;

bool gNtpConfigured = false;
uint64_t gNextSeq = 1;
uint32_t gLastSeqSaveCount = 0;

OfflineRecord* gOfflineRing = nullptr;
size_t gRingHead = 0;
size_t gRingCount = 0;
bool gRingOverflowed = false;

String gSeenCmdIds[32];
size_t gSeenCmdPos = 0;
PendingUartCmd gPendingCmd;

SimChannelState gSimState;
uint8_t gRelayBitmap = 0;

// WiFi STA state & disconnect reason tracking (populated via WiFi.onEvent)
volatile uint8_t gLastWifiDisconnectReason = 0;
volatile bool gWifiDisconnectEventPending = false;
WifiErrorKind gWifiError = WifiErrorKind::None;
uint8_t gWifiAuthFailCount = 0;
uint32_t gLastWifiAttemptMs = 0;
uint32_t gWifiDisconnectedSinceMs = 0;
uint32_t gWifiConnectedSinceMs = 0;
bool gWifiWasConnected = false;

// MQTT state & error classification
uint32_t gLastMqttAttemptMs = 0;
uint32_t gMqttBackoffMs = 2000;
MqttErrorKind gMqttError = MqttErrorKind::None;
uint8_t gMqttConsecutiveFailures = 0;
String gMqttLastDetail = "idle";

uint32_t gLastHeartbeatMs = 0;
uint32_t gLastSimMs = 0;
uint32_t gLastOfflineFlushMs = 0;
uint32_t gLastScheduleEvalMs = 0;
uint32_t gSchedCmdSeq = 0;

uint32_t gTxTelemetryCount = 0;
uint32_t gTxHeartbeatCount = 0;
uint32_t gRxCommandCount = 0;

uint32_t gBootBtnDownSinceMs = 0;
bool gBootBtnHandled = false;
uint32_t gLastLedUpdateMs = 0;

// Deferred actions so HTTP responses flush cleanly before tearing down WiFi/SoftAP
bool gPendingMqttReconfig = false;
bool gPendingWifiReconnect = false;
bool gPendingPortalPassUpdate = false;
uint32_t gPendingReconfigAtMs = 0;
bool gPendingWifiReset = false;
bool gPendingReboot = false;
uint32_t gPendingActionAtMs = 0;

inline void writeStatusRgb(uint8_t r, uint8_t g, uint8_t b) {
#if defined(ESP_ARDUINO_VERSION_MAJOR) && (ESP_ARDUINO_VERSION_MAJOR >= 3)
  rgbLedWrite(PIN_STATUS_RGB_LED, r, g, b);
#else
  neopixelWrite(PIN_STATUS_RGB_LED, r, g, b);
#endif
}

void onWifiStaDisconnected(WiFiEvent_t event, WiFiEventInfo_t info) {
  (void)event;
  gLastWifiDisconnectReason = info.wifi_sta_disconnected.reason;
  gWifiDisconnectEventPending = true;
}

uint64_t uptimeSeconds() {
  return static_cast<uint64_t>(esp_timer_get_time() / 1000000ULL);
}

bool isNtpSynced() {
  return static_cast<int64_t>(time(nullptr)) >= kNtpValidEpoch;
}

String formatIsoUtcNow() {
  struct timeval tv;
  gettimeofday(&tv, nullptr);

  time_t sec = tv.tv_sec;
  uint32_t ms = static_cast<uint32_t>(tv.tv_usec / 1000);

  struct tm tmUtc;
  gmtime_r(&sec, &tmUtc);
  char buf[32];
  snprintf(buf, sizeof(buf), "%04d-%02d-%02dT%02d:%02d:%02d.%03luZ",
           tmUtc.tm_year + 1900,
           tmUtc.tm_mon + 1,
           tmUtc.tm_mday,
           tmUtc.tm_hour,
           tmUtc.tm_min,
           tmUtc.tm_sec,
           static_cast<unsigned long>(ms));
  return String(buf);
}

uint64_t allocateSeq() {
  if (isNtpSynced()) {
    uint64_t nowSec = static_cast<uint64_t>(time(nullptr));
    if (nowSec > gNextSeq) {
      gNextSeq = nowSec;
    }
  }
  uint64_t seq = gNextSeq++;
  // Persist seq cleanly to prevent duplicate idempotency keys across reboots
  gLastSeqSaveCount++;
  if (gLastSeqSaveCount >= 1) {
    gStore.saveSeq(gNextSeq);
    gLastSeqSaveCount = 0;
  }
  return seq;
}

void initMacIdentity() {
  uint8_t mac[6] = {0};
  esp_read_mac(mac, ESP_MAC_WIFI_STA);

  char compact[13];
  snprintf(compact, sizeof(compact), "%02X%02X%02X%02X%02X%02X",
           mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
  gMacCompact = compact;

  char colon[18];
  snprintf(colon, sizeof(colon), "%02X:%02X:%02X:%02X:%02X:%02X",
           mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
  gMacColon = colon;

  gApSsid = "AquaCare-Setup-" + gMacCompact.substring(8);
}

void initOfflineRing() {
  if (psramFound()) {
    gOfflineRing = static_cast<OfflineRecord*>(ps_calloc(kOfflineRingCapacity, sizeof(OfflineRecord)));
  }
  if (!gOfflineRing) {
    gOfflineRing = static_cast<OfflineRecord*>(calloc(kOfflineRingCapacity, sizeof(OfflineRecord)));
  }
}

void pushOfflineRecord(uint64_t seq, const String& recordedAt, const String& readingsJson) {
  if (!gOfflineRing) return;
  size_t writeIdx;
  if (gRingCount < kOfflineRingCapacity) {
    writeIdx = (gRingHead + gRingCount) % kOfflineRingCapacity;
    gRingCount++;
  } else {
    writeIdx = gRingHead;
    gRingHead = (gRingHead + 1) % kOfflineRingCapacity;
    gRingOverflowed = true;
  }
  gOfflineRing[writeIdx].seq = seq;
  strlcpy(gOfflineRing[writeIdx].recordedAt, recordedAt.c_str(), sizeof(gOfflineRing[writeIdx].recordedAt));
  strlcpy(gOfflineRing[writeIdx].readingsJson, readingsJson.c_str(), sizeof(gOfflineRing[writeIdx].readingsJson));
}

bool isDuplicateCommand(const String& cmdId) {
  for (size_t i = 0; i < 32; ++i) {
    if (gSeenCmdIds[i] == cmdId) return true;
  }
  return false;
}

void recordSeenCommand(const String& cmdId) {
  gSeenCmdIds[gSeenCmdPos] = cmdId;
  gSeenCmdPos = (gSeenCmdPos + 1) % 32;
}

bool publishAck(const String& commandId,
                const char* status,
                int pulsesDone = -1,
                int localMinterm = -1,
                const char* detail = nullptr) {
  JsonDocument doc;
  doc["commandId"] = commandId;
  doc["status"] = status;
  doc["relayBitmap"] = gRelayBitmap;
  doc["adcMask"] = gCfg.factory.adcMask;
  if (pulsesDone >= 0) doc["pulsesDone"] = pulsesDone;
  if (localMinterm >= 0) doc["localMinterm"] = localMinterm;
  if (detail && detail[0] != '\0') doc["detail"] = detail;

  String out;
  serializeJson(doc, out);

  if (!gMqtt.connected()) {
    Serial.printf("[MQTT] Drop ACK (offline): %s\n", out.c_str());
    return false;
  }
  bool ok = gMqtt.publish(topicAck(gMacCompact), out, false, 1);
  Serial.printf("[MQTT] ACK %s -> %s (%s)\n", commandId.c_str(), status, ok ? "ok" : "fail");
  return ok;
}

bool publishOrBufferTelemetry(uint64_t seq,
                              const String& recordedAt,
                              JsonObjectConst readings,
                              JsonObjectConst faults = JsonObjectConst()) {
  if (readings.isNull() || readings.size() == 0) {
    return false;
  }

  JsonDocument doc;
  doc["seq"] = seq;
  doc["recordedAt"] = recordedAt;
  JsonObject dstReadings = doc["readings"].to<JsonObject>();

  size_t validCount = 0;
  for (JsonPairConst kv : readings) {
    const char* key = kv.key().c_str();
    double val = kv.value().as<double>();
    if (!isfinite(val)) continue;

    if (strcmp(key, "PH") == 0 && (gCfg.factory.adcMask & MASK_PH)) {
      dstReadings["PH"] = val;
      validCount++;
    } else if (strcmp(key, "TDS") == 0 && (gCfg.factory.adcMask & MASK_TDS)) {
      dstReadings["TDS"] = val;
      validCount++;
    } else if (strcmp(key, "TEMP") == 0 && (gCfg.factory.adcMask & MASK_TEMP)) {
      dstReadings["TEMP"] = val;
      validCount++;
    } else if (strcmp(key, "LEVEL") == 0 && (gCfg.factory.adcMask & MASK_LEVEL)) {
      dstReadings["LEVEL"] = val;
      validCount++;
    }
  }

  if (validCount == 0) {
    return false;
  }

  if (!faults.isNull() && faults.size() > 0) {
    JsonObject dstFaults = doc["faults"].to<JsonObject>();
    for (JsonPairConst kv : faults) {
      if (kv.value().is<const char*>()) {
        dstFaults[kv.key()] = kv.value().as<const char*>();
      }
    }
  }

  String readingsOnly;
  serializeJson(dstReadings, readingsOnly);

  if (!gMqtt.connected()) {
    pushOfflineRecord(seq, recordedAt, readingsOnly);
    Serial.printf("[BUF] Offline telemetry buffered seq=%llu (count=%u)\n",
                  static_cast<unsigned long long>(seq),
                  static_cast<unsigned>(gRingCount));
    return false;
  }

  String payload;
  serializeJson(doc, payload);
  bool ok = gMqtt.publish(topicTelemetry(gMacCompact), payload, false, 1);
  if (ok) {
    gTxTelemetryCount++;
    Serial.printf("[MQTT] TX telemetry seq=%llu %s\n",
                  static_cast<unsigned long long>(seq),
                  readingsOnly.c_str());
  } else {
    pushOfflineRecord(seq, recordedAt, readingsOnly);
    Serial.printf("[MQTT] TX telemetry failed (err=%d), buffered seq=%llu\n",
                  static_cast<int>(gMqtt.lastError()),
                  static_cast<unsigned long long>(seq));
  }
  return ok;
}

void publishHeartbeat() {
  if (!gMqtt.connected()) return;

  JsonDocument doc;
  doc["uptimeSec"] = uptimeSeconds();
  doc["fwVersion"] = FW_VERSION;
  doc["relayBitmap"] = gRelayBitmap;
  doc["adcMask"] = gCfg.factory.adcMask;
  if (WiFi.status() == WL_CONNECTED) {
    doc["rssi"] = WiFi.RSSI();
  }

  String payload;
  serializeJson(doc, payload);
  bool ok = gMqtt.publish(topicHeartbeat(gMacCompact), payload, false, 0);
  if (ok) {
    gTxHeartbeatCount++;
    Serial.printf("[MQTT] TX heartbeat %s\n", payload.c_str());
  } else {
    Serial.printf("[MQTT] TX heartbeat failed (err=%d)\n", static_cast<int>(gMqtt.lastError()));
  }
}

void flushOfflineBatch() {
  if (!gMqtt.connected() || !gOfflineRing || gRingCount == 0) return;

  size_t take = (gRingCount < kOfflineBatchSize) ? gRingCount : kOfflineBatchSize;
  uint64_t firstSeq = gOfflineRing[gRingHead].seq;

  JsonDocument doc;
  doc["batchId"] = gMacCompact + "-" + String(static_cast<unsigned long long>(firstSeq)) + "-" + String(take);
  doc["overflowed"] = gRingOverflowed;
  JsonArray recs = doc["records"].to<JsonArray>();

  for (size_t i = 0; i < take; ++i) {
    const OfflineRecord& item = gOfflineRing[(gRingHead + i) % kOfflineRingCapacity];
    JsonObject r = recs.add<JsonObject>();
    r["seq"] = item.seq;
    r["recordedAt"] = item.recordedAt;

    JsonDocument rDoc;
    if (deserializeJson(rDoc, item.readingsJson) == DeserializationError::Ok && rDoc.is<JsonObject>()) {
      r["readings"].set(rDoc.as<JsonObjectConst>());
    }
  }

  String payload;
  serializeJson(doc, payload);
  if (gMqtt.publish(topicOfflineSync(gMacCompact), payload, false, 1)) {
    gRingHead = (gRingHead + take) % kOfflineRingCapacity;
    gRingCount -= take;
    if (gRingCount == 0) gRingOverflowed = false;
    Serial.printf("[MQTT] Flushed %u offline records (remaining=%u)\n",
                  static_cast<unsigned>(take),
                  static_cast<unsigned>(gRingCount));
  }
}

double stepSimValue(double cur, double base, double step, double low, double high, int decimals) {
  double delta = (static_cast<double>(random(-1000, 1001)) / 1000.0) * step;
  double next = cur + delta + (base - cur) * 0.1;
  if (next < low) next = low;
  if (next > high) next = high;
  double scale = pow(10.0, decimals);
  return round(next * scale) / scale;
}

void generateAndSendSimTelemetry() {
  if (!isNtpSynced()) {
    Serial.println(F("[SIM] Chưa có giờ NTP, chưa gửi số đo."));
    return;
  }
  if (gCfg.factory.adcMask == 0) {
    Serial.println(F("[SIM] All channels disabled (adcMask=0x0); skipping telemetry."));
    return;
  }

  gSimState.ph = stepSimValue(gSimState.ph, 7.20, 0.05, 0.0, 14.0, 2);
  gSimState.tds = stepSimValue(gSimState.tds, 350.0, 5.0, 0.0, 2000.0, 0);
  gSimState.temp = stepSimValue(gSimState.temp, 28.0, 0.1, 0.0, 50.0, 1);
  gSimState.level = stepSimValue(gSimState.level, 80.0, 0.5, 0.0, 100.0, 1);

  JsonDocument doc;
  JsonObject readings = doc.to<JsonObject>();
  if (gCfg.factory.adcMask & MASK_PH) readings["PH"] = gSimState.ph;
  if (gCfg.factory.adcMask & MASK_TDS) readings["TDS"] = gSimState.tds;
  if (gCfg.factory.adcMask & MASK_TEMP) readings["TEMP"] = gSimState.temp;
  if (gCfg.factory.adcMask & MASK_LEVEL) readings["LEVEL"] = gSimState.level;

  publishOrBufferTelemetry(allocateSeq(), formatIsoUtcNow(), readings);
}

void applyScheduledRelay(uint8_t relayIndex, bool on) {
  if (gCfg.factory.dataMode == DataMode::Uart) {
    JsonDocument doc;
    doc["cmd"] = "RELAY";
    doc["commandId"] = "sched-" + String(++gSchedCmdSeq) + "-" + String(millis());
    doc["relay"] = RelayScheduler::relayName(relayIndex);
    doc["on"] = on;
    String frame;
    serializeJson(doc, frame);
    gUart.sendJson(frame);
  }
}

void handleMqttCommand(String& topic, String& payload) {
  (void)topic;
  gRxCommandCount++;
  Serial.printf("[MQTT] RX command: %s\n", payload.c_str());

  JsonDocument doc;
  DeserializationError err = deserializeJson(doc, payload);
  if (err || !doc.is<JsonObject>()) {
    Serial.printf("[MQTT] Invalid command JSON: %s\n", err.c_str());
    return;
  }

  const char* cmd = doc["cmd"] | "";
  const char* commandId = doc["commandId"] | "";
  if (cmd[0] == '\0' || commandId[0] == '\0') {
    Serial.println(F("[MQTT] Command missing cmd or commandId."));
    return;
  }

  String cmdIdStr(commandId);
  if (isDuplicateCommand(cmdIdStr)) {
    publishAck(cmdIdStr, "DUPLICATE");
    return;
  }
  recordSeenCommand(cmdIdStr);

  // Validate SET_SAFETY_PARAMS invariant (FR-DEV-004) before forwarding anywhere
  if (strcmp(cmd, "SET_SAFETY_PARAMS") == 0) {
    if (!doc["allowedMintermMask"].is<uint32_t>() ||
        !isValidSafetyMintermMask(doc["allowedMintermMask"].as<uint32_t>())) {
      publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "invalid allowedMintermMask");
      return;
    }
  }

  if (strcmp(cmd, "SET_MASK") == 0) {
    if (!doc["adcMask"].is<int>()) {
      publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "missing adcMask");
      return;
    }
    int mask = doc["adcMask"].as<int>();
    if (mask < 0 || mask > 15) {
      publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "adcMask out of range 0..15");
      return;
    }
    gCfg.factory.adcMask = static_cast<uint8_t>(mask);
    gStore.saveAdcMask(gCfg.factory.adcMask);
  }

  if (strcmp(cmd, "SET_RELAY_SCHEDULE") == 0) {
    const char* relayName = doc["relay"] | "";
    uint8_t relayIdx = 0;
    if (!RelayScheduler::parseRelayIndex(relayName, relayIdx)) {
      publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "unknown relay for schedule");
      return;
    }
    if (!doc["schedules"].is<JsonArrayConst>()) {
      publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "missing schedules array");
      return;
    }
    String errDetail;
    bool ok = gScheduler.applySetScheduleJson(
        relayIdx,
        doc["schedules"].as<JsonArrayConst>(),
        static_cast<int64_t>(time(nullptr)),
        isNtpSynced(),
        gRelayBitmap,
        applyScheduledRelay,
        errDetail);
    if (!ok) {
      publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, errDetail.c_str());
      return;
    }
    publishAck(cmdIdStr, "APPLIED");
    return;
  }

  if (strcmp(cmd, "OTA") == 0) {
    const char* sha = doc["sha256"] | "";
    if (strlen(sha) != 64) {
      publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "invalid sha256");
      return;
    }
    publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "OTA pull not enabled in esp32-0.1.0");
    return;
  }

  if (gCfg.factory.dataMode == DataMode::Sim) {
    if (strcmp(cmd, "RELAY") == 0) {
      const char* relay = doc["relay"] | "";
      uint8_t relayIdx = 0;
      if (!RelayScheduler::parseRelayIndex(relay, relayIdx) || !doc["on"].is<bool>()) {
        publishAck(cmdIdStr, "REJECTED_LOCAL", -1, -1, "unknown relay");
        return;
      }
      bool on = doc["on"].as<bool>();
      if (on) gRelayBitmap |= static_cast<uint8_t>(1U << relayIdx);
      else gRelayBitmap &= static_cast<uint8_t>(~(1U << relayIdx));
      gScheduler.notifyManualRelay(
          relayIdx, on, static_cast<int64_t>(time(nullptr)), isNtpSynced());
      publishAck(cmdIdStr, "APPLIED");
      return;
    }
    if (strcmp(cmd, "FEEDER") == 0) {
      int pulseMs = doc["pulseMs"] | 0;
      int count = doc["count"] | 0;
      if (pulseMs <= 0 || count <= 0) {
        publishAck(cmdIdStr, "REJECTED_LOCAL", 0, -1, "invalid pulseMs/count");
        return;
      }
      publishAck(cmdIdStr, "APPLIED", count, 31, "simulated");
      return;
    }
    publishAck(cmdIdStr, "APPLIED");
    return;
  }

  // UART mode: forward command JSON with CRC-16 to STM32F411CEU6 on GPIO17/18
  gUart.sendJson(payload);
  gPendingCmd.active = true;
  gPendingCmd.commandId = cmdIdStr;
  gPendingCmd.sentAtMs = millis();
  gPendingCmd.isManualRelay = false;
  if (strcmp(cmd, "RELAY") == 0) {
    uint8_t relayIdx = 0;
    if (RelayScheduler::parseRelayIndex(doc["relay"] | "", relayIdx) && doc["on"].is<bool>()) {
      gPendingCmd.isManualRelay = true;
      gPendingCmd.relayIdx = relayIdx;
      gPendingCmd.targetOn = doc["on"].as<bool>();
    }
  }
}

void handleUartFrameFromStm32(const String& jsonPayload) {
  Serial.printf("[UART1] RX STM32: %s\n", jsonPayload.c_str());

  JsonDocument doc;
  DeserializationError err = deserializeJson(doc, jsonPayload);
  if (err || !doc.is<JsonObject>()) {
    Serial.printf("[UART1] Invalid JSON from STM32: %s\n", err.c_str());
    return;
  }

  // Case 1: ACK frame from STM32
  if (doc["commandId"].is<const char*>() && doc["status"].is<const char*>()) {
    String cmdId = doc["commandId"].as<const char*>();
    const char* status = doc["status"].as<const char*>();
    int pulses = doc["pulsesDone"].is<int>() ? doc["pulsesDone"].as<int>() : -1;
    int minterm = doc["localMinterm"].is<int>() ? doc["localMinterm"].as<int>() : -1;
    const char* detail = doc["detail"].is<const char*>() ? doc["detail"].as<const char*>() : nullptr;

    if (cmdId.startsWith("sched-")) {
      Serial.printf("[SCHED] STM32 ACK %s -> %s\n", cmdId.c_str(), status);
      return;
    }

    if (gPendingCmd.active && gPendingCmd.commandId == cmdId) {
      if (gPendingCmd.isManualRelay &&
          (strcmp(status, "APPLIED") == 0 || strcmp(status, "DUPLICATE") == 0)) {
        if (gPendingCmd.targetOn) gRelayBitmap |= static_cast<uint8_t>(1U << gPendingCmd.relayIdx);
        else gRelayBitmap &= static_cast<uint8_t>(~(1U << gPendingCmd.relayIdx));
        gScheduler.notifyManualRelay(
            gPendingCmd.relayIdx,
            gPendingCmd.targetOn,
            static_cast<int64_t>(time(nullptr)),
            isNtpSynced());
      }
      gPendingCmd.active = false;
      gPendingCmd.isManualRelay = false;
    }
    publishAck(cmdId, status, pulses, minterm, detail);
    return;
  }

  // Case 2: Telemetry frame from STM32
  if (doc["readings"].is<JsonObject>()) {
    if (!isNtpSynced() && !doc["recordedAt"].is<const char*>()) {
      Serial.println(F("[UART1] Chưa có giờ NTP, bỏ số đo không có recordedAt."));
      return;
    }
    uint64_t seq = doc["seq"].is<uint64_t>() ? doc["seq"].as<uint64_t>() : allocateSeq();
    String recAt = doc["recordedAt"].is<const char*>()
                       ? String(doc["recordedAt"].as<const char*>())
                       : formatIsoUtcNow();
    JsonObjectConst faults = doc["faults"].is<JsonObject>()
                                 ? doc["faults"].as<JsonObjectConst>()
                                 : JsonObjectConst();
    publishOrBufferTelemetry(seq, recAt, doc["readings"].as<JsonObjectConst>(), faults);
  }
}

void resetMqttErrorState() {
  gMqttConsecutiveFailures = 0;
  gMqttBackoffMs = 2000;
  gLastMqttAttemptMs = 0;
  gMqttError = gCfg.factory.provisioned ? MqttErrorKind::None : MqttErrorKind::Unprovisioned;
  gMqttLastDetail = gCfg.factory.provisioned ? "idle" : "chưa cài đặt xuất xưởng";
}

void configureMqttClient() {
  gMqtt.disconnect();
  resetMqttErrorState();

  gActiveMqttHost = gCfg.factory.mqttHost;
  gActiveCaPem = gCfg.factory.caCertPem;

  if (gCfg.factory.tlsMode == TlsMode::Off) {
    gMqtt.begin(gActiveMqttHost.c_str(), gCfg.factory.mqttPort, gPlainNet);
  } else {
    gTlsNet.stop();
    gTlsNet.setHandshakeTimeout(8);
    if (gCfg.factory.tlsMode == TlsMode::Insecure) {
      Serial.println(F("[MQTT] CẢNH BÁO: TLS=insecure, bo không kiểm chứng chỉ của broker."));
      gTlsNet.setInsecure();
    } else {
      // Mặc định VerifyCA: dùng CA tùy chỉnh trong NVS nếu có, ngược lại dùng ISRG Root X1 nhúng
      const char* caPem =
          gActiveCaPem.isEmpty() ? kBrokerRootCaPem : gActiveCaPem.c_str();
      gTlsNet.setCACert(caPem);
    }
    gMqtt.begin(gActiveMqttHost.c_str(), gCfg.factory.mqttPort, gTlsNet);
  }

  gMqtt.setOptions(60, true, 5000);
  gMqtt.onMessage(handleMqttCommand);
}

void startWifiStation() {
  if (gCfg.wifi.ssid.isEmpty()) {
    gPortal.startAp();
    return;
  }

  gWifiError = WifiErrorKind::None;
  gWifiAuthFailCount = 0;
  gWifiDisconnectEventPending = false;

  wifi_mode_t targetMode = gPortal.isApActive() ? WIFI_AP_STA : WIFI_STA;
  WiFi.mode(targetMode);
  WiFi.setAutoReconnect(true);
  WiFi.begin(gCfg.wifi.ssid.c_str(), gCfg.wifi.pass.c_str());
  gLastWifiAttemptMs = millis();
  gWifiDisconnectedSinceMs = millis();
  Serial.printf("[WIFI] Connecting to SSID='%s'...\n", gCfg.wifi.ssid.c_str());
}

void pollWifi() {
  // Xử lý sự kiện ngắt WiFi từ WiFi task một cách an toàn trên luồng chính
  if (gWifiDisconnectEventPending) {
    gWifiDisconnectEventPending = false;
    uint8_t reason = gLastWifiDisconnectReason;
    if (!gCfg.wifi.ssid.isEmpty()) {
      WifiErrorKind kind = classifyWifiDisconnectReason(reason);
      if (kind != WifiErrorKind::None) {
        gWifiError = kind;
      }
      Serial.printf("[WIFI] STA disconnected (reason=%u)\n", static_cast<unsigned>(reason));
      if (kind == WifiErrorKind::AuthFailed) {
        if (gWifiAuthFailCount < 255) gWifiAuthFailCount++;
        if (gWifiAuthFailCount >= 2 && !gPortal.isApActive()) {
          Serial.println(F("[WIFI] Auth failed twice -> opening SoftAP immediately."));
          gPortal.startAp();
        }
      }
    }
  }

  bool connected = (WiFi.status() == WL_CONNECTED);
  if (connected && !gWifiWasConnected) {
    gWifiWasConnected = true;
    gWifiConnectedSinceMs = millis();
    gWifiError = WifiErrorKind::None;
    gWifiAuthFailCount = 0;
    String ipStr = WiFi.localIP().toString();
    Serial.printf("[WIFI] Connected! IP=%s RSSI=%d dBm\n",
                  ipStr.c_str(),
                  WiFi.RSSI());
    gPortal.ensureServerStarted();
    Serial.printf("[PORTAL] Web UI ready on LAN: http://%s/\n", ipStr.c_str());
    if (!gNtpConfigured) {
      configTime(0, 0, "pool.ntp.org", "time.google.com", "time.cloudflare.com");
      gNtpConfigured = true;
    }
    gMqttBackoffMs = 2000;
    gLastMqttAttemptMs = 0;
  } else if (!connected && gWifiWasConnected) {
    gWifiWasConnected = false;
    gWifiDisconnectedSinceMs = millis();
    Serial.println(F("[WIFI] Disconnected."));
  }

  if (connected && gPortal.isApActive()) {
    uint32_t now = millis();
    if (now - gWifiConnectedSinceMs >= kApIdleCloseMs && now - gPortal.lastActivityMs() >= kApIdleCloseMs) {
      Serial.println(F("[WIFI] Đã có WiFi, đóng SoftAP."));
      gPortal.stopAp();
    }
  }

  if (!connected && !gCfg.wifi.ssid.isEmpty()) {
    uint32_t now = millis();
    bool pauseStaForPortal = gPortal.isApActive() &&
                             (gWifiError == WifiErrorKind::AuthFailed ||
                              (now - gPortal.lastActivityMs() < 30000));
    if (!pauseStaForPortal && (now - gLastWifiAttemptMs >= 15000)) {
      gLastWifiAttemptMs = now;
      WiFi.reconnect();
    }
    // Safety net: open SoftAP fallback if STA cannot connect for 30s so customer is never locked out
    if (!gPortal.isApActive() && (now - gWifiDisconnectedSinceMs >= kWifiApFallbackMs)) {
      Serial.println(F("[WIFI] STA timeout 30s -> opening SoftAP setup fallback."));
      gPortal.startAp();
    }
  }
}

void pollMqtt() {
  if (gPendingMqttReconfig || gPendingWifiReconnect) {
    return;
  }

  if (!gCfg.factory.provisioned || gActiveMqttHost.isEmpty()) {
    gMqttError = MqttErrorKind::Unprovisioned;
    gMqttLastDetail = "chưa cài đặt xuất xưởng";
    return;
  }

  if (WiFi.status() != WL_CONNECTED) {
    return;
  }

  if (gMqtt.connected()) {
    gMqtt.loop();
    return;
  }

  uint32_t now = millis();
  if (gLastMqttAttemptMs != 0 && (now - gLastMqttAttemptMs < gMqttBackoffMs)) {
    return;
  }
  gLastMqttAttemptMs = now;

  // Kiểm tra DNS trước để không tái sử dụng _lastError TLS cũ khi WiFi mất Internet / lỗi DNS
  IPAddress resolvedIp;
  if (!WiFi.hostByName(gActiveMqttHost.c_str(), resolvedIp)) {
    if (gMqttConsecutiveFailures < 255) {
      gMqttConsecutiveFailures++;
    }
    gMqttError = MqttErrorKind::NetworkOrNoInternet;
    gMqttLastDetail = "DNS lookup failed (check internet)";
    Serial.printf("[MQTT] DNS failed for %s (fails=%u, retry in %lus)\n",
                  gActiveMqttHost.c_str(),
                  static_cast<unsigned>(gMqttConsecutiveFailures),
                  static_cast<unsigned long>(gMqttBackoffMs / 1000));
    if (gMqttBackoffMs < kMqttMaxBackoffMs) {
      gMqttBackoffMs = min<uint32_t>(kMqttMaxBackoffMs, gMqttBackoffMs * 2);
    }
    return;
  }

  String clientId = "esp32-" + gMacCompact;
  const char* user = gCfg.factory.mqttUser.isEmpty() ? gMacCompact.c_str() : gCfg.factory.mqttUser.c_str();
  const char* pass = gCfg.factory.mqttPass.isEmpty() ? nullptr : gCfg.factory.mqttPass.c_str();

  Serial.printf("[MQTT] Connecting %s:%u (tls=%s, user=%s)...\n",
                gActiveMqttHost.c_str(),
                gCfg.factory.mqttPort,
                tlsModeToStr(gCfg.factory.tlsMode),
                user);

  if (gMqtt.connect(clientId.c_str(), user, pass)) {
    gMqttBackoffMs = 2000;
    gMqttError = MqttErrorKind::None;
    gMqttConsecutiveFailures = 0;
    gMqttLastDetail = "connected";
    String cmdTopic = topicCommands(gMacCompact);
    bool subOk = gMqtt.subscribe(cmdTopic, 1);
    Serial.printf("[MQTT] Connected! Subscribed %s (QoS 1): %s\n",
                  cmdTopic.c_str(), subOk ? "ok" : "fail");
    publishHeartbeat();
    gLastHeartbeatMs = now;
  } else {
    if (gMqttConsecutiveFailures < 255) {
      gMqttConsecutiveFailures++;
    }

    lwmqtt_err_t err = gMqtt.lastError();
    lwmqtt_return_code_t rc = gMqtt.returnCode();
    char tlsErr[96] = {0};
    int tlsCode = 0;
    if (gCfg.factory.tlsMode != TlsMode::Off) {
      tlsCode = gTlsNet.lastError(tlsErr, sizeof(tlsErr));
    }

    // returnCode() giữ giá trị cũ khi lỗi mạng, nên phải xét cả lastError().
    // WiFiClientSecure::_lastError dùng -1 cho lỗi TCP và >0 cho socket fd trước đó,
    // chỉ coi là lỗi chứng chỉ/bắt tay TLS khi là mã mbedTLS thực (<= -0x0080) lúc connect.
    bool authDenied = (err == LWMQTT_CONNECTION_DENIED) &&
                      (rc == LWMQTT_BAD_USERNAME_OR_PASSWORD || rc == LWMQTT_NOT_AUTHORIZED);
    bool tlsHandshakeFailed = (gCfg.factory.tlsMode != TlsMode::Off) &&
                              (err == LWMQTT_NETWORK_FAILED_CONNECT) &&
                              isMbedTlsHandshakeError(tlsCode);
    if (authDenied) {
      gMqttError = MqttErrorKind::AuthRejected;
      gMqttBackoffMs = kMqttMaxBackoffMs;
      gMqttLastDetail = "auth rejected (update MQTT user/pass)";
    } else if (tlsHandshakeFailed) {
      gMqttError = MqttErrorKind::TlsCertFailed;
      gMqttLastDetail = String("TLS: ") + (tlsErr[0] != '\0' ? tlsErr : "certificate/handshake failed");
    } else {
      gMqttError = MqttErrorKind::NetworkOrNoInternet;
      gMqttLastDetail = "connect failed (check internet/broker)";
    }

    Serial.printf("[MQTT] Connect failed: %s (err=%d rc=%d tls=%d fails=%u, retry in %lus)\n",
                  gMqttLastDetail.c_str(),
                  static_cast<int>(err),
                  static_cast<int>(rc),
                  tlsCode,
                  static_cast<unsigned>(gMqttConsecutiveFailures),
                  static_cast<unsigned long>(gMqttBackoffMs / 1000));

    if (gMqttBackoffMs < kMqttMaxBackoffMs) {
      gMqttBackoffMs = min<uint32_t>(kMqttMaxBackoffMs, gMqttBackoffMs * 2);
    }
  }
}

DeviceLedState currentLedState() {
  LedStateInput in;
  in.factoryProvisioned = gCfg.factory.provisioned;
  in.hasWifiSsid = !gCfg.wifi.ssid.isEmpty();
  in.apActive = gPortal.isApActive();
  in.wifiConnected = (WiFi.status() == WL_CONNECTED);
  in.mqttConnected = gMqtt.connected();
  in.wifiError = gWifiError;
  in.mqttError = gMqttError;
  in.mqttConsecutiveFailures = gMqttConsecutiveFailures;
  return computeLedState(in);
}

String describeLedState(DeviceLedState state) {
  switch (state) {
    case DeviceLedState::Online:
      return F("Thiết bị đang hoạt động trực tuyến");
    case DeviceLedState::WaitingWifi:
      return gCfg.factory.provisioned
                 ? F("Đang mở WiFi cài đặt — hãy chọn mạng WiFi 2,4 GHz")
                 : F("Chờ cài đặt xuất xưởng");
    case DeviceLedState::Connecting:
      return (WiFi.status() == WL_CONNECTED)
                 ? F("Đã kết nối WiFi, đang kết nối hệ thống AquaCare...")
                 : F("Đang kết nối mạng WiFi...");
    case DeviceLedState::Error:
      if (!gCfg.factory.provisioned) {
        return F("Thiết bị chưa hoàn tất cài đặt xuất xưởng");
      }
      if (gWifiError == WifiErrorKind::AuthFailed) {
        return F("Sai mật khẩu WiFi — vui lòng nhập lại");
      }
      if (gWifiError == WifiErrorKind::SsidNotFound) {
        return F("Không tìm thấy mạng WiFi 2,4 GHz đã lưu");
      }
      if (gMqttError == MqttErrorKind::TlsCertFailed) {
        return F("Lỗi xác thực bảo mật kết nối máy chủ");
      }
      if (gMqttError == MqttErrorKind::AuthRejected) {
        return F("Tài khoản thiết bị bị từ chối kết nối");
      }
      return F("Không có kết nối Internet hoặc không liên lạc được máy chủ");
  }
  return F("Lỗi kết nối");
}

void updateStatusLed() {
  uint32_t now = millis();
  if (now - gLastLedUpdateMs < 50) return;
  gLastLedUpdateMs = now;

  DeviceLedState state = currentLedState();
  switch (state) {
    case DeviceLedState::WaitingWifi: {
      // 1. Xanh dương nhấp nháy (500 ms bật / 500 ms tắt)
      bool on = ((now / 500) % 2) == 0;
      writeStatusRgb(0, 0, on ? 20 : 0);
      break;
    }
    case DeviceLedState::Connecting: {
      // 2. Vàng cam nhấp nháy (500 ms bật / 500 ms tắt)
      bool on = ((now / 500) % 2) == 0;
      writeStatusRgb(on ? 20 : 0, on ? 12 : 0, 0);
      break;
    }
    case DeviceLedState::Online: {
      // 3. Xanh lá sáng liên tục
      writeStatusRgb(0, 18, 0);
      break;
    }
    case DeviceLedState::Error: {
      // 4. Đỏ nhấp nháy nhanh (250 ms bật / 250 ms tắt)
      bool on = ((now / 250) % 2) == 0;
      writeStatusRgb(on ? 24 : 0, 0, 0);
      break;
    }
  }
}

RuntimeStatus buildStatus() {
  DeviceLedState ledState = currentLedState();
  RuntimeStatus st;
  st.macCompact = gMacCompact;
  st.macColon = gMacColon;
  st.apSsid = gApSsid;
  st.factoryProvisioned = gCfg.factory.provisioned;
  st.ledState = ledState;
  st.ledStateDetail = describeLedState(ledState);
  st.wifiError = gWifiError;
  st.mqttError = gMqttError;
  st.apActive = gPortal.isApActive();
  st.apIp = gPortal.apIp();
  st.wifiConnected = (WiFi.status() == WL_CONNECTED);
  st.wifiIp = st.wifiConnected ? WiFi.localIP().toString() : "";
  st.rssi = st.wifiConnected ? WiFi.RSSI() : 0;
  st.mqttConnected = gMqtt.connected();
  st.mqttLastError = static_cast<int>(gMqtt.lastError());
  st.mqttReturnCode = static_cast<int>(gMqtt.returnCode());
  st.mqttLastDetail = gMqttLastDetail;
  st.ntpSynced = isNtpSynced();
  st.isoTime = formatIsoUtcNow();
  st.uptimeSec = uptimeSeconds();
  st.nextSeq = gNextSeq;
  st.offlineBuffered = static_cast<uint32_t>(gRingCount);
  st.offlineCapacity = static_cast<uint32_t>(kOfflineRingCapacity);
  st.offlineOverflowed = gRingOverflowed;
  st.txTelemetryCount = gTxTelemetryCount;
  st.txHeartbeatCount = gTxHeartbeatCount;
  st.rxCommandCount = gRxCommandCount;
  st.relayBitmap = gRelayBitmap;
  st.uart = gUart.stats();
  return st;
}

bool applyCustomerWifiConfig(const CustomerWifiConfig& nextWifi) {
  if (!gStore.saveCustomerWifi(nextWifi)) {
    return false;
  }
  gCfg.wifi = nextWifi;
  gWifiError = WifiErrorKind::None;
  gWifiAuthFailCount = 0;
  gWifiDisconnectEventPending = false;
  resetMqttErrorState();

  // Defer WiFi reconnect slightly so HTTP /save response flushes cleanly first
  gPendingWifiReconnect = true;
  gPendingReconfigAtMs = millis() + 350;
  return true;
}

bool applyFactoryConfig(const FactoryConfig& nextFac) {
  bool mqttChanged = (nextFac.provisioned != gCfg.factory.provisioned) ||
                     (nextFac.mqttHost != gCfg.factory.mqttHost) ||
                     (nextFac.mqttPort != gCfg.factory.mqttPort) ||
                     (nextFac.mqttUser != gCfg.factory.mqttUser) ||
                     (nextFac.mqttPass != gCfg.factory.mqttPass) ||
                     (nextFac.tlsMode != gCfg.factory.tlsMode) ||
                     (nextFac.caCertPem != gCfg.factory.caCertPem);
  bool portalPassChanged = (nextFac.portalPass != gCfg.factory.portalPass);
  bool enteredSim = (nextFac.dataMode == DataMode::Sim) && (gCfg.factory.dataMode != DataMode::Sim);

  if (!gStore.saveFactoryConfig(nextFac)) {
    return false;
  }
  gCfg.factory = nextFac;

  if (enteredSim) {
    gLastSimMs = 0;
  }

  if (mqttChanged) {
    gPendingMqttReconfig = true;
  }
  if (portalPassChanged) {
    gPendingPortalPassUpdate = true;
  }
  if (mqttChanged || portalPassChanged) {
    gPendingReconfigAtMs = millis() + 350;
  }
  return true;
}

// Xóa CHỈ WiFi của khách ("aquacare-wifi"), giữ nguyên toàn bộ cài đặt xuất xưởng, seq và lịch rơ-le
void resetCustomerWifi() {
  gStore.clearCustomerWifi();
  gCfg.wifi.ssid = "";
  gCfg.wifi.pass = "";
  gWifiError = WifiErrorKind::None;
  gWifiAuthFailCount = 0;
  gWifiDisconnectEventPending = false;
  resetMqttErrorState();

  gMqtt.disconnect();
  WiFi.disconnect(false);
  gWifiWasConnected = false;

  Serial.println(F("[WIFI] Cleared customer WiFi only (factory config & schedules preserved)."));
  gPortal.startAp();
}

// Xóa toàn bộ cài đặt (USB Serial CLI 'factory-reset confirm' ONLY)
void factoryResetAll() {
  gStore.clearCustomerWifi();
  gStore.clearFactoryConfig();
  gScheduler.clearAll();

  gStore.load(gCfg);  // Khôi phục mặc định & sinh portal_pass mới (provisioned=false)
  gWifiError = WifiErrorKind::None;
  gWifiAuthFailCount = 0;
  gWifiDisconnectEventPending = false;

  gMqtt.disconnect();
  WiFi.disconnect(true);
  gWifiWasConnected = false;

  gPortal.setPortalPass(gCfg.factory.portalPass);
  configureMqttClient();
  gPortal.startAp();
  Serial.println(F("[FACTORY] Full factory reset complete -> SoftAP in unprovisioned factory mode."));
}

void scheduleCustomerWifiReset() {
  gPendingWifiReset = true;
  gPendingActionAtMs = millis() + 350;
}

void schedulePortalReboot() {
  gPendingReboot = true;
  gPendingActionAtMs = millis() + 350;
}

void pollBootButton() {
  bool pressed = (digitalRead(PIN_BOOT_BTN) == LOW);
  uint32_t now = millis();
  if (pressed) {
    if (gBootBtnDownSinceMs == 0) {
      gBootBtnDownSinceMs = now;
      gBootBtnHandled = false;
    } else if (!gBootBtnHandled && (now - gBootBtnDownSinceMs >= kBootBtnHoldMs)) {
      gBootBtnHandled = true;
      Serial.println(F("[BTN] BOOT held >= 3s -> resetting customer WiFi and opening SoftAP."));
      resetCustomerWifi();
    }
  } else {
    gBootBtnDownSinceMs = 0;
    gBootBtnHandled = false;
  }
}

}  // namespace

void setup() {
  pinMode(PIN_BOOT_BTN, INPUT_PULLUP);
  const uint32_t bootStartMs = millis();
  bool bootHeldContinuously = (digitalRead(PIN_BOOT_BTN) == LOW);

  Serial.begin(115200);
  uint32_t t0 = millis();
  while (!Serial && (millis() - t0) < 2000) {
    if (bootHeldContinuously && digitalRead(PIN_BOOT_BTN) != LOW) {
      bootHeldContinuously = false;
    }
    delay(10);
  }

  initMacIdentity();
  initOfflineRing();
  WiFi.mode(WIFI_STA);  // Bật WiFi RF trước load() để esp_random() đủ entropy khi sinh portal_pass
  WiFi.onEvent(onWifiStaDisconnected, ARDUINO_EVENT_WIFI_STA_DISCONNECTED);

  gStore.begin();
  gStore.load(gCfg);
  gScheduler.begin();

  uint64_t savedSeq = gStore.loadSeq();
  gNextSeq = (savedSeq > 0) ? savedSeq : 1;

  // Kiểm tra giữ nút BOOT >= 3 giây lúc khởi động -> xóa CHỈ WiFi của khách
  bool bootWifiResetTriggered = false;
  if (bootHeldContinuously) {
    while (bootHeldContinuously && (millis() - bootStartMs < kBootBtnHoldMs)) {
      if (digitalRead(PIN_BOOT_BTN) != LOW) {
        bootHeldContinuously = false;
        break;
      }
      delay(20);
    }
    if (bootHeldContinuously) {
      bootWifiResetTriggered = true;
      gBootBtnDownSinceMs = millis();
      gBootBtnHandled = true;
    }
  }

  Serial.println();
  Serial.println(F("================================================="));
  Serial.printf("  AquaCare ESP32-S3 IoT Firmware %s\n", FW_VERSION);
  Serial.println(F("================================================="));
  Serial.printf("Chip        : %s rev %d\n", ESP.getChipModel(), ESP.getChipRevision());
  Serial.printf("Flash       : %u MB | PSRAM: %u MB (found: %s)\n",
                static_cast<unsigned>(ESP.getFlashChipSize() / (1024 * 1024)),
                static_cast<unsigned>(ESP.getPsramSize() / (1024 * 1024)),
                psramFound() ? "yes" : "no");
  Serial.printf("MAC         : %s (MQTT topic MAC: %s)\n", gMacColon.c_str(), gMacCompact.c_str());
  Serial.printf("Provisioned : %s | Mode: %s | MQTT: %s:%u (tls=%s, ca=%s) | adcMask=0x%X\n",
                gCfg.factory.provisioned ? "YES" : "NO",
                dataModeToStr(gCfg.factory.dataMode),
                gCfg.factory.mqttHost.c_str(),
                gCfg.factory.mqttPort,
                tlsModeToStr(gCfg.factory.tlsMode),
                gCfg.factory.caCertPem.isEmpty() ? "ISRG-Root-X1" : "custom-NVS",
                gCfg.factory.adcMask);

  // STM32 UART1 bridge on GPIO18 (RX) / GPIO17 (TX) per hardware/pinout.md
  gUart.begin(PIN_UART_STM_RX, PIN_UART_STM_TX, UART_STM_BAUD);
  gUart.onFrame(handleUartFrameFromStm32);
  Serial.printf("[UART1] STM32 bridge ready on RX=GPIO%u TX=GPIO%u @ %lu baud\n",
                PIN_UART_STM_RX, PIN_UART_STM_TX, static_cast<unsigned long>(UART_STM_BAUD));

  // Web portal & Captive DNS
  gPortal.begin(
      gApSsid,
      gCfg.factory.portalPass,
      &gCfg,
      buildStatus,
      applyCustomerWifiConfig,
      applyFactoryConfig,
      scheduleCustomerWifiReset,
      schedulePortalReboot);

  // Serial CLI
  CliCallbacks cbs;
  cbs.getStatus = buildStatus;
  cbs.applyCustomerWifi = applyCustomerWifiConfig;
  cbs.applyFactory = applyFactoryConfig;
  cbs.setAp = [](bool on) { on ? gPortal.startAp() : gPortal.stopAp(); };
  cbs.triggerSimOnce = generateAndSendSimTelemetry;
  cbs.sendUartJson = [](const String& payload) { return gUart.sendJson(payload); };
  cbs.resetCustomerWifi = resetCustomerWifi;
  cbs.factoryResetAll = factoryResetAll;
  cbs.reboot = []() { ESP.restart(); };
  gCli.begin(&gCfg, cbs);

  configureMqttClient();

  if (bootWifiResetTriggered) {
    Serial.println(F("[BOOT] GPIO0 held >= 3s at startup -> clearing customer WiFi only & opening SoftAP."));
    resetCustomerWifi();
  } else if (!gCfg.factory.provisioned) {
    Serial.println(F("[BOOT] Device unprovisioned -> opening SoftAP for factory provisioning (or use USB CLI 'provision')."));
    gPortal.startAp();
  } else if (gCfg.wifi.ssid.isEmpty()) {
    Serial.println(F("[BOOT] Customer WiFi unset -> opening SoftAP Captive Portal."));
    gPortal.startAp();
  } else {
    startWifiStation();
    gPortal.ensureServerStarted();
  }

  updateStatusLed();
  Serial.println(F("[CLI] Ready (115200 baud). Type 'help' or 'status'."));
}

void loop() {
  uint32_t now = millis();

  gCli.poll();
  gPortal.poll();
  gUart.poll();
  pollBootButton();

  // Apply deferred portal actions / network reconfigurations after HTTP responses finish flushing
  if (gPendingWifiReset && static_cast<int32_t>(now - gPendingActionAtMs) >= 0) {
    gPendingWifiReset = false;
    resetCustomerWifi();
  }
  if (gPendingReboot && static_cast<int32_t>(now - gPendingActionAtMs) >= 0) {
    gPendingReboot = false;
    ESP.restart();
  }
  if ((gPendingMqttReconfig || gPendingWifiReconnect || gPendingPortalPassUpdate) &&
      static_cast<int32_t>(now - gPendingReconfigAtMs) >= 0) {
    bool doMqtt = gPendingMqttReconfig;
    bool doWifi = gPendingWifiReconnect;
    bool doPortalPass = gPendingPortalPassUpdate;
    gPendingMqttReconfig = false;
    gPendingWifiReconnect = false;
    gPendingPortalPassUpdate = false;
    if (doPortalPass) {
      gPortal.setPortalPass(gCfg.factory.portalPass);
    }
    if (doMqtt) {
      configureMqttClient();
    }
    if (doWifi) {
      gMqtt.disconnect();
      resetMqttErrorState();
      WiFi.disconnect(false);
      gWifiWasConnected = false;
      startWifiStation();
    }
  }

  pollWifi();
  pollMqtt();
  now = millis();  // pollMqtt() ghi mốc mới hơn đầu vòng lặp; dùng now cũ thì phép trừ bên dưới tràn số

  // Expire pending STM32 command ACK if STM32 did not reply
  if (gPendingCmd.active && (now - gPendingCmd.sentAtMs >= kPendingCmdTimeoutMs)) {
    String timedOutId = gPendingCmd.commandId;
    gPendingCmd.active = false;
    publishAck(timedOutId, "TIMEOUT", -1, -1, "STM32 UART no response");
  }

  // Đánh giá lịch hẹn giờ bơm & sục khí theo đồng hồ nội (chạy cả khi mất WiFi/MQTT, V-44)
  if (now - gLastScheduleEvalMs >= 500UL) {
    gLastScheduleEvalMs = now;
    if (gScheduler.evaluate(
            static_cast<int64_t>(time(nullptr)),
            isNtpSynced(),
            gRelayBitmap,
            applyScheduledRelay)) {
      if (gMqtt.connected()) {
        publishHeartbeat();
        gLastHeartbeatMs = now;
      }
    }
  }

  // Periodic Heartbeat (QoS 0, 15..30s per contracts/asyncapi.yaml)
  if (gMqtt.connected() &&
      (now - gLastHeartbeatMs >= static_cast<uint32_t>(gCfg.factory.heartbeatIntervalSec) * 1000UL)) {
    gLastHeartbeatMs = now;
    publishHeartbeat();
  }

  // Periodic Simulated Telemetry when in 'sim' mode
  if (gCfg.factory.dataMode == DataMode::Sim &&
      (now - gLastSimMs >= static_cast<uint32_t>(gCfg.factory.telemetryIntervalSec) * 1000UL)) {
    gLastSimMs = now;
    generateAndSendSimTelemetry();
  }

  // Drain offline PSRAM ring buffer FIFO when MQTT is online
  if (gMqtt.connected() && gRingCount > 0 && (now - gLastOfflineFlushMs >= 1000UL)) {
    gLastOfflineFlushMs = now;
    flushOfflineBatch();
  }

  updateStatusLed();
  delay(5);
}
