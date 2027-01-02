# Bộ giả lập bo mạch (OOP-6)

Gửi telemetry và heartbeat lên Mosquitto đúng hợp đồng [`contracts/asyncapi.yaml`](../../contracts/asyncapi.yaml), thay cho bo mạch thật trong lúc phát triển, thử tải, thử mất mạng và demo.

| Topic | QoS | Payload |
|---|---|---|
| `aquacare/nodes/{mac}/telemetry` | 1 | `MqttTelemetry`: `seq` tăng dần, `recordedAt` (UTC), `readings` theo mặt nạ `PH`, `TDS`, `TEMP`, `LEVEL` |
| `aquacare/nodes/{mac}/heartbeat` | 0 | `MqttHeartbeat`: `uptimeSec`, `fwVersion`, `rssi` |
| `aquacare/nodes/{mac}/commands` | 1 | Nhận `RELAY`, `SET_MASK`, `SET_RELAY_SCHEDULE` |
| `aquacare/nodes/{mac}/ack` | 1 | `commandId`, `status`, kèm `relayBitmap`, `adcMask` |
| `aquacare/nodes/{mac}/offline-sync` | 1 | `batchId`, `records` từ cũ đến mới |

**Khi dùng trong báo cáo, ghi rõ “Dữ liệu giả lập AquaCare”.** Heartbeat có phiên bản firmware bắt đầu bằng `sim-`.

## 1. Chạy Mosquitto (Dynamic Security — OOP-52)

```bash
cd deploy
docker compose up -d --build mqtt-broker
docker compose logs -f mqtt-broker   # xem log, kể cả các publish bị ACL chặn ("Denied PUBLISH")
```

Broker chỉ nghe ở `127.0.0.1:1883` (không mở ra LAN vì không có TLS), sử dụng **Mosquitto Dynamic Security** (`infra/mosquitto/Dockerfile` + `/mosquitto/data/dynamic-security.json`) và **không có file `passwd`/`acl` hay tài khoản MAC tĩnh nào trong repo**:

- Hai tài khoản hệ thống mặc định cho dev trong `deploy/docker-compose.yml`:
  - `svc-iot-device` / `iot-dev-pass` (role `service-iot`: subscribe telemetry/heartbeat/offline-sync/ack, publish `commands`).
  - `aquacare_admin` / `admin-dev-pass` (role `admin`: quản trị `$CONTROL/dynamic-security/#`).
- **Cấp tài khoản động theo MAC (khuyên dùng khi chạy full stack cùng `svc-iot-device`, chỉ vai trò `ADMIN`):**
  - Cấp mới (trả mật khẩu 1 lần, có hiệu lực ngay; `{mac}` trên đường dẫn REST dùng dạng viết hoa có dấu hai chấm `XX:XX:XX:XX:XX:XX`, `username` trả về là 12 ký tự hex `A1B2C3D4E5F6`):
    ```bash
    curl -fsS -X POST "https://localhost:8443/api/v1/devices/A1:B2:C3:D4:E5:F6/credentials" \
      -H "Authorization: Bearer <JWT_ADMIN>"
    ```
  - Cấp lại mật khẩu mới (mật khẩu cũ hết hiệu lực ngay):
    ```bash
    curl -fsS -X POST "https://localhost:8443/api/v1/devices/A1:B2:C3:D4:E5:F6/credentials" \
      -H "Authorization: Bearer <JWT_ADMIN>" \
      -H "Content-Type: application/json" \
      -d '{"reissue":true}'
    ```
  - Thu hồi tài khoản MAC (ngắt luôn phiên đang kết nối):
    ```bash
    curl -fsS -X DELETE "https://localhost:8443/api/v1/devices/A1:B2:C3:D4:E5:F6/credentials" \
      -H "Authorization: Bearer <JWT_ADMIN>"
    ```
