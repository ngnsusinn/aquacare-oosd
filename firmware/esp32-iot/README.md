# AquaCare ESP32-S3 IoT Firmware (`firmware/esp32-iot`)

Firmware ESP32-S3-N16R8 cho nút IoT AquaCare, bám sát:
- [`contracts/asyncapi.yaml`](../../contracts/asyncapi.yaml) (MQTT topics, payload `MqttTelemetry`, `MqttHeartbeat`, `MqttOfflineBatch`, `MqttAck` và các lệnh `SET_MASK`, `RELAY`, `FEEDER`, `SET_SAFETY_PARAMS`, `OTA`).
- [`hardware/pinout.md`](../../hardware/pinout.md) (OOP-10 bản 0.4).
- [`tools/node-simulator/simulator.py`](../../tools/node-simulator/simulator.py) (mô hình dữ liệu mẫu cho chế độ test `sim`).

## 1. Sơ đồ chân trên ESP32-S3-N16R8

| Chân | Chức năng | Ghi chú |
|---|---|---|
| `GPIO18` (`J22.11`) | `UART_ESP_RX` (UART1 RX, 115200 8N1) | Nối `PA9` (`UART_STM_TX`) của STM32 qua điện trở `R16` 1 kΩ |
| `GPIO17` (`J22.10`) | `UART_ESP_TX` (UART1 TX, 115200 8N1) | Nối `PA10` (`UART_STM_RX`) của STM32 qua điện trở `R17` 1 kΩ |
| `GPIO0` | Nút `BOOT` (mức thấp) | Giữ lúc khởi động hoặc giữ ≥ 3 giây để bật SoftAP Captive Portal |
| `GPIO48` | LED RGB tích hợp | Xanh dương nhấp nháy = SoftAP (chưa đặt WiFi); Vàng nhấp nháy = đang kết nối; Xanh lá = online (`uart`); Xanh ngọc = online (`sim`); Đỏ nhấp nháy = broker từ chối tài khoản (vẫn tự thử lại mỗi 30 giây) |

Không đụng các chân cấm trên bản N16R8: `GPIO33–37` (Flash/PSRAM), `GPIO19–20` (USB CDC/JTAG), `GPIO43–44` (UART0), `GPIO3/45/46`.

Giao thức khung UART1 giữa ESP32 và STM32:
- Chiều TX (`ESP32 -> STM32`): `<json>*<4HEX_CRC16>\n` dùng `CRC-16/CCITT-FALSE` (`poly=0x1021`, `init=0xFFFF`).
- Chiều RX (`STM32 -> ESP32`): nhận `<json>*<4HEX_CRC16>\n` (xác minh CRC-16) hoặc `<json>\n` thuần để tiện bring-up.

## 2. Hợp đồng MQTT

MAC MQTT dùng 12 ký tự hex viết hoa không dấu `:` (ví dụ `441BF6FDCA24`), còn giao diện Web/API dùng dạng có dấu `:` (`44:1B:F6:FD:CA:24`).

| Topic | Chiều | QoS | Mô tả |
|---|---|---|---|
| `aquacare/nodes/{MAC}/telemetry` | Publish | 1 | `{"seq":...,"recordedAt":"...Z","readings":{"PH":...,"TDS":...,"TEMP":...,"LEVEL":...}}` |
| `aquacare/nodes/{MAC}/heartbeat` | Publish | 0 | `{"uptimeSec":...,"fwVersion":"esp32-0.1.0","rssi":...}` (mỗi 15–30s, mặc định 20s) |
| `aquacare/nodes/{MAC}/offline-sync` | Publish | 1 | Đẩy lô FIFO từ bộ đệm vòng PSRAM (512 bản ghi, 5 bản ghi/lô) khi có mạng lại |
| `aquacare/nodes/{MAC}/commands` | Subscribe | 1 | Nhận `SET_MASK`, `RELAY`, `FEEDER`, `SET_SAFETY_PARAMS`, `OTA` (chống lặp 32 `commandId` gần nhất; chế độ `uart` chuyển tiếp xuống STM32 với timeout ACK 2,5s) |
| `aquacare/nodes/{MAC}/ack` | Publish | 1 | Trả `APPLIED`, `REJECTED_LOCAL`, `DUPLICATE`, `TIMEOUT` theo `commandId` |

## 3. Cấu hình động (lưu NVS, không hardcode mật khẩu)

### Xuất xưởng qua USB (Serial 115200)

