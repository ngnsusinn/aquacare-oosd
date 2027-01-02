# AquaCare Edge Camera Relay (`tools/camera-relay`)

Bộ relay FFmpeg đóng gói Docker chạy trên máy tính/thiết bị tại mạng LAN trại nuôi (hoặc laptop demo) để kéo luồng camera/video đầu vào từ **nhiều định dạng và giao thức khác nhau** (RTSP/RTSPS, HTTP/HTTPS `.m3u8`/`.mpd`/`.ts`/`.mp4`, RTMP/RTMPS, SRT, UDP/RTP/TCP, hoặc file cục bộ `.mp4`, `.ts`, `.mpd`, `.m3u8`, `.mkv`, `.mov`, `.webm`, `.flv`, ...) và đẩy chủ động (**outbound-only**) lên MediaMTX trên VPS qua giao thức **RTSPS mã hóa (cổng `8322`)**.

---

## 1. Kiến trúc & Nguyên tắc Bảo mật

```text
[Tapo C222 LAN RTSP :554] ──────────┐
[HTTP/HLS/DASH (.m3u8, .mpd, .ts)] ─┼──▶ [Docker: camera-relay (FFmpeg stream copy)]
[File local (.mp4, .ts, .mpd, ...)] ┘              │
                                                   │ Outbound TCP + TLS (RTSPS :8322)
                                                   │ Không cần mở cổng (port forward) router trại!
                                                   ▼
                                 [VPS MediaMTX :8322 /cameras/{cameraCode}]
                                                   │
                                                   ▼
                                    [Chủ ao xem qua WebRTC / HLS / RTSPS]
```

- **Hỗ trợ đa định dạng nguồn (`sourceType: "auto"` mặc định)**:
  - **Camera / luồng mạng**: `rtsp://`, `rtsps://`, `http://`, `https://` (HLS `.m3u8`, MPEG-DASH `.mpd`, MPEG-TS `.ts`, progressive `.mp4`/`.mkv`/`.flv`/`.webm`), `rtmp://`, `rtmps://`, `srt://`, `udp://`, `rtp://`, `tcp://`.
  - **File quay sẵn cục bộ**: `.mp4`, `.ts`, `.m2ts`, `.mpd`, `.m3u8`, `.mkv`, `.mov`, `.flv`, `.webm`, `.avi`, `.m4v`, ... (mọi định dạng FFmpeg đọc được).
  - Giá trị `sourceType`: `"auto"` (tự nhận diện theo scheme/đường dẫn), `"rtsp"`, `"stream"`, hoặc `"file"`.
- **Không mở cổng router tại trại**: Kết nối hoàn toàn một chiều đi ra ngoài (`outbound TCP :8322`), hoạt động bình thường sau NAT/CGNAT hoặc 4G hotspot.
- **Zero video re-encoding (`-c copy` / `-c:v copy`)**:
  - `audioMode: "auto"` (mặc định): dùng `-c copy` cho RTSP/MP4/MPD/MKV/MOV/FLV/WEBM; riêng với MPEG-TS/HLS (`.ts`, `.m2ts`, `.m3u8`) tự chọn `-c:v copy -an` để tránh lỗi ADTS AAC không có global header của RTSP muxer mà vẫn không mã hóa lại video.
  - Có thể chỉ định tường minh `audioMode`: `"copy"` (`-c copy`), `"none"` (`-c:v copy -an`), hoặc `"aac"` (`-c:v copy -c:a aac` nếu cần giữ âm thanh từ nguồn `.ts`/`.m3u8`).
  - Hỗ trợ tùy chọn `loop` (`auto` | `true` | `false`) và `realtime` (`auto` | `true` | `false`) theo từng camera.
- **Mã hóa & xác thực TLS nghiêm ngặt**: Mặc định từ chối `rtsp://` không mã hóa (chỉ cho phép `rtsps://` trừ khi cố ý bật `ALLOW_INSECURE_RTSP=true` lúc test loopback nội bộ) và bật `-tls_verify 1`.
- **Cô lập nhiều camera đồng thời**: Mỗi camera chạy trong một worker thread riêng; camera Ao 1 mất điện hoặc đứt mạng **không bao giờ** làm gián đoạn luồng camera Ao 2.
- **Tự động kết nối lại (Auto-reconnect)**:
  - Đầu vào RTSP đặt `-rtsp_transport tcp -timeout <INPUT_TIMEOUT_SECONDS * 1_000_000>` và đầu vào HTTP/RTMP/TCP đặt `-rw_timeout <INPUT_TIMEOUT_SECONDS * 1_000_000>` (mặc định 10 giây) để FFmpeg thoát sớm khi mất nguồn/mất mạng thay vì treo vô hạn.
  - Thử lại theo **exponential backoff** (`2s → 4s → 8s → 16s → 30s` kèm jitter nhẹ), và tự động reset về `2s` nếu phiên truyền chạy ổn định `>= 30s`.
  - Có watchdog tự ngắt và khởi động lại FFmpeg nếu tiến trình bị treo không xuất tiến độ quá `STALL_TIMEOUT_SECONDS`.
