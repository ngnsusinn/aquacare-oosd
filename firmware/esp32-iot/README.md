# AquaCare ESP32-S3 IoT Firmware (`firmware/esp32-iot`)

Firmware ESP32-S3-N16R8 cho nút IoT AquaCare, bám sát:
- [`contracts/asyncapi.yaml`](../../contracts/asyncapi.yaml) (MQTT topics, payload `MqttTelemetry`, `MqttHeartbeat`, `MqttOfflineBatch`, `MqttAck` và các lệnh `SET_MASK`, `RELAY`, `SET_RELAY_SCHEDULE`, `FEEDER`, `SET_SAFETY_PARAMS`, `OTA`).
- [`hardware/pinout.md`](../../hardware/pinout.md) (OOP-10 bản 0.4).
- [`tools/node-simulator/simulator.py`](../../tools/node-simulator/simulator.py) (mô hình dữ liệu mẫu cho chế độ test `sim`).

## 1. Sơ đồ chân trên ESP32-S3-N16R8

| Chân | Chức năng | Ghi chú |
|---|---|---|
| `GPIO18` (`J22.11`) | `UART_ESP_RX` (UART1 RX, 115200 8N1) | Nối `PA9` (`UART_STM_TX`) của STM32 qua điện trở `R16` 1 kΩ |
| `GPIO17` (`J22.10`) | `UART_ESP_TX` (UART1 TX, 115200 8N1) | Nối `PA10` (`UART_STM_RX`) của STM32 qua điện trở `R17` 1 kΩ |
| `GPIO0` | Nút `BOOT` (mức thấp) | Giữ ≥ 3 giây khi mạch đang chạy (hoặc ngay sau khi cấp nguồn/nhả nút `RST`, không giữ trước lúc cấp nguồn vì `GPIO0` là chân strapping ROM Download của ESP32-S3) để xóa WiFi của khách (`reset-wifi`) và mở SoftAP cài WiFi mới; **giữ nguyên toàn bộ thông số xuất xưởng** (MQTT, mật khẩu WiFi của mạch, `seq`, lịch rơ-le) |
| `GPIO48` | LED RGB tích hợp | Xem bảng 4 trạng thái LED ở mục 1.1 bên dưới |

Không đụng các chân cấm trên bản N16R8: `GPIO33–37` (Flash/PSRAM), `GPIO19–20` (USB CDC/JTAG), `GPIO43–44` (UART0), `GPIO3/45/46`.

### 1.1. Bảng 4 trạng thái LED (`GPIO48`)

| Trạng thái (`state`) | Màu & Nhịp LED | Ý nghĩa |
|---|---|---|
| `waiting_wifi` | **Xanh dương nhấp nháy** (500 ms bật / 500 ms tắt) | Chờ cài đặt WiFi (SoftAP đang mở chờ xuất xưởng hoặc chờ khách chọn WiFi 2,4 GHz) |
| `connecting` | **Vàng cam nhấp nháy** (500 ms bật / 500 ms tắt) | Đang kết nối WiFi STA hoặc đang bắt tay MQTT TLS |
| `online` | **Xanh lá sáng liên tục** | Đã kết nối WiFi và MQTT TLS trực tuyến |
| `error` | **Đỏ nhấp nháy nhanh** (250 ms bật / 250 ms tắt) | Lỗi kết nối: sai mật khẩu WiFi / không tìm thấy WiFi 2,4 GHz / không có Internet (≥ 2 lần lỗi MQTT) / lỗi chứng chỉ TLS hoặc sai tên miền / MQTT từ chối tài khoản / mạch chưa xuất xưởng |

Giao thức khung UART1 giữa ESP32 và STM32:
- Chiều TX (`ESP32 -> STM32`): `<json>*<4HEX_CRC16>\n` dùng `CRC-16/CCITT-FALSE` (`poly=0x1021`, `init=0xFFFF`).
- Chiều RX (`STM32 -> ESP32`): nhận `<json>*<4HEX_CRC16>\n` (xác minh CRC-16) hoặc `<json>\n` thuần để tiện bring-up.

## 2. Hợp đồng MQTT & Bảo mật TLS

MAC MQTT dùng 12 ký tự hex viết hoa không dấu `:` (ví dụ `441BF6FDCA24`), còn giao diện Web/API và nhãn dán dùng dạng có dấu `:` (`44:1B:F6:FD:CA:24`).

