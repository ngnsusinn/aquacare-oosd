#include "config_store.h"
#include <Preferences.h>
#include <esp_random.h>

namespace aquacare {

void ConfigStore::setDefaults(DeviceConfig& cfg) {
  cfg.wifiSsid = "";
  cfg.wifiPass = "";
  cfg.mqttHost = DEFAULT_MQTT_HOST;
  cfg.mqttPort = DEFAULT_MQTT_PORT;
  cfg.mqttUser = "";
  cfg.mqttPass = "";
  cfg.tlsMode = TlsMode::VerifyCA;

  cfg.dataMode = DataMode::Uart;
  cfg.telemetryIntervalSec = DEFAULT_TELEMETRY_INTERVAL_SEC;
  cfg.heartbeatIntervalSec = DEFAULT_HEARTBEAT_INTERVAL_SEC;
  cfg.adcMask = MASK_ALL;
}

bool ConfigStore::begin() {
  Preferences prefs;
  if (!prefs.begin(kNamespace, false)) {
    return false;
  }
  prefs.end();
  return true;
}

void ConfigStore::load(DeviceConfig& cfg) {
  setDefaults(cfg);
  Preferences prefs;
  if (!prefs.begin(kNamespace, true)) {
    return;
  }

  cfg.wifiSsid = prefs.getString("wifi_ssid", cfg.wifiSsid);
  cfg.wifiPass = prefs.getString("wifi_pass", cfg.wifiPass);
  cfg.mqttHost = prefs.getString("mqtt_host", cfg.mqttHost);
  cfg.mqttPort = prefs.getUShort("mqtt_port", cfg.mqttPort);
  cfg.mqttUser = prefs.getString("mqtt_user", cfg.mqttUser);
  cfg.mqttPass = prefs.getString("mqtt_pass", cfg.mqttPass);

  uint8_t modeRaw = prefs.getUChar("data_mode", static_cast<uint8_t>(cfg.dataMode));
  if (modeRaw <= static_cast<uint8_t>(DataMode::Sim)) {
    cfg.dataMode = static_cast<DataMode>(modeRaw);
  }

  uint16_t telSec = prefs.getUShort("tel_sec", cfg.telemetryIntervalSec);
  cfg.telemetryIntervalSec = (telSec >= 1 && telSec <= 3600) ? telSec : DEFAULT_TELEMETRY_INTERVAL_SEC;

  uint16_t hbSec = prefs.getUShort("hb_sec", cfg.heartbeatIntervalSec);
  if (hbSec < MIN_HEARTBEAT_INTERVAL_SEC) hbSec = MIN_HEARTBEAT_INTERVAL_SEC;
  if (hbSec > MAX_HEARTBEAT_INTERVAL_SEC) hbSec = MAX_HEARTBEAT_INTERVAL_SEC;
  cfg.heartbeatIntervalSec = hbSec;

  cfg.adcMask = prefs.getUChar("adc_mask", MASK_ALL) & MASK_ALL;
  prefs.end();
}

namespace {

bool putUCharReliable(Preferences& prefs, const char* key, uint8_t value) {
  if (prefs.putUChar(key, value) == 1) {
    return true;
  }
  prefs.remove(key);
  return prefs.putUChar(key, value) == 1;
}

bool putUShortReliable(Preferences& prefs, const char* key, uint16_t value) {
  if (prefs.putUShort(key, value) == sizeof(uint16_t)) {
    return true;
  }
  prefs.remove(key);
  return prefs.putUShort(key, value) == sizeof(uint16_t);
}

bool putStringReliable(Preferences& prefs, const char* key, const String& value) {
  size_t written = prefs.putString(key, value);
  if (value.isEmpty() || written == value.length()) {
    return true;
  }
  prefs.remove(key);
  written = prefs.putString(key, value);
  return value.isEmpty() || written == value.length();
}

}  // namespace

bool ConfigStore::save(const DeviceConfig& cfg) {
  Preferences prefs;
  if (!prefs.begin(kNamespace, false)) {
    return false;
  }

  uint16_t telSec = (cfg.telemetryIntervalSec >= 1 && cfg.telemetryIntervalSec <= 3600)
                        ? cfg.telemetryIntervalSec
                        : DEFAULT_TELEMETRY_INTERVAL_SEC;
  uint16_t hbSec = cfg.heartbeatIntervalSec;
  if (hbSec < MIN_HEARTBEAT_INTERVAL_SEC) hbSec = MIN_HEARTBEAT_INTERVAL_SEC;
  if (hbSec > MAX_HEARTBEAT_INTERVAL_SEC) hbSec = MAX_HEARTBEAT_INTERVAL_SEC;

  bool ok = true;
  ok &= putStringReliable(prefs, "mqtt_host", cfg.mqttHost);
  ok &= putUShortReliable(prefs, "mqtt_port", cfg.mqttPort);
  ok &= putStringReliable(prefs, "mqtt_user", cfg.mqttUser);
  ok &= putStringReliable(prefs, "mqtt_pass", cfg.mqttPass);
  ok &= putUCharReliable(prefs, "data_mode", static_cast<uint8_t>(cfg.dataMode));
  ok &= putUShortReliable(prefs, "tel_sec", telSec);
  ok &= putUShortReliable(prefs, "hb_sec", hbSec);
  ok &= putUCharReliable(prefs, "adc_mask", cfg.adcMask & MASK_ALL);

  // Verify critical mode fields persisted cleanly in NVS
  ok &= (prefs.getUChar("data_mode", 0xFF) == static_cast<uint8_t>(cfg.dataMode));
  prefs.end();
  return ok;
}

bool ConfigStore::saveWifi(const String& ssid, const String& pass) {
  Preferences prefs;
  if (!prefs.begin(kNamespace, false)) return false;
  // Remove the old network before changing its password.
  if (prefs.isKey("wifi_ssid") && !prefs.remove("wifi_ssid")) return false;
  if (prefs.isKey("wifi_pass") && !prefs.remove("wifi_pass")) return false;
  return (pass.isEmpty() || prefs.putString("wifi_pass", pass) == pass.length()) &&
         (ssid.isEmpty() || prefs.putString("wifi_ssid", ssid) == ssid.length());
}

bool ConfigStore::resetWifi() {
  return saveWifi("", "");
}

uint64_t ConfigStore::loadSeq() {
  Preferences prefs;
  if (!prefs.begin(kNamespace, true)) {
    return 0;
  }
  uint64_t seq = prefs.getULong64("seq", 0);
  prefs.end();
  return seq;
}

void ConfigStore::saveSeq(uint64_t seq) {
  Preferences prefs;
  if (!prefs.begin(kNamespace, false)) {
    return;
  }
  prefs.putULong64("seq", seq);
  prefs.end();
}

String ConfigStore::loadOrCreatePortalPass() {
  Preferences prefs;
  bool opened = prefs.begin(kSystemNamespace, false);
  String pass = opened ? prefs.getString("portal_pass", "") : String();
  if (pass.length() < 8) {
    // Bỏ các ký tự dễ nhầm khi gõ tay (0/o, 1/l/i)
    static const char kAlphabet[] = "abcdefghjkmnpqrstuvwxyz23456789";
    pass = "";
    for (int i = 0; i < 10; ++i) {
      pass += kAlphabet[esp_random() % (sizeof(kAlphabet) - 1)];
    }
    if (!opened || prefs.putString("portal_pass", pass) != pass.length()) {
      Serial.println(F("[CFG] Cannot persist setup password"));
      return "";
    }
  }
  if (opened) prefs.end();
  return pass;
}

}  // namespace aquacare