- **Không rò rỉ thông tin nhạy cảm vào log**: Toàn bộ `publishKey` (cả bản thô lẫn bản URL-encoded), thông tin đăng nhập trong mọi URL (`scheme://user:pass@...`) và các tham số truy vấn nhạy cảm (`?token=`, `?key=`, `?password=`, ...) đều được che thành `***` trước khi ghi log hoặc in stderr của FFmpeg.
- **Container ít đặc quyền**: Chạy với non-root user `10001:10001` (`aquacare`), `read_only: true`, `no-new-privileges:true`, và `HEALTHCHECK` kiểm tra file heartbeat `/tmp/relay-healthy`.

---

## 2. Cấu hình Camera TP-Link Tapo C222

1. **Tạo tài khoản Camera (Camera Account) trong ứng dụng Tapo**:
   - Mở app **Tapo** trên điện thoại → chọn camera **Tapo C222**.
   - Vào **Device Settings (Cài đặt thiết bị)** → **Advanced Settings (Cài đặt nâng cao)** → **Camera Account (Tài khoản camera)**.
   - Đặt `Username` và `Password` riêng cho RTSP (khuyến nghị chỉ dùng chữ cái, số, `_`, `-` để tránh nhầm lẫn khi nhập URL; nếu có ký tự đặc biệt thì phải URL-encode trong URL nguồn).
2. **Tìm IP LAN của camera**:
   - Trong app Tapo: **Device Settings** → **Device Info** → xem **IP Address** (ví dụ `192.168.1.50`).
   - Khuyến nghị cấu hình **DHCP Reservation** trên router trại/hotspot để IP của Tapo C222 cố định.
3. **Chọn luồng RTSP phù hợp**:
   - Luồng HD (chất lượng cao, 2K/1080p): `rtsp://<user>:<pass>@<IP_LAN>:554/stream1`
   - Luồng SD (360p/480p, nhẹ băng thông hơn khi mạng yếu): `rtsp://<user>:<pass>@<IP_LAN>:554/stream2`
4. **Kiểm tra nhanh trong mạng LAN** (tùy chọn):
   ```bash
   ffplay -rtsp_transport tcp "rtsp://<user>:<pass>@192.168.1.50:554/stream1"
   ```

> **CẢNH BÁO QUAN TRỌNG VỚI TP-LINK TAPO C222:**
> **Tapo Care (lưu đám mây), thẻ nhớ microSD, và RTSP chỉ có thể sử dụng tối đa 2 trong 3 tính năng cùng lúc!**
> Đây là giới hạn phần cứng/firmware của dòng camera Tapo. Nếu đồng thời kích hoạt **Tapo Care** và **ghi hình thẻ nhớ SD**, luồng RTSP sẽ bị từ chối hoặc tự ngắt liên tục. Khi triển khai relay hoặc demo, hãy **tắt Tapo Care** (hoặc tháo/tắt ghi thẻ nhớ microSD).

---

## 3. Cấp mã camera (`cameraCode`) & gắn camera vào ao qua API

### Bước 3.1: Admin cấp mã camera và khóa đẩy luồng một lần (`publishKey`)

Gọi `POST /api/v1/cameras` bằng JWT của tài khoản `ADMIN` (khóa `publishKey` chỉ trả về **duy nhất 1 lần** kèm header `Cache-Control: no-store`, hệ thống chỉ lưu bản băm BCrypt):

```bash
# Cấp Camera 1 (Ao 1 - Tapo C222)
curl -X POST "https://<API_DOMAIN>/api/v1/cameras" \
  -H "Authorization: Bearer <ADMIN_JWT>" \
  -H "Content-Type: application/json" \
  -d '{
    "cameraCode": "CAM-01",
    "label": "Tapo C222 - Ao 1"
  }'

# Cấp Camera 2 (Ao 2 - Video demo MP4)
curl -X POST "https://<API_DOMAIN>/api/v1/cameras" \
  -H "Authorization: Bearer <ADMIN_JWT>" \
  -H "Content-Type: application/json" \
  -d '{
    "cameraCode": "CAM-02",
    "label": "Video demo - Ao 2"
  }'
```

