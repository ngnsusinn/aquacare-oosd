#pragma once

#include <Arduino.h>
#include <functional>
#include "config_store.h"
#include "portal_web.h"

namespace aquacare {

struct CliCallbacks {
  std::function<RuntimeStatus()> getStatus;
  std::function<bool(const CustomerWifiConfig&)> applyCustomerWifi;
  std::function<bool(const FactoryConfig&)> applyFactory;
  std::function<void(bool)> setAp;
  std::function<void()> triggerSimOnce;
  std::function<bool(const String&)> sendUartJson;
  std::function<void()> resetCustomerWifi;
  std::function<void()> factoryResetAll;
  std::function<void()> reboot;
};

class SerialCli {
 public:
  void begin(DeviceConfig* cfg, const CliCallbacks& cbs);
  void poll();
  void printHelp();
  void printStatus();

 private:
  static constexpr size_t kMaxLineLen = 512;

  DeviceConfig* cfg_ = nullptr;
  CliCallbacks cbs_;
  String lineBuf_;

  void executeLine(const String& rawLine);
  static int tokenize(const String& line, String tokens[], int maxTokens);
};

}  // namespace aquacare
