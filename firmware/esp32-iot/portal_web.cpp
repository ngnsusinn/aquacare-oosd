#include "portal_web.h"

#include <WiFi.h>

namespace aquacare {

namespace {
const IPAddress kApIp(192, 168, 4, 1);

const IPAddress kApGateway(192, 168, 4, 1);
const IPAddress kApSubnet(255, 255, 255, 0);

}

bool PortalWeb::fromAp() {
  if (apActive_ && server_.client().localIP() == kApIp) {
    lastActivityMs_ = millis();
    server_.sendHeader("Cache-Control", "no-store");
    return true;
  }
  server_.send(403);
  return false;
}

void PortalWeb::begin(const String& ssid, const String& pass, WifiSave save) {
  apSsid_ = ssid;
  portalPass_ = pass;
  save_ = save;
  server_.on("/", HTTP_GET, [this]() {
    if (!fromAp()) return;
    server_.send(200, "text/html; charset=utf-8", R"HTML(<!doctype html>
<html lang="vi"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>AquaCare · WiFi</title>
<style>body{background:#edf7f6;color:#103944;font:17px system-ui;margin:8vh auto;padding:16px;max-width:400px}
form{background:white;padding:24px;border-radius:20px}input,button{display:block;width:100%;box-sizing:border-box;
padding:14px;border:1px solid #aaccca;border-radius:10px;font:inherit;margin:6px 0 20px}
button{background:#006e68;color:white;margin-bottom:0}</style>
<form method="post" action="/save"><h2>AquaCare</h2><p>Nhập thông tin WiFi 2,4 GHz tại nhà.</p>
<label>Tên WiFi<input name="ssid" required maxlength="32" autocapitalize="none" spellcheck="false"></label>
<label>Mật khẩu<input type="password" name="pass" maxlength="63" autocomplete="new-password"></label>
<button>Kết nối</button></form></html>)HTML");
  });
  server_.on("/save", HTTP_POST, [this]() {
    if (!fromAp()) return;
    String ssid = server_.arg("ssid"), pass = server_.arg("pass");
    const char* type = "text/plain; charset=utf-8";
    if (server_.hostHeader() != kApIp.toString() || server_.args() != 2 ||
        !server_.hasArg("pass") || ssid.isEmpty() || ssid.length() > 32 ||
        (!pass.isEmpty() && pass.length() < 8) || pass.length() > 63) {
      server_.send(400, type, "Kiểm tra tên WiFi và mật khẩu (8–63 byte hoặc để trống cho mạng mở).");
    } else if (!save_(ssid, pass)) {
      server_.send(500, type, "Không lưu được WiFi. Vui lòng thử lại.");
    } else {
      server_.send(200, type, "Đã lưu. Chờ đèn xanh lá. Nếu đèn đỏ, quay lại và nhập lại WiFi.");
    }
  });
  server_.onNotFound([this]() {
    if (!fromAp()) return;
    server_.sendHeader("Location", "http://192.168.4.1/");
    server_.send(303);
  });
}

void PortalWeb::ensureServerStarted() {
  if (!serverStarted_) {
    server_.begin();
    serverStarted_ = true;
  }
}

void PortalWeb::startAp() {
  if (apActive_ || portalPass_.length() < 8) return;

  wifi_mode_t cur = WiFi.getMode();
  if (cur == WIFI_STA || cur == WIFI_AP_STA) {
    WiFi.mode(WIFI_AP_STA);
  } else {
    WiFi.mode(WIFI_AP);
  }
  if (!WiFi.softAP(apSsid_.c_str(), portalPass_.c_str())) {
    Serial.println(F("[PORTAL] Không bật được SoftAP."));
    return;
  }
  delay(100);
  WiFi.softAPConfig(kApIp, kApGateway, kApSubnet);

  dns_.setErrorReplyCode(DNSReplyCode::NoError);
  dns_.start(53, "*", kApIp);
  apActive_ = true;
  lastActivityMs_ = millis();
  ensureServerStarted();

  Serial.printf("[PORTAL] SoftAP started: SSID=%s PASS=%s IP=%s (http://%s/)\n",
                apSsid_.c_str(),
                portalPass_.c_str(),
                WiFi.softAPIP().toString().c_str(),
                WiFi.softAPIP().toString().c_str());
}

void PortalWeb::stopAp() {
  if (!apActive_) return;
  dns_.stop();
  server_.stop();
  serverStarted_ = false;
  WiFi.softAPdisconnect(true);
  if (WiFi.getMode() == WIFI_AP_STA) {
    WiFi.mode(WIFI_STA);
  }
  apActive_ = false;
  Serial.println("[PORTAL] SoftAP stopped.");
}

String PortalWeb::apIp() const {
  return apActive_ ? WiFi.softAPIP().toString() : "";
}

void PortalWeb::poll() {
  if (apActive_) {
    dns_.processNextRequest();
  }
  if (serverStarted_) {
    server_.handleClient();
  }
}

}  // namespace aquacare