1. Gõ `status`, lấy MAC 12 ký tự in hoa và PASS của SoftAP. Mạch tự tạo mật khẩu riêng khi khởi động lần đầu. Giữ kín log USB và file nhãn.
2. Tạo tài khoản broker theo MAC. Ví dụ cú pháp Serial (thay tên miền, MAC và mật khẩu bằng giá trị thật)
   ```text
   set mqtt mqtt.example.org 8883 441BF6FDCA24 "DEVICE_PASSWORD"
   ```
   Broker phải có chứng chỉ đúng tên miền với chuỗi tin cậy đến ISRG Root X1 (Let's Encrypt). Nếu VPS dùng CA khác, thay root công khai trong broker_ca.h trước khi build. Firmware đợi NTP rồi mới kết nối TLS. Các chế độ off/insecure và CA cũ trong NVS bị bỏ qua.
3. Chạy trong thư mục firmware/esp32-iot, thay URL ví dụ bằng trang kích hoạt thực tế
   ```powershell
   python -m pip install qrcode
   python label.py 441BF6FDCA24 https://example.org/activate
   ```
   Nhập PASS của SoftAP khi được hỏi. In SVG trong build/. QR thứ hai dùng quy ước đề xuất `?mac=441BF6FDCA24`, cần đối chiếu với S5-09 và S5-15 trước khi in hàng loạt.

### Cài WiFi bằng điện thoại

Quét QR 1, giữ kết nối dù điện thoại báo không có Internet. Mở http://192.168.4.1/ nếu trang chưa tự hiện. Nhập WiFi nhà 2,4 GHz. Để trống mật khẩu cho mạng mở. Khi mạch Online, chuyển điện thoại về mạng có Internet để quét QR 2.

Đèn xanh dương nháy khi chờ WiFi, vàng khi kết nối, xanh lá liên tục khi Online (xanh ngọc ở chế độ sim), đỏ nháy khi lỗi xác thực hoặc mất kết nối 30 giây. Giữ BOOT 3 giây để mở lại trang đổi mạng. Giữ BOOT ít nhất 8 giây rồi thả hoặc dùng lệnh USB `reset-cfg` để xóa hai khóa WiFi, giữ MQTT, PASS của SoftAP và số thứ tự bản tin. Giữ tên khóa NVS cũ để nâng cấp tại chỗ.

### Kiểm thử trên bo thật

- Dùng nhãn và điện thoại từ trạng thái chưa có WiFi. Kiểm tra heartbeat trên VPS, sau đó đổi sang hotspot 4G 2,4 GHz và kiểm tra lại.
- Thử sai mật khẩu và mạng không Internet. Kiểm tra đèn đỏ và khả năng nhập lại WiFi.
- Dùng tên DNS khác trỏ cùng broker nhưng ngoài SAN. Xác nhận TLS thất bại, khôi phục tên đúng và kiểm tra Online.
- Thử POST /save thêm mqtt_host (phải trả 400), GET /api/status (không trả thông tin), truy cập từ LAN (bị chặn).
- Chạy reset-cfg, so sánh status và kết nối lại chỉ với WiFi để kiểm chứng tài khoản MQTT còn hoạt động.

## 4. Build và nạp bằng Arduino CLI

Cài thư viện phụ thuộc (chỉ cần chạy một lần):
```powershell
arduino-cli lib install "ArduinoJson" "MQTT"
```

> **Lưu ý quan trọng trên Windows:** Nếu thư mục `Documents` của người dùng nằm trong đường dẫn chứa dấu tiếng Việt hoặc khoảng trắng/OneDrive (ví dụ `OneDrive\Tài liệu\Arduino\libraries`), trình biên dịch GCC của ESP32 có thể báo lỗi tìm header. Hãy đặt/cài thư viện vào một thư mục thuần ASCII như `%LOCALAPPDATA%\Arduino15\libraries` và luôn truyền `--libraries $LIBS` khi chạy `arduino-cli compile`.

### Cách 1: Cổng USB-C UART0 qua chip CH343 (cổng bên phải, ví dụ `COM5` — `CDCOnBoot=default`)
Dùng `CDCOnBoot=default` để log boot và Serial CLI đi qua cổng UART0 của chip CH343:
```powershell
$FQBN = "esp32:esp32:esp32s3:FlashSize=16M,FlashMode=qio,PartitionScheme=app3M_fat9M_16MB,PSRAM=opi,CDCOnBoot=default,USBMode=hwcdc"
$LIBS = "$env:LOCALAPPDATA\Arduino15\libraries"
arduino-cli compile --fqbn $FQBN --libraries $LIBS firmware/esp32-iot
arduino-cli upload -p COM5 --fqbn $FQBN firmware/esp32-iot
```

### Cách 2: Cổng USB Native OTG (cổng bên trái, ví dụ `COM9` — `CDCOnBoot=cdc`)
Dùng `CDCOnBoot=cdc` để log boot và Serial CLI đi qua cổng USB CDC tích hợp của ESP32-S3:
```powershell
$FQBN = "esp32:esp32:esp32s3:FlashSize=16M,FlashMode=qio,PartitionScheme=app3M_fat9M_16MB,PSRAM=opi,CDCOnBoot=cdc,USBMode=hwcdc"
$LIBS = "$env:LOCALAPPDATA\Arduino15\libraries"
arduino-cli compile --fqbn $FQBN --libraries $LIBS firmware/esp32-iot
arduino-cli upload -p COM9 --fqbn $FQBN firmware/esp32-iot
```
