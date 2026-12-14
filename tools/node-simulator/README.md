# Bộ giả lập bo mạch (OOP-6)

Gửi telemetry và heartbeat lên Mosquitto đúng hợp đồng [`contracts/asyncapi.yaml`](../../contracts/asyncapi.yaml), thay cho bo mạch thật trong lúc phát triển, thử tải, thử mất mạng và demo.

| Topic | QoS | Payload |
|---|---|---|
| `aquacare/nodes/{mac}/telemetry` | 1 | `MqttTelemetry`: `seq` tăng dần, `recordedAt` (UTC), `readings` đủ `PH`, `TDS`, `TEMP`, `LEVEL` |
| `aquacare/nodes/{mac}/heartbeat` | 0 | `MqttHeartbeat`: `uptimeSec`, `fwVersion`, `rssi` |

## 1. Chạy Mosquitto

```bash
cd deploy
docker compose up -d mqtt-broker
docker compose logs -f mqtt-broker   # xem log, kể cả các publish bị ACL chặn ("Denied PUBLISH")
```

Broker nghe ở `localhost:1883`, bắt buộc đăng nhập (`deploy/mosquitto/`):

- `acl`: bo mạch dùng **MAC làm username**, chỉ được publish vào topic có MAC của mình và chỉ nhận `commands` của mình. Chỉ `svc-iot-device` được publish vào `commands`.
- `passwd`: tài khoản **chỉ dùng cho dev**:

| Username | Mật khẩu |
|---|---|
| `A1B2C3D4E5F6` | `sim-dev-pass` |
| `B1B2C3D4E5F6` | `sim-dev-pass` |
| `svc-iot-device` | `iot-dev-pass` |

Thêm một bo mạch giả lập khác (chạy trong thư mục `deploy`):

```bash
docker compose run --rm --no-deps -v ./mosquitto:/work mqtt-broker mosquitto_passwd -b /work/passwd <MAC> <mật khẩu>
docker compose restart mqtt-broker
```

Trên Git Bash (Windows), thêm `MSYS_NO_PATHCONV=1` vào đầu lệnh `docker compose run`. Nếu không, Git Bash đổi `/work/passwd` thành đường dẫn Windows.

## 2. Chạy giả lập

Cần Python 3.11.

```bash
cd tools/node-simulator
pip install -r requirements.txt
export MQTT_PASSWORD=sim-dev-pass          # PowerShell: $env:MQTT_PASSWORD="sim-dev-pass"
python simulator.py --mac A1B2C3D4E5F6
```

| Tham số | Ý nghĩa |
|---|---|
| `--mac` | MAC bo mạch (bắt buộc), 12 ký tự hex, chấp nhận cả dạng `a1:b2:...` |
| `--interval 5` | Chu kỳ gửi telemetry (giây) |
| `--heartbeat 20` | Chu kỳ heartbeat, 15–30 giây |
| `--ph 5.5`, `--tds`, `--temp`, `--level` | Ép một kênh luôn bằng giá trị đã cho, ví dụ để thử cảnh báo vượt ngưỡng |
| `--drop 60 --drop-after 30` | Sau 30 giây chạy, giả mất mạng 60 giây: ngắt kết nối, ngừng gửi cả telemetry lẫn heartbeat, rồi tự kết nối lại. Bản tin trong lúc mất mạng bị bỏ, không gửi bù (offline-sync làm ở Sprint 4) |
| `--count 100` | Dừng sau 100 bản tin telemetry |
| `--host`, `--port`, `--username`, `--password` | Mặc định `localhost`, `1883`, username là MAC, mật khẩu lấy từ `MQTT_PASSWORD` |
| `--seq-start` | `seq` đầu tiên. Mặc định là Unix time, nên chạy lại giả lập không bị `svc-iot-device` coi là bản tin trùng |

Hành vi khi lỗi:

- Sai mật khẩu: broker từ chối, giả lập thoát với mã `1`.
- Broker tắt hoặc mất kết nối: giả lập tự kết nối lại khi broker lên, chờ giữa các lần thử từ 1 đến 30 giây.
