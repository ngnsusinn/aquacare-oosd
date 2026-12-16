# svc-iot-device (OOP-7)

Cửa ngõ duy nhất giữa hệ thống và bo mạch. Ở Sprint 1, service làm một việc: nhận số đo và đưa lên hệ thống.

```
bo mạch / giả lập ──MQTT──> Mosquitto ──> svc-iot-device ──> iot_device_schema.telemetry_logs
                                                         ├──> WebSocket /ws/v1/ponds/{pondId}/live
                                                         └──> RabbitMQ aquacare.events (device.telemetry.ingested)
```

1. Subscribe `aquacare/nodes/+/telemetry` (QoS 1). Kiểm tra payload theo `MqttTelemetry` trong [`contracts/asyncapi.yaml`](../../contracts/asyncapi.yaml).
2. Lưu mỗi kênh trong `readings` thành một dòng `telemetry_logs`, với `idempotency_key = {mac}:{seq}:{channel_code}`. Bản tin trùng khóa bị bỏ qua.
3. Đẩy số đo tới các client WebSocket đang xem ao đó.
4. Phát sự kiện `TelemetryIngested`.

Các lớp theo SRS B.5.2 mục (3): `TelemetryIngestor`, `LiveTelemetryHub` (Observer), `TelemetryLogRepository` (Repository).

## Chạy

Cần sẵn:

- **PostgreSQL**: đã chạy `db/init` và migration `V1__create_telemetry_logs.sql` của OOP-3. Service đăng nhập bằng role `svc_iot_device`, chỉ có quyền DML, nên **không tự chạy Flyway**.
- **RabbitMQ**: service tự khai báo exchange `aquacare.events` (topic, durable) nếu chưa có.
- **Mosquitto**: có tài khoản `svc-iot-device` được đọc `aquacare/nodes/+/telemetry`.

```bash
docker build -t svc-iot-device .
docker run --rm -p 127.0.0.1:8080:8080 \
  -e DB_URL=jdbc:postgresql://<host>:5432/postgres -e DB_PASSWORD_IOT_DEVICE=<mật khẩu> \
  -e RABBITMQ_HOST=<host> -e RABBITMQ_USERNAME=<user> -e RABBITMQ_PASSWORD=<mật khẩu> \
  -e MQTT_URL=tcp://<host>:1883 -e MQTT_PASSWORD=<mật khẩu> \
  svc-iot-device
```

Chạy tay (IntelliJ hoặc `mvn spring-boot:run`): chép `.env.example` thành `.env` trong thư mục này rồi điền mật khẩu. Service tự đọc `.env` khi thư mục chạy là `services/svc-iot-device` hoặc gốc repo. Biến môi trường thật được ưu tiên hơn `.env`. File `.env` đã được gitignore.

| Biến môi trường | Mặc định |
|---|---|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD_IOT_DEVICE` | `jdbc:postgresql://localhost:5432/postgres`, `svc_iot_device`, rỗng |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST` | `localhost`, `5672`, `guest`, `guest`, `/` |
| `MQTT_URL`, `MQTT_USERNAME`, `MQTT_PASSWORD`, `MQTT_CLIENT_ID` | `tcp://localhost:1883`, `svc-iot-device`, rỗng, `svc-iot-device` |
| `WS_ALLOWED_ORIGIN_PATTERNS` | `http://localhost:[*],http://127.0.0.1:[*]` |
| `PORT` | `8080` |

**Ánh xạ MAC → ao** đang là cấu hình tạm trong `application.yml` (`aquacare.pond-by-mac`). Sprint 2 sẽ lấy từ svc-pond-config. Mặc định có hai bo mạch giả lập của OOP-6:

| MAC | pondId |
|---|---|
| `A1B2C3D4E5F6` | `11111111-1111-4111-8111-111111111111` |
| `B1B2C3D4E5F6` | `22222222-2222-4222-8222-222222222222` |

Thêm MAC khác bằng biến môi trường, ví dụ `AQUACARE_PONDBYMAC_C1C2C3D4E5F6=<uuid>`. Telemetry từ MAC chưa có trong bảng bị bỏ và ghi cảnh báo.