- Mặc định kết nối `mqtt.aquacare.vn:8883` với `TLS = ca` (`TlsMode::VerifyCA`).
- Firmware nhúng sẵn chứng chỉ gốc công khai **Let's Encrypt ISRG Root X1** (`broker_ca.h`, hiệu lực đến `2035-06-04`), không cần dán CA PEM khi dùng broker có chứng chỉ Let's Encrypt. Nếu dùng broker nội bộ (self-signed CA), kỹ thuật viên có thể dán CA PEM riêng lúc xuất xưởng.

| Topic | Chiều | QoS | Mô tả |
|---|---|---|---|
| `aquacare/nodes/{MAC}/telemetry` | Publish | 1 | `{"seq":...,"recordedAt":"...Z","readings":{"PH":...,"TDS":...,"TEMP":...,"LEVEL":...}}` |
| `aquacare/nodes/{MAC}/heartbeat` | Publish | 0 | `{"uptimeSec":...,"fwVersion":"esp32-0.1.0","relayBitmap":...,"adcMask":...,"rssi":...}` (mỗi 15–30s, mặc định 20s) |
| `aquacare/nodes/{MAC}/offline-sync` | Publish | 1 | Đẩy lô FIFO từ bộ đệm vòng PSRAM (512 bản ghi, 5 bản ghi/lô) khi có mạng lại |
| `aquacare/nodes/{MAC}/commands` | Subscribe | 1 | Nhận `SET_MASK`, `RELAY`, `SET_RELAY_SCHEDULE`, `FEEDER`, `SET_SAFETY_PARAMS`, `OTA` (chống lặp 32 `commandId` gần nhất; chế độ `uart` chuyển tiếp xuống STM32 với timeout ACK 2,5s) |
| `aquacare/nodes/{MAC}/ack` | Publish | 1 | Trả `APPLIED`, `REJECTED_LOCAL`, `DUPLICATE`, `TIMEOUT` theo `commandId` |

## 3. Tách cài đặt xuất xưởng và cài đặt WiFi của khách (OOP-53 / S4-15)

Dữ liệu NVS được tách thành 4 namespace độc lập (mọi tên ≤ 15 ký tự):
- `aquacare-fac`: Thông số xuất xưởng (`provisioned`, `mqtt_host`, `mqtt_port`, `mqtt_user`, `mqtt_pass`, `portal_pass`, `tls_mode`, `ca_pem`, `data_mode`, `tel_sec`, `hb_sec`, `adc_mask`).
- `aquacare-wifi`: Chỉ lưu WiFi của khách (`wifi_ssid`, `wifi_pass`).
- `aquacare-sys`: Lưu bộ đếm `seq`.
- `aquacare-sched`: Lưu lịch hẹn giờ rơ-le bơm & sục khí (`relay_scheduler.cpp`).

### Bước 1: Cài đặt xuất xưởng (dành cho kỹ thuật viên trước khi giao máy)

Có 2 cách thực hiện cài đặt xuất xưởng:

1. **Qua cáp USB Serial CLI (khuyên dùng cho dây chuyền nạp/kiểm tra):**
   ```text
   provision mqtt.aquacare.vn "<MQTT_PASSWORD>" "<SOFTAP_PASS_8_63>"
   ```
   - Tự động đặt `TLS = ca`, lưu vào `aquacare-fac`, khóa chế độ xuất xưởng (`provisioned = YES`) và cập nhật mật khẩu WiFi SoftAP khớp với nhãn in trên vỏ máy.
   - Có thể đổi riêng mật khẩu WiFi SoftAP bằng lệnh `set portal-pass "<PASS>"`.
2. **Qua SoftAP khi mạch chưa xuất xưởng (`provisioned = NO`):**
   - Kết nối vào WiFi `AquaCare-Setup-<4 ký tự cuối MAC>` và mở `http://192.168.4.1/`.
   - Nhập `MQTT Host`, `MQTT Port`, `MQTT Password`, tùy chọn `Mật khẩu WiFi SoftAP` (8–63 ký tự) và `Data Mode`, sau đó bấm **Lưu & Khóa cài đặt xuất xưởng**.
   - **Sau khi lưu, `/factory` và `/factory/save` lập tức bị khóa (`403 Forbidden`)**; không thể truy cập từ mạng LAN và chỉ có thể thay đổi lại khi cắm cáp USB chạy CLI (`provision` / `set mqtt` / `factory-reset confirm`).

