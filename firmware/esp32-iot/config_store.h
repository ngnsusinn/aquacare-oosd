#pragma once

#include <Arduino.h>
#include "protocol_contract.h"

namespace aquacare {

inline bool validBroker(const String& host) {
  int dot = host.lastIndexOf('.');
  if (dot < 1 || host.length() > 253 || !isAlpha(host[dot + 1])) return false;
  int len = 0;
  for (size_t i = 0; i < host.length(); ++i) {
    char c = host[i];
    if (c == '.') {
      if (!len || host[i - 1] == '-') return false;
      len = 0;
    } else if ((!isAlphaNumeric(c) && !(len && c == '-')) || ++len > 63) {
      return false;
    }
  }
  return len && !host.endsWith("-");
}

struct DeviceConfig {
  String wifiSsid;
  String wifiPass;
  String mqttHost;
  uint16_t mqttPort;
  String mqttUser;  // Trống = dùng MAC (NFR-SEC-001)
  String mqttPass;
  TlsMode tlsMode;

  DataMode dataMode;
  uint16_t telemetryIntervalSec;
  uint16_t heartbeatIntervalSec;
  uint8_t adcMask;
};

class ConfigStore {
 public:
  bool begin();
  void load(DeviceConfig& cfg);
  bool save(const DeviceConfig& cfg);
  bool resetWifi();
  bool saveWifi(const String& ssid, const String& pass);

  uint64_t loadSeq();
  void saveSeq(uint64_t seq);

  // Mật khẩu trang cài đặt, sinh ngẫu nhiên một lần cho mỗi bo và không mất khi reset cấu hình
  String loadOrCreatePortalPass();

  static void setDefaults(DeviceConfig& cfg);

 private:
  static constexpr const char* kNamespace = "aquacare";
  static constexpr const char* kSystemNamespace = "aquacare-sys";
};

}  // namespace aquacare