## WebSocket `/ws/v1/ponds/{pondId}/live`

Client mở kết nối (qua Kong: `wss://<host>/ws/v1/ponds/{pondId}/live`), rồi gửi bản tin đầu tiên:

```json
{ "type": "auth", "token": "<JWT>" }
```

Sau đó, mỗi khi ao có số đo mới, server gửi xuống:

```json
{
  "type": "telemetry",
  "pondId": "11111111-1111-4111-8111-111111111111",
  "deviceMac": "A1B2C3D4E5F6",
  "seq": 1797500000,
  "recordedAt": "2026-12-16T11:05:14.767Z",
  "readings": { "PH": 7.21, "TDS": 351.0, "TEMP": 28.0, "LEVEL": 80.2 }
}
```

`readings` chỉ gồm các kênh bo mạch gửi trong bản tin đó, thuộc `PH`, `TDS`, `TEMP`, `LEVEL`.

| Trường hợp | Server xử lý |
|---|---|
| `pondId` không phải UUID | Đóng với mã `1007` |
| Bản tin đầu không phải `auth` hoặc `token` rỗng | Đóng với mã `1008` |
| Header `Origin` không nằm trong `WS_ALLOWED_ORIGIN_PATTERNS` | Từ chối bắt tay, HTTP `403` |

## Sự kiện `TelemetryIngested`

Phát lên exchange `aquacare.events`, routing key `device.telemetry.ingested`, đúng schema trong `asyncapi.yaml`:

```json
{
  "eventId": "05f5afec-2c7a-4c51-90a4-7ef82f045459",
  "eventType": "TelemetryIngested",
  "occurredAt": "2026-12-16T11:05:24.597360928Z",
  "correlationId": "05f5afec-2c7a-4c51-90a4-7ef82f045459",
  "pondId": "11111111-1111-4111-8111-111111111111",
  "deviceMac": "A1B2C3D4E5F6",
  "recordedAt": "2026-12-16T11:05:24.589Z",
  "isOfflineSynced": false,
  "readings": { "PH": 7.11, "TDS": 364.0, "TEMP": 27.8, "LEVEL": 80.7 }
}
```

## Khi có lỗi

| Tình huống | Hành vi |
|---|---|
| Payload sai định dạng (không phải JSON, thiếu `seq`, `recordedAt` sai, `readings` không phải số...) | Bỏ bản tin, ghi cảnh báo kèm MAC. Service vẫn chạy |
| Kênh lạ trong `readings` (ví dụ `DO`) | Bỏ riêng kênh đó, lưu các kênh còn lại, ghi cảnh báo |
| Gửi lại `seq` đã lưu | Không thêm dòng, không đẩy WebSocket, không phát sự kiện |
| Mất kết nối Mosquitto | Paho tự kết nối lại, chờ tối đa 5 giây giữa các lần thử. Phiên MQTT được giữ (`cleanSession=false`), nên bản tin đến trong lúc mất kết nối được gửi bù |
| DB lỗi | Không xác nhận bản tin với broker. Broker gửi lại cho tới khi DB lên lại, nên không mất số đo |
| RabbitMQ lỗi | Số đo vẫn được lưu và đẩy WebSocket. Sự kiện được gửi trên luồng riêng nên không làm chậm việc nhận; sự kiện phát lúc RabbitMQ lỗi bị **mất** và ghi log lỗi. RabbitMQ lên lại thì phát tiếp bình thường |

## Giới hạn hiện tại

- Mới kiểm tra `token` có giá trị, **chưa kiểm chữ ký JWT và quyền sở hữu ao**. Cần bổ sung khi svc-identity phát hành JWT.
- Sự kiện chưa đi qua Transactional Outbox, vì chưa có bảng `outbox_events`.
- Định dạng bản tin WebSocket ở trên chưa có trong `contracts/`. Web (OOP-9) cần dùng đúng định dạng này.
- Project Maven này dựng tối thiểu để OOP-7 chạy được. Khi khung chung của OOP-4 xong thì gộp lại.
