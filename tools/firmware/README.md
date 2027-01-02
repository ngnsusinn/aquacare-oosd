# Công cụ ký gói firmware OTA (`OOP-57`)

Ký tệp `.bin` cục bộ trên máy phát triển/phát hành theo đúng định dạng `bin_signing.py` của core
`arduino-esp32` (`<firmware_bytes><signature><0x00 padding tới 512 byte>`). Máy chủ
`svc-iot-device` chỉ giữ **khóa công khai** (`OTA_SIGNING_PUBLIC_KEY` hoặc
`OTA_SIGNING_PUBLIC_KEY_LOCATION`) để xác minh chữ ký.

> **Bảo mật (`NFR-SEC-003`):** Khóa riêng (`.pem`/`.key`) **không** nằm trong Git và **không** được
> sao chép lên máy chủ. Lệnh `generate-key` tự dò từ thư mục tổ tiên đã tồn tại gần đường dẫn đích
> nhất (kể cả khi thư mục con chưa tồn tại hoặc chạy script từ ngoài repo) và từ chối ghi khóa riêng
> vào trong worktree Git hoặc thư mục `.git` (chỉ có thể bỏ qua khi truyền tường minh
> `--allow-in-repo` cho thử nghiệm đặc biệt).

## Cài đặt

```bash
pip install -r tools/firmware/requirements.txt
```

## Quy trình mẫu

```bash
# 1. Sinh cặp khóa RSA-2048 ngoài repo Git (hoặc ecdsa-p256)
python tools/firmware/sign_firmware.py generate-key --type rsa-2048 --out ~/.aquacare-keys/ota_private.pem

# 2. Trích khóa công khai PEM để cấu hình trên máy chủ (và tùy chọn header C cho ESP32)
python tools/firmware/sign_firmware.py extract-pubkey \
  --key ~/.aquacare-keys/ota_private.pem \
  --out ~/.aquacare-keys/ota_public.pem \
  --c-header ~/.aquacare-keys/ota_public_key.h

# 3. Ký gói firmware (tự tìm bin_signing.py trong Arduino15; truyền --bin-signing-path nếu cần)
python tools/firmware/sign_firmware.py sign \
  --bin build/firmware.bin \
  --key ~/.aquacare-keys/ota_private.pem \
  --out build/firmware_signed.bin

# 4. Kiểm tra chữ ký và xem SHA-256 của toàn bộ tệp đã ký
python tools/firmware/sign_firmware.py verify \
  --file build/firmware_signed.bin \
  --pubkey ~/.aquacare-keys/ota_public.pem
```

Lưu ý: mã `sha256` được tính trên **toàn bộ tệp đã ký** (bao gồm 512 byte chữ ký ở cuối) để bo mạch
xác thực toàn vẹn khi tải qua HTTPS trước khi tách khối chữ ký để kiểm tra.