Mọi mật khẩu (`mqttPass`, `portalPass`, `wifiPass`) **không bao giờ** hiển thị dạng rõ trên trang Web, API JSON `/api/status`, hay Serial log khi khởi động / lệnh `status`.

### Bước 2: Cài đặt WiFi của khách (chỉ chọn WiFi 2,4 GHz trên điện thoại)

Sau khi đã xuất xưởng, thiết bị luôn chạy ở **Chế độ khách hàng**:
- Khi khách bật nguồn lần đầu (hoặc giữ nút `BOOT` ≥ 3 giây để đổi WiFi mới, hoặc sai mật khẩu WiFi 2 lần, hoặc mất kết nối WiFi quá 30 giây), mạch tự mở SoftAP WPA2 `AquaCare-Setup-<4 ký tự cuối MAC>` tại `http://192.168.4.1/`.
- Captive Portal tự chuyển hướng về `http://192.168.4.1/` trên Android/iOS/Windows.
- Giao diện khách hàng **chỉ hiển thị**: trạng thái kết nối 4 mức, địa chỉ MAC, cảnh báo nổi bật **"Chỉ hỗ trợ WiFi 2,4 GHz"** (ESP32-S3 không hỗ trợ 5 GHz), nút **Quét WiFi 2,4 GHz**, ô **Tên WiFi (SSID)**, ô **Mật khẩu WiFi**, nút **Lưu & Kết nối WiFi**, và nút **Quên WiFi hiện tại**.
- Khách hàng hoàn toàn không thấy và không thể sửa `MQTT Host/Port/User/Pass`, `TLS`, `CA PEM`, hay chế độ xuất xưởng (`POST /save` chỉ đọc trường WiFi và bỏ qua mọi trường khác; `POST /wifi-reset` chỉ xóa `aquacare-wifi`).
- Sau khi bấm **Lưu & Kết nối WiFi**, trang tự theo dõi `GET /api/status` mỗi 2 giây và báo kết quả trực tiếp (thành công hoặc báo sai mật khẩu WiFi để nhập lại).
- Khi đã có WiFi và 3 phút không ai mở trang cài đặt, SoftAP tự đóng.

## 4. Tạo nhãn dán QR cho thiết bị (`label_generator.py`)

Công cụ [`firmware/esp32-iot/label_generator.py`](./label_generator.py) (chỉ dùng Python 3 chuẩn, không cần thư viện ngoài) tạo tem nhãn kích thước 90 mm × 60 mm (SVG hoặc HTML sẵn in) dán lên vỏ hộp/mạch gồm 2 mã QR và thông tin MAC:
- **QR 1 (WiFi SoftAP):** chuẩn `WIFI:T:WPA;S:AquaCare-Setup-<4HEX>;P:<PASSWORD>;;` — khách quét bằng camera điện thoại để tự nối vào WiFi cài đặt của mạch.
- **QR 2 (Kích hoạt thiết bị):** đường dẫn kích hoạt kèm MAC trên ứng dụng AquaCare (mặc định `https://app.aquacare.vn/activate?mac=...`) sau khi LED chuyển xanh lá.

Ví dụ chạy tạo nhãn dán:
```powershell
python firmware/esp32-iot/label_generator.py `
  --mac 44:1B:F6:FD:CA:24 `
  --url https://app.aquacare.vn/activate `
  --password-stdin `
  --format html `
  --output label_CA24.html
