# Hướng Dẫn Lắp Đặt Camera, Media Gateway & Quy Trình Nghiệm Thu (S4-05)

| Thuộc tính | Giá trị |
| --- | --- |
| **Mã hạng mục** | `OOP-82` · `S4-05` — Lắp camera và Media Gateway |
| **Tham chiếu SRS** | [`FR-FEED-003`](./SRS.md#fr-feed-003-đánh-giá-phản-xạ-đói-qua-camera-thẳng-đứng-và-xác-thực-bằng-mồi-thử-vi-lượng-micro-bait-verification), [`FR-FEED-005`](./SRS.md#fr-feed-005-phát-trực-tuyến-video-giám-sát-ao-nuôi-độ-trễ-thấp-trên-trình-duyệt), [`NFR-PERF-002`](./SRS.md#nfr-perf-002-độ-trễ-phát-video-trực-tiếp-và-tách-tải-suy-luận-ai-trên-máy-chủ-chuyên-dụng), `SW-ENV-005`, `SW-007`, `COM-006`, `HW-008` & Mục 2.1.4 (IP66 ngoài trời) |
| **Ca kiểm thử liên quan** | `TC-FEED-10`, `TC-FEED-11`, `TC-NFR-02` |
| **Tài liệu liên quan** | [Kế hoạch dữ liệu CV](./ml/data-plan.md) · [Linh kiện phần cứng](../hardware/component-selection.md) · [Cấu hình MediaMTX](../infra/mediamtx/README.md) · [Hợp đồng OpenAPI](../contracts/openapi.yaml) · [Triển khai VPS](../deploy/vps/README.md) |
| **Phần cứng mục tiêu** | Bể thử trong nhà dùng TP-Link Tapo (`C200` hoặc `C222`, chốt theo tem máy), cám viên chìm (`A-003` trong SRS v1.5+) |

> **Lưu ý về mã tham chiếu SRS:** Trong bản [SRS hiện hành](./SRS.md), yêu cầu phần cứng cho camera IP nằm ở **Mục 2.1.4** (yêu cầu chuẩn chống nước IP66 cho ao ngoài trời) và **`HW-008`** (độ phân giải tối thiểu `1080p @ 15–30 fps`, góc nhìn thẳng đứng vùng cho ăn); mã `HW-002` tương ứng cảm biến độ dẫn điện TDS.

---

## 1. Tổng Quan Kiến Trúc Luồng Video & Phân Ranh Giới Phạm Vi

### 1.1 Phân ranh giới phạm vi (`S4-05` vs `OOP-54`, `S4-06`, `S5-06`)

| Hạng mục | Phạm vi thuộc `S4-05` (`OOP-82`) | Hạng mục tách biệt (Out of Scope của `S4-05`) |
| --- | --- | --- |
| **Camera & giá đỡ tại bể** | Quy chuẩn gá lắp camera thẳng đứng trên vùng cho ăn, chiếu sáng chống lóa, cấu hình luồng video H.264 độ trễ thấp, biên bản nghiệm thu góc nhìn thực địa. | Thu thập bộ ảnh huấn luyện đầy đủ và gán nhãn YOLO (thuộc [`S2-12`](./ml/data-plan.md) và sprint AI). |
| **Trạm chuyển tiếp tại ao (`OOP-54`)** | Định nghĩa giao diện nhận luồng vào `media-gateway` theo đường dẫn `pond-<pondId>` (`overridePublisher: yes`, `readTimeout: 10s`). | **`OOP-54` (Out of Scope):** Phần mềm/thiết bị trạm chuyển tiếp biên tại ao lấy RTSP từ camera nội bộ và đẩy bền bỉ lên VPS MediaMTX. Trong khi `OOP-54` chưa hoàn thiện, kiểm thử thực địa có thể dùng máy kỹ thuật cùng LAN với Tapo đẩy luồng tạm lên `pond-<pondId>`. |
| **Media Gateway & Xác thực** | Container `media-gateway` (MediaMTX) trên VPS, tuyến proxy HTTPS qua Kong (`/media/webrtc`, `/media/hls`), cổng WebRTC ICE (`8189/udp+tcp`), API cấp token ngắn hạn `POST /api/v1/ponds/{pondId}/camera/token` và webhook xác thực nội bộ `POST http://svc-pond-config:8082/internal/camera/auth`. | Không mở công khai cổng RTSP/API quản trị của MediaMTX ra Internet; không để lộ địa chỉ RTSP gốc của camera xuống trình duyệt. |
| **Giao diện trình duyệt (`S4-06`)** | Cung cấp đường dẫn `webRtcUrl`, `llHlsUrl`, quy trình đo độ trễ WebRTC `<= 2 giây`, hướng dẫn kiểm thử dự phòng LL-HLS và lưu ý gắn `?token=` cho `hls.js`. | **`S4-06` (Out of Scope):** Thành phần React player tích hợp vào trang ao (nút thử kết nối lại, lớp phủ trạng thái, hiển thị thông báo `Không nhận được tín hiệu Camera` trên SPA). |
| **Thị giác máy tính (`S5-06`)** | Bảo đảm góc nhìn thấy rõ điểm thả cám và đáy vùng cho ăn (phù hợp cám viên chìm) và sẵn sàng đường dẫn luồng nội bộ trên MediaMTX. | **`S5-06` (Out of Scope):** `svc-feeding-vision` đọc khung hình từ MediaMTX để chạy phát hiện cá/viên cám và điều khiển chu trình cho ăn thích ứng (`FR-FEED-003`, `FR-FEED-004`). |

### 1.2 Sơ đồ kiến trúc luồng video

```mermaid
flowchart LR
    Cam["Camera IP Tapo C200/C222 (RTSP H.264 trong LAN bể)"]
    Relay["Trạm chuyển tiếp biên (OOP-54 - Out of Scope)"]
    MTX["MediaMTX media-gateway trên VPS (path pond-pondId, overridePublisher: yes)"]
    Kong["Kong API Gateway (HTTPS :443 - /media/webrtc & /media/hls)"]
    ICE["Kênh WebRTC ICE (:8189/udp ưu tiên, :8189/tcp dự phòng)"]
    Web["Trình duyệt Web (S4-06 - HTML5 WebRTC WHEP / dự phòng LL-HLS)"]
    PondCfg["svc-pond-config:8082 (Webhook nội bộ /internal/camera/auth)"]

    Cam -->|"RTSP nội bộ"| Relay
    Relay -->|"Đẩy luồng vào path pond-pondId"| MTX
    MTX <-->|"POST /internal/camera/auth (Docker nội bộ)"| PondCfg
    MTX -->|"WHEP :8889 / LL-HLS :8888 nội bộ"| Kong
    Kong -->|"HTTPS :443 (TLS 1.2/1.3)"| Web
    MTX <-->|"DTLS-SRTP media"| ICE
    ICE <-->|"Độ trễ <= 2.0s"| Web
```

### 1.3 Luồng xác thực hai chặng (Token ngắn hạn & Webhook nội bộ)

```mermaid
sequenceDiagram
    autonumber
    participant Web as Trình duyệt (CUSTOMER)
    participant Kong as Kong Gateway (:443 HTTPS)
    participant PondCfg as svc-pond-config (:8082)
    participant MTX as MediaMTX (media-gateway)

    Web->>Kong: POST /api/v1/ponds/{pondId}/camera/token (Bearer JWT RS256)
    Kong->>Kong: Xác thực chữ ký JWT RS256 & hạn dùng exp
    Kong->>PondCfg: Chuyển tiếp yêu cầu kèm JWT hợp lệ
    PondCfg->>PondCfg: Kiểm tra role CUSTOMER, chủ sở hữu pondId & ao đã cấu hình camera
    PondCfg-->>Web: 200 OK { token, expiresAt, webRtcUrl (https://), llHlsUrl (https://) }

    Note over Web,MTX: Không bao giờ trả địa chỉ RTSP gốc của camera xuống trình duyệt

    Web->>Kong: POST /media/webrtc/pond-{pondId}/whep?token=... (hoặc GET /media/hls/.../index.m3u8?token=...)
    Kong->>MTX: Chuyển tiếp nội bộ tới endpoint WebRTC/HLS kèm ?token=...
    MTX->>PondCfg: POST http://svc-pond-config:8082/internal/camera/auth (action, protocol, path, token, query)
    PondCfg->>PondCfg: Kiểm tra chữ ký token, hạn dùng exp, khớp pondId trong path, chỉ cho phép read trên webrtc/hls
    PondCfg-->>MTX: 200 OK (hợp lệ) hoặc 401/403 (từ chối)
    MTX-->>Web: 201 Created (SDP Answer) / 200 OK (Playlist) -> Media qua :8189/udp+tcp hoặc HTTPS :443
```

**Tóm tắt quy tắc kiểm soát truy cập & cấu hình triển khai:**
1. `POST /api/v1/ponds/{pondId}/camera/token`: yêu cầu JWT RS256 hợp lệ với vai trò `CUSTOMER`. `svc-pond-config` kiểm tra người gọi là chủ sở hữu của `pondId` (sai chủ ao trả `403 Forbidden`) và ao đã có cấu hình camera (ao không tồn tại hoặc chưa gắn camera trả `404 Not Found`).
2. Phản hồi `CameraSession` theo [OpenAPI](../contracts/openapi.yaml) bắt buộc gồm đủ 4 trường `{token, expiresAt, webRtcUrl, llHlsUrl}` (token ký HS256 ngắn hạn, TTL mặc định `CAMERA_TOKEN_TTL_SECONDS = 300 giây`), trong đó cả `webRtcUrl` và `llHlsUrl` đều dùng giao thức `https://` qua tên miền `api.<domain>` và **không** chứa địa chỉ RTSP gốc.
3. MediaMTX (`bluenviron/mediamtx:1.12.2-ffmpeg`, cấu hình tại [`infra/mediamtx/mediamtx.yml`](../infra/mediamtx/mediamtx.yml)) chỉ chấp nhận đường dẫn đúng chuẩn UUID chữ thường `pond-<pondId>`, bật `overridePublisher: yes`, `readTimeout: 10s`, và gọi webhook nội bộ `POST http://svc-pond-config:8082/internal/camera/auth` (chỉ giao tiếp trong mạng nội bộ `aquacare-net`). Webhook chỉ trả `200 OK` khi đồng thời thỏa:
   - Token hợp lệ và chưa quá hạn (`exp`) — quá hạn trả `401`.
   - `pondId` trong token khớp chính xác với đường dẫn `pond-<pondId>` — lệch ao trả `403`.
   - Hành động là `read` và giao thức là `webrtc` hoặc `hls` — hành động `publish`/`playback` hoặc giao thức `rtsp` dùng viewer token bị từ chối `403`.
4. Kong Gateway (`media-gateway-webrtc` và `media-gateway-hls`) gỡ tiền tố `/media/webrtc`, `/media/hls` khi chuyển tiếp vào `media-gateway:8889` / `media-gateway:8888`, giữ chặt CORS tại Kong và tự động viết lại header `Location` của WHEP sang `/media/webrtc/...` để trình duyệt gửi trickle-ICE `PATCH` và đóng phiên `DELETE` qua HTTPS `:443`.

### 1.4 Ranh giới kiểm chứng: Tự động hóa (CI) vs Nghiệm thu thực địa & VPS thật

Nhóm tách bạch rõ những gì đã được chứng minh bằng mã nguồn/CI và những gì **bắt buộc phải đo trực tiếp** tại bể thử và trên VPS chạy thật trước khi đóng nghiệm thu thực địa:

| Nhóm kiểm chứng | Đã kiểm chứng tự động (CI / Unit / Integration Test) | Bắt buộc nghiệm thu thực địa tại bể & trên VPS thật |
| --- | --- | --- |
| **Xác thực & phân quyền token** | Kiểm thử tự động hợp đồng `POST /api/v1/ponds/{pondId}/camera/token` (JWT, `CUSTOMER`, chủ ao `403`, chưa cấu hình camera `404`, chuẩn `https://`, không lộ RTSP) và webhook `/internal/camera/auth` (hết hạn `401`, sai `pondId` `403`, sai giao thức `rtsp` hoặc `publish` `403`). | Chạy lại 5 kịch bản lỗi đầu-cuối (Mục 4) qua tên miền `https://api.<domain>` thật trên VPS có Kong + MediaMTX + `svc-pond-config` chạy cùng lúc. |
| **Cấu hình hạ tầng MediaMTX & Kong** | Kiểm tra cú pháp file cấu hình (`mediamtx.yml`, `kong.yml.template`, `docker-compose*.yml`), định tuyến `/media/webrtc`, `/media/hls`, thông số `overridePublisher: yes`, `readTimeout: 10s`. | Xác nhận mở đúng cổng tường lửa UFW và Cloud Firewall (`443/tcp`, `8189/udp`, `8189/tcp`), khóa cổng nội bộ (`8554`, `8888`, `8889`, `9997`), kiểm tra `MTX_WEBRTCADDITIONALHOSTS` khớp IP công khai VPS. |
| **Góc nhìn & quang học tại bể** | Không thể kiểm chứng trong CI. | Gá lắp thực tế Tapo C200/C222, chốt đúng model trên tem, kiểm tra khung hình gốc thấy đồng thời điểm thả cám và đáy vùng cho ăn (cám viên chìm), khử lóa mặt nước và chụp ảnh đối chiếu (Mục 2 & Mục 5). |
| **Độ trễ WebRTC (`<= 2.0s`) & LL-HLS** | Không thể đo độ trễ mạng thật và phần cứng mã hóa camera trong CI. | Đo 5 mẫu liên tiếp bằng đồng hồ bấm giây mili giây trên mạng Wi-Fi/4G thật (`TC-NFR-02`, Mục 3), xác nhận mọi mẫu và P95 `<= 2,0 giây`; kiểm thử dự phòng LL-HLS. |
| **Rút nguồn camera tự nối lại** | Không thể mô phỏng trọn vẹn chu kỳ mất nguồn, khởi động lại Wi-Fi của Tapo và tái kết nối từ mạng ngoài trong CI. | Rút nguồn vật lý camera `30 giây`, xác nhận trạng thái mất tín hiệu và tự nối lại không cần khởi động lại MediaMTX hay VPS (`TC-FEED-11`, Mục 4.5). |

---

## 2. Hướng Dẫn Kỹ Thuật Gá Lắp Camera Thẳng Đứng Trên Vùng Cho Ăn

### 2.1 Yêu cầu góc nhìn & căn chỉnh cho thức ăn viên chìm

Đồng bộ với [SRS v1.5+ (`FR-FEED-003`, `A-003`)](./SRS.md) và [Kế hoạch thu thập ảnh CV](./ml/data-plan.md):

1. **Góc trục ống kính:** Lắp camera thẳng đứng hướng xuống mặt nước với góc **`90° ± 5°`** (dùng ứng dụng đo nghiêng/thước thủy đặt trên mặt phẳng thân hoặc giá đỡ khi siết khóa góc).
2. **Hai vùng bắt buộc phải thấy rõ đồng thời trong khung hình:**
   - **Mặt nước tại điểm thả cám:** quan sát đàn cá gom về vùng cho ăn và mốc viên cám đầu tiên chạm mặt nước.
   - **Đáy vùng cho ăn:** vì AquaCare dùng **cám viên chìm**, viên cám sau khi rơi sẽ chìm xuống đáy; khung hình ở kích thước gốc 100% phải phân biệt rõ từng viên cám nằm dưới đáy với sỏi, bóng cá và bọt khí.
3. **Không gian sạch vật cản:**
   - Không để thanh giá đỡ, dây nguồn, phễu xả cám hoặc mép thành bể che khuất vùng ăn.
   - Đặt vòi sủi khí và đầu hồi bơm lệch khỏi tâm vùng cho ăn để mặt nước phía trên vùng ăn không bị sóng mạnh và dày đặc bọt khí.
   - Chọn nền đáy bể đồng màu, tương phản tốt với màu nâu sẫm của viên cám; tránh rải sỏi hạt nhỏ có màu và kích thước giống viên cám ngay trong vùng ăn.
4. **Cố định hướng nhìn:** Trong ứng dụng Tapo, **tắt hoàn toàn** tính năng tự xoay theo chuyển động (`Auto Tracking` / `Motion Tracking`) và tuần tra (`Patrol`) để tránh lệch vùng ăn đã khoanh ở `FR-FEED-001`.

### 2.2 Bảng tính độ cao gá lắp & vùng phủ theo góc nhìn ống kính (FOV)

Với camera TP-Link Tapo `C200` / `C222` (khung hình 16:9, ống kính góc rộng phổ biến cho góc nhìn ngang $\text{FOV}_h \approx 75^\circ\text{–}95^\circ$, góc nhìn dọc $\text{FOV}_v \approx 45^\circ\text{–}55^\circ$), kích thước vùng phủ trên mặt nước ở độ cao $H$ (đo từ mặt trước ống kính đến mặt nước) được tính theo công thức:

$$W = 2 \cdot H \cdot \tan\left(\frac{\text{FOV}_h}{2}\right), \qquad D = 2 \cdot H \cdot \tan\left(\frac{\text{FOV}_v}{2}\right)$$

Trong đó:
- $H$: khoảng cách thẳng đứng từ mặt kính ống kính tới mặt nước (cm).
- $W$: chiều rộng vùng phủ theo cạnh ngang khung hình 16:9 (cm).
- $D$: chiều sâu vùng phủ theo cạnh dọc khung hình 16:9 (cm).

| Độ cao ống kính tới mặt nước $H$ | Vùng phủ ngang $W$ ($\text{FOV}_h = 75^\circ\text{–}95^\circ$) | Vùng phủ dọc $D$ ($\text{FOV}_v = 45^\circ\text{–}55^\circ$) | Khuyến nghị áp dụng cho bể thử trong nhà |
| ---: | :---: | :---: | --- |
| **60 cm** | `92 – 131 cm` | `50 – 62 cm` | Bể kính nhỏ (dài `60–100 cm`), ưu tiên phóng lớn để thấy rõ từng viên cám chìm nhỏ dưới đáy. |
| **80 cm** | `123 – 175 cm` | `66 – 83 cm` | **Mức cân bằng khuyến nghị** cho bể thử tiêu chuẩn: vừa thấy đàn cá tiến vào vùng ăn vừa rõ viên cám đáy. |
| **100 cm** | `153 – 218 cm` | `83 – 104 cm` | Bể rộng trung bình hoặc mực nước sâu cần biên quan sát rộng hơn quanh điểm thả cám. |
| **120 cm** | `184 – 262 cm` | `99 – 125 cm` | Giới hạn trên khuyến nghị cho bể trong nhà; kiểm tra kỹ độ rõ viên cám đáy ở zoom 100% trước khi chốt. |

**Lưu ý khi căn độ cao thực tế (`60 cm – 120 cm`):**
- Do khúc xạ ánh sáng qua mặt nước ($n \approx 1,33$), góc nhìn mở rộng trong nước hẹp hơn một chút so với không khí ($H_{\text{tương đương}} \approx H + h_{\text{nước}}/1,33$, với $h_{\text{nước}}$ là chiều sâu nước). Vì vậy, sau khi chọn độ cao trong dải `60–120 cm`, luôn thả thử `3–5` viên cám chìm, dừng hình ở kích thước gốc `100%` (theo [Mục 2 của `docs/ml/data-plan.md`](./ml/data-plan.md#2-checklist-tại-bể)) và xác nhận từng viên cám dưới đáy hiện rõ tối thiểu khoảng `6–10 px` theo đường kính; nếu quá nhỏ hoặc mờ thì hạ dần $H$ nhưng vẫn bảo đảm bao trọn vùng ăn.
- Luôn kiểm tra không có bóng của thanh gá, mép thành bể hoặc bóng chụp đèn đổ cắt ngang đáy vùng cho ăn.

### 2.3 Yêu cầu chiếu sáng tán xạ bên hông chống lóa mặt nước

Đồng bộ với [Mục 2](./ml/data-plan.md#2-checklist-tại-bể) và [Mục 4 của `docs/ml/data-plan.md`](./ml/data-plan.md#4-thử-cảnh-tối-và-lóa):

1. **Hướng đặt đèn:** Dùng nguồn sáng LED tán xạ đặt **bên hông bể**, chiếu xiên góc khoảng `30°–45°` so với mặt nước (hoặc hắt qua tấm tán sáng trắng mờ). **Không** đặt đèn chiếu thẳng đứng ngay cạnh camera vì tia phản xạ gương sẽ đi thẳng vào ống kính tạo mảng trắng lóa che mất đáy bể.
2. **Kiểm soát nguồn sáng phụ:** Tắt bóng đèn trần nằm ngay trên trục phản xạ của bể, hoặc kéo rèm/dùng tấm chắn tối màu nếu ánh sáng cửa sổ phản chiếu trực tiếp lên vùng cho ăn.
3. **Tắt đèn hồng ngoại (IR) khi có đèn bể:** Trên ứng dụng Tapo, đặt chế độ **Day Mode** (không tự bật LED hồng ngoại ban đêm khi đèn chiếu sáng bể đang hoạt động), vì đèn IR tích hợp nằm sát ống kính sẽ tạo đốm sáng phản chiếu rất gắt trên mặt nước.
4. **Kiểm chứng chống lóa:** Sau khi bố trí đèn, bật luồng trực tiếp, giữ nguyên góc máy và kiểm tra toàn bộ đáy vùng cho ăn không có vùng cháy sáng (overexposed) dễ bị nhầm với viên cám hoặc che mất biên thân cá.

### 2.4 Yêu cầu nguồn điện, cơ khí, chống nước & lộ trình ngoài trời

| Hạng mục | Cấu hình demo bể trong nhà (hiện tại) | Lộ trình triển khai ao ngoài trời (sản xuất) |
| --- | --- | --- |
| **Model camera** | TP-Link Tapo (`C200` hoặc `C222`, đối chiếu tem thiết bị theo [hồ sơ linh kiện](../hardware/component-selection.md)). | Camera IP thân cố định (bullet/turret) đạt chuẩn chống nước bụi **tối thiểu IP66**, độ phân giải `>= 1080p @ 15–30 fps` ([SRS Mục 2.1.4 & `HW-008`](./SRS.md)). |
| **Giá đỡ cơ khí** | **Giá đỡ cứng có khóa góc** (khung nhôm định hình, giá kẹp kim loại hoặc khung PVC có ốc siết chống trượt); không dùng băng dính hoặc khớp nhựa lỏng phía trên mặt nước. | Cột/tay đòn thép mạ kẽm hoặc inox cố định chắc chắn, có mái che nắng mưa chống đọng giọt nước trên mặt kính ống kính. |
| **Cấp nguồn & an toàn điện** | Dùng adapter nguồn riêng của Tapo (tách biệt hoàn toàn với nguồn bo STM32/ESP32); bố trí **vòng nhỏ giọt (drip loop)** trên dây nguồn thấp hơn ổ cắm để tránh nước chảy dọc dây vào adapter; dùng ổ cắm có bảo vệ chống giật (RCD/ELCB) cách xa mép nước. | Ưu tiên cấp nguồn **PoE (IEEE 802.3af)** qua cáp mạng ngoài trời đi trong ống ruột gà chống UV, hoặc nguồn 12 V DC đặt trong hộp kỹ thuật chống nước IP65+ có chống sét lan truyền. |
| **Kết nối mạng** | Wi-Fi 2.4 GHz ổn định (cường độ tín hiệu mục tiêu `>= -65 dBm` tại vị trí bể), gán địa chỉ IP tĩnh theo MAC trên router LAN để trạm chuyển tiếp không bị mất địa chỉ sau khi mất điện. | Ưu tiên Ethernet có dây (PoE) nối tới trạm chuyển tiếp/router 4G để giảm suy hao gói tin và giữ độ trễ WebRTC ổn định. |

### 2.5 Khuyến nghị cấu hình luồng video để WebRTC đạt độ trễ `<= 2 giây`

Để MediaMTX chuyển tiếp thẳng luồng (zero-transcode / remux trực tiếp) sang WebRTC trình duyệt với độ trễ ổn định dưới `2,0 giây` và đồng thời đáp ứng yêu cầu hình ảnh của `HW-008`, cấu hình luồng video đầu vào phải tuân thủ bảng dưới đây:

| Tham số | Giá trị khuyến nghị | Lý do kỹ thuật cho WebRTC `<= 2s` |
| --- | --- | --- |
| **Codec video** | **H.264** (`Baseline` hoặc `Main` profile) | Hỗ trợ giải mã phần cứng đồng đều trên Chrome, Edge, Firefox, Safari mà không cần transcode trên VPS. **Không dùng H.265/HEVC** cho WebRTC trình duyệt. |
| **B-frames** | **Tắt (`0` B-frames)** | WebRTC yêu cầu truyền khung hình theo thứ tự thời gian thực; B-frames gây tăng bộ đệm giải mã, giật hình hoặc lỗi phát trên trình duyệt. |
| **Độ phân giải** | `1920×1080` (ưu tiên) hoặc `1280×720` | `1080p` đáp ứng `HW-008` và nhìn rõ viên cám chìm; hạ xuống `720p` nếu băng thông upload tại vị trí bể không ổn định. |
| **Tốc độ khung hình (FPS)** | `15 – 25 fps` (khuyến nghị `15 – 20 fps`) | Nằm trong dải `15–30 fps` của `HW-008`, vừa mượt cho người xem, dư cho suy luận CV `>= 5 FPS` (`NFR-PERF-002`), vừa tiết kiệm băng thông upload. |
| **GOP / Keyframe interval** | **`1 giây`** (tối đa `2 giây`, tức `15–30` khung hình/GOP) | GOP dài làm tăng mạnh thời gian hiện khung đầu (TTFF), chậm phục hồi sau mất gói và làm tăng độ trễ LL-HLS. |
| **Bitrate** | **CBR `1 – 2 Mbps`** (`1.000 – 2.000 kbps`), tắt `Smart Codec` / `H.264+` | Giữ băng thông ổn định, tránh đỉnh bitrate đột ngột gây nghẽn hàng đợi mạng và tránh cơ chế kéo dài GOP động của `H.264+`. |
| **Âm thanh** | **Tắt âm thanh** (ưu tiên), hoặc **Opus / G.711 (PCMU/PCMA)** nếu cần | Giảm băng thông và tránh lỗi thương lượng codec WebRTC (trình duyệt không hỗ trợ trực tiếp AAC trong WebRTC; nếu camera xuất AAC/PCM lạ, trạm chuyển tiếp nên bỏ track âm thanh bằng `-an`). |

**Lưu ý riêng với TP-Link Tapo `C200` / `C222`:**
- Bật **Camera Account** trong ứng dụng Tapo (*Device Settings → Advanced Settings → Camera Account*) để mở truy cập RTSP cục bộ (luồng chính độ phân giải cao `/stream1`, luồng phụ `/stream2`).
- **Tuyệt đối không** lưu chuỗi RTSP chứa tài khoản/mật khẩu vào kho Git, biên bản hay tin nhắn công khai.
- Trước khi nghiệm thu, dùng `ffprobe` trên máy kỹ thuật cùng LAN để xác nhận thực tế codec (`h264`), không có B-frames (`has_b_frames=0`), độ phân giải và FPS thực tế của `/stream1` (ghi thông số vào Bảng 5.1, không ghi mật khẩu).

---

## 3. Quy Trình Đo Độ Trễ WebRTC (`<= 2 Giây`, `TC-NFR-02`, `NFR-PERF-002`)

### 3.1 Chuẩn bị môi trường đo

1. **Nguồn thời gian độ phân giải mili giây:**
   - Dùng một điện thoại/máy tính bảng chạy đồng hồ bấm giây hiển thị tới mili giây (`HH:MM:SS.mmm`, hoặc mở trang `https://time.is` / ứng dụng stopwatch toàn màn hình, chữ số lớn, độ sáng vừa phải không bị lóa).
   - Đặt đồng hồ nằm gọn và sắc nét trong vùng nhìn của camera Tapo (đặt trên giá khô phía trên mép bể, tránh rơi vào nước).
   - *Mẹo kỹ thuật:* Dùng **đồng hồ bấm giây chạy liên tục** loại bỏ hoàn toàn sai số lệch đồng hồ hệ thống (NTP skew) giữa camera, VPS và máy tính người xem.
2. **Thiết bị hiển thị luồng WebRTC:**
   - Dùng máy tính hoặc điện thoại khác (ưu tiên đo cả trên mạng Wi-Fi khác mạng hoặc 4G để phản ánh đường đi thực tế qua Internet và VPS).
   - Mở trình duyệt phiên bản hiện hành (Chrome, Edge hoặc Safari).
3. **Lấy phiên xem hợp lệ từ `api-gateway`:**
   ```bash
   curl -sS -X POST "https://api.<domain>/api/v1/ponds/<pondId>/camera/token" \
     -H "Authorization: Bearer <JWT_CUSTOMER>" \
     -H "Content-Type: application/json"
   ```
   Xác nhận phản hồi `200 OK` trả về `{ "token": "...", "expiresAt": "...", "webRtcUrl": "https://api.<domain>/media/webrtc/pond-<pondId>/whep?token=...", "llHlsUrl": "https://api.<domain>/media/hls/pond-<pondId>/index.m3u8?token=..." }`.
4. **Mở luồng WebRTC WHEP:**
   - Kết nối tới đúng `webRtcUrl` bằng trang thử nghiệm WHEP (hoặc giao diện ao `S4-06` sau khi tích hợp).
   - Xác nhận trình duyệt đang phát bằng **WebRTC** (trong DevTools → Network có yêu cầu `POST /media/webrtc/pond-<pondId>/whep?token=...` trả `201 Created`, hoặc kiểm tra `chrome://webrtc-internals` có luồng RTP video đang tăng `framesDecoded`).

### 3.2 Trình tự đo 5 lần liên tiếp

1. Đợi luồng WebRTC chạy ổn định ít nhất **10 giây** sau khi lên hình.
2. Đặt màn hình trình duyệt đang phát WebRTC cạnh đồng hồ nguồn đặt trước camera Tapo (sao cho một máy ảnh/điện thoại chụp hình có thể bắt trọn cả **đồng hồ nguồn** lẫn **hình đồng hồ trên video WebRTC** trong cùng một khung ảnh).
3. Chụp **5 ảnh liên tiếp**, mỗi lần chụp cách nhau tối thiểu **5 giây**.
4. Với từng ảnh $i \in \{1, 2, 3, 4, 5\}$, đọc đồng thời hai mốc thời gian và tính độ trễ đầu-cuối:
   $$\Delta t_i = t_{\text{thực}, i} - t_{\text{trên video}, i}$$
   - $t_{\text{thực}, i}$: số hiển thị trên đồng hồ đặt trước ống kính camera.
   - $t_{\text{trên video}, i}$: số hiển thị của chính đồng hồ đó bên trong khung video WebRTC trên trình duyệt.
5. Ghi cả 5 mẫu, tính giá trị trung bình và **P95** (với cỡ mẫu $N = 5$, lấy giá trị lớn nhất $\max(\Delta t_1 \dots \Delta t_5)$ làm mốc kiểm soát chặt P95) vào **Bảng 5.3**.

### 3.3 Tiêu chí đạt & Khắc phục khi độ trễ `> 2,0 giây`

- **Tiêu chí nghiệm thu (`NFR-PERF-002`, `TC-NFR-02`, `TC-FEED-10`):**
  - Tất cả **5/5 mẫu** có $\Delta t_i \le 2,0\text{ giây}$.
  - Giá trị **P95 $\le 2,0\text{ giây}$**.
  - Hình ảnh rõ nét, không đứng hình kéo dài quá `1 giây` trong suốt phiên đo.
- **Hướng dẫn chẩn đoán và xử lý nếu $\Delta t > 2,0\text{ giây}$ hoặc WebRTC không lên hình:**

| Triệu chứng / Nguyên nhân nghi ngờ | Cách kiểm tra | Biện pháp khắc phục |
| --- | --- | --- |
| **Cổng WebRTC ICE `8189` bị chặn** | Kiểm tra `sudo ufw status verbose` trên VPS và bảng **Cloud Firewall / Security Group** của nhà cung cấp VPS; kiểm tra `chrome://webrtc-internals` xem ICE có bị `failed` hoặc chỉ rơi sang TCP chậm không. | Mở `8189/udp` (ưu tiên) và `8189/tcp` (dự phòng) trên cả UFW lẫn Cloud Firewall, bên cạnh `443/tcp`. |
| **Thiếu hoặc sai `MEDIAMTX_WEBRTC_ADDITIONAL_HOSTS` (`MTX_WEBRTCADDITIONALHOSTS`)** | Kiểm tra biến môi trường container `media-gateway` và SDP Answer trả về từ WHEP xem địa chỉ IP trong dòng `a=candidate` có đúng **IP công khai (public IPv4)** của VPS không. | Cấu hình đúng `MEDIAMTX_WEBRTC_ADDITIONAL_HOSTS=<PUBLIC_IP_VPS>` trong file môi trường VPS (`/etc/aquacare/vps.env`; Docker Compose tự ánh xạ sang `MTX_WEBRTCADDITIONALHOSTS` bên trong container) rồi khởi động lại `media-gateway`. |
| **GOP quá dài hoặc có B-frames / bộ đệm đẩy lớn** | Dùng `ffprobe` kiểm tra khoảng cách keyframe và `has_b_frames`; kiểm tra cờ của trạm chuyển tiếp (`OOP-54`). | Đưa GOP về **`1 giây`** (tối đa `2 giây`), tắt B-frames; nếu dùng FFmpeg đẩy luồng tạm thì bật `-fflags nobuffer -flags low_delay` và remux `-c:v copy` (tránh re-encode không cần thiết). |
| **Trình duyệt tự rơi về dự phòng LL-HLS** | Mở DevTools → tab Network kiểm tra xem trình duyệt có đang tải `.m3u8` / `.mp4` thay vì giữ phiên `RTCPeerConnection` từ `/whep` không. | Sửa nguyên nhân WebRTC lỗi (ICE/`8189`/codec H.264) để trình duyệt dùng luồng WebRTC chính thay vì LL-HLS. |
| **Nghẽn băng thông upload tại bể hoặc CPU VPS cao** | Kiểm tra tốc độ upload tại bể (cần tối thiểu `1,5×` bitrate camera) và chạy `docker stats` trên VPS. | Giảm bitrate CBR về `1–1,5 Mbps` hoặc hạ độ phân giải thử về `1280×720 @ 15 fps`; tắt track âm thanh nếu chưa tắt. |

### 3.4 Kiểm thử dự phòng LL-HLS & Lưu ý tích hợp cho `S4-06`

Khi trình duyệt hoặc mạng doanh nghiệp chặn hoàn toàn kết nối WebRTC ICE (`8189/udp+tcp`), hệ thống sử dụng đường dẫn dự phòng `llHlsUrl` (`https://api.<domain>/media/hls/pond-<pondId>/index.m3u8?token=<token>`, cấu hình `hlsVariant: lowLatency`, `hlsSegmentDuration: 1s`, `hlsPartDuration: 200ms`):

1. **Kiểm tra nhanh bằng `curl`:**
   ```bash
   curl -i "https://api.<domain>/media/hls/pond-<pondId>/index.m3u8?token=<TOKEN>"
   ```
   Kỳ vọng: mã `200 OK`, header `Content-Type: application/vnd.apple.mpegurl`, nội dung bắt đầu bằng `#EXTM3U` và chứa đường dẫn media playlist.
2. **Kiểm tra phát trên trình duyệt:**
   - Trên Safari (macOS/iOS) hoặc trình duyệt hỗ trợ `hls.js` (Chrome/Edge/Firefox), xác nhận luồng phát được khi WebRTC không khả dụng (độ trễ LL-HLS thông thường nằm trong khoảng `2–6 giây`, không dùng để thay thế yêu cầu độ trễ `<= 2,0 giây` của WebRTC chính).
3. **Lưu ý tích hợp bắt buộc cho Frontend `S4-06` (`hls.js`):**
   - Trong LL-HLS của MediaMTX, tệp master playlist `index.m3u8` tham chiếu tới các tệp con (media playlist `.m3u8`, đoạn khởi tạo `init.mp4` và các phân đoạn/part `.mp4`). Các đường dẫn tương đối bên trong playlist **không tự mang sẵn** tham số `?token=...`.
   - Nếu `hls.js` gọi các tệp con mà không gắn lại `?token=...`, MediaMTX sẽ gọi webhook `/internal/camera/auth` với query rỗng và trả về `401 Unauthorized`, khiến video không phát được dù `index.m3u8` trả `200 OK`.
   - Do đó, `S4-06` bắt buộc cấu hình `xhrSetup` (hoặc `fetchSetup` nếu dùng FetchLoader) để gắn `?token=<token>` cho mọi yêu cầu con thuộc đúng cùng origin & đường dẫn `/media/hls/pond-<pondId>/`, **không** gắn token sang origin khác:

```ts
// Ví dụ cấu hình bắt buộc cho hls.js trong S4-06
const streamOrigin = new URL(session.llHlsUrl).origin;
const allowedPrefix = `/media/hls/pond-${pondId}/`;

const hls = new Hls({
  lowLatencyMode: true,
  xhrSetup: (xhr, url) => {
    const target = new URL(url, window.location.href);
    if (
      target.origin === streamOrigin &&
      target.pathname.startsWith(allowedPrefix) &&
      !target.searchParams.has('token')
    ) {
      target.searchParams.set('token', session.token);
      xhr.open('GET', target.toString(), true);
    }
  },
});

hls.loadSource(session.llHlsUrl);
hls.attachMedia(videoElement);
```

- Ngoài ra, `S4-06` cần lập lịch gọi lại `POST /api/v1/ponds/{pondId}/camera/token` trước thời điểm `expiresAt` (ví dụ trước `60 giây`) để làm mới token mượt mà cho các phiên xem kéo dài.

---

## 4. Quy Trình Kiểm Thử Lỗi Bắt Buộc & Rút Nguồn Camera Tự Nối Lại

Thực hiện đầy đủ **5 kịch bản bắt buộc** dưới đây trên môi trường tích hợp thật (VPS + Kong + `svc-pond-config` + `media-gateway` + camera) và ghi kết quả vào **Bảng 5.4**.

### 4.1 Kịch bản 1 — Token hết hạn (`exp` quá hạn) -> Bị từ chối `401`

- **Mục tiêu:** Xác nhận MediaMTX và webhook `/internal/camera/auth` từ chối mọi token đã hết thời hạn sử dụng.
- **Thao tác:**
  1. Gọi `POST /api/v1/ponds/<pondA>/camera/token` để lấy `token` và ghi nhận mốc `expiresAt`.
  2. Chờ qua mốc `expiresAt` tối thiểu `5 giây` (hoặc dùng token đã hết hạn từ phiên trước).
  3. Gửi yêu cầu đọc tới cả hai đầu cuối:
     ```bash
     # Kiểm tra WebRTC WHEP
     curl -i -X POST "https://api.<domain>/media/webrtc/pond-<pondA>/whep?token=<EXPIRED_TOKEN>" \
       -H "Content-Type: application/sdp" --data "v=0"

     # Kiểm tra LL-HLS
     curl -i "https://api.<domain>/media/hls/pond-<pondA>/index.m3u8?token=<EXPIRED_TOKEN>"
     ```
- **Kết quả kỳ vọng:** Cả hai yêu cầu đều bị MediaMTX từ chối với mã **`401 Unauthorized`** (không cấp SDP Answer và không trả nội dung `#EXTM3U`).

### 4.2 Kịch bản 2 — Sai chủ ao & đánh tráo token giữa hai ao -> Bị từ chối `403`

- **Mục tiêu:** Bảo đảm cách ly tuyệt đối dữ liệu video giữa các khách hàng và giữa các ao khác nhau.
- **Thao tác:**
  1. **Bước 2a (Sai chủ ao khi xin token):** Đăng nhập tài khoản `CUSTOMER B` (không sở hữu `<pondA>`), gọi:
     ```bash
     curl -i -X POST "https://api.<domain>/api/v1/ponds/<pondA>/camera/token" \
       -H "Authorization: Bearer <JWT_CUSTOMER_B>"
     ```
  2. **Bước 2b (Gắn token hợp lệ của ao A sang đường dẫn ao B):** Dùng `tokenA` còn hạn vừa cấp cho `<pondA>` để truy cập đường dẫn của `<pondB>`:
     ```bash
     curl -i -X POST "https://api.<domain>/media/webrtc/pond-<pondB>/whep?token=<TOKEN_POND_A>" \
       -H "Content-Type: application/sdp" --data "v=0"

     curl -i "https://api.<domain>/media/hls/pond-<pondB>/index.m3u8?token=<TOKEN_POND_A>"
     ```
  3. *(Kiểm tra bổ sung theo OpenAPI)*: Gọi `POST /api/v1/ponds/<pondNoCamera>/camera/token` cho một ao của chính chủ nhưng chưa cấu hình `cameraStreamUrl`.
- **Kết quả kỳ vọng:**
  - Bước 2a trả **`403 Forbidden`** (theo schema `Error` của OpenAPI).
  - Bước 2b bị từ chối truy cập: webhook `/internal/camera/auth` trả **`403 Forbidden`** do `pondId` trong token không khớp `pond-<pondB>`, MediaMTX từ chối phát luồng (`401`/`403` ở lớp HTTP MediaMTX — kiểm tra cả mã phản hồi HTTP lẫn log `svc-pond-config` xác nhận từ chối `403` vì lệch ao).
  - Kiểm tra bổ sung trả **`404 Not Found`**.

### 4.3 Kịch bản 3 — Sai giao thức (`rtsp`) hoặc lạm dụng viewer token để `publish` -> Bị từ chối `403`

- **Mục tiêu:** Xác nhận viewer token chỉ có quyền đọc (`read`) trên giao thức `webrtc` và `hls`, không thể dùng để đọc RTSP trực tiếp hay đẩy luồng giả mạo (`publish`).
- **Thao tác:**
  1. **Bước 3a (Sai giao thức `rtsp`):** Từ container hoặc kiểm thử nội bộ (vì cổng RTSP không mở công khai), gửi yêu cầu kiểm tra tới webhook `POST http://svc-pond-config:8082/internal/camera/auth` (hoặc thử đọc RTSP nội bộ tới `media-gateway` kèm `?token=<VIEWER_TOKEN>`) với:
     - `action: "read"`, `protocol: "rtsp"`, `path: "pond-<pondA>"`, `query: "token=<VIEWER_TOKEN>"`.
  2. **Bước 3b (Dùng viewer token để `publish`):** Gửi yêu cầu kiểm tra với:
     - `action: "publish"`, `protocol: "webrtc"` (hoặc `"rtsp"`), `path: "pond-<pondA>"`, `query: "token=<VIEWER_TOKEN>"`.
- **Kết quả kỳ vọng:** Cả hai trường hợp đều bị `svc-pond-config` trả **`403 Forbidden`** và MediaMTX từ chối thiết lập phiên đọc RTSP hoặc phiên publish.

### 4.4 Kịch bản 4 — Không lộ địa chỉ RTSP gốc & bắt buộc `https://`

- **Mục tiêu:** Bảo đảm thông tin kết nối nội bộ và tài khoản RTSP của camera không bao giờ rò rỉ ra trình duyệt hoặc mạng công cộng.
- **Thao tác:**
  1. Kiểm tra toàn bộ phản hồi JSON của:
     - `GET https://api.<domain>/api/v1/ponds`
     - `GET https://api.<domain>/api/v1/ponds/<pondA>`
     - `POST https://api.<domain>/api/v1/ponds/<pondA>/camera/token`
  2. Kiểm tra từ máy bên ngoài Internet (bằng `nmap` hoặc `nc`) các cổng nội bộ của MediaMTX trên `<IP_VPS>` (`8554`, `8888`, `8889`, `9997`).
- **Kết quả kỳ vọng:**
  - Không có bất kỳ trường nào trong phản hồi API chứa chuỗi `rtsp://`, `rtsps://`, IP nội bộ của camera hay `username:password` của Tapo.
  - Cả `webRtcUrl` và `llHlsUrl` đều bắt đầu bằng **`https://api.<domain>/media/...`** đi qua Kong HTTPS `:443`.
  - Các cổng nội bộ của MediaMTX (`8554`, `8888`, `8889`, `9997`) đều ở trạng thái `filtered`/`closed` từ mạng ngoài; chỉ mở các cổng theo quy hoạch (`80/tcp`, `443/tcp`, `8883/tcp`, `8189/udp`, `8189/tcp`, và cổng SSH quản trị).

### 4.5 Kịch bản 5 — Rút nguồn camera `30 giây` rồi cắm lại, tự nối lại (`TC-FEED-11`)

- **Mục tiêu:** Chứng minh luồng video chịu lỗi mất nguồn camera và tự khôi phục hoàn toàn qua MediaMTX (`readTimeout: 10s`, `overridePublisher: yes`) **mà không cần khởi động lại MediaMTX hay VPS**.
- **Thao tác:**
  1. Xác nhận luồng WebRTC đang phát trực tiếp ổn định trên trình duyệt; ghi lại mã container ID và thời gian uptime của `media-gateway` (`docker ps --filter name=media-gateway`).
  2. Ghi mốc thời gian **$T_0$** và **rút nguồn điện adapter của camera Tapo** trong đúng **30 giây** (giữ nguyên VPS và MediaMTX).
  3. Quan sát trong 30 giây mất điện:
     - Trong vòng `<= 15 giây` (do `readTimeout: 10s`), xác nhận trên log `media-gateway` phiên publisher cũ đóng sạch và báo mất luồng.
     - Trên trình duyệt người xem, xác nhận hình ảnh dừng / chuyển trạng thái mất tín hiệu (tương ứng thông báo `Không nhận được tín hiệu Camera` khi tích hợp `S4-06`).
  4. Tại mốc **$T_1 = T_0 + 30\text{s}$**, **cắm lại nguồn điện cho camera Tapo**. **Không** chạy bất kỳ lệnh `restart` nào trên `media-gateway`, Kong hay VPS.
  5. Chờ camera khởi động xong, kết nối lại Wi-Fi và luồng đẩy mới nối lại vào `pond-<pondId>` (nhờ `overridePublisher: yes`, kết nối publisher mới thay thế tức thì kết nối treo nếu có).
  6. Ghi mốc thời gian **$T_2$** khi khung hình trực tiếp chạy lại bình thường trên trình duyệt; đo lại 1 mẫu độ trễ WebRTC và kiểm tra lại uptime container `media-gateway`.
- **Kết quả kỳ vọng:**
  - Trạng thái mất tín hiệu được phát hiện rõ ràng trong thời gian rút nguồn `30 giây`.
  - Luồng tự khôi phục hoàn toàn sau khi cắm lại nguồn; container `media-gateway` giữ nguyên PID/uptime (không bị restart thủ công hay tự crash).
  - Độ trễ WebRTC sau khi nối lại vẫn đạt `<= 2,0 giây`.
  - Ghi nhận đầy đủ các mốc $T_0, T_1, T_2$ và thời gian tự khôi phục $\Delta T_{\text{khôi phục}} = T_2 - T_1$ vào **Bảng 5.4**.

---

## 5. Mẫu Biên Bản Nghiệm Thu Lắp Đặt Camera & Ảnh Chụp Góc Nhìn (Thực Địa)

> Sao chép mẫu mục 5 này cho mỗi bể/ao hoặc mỗi lần thay đổi vị trí giá đỡ, camera hay VPS. **Không đưa tệp ảnh/video gốc dung lượng lớn, token phiên còn hạn hay địa chỉ RTSP chứa thông tin đăng nhập vào Git.**

### 5.1 Thông tin chung phiên nghiệm thu

| Trường thông tin | Giá trị ghi nhận thực tế |
| --- | --- |
| **Mã biên bản / Ngày giờ nghiệm thu** | `S4-05-YYYYMMDD-01` · `DD/MM/YYYY HH:MM (UTC+7)` |
| **Mã ao (`pondId`) & Tên bể thử** | `Chưa điền` |
| **Model camera (đọc trực tiếp trên tem)** | `[ ] TP-Link Tapo C200` · `[ ] TP-Link Tapo C222` · `[ ] Khác: ______` |
| **Số serial / MAC thiết bị** *(không ghi mật khẩu)* | `Chưa điền` |
| **Người lắp đặt** | `Chưa điền` |
| **Người kiểm thử / Nghiệm thu** | `Chưa điền` |
| **Khoảng cách ống kính → mặt nước ($H$)** | `____ cm` *(khuyến nghị `60 – 120 cm`)* |
| **Chiều sâu nước tại vùng cho ăn ($h_{\text{nước}}$)** | `____ cm` |
| **Kích thước vùng phủ thực tế tại mặt nước ($W \times D$)** | `____ cm × ____ cm` |
| **Loại cám thử (xác nhận viên chìm)** | `Chưa điền` |
| **Thông số luồng đo từ `ffprobe`** | Codec: `____` · B-frames: `____` · Độ phân giải: `____` · FPS: `____` · GOP: `____ s` · Bitrate: `____ kbps` · Audio: `____` |
| **Tên miền VPS kiểm thử & Mạng người xem** | `https://api.<domain>` · Mạng xem: `[ ] Wi-Fi khác LAN` `[ ] 4G` `[ ] Khác` |

### 5.2 Checklist góc nhìn thấy đáy vùng cho ăn & chống lóa

| STT | Hạng mục kiểm tra tại bể | Đạt | Không đạt | Ghi chú thực tế |
| :-: | --- | :-: | :-: | --- |
| 1 | Trục ống kính vuông góc mặt nước (`90° ± 5°`), đã khóa cứng trên giá đỡ chống trượt. | `[ ]` | `[ ]` | |
| 2 | Thấy trọn điểm viên cám chạm mặt nước và khu vực cá tụ đàn. | `[ ]` | `[ ]` | |
| 3 | **Thấy rõ đáy vùng cho ăn** ở kích thước gốc 100%; phân biệt được từng viên cám chìm với nền đáy, sỏi và bọt khí. | `[ ]` | `[ ]` | |
| 4 | Không bị bóng giá đỡ, phễu máy cho ăn, mép bể hay dây điện che vùng cho ăn. | `[ ]` | `[ ]` | |
| 5 | Đã bố trí đèn tán xạ bên hông, không có mảng lóa mặt nước che đáy vùng ăn; đã tắt IR gây lóa. | `[ ]` | `[ ]` | |
| 6 | Đã tắt `Auto Tracking` / `Patrol` trên Tapo; góc nhìn giữ cố định. | `[ ]` | `[ ]` | |
| 7 | Dây nguồn tách riêng khỏi bo STM32/ESP32, có vòng nhỏ giọt (drip loop) và ổ cắm an toàn cách xa mép nước. | `[ ]` | `[ ]` | |

### 5.3 Kết quả 5 lần đo độ trễ WebRTC (`TC-NFR-02`, `NFR-PERF-002`)

| Lần đo | Thời gian đồng hồ nguồn $t_{\text{thực}}$ | Thời gian hiển thị trên video $t_{\text{trên video}}$ | Độ trễ $\Delta t = t_{\text{thực}} - t_{\text{trên video}}$ (giây) | Tiêu chí (`<= 2,0s`) | Tên tệp ảnh đối chiếu |
| :-: | :---: | :---: | ---: | :---: | --- |
| **1** | `__:__:__.___` | `__:__:__.___` | `____ s` | `[ ] Đạt / [ ] Không` | `latency-01.jpg` |
| **2** | `__:__:__.___` | `__:__:__.___` | `____ s` | `[ ] Đạt / [ ] Không` | `latency-02.jpg` |
| **3** | `__:__:__.___` | `__:__:__.___` | `____ s` | `[ ] Đạt / [ ] Không` | `latency-03.jpg` |
| **4** | `__:__:__.___` | `__:__:__.___` | `____ s` | `[ ] Đạt / [ ] Không` | `latency-04.jpg` |
| **5** | `__:__:__.___` | `__:__:__.___` | `____ s` | `[ ] Đạt / [ ] Không` | `latency-05.jpg` |
| **Tổng hợp** | **Trung bình:** `____ s` | **P95 ($\max$ 5 mẫu):** `____ s` | **Kết luận `TC-NFR-02`:** | `[ ] ĐẠT / [ ] CHƯA ĐẠT` | |

### 5.4 Kết quả kiểm thử LL-HLS, bảo mật & rút nguồn cắm lại

| Mã ca | Kịch bản kiểm thử | Kết quả kỳ vọng | Kết quả thực tế (Mã HTTP / Mốc thời gian) | Đạt / Không đạt |
| --- | --- | --- | --- | :-: |
| **HLS-01** | Dự phòng LL-HLS (`index.m3u8?token=...` + sub-playlist/segment kèm `?token=`) | `200 OK`, phát được video trên trình duyệt hỗ trợ | | `[ ] Đạt / [ ] Không` |
| **SEC-01** | Token hết hạn (`exp` quá hạn) gọi WHEP & LL-HLS | Bị MediaMTX từ chối `401` | | `[ ] Đạt / [ ] Không` |
| **SEC-02a** | Tài khoản không phải chủ ao gọi `POST /ponds/{pondId}/camera/token` | Bị `svc-pond-config` từ chối `403` | | `[ ] Đạt / [ ] Không` |
| **SEC-02b** | Dùng token hợp lệ của ao A gắn sang đường dẫn `pond-<aoB>` | Webhook từ chối `403`, không phát video | | `[ ] Đạt / [ ] Không` |
| **SEC-03** | Dùng viewer token với giao thức `rtsp` hoặc hành động `publish` | Webhook từ chối `403` | | `[ ] Đạt / [ ] Không` |
| **SEC-04** | Kiểm tra phản hồi API & cổng VPS | Không lộ RTSP gốc; `webRtcUrl` & `llHlsUrl` đều `https://`; cổng nội bộ đóng | | `[ ] Đạt / [ ] Không` |
| **REC-01** (`TC-FEED-11`) | Rút nguồn camera `30 giây` rồi cắm lại (không restart MediaMTX/VPS) | Phát hiện mất tín hiệu `<= 15s`; tự nối lại không restart; độ trễ sau nối lại `<= 2,0s` | $T_0=$ `____` · $T_1=$ `____` · $T_2=$ `____` · $\Delta T=$ `____ s` · $\Delta t_{\text{sau}}=$ `____ s` | `[ ] Đạt / [ ] Không` |

### 5.5 Bằng chứng hình ảnh đính kèm & Quy ước lưu trữ ngoài Git

Lưu toàn bộ ảnh chụp gốc và đoạn ghi màn hình/log (đã xóa/che token và mật khẩu) vào thư mục chia sẻ chung ngoài Git theo quy ước nhóm (tương đồng [Mục 5 của `docs/ml/data-plan.md`](./ml/data-plan.md#5-lưu-video-và-chia-tập)):

```text
AquaCare/Ops/S4-05/<YYYYMMDD>_<pondId>/
├── bo-tri-gia-do.jpg          # Toàn cảnh bể, giá đỡ cứng, thước đo độ cao H, vị trí đèn tán xạ & vòng nhỏ giọt
├── goc-nhin-day-vung-an.jpg   # Ảnh chụp màn hình khung hình camera gốc thấy điểm thả cám & đáy vùng ăn có viên cám chìm
├── goc-nhin-day-sach.jpg      # Ảnh chụp màn hình đáy vùng ăn khi không có cám (kiểm chứng chống lóa)
├── latency-01.jpg ... 05.jpg  # 5 ảnh chụp đối chiếu đồng hồ nguồn và màn hình WebRTC (TC-NFR-02)
└── log-kiem-thu-loi.txt       # Trích đoạn kết quả curl/log đã che sạch JWT & token phiên
```

| Loại bằng chứng | Tên tệp trong thư mục chia sẻ | Đường dẫn thư mục chia sẻ nội bộ | Trạng thái |
| --- | --- | --- | :-: |
| **Ảnh bố trí giá đỡ & đèn chống lóa** | `bo-tri-gia-do.jpg` | `Chưa điền` | `[ ] Đã tải lên` |
| **Ảnh chụp màn hình góc nhìn camera thấy đáy vùng cho ăn** | `goc-nhin-day-vung-an.jpg` | `Chưa điền` | `[ ] Đã tải lên` |
| **Ảnh đáy vùng ăn không có cám (kiểm chứng chống lóa)** | `goc-nhin-day-sach.jpg` | `Chưa điền` | `[ ] Đã tải lên` |
| **Bộ 5 ảnh đo độ trễ WebRTC (`TC-NFR-02`)** | `latency-01.jpg` – `latency-05.jpg` | `Chưa điền` | `[ ] Đã tải lên` |
| **Bằng chứng kiểm thử lỗi & rút nguồn tự nối lại** | `log-kiem-thu-loi.txt` | `Chưa điền` | `[ ] Đã tải lên` |

> **Quy tắc bảo mật kho mã nguồn:** Tuyệt đối **không** commit ảnh/video dung lượng lớn, chuỗi `rtsp://user:pass@...`, mật khẩu Wi-Fi, hay JWT/camera token còn hạn vào kho Git.

### 5.6 Xác nhận nghiệm thu

- **Kết luận chung:** `[ ] ĐẠT NGHIỆM THU S4-05` · `[ ] CHƯA ĐẠT (cần khắc phục các mục ghi bên dưới)`
- **Vấn đề tồn đọng / Hành động khắc phục (nếu có):** `Không có / Chưa điền`
- **Người lắp đặt (Họ tên & Ngày):** `__________________________`
- **Người nghiệm thu (Họ tên & Ngày):** `__________________________`
