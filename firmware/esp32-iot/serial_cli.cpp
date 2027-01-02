#include "serial_cli.h"

#include "provisioning_logic.h"

namespace aquacare {

void SerialCli::begin(DeviceConfig* cfg, const CliCallbacks& cbs) {
  cfg_ = cfg;
  cbs_ = cbs;
  lineBuf_.reserve(256);
}

void SerialCli::poll() {
  while (Serial.available() > 0) {
    int ch = Serial.read();
    if (ch < 0) break;
    char c = static_cast<char>(ch);

    if (c == '\r') continue;
    if (c == '\n') {
      String cmd = lineBuf_;
      lineBuf_ = "";
      cmd.trim();
      if (!cmd.isEmpty()) {
        executeLine(cmd);
      }
      continue;
    }

    if (lineBuf_.length() < kMaxLineLen) {
      lineBuf_ += c;
    }
  }
}

int SerialCli::tokenize(const String& line, String tokens[], int maxTokens) {
  int count = 0;
  size_t i = 0;
  size_t n = line.length();

  while (i < n && count < maxTokens) {
    while (i < n && (line[i] == ' ' || line[i] == '\t')) ++i;
    if (i >= n) break;

    String tok;
    if (line[i] == '"' || line[i] == '\'') {
      char quote = line[i++];
      while (i < n && line[i] != quote) {
        if (line[i] == '\\' && i + 1 < n) {
          ++i;
        }
        tok += line[i++];
      }
      if (i < n && line[i] == quote) ++i;
    } else {
      while (i < n && line[i] != ' ' && line[i] != '\t') {
        tok += line[i++];
      }
    }
    tokens[count++] = tok;
  }
  return count;
}

void SerialCli::printHelp() {
  Serial.println(F("\n=== AquaCare ESP32-S3 USB Serial CLI ==="));
  Serial.println(F("  help                                                  - Show this command list"));
  Serial.println(F("  status                                                - Show device, WiFi, MQTT, LED, UART status"));
  Serial.println(F("  provision <host> <mqtt_pass> [portal_pass] [user] [port]"));
  Serial.println(F("                                                        - One-shot factory provisioning (TLS=ca, locked)"));
  Serial.println(F("  set portal-pass <pass>                                - Set SoftAP WiFi password (8..63 printable ASCII)"));
  Serial.println(F("  set mqtt <host> <port> [user] [pass]                  - Update factory MQTT settings"));
  Serial.println(F("  set ca-clear                                          - Clear custom CA PEM (use embedded ISRG Root X1)"));
  Serial.println(F("  set wifi <ssid> [pass]                                - Set customer WiFi credentials"));
  Serial.println(F("  set tls <ca|insecure|off>                             - Diagnostic TLS override (USB only)"));
  Serial.println(F("  set mode <uart|sim>                                   - Set data mode (uart=STM32, sim=test)"));
  Serial.println(F("  set interval <tel_sec> [hb_sec]                       - Set telemetry (1-3600s) & heartbeat (15-30s)"));
  Serial.println(F("  reset-wifi                                            - Clear customer WiFi only (keep factory config)"));
  Serial.println(F("  factory-reset confirm                                 - Erase ALL WiFi + factory + schedules (USB only)"));
  Serial.println(F("  ap <on|off>                                           - Start or stop SoftAP Captive Portal"));
  Serial.println(F("  sim-once                                              - Publish/buffer one simulated telemetry sample"));
  Serial.println(F("  uart-tx <json>                                        - Send raw JSON frame with CRC16 to STM32 UART1"));
  Serial.println(F("  reboot                                                - Restart ESP32-S3"));
  Serial.println(F("========================================"));
}

void SerialCli::printStatus() {
  if (!cfg_ || !cbs_.getStatus) return;
  RuntimeStatus st = cbs_.getStatus();
  const FactoryConfig& fac = cfg_->factory;
  const CustomerWifiConfig& wifi = cfg_->wifi;

  Serial.println(F("\n--- AquaCare Node Status ---"));
  Serial.printf("Firmware    : %s (%s)\n", FW_VERSION, BOARD_MODEL);
  Serial.printf("Chip        : %s rev %d | Flash: %u MB | PSRAM: %u MB (%s) | FreeHeap: %u B\n",
                ESP.getChipModel(),
                ESP.getChipRevision(),
                static_cast<unsigned>(ESP.getFlashChipSize() / (1024 * 1024)),
                static_cast<unsigned>(ESP.getPsramSize() / (1024 * 1024)),
                psramFound() ? "yes" : "no",
                static_cast<unsigned>(ESP.getFreeHeap()));
  Serial.printf("MAC         : %s (MQTT: %s)\n", st.macColon.c_str(), st.macCompact.c_str());
  Serial.printf("Provisioned : %s\n", fac.provisioned ? "YES" : "NO");
  Serial.printf("LED State   : %s (%s)\n",
                ledStateToStr(st.ledState),
                st.ledStateDetail.c_str());
  Serial.printf("Uptime      : %llu s | Time(UTC): %s (%s)\n",
                static_cast<unsigned long long>(st.uptimeSec),
                st.isoTime.c_str(),
                st.ntpSynced ? "NTP" : "chưa có giờ NTP");

  if (fac.portalPass.isEmpty()) {
    Serial.printf("SoftAP      : %s | SSID=%s | PASS=(unset) | IP=%s\n",
                  st.apActive ? "ON" : "OFF",
                  st.apSsid.c_str(),
                  st.apActive ? st.apIp.c_str() : "-");
  } else {
    Serial.printf("SoftAP      : %s | SSID=%s | PASS=SET (len=%u) | IP=%s\n",
                  st.apActive ? "ON" : "OFF",
                  st.apSsid.c_str(),
                  static_cast<unsigned>(fac.portalPass.length()),
                  st.apActive ? st.apIp.c_str() : "-");
  }

  Serial.printf("WiFi STA    : %s | SSID=%s | Pass=%s | IP=%s | RSSI=%ld dBm\n",
                st.wifiConnected ? "CONNECTED" : "DISCONNECTED",
                wifi.ssid.isEmpty() ? "(unset)" : wifi.ssid.c_str(),
                wifi.pass.isEmpty() ? "(empty)" : "***",
                st.wifiConnected ? st.wifiIp.c_str() : "-",
                static_cast<long>(st.rssi));
  Serial.printf("MQTT        : %s | %s:%u | TLS=%s | CA=%s | User=%s | Pass=%s\n",
                st.mqttConnected ? "CONNECTED" : "DISCONNECTED",
                fac.mqttHost.c_str(),
                fac.mqttPort,
                tlsModeToStr(fac.tlsMode),
                fac.caCertPem.isEmpty() ? "embedded ISRG Root X1" : "custom NVS PEM",
                fac.mqttUser.isEmpty() ? st.macCompact.c_str() : fac.mqttUser.c_str(),
                fac.mqttPass.isEmpty() ? "(empty)" : "***");
  if (!st.mqttConnected && !st.mqttLastDetail.isEmpty()) {
    Serial.printf("MQTT Info   : %s (err=%d rc=%d)\n",
                  st.mqttLastDetail.c_str(), st.mqttLastError, st.mqttReturnCode);
  }
  Serial.printf("Topics      : tel=%s | hb=%s | cmd=%s | ack=%s\n",
                topicTelemetry(st.macCompact).c_str(),
                topicHeartbeat(st.macCompact).c_str(),
                topicCommands(st.macCompact).c_str(),
                topicAck(st.macCompact).c_str());
  Serial.printf("Data Mode   : %s | adcMask=0x%X | telInt=%us | hbInt=%us | nextSeq=%llu\n",
                dataModeToStr(fac.dataMode),
                fac.adcMask,
                fac.telemetryIntervalSec,
                fac.heartbeatIntervalSec,
                static_cast<unsigned long long>(st.nextSeq));
  Serial.printf("Counters    : hb=%lu | tel=%lu | cmd=%lu | offlineBuf=%lu/%lu (overflow=%s)\n",
                static_cast<unsigned long>(st.txHeartbeatCount),
                static_cast<unsigned long>(st.txTelemetryCount),
                static_cast<unsigned long>(st.rxCommandCount),
                static_cast<unsigned long>(st.offlineBuffered),
                static_cast<unsigned long>(st.offlineCapacity),
                st.offlineOverflowed ? "yes" : "no");
  Serial.printf("UART1 STM32 : RX=GPIO%u TX=GPIO%u @ %lu | rxFrames=%lu crcErr=%lu txFrames=%lu\n",
                PIN_UART_STM_RX,
                PIN_UART_STM_TX,
                static_cast<unsigned long>(UART_STM_BAUD),
                static_cast<unsigned long>(st.uart.rxFrames),
                static_cast<unsigned long>(st.uart.rxCrcErrors),
                static_cast<unsigned long>(st.uart.txFrames));
  Serial.println(F("----------------------------"));
}

void SerialCli::executeLine(const String& rawLine) {
  if (!cfg_) return;

  // Special-case uart-tx so raw JSON keeps quotes intact
  if (rawLine.startsWith("uart-tx ")) {
    String payload = rawLine.substring(8);
    payload.trim();
    if (payload.isEmpty()) {
      Serial.println(F("[CLI] Usage: uart-tx <json>"));
      return;
    }
    bool ok = cbs_.sendUartJson && cbs_.sendUartJson(payload);
    Serial.printf("[CLI] uart-tx: %s\n", ok ? "OK" : "FAILED");
    return;
  }

  String tok[8];
  int argc = tokenize(rawLine, tok, 8);
  if (argc <= 0) return;

  String cmd = tok[0];
  cmd.toLowerCase();

  if (cmd == "help" || cmd == "?") {
    printHelp();
    return;
  }
  if (cmd == "status") {
    printStatus();
    return;
  }
  if (cmd == "reset-wifi") {
    Serial.println(F("[CLI] Clearing customer WiFi only (preserving all factory settings & schedules)..."));
    if (cbs_.resetCustomerWifi) cbs_.resetCustomerWifi();
    return;
  }
  if (cmd == "factory-reset") {
    if (argc < 2 || !tok[1].equalsIgnoreCase("confirm")) {
      Serial.println(F("[CLI] WARNING: This erases customer WiFi, factory provisioning, and relay schedules."));
      Serial.println(F("[CLI] Run 'factory-reset confirm' to proceed."));
      return;
    }
    Serial.println(F("[CLI] Executing full factory reset..."));
    if (cbs_.factoryResetAll) cbs_.factoryResetAll();
    return;
  }
  if (cmd == "reboot") {
    Serial.println(F("[CLI] Rebooting ESP32-S3..."));
    delay(100);
    if (cbs_.reboot) cbs_.reboot();
    return;
  }
  if (cmd == "sim-once") {
    if (cbs_.triggerSimOnce) cbs_.triggerSimOnce();
    return;
  }
  if (cmd == "ap") {
    if (argc < 2) {
      Serial.println(F("[CLI] Usage: ap <on|off>"));
      return;
    }
    String v = tok[1];
    v.toLowerCase();
    if (v == "on" || v == "1") {
      if (cbs_.setAp) cbs_.setAp(true);
    } else if (v == "off" || v == "0") {
      if (cbs_.setAp) cbs_.setAp(false);
    } else {
      Serial.println(F("[CLI] Usage: ap <on|off>"));
    }
    return;
  }

  if (cmd == "provision") {
    if (argc < 3) {
      Serial.println(F("[CLI] Usage: provision <mqtt_host> <mqtt_pass> [portal_pass] [mqtt_user] [mqtt_port]"));
      return;
    }
    String host = tok[1];
    host.trim();
    if (!isValidMqttHost(host.c_str())) {
      Serial.println(F("[CLI] Invalid mqtt_host (1..253 chars, [A-Za-z0-9.-], no leading/trailing . or -)."));
      return;
    }
    String mqttPass = tok[2];
    if (mqttPass.isEmpty()) {
      Serial.println(F("[CLI] mqtt_pass cannot be empty."));
      return;
    }

    FactoryConfig nextFac = cfg_->factory;
    nextFac.mqttHost = host;
    nextFac.mqttPass = mqttPass;
    nextFac.tlsMode = TlsMode::VerifyCA;

    if (argc >= 4 && !tok[3].isEmpty() && tok[3] != "-") {
      if (!isValidPortalPass(tok[3].c_str())) {
        Serial.println(F("[CLI] Invalid portal_pass (must be 8..63 printable ASCII chars)."));
        return;
      }
      nextFac.portalPass = tok[3];
    } else if (!isValidPortalPass(nextFac.portalPass.c_str())) {
      Serial.println(F("[CLI] No valid existing portal_pass; supply one (8..63 printable ASCII chars)."));
      return;
    }

    if (argc >= 5) {
      nextFac.mqttUser = (tok[4] == "-") ? "" : tok[4];
      nextFac.mqttUser.trim();
    }
    if (argc >= 6) {
      int port = tok[5].toInt();
      if (port < 1 || port > 65535) {
        Serial.println(F("[CLI] Invalid mqtt_port (1..65535)."));
        return;
      }
      nextFac.mqttPort = static_cast<uint16_t>(port);
    } else {
      nextFac.mqttPort = DEFAULT_MQTT_PORT;
    }

    nextFac.provisioned = true;
    if (cbs_.applyFactory && cbs_.applyFactory(nextFac)) {
      Serial.printf("[CLI] Factory provisioned: %s:%u | tls=ca | user='%s' | mqttPass=*** | portalPass=SET (len=%u)\n",
                    nextFac.mqttHost.c_str(),
                    nextFac.mqttPort,
                    nextFac.mqttUser.isEmpty() ? "(MAC)" : nextFac.mqttUser.c_str(),
                    static_cast<unsigned>(nextFac.portalPass.length()));
    } else {
      Serial.println(F("[CLI] Failed to save factory provisioning to NVS."));
    }
    return;
  }

  if (cmd == "set") {
    if (argc < 2) {
      Serial.println(F("[CLI] Missing arguments. Type 'help' for usage."));
      return;
    }
    String sub = tok[1];
    sub.toLowerCase();

    if (sub == "ca-clear") {
      FactoryConfig nextFac = cfg_->factory;
      nextFac.caCertPem = "";
      if (cbs_.applyFactory && cbs_.applyFactory(nextFac)) {
        Serial.println(F("[CLI] Cleared custom CA PEM override; using embedded ISRG Root X1."));
      } else {
        Serial.println(F("[CLI] Failed to clear custom CA PEM."));
      }
      return;
    }

    if (argc < 3) {
      Serial.println(F("[CLI] Missing arguments. Type 'help' for usage."));
      return;
    }

    if (sub == "portal-pass") {
      if (!isValidPortalPass(tok[2].c_str())) {
        Serial.println(F("[CLI] Invalid portal-pass: must be 8..63 printable ASCII chars."));
        return;
      }
      FactoryConfig nextFac = cfg_->factory;
      nextFac.portalPass = tok[2];
      if (cbs_.applyFactory && cbs_.applyFactory(nextFac)) {
        Serial.printf("[CLI] Saved SoftAP portal-pass: SET (len=%u)\n",
                      static_cast<unsigned>(nextFac.portalPass.length()));
      } else {
        Serial.println(F("[CLI] Failed to save portal-pass."));
      }
      return;
    }

    if (sub == "wifi") {
      String ssid = tok[2];
      ssid.trim();
      if (!isValidWifiSsid(ssid.c_str())) {
        Serial.println(F("[CLI] Invalid WiFi SSID (1..32 chars, no control chars)."));
        return;
      }
      CustomerWifiConfig nextWifi;
      nextWifi.ssid = ssid;
      nextWifi.pass = (argc >= 4) ? tok[3] : "";
      if (!isValidWifiPass(nextWifi.pass.c_str())) {
        Serial.println(F("[CLI] Invalid WiFi password (max 64 chars, no control chars)."));
        return;
      }
      if (cbs_.applyCustomerWifi && cbs_.applyCustomerWifi(nextWifi)) {
        Serial.printf("[CLI] Saved customer WiFi SSID='%s' (pass=%s)\n",
                      nextWifi.ssid.c_str(),
                      nextWifi.pass.isEmpty() ? "(empty)" : "***");
      } else {
        Serial.println(F("[CLI] Failed to save customer WiFi config."));
      }
      return;
    }

    FactoryConfig nextFac = cfg_->factory;

    if (sub == "mqtt") {
      if (argc < 4) {
        Serial.println(F("[CLI] Usage: set mqtt <host> <port> [user] [pass]"));
        return;
      }
      String host = tok[2];
      host.trim();
      if (!isValidMqttHost(host.c_str())) {
        Serial.println(F("[CLI] Invalid mqtt_host."));
        return;
      }
      int port = tok[3].toInt();
      if (port < 1 || port > 65535) {
        Serial.println(F("[CLI] Invalid port (1..65535)."));
        return;
      }
      nextFac.mqttHost = host;
      nextFac.mqttPort = static_cast<uint16_t>(port);
      if (argc >= 5) {
        nextFac.mqttUser = (tok[4] == "-") ? "" : tok[4];
        nextFac.mqttUser.trim();
      }
      if (argc >= 6) {
        nextFac.mqttPass = tok[5];
      }
      if (!nextFac.mqttHost.isEmpty() &&
          !nextFac.mqttPass.isEmpty() &&
          isValidPortalPass(nextFac.portalPass.c_str())) {
        nextFac.provisioned = true;
      }
      if (cbs_.applyFactory && cbs_.applyFactory(nextFac)) {
        Serial.printf("[CLI] Saved MQTT %s:%u | user='%s' | pass=%s | provisioned=%s\n",
                      nextFac.mqttHost.c_str(),
                      nextFac.mqttPort,
                      nextFac.mqttUser.isEmpty() ? "(MAC)" : nextFac.mqttUser.c_str(),
                      nextFac.mqttPass.isEmpty() ? "(empty)" : "***",
                      nextFac.provisioned ? "YES" : "NO");
      } else {
        Serial.println(F("[CLI] Failed to save MQTT config."));
      }
      return;
    }

    if (sub == "tls") {
      TlsMode tm = nextFac.tlsMode;
      if (!parseTlsMode(tok[2], tm)) {
        Serial.println(F("[CLI] Invalid TLS mode. Use: ca | insecure | off"));
        return;
      }
      if (tm == TlsMode::Insecure || tm == TlsMode::Off) {
        Serial.println(F("=================================================================="));
        Serial.println(F("[CLI] WARNING: Disabling TLS certificate verification is INSECURE!"));
        Serial.println(F("[CLI] Use ONLY for local USB diagnostics. Restore 'set tls ca' before shipping."));
        Serial.println(F("=================================================================="));
      }
      nextFac.tlsMode = tm;
      if (cbs_.applyFactory && cbs_.applyFactory(nextFac)) {
        Serial.printf("[CLI] Saved TLS mode=%s\n", tlsModeToStr(tm));
      }
      return;
    }

    if (sub == "mode") {
      DataMode dm = nextFac.dataMode;
      if (!parseDataMode(tok[2], dm)) {
        Serial.println(F("[CLI] Invalid data mode. Use: uart | sim"));
        return;
      }
      nextFac.dataMode = dm;
      if (cbs_.applyFactory && cbs_.applyFactory(nextFac)) {
        Serial.printf("[CLI] Saved data mode=%s\n", dataModeToStr(dm));
      }
      return;
    }

    if (sub == "interval") {
      int tel = tok[2].toInt();
      if (tel < 1 || tel > 3600) {
        Serial.println(F("[CLI] Telemetry interval must be 1..3600 sec."));
        return;
      }
      nextFac.telemetryIntervalSec = static_cast<uint16_t>(tel);
      if (argc >= 4) {
        int hb = tok[3].toInt();
        if (hb < MIN_HEARTBEAT_INTERVAL_SEC || hb > MAX_HEARTBEAT_INTERVAL_SEC) {
          Serial.printf("[CLI] Heartbeat interval must be %u..%u sec (asyncapi.yaml).\n",
                        MIN_HEARTBEAT_INTERVAL_SEC, MAX_HEARTBEAT_INTERVAL_SEC);
          return;
        }
        nextFac.heartbeatIntervalSec = static_cast<uint16_t>(hb);
      }
      if (cbs_.applyFactory && cbs_.applyFactory(nextFac)) {
        Serial.printf("[CLI] Saved intervals: telemetry=%us heartbeat=%us\n",
                      nextFac.telemetryIntervalSec, nextFac.heartbeatIntervalSec);
      }
      return;
    }

    Serial.printf("[CLI] Unknown setting '%s'. Type 'help'.\n", sub.c_str());
    return;
  }

  Serial.printf("[CLI] Unknown command '%s'. Type 'help'.\n", cmd.c_str());
}

}  // namespace aquacare
