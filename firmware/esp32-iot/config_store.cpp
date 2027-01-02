#include "config_store.h"

#include <Preferences.h>
#include <esp_random.h>

#include "provisioning_logic.h"

namespace aquacare {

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
  if (value.isEmpty()) {
    if (prefs.isKey(key)) {
      prefs.remove(key);
    }
    return prefs.getString(key, "").isEmpty();
  }
  size_t written = prefs.putString(key, value);
  if (written == value.length()) {
    return true;
  }
  prefs.remove(key);
  written = prefs.putString(key, value);
  return written == value.length();
}

}  // namespace

void ConfigStore::setDefaults(DeviceConfig& cfg) {
  cfg.wifi.ssid = "";
  cfg.wifi.pass = "";

  cfg.factory.provisioned = false;
  cfg.factory.mqttHost = DEFAULT_MQTT_HOST;
  cfg.factory.mqttPort = DEFAULT_MQTT_PORT;
  cfg.factory.mqttUser = "";
  cfg.factory.mqttPass = "";
  cfg.factory.portalPass = "";
  cfg.factory.tlsMode = TlsMode::VerifyCA;
  cfg.factory.caCertPem = "";
  cfg.factory.dataMode = DataMode::Uart;
  cfg.factory.telemetryIntervalSec = DEFAULT_TELEMETRY_INTERVAL_SEC;
  cfg.factory.heartbeatIntervalSec = DEFAULT_HEARTBEAT_INTERVAL_SEC;
  cfg.factory.adcMask = MASK_ALL;
}

bool ConfigStore::begin() {
  bool ok = true;
  {
    Preferences prefs;
    if (prefs.begin(kWifiNamespace, false)) {
      prefs.end();
    } else {
      ok = false;
    }
  }
  {
    Preferences prefs;
    if (prefs.begin(kFactoryNamespace, false)) {
      prefs.end();
    } else {
      ok = false;
    }
  }
  {
    Preferences prefs;
    if (prefs.begin(kSystemNamespace, false)) {
      prefs.end();
    } else {
      ok = false;
    }
  }
  return ok;
}

String ConfigStore::generateRandomPortalPass() {
  // Bỏ các ký tự dễ nhầm khi gõ tay (0/o, 1/l/i)
  static const char kAlphabet[] = "abcdefghjkmnpqrstuvwxyz23456789";
  constexpr size_t kAlphabetLen = sizeof(kAlphabet) - 1;
  String pass;
  pass.reserve(10);
  for (int i = 0; i < 10; ++i) {
    pass += kAlphabet[esp_random() % kAlphabetLen];
  }
  return pass;
}

void ConfigStore::load(DeviceConfig& cfg) {
  setDefaults(cfg);

  // 1. Đọc WiFi của khách từ "aquacare-wifi"
  {
    Preferences wifiPrefs;
    if (wifiPrefs.begin(kWifiNamespace, true)) {
      cfg.wifi.ssid = wifiPrefs.getString("wifi_ssid", "");
      cfg.wifi.pass = wifiPrefs.getString("wifi_pass", "");
      wifiPrefs.end();
    }
  }

  // 2. Đọc cấu hình xuất xưởng từ "aquacare-fac"
  bool needPersistPortalPass = false;
  {
    Preferences facPrefs;
    if (facPrefs.begin(kFactoryNamespace, true)) {
      cfg.factory.provisioned = (facPrefs.getUChar("provisioned", 0) == 1);
      cfg.factory.mqttHost = facPrefs.getString("mqtt_host", cfg.factory.mqttHost);
      uint16_t port = facPrefs.getUShort("mqtt_port", cfg.factory.mqttPort);
      cfg.factory.mqttPort = (port >= 1) ? port : DEFAULT_MQTT_PORT;
      cfg.factory.mqttUser = facPrefs.getString("mqtt_user", "");
      cfg.factory.mqttPass = facPrefs.getString("mqtt_pass", "");
      cfg.factory.portalPass = facPrefs.getString("portal_pass", "");

      uint8_t tlsRaw = facPrefs.getUChar("tls_mode", static_cast<uint8_t>(cfg.factory.tlsMode));
      if (tlsRaw <= static_cast<uint8_t>(TlsMode::VerifyCA)) {
        cfg.factory.tlsMode = static_cast<TlsMode>(tlsRaw);
      }
      cfg.factory.caCertPem = facPrefs.getString("ca_pem", "");

      uint8_t modeRaw = facPrefs.getUChar("data_mode", static_cast<uint8_t>(cfg.factory.dataMode));
      if (modeRaw <= static_cast<uint8_t>(DataMode::Sim)) {
        cfg.factory.dataMode = static_cast<DataMode>(modeRaw);
      }

      uint16_t telSec = facPrefs.getUShort("tel_sec", cfg.factory.telemetryIntervalSec);
      cfg.factory.telemetryIntervalSec =
          (telSec >= 1 && telSec <= 3600) ? telSec : DEFAULT_TELEMETRY_INTERVAL_SEC;

      uint16_t hbSec = facPrefs.getUShort("hb_sec", cfg.factory.heartbeatIntervalSec);
      if (hbSec < MIN_HEARTBEAT_INTERVAL_SEC) hbSec = MIN_HEARTBEAT_INTERVAL_SEC;
      if (hbSec > MAX_HEARTBEAT_INTERVAL_SEC) hbSec = MAX_HEARTBEAT_INTERVAL_SEC;
      cfg.factory.heartbeatIntervalSec = hbSec;

      cfg.factory.adcMask = facPrefs.getUChar("adc_mask", MASK_ALL) & MASK_ALL;
      facPrefs.end();
    }
  }

  // Đảm bảo bo luôn có mật khẩu SoftAP hợp lệ (8..63 ký tự), không đánh dấu provisioned=true
  if (!isValidPortalPass(cfg.factory.portalPass.c_str())) {
    cfg.factory.portalPass = generateRandomPortalPass();
    needPersistPortalPass = true;
  }

  if (needPersistPortalPass) {
    Preferences facPrefs;
    if (facPrefs.begin(kFactoryNamespace, false)) {
      if (!putStringReliable(facPrefs, "portal_pass", cfg.factory.portalPass)) {
        Serial.println(F("[CFG] Không lưu được portal_pass mới vào NVS."));
      }
      facPrefs.end();
    }
  }
}