```
Hoặc truyền trực tiếp `--password "<PORTAL_PASS>"` (nhớ dùng `--password-stdin` khi không muốn lưu mật khẩu trong lịch sử shell). Đảm bảo mật khẩu khớp với `portal_pass` đã nạp bằng `provision` hoặc `set portal-pass`.

## 5. Danh sách lệnh USB Serial CLI (115200 baud)

```text
help                                                          - Hiển thị danh sách lệnh
status                                                        - Xem trạng thái mạch, LED, WiFi, MQTT, UART (đã ẩn toàn bộ mật khẩu)
provision <mqtt_host> <mqtt_pass> [portal_pass] [user] [port] - Cài đặt xuất xưởng một lệnh (TLS=ca, khóa /factory)
set portal-pass <pass>                                        - Đặt mật khẩu WiFi SoftAP (8..63 ký tự ASCII)
set mqtt <host> <port> [user] [pass]                          - Cập nhật thông số MQTT xuất xưởng
set ca-clear                                                  - Xóa CA PEM tùy chỉnh để dùng ISRG Root X1 nhúng sẵn
set wifi <ssid> [pass]                                        - Đặt WiFi của khách qua USB
set tls <ca|insecure|off>                                     - Đổi chế độ TLS chẩn đoán (chỉ dùng qua USB; nhớ trả về 'ca')
set mode <uart|sim>                                           - Chọn chế độ dữ liệu (uart=STM32, sim=giả lập E2E)
set interval <tel_sec> [hb_sec]                               - Chu kỳ telemetry (1-3600s) & heartbeat (15-30s)
reset-wifi                                                    - Xóa CHỈ WiFi của khách, giữ nguyên toàn bộ cài đặt xuất xưởng & lịch rơ-le
factory-reset confirm                                         - Xóa sạch toàn bộ WiFi + xuất xưởng + lịch rơ-le, sinh portal-pass mới
ap <on|off>                                                   - Bật / tắt SoftAP Captive Portal
sim-once                                                      - Gửi hoặc đệm 1 mẫu telemetry giả lập
uart-tx <json>                                                - Gửi khung JSON kèm CRC-16 xuống STM32 UART1
reboot                                                        - Khởi động lại ESP32-S3
```

### Hẹn giờ bơm & sục khí chạy tại bo (`relay_scheduler.cpp`, OOP-87, V-44)
- Lệnh `SET_RELAY_SCHEDULE` kiểm tra lịch không chồng nhau (giờ Việt Nam `UTC+07:00`, hỗ trợ qua nửa đêm, thời lượng tối đa `86400` giây), lưu bền vững vào phân vùng NVS Flash (`aquacare-sched`) để không mất sau khi mất điện hoặc khi khách đổi WiFi (`reset-wifi`).
- Vòng lặp `loop()` tự đánh giá lịch mỗi 500 ms kể cả khi mất WiFi/MQTT và gửi lệnh `RELAY` qua UART1 tới STM32F411CEU6 (hoặc cập nhật `relayBitmap` ở chế độ `sim`).
- Khi đồng hồ nội chưa có giờ NTP / bị mất giờ: bo không chạy lịch, giữ nguyên trạng thái rơ-le cuối và ghi log lỗi `[SCHED] ERROR`.
- Khi người dùng gửi lệnh tay `RELAY` trong lúc lịch đang chạy, bo ưu tiên lệnh tay cho phần còn lại của khung giờ đó và tự chạy lại ở khung giờ kế tiếp.

## 6. Build và nạp bằng Arduino CLI

Cài thư viện phụ thuộc (chỉ cần chạy một lần):
```powershell
arduino-cli lib install "ArduinoJson" "MQTT"
```

> **Lưu ý trên Windows:** Nếu thư mục `Documents` nằm trong đường dẫn chứa dấu tiếng Việt hoặc OneDrive, hãy đặt thư viện ở đường dẫn thuần ASCII (ví dụ `%LOCALAPPDATA%\Arduino15\libraries`) và truyền `--libraries $LIBS` khi chạy `arduino-cli compile`.

### Cách 1: ESP32-S3-N16R8 qua cổng UART0 (CH343 — `CDCOnBoot=default`)
```powershell
$FQBN = "esp32:esp32:esp32s3:FlashSize=16M,FlashMode=qio,PartitionScheme=app3M_fat9M_16MB,PSRAM=opi,CDCOnBoot=default,USBMode=hwcdc"
$LIBS = "$env:LOCALAPPDATA\Arduino15\libraries"
arduino-cli compile --fqbn $FQBN --libraries $LIBS firmware/esp32-iot
arduino-cli upload -p COM5 --fqbn $FQBN firmware/esp32-iot
```

### Cách 2: ESP32-S3-N16R8 qua cổng USB Native OTG (`CDCOnBoot=cdc`)
```powershell
$FQBN = "esp32:esp32:esp32s3:FlashSize=16M,FlashMode=qio,PartitionScheme=app3M_fat9M_16MB,PSRAM=opi,CDCOnBoot=cdc,USBMode=hwcdc"
$LIBS = "$env:LOCALAPPDATA\Arduino15\libraries"
arduino-cli compile --fqbn $FQBN --libraries $LIBS firmware/esp32-iot
arduino-cli upload -p COM9 --fqbn $FQBN firmware/esp32-iot
```

### Kiểm tra biên dịch nhanh với `arduino:esp32:nano_nora` (ESP32-S3)
```powershell
arduino-cli compile --fqbn arduino:esp32:nano_nora:USBMode=hwcdc --warnings default firmware/esp32-iot
```
