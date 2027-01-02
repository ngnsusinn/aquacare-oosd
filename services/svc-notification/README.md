# OOP-84 · `svc-notification` (Cảnh báo đa kênh)

Dịch vụ nhận sự kiện cảnh báo từ `svc-iot-device`, lưu lịch sử vào `notification_schema`, chống gửi lặp và đẩy cảnh báo qua 3 kênh `WEB_PUSH` (WebSocket), `EMAIL` (SMTP) và `MESSAGING` (Telegram Bot — V-42). Không tự so ngưỡng (`OOP-43`).

## Sự kiện tiêu thụ (`aquacare.events`)

| Routing key | Queue | DLQ | Mục đích |
|---|---|---|---|
| `device.threshold.breached` | `svc-notification.device.threshold.breached` | `.dlq` | Lưu cảnh báo `WARNING` / `CRITICAL` (lệch > 25% khoảng ngưỡng, V-38), cooldown 30 phút |
| `device.threshold.recovered` | `svc-notification.device.threshold.recovered` | `.dlq` | Lưu cảnh báo `INFO` và đặt lại cooldown của sự cố |
| `device.offline` | `svc-notification.device.offline` | `.dlq` | Lưu cảnh báo `CRITICAL`, gửi theo hợp `notifyChannels` của 4 kênh cảm biến |
| `pond.notification-profile.updated` | `svc-notification.pond.notification-profile.updated` | `.dlq` | Đồng bộ bản sao tên ao, chủ ao, trạng thái xóa và `notifyChannels` (V-36) |
| `identity.user-contact.updated` | `svc-notification.identity.user-contact.updated` | `.dlq` | Đồng bộ bản sao họ tên và email (V-36) |
| `pond.sensor-mask.changed` | `svc-notification.pond.sensor-mask.changed` | `.dlq` | Hủy lịch nhắc lại 30 phút cho kênh cảm biến khi `samplingEnabled=false` |

- Khử trùng lũy đẳng theo `eventId` (`notification_schema.processed_events`).
- Sự kiện đến trước khi có bản sao ao (`pond_notification_projection`) được lưu vào `pending_alert_events` và tự động xử lý lại tuần tự theo từng `pond_id` (khóa `pg_try_advisory_xact_lock`, thứ tự `event_occurred_at`) khi bản sao ao tới (không làm rơi vào DLQ sau 3 lần retry).
- Trạng thái sự cố (`alert_incident_states`) kiểm tra đơn điệu theo `event_occurred_at` để sự kiện cũ đến muộn không ghi đè trạng thái mới; `ThresholdBreached` tự động nhắc lại mỗi 30 phút (V-38) và hủy nhắc khi nhận `ThresholdRecovered`, `SensorMaskChanged` (`samplingEnabled=false`) hoặc xóa ao. *(Ghi chú: `DeviceOffline` chưa tự nhắc vô hạn vì `contracts/asyncapi.yaml` / `svc-iot-device` chưa phát sự kiện `DeviceOnline` để hủy nhắc.)*
- Lỗi gửi từng kênh thử lại tối đa 3 lần (backoff `1s`, `2s`), sau đó cập nhật `DLQ_FAILED` và ghi yêu cầu vào `dlq_outbox` trong cùng giao dịch. `DlqOutboxRelay` chuyển lên `aquacare.dlx` → `svc-notification.<routingKey>.dlq` với publisher confirms + `mandatory` return check, chỉ điền `dlq_published_at` khi broker xác nhận đã định tuyến thành công.
- Ba làn xử lý độc lập (`WEB_PUSH`, `EMAIL`, `MESSAGING`) với `Semaphore` theo số worker riêng: chỉ nhận việc khi có luồng trống, kiểm tra & gia hạn `lease_token` trước khi gửi và trước mọi cập nhật CSDL. SMTP chậm/lỗi không chặn WebSocket (`<= 3s`) hay Telegram (`<= 10s`).
- Nội dung WebSocket, Email và Telegram đều ghi `eventOccurredAt` (GMT+7) và gợi ý kiểm tra theo loại sự cố (`FR-MON-002`).
- Người dùng chưa liên kết Telegram → bỏ qua `MESSAGING` (`SKIPPED: TELEGRAM_NOT_LINKED`), không retry/DLQ; các kênh khác vẫn gửi. Chỉ chấp nhận lệnh liên kết `/start <code>` từ chat riêng (`chat.type=private`).
- Người dùng tắt hết kênh (`[]`) → vẫn lưu lịch sử `alerts`, không tạo delivery nào.

## REST & WebSocket (`/api/v1` và `/ws/v1` qua Kong)

- `GET /api/v1/alerts?pondId=&from=&to=&severity=&isRead=` — lọc theo chủ ao, sắp xếp `triggeredAt DESC`.
- `PATCH /api/v1/alerts/{alertId}/read` — đánh dấu đã đọc lũy đẳng (giữ `readAt` đầu tiên).
- `POST /api/v1/alerts/read-all?pondId=` — đánh dấu đã đọc toàn bộ cảnh báo chưa đọc.
- `GET /api/v1/notifications/telegram` — trạng thái liên kết Telegram (không lộ `chatId`).
- `POST /api/v1/notifications/telegram/link-code` — sinh mã dùng 1 lần có hạn (mặc định 10 phút, lưu SHA-256).
- `DELETE /api/v1/notifications/telegram` — hủy liên kết lũy đẳng.
- `wss://<host>/ws/v1/alerts/live` — bản tin đầu tiên `{"type":"auth","token":"<JWT>"}`, server lưu `exp` của JWT và tự đóng mã `1008` khi hết hạn (yêu cầu xác thực lại), đẩy `{"type":"alert","alert":{...}}` và gửi Ping giữ kết nối mỗi 25s.

## Biến môi trường chính

- RabbitMQ: `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST`
- WebSocket: `WS_ALLOWED_ORIGIN_PATTERNS`, `WS_KEEPALIVE_INTERVAL_MS` (`25000`), `WS_KEEPALIVE_CHECK_INTERVAL_MS` (`5000`)
- Cooldown & retry: `ALERT_COOLDOWN_MINUTES` (`30`), `DELIVERY_MAX_RETRIES` (`3`), `DELIVERY_BASE_RETRY_DELAY_SECONDS` (`1`)
- SMTP: `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_FROM`, `SMTP_AUTH`, `SMTP_STARTTLS`, `SMTP_SSL`
- Telegram (V-42): `TELEGRAM_BOT_TOKEN` (chỉ qua biến môi trường, tuyệt đối không ghi vào git/log), `TELEGRAM_BOT_USERNAME`, `TELEGRAM_API_BASE_URL`, `TELEGRAM_POLLING_ENABLED` (`true`), `TELEGRAM_LINK_TTL_SECONDS` (`600`)