bool ConfigStore::saveCustomerWifi(const CustomerWifiConfig& wifi) {
  Preferences prefs;
  if (!prefs.begin(kWifiNamespace, false)) {
    return false;
  }

  bool ok = true;
  ok &= putStringReliable(prefs, "wifi_ssid", wifi.ssid);
  ok &= putStringReliable(prefs, "wifi_pass", wifi.pass);

  // Kiểm chứng đọc lại NVS
  ok &= (prefs.getString("wifi_ssid", "") == wifi.ssid);
  ok &= (prefs.getString("wifi_pass", "") == wifi.pass);

  prefs.end();
  return ok;
}

bool ConfigStore::clearCustomerWifi() {
  Preferences prefs;
  if (!prefs.begin(kWifiNamespace, false)) {
    return false;
  }
  bool ok = prefs.clear();
  prefs.end();
  return ok;
}

bool ConfigStore::saveFactoryConfig(const FactoryConfig& factory) {
  Preferences prefs;
  if (!prefs.begin(kFactoryNamespace, false)) {
    return false;
  }

  uint16_t telSec = (factory.telemetryIntervalSec >= 1 && factory.telemetryIntervalSec <= 3600)
                        ? factory.telemetryIntervalSec
                        : DEFAULT_TELEMETRY_INTERVAL_SEC;
  uint16_t hbSec = factory.heartbeatIntervalSec;
  if (hbSec < MIN_HEARTBEAT_INTERVAL_SEC) hbSec = MIN_HEARTBEAT_INTERVAL_SEC;
  if (hbSec > MAX_HEARTBEAT_INTERVAL_SEC) hbSec = MAX_HEARTBEAT_INTERVAL_SEC;

  uint8_t provByte = factory.provisioned ? 1 : 0;
  uint8_t tlsByte = static_cast<uint8_t>(factory.tlsMode);
  uint8_t modeByte = static_cast<uint8_t>(factory.dataMode);
  uint8_t maskByte = factory.adcMask & MASK_ALL;

  bool ok = true;
  ok &= putUCharReliable(prefs, "provisioned", provByte);
  ok &= putStringReliable(prefs, "mqtt_host", factory.mqttHost);
  ok &= putUShortReliable(prefs, "mqtt_port", factory.mqttPort);
  ok &= putStringReliable(prefs, "mqtt_user", factory.mqttUser);
  ok &= putStringReliable(prefs, "mqtt_pass", factory.mqttPass);
  ok &= putStringReliable(prefs, "portal_pass", factory.portalPass);
  ok &= putUCharReliable(prefs, "tls_mode", tlsByte);
  ok &= putStringReliable(prefs, "ca_pem", factory.caCertPem);
  ok &= putUCharReliable(prefs, "data_mode", modeByte);
  ok &= putUShortReliable(prefs, "tel_sec", telSec);
  ok &= putUShortReliable(prefs, "hb_sec", hbSec);
  ok &= putUCharReliable(prefs, "adc_mask", maskByte);

  // Kiểm chứng đọc lại các trường xuất xưởng quan trọng
  ok &= (prefs.getUChar("provisioned", 0xFF) == provByte);
  ok &= (prefs.getString("mqtt_host", "") == factory.mqttHost);
  ok &= (prefs.getUShort("mqtt_port", 0) == factory.mqttPort);
  ok &= (prefs.getString("mqtt_pass", "") == factory.mqttPass);
  ok &= (prefs.getString("portal_pass", "") == factory.portalPass);
  ok &= (prefs.getString("ca_pem", "") == factory.caCertPem);
  ok &= (prefs.getUChar("tls_mode", 0xFF) == tlsByte);
  ok &= (prefs.getUChar("data_mode", 0xFF) == modeByte);

  prefs.end();
  return ok;
}

bool ConfigStore::clearFactoryConfig() {
  Preferences prefs;
  if (!prefs.begin(kFactoryNamespace, false)) {
    return false;
  }
  bool ok = prefs.clear();
  prefs.end();
  return ok;
}

bool ConfigStore::saveAdcMask(uint8_t adcMask) {
  Preferences prefs;
  if (!prefs.begin(kFactoryNamespace, false)) {
    return false;
  }
  uint8_t masked = adcMask & MASK_ALL;
  bool ok = putUCharReliable(prefs, "adc_mask", masked);
  ok &= (prefs.getUChar("adc_mask", 0xFF) == masked);
  prefs.end();
  return ok;
}

uint64_t ConfigStore::loadSeq() {
  Preferences prefs;
  if (!prefs.begin(kSystemNamespace, true)) {
    return 0;
  }
  uint64_t seq = prefs.getULong64("seq", 0);
  prefs.end();
  return seq;
}

void ConfigStore::saveSeq(uint64_t seq) {
  Preferences prefs;
  if (!prefs.begin(kSystemNamespace, false)) {
    return;
  }
  prefs.putULong64("seq", seq);
  prefs.end();
}

}  // namespace aquacare