- **Tạo nhanh tài khoản bo giả lập khi chạy độc lập `deploy/docker-compose.yml` (không chạy `svc-iot-device`):**
  ```bash
  # Ví dụ cấp tài khoản cho MAC A1B2C3D4E5F6 bằng mosquitto_ctrl dynsec (thay <PASS> bằng mật khẩu dev của bạn)
  docker compose exec mqtt-broker sh -eu -c '
    MAC="A1B2C3D4E5F6"; PASS="<PASS>"
    AUTH="-h 127.0.0.1 -p 1883 -u aquacare_admin -P admin-dev-pass"
    mosquitto_ctrl $AUTH dynsec createRole "device-$MAC"
    for t in telemetry heartbeat offline-sync ack; do
      mosquitto_ctrl $AUTH dynsec addRoleACL "device-$MAC" publishClientSend "aquacare/nodes/$MAC/$t" allow -1
    done
    mosquitto_ctrl $AUTH dynsec addRoleACL "device-$MAC" subscribeLiteral "aquacare/nodes/$MAC/commands" allow -1
    mosquitto_ctrl $AUTH dynsec addRoleACL "device-$MAC" publishClientReceive "aquacare/nodes/$MAC/commands" allow -1
    mosquitto_ctrl $AUTH dynsec addRoleACL "device-$MAC" unsubscribeLiteral "aquacare/nodes/$MAC/commands" allow -1
    mosquitto_ctrl $AUTH dynsec createClient "$MAC" -p "$PASS"
    mosquitto_ctrl $AUTH dynsec addClientRole "$MAC" "device-$MAC" -1
  '
  ```
  Tài khoản đã tạo được lưu bền vững trong volume `mosquitto-data` (`/mosquitto/data/dynamic-security.json`) và giữ nguyên sau `docker compose restart mqtt-broker`.

## 2. Chạy giả lập

Cần Python 3.11.

```bash
cd tools/node-simulator
pip install -r requirements.txt
export MQTT_PASSWORD="<mật_khẩu_MAC_được_cấp>"   # PowerShell: $env:MQTT_PASSWORD="<mật_khẩu_MAC_được_cấp>"
python simulator.py --mac A1B2C3D4E5F6
```

