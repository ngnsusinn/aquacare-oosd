# OOP-37 · Cấu hình cảm biến và bố cục ao

Dùng JWT của chủ ao qua Kong với tiền tố `/api/v1`. Flyway V3 thêm
`dashboard_widgets`. V1 đã tạo hai cờ độc lập trong `sensor_configs`.

## PATCH /ponds/{pondId}/sensors/{channel}

Kênh hỗ trợ gồm PH, TEMP, TDS và LEVEL. Trường bị bỏ qua giữ giá trị cũ.

| Thao tác | JSON | Kết quả |
|---|---|---|
| Ẩn thẻ | `{"isHidden":true}` | Giữ nguyên lấy mẫu, không thêm Outbox |
| Hiện thẻ | `{"isHidden":false}` | Giữ nguyên lấy mẫu |
| Tắt PH hoặc TEMP | `{"isSamplingEnabled":false,"confirmSafetyProfileChange":true}` | Yêu cầu người dùng xác nhận trước khi gửi |
| Tắt TDS hoặc LEVEL | `{"isSamplingEnabled":false}` | Không cần xác nhận hồ sơ |
| Bật lại | `{"isSamplingEnabled":true}` | Giữ nguyên hiển thị |

Khi tắt PH hoặc TEMP, giao diện cần giải thích kênh đó sẽ bị loại khỏi kiểm tra
an toàn cho ăn. Nếu thiếu xác nhận, API trả 409 SAFETY_CONFIRMATION_REQUIRED
và không áp dụng cả thay đổi hiển thị gửi cùng. Đổi lấy mẫu ở ao chưa gắn bo
trả 409 NO_BOUND_DEVICE vì sự kiện cần deviceMac. Ẩn/hiện vẫn dùng được.

HTTP 200 trả cấu hình kênh. Khi trạng thái lấy mẫu thực sự đổi, cùng giao dịch
ghi PENDING_SYNC và một SensorMaskChanged với routing key pond.sensor-mask.changed.
Khóa ao tuần tự hóa các thay đổi. Gửi lại cùng trạng thái không thêm sự kiện.
Mỗi lần tắt có audit SENSOR_DISABLED. Đổi lấy mẫu PH/TEMP có thêm audit
SAFETY_PROFILE_CHANGED cho cả hai chiều. Consumer cần khử trùng theo eventId
khi RabbitMQ phát lại. Gửi lệnh và ACK thuộc S3-02. Ngưỡng và notifyChannels
thuộc S3-10, hiện bị từ chối với 422 trong API này.

## PUT /ponds/{pondId}/layout

Gửi toàn bộ danh sách, ví dụ

```json
[{"widgetType":"SENSOR","targetCode":"PH","x":0,"y":0,"w":2,"h":1}]
```

HTTP 204 khi lưu. Gửi [] để xóa bố cục. Tọa độ nguyên không âm, kích thước
nguyên dương. Trùng id trong ao, thẻ chồng lấn hoặc dữ liệu sai trả 422.
GET /ponds/{pondId} trả sensors và layout. Kiểm tra bằng cách lưu hai bố cục
khác nhau, xóa một bố cục rồi đọc lại cả hai ao. Tài khoản CUSTOMER khác
chủ ao phải nhận 403 khi truy cập hoặc sửa ao. Sau khi cập nhật hợp đồng,
OOP-45 chạy npm run gen:api tại web để nhận trường confirmSafetyProfileChange.