Lưu lại giá trị `publishKey` của từng camera để điền vào file `.env` ở bước 4. Nếu làm mất khóa, Admin có thể xoay vòng khóa bằng `POST /api/v1/cameras/{cameraCode}/rotate-key` hoặc thu hồi bằng `POST /api/v1/cameras/{cameraCode}/revoke`.

### Bước 3.2: Chủ ao gắn `cameraCode` vào hồ sơ ao

- **Khi tạo ao mới** (`POST /api/v1/ponds`):
  ```bash
  curl -X POST "https://<API_DOMAIN>/api/v1/ponds" \
    -H "Authorization: Bearer <FARMER_JWT>" \
    -H "Content-Type: application/json" \
    -d '{
      "pondName": "Ao 1 - Thử nghiệm",
      "pondType": "COMMERCIAL",
      "deviceMac": "AA:BB:CC:DD:EE:01",
      "cameraCode": "CAM-01"
    }'
  ```
- **Khi cập nhật ao đã có** (`PATCH /api/v1/ponds/{pondId}`):
  ```bash
  curl -X PATCH "https://<API_DOMAIN>/api/v1/ponds/<POND_ID>" \
    -H "Authorization: Bearer <FARMER_JWT>" \
    -H "Content-Type: application/json" \
    -d '{
      "cameraCode": "CAM-01"
    }'
  ```
  *(Gửi `"cameraCode": null` để gỡ camera khỏi ao.)*

---

## 4. Cài đặt & chạy trên Laptop Demo (2 camera đồng thời)

Chạy các lệnh sau trong thư mục `tools/camera-relay/`:

### Bước 4.1: Chuẩn bị file cấu hình & video Ao 2

1. Sao chép file mẫu:
   ```bash
   cp .env.example .env
   cp cameras.example.json cameras.json
   ```
   *(Trên PowerShell Windows: `Copy-Item .env.example .env; Copy-Item cameras.example.json cameras.json`)*

2. Đặt file video/stream mẫu (`.mp4`, `.ts`, `.mpd`, `.m3u8`, `.mkv`, ...) vào thư mục `tools/camera-relay/videos/` (ví dụ `tools/camera-relay/videos/pond2-demo.mp4` hoặc `pond2-demo.ts`), hoặc dùng trực tiếp URL HTTP/HTTPS (`.mpd`, `.m3u8`, `.ts`, `.mp4`), RTMP, SRT:
   ```text
   tools/camera-relay/videos/pond2-demo.mp4
   ```

3. Mở `.env` và điền:
   - `VPS_INGEST_BASE_URL=rtsps://<API_DOMAIN>:8322`
   - `CAMERA_1_CODE=CAM-01`, `CAMERA_1_PUBLISH_KEY=<khóa CAM-01>`, `CAMERA_1_SOURCE_URL=rtsp://<user>:<pass>@<IP_TAPO>:554/stream1`
   - `CAMERA_2_CODE=CAM-02`, `CAMERA_2_PUBLISH_KEY=<khóa CAM-02>`, `CAMERA_2_VIDEO_FILE=/videos/pond2-demo.mp4` (hoặc `/videos/pond2.ts`, `/videos/dash/stream.mpd`, `https://.../stream.mpd`, `https://.../index.m3u8`, ...)
   - `CAMERA_1_AUDIO_MODE=auto` (mặc định: giữ audio `-c copy` cho RTSP/MP4/MPD, bỏ audio `-c:v copy -an` cho `.ts`/`.m3u8`; có thể đổi sang `none`, `copy`, hoặc `aac`).

> **Lưu ý:** File `.env`, `cameras.json` và các file media trong `videos/` (`.mp4`, `.ts`, `.mpd`, `.m3u8`, `.m4s`, `.mkv`, `.mov`, `.webm`, `.flv`, `.avi`) đều đã được đưa vào `.gitignore`. File `cameras.json` chỉ dùng placeholder `${...}` nên không lưu trực tiếp mật khẩu/khóa đẩy luồng.

### Bước 4.2: Khởi chạy Docker Compose

```bash
docker compose up -d --build
```

Xem log hoạt động và kiểm tra trạng thái `healthy`:

```bash
docker compose logs -f
docker compose ps
```

Xác nhận trong log:
- Không xuất hiện bất kỳ `publishKey` hay mật khẩu RTSP nào (chỉ hiển thị `rtsp://***:***@...` và `rtsps://<host>:8322/cameras/CAM-01`).
- Cả 2 worker `[CAM-01]` và `[CAM-02]` đều đang chạy song song.

### Tùy chọn chạy không cần file `cameras.json`

