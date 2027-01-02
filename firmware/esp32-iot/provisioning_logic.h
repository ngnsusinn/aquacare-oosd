#pragma once

#include <cstddef>
#include <cstdint>
#include <cstring>

namespace aquacare {

enum class DeviceLedState : uint8_t {
  WaitingWifi = 0,
  Connecting = 1,
  Online = 2,
  Error = 3
};

enum class WifiErrorKind : uint8_t {
  None = 0,
  AuthFailed = 1,
  SsidNotFound = 2,
  Other = 3
};

enum class MqttErrorKind : uint8_t {
  None = 0,
  TlsCertFailed = 1,
  AuthRejected = 2,
  NetworkOrNoInternet = 3,
  Unprovisioned = 4
};

struct LedStateInput {
  bool factoryProvisioned = false;
  bool hasWifiSsid = false;
  bool apActive = false;
  bool wifiConnected = false;
  bool mqttConnected = false;
  WifiErrorKind wifiError = WifiErrorKind::None;
  MqttErrorKind mqttError = MqttErrorKind::None;
  uint8_t mqttConsecutiveFailures = 0;
};

constexpr uint8_t kMqttErrorThreshold = 2;

inline DeviceLedState computeLedState(const LedStateInput& in) {
  if (in.wifiConnected && in.mqttConnected) {
    return DeviceLedState::Online;
  }
  if (!in.hasWifiSsid) {
    return DeviceLedState::WaitingWifi;
  }
  if (!in.factoryProvisioned) {
    return DeviceLedState::Error;
  }
  if (in.wifiError == WifiErrorKind::AuthFailed ||
      in.wifiError == WifiErrorKind::SsidNotFound) {
    return DeviceLedState::Error;
  }
  if (in.mqttError == MqttErrorKind::TlsCertFailed ||
      in.mqttError == MqttErrorKind::AuthRejected ||
      in.mqttError == MqttErrorKind::Unprovisioned) {
    return DeviceLedState::Error;
  }
  if (in.mqttError == MqttErrorKind::NetworkOrNoInternet &&
      in.mqttConsecutiveFailures >= kMqttErrorThreshold) {
    return DeviceLedState::Error;
  }
  return DeviceLedState::Connecting;
}

inline const char* ledStateToStr(DeviceLedState s) {
  switch (s) {
    case DeviceLedState::WaitingWifi: return "waiting_wifi";
    case DeviceLedState::Connecting:  return "connecting";
    case DeviceLedState::Online:      return "online";
    case DeviceLedState::Error:       return "error";
  }
  return "error";
}

inline const char* ledStateViLabel(DeviceLedState s) {
  switch (s) {
    case DeviceLedState::WaitingWifi: return "Chờ cài WiFi";
    case DeviceLedState::Connecting:  return "Đang kết nối";
    case DeviceLedState::Online:      return "Đã kết nối";
    case DeviceLedState::Error:       return "Lỗi kết nối";
  }
  return "Lỗi kết nối";
}

// Maps ESP-IDF wifi_err_reason_t (WIFI_REASON_*) numeric codes to WifiErrorKind
inline WifiErrorKind classifyWifiDisconnectReason(uint8_t reason) {
  switch (reason) {
    case 0:
      return WifiErrorKind::None;
    case 2:    // WIFI_REASON_AUTH_EXPIRE
    case 4:    // WIFI_REASON_ASSOC_EXPIRE
    case 14:   // WIFI_REASON_MIC_FAILURE
    case 15:   // WIFI_REASON_4WAY_HANDSHAKE_TIMEOUT
    case 20:   // WIFI_REASON_AKMP_INVALID
    case 202:  // WIFI_REASON_AUTH_FAIL
    case 204:  // WIFI_REASON_HANDSHAKE_TIMEOUT
      return WifiErrorKind::AuthFailed;
    case 201:  // WIFI_REASON_NO_AP_FOUND
      return WifiErrorKind::SsidNotFound;
    default:
      return WifiErrorKind::Other;
  }
}

namespace detail {

inline bool isAsciiSpace(char c) {
  return c == ' ' || c == '\t' || c == '\r' || c == '\n';
}

inline char toAsciiLower(char c) {
  return (c >= 'A' && c <= 'Z') ? static_cast<char>(c + ('a' - 'A')) : c;
}

inline void trimBounds(const char* s, size_t& start, size_t& len) {
  if (!s) {
    start = 0;
    len = 0;
    return;
  }
  size_t rawLen = std::strlen(s);
  size_t a = 0;
  while (a < rawLen && isAsciiSpace(s[a])) {
    ++a;
  }
  size_t b = rawLen;
  while (b > a && isAsciiSpace(s[b - 1])) {
    --b;
  }
  start = a;
  len = b - a;
}

inline bool equalsIgnoreCaseN(const char* a, const char* b, size_t len) {
  for (size_t i = 0; i < len; ++i) {
    if (toAsciiLower(a[i]) != toAsciiLower(b[i])) {
      return false;
    }
  }
  return true;
}

inline bool matchHostOrPort80(const char* candidate, size_t candLen,
                              const char* expected, size_t expLen) {
  if (candLen == expLen) {
    return equalsIgnoreCaseN(candidate, expected, expLen);
  }
  if (candLen == expLen + 3) {
    return equalsIgnoreCaseN(candidate, expected, expLen) &&
           candidate[expLen] == ':' &&
           candidate[expLen + 1] == '8' &&
           candidate[expLen + 2] == '0';
  }
  return false;
}

}  // namespace detail

inline bool isValidMqttHost(const char* host) {
  if (!host) return false;
  size_t len = std::strlen(host);
  if (len < 1 || len > 253) return false;
  if (host[0] == '.' || host[len - 1] == '.') {
    return false;
  }
  size_t labelLen = 0;
  for (size_t i = 0; i < len; ++i) {
    unsigned char uc = static_cast<unsigned char>(host[i]);
    if (uc == '.') {
      if (labelLen == 0 || labelLen > 63 || host[i - 1] == '-') {
        return false;
      }
      labelLen = 0;
      continue;
    }
    bool ok = (uc >= 'A' && uc <= 'Z') ||
              (uc >= 'a' && uc <= 'z') ||
              (uc >= '0' && uc <= '9') ||
              uc == '-';
    if (!ok) return false;
    if (labelLen == 0 && uc == '-') {
      return false;
    }
    labelLen++;
    if (labelLen > 63) {
      return false;
    }
  }
  if (labelLen == 0 || labelLen > 63 || host[len - 1] == '-') {
    return false;
  }
  return true;
}

inline bool isValidPortalPass(const char* pass) {
  if (!pass) return false;
  size_t len = std::strlen(pass);
  if (len < 8 || len > 63) return false;
  for (size_t i = 0; i < len; ++i) {
    unsigned char uc = static_cast<unsigned char>(pass[i]);
    if (uc < 0x20 || uc > 0x7E) return false;
  }
  return true;
}

inline bool isValidWifiSsid(const char* ssid) {
  if (!ssid) return false;
  size_t len = std::strlen(ssid);
  if (len < 1 || len > 32) return false;
  for (size_t i = 0; i < len; ++i) {
    unsigned char uc = static_cast<unsigned char>(ssid[i]);
    if (uc < 0x20 || uc == 0x7F) return false;
  }
  return true;
}

// Empty allowed for open WiFi; WPA2-PSK allows up to 63 ASCII chars or 64 hex chars
inline bool isValidWifiPass(const char* pass) {
  if (!pass) return true;
  size_t len = std::strlen(pass);
  if (len == 0) return true;
  if (len > 64) return false;
  for (size_t i = 0; i < len; ++i) {
    unsigned char uc = static_cast<unsigned char>(pass[i]);
    if (uc < 0x20 || uc == 0x7F) return false;
  }
  return true;
}

// Empty allowed (= use embedded ISRG Root X1); otherwise require valid PEM header/footer within NVS limit
inline bool isValidCaPemFormat(const char* pem) {
  if (!pem) return true;
  size_t len = std::strlen(pem);
  if (len == 0) return true;
  if (len > 3500) return false;
  const char* beginMarker = std::strstr(pem, "-----BEGIN CERTIFICATE-----");
  if (!beginMarker) return false;
  const char* endMarker = std::strstr(beginMarker + 27, "-----END CERTIFICATE-----");
  return endMarker != nullptr;
}

// Real mbedTLS error codes are negative <= -0x0080 (e.g. X509 -0x2700, PEM -0x2180, SSL -0x7780).
// WiFiClientSecure::_lastError uses -1 for TCP connect failure and positive fd (>0) on prior success.
inline bool isMbedTlsHandshakeError(int tlsErrorCode) {
  return tlsErrorCode <= -0x0080;
}

inline bool isSoftApHostMatch(const char* hostHeader, const char* apIp) {
  size_t hStart = 0, hLen = 0;
  size_t aStart = 0, aLen = 0;
  detail::trimBounds(hostHeader, hStart, hLen);
  detail::trimBounds(apIp, aStart, aLen);
  if (hLen == 0 || aLen == 0) return false;
  return detail::matchHostOrPort80(hostHeader + hStart, hLen, apIp + aStart, aLen);
}

inline bool isOriginAllowedForHost(const char* originHeader, const char* expectedHost) {
  size_t oStart = 0, oLen = 0;
  detail::trimBounds(originHeader, oStart, oLen);
  if (oLen == 0) return true;

  size_t eStart = 0, eLen = 0;
  detail::trimBounds(expectedHost, eStart, eLen);
  if (eLen == 0) return false;

  const char* exp = expectedHost + eStart;
  if (eLen > 3 && exp[eLen - 3] == ':' && exp[eLen - 2] == '8' && exp[eLen - 1] == '0') {
    eLen -= 3;
  }
  if (eLen == 0) return false;

  constexpr size_t kSchemeLen = 7;  // "http://"
  if (oLen <= kSchemeLen) return false;
  const char* orig = originHeader + oStart;
  if (!detail::equalsIgnoreCaseN(orig, "http://", kSchemeLen)) {
    return false;
  }
  return detail::matchHostOrPort80(orig + kSchemeLen, oLen - kSchemeLen, exp, eLen);
}

inline bool isFactoryWebAllowed(bool factoryProvisioned, bool fromSoftAp) {
  return !factoryProvisioned && fromSoftAp;
}

}  // namespace aquacare
