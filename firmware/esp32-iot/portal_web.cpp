#include "portal_web.h"

#include <ArduinoJson.h>
#include <WiFi.h>
#include <algorithm>
#include <vector>

namespace aquacare {

namespace {
const IPAddress kApIp(192, 168, 4, 1);
const IPAddress kApGateway(192, 168, 4, 1);
const IPAddress kApSubnet(255, 255, 255, 0);
constexpr const char* kPortalUser = "admin";
constexpr const char* kFactoryLockedMsg =
    "Mạch đã hoàn tất cài đặt xuất xưởng. Chỉ có thể thay đổi qua cáp USB.";

// Inline AquaCare wave favicon (100% offline)
static const char kFaviconLink[] PROGMEM =
    "<link rel=\"icon\" type=\"image/svg+xml\" href=\"data:image/svg+xml,"
    "%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 32 32'%3E"
    "%3Crect width='32' height='32' rx='9' fill='%2322b7ad'/%3E"
    "%3Cpath d='M5 11c2.7 0 2.7-2.6 5.4-2.6s2.7 2.6 5.4 2.6 2.7-2.6 7.2-2.6"
    "M5 16.5c2.7 0 2.7-2.6 5.4-2.6s2.7 2.6 5.4 2.6 2.7-2.6 7.2-2.6"
    "M5 22c2.7 0 2.7-2.6 5.4-2.6s2.7 2.6 5.4 2.6 2.7-2.6 7.2-2.6' "
    "fill='none' stroke='%23082f39' stroke-width='2.1' stroke-linecap='round'/%3E%3C/svg%3E\">";

static const char kBrandWaveSvg[] PROGMEM =
    "<svg width=\"22\" height=\"22\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" "
    "stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\">"
    "<path d=\"M2 8c3 0 3-3 6-3s3 3 6 3 3-3 8-3M2 14c3 0 3-3 6-3s3 3 6 3 3-3 8-3M2 20c3 0 3-3 6-3s3 3 6 3 3-3 8-3\"/>"
    "</svg>";

static const char kAquaCareCss[] PROGMEM = R"rawliteral(
:root{
  font-family:Inter,"Segoe UI",-apple-system,BlinkMacSystemFont,Arial,sans-serif;
  color:#17313b;
  background:#f3f7f9;
  --bg:#f3f7f9;
  --surface:#ffffff;
  --surface-soft:#eef4f7;
  --surface-tint:#f8fdfc;
  --ink:#17313b;
  --muted:#607680;
  --muted-2:#516977;
  --accent:#087f83;
  --accent-hover:#065d62;
  --accent-soft:#e3f3f1;
  --brand-mark:#22b7ad;
  --brand-ink:#082f39;
  --border:#dce7eb;
  --input-border:#9fbbc1;
  --focus:#23aeb5;
  --mono:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;
}
*{box-sizing:border-box}
body{margin:0;min-height:100vh;background:var(--bg);color:var(--ink);display:flex;flex-direction:column}
button,a{-webkit-tap-highlight-color:transparent}
button,input,select,textarea{font:inherit}
button{cursor:pointer}
a{color:var(--accent);text-decoration:none}
a:hover{text-decoration:underline}
a:focus-visible,button:focus-visible,input:focus-visible,select:focus-visible,textarea:focus-visible{
  outline:3px solid var(--focus);outline-offset:2px
}

.app-header{background:var(--surface);border-bottom:1px solid var(--border);position:sticky;top:0;z-index:10}
.header-inner{
  max-width:680px;margin:0 auto;min-height:62px;padding:10px 16px;
  display:flex;align-items:center;justify-content:space-between;gap:12px
}
.brand{display:flex;align-items:center;gap:10px;color:var(--ink);text-decoration:none;min-width:0}
.brand:hover{text-decoration:none}
.brand-symbol{
  display:grid;place-items:center;width:38px;height:38px;flex-shrink:0;
  border-radius:11px;background:var(--brand-mark);color:var(--brand-ink)
}
.brand-text{display:flex;flex-direction:column;gap:2px;min-width:0}
.brand-text strong{font-size:19px;line-height:1.1;letter-spacing:-.4px;color:var(--ink)}
.brand-text small{font-size:9px;font-weight:700;letter-spacing:1.1px;color:var(--muted)}

.ph-badge{
  display:inline-flex;align-items:center;gap:7px;
  background:#edf3f8;color:#435975;font-size:12px;font-weight:600;
  padding:6px 12px;border-radius:100px;white-space:nowrap
}
.ph-badge::before{content:"";width:8px;height:8px;background:currentColor;border-radius:50%;flex-shrink:0}
.ph-badge.online{background:#ddf8ee;color:#07654a}
.ph-badge.online::before{background:#09976a;box-shadow:0 0 0 3px #0fb38326}
.ph-badge.connecting{background:#fff2db;color:#7b4a00}
.ph-badge.connecting::before{background:#d97706}
.ph-badge.waiting{background:#e3f1ff;color:#0b4f8a}
.ph-badge.waiting::before{background:#2563eb}
.ph-badge.error{background:#ffebe7;color:#a0321e}
.ph-badge.error::before{background:#dc2626}

.main{flex:1;width:100%;max-width:680px;margin:0 auto;padding:20px 16px 28px}
.hero-card{
  border-radius:18px;padding:20px 22px;margin-bottom:16px;color:#fff;
  background:radial-gradient(ellipse at 98% 0%,#25aca2,transparent 62%),linear-gradient(120deg,#103d4c,#087c7f);
  box-shadow:0 10px 24px #103d4c18
}
.hero-kicker{font-size:10px;letter-spacing:1.4px;color:#c9f3ed;font-weight:700;text-transform:uppercase}
.hero-card h1{font-size:22px;margin:8px 0 6px;letter-spacing:-.4px;line-height:1.25}
.hero-card p{margin:0 0 12px;color:#d6eff1;font-size:13.5px;line-height:1.5}
.hero-tags{display:flex;flex-wrap:wrap;gap:8px}
.hero-tag{
  display:inline-block;background:#ffffff1a;border:1px solid #ffffff35;
  border-radius:7px;padding:4px 10px;font-size:12px;color:#f1fbfb;font-family:var(--mono)
}

.notice-24g{
  display:flex;align-items:flex-start;gap:12px;padding:14px 16px;margin-bottom:16px;
  border-radius:14px;background:#fff8e6;border:1px solid #f0cf85;color:#6b4100
}
.notice-24g strong{display:block;font-size:14px;margin-bottom:3px;color:#5c3700}
.notice-24g p{margin:0;font-size:12.5px;line-height:1.5}
.notice-badge{
  display:grid;place-items:center;min-width:44px;height:28px;padding:0 8px;
  border-radius:8px;background:#f59e0b;color:#fff;font-size:12px;font-weight:800;flex-shrink:0
}

.card{
  background:var(--surface);border:1px solid var(--border);
  border-radius:18px;padding:20px;margin-bottom:16px;
  box-shadow:0 10px 28px #1538530a
}
.card h2{font-size:17px;margin:0 0 4px;letter-spacing:-.2px}
.card-sub{margin:0 0 16px;font-size:13px;color:var(--muted);line-height:1.45}

.stat-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
.stat-item{
  background:var(--surface-tint);border:1px solid var(--border);
  border-radius:12px;padding:11px 13px;min-width:0
}
.stat-label{font-size:10.5px;font-weight:700;letter-spacing:.6px;text-transform:uppercase;color:var(--muted);margin-bottom:4px}
.stat-value{font-size:13px;font-weight:600;color:var(--ink);font-family:var(--mono);word-break:break-word}
.stat-sub{font-size:12px;color:var(--muted-2);margin-top:3px;word-break:break-word}

.form-grid{display:grid;gap:14px}
.row{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px}
.field{min-width:0}
.field label{display:block;font-size:13px;font-weight:600;color:var(--ink);margin-bottom:6px}
.field input,.field select,.field textarea{
  display:block;width:100%;padding:11px 12px;border-radius:10px;
  border:1px solid var(--input-border);background:var(--surface);color:var(--ink);
  font-size:15px;line-height:1.4
}
.field input:focus,.field select:focus,.field textarea:focus{
  border-color:var(--accent);box-shadow:0 0 0 3px #23aeb533;outline:none
}
.field textarea{font-family:var(--mono);font-size:12px;min-height:92px;resize:vertical}
.pass-wrap{position:relative;display:flex;gap:8px}
.pass-wrap input{flex:1}
.btn-eye{
  padding:0 12px;border-radius:10px;border:1px solid var(--input-border);
  background:var(--surface-soft);color:var(--ink);font-size:13px;font-weight:600;white-space:nowrap
}
.hint{font-size:12px;color:var(--muted);margin-top:5px;line-height:1.5}
.hint code{font-family:var(--mono);font-size:11.5px;background:#eef4f7;padding:1px 5px;border-radius:4px}
.check-row{
  display:inline-flex;align-items:center;gap:8px;margin-top:8px;
  font-size:13px;color:var(--muted-2);cursor:pointer;user-select:none
}
.check-row input[type="checkbox"]{width:16px;height:16px;margin:0;accent-color:var(--accent)}

.scan-bar{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;margin-bottom:10px}
.scan-list{display:grid;gap:7px;margin-top:8px}
.scan-item{
  display:flex;align-items:center;justify-content:space-between;gap:10px;width:100%;
  text-align:left;padding:10px 12px;border-radius:10px;border:1px solid var(--border);
  background:var(--surface-tint);color:var(--ink);font-size:13.5px;font-weight:600
}
.scan-item:hover{border-color:var(--accent);background:var(--accent-soft)}
.scan-meta{font-size:12px;font-weight:500;color:var(--muted);font-family:var(--mono);white-space:nowrap}

.btn-bar{display:flex;flex-wrap:wrap;gap:10px;align-items:center;margin-top:16px}
.btn{
  display:inline-flex;align-items:center;justify-content:center;gap:8px;
  padding:12px 18px;border-radius:11px;font-size:14.5px;font-weight:600;
  border:1px solid transparent;text-decoration:none
}
.btn:hover{text-decoration:none}
.btn-pri{background:var(--accent);color:#fff}
.btn-pri:hover{background:var(--accent-hover)}
.btn-warn{background:#fff2db;color:#7b4a00;border-color:#e6c688}
.btn-dan{background:#dc2626;color:#fff}
.btn-soft{background:#edf4f6;color:#254b55;border-color:#c5d9dd}
.btn-full{width:100%}

.app-footer{
  display:flex;justify-content:space-between;flex-wrap:wrap;gap:8px;
  max-width:680px;width:100%;margin:0 auto;padding:14px 16px 22px;
  border-top:1px solid var(--border);color:var(--muted);font-size:12px
}

.action-wrap{
  min-height:100vh;display:grid;place-items:center;padding:20px;
  background:radial-gradient(ellipse at top right,#d5efed 0%,transparent 50%),var(--bg)
}
.action-card{
  width:100%;max-width:500px;padding:26px 22px;background:var(--surface);
  border:1px solid var(--border);border-top:4px solid var(--accent);
  border-radius:18px;box-shadow:0 16px 42px #102d3b14;overflow-wrap:anywhere
}
.action-card.warn{border-top-color:#d97706}
.action-card.dan{border-top-color:#dc2626}
.action-icon{
  display:grid;place-items:center;width:46px;height:46px;margin-bottom:16px;
  border-radius:12px;background:#e3f3f1;color:var(--accent);font-size:21px;font-weight:700
}
.action-card.warn .action-icon{background:#fff2db;color:#7b4a00}
.action-card.dan .action-icon{background:#fef2f2;color:#dc2626}
.action-label{font-size:10px;font-weight:700;letter-spacing:1.4px;color:var(--accent)}
.action-card.warn .action-label{color:#b45309}
.action-card.dan .action-label{color:#dc2626}
.action-card h1{margin:8px 0 10px;font-size:22px;line-height:1.25;color:var(--ink)}
.action-card p{margin:0;color:var(--muted);font-size:14px;line-height:1.6}
.action-detail{
  margin:16px 0;padding:13px;border-radius:11px;background:var(--bg);
  border:1px solid var(--border);font-size:13px;color:var(--ink);line-height:1.6
}
.action-kv{display:grid;grid-template-columns:128px 1fr;gap:4px 10px}
.action-kv span{color:var(--muted)}
.action-kv strong{font-family:var(--mono);font-size:12.5px;word-break:break-word}

@media(max-width:600px){
  .stat-grid,.row{grid-template-columns:minmax(0,1fr)}
  .btn-bar .btn{width:100%}
  .action-kv{grid-template-columns:1fr}
}
)rawliteral";

const char* badgeClassForLedState(DeviceLedState state) {
  switch (state) {
    case DeviceLedState::Online:      return "online";
    case DeviceLedState::Connecting:  return "connecting";
    case DeviceLedState::WaitingWifi: return "waiting";
    case DeviceLedState::Error:       return "error";
  }
  return "error";
}

struct ScannedNetwork {
  String ssid;
  int32_t rssi;
  bool open;
};

}  // namespace

String PortalWeb::htmlEscape(const String& in) {
  String out;
  out.reserve(in.length() + 16);
  for (size_t i = 0; i < in.length(); ++i) {
    char c = in[i];
    switch (c) {
      case '&': out += F("&amp;"); break;
      case '<': out += F("&lt;"); break;
      case '>': out += F("&gt;"); break;
      case '"': out += F("&quot;"); break;
      case '\'': out += F("&#39;"); break;
      default: out += c; break;
    }
  }
  return out;
}

void PortalWeb::sendNoCacheHeaders() {
  server_.sendHeader(F("Cache-Control"), F("no-store, no-cache, must-revalidate, max-age=0"));
  server_.sendHeader(F("Pragma"), F("no-cache"));
  server_.sendHeader(F("Expires"), F("0"));
}

void PortalWeb::begin(const String& apSsid,
                      const String& portalPass,
                      DeviceConfig* cfg,
                      StatusProvider statusFn,
                      WifiSaveCallback onWifiSave,
                      FactorySaveCallback onFactorySave,
                      ActionCallback onWifiReset,
                      ActionCallback onReboot) {
  apSsid_ = apSsid;
  portalPass_ = portalPass;
  cfg_ = cfg;
  statusFn_ = statusFn;
  onWifiSave_ = onWifiSave;
  onFactorySave_ = onFactorySave;
  onWifiReset_ = onWifiReset;
  onReboot_ = onReboot;

  setupRoutes();
}

void PortalWeb::setPortalPass(const String& portalPass) {
  if (!isValidPortalPass(portalPass.c_str())) {
    return;
  }
  bool changed = (portalPass_ != portalPass);
  portalPass_ = portalPass;
  if (changed && apActive_) {
    Serial.println(F("[PORTAL] Updating SoftAP password -> restarting SoftAP."));
    stopAp();
    delay(100);
    startAp();
  }
}

void PortalWeb::ensureServerStarted() {
  if (!serverStarted_) {
    server_.begin();
    serverStarted_ = true;
  }
}

void PortalWeb::startAp() {
  if (apActive_) return;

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

  // Không bao giờ in mật khẩu SoftAP ra Serial log
  Serial.printf("[PORTAL] SoftAP started: SSID=%s IP=%s (http://%s/)\n",
                apSsid_.c_str(),
                WiFi.softAPIP().toString().c_str(),
                WiFi.softAPIP().toString().c_str());
}

void PortalWeb::stopAp() {
  if (!apActive_) return;
  dns_.stop();
  WiFi.softAPdisconnect(true);
  if (WiFi.getMode() == WIFI_AP_STA) {
    WiFi.mode(WIFI_STA);
  }
  apActive_ = false;
  Serial.println(F("[PORTAL] SoftAP stopped."));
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

void PortalWeb::setupRoutes() {
  static const char* kCollectedHeaders[] = {"Host", "Origin"};
  server_.collectHeaders(kCollectedHeaders, 2);

  server_.on("/", HTTP_GET, [this]() { handleRoot(); });
  server_.on("/factory", HTTP_GET, [this]() { handleFactoryPage(); });
  server_.on("/factory/save", HTTP_POST, [this]() { handleFactorySave(); });
  server_.on("/save", HTTP_POST, [this]() { handleCustomerWifiSave(); });
  server_.on("/wifi-reset", HTTP_POST, [this]() { handleCustomerWifiReset(); });
  server_.on("/reboot", HTTP_POST, [this]() { handleReboot(); });
  server_.on("/api/status", HTTP_GET, [this]() { handleApiStatus(); });
  server_.on("/api/scan", HTTP_GET, [this]() { handleApiScan(); });
  server_.on("/favicon.ico", HTTP_GET, [this]() { server_.send(204); });

  // Captive portal probe endpoints (Android, iOS/macOS, Windows, Firefox)
  server_.on("/generate_204", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/gen_204", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/hotspot-detect.html", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/library/test/success.html", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/ncsi.txt", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/connecttest.txt", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/fwlink", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/redirect", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/canonical.html", HTTP_GET, [this]() { handleCaptiveRedirect(); });
  server_.on("/success.txt", HTTP_GET, [this]() { handleCaptiveRedirect(); });

  server_.onNotFound([this]() { handleNotFound(); });
}

bool PortalWeb::isFromSoftAp() {
  if (!apActive_) return false;
  auto inApSubnet = [](const IPAddress& ip) {
    return ip[0] == kApIp[0] && ip[1] == kApIp[1] && ip[2] == kApIp[2];
  };
  // Nếu mạng nhà trùng dải 192.168.4.x thì không phân biệt được, coi như đến từ LAN
  if (WiFi.status() == WL_CONNECTED && inApSubnet(WiFi.localIP())) return false;
  return inApSubnet(server_.client().remoteIP());
}

bool PortalWeb::authorize() {
  if (!isFromSoftAp() && !server_.authenticate(kPortalUser, portalPass_.c_str())) {
    sendNoCacheHeaders();
    server_.requestAuthentication(DIGEST_AUTH, "AquaCare", F("Sai hoac thieu mat khau trang cai dat."));
    return false;
  }
  lastActivityMs_ = millis();
  return true;
}

bool PortalWeb::redirectIfSoftApHostMismatch() {
  if (!apActive_ || !isFromSoftAp()) {
    return false;
  }
  String apIpStr = WiFi.softAPIP().toString();
  String host = server_.hostHeader();
  if (!isSoftApHostMatch(host.c_str(), apIpStr.c_str())) {
    sendNoCacheHeaders();
    server_.sendHeader("Location", String("http://") + apIpStr + "/", true);
    server_.send(302, "text/plain", "Redirecting to AquaCare Setup");
    return true;
  }
  return false;
}

bool PortalWeb::validatePostRequest() {
  String host = server_.hostHeader();
  String matchedHost;

  if (apActive_) {
    String apIpStr = WiFi.softAPIP().toString();
    if (isSoftApHostMatch(host.c_str(), apIpStr.c_str())) {
      matchedHost = apIpStr;
    }
  }
  if (matchedHost.isEmpty() && WiFi.status() == WL_CONNECTED) {
    String staIpStr = WiFi.localIP().toString();
    if (isSoftApHostMatch(host.c_str(), staIpStr.c_str())) {
      matchedHost = staIpStr;
    }
  }

  if (matchedHost.isEmpty()) {
    sendActionPage(403,
                   "dan",
                   "AQUACARE / INVALID HOST",
                   "Yêu cầu không hợp lệ",
                   "Vui lòng truy cập trực tiếp địa chỉ IP của thiết bị trước khi gửi biểu mẫu.",
                   "",
                   0);
    return false;
  }

  if (server_.hasHeader("Origin")) {
    String origin = server_.header("Origin");
    if (!isOriginAllowedForHost(origin.c_str(), matchedHost.c_str())) {
      sendActionPage(403,
                     "dan",
                     "AQUACARE / ORIGIN BLOCKED",
                     "Nguồn yêu cầu bị từ chối",
                     "Yêu cầu không xuất phát từ trang cài đặt chính chủ của thiết bị.",
                     "",
                     0);
      return false;
    }
  }
  return true;
}

void PortalWeb::handleCaptiveRedirect() {
  if (apActive_) {
    sendNoCacheHeaders();
    server_.sendHeader("Location", String("http://") + WiFi.softAPIP().toString() + "/", true);
    server_.send(302, "text/plain", "Redirecting to AquaCare Setup");
  } else {
    sendNoCacheHeaders();
    server_.sendHeader("Location", "/", true);
    server_.send(302, "text/plain", "Redirecting to AquaCare Setup");
  }
}

void PortalWeb::handleNotFound() {
  if (redirectIfSoftApHostMismatch()) return;
  if (apActive_) {
    String host = server_.hostHeader();
    String staIp = (WiFi.status() == WL_CONNECTED) ? WiFi.localIP().toString() : "";
    if (!staIp.isEmpty() && isSoftApHostMatch(host.c_str(), staIp.c_str())) {
      sendNoCacheHeaders();
      server_.sendHeader("Location", "/", true);
      server_.send(302, "text/plain", "Redirecting to AquaCare Setup");
      return;
    }
    handleCaptiveRedirect();
    return;
  }
  sendNoCacheHeaders();
  server_.sendHeader("Location", "/", true);
  server_.send(302, "text/plain", "Redirecting to AquaCare Setup");
}

void PortalWeb::sendActionPage(int httpCode,
                               const char* variant,
                               const char* badgeLabel,
                               const char* title,
                               const String& message,
                               const String& detailHtml,
                               int refreshSec,
                               bool showBackLink) {
  sendNoCacheHeaders();
  String html;
  html.reserve(5120);
  html += F("<!doctype html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">");
  if (refreshSec > 0) {
    html += F("<meta http-equiv=\"refresh\" content=\"");
    html += String(refreshSec);
    html += F(";url=/\">");
  }
  html += FPSTR(kFaviconLink);
  html += F("<title>AquaCare · ");
  html += htmlEscape(String(title));
  html += F("</title><style>");
  html += FPSTR(kAquaCareCss);
  html += F("</style></head><body><main class=\"action-wrap\"><section class=\"action-card ");
  html += variant;
  html += F("\"><div class=\"action-icon\" aria-hidden=\"true\">");
  if (strcmp(variant, "dan") == 0) {
    html += F("!");
  } else if (strcmp(variant, "warn") == 0) {
    html += F("&#8635;");
  } else {
    html += FPSTR(kBrandWaveSvg);
  }
  html += F("</div><span class=\"action-label\">");
  html += badgeLabel;
  html += F("</span><h1>");
  html += htmlEscape(String(title));
  html += F("</h1><p>");
  html += htmlEscape(message);
  html += F("</p>");
  if (!detailHtml.isEmpty()) {
    html += F("<div class=\"action-detail\">");
    html += detailHtml;
    html += F("</div>");
  }
  if (showBackLink) {
    html += F("<div class=\"btn-bar\"><a class=\"btn btn-pri btn-full\" href=\"/\">Quay lại trang cài đặt</a></div>");
  }
  html += F("</section></main></body></html>");

  server_.send(httpCode, "text/html; charset=utf-8", html);
}

void PortalWeb::handleRoot() {
  if (redirectIfSoftApHostMismatch()) return;
  if (!cfg_) {
    sendActionPage(500, "dan", "AQUACARE / ERROR", "Lỗi hệ thống",
                   "Bộ nhớ cấu hình chưa sẵn sàng.", "", 0, false);
    return;
  }

  RuntimeStatus st = statusFn_ ? statusFn_() : RuntimeStatus{};
  if (!cfg_->factory.provisioned) {
    if (!isFactoryWebAllowed(cfg_->factory.provisioned, isFromSoftAp())) {
      sendActionPage(403, "dan", "AQUACARE / FORBIDDEN", "Không được phép truy cập",
                     "Chế độ cài đặt xuất xưởng chỉ khả dụng trực tiếp qua WiFi SoftAP của mạch hoặc cáp USB.",
                     "", 0, false);
      return;
    }
    lastActivityMs_ = millis();
    renderFactoryHtml(st);
    return;
  }

  if (!authorize()) return;
  renderCustomerHtml(st);
}

void PortalWeb::handleFactoryPage() {
  if (redirectIfSoftApHostMismatch()) return;
  if (!cfg_) {
    sendActionPage(500, "dan", "AQUACARE / ERROR", "Lỗi hệ thống",
                   "Bộ nhớ cấu hình chưa sẵn sàng.", "", 0, false);
    return;
  }

  if (cfg_->factory.provisioned) {
    sendActionPage(403, "dan", "AQUACARE / LOCKED", "Đã khóa cài đặt xuất xưởng",
                   kFactoryLockedMsg, "", 0, true);
    return;
  }

  if (!isFactoryWebAllowed(cfg_->factory.provisioned, isFromSoftAp())) {
    sendActionPage(403, "dan", "AQUACARE / FORBIDDEN", "Không được phép truy cập",
                   "Trang cài đặt xuất xưởng chỉ khả dụng khi kết nối trực tiếp vào WiFi SoftAP của mạch.",
                   "", 0, false);
    return;
  }

  lastActivityMs_ = millis();
  RuntimeStatus st = statusFn_ ? statusFn_() : RuntimeStatus{};
  renderFactoryHtml(st);
}

void PortalWeb::renderFactoryHtml(const RuntimeStatus& st) {
  sendNoCacheHeaders();
  const FactoryConfig& f = cfg_->factory;

  String html;
  html.reserve(12288);
  html += F("<!doctype html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            "<meta name=\"theme-color\" content=\"#087f83\">");
  html += FPSTR(kFaviconLink);
  html += F("<title>AquaCare · Cài đặt xuất xưởng</title><style>");
  html += FPSTR(kAquaCareCss);
  html += F("</style></head><body>");

  html += F("<header class=\"app-header\"><div class=\"header-inner\">"
            "<a class=\"brand\" href=\"/\"><span class=\"brand-symbol\">");
  html += FPSTR(kBrandWaveSvg);
  html += F("</span><span class=\"brand-text\"><strong>AquaCare</strong>"
            "<small>FACTORY PROVISIONING</small></span></a>"
            "<span class=\"ph-badge waiting\">Chưa xuất xưởng</span></div></header>");

  html += F("<main class=\"main\">"
            "<section class=\"hero-card\">"
            "<span class=\"hero-kicker\">CÀI ĐẶT XUẤT XƯỞNG AQUACARE</span>"
            "<h1>MAC ");
  html += htmlEscape(st.macColon);
  html += F("</h1><p>Thiết lập thông số máy chủ một lần trước khi đóng gói giao khách. "
            "Sau khi lưu, trang này sẽ tự khóa vĩnh viễn và chỉ thay đổi lại được qua cáp USB.</p>"
            "<div class=\"hero-tags\">"
            "<span class=\"hero-tag\">Topic MAC: ");
  html += htmlEscape(st.macCompact);
  html += F("</span><span class=\"hero-tag\">FW ");
  html += htmlEscape(String(FW_VERSION));
  html += F("</span><span class=\"hero-tag\">TLS VerifyCA</span></div></section>");

  html += F("<form class=\"card\" method=\"POST\" action=\"/factory/save\" "
            "enctype=\"application/x-www-form-urlencoded\" autocomplete=\"off\">"
            "<h2>Thông số xuất xưởng</h2>"
            "<p class=\"card-sub\">TLS VerifyCA luôn được bật bắt buộc. Để trống ô CA PEM để dùng "
            "chứng chỉ gốc Let's Encrypt ISRG Root X1 nhúng sẵn.</p>"
            "<div class=\"form-grid\">"
            "<div class=\"row\"><div class=\"field\"><label for=\"mqtt_host\">MQTT Host (tên miền / IP)</label>"
            "<input id=\"mqtt_host\" name=\"mqtt_host\" required maxlength=\"253\" value=\"");
  html += htmlEscape(f.mqttHost);
  html += F("\" placeholder=\"mqtt.aquacare.vn\"></div>"
            "<div class=\"field\"><label for=\"mqtt_port\">MQTT Port (TLS)</label>"
            "<input id=\"mqtt_port\" type=\"number\" name=\"mqtt_port\" required min=\"1\" max=\"65535\" value=\"");
  html += String(f.mqttPort);
  html += F("\"></div></div>"
            "<div class=\"row\"><div class=\"field\"><label for=\"mqtt_user\">MQTT Username</label>"
            "<input id=\"mqtt_user\" name=\"mqtt_user\" value=\"");
  html += htmlEscape(f.mqttUser);
  html += F("\" placeholder=\"Để trống = ");
  html += htmlEscape(st.macCompact);
  html += F("\"></div><div class=\"field\"><label for=\"mqtt_pass\">MQTT Password (bắt buộc)</label>"
            "<input id=\"mqtt_pass\" type=\"password\" name=\"mqtt_pass\" required autocomplete=\"new-password\" "
            "placeholder=\"Nhập mật khẩu tài khoản MQTT của bo\"></div></div>"
            "<div class=\"row\"><div class=\"field\"><label for=\"portal_pass\">Mật khẩu WiFi SoftAP (8–63 ký tự)</label>"
            "<input id=\"portal_pass\" type=\"password\" name=\"portal_pass\" minlength=\"8\" maxlength=\"63\" "
            "autocomplete=\"new-password\" placeholder=\"Để trống = giữ mật khẩu ngẫu nhiên hiện tại\">"
            "<div class=\"hint\">Nhập mật khẩu khớp với tem QR in dán trên hộp thiết bị, hoặc để trống để giữ nguyên.</div></div>"
            "<div class=\"field\"><label for=\"data_mode\">Chế độ dữ liệu (Data Mode)</label>"
            "<select id=\"data_mode\" name=\"data_mode\">"
            "<option value=\"uart\"");
  if (f.dataMode == DataMode::Uart) html += F(" selected");
  html += F(">uart (STM32 GPIO17/18)</option><option value=\"sim\"");
  if (f.dataMode == DataMode::Sim) html += F(" selected");
  html += F(">sim (Test E2E giả lập)</option></select></div></div>"
            "<div class=\"field\"><label for=\"ca_pem\">CA Certificate PEM (tùy chọn)</label>"
            "<textarea id=\"ca_pem\" name=\"ca_pem\" placeholder=\"Để trống = dùng Let's Encrypt ISRG Root X1 nhúng sẵn\"></textarea>"
            "<div class=\"hint\">Chỉ dán CA PEM riêng nếu dùng broker nội bộ không dùng Let's Encrypt.</div></div>"
            "</div><div class=\"btn-bar\">"
            "<button class=\"btn btn-pri btn-full\" type=\"submit\">Lưu &amp; Khóa cài đặt xuất xưởng</button>"
            "</div></form></main>"
            "<footer class=\"app-footer\"><span>&copy; AquaCare</span><span>Factory Setup · ");
  html += htmlEscape(String(FW_VERSION));
  html += F("</span></footer></body></html>");

  server_.send(200, "text/html; charset=utf-8", html);
}

void PortalWeb::handleFactorySave() {
  if (!cfg_) {
    sendActionPage(500, "dan", "AQUACARE / ERROR", "Lỗi hệ thống",
                   "Bộ nhớ cấu hình chưa sẵn sàng.", "", 0, false);
    return;
  }

  // Luôn khóa vĩnh viễn sau khi đã xuất xưởng
  if (cfg_->factory.provisioned) {
    sendActionPage(403, "dan", "AQUACARE / LOCKED", "Đã khóa cài đặt xuất xưởng",
                   kFactoryLockedMsg, "", 0, true);
    return;
  }

  if (!isFactoryWebAllowed(cfg_->factory.provisioned, isFromSoftAp())) {
    sendActionPage(403, "dan", "AQUACARE / FORBIDDEN", "Không được phép truy cập",
                   "Chỉ chấp nhận cài đặt xuất xưởng qua WiFi SoftAP của thiết bị.",
                   "", 0, false);
    return;
  }

  if (!validatePostRequest()) return;
  lastActivityMs_ = millis();

  FactoryConfig nextFac = cfg_->factory;

  String host = server_.hasArg("mqtt_host") ? server_.arg("mqtt_host") : "";
  host.trim();
  if (!isValidMqttHost(host.c_str())) {
    sendActionPage(400, "dan", "AQUACARE / INVALID INPUT", "Tên miền MQTT không hợp lệ",
                   "Vui lòng nhập tên miền hoặc IP hợp lệ (chỉ gồm chữ cái, chữ số, dấu chấm, dấu gạch ngang).",
                   "", 0, true);
    return;
  }

  int port = server_.hasArg("mqtt_port") ? server_.arg("mqtt_port").toInt() : 0;
  if (port < 1 || port > 65535) {
    sendActionPage(400, "dan", "AQUACARE / INVALID INPUT", "Cổng MQTT không hợp lệ",
                   "Cổng MQTT phải nằm trong khoảng 1 đến 65535 (mặc định 8883).",
                   "", 0, true);
    return;
  }

  String mqttPass = server_.hasArg("mqtt_pass") ? server_.arg("mqtt_pass") : "";
  if (mqttPass.isEmpty()) {
    sendActionPage(400, "dan", "AQUACARE / INVALID INPUT", "Thiếu mật khẩu MQTT",
                   "Mật khẩu tài khoản MQTT của bo mạch không được để trống khi xuất xưởng.",
                   "", 0, true);
    return;
  }

  String portalPass = server_.hasArg("portal_pass") ? server_.arg("portal_pass") : "";
  if (!portalPass.isEmpty()) {
    if (!isValidPortalPass(portalPass.c_str())) {
      sendActionPage(400, "dan", "AQUACARE / INVALID INPUT", "Mật khẩu WiFi SoftAP không hợp lệ",
                     "Mật khẩu WiFi SoftAP phải dài từ 8 đến 63 ký tự ASCII in được.",
                     "", 0, true);
      return;
    }
    nextFac.portalPass = portalPass;
  } else if (!isValidPortalPass(nextFac.portalPass.c_str())) {
    sendActionPage(400, "dan", "AQUACARE / INVALID INPUT", "Thiếu mật khẩu WiFi SoftAP",
                   "Vui lòng nhập mật khẩu WiFi SoftAP dài 8–63 ký tự.",
                   "", 0, true);
    return;
  }

  nextFac.mqttHost = host;
  nextFac.mqttPort = static_cast<uint16_t>(port);
  nextFac.mqttUser = server_.hasArg("mqtt_user") ? server_.arg("mqtt_user") : "";
  nextFac.mqttUser.trim();
  nextFac.mqttPass = mqttPass;
  nextFac.tlsMode = TlsMode::VerifyCA;
  nextFac.caCertPem = server_.hasArg("ca_pem") ? server_.arg("ca_pem") : "";
  nextFac.caCertPem.replace("\r\n", "\n");
  nextFac.caCertPem.trim();
  if (!isValidCaPemFormat(nextFac.caCertPem.c_str())) {
    sendActionPage(400, "dan", "AQUACARE / INVALID INPUT", "Chứng chỉ CA PEM không hợp lệ",
                   "CA tùy chỉnh phải ở định dạng PEM (gồm BEGIN/END CERTIFICATE, tối đa 3500 ký tự) "
                   "hoặc để trống để dùng Let's Encrypt ISRG Root X1 tích hợp.",
                   "", 0, true);
    return;
  }

  if (server_.hasArg("data_mode")) {
    DataMode dm = nextFac.dataMode;
    if (parseDataMode(server_.arg("data_mode"), dm)) {
      nextFac.dataMode = dm;
    }
  }
  nextFac.provisioned = true;

  Serial.printf("[PORTAL] Factory provisioned via SoftAP: host=%s:%u mode=%s ca=%s\n",
                nextFac.mqttHost.c_str(),
                nextFac.mqttPort,
                dataModeToStr(nextFac.dataMode),
                nextFac.caCertPem.isEmpty() ? "embedded-isrg-x1" : "custom-pem");

  bool saved = onFactorySave_ ? onFactorySave_(nextFac) : false;
  if (!saved) {
    sendActionPage(500, "dan", "AQUACARE / NVS ERROR", "Lưu cài đặt xuất xưởng thất bại",
                   "Không thể ghi cấu hình vào phân vùng NVS. Vui lòng thử lại hoặc dùng cáp USB CLI.",
                   "", 0, true);
    return;
  }

  String detail;
  detail.reserve(384);
  detail += F("<div class=\"action-kv\">"
              "<span>Máy chủ</span><strong>");
  detail += htmlEscape(nextFac.mqttHost) + ":" + String(nextFac.mqttPort);
  detail += F("</strong><span>Bảo mật</span><strong>TLS VerifyCA (");
  detail += nextFac.caCertPem.isEmpty() ? F("ISRG Root X1 nhúng") : F("Custom PEM");
  detail += F(")</strong><span>Chế độ dữ liệu</span><strong>");
  detail += dataModeToStr(nextFac.dataMode);
  detail += F("</strong><span>Trạng thái</span><strong>Đã khóa xuất xưởng</strong></div>");

  sendActionPage(200,
                 "",
                 "AQUACARE / FACTORY LOCKED",
                 "Hoàn tất cài đặt xuất xưởng",
                 "Thông số xuất xưởng đã được lưu an toàn và khóa trang cài đặt kỹ thuật. "
                 "Thiết bị đã sẵn sàng chuyển sang chế độ cài đặt WiFi cho khách hàng.",
                 detail,
                 3,
                 true);
}

void PortalWeb::renderCustomerHtml(const RuntimeStatus& st) {
  sendNoCacheHeaders();
  const CustomerWifiConfig& w = cfg_->wifi;

  String html;
  html.reserve(12288);
  html += F("<!doctype html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            "<meta name=\"theme-color\" content=\"#087f83\">");
  html += FPSTR(kFaviconLink);
  html += F("<title>AquaCare · Cài đặt WiFi</title><style>");
  html += FPSTR(kAquaCareCss);
  html += F("</style></head><body>");

  html += F("<header class=\"app-header\"><div class=\"header-inner\">"
            "<a class=\"brand\" href=\"/\"><span class=\"brand-symbol\">");
  html += FPSTR(kBrandWaveSvg);
  html += F("</span><span class=\"brand-text\"><strong>AquaCare</strong>"
            "<small>CÀI ĐẶT WIFI THIẾT BỊ</small></span></a>"
            "<span class=\"ph-badge ");
  html += badgeClassForLedState(st.ledState);
  html += F("\">");
  html += htmlEscape(String(ledStateViLabel(st.ledState)));
  html += F("</span></div></header>");

  html += F("<main class=\"main\">");

  // Hero status card (customer-friendly, zero technical/factory parameters)
  html += F("<section class=\"hero-card\">"
            "<span class=\"hero-kicker\">THIẾT BỊ AQUACARE</span>"
            "<h1>Cài đặt kết nối WiFi</h1><p>");
  html += htmlEscape(st.ledStateDetail);
  html += F("</p><div class=\"hero-tags\">"
            "<span class=\"hero-tag\">MAC ");
  html += htmlEscape(st.macColon);
  html += F("</span>");
  if (st.wifiConnected && !w.ssid.isEmpty()) {
    html += F("<span class=\"hero-tag\">WiFi: ");
    html += htmlEscape(w.ssid);
    html += F(" (");
    html += String(st.rssi);
    html += F(" dBm)</span>");
  } else if (!w.ssid.isEmpty()) {
    html += F("<span class=\"hero-tag\">WiFi đã lưu: ");
    html += htmlEscape(w.ssid);
    html += F("</span>");
  }
  html += F("</div></section>");

  // Prominent 2.4 GHz notice
  html += F("<section class=\"notice-24g\" role=\"note\">"
            "<span class=\"notice-badge\">2,4 GHz</span>"
            "<div><strong>Chỉ hỗ trợ WiFi 2,4 GHz</strong>"
            "<p>Thiết bị AquaCare chỉ kết nối được mạng WiFi băng tần 2,4 GHz "
            "(không hỗ trợ mạng 5 GHz). Hãy chọn đúng tên mạng WiFi 2,4 GHz tại ao nuôi.</p></div></section>");

  // WiFi configuration form (ONLY WiFi fields)
  html += F("<form class=\"card\" method=\"POST\" action=\"/save\" "
            "enctype=\"application/x-www-form-urlencoded\" autocomplete=\"off\">"
            "<h2>Kết nối mạng WiFi</h2>"
            "<p class=\"card-sub\">Chọn mạng WiFi 2,4 GHz bên dưới hoặc nhập thủ công tên mạng và mật khẩu.</p>"
            "<div class=\"scan-bar\">"
            "<span class=\"hint\" style=\"margin:0\">Mạng WiFi 2,4 GHz quanh thiết bị</span>"
            "<button type=\"button\" class=\"btn btn-soft\" id=\"btn_scan\" style=\"padding:8px 14px;font-size:13px\">"
            "Quét WiFi 2,4 GHz</button></div>"
            "<div id=\"scan_status\" class=\"hint\" style=\"margin:0 0 8px\"></div>"
            "<div id=\"scan_list\" class=\"scan-list\"></div>"
            "<div class=\"form-grid\" style=\"margin-top:12px\">"
            "<div class=\"field\"><label for=\"wifi_ssid\">Tên WiFi (SSID)</label>"
            "<input id=\"wifi_ssid\" name=\"wifi_ssid\" required maxlength=\"32\" value=\"");
  html += htmlEscape(w.ssid);
  html += F("\" placeholder=\"Nhập tên mạng WiFi 2,4 GHz\"></div>"
            "<div class=\"field\"><label for=\"wifi_pass\">Mật khẩu WiFi</label>"
            "<div class=\"pass-wrap\">"
            "<input id=\"wifi_pass\" type=\"password\" name=\"wifi_pass\" maxlength=\"63\" "
            "autocomplete=\"new-password\" placeholder=\"");
  html += w.pass.isEmpty() ? F("Nhập mật khẩu WiFi") : F("Đã lưu — để trống nếu không đổi");
  html += F("\"><button type=\"button\" class=\"btn-eye\" id=\"btn_toggle_pass\" aria-label=\"Hiện mật khẩu\">Hiện</button>"
            "</div><label class=\"check-row\">"
            "<input type=\"checkbox\" id=\"clear_wifi_pass\" name=\"clear_wifi_pass\" value=\"1\">"
            " Mạng WiFi mở (không có mật khẩu)</label></div>"
            "</div><div class=\"btn-bar\">"
            "<button class=\"btn btn-pri btn-full\" type=\"submit\">Lưu &amp; Kết nối WiFi</button>"
            "</div></form>");

  // Quick device actions (customer-safe)
  html += F("<section class=\"card\"><h2>Thao tác nhanh</h2>"
            "<p class=\"card-sub\">Nếu đổi bộ phát WiFi mới, bạn có thể xóa mạng WiFi cũ để cài lại.</p>"
            "<div class=\"btn-bar\" style=\"margin-top:0\">"
            "<form method=\"POST\" action=\"/wifi-reset\" style=\"margin:0;flex:1\" "
            "onsubmit=\"return confirm('Quên mạng WiFi hiện tại để cài mạng WiFi khác?')\">"
            "<button class=\"btn btn-warn btn-full\" type=\"submit\">Quên WiFi hiện tại</button></form>"
            "<form method=\"POST\" action=\"/reboot\" style=\"margin:0;flex:1\">"
            "<button class=\"btn btn-soft btn-full\" type=\"submit\">Khởi động lại thiết bị</button></form>"
            "</div></section>");

  html += F("</main><footer class=\"app-footer\">"
            "<span>&copy; AquaCare</span>"
            "<span>MAC ");
  html += htmlEscape(st.macColon);
  html += F("</span></footer>");

  // Optional progressive enhancement JS (form works 100% even with JS disabled)
  html += F("<script>(function(){"
            "var pw=document.getElementById('wifi_pass');"
            "var tg=document.getElementById('btn_toggle_pass');"
            "if(pw&&tg){tg.addEventListener('click',function(){"
            "var show=(pw.type==='password');pw.type=show?'text':'password';tg.textContent=show?'Ẩn':'Hiện';"
            "});}"
            "var btn=document.getElementById('btn_scan');"
            "var st=document.getElementById('scan_status');"
            "var list=document.getElementById('scan_list');"
            "var ssidIn=document.getElementById('wifi_ssid');"
            "var openChk=document.getElementById('clear_wifi_pass');"
            "if(!btn||!list)return;"
            "btn.addEventListener('click',function(){"
            "btn.disabled=true;st.textContent='Đang quét mạng WiFi 2,4 GHz...';list.innerHTML='';"
            "fetch('/api/scan',{cache:'no-store'}).then(function(r){return r.json();}).then(function(arr){"
            "btn.disabled=false;"
            "if(!arr||!arr.length){st.textContent='Không tìm thấy mạng WiFi 2,4 GHz nào. Hãy thử quét lại hoặc nhập thủ công.';return;}"
            "st.textContent='Chạm vào tên WiFi để tự điền:';"
            "for(var i=0;i<arr.length;i++){(function(n){"
            "var b=document.createElement('button');b.type='button';b.className='scan-item';"
            "var s1=document.createElement('span');s1.textContent=n.ssid;"
            "var s2=document.createElement('span');s2.className='scan-meta';"
            "s2.textContent=(n.open?'Mở · ':'Khóa · ')+n.rssi+' dBm';"
            "b.appendChild(s1);b.appendChild(s2);"
            "b.addEventListener('click',function(){"
            "if(ssidIn)ssidIn.value=n.ssid;"
            "if(openChk)openChk.checked=!!n.open;"
            "if(pw&&!n.open)pw.focus();"
            "});list.appendChild(b);})(arr[i]);}"
            "}).catch(function(){btn.disabled=false;st.textContent='Không quét được WiFi. Bạn vẫn có thể nhập tên WiFi thủ công.';});"
            "});})();</script></body></html>");

  server_.send(200, "text/html; charset=utf-8", html);
}

void PortalWeb::sendConnectingPage(const String& targetSsid) {
  sendNoCacheHeaders();
  String html;
  html.reserve(6144);
  html += F("<!doctype html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">");
  html += FPSTR(kFaviconLink);
  html += F("<title>AquaCare · Đang kết nối WiFi</title><style>");
  html += FPSTR(kAquaCareCss);
  html += F("</style></head><body><main class=\"action-wrap\">"
            "<section class=\"action-card warn\" id=\"status_card\">"
            "<div class=\"action-icon\" id=\"status_icon\" aria-hidden=\"true\">&#8635;</div>"
            "<span class=\"action-label\" id=\"status_badge\">AQUACARE / ĐANG KẾT NỐI</span>"
            "<h1 id=\"status_title\">Đang kết nối WiFi...</h1>"
            "<p id=\"status_msg\">Thiết bị đang kết nối tới mạng WiFi <strong>");
  html += htmlEscape(targetSsid);
  html += F("</strong>. Vui lòng chờ trong giây lát (tối đa 15–20 giây).</p>"
            "<div class=\"action-detail\"><div class=\"action-kv\">"
            "<span>Mạng WiFi</span><strong>");
  html += htmlEscape(targetSsid);
  html += F("</strong><span>Trạng thái</span><strong id=\"status_live\">Đang kết nối...</strong></div></div>"
            "<div class=\"btn-bar\"><a class=\"btn btn-pri btn-full\" href=\"/\">Quay lại trang cài đặt WiFi</a></div>"
            "</section></main>"
            "<script>(function(){"
            "var card=document.getElementById('status_card');"
            "var icon=document.getElementById('status_icon');"
            "var badge=document.getElementById('status_badge');"
            "var title=document.getElementById('status_title');"
            "var msg=document.getElementById('status_msg');"
            "var live=document.getElementById('status_live');"
            "var tries=0;"
            "function poll(){"
            "tries++;"
            "fetch('/api/status',{cache:'no-store'}).then(function(r){return r.json();}).then(function(d){"
            "if(!d)return;"
            "if(live)live.textContent=d.stateDetail||d.stateLabel||'Đang kết nối...';"
            "if(d.state==='online'){"
            "card.className='action-card';"
            "icon.textContent='✓';"
            "badge.textContent='AQUACARE / ĐÃ KẾT NỐI';"
            "title.textContent='Kết nối thành công!';"
            "msg.textContent='Thiết bị AquaCare đã trực tuyến. Bạn có thể đóng trang này và mở ứng dụng AquaCare.';"
            "return;"
            "}"
            "if(d.state==='error'){"
            "card.className='action-card dan';"
            "icon.textContent='!';"
            "badge.textContent='AQUACARE / LỖI KẾT NỐI';"
            "title.textContent='Không thể kết nối WiFi';"
            "msg.textContent=(d.stateDetail||'Sai mật khẩu WiFi hoặc không có Internet.')+' Hãy quay lại để kiểm tra thông tin WiFi.';"
            "return;"
            "}"
            "if(tries<25)setTimeout(poll,2000);"
            "}).catch(function(){if(tries<25)setTimeout(poll,2500);});"
            "}"
            "setTimeout(poll,2000);"
            "})();</script></body></html>");

  server_.send(200, "text/html; charset=utf-8", html);
}

void PortalWeb::handleCustomerWifiSave() {
  if (!authorize()) return;
  if (!validatePostRequest()) return;
  if (!cfg_) {
    sendActionPage(500, "dan", "AQUACARE / ERROR", "Lỗi hệ thống",
                   "Bộ nhớ cấu hình chưa sẵn sàng.", "", 0, true);
    return;
  }

  if (!cfg_->factory.provisioned) {
    sendActionPage(403, "dan", "AQUACARE / UNPROVISIONED", "Thiết bị chưa cài đặt xuất xưởng",
                   "Vui lòng hoàn tất bước cài đặt xuất xưởng trước khi cấu hình WiFi khách hàng.",
                   "", 0, true);
    return;
  }

  // CHỈ đọc đúng 3 trường WiFi của khách hàng; hoàn toàn bỏ qua mọi tham số khác (mqtt_*, tls_*, ca_*, ...)
  CustomerWifiConfig nextWifi = cfg_->wifi;
  String rawSsid = server_.hasArg("wifi_ssid") ? server_.arg("wifi_ssid") : "";
  rawSsid.trim();

  if (!isValidWifiSsid(rawSsid.c_str())) {
    sendActionPage(400, "dan", "AQUACARE / INVALID WIFI", "Tên WiFi không hợp lệ",
                   "Tên WiFi (SSID) không được để trống, dài tối đa 32 ký tự và không chứa ký tự điều khiển.",
                   "", 0, true);
    return;
  }

  bool ssidChanged = (rawSsid != cfg_->wifi.ssid);
  nextWifi.ssid = rawSsid;

  bool clearPass = server_.hasArg("clear_wifi_pass") && server_.arg("clear_wifi_pass") == "1";
  String rawPass = server_.hasArg("wifi_pass") ? server_.arg("wifi_pass") : "";
  if (!clearPass && !isValidWifiPass(rawPass.c_str())) {
    sendActionPage(400, "dan", "AQUACARE / INVALID WIFI", "Mật khẩu WiFi không hợp lệ",
                   "Mật khẩu WiFi tối đa 64 ký tự và không được chứa ký tự điều khiển.",
                   "", 0, true);
    return;
  }
  if (clearPass) {
    nextWifi.pass = "";
  } else if (!rawPass.isEmpty()) {
    nextWifi.pass = rawPass;
  } else if (ssidChanged) {
    // Đổi sang mạng WiFi mới nhưng không nhập mật khẩu -> coi như mạng mở, không dùng mật khẩu mạng cũ
    nextWifi.pass = "";
  }

  Serial.printf("[PORTAL] POST /save (customer WiFi): ssid='%s' pass=%s\n",
                nextWifi.ssid.c_str(),
                nextWifi.pass.isEmpty() ? "(open)" : "***");

  bool saved = onWifiSave_ ? onWifiSave_(nextWifi) : false;
  if (!saved) {
    sendActionPage(500, "dan", "AQUACARE / NVS ERROR", "Lưu WiFi thất bại",
                   "Không thể lưu thông tin WiFi vào thiết bị. Vui lòng thử lại.",
                   "", 0, true);
    return;
  }

  sendConnectingPage(nextWifi.ssid);
}

void PortalWeb::handleCustomerWifiReset() {
  if (!authorize()) return;
  if (!validatePostRequest()) return;

  Serial.println(F("[PORTAL] POST /wifi-reset requested (customer WiFi only)."));
  sendActionPage(200,
                 "warn",
                 "AQUACARE / WIFI CLEARED",
                 "Đã quên mạng WiFi hiện tại",
                 "Thiết bị đã xóa thông tin WiFi cũ và giữ nguyên toàn bộ cài đặt hệ thống. "
                 "Hãy kết nối lại vào WiFi của thiết bị để cài mạng WiFi mới.",
                 String(F("<div class=\"action-kv\"><span>WiFi thiết bị</span><strong>")) +
                     htmlEscape(apSsid_) +
                     F("</strong><span>Trang cài đặt</span><strong>http://192.168.4.1/</strong></div>"),
                 4,
                 true);
  if (onWifiReset_) onWifiReset_();
}

void PortalWeb::handleReboot() {
  if (!authorize()) return;
  if (!validatePostRequest()) return;

  Serial.println(F("[PORTAL] POST /reboot requested."));
  sendActionPage(200,
                 "warn",
                 "AQUACARE / REBOOTING",
                 "Đang khởi động lại thiết bị",
                 "Thiết bị AquaCare đang khởi động lại. Trang sẽ tự tải lại sau 6 giây.",
                 "",
                 6,
                 true);
  if (onReboot_) onReboot_();
}

void PortalWeb::handleApiStatus() {
  if (!authorize()) return;
  sendNoCacheHeaders();

  RuntimeStatus st = statusFn_ ? statusFn_() : RuntimeStatus{};
  JsonDocument doc;
  // CHỈ trả về các trường an toàn cho khách hàng; KHÔNG trả MQTT/TLS/CA/mật khẩu
  doc["fwVersion"] = FW_VERSION;
  doc["board"] = BOARD_MODEL;
  doc["macColon"] = st.macColon;
  doc["provisioned"] = st.factoryProvisioned;
  doc["state"] = ledStateToStr(st.ledState);
  doc["stateLabel"] = ledStateViLabel(st.ledState);
  doc["stateDetail"] = st.ledStateDetail;
  doc["wifiConnected"] = st.wifiConnected;
  doc["wifiSsid"] = cfg_ ? cfg_->wifi.ssid : "";
  doc["rssi"] = st.rssi;
  doc["mqttConnected"] = st.mqttConnected;
  doc["apActive"] = st.apActive;
  doc["apSsid"] = st.apSsid;
  doc["uptimeSec"] = st.uptimeSec;

  String out;
  serializeJson(doc, out);
  server_.send(200, "application/json; charset=utf-8", out);
}

void PortalWeb::handleApiScan() {
  if (!authorize()) return;
  sendNoCacheHeaders();

  // Nếu STA đang dở dang kết nối nền thì tạm dừng để WiFi.scanNetworks không trả WIFI_SCAN_FAILED (-2)
  if (WiFi.status() != WL_CONNECTED) {
    WiFi.disconnect(false);
  }
  int found = WiFi.scanNetworks(false, false, false, 200);
  std::vector<ScannedNetwork> uniqueNets;
  if (found > 0) {
    uniqueNets.reserve(static_cast<size_t>(found));
    for (int i = 0; i < found; ++i) {
      String ssid = WiFi.SSID(i);
      if (ssid.isEmpty()) continue;
      int32_t rssi = WiFi.RSSI(i);
      bool isOpen = (WiFi.encryptionType(i) == WIFI_AUTH_OPEN);

      bool merged = false;
      for (auto& existing : uniqueNets) {
        if (existing.ssid == ssid) {
          if (rssi > existing.rssi) {
            existing.rssi = rssi;
            existing.open = isOpen;
          }
          merged = true;
          break;
        }
      }
      if (!merged) {
        uniqueNets.push_back({ssid, rssi, isOpen});
      }
    }
    std::sort(uniqueNets.begin(), uniqueNets.end(), [](const ScannedNetwork& a, const ScannedNetwork& b) {
      return a.rssi > b.rssi;
    });
  }
  WiFi.scanDelete();

  JsonDocument doc;
  JsonArray arr = doc.to<JsonArray>();
  size_t limit = uniqueNets.size() < 12 ? uniqueNets.size() : 12;
  for (size_t i = 0; i < limit; ++i) {
    JsonObject obj = arr.add<JsonObject>();
    obj["ssid"] = uniqueNets[i].ssid;
    obj["rssi"] = uniqueNets[i].rssi;
    obj["open"] = uniqueNets[i].open;
  }

  String out;
  serializeJson(doc, out);
  server_.send(200, "application/json; charset=utf-8", out);
}

}  // namespace aquacare