| Tham số | Ý nghĩa |
|---|---|
| `--mac` | MAC bo mạch (bắt buộc), 12 ký tự hex, chấp nhận cả dạng `a1:b2:...` |
| `--interval 5` | Chu kỳ gửi telemetry (giây) |
| `--heartbeat 20` | Chu kỳ heartbeat, 15–30 giây |
| `--ph 5.5`, `--tds`, `--temp`, `--level` | Ép một kênh luôn bằng giá trị đã cho, ví dụ để thử cảnh báo vượt ngưỡng. Không nhận `nan`, `inf` |
| `--drop 60 --drop-after 30` | Sau 30 giây chạy, giả mất mạng 60 giây: ngắt kết nối, ngừng gửi cả telemetry lẫn heartbeat, rồi tự kết nối lại. Vẫn lưu mẫu để gửi bù sau khi nối lại |
| `--count 100` | Tạo 100 mẫu gồm cả mẫu ngoại tuyến rồi dừng sau khi gửi hết. Chờ tối đa 10 giây để broker xác nhận (QoS 1, MQTT 5). Bản tin broker từ chối (ví dụ ACL) không tính. Thiếu xác nhận thì thoát mã `2` và ghi số thực tế |
| `--host`, `--port`, `--username`, `--password` | Mặc định `localhost`, `1883`, username là MAC, mật khẩu lấy từ `MQTT_PASSWORD` |
| `--tls` | Bật kết nối TLS 1.2+ (MQTTS) có kiểm tra chuỗi CA và hostname. Tự động bật khi `--port 8883` hoặc có truyền `--ca-cert` |
| `--ca-cert <file>` | File chứng chỉ CA định dạng PEM để xác minh broker (mặc định dùng kho CA hệ thống, tương thích Let's Encrypt). Hữu ích khi dùng Dev CA nội bộ hoặc kiểm thử từ chối CA khác |
| `--seq-start` | `seq` đầu tiên. Mặc định chạy tiếp `seq` của MAC đó, lưu ở `tools/node-simulator/.state/<MAC>.json` trước mỗi lần gửi (lần đầu lấy Unix time). Nhờ vậy chạy lại, kể cả sau khi bị dừng đột ngột, cũng không bị `svc-iot-device` coi là bản tin trùng |

### Kết nối TLS lên VPS (S3-14)

Khi broker Mosquitto trên VPS dùng chứng chỉ Let's Encrypt ở cổng `8883`, bộ giả lập dùng mặc định kho CA hệ thống (không cần truyền `--ca-cert`):

```bash
export MQTT_PASSWORD="<mật_khẩu_MAC_trên_VPS>"
python simulator.py --mac A1B2C3D4E5F6 --host mqtt.example.com --port 8883 --tls
```

Kiểm thử ca lỗi chứng chỉ (AC #5 — client kiểm bằng CA khác phải bị từ chối):

```bash
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=Untrusted-CA" -keyout /tmp/fake-ca.key -out /tmp/fake-ca.crt
python simulator.py --mac A1B2C3D4E5F6 --host mqtt.example.com --port 8883 --tls --ca-cert /tmp/fake-ca.crt --count 1
# Kỳ vọng: báo lỗi xác minh chứng chỉ TLS và thoát mã 3
```

### Hành vi khi lỗi

- Sai mật khẩu: broker từ chối, giả lập thoát với mã `1`.
- Nếu broker không xác nhận đủ số mẫu hoặc người chạy nhấn Ctrl+C trước khi hoàn tất `--count N`, tiến trình thoát mã `2`. Khi chạy liên tục, Ctrl+C trả mã `0`.
- Sai CA, sai hostname hoặc chứng chỉ TLS không hợp lệ khiến giả lập dừng với mã `3`. Sai chứng chỉ vẫn bị phát hiện khi broker lên muộn hoặc khi giả lập tự kết nối lại.
- Broker tắt hoặc mất kết nối: giả lập tự kết nối lại khi broker lên, chờ giữa các lần thử từ 1 đến 30 giây.

Giới hạn của `seq`: chỉ không trùng khi các lần chạy cùng MAC diễn ra tuần tự trên cùng một máy. Hai giả lập cùng MAC chạy song song, chạy từ máy khác, hoặc xóa thư mục `.state` thì có thể trùng. Khi đó tự đặt `--seq-start` lớn hơn các `seq` đã gửi.

## 3. Chạy hai bo và thử lệnh

Sau khi đã cấp tài khoản động cho `A1B2C3D4E5F6` và `B1B2C3D4E5F6` ở Mục 1, mở hai terminal tại `tools/node-simulator`, mỗi terminal chạy một dòng với mật khẩu tương ứng của từng MAC:

```bash
python simulator.py --mac A1B2C3D4E5F6 --password "<mật_khẩu_A1B2>"
python simulator.py --mac B1B2C3D4E5F6 --password "<mật_khẩu_B1B2>" --drop-after 30 --drop 1800
```

Từ terminal thứ ba dùng Mosquitto CLI để nghe cả hai bo. Chạy các lệnh publish ở terminal khác (Bash).

```bash
mosquitto_sub -u svc-iot-device -P iot-dev-pass -t 'aquacare/nodes/+/#' -v
mosquitto_pub -u svc-iot-device -P iot-dev-pass -q 1 -t aquacare/nodes/A1B2C3D4E5F6/commands -m '{"cmd":"RELAY","relay":"PUMP","on":true,"commandId":"r1"}'
mosquitto_pub -u svc-iot-device -P iot-dev-pass -q 1 -t aquacare/nodes/A1B2C3D4E5F6/commands -m '{"cmd":"SET_MASK","adcMask":5,"commandId":"m1"}'
```

`RELAY` nhận `PUMP` hoặc `AERATOR` và giá trị boolean. `adcMask` từ 0 đến 15, các bit 0–3 lần lượt bật PH, TDS, TEMP, LEVEL. Giá trị 5 chỉ giữ PH và TEMP. Mẫu cũ giữ nguyên kênh tại thời điểm đo.

Khi `adcMask = 0`, bo ngừng lấy mẫu, không cấp seq và không tăng bộ đếm `--count`. Bo vẫn gửi heartbeat, nhận lệnh và gửi các mẫu đã lưu. Bật lại ít nhất một kênh để tiếp tục đo.

ACK thành công là `APPLIED`. Sai lệnh có ID hợp lệ trả `REJECTED_LOCAL`. Dùng lại ID đã xử lý trả `DUPLICATE`, kể cả sau restart. JSON hỏng hoặc thiếu ID hợp lệ chỉ ghi cảnh báo. Dùng ID mới cho mỗi thao tác mới.

## 4. Thử lỗi và khôi phục

Bo chọn topic theo kết nối lúc đo. Mẫu đo khi có mạng đi qua `telemetry` dù đang chờ gửi bù. Chỉ các mẫu ngoại tuyến liên tiếp mới được gom lô `offline-sync`. Hàng đợi giữ thứ tự và topic qua lần khởi động lại. Mẫu tồn từ phiên bản cũ chưa có nhãn được coi là ngoại tuyến.

- `--no-ack` vẫn xử lý lệnh nhưng bỏ ACK. `--ack-delay 3` trì hoãn ACK 3 giây mà vẫn đo bình thường.
- `SET_RELAY_SCHEDULE` (OOP-87, V-44): lưu bảng lịch bơm/sục khí vào `.state/<MAC>.json` (giả lập Flash), tự đóng/mở rơ-le theo giờ Việt Nam (`UTC+07:00`) kể cả khi đang `--drop` mất mạng hoặc sau khởi động lại; lệnh tay `RELAY` ghi đè trong khung lịch đang chạy.
- `--clock-lost`: giả lập bo mất giờ — không chạy lịch, giữ nguyên trạng thái rơ-le cuối và ghi log lỗi. `--clock-offset N`: dịch đồng hồ nội thêm `N` giây để kiểm thử nhanh.
- `--batch-size 50` giới hạn số mẫu mỗi lô mới. `--repeat-batch` phát mỗi lô hai lần với cùng nội dung và ID.
- `--drop-after 0 --drop 1800 --interval 5 --count 360` tạo 360 mẫu trong 30 phút rồi gửi bù. Dùng MAC không có mẫu tồn khi đối chiếu số lượng.
- File JSON riêng từng MAC lưu trạng thái rơ-le, mặt nạ, ID lệnh, seq kế tiếp và mẫu chờ gửi. Lần đầu nâng cấp đọc tiếp file `.seq` cũ. Chỉ xóa mẫu sau PUBACK thành công. Nếu bị dừng giữa chừng, chạy lại cùng MAC để gửi tiếp. QoS 1 có thể phát lại khi mất xác nhận. Bên nhận cần lọc trùng theo `batchId` và MAC/seq/kênh. PUBACK chỉ xác nhận broker đã nhận.
- `--max-records 4096` giới hạn số mẫu chờ gửi mỗi MAC (khoảng 5 giờ 41 phút với chu kỳ 5 giây). Khi đầy, bo cảnh báo và tạm ngừng lấy mẫu. Sau khi gửi được dữ liệu, bo tiếp tục đo ở chu kỳ kế tiếp. Không ghi đè mẫu chưa xác nhận, không cấp `seq` cho chu kỳ bị bỏ qua. Với `--count`, nếu bộ đệm vẫn đầy sau 10 giây chờ ngoài thời gian giả mất mạng, tiến trình thoát mã 2.
- `--max-commands 4096` giới hạn số ID lệnh được lưu mỗi MAC, kể cả lệnh sai có ID hợp lệ. Khi đầy, ID cũ vẫn trả `DUPLICATE`, lệnh mới trả `REJECTED_LOCAL` kèm `detail`. Tăng giới hạn rồi chạy lại để nhận thêm lệnh. ID dài hơn 256 ký tự bị từ chối. Giảm giới hạn không xóa dữ liệu cũ.
- Khi mất PUBACK, lần chạy sau ưu tiên gửi lại nguyên lô đang chờ với cùng `batchId`, kể cả khi đổi `--batch-size`. Không dùng `--seq-start` để quay lại số đã phát trong cùng bộ dữ liệu.

## 5. Kiểm thử

Bộ test nằm ở `tests/sprint-3/oop-36` trong [Aquacare-Test](https://github.com/ThaiDevv/Aquacare-Test). Trước khi PR kiểm thử được merge, dùng nhánh `test/OOP-36-node-simulator`. Chạy từ thư mục gốc repo kiểm chứng, thay đường dẫn bên dưới bằng checkout OOSD chứa OOP-36.

```bash
export AQUACARE_OOSD=/path/to/aquacare-oosd
# PowerShell: $env:AQUACARE_OOSD = 'C:\path\to\aquacare-oosd'
python -m unittest discover -s tests/sprint-3/oop-36 -v
```

Sau khi repo kiểm chứng đồng bộ mã OOP-36, có thể bỏ biến `AQUACARE_OOSD`. Các bài MQTT tự mở Mosquitto trên cổng loopback tạm với ACL và tài khoản dev của repo. Cần có `mosquitto` trong PATH hoặc đặt biến `MOSQUITTO` trỏ tới executable, nếu thiếu thì các bài MQTT sẽ bị bỏ qua. Bài 30 phút tạo 360 mốc đo cách nhau 5 giây mà không chờ thời gian thực.
