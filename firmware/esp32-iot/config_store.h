#pragma once

#include <Arduino.h>
#include "protocol_contract.h"

namespace aquacare {

struct CustomerWifiConfig {
  String ssid;
  String pass;
};

struct FactoryConfig {
  bool provisioned = false;
  String mqttHost;
  uint16_t mqttPort = DEFAULT_MQTT_PORT;
  String mqttUser;  // Trống = dùng MAC (NFR-SEC-001)
  String mqttPass;
  String portalPass;  // Mật khẩu WiFi SoftAP riêng từng bo (8..63 ký tự WPA2)
  TlsMode tlsMode = TlsMode::VerifyCA;
  String caCertPem;   // Trống = dùng ISRG Root X1 nhúng trong firmware
  DataMode dataMode = DataMode::Uart;
  uint16_t telemetryIntervalSec = DEFAULT_TELEMETRY_INTERVAL_SEC;
  uint16_t heartbeatIntervalSec = DEFAULT_HEARTBEAT_INTERVAL_SEC;
  uint8_t adcMask = MASK_ALL;
};

struct DeviceConfig {
  CustomerWifiConfig wifi;
  FactoryConfig factory;
};

class ConfigStore {
 public:
  bool begin();
  void load(DeviceConfig& cfg);

  // Chỉ ghi / xóa phân vùng WiFi của khách ("aquacare-wifi"), không bao giờ đụng cài đặt xuất xưởng
  bool saveCustomerWifi(const CustomerWifiConfig& wifi);
  bool clearCustomerWifi();

  // Chỉ ghi / xóa phân vùng cài đặt xuất xưởng ("aquacare-fac")
  bool saveFactoryConfig(const FactoryConfig& factory);
  bool clearFactoryConfig();
  bool saveAdcMask(uint8_t adcMask);

  // Bộ đếm seq riêng trong "aquacare-sys"
  uint64_t loadSeq();
  void saveSeq(uint64_t seq);

  String generateRandomPortalPass();

  static void setDefaults(DeviceConfig& cfg);

 private:
  // Tất cả NVS namespace đều <= 15 ký tự theo giới hạn ESP-IDF
  static constexpr const char* kWifiNamespace = "aquacare-wifi";
  static constexpr const char* kFactoryNamespace = "aquacare-fac";
  static constexpr const char* kSystemNamespace = "aquacare-sys";
};

}  // namespace aquacare