`relay.py` cũng hỗ trợ cấu hình trực tiếp bằng biến môi trường (khi không đặt `CAMERAS_CONFIG_FILE`):
- Nhiều camera: `CAMERA_1_CODE`, `CAMERA_1_PUBLISH_KEY`, `CAMERA_1_SOURCE_TYPE`, `CAMERA_1_SOURCE_URL`, `CAMERA_1_AUDIO_MODE`, `CAMERA_2_...`
- Một camera đơn: `CAMERA_CODE`, `CAMERA_PUBLISH_KEY`, `CAMERA_SOURCE_TYPE`, `CAMERA_SOURCE_URL`, `CAMERA_AUDIO_MODE`.

---

## 5. Kiểm tra xem luồng trực tiếp từ mạng 4G

Từ một máy tính/điện thoại dùng mạng **4G** (khác hoàn toàn mạng LAN trại):

- **Bằng `ffplay`**:
  ```bash
  ffplay -rtsp_transport tcp -tls_verify 1 \
    "rtsps://CAM-01:<PUBLISH_KEY_CAM_01>@<API_DOMAIN>:8322/cameras/CAM-01"
  ```
- **Bằng VLC Media Player**:
  - Mở **Media → Open Network Stream** (Ctrl+N).
  - Nhập URL:
    ```text
    rtsps://CAM-01:<PUBLISH_KEY_CAM_01>@<API_DOMAIN>:8322/cameras/CAM-01
    ```
  - Lặp lại tương tự với `CAM-02` để xác nhận cả 2 ao đều phát ổn định đồng thời qua 4G.
- *(Trong ứng dụng Web AquaCare, chủ ao xem trực tiếp bằng phiên token ngắn hạn cấp từ `POST /api/v1/ponds/{pondId}/camera/token` mà không cần biết `publishKey` hay RTSP gốc.)*

---

## 6. Checklist Kiểm Thử 4 Kịch Bản Lỗi (Bắt buộc trước nghiệm thu)

| # | Kịch bản kiểm thử | Cách thực hiện | Kết quả mong đợi |
|---|---|---|---|
| **1** | **Sai khóa đẩy luồng (`publishKey`)** | Đổi 1 ký tự trong `CAMERA_1_PUBLISH_KEY` của `.env` (hoặc chạy `ffmpeg` tay với khóa sai) tới `rtsps://CAM-01:wrong-key@<API_DOMAIN>:8322/cameras/CAM-01`. | MediaMTX từ chối xác thực (`401 Unauthorized`), không cho phép đẩy luồng. Log của `camera-relay` **không** để lộ khóa sai/đúng. |
| **2** | **Dùng khóa Camera A đẩy vào luồng Camera B** | Dùng `publishKey` hợp lệ của `CAM-01` để đẩy vào đường dẫn `/cameras/CAM-02` (ví dụ `rtsps://CAM-01:<KEY_CAM_01>@<API_DOMAIN>:8322/cameras/CAM-02` hoặc `rtsps://CAM-02:<KEY_CAM_01>@<API_DOMAIN>:8322/cameras/CAM-02`). | MediaMTX từ chối (`401/403`), không thể chiếm luồng của camera khác vì khóa gắn chặt 1-1 với `cameras/{cameraCode}`. |
| **3** | **Gắn camera đang thuộc ao khác vào ao mới** | Sau khi `CAM-01` đã gắn vào Ao 1, gọi `POST /api/v1/ponds` hoặc `PATCH /api/v1/ponds/<AO_2_ID>` với `"cameraCode": "CAM-01"`. | API trả HTTP **`409 Conflict`** với mã lỗi `CAMERA_ALREADY_BOUND`; liên kết camera của Ao 1 không bị ghi đè. |
| **4** | **Mất điện camera / ngắt Internet tạm thời & tự phục hồi** | **4a.** Rút nguồn Tapo C222 trong ~25 giây rồi cắm lại.<br>**4b.** Tắt Wi-Fi/Internet trên laptop relay trong ~20 giây rồi bật lại. | **4a.** Worker `CAM-01` phát hiện timeout sau ~10s (`INPUT_TIMEOUT_SECONDS`), tự thử lại theo backoff (`2s → 4s → 8s...`), trong khi **`CAM-02` vẫn phát liên tục không gián đoạn**. Khi Tapo C222 lên lại, `CAM-01` tự nối luồng và reset backoff sau 30s ổn định.<br>**4b.** Cả 2 worker tự reconnect khi có mạng trở lại mà không cần khởi động lại container. |

---

## 7. Chạy kiểm thử đơn vị (Unit Tests)

Từ thư mục gốc repo:

```bash
python -m py_compile tools/camera-relay/relay.py tools/camera-relay/test_relay.py
python -m unittest discover -s tools/camera-relay -v
```
