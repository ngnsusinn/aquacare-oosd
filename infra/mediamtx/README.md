# MediaMTX Camera Ingest Gateway (`infra/mediamtx/`)

Thành phần `media-gateway` (`aquacare-media-gateway`, image `bluenviron/mediamtx:1.12.2-ffmpeg`) chịu trách nhiệm tiếp nhận luồng camera từ trại nuôi lên hệ thống AquaCare (`[S4-16]` / OOP-54).

> **Phạm vi:** Task S4-16 chỉ tập trung vào **đẩy luồng camera mã hóa (RTSPS `:8322`)** và **xác thực quyền publish** gắn với ao. Phát trực tiếp trên trình duyệt (WebRTC / LL-HLS & viewer token) thuộc task **S4-05** (tắt toàn bộ `webrtc`, `hls`, `rtmp`, `srt`, `playback` trong `mediamtx.yml`).

---

## 1. Cấu hình chính (`mediamtx.yml`)

- **Giao thức ingest:** chỉ bật `rtsp: yes` với `rtspTransports: [tcp]` (đảm bảo đi qua NAT/tường lửa trại nuôi và hỗ trợ TLS).
- **Xác thực HTTP nội bộ (`authMethod: http`):**
  - Mọi yêu cầu `publish` / `read` đều được MediaMTX gửi tới webhook nội bộ `http://svc-pond-config:8082/internal/camera/auth` trên mạng `aquacare-net`.
  - Đường dẫn `/internal/camera/auth` **không** được route qua Kong Gateway.
  - Ngoại lệ duy nhất (`authHTTPExclude`) là `action: api` trên loopback `127.0.0.1:9997` để phục vụ Docker healthcheck.
- **Định dạng đường dẫn luồng (`paths`):**
  - Khớp biểu thức `~^cameras/[A-Z0-9][A-Z0-9_-]{2,63}$` (ví dụ `cameras/CAM_POND_01`).
  - `overridePublisher: yes` cho phép camera hoặc relay tự kết nối lại mượt mà khi rớt mạng trước khi phiên TCP cũ kịp hết hạn.

---

## 2. Chế độ Local Dev và VPS Production

| Môi trường | File Compose | `MTX_RTSPENCRYPTION` | Cổng mở ra host | Chứng chỉ TLS |
|---|---|---|---|---|
| **Local dev** | `infra/docker-compose.yml` | `no` (mặc định, đổi được qua `MEDIAMTX_RTSP_ENCRYPTION`) | `127.0.0.1:8554`, `127.0.0.1:8322` (chỉ loopback) | Không bắt buộc khi `no`; có thể mount chứng chỉ tự ký nếu đặt `strict` |
| **VPS production** | `docker-compose.vps.yml` | **`strict`** (ép bắt buộc TLS) | Chỉ **`8322/tcp`** (không mở `8554`) | Mount `:ro` từ `/etc/aquacare/certs/mediamtx/{server.crt,server.key}` (đồng bộ từ chứng chỉ Let's Encrypt `aquacare-web-api` chứa `API_DOMAIN`) |

---

## 3. Kiểm thử nhanh ở máy cục bộ (Local Dev)

### 3.1 Kiểm tra healthcheck của `media-gateway`

```bash
docker compose ps media-gateway
docker compose exec media-gateway wget -qO- http://127.0.0.1:9997/v3/config/global/get
```

### 3.2 Đẩy luồng thử qua loopback RTSP (mặc định `MEDIAMTX_RTSP_ENCRYPTION=no`)

Đảm bảo đã tạo camera và nhận thông tin `cameraCode` + mật khẩu publish từ API `/api/v1/cameras` của `svc-pond-config`:

```bash
ffmpeg -re -f lavfi -i testsrc=size=640x360:rate=15 \
  -c:v libx264 -preset ultrafast -tune zerolatency \
  -f rtsp -rtsp_transport tcp \
  "rtsp://<cameraCode>:<publishPassword>@127.0.0.1:8554/cameras/<cameraCode>"
```

### 3.3 Thử chế độ mã hóa RTSPS cục bộ với chứng chỉ tự ký

1. Tạo chứng chỉ tự ký tạm ngoài Git (ví dụ trong `./secrets/mediamtx/`):
   ```bash
   mkdir -p ./secrets/mediamtx
   openssl req -x509 -newkey rsa:2048 -nodes -days 7 \
     -subj "/CN=localhost" \
     -addext "subjectAltName=DNS:localhost,IP:127.0.0.1" \
     -keyout ./secrets/mediamtx/server.key \
     -out ./secrets/mediamtx/server.crt
   ```
2. Đặt `MEDIAMTX_RTSP_ENCRYPTION=strict` trong `.env` và mount `./secrets/mediamtx:/etc/mediamtx/certs:ro` qua `docker-compose.override.yml`, sau đó khởi động lại `media-gateway`.
3. Đẩy luồng qua cổng `8322` (RTSPS):
   ```bash
   ffmpeg -re -f lavfi -i testsrc=size=640x360:rate=15 \
     -c:v libx264 -preset ultrafast -tune zerolatency \
     -f rtsp -rtsp_transport tcp \
     "rtsps://<cameraCode>:<publishPassword>@127.0.0.1:8322/cameras/<cameraCode>"
   ```
