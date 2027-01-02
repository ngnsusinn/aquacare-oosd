# AquaCare · Bảng sai số cảm biến (OOP-32)

Sai số từng kênh so với mẫu chuẩn, đo bằng [firmware STM32](../firmware/stm32-node/README.md) trên mạch thật.

**Trạng thái: chưa đo.** Ô trống là chưa có số liệu. SRS chưa quy định mức chấp nhận, nhóm chốt sau khi có số đo.

## 1. Điều kiện đo

| Mục | Giá trị |
|---|---|
| Ngày đo, người đo | |
| Commit và phiên bản firmware (dòng `BOOT`) | |
| Hệ số hiệu chuẩn (dòng `CAL`) | |
| Dung dịch pH: hãng, hạn dùng | |
| Dung dịch TDS: hãng, hạn dùng | |
| Nhiệt kế, thước đo | |

## 2. Cách đo

1. Chỉ cấp adapter 1, rút adapter 2. Nhúng đầu dò trong cốc thử, không nhúng vào bể có cá.
2. Hiệu chuẩn theo [mục 4 của README](../firmware/stm32-node/README.md#4-hiệu-chuẩn).
3. Với mỗi điểm đo, chờ 15 giây rồi lấy 10 dòng `DATA` liên tiếp.
4. Ghi trung bình, nhỏ nhất, lớn nhất. Sai số = trung bình − mẫu chuẩn.

Nên có ít nhất một điểm **không** dùng để hiệu chuẩn, vì đo lại đúng điểm đã hiệu chuẩn luôn cho sai số gần 0.

## 3. Kết quả

| Kênh | Mẫu chuẩn | Trung bình | Nhỏ nhất | Lớn nhất | Sai số |
|---|---|---:|---:|---:|---:|
| pH | 4,00 (điểm hiệu chuẩn) | | | | |
| pH | 6,86 (điểm hiệu chuẩn) | | | | |
| pH | 9,18 (điểm kiểm tra) | | | | |
| TDS (ppm) | Điểm hiệu chuẩn: | | | | |
| TDS (ppm) | Điểm kiểm tra: | | | | |
| Nhiệt độ (°C) | Nước đá: | | | | |
| Nhiệt độ (°C) | Nước phòng: | | | | |
| Nhiệt độ (°C) | Nước ấm khoảng 40: | | | | |
| Khoảng cách (mm) | 250 | | | | |
| Khoảng cách (mm) | 400 | | | | |
| Khoảng cách (mm) | 600 | | | | |

Nước đá gần 0 °C có thể báo `OUT_OF_RANGE` vì sai số nhỏ cũng đưa số đo xuống dưới 0. Khi đó ghi lại `temp_adc_v` và đo ở khoảng 5 °C.

## 4. Kiểm tra trên mạch thật

- [ ] Đọc đủ 4 kênh trong 10 phút, `seq` không nhảy cách.
- [ ] Rút nguồn rồi cấp lại, dòng `CAL` giữ nguyên.
- [ ] Hở dây tín hiệu NTC, rồi pH: báo lỗi đầu dò, không có số lạ. Ghi lại mã lỗi, `temp_adc_v` và `ph_v`.
- [ ] Rút điện cực khỏi đầu BNC: ghi lại `ph_v` để biết module phản ứng ra sao.
- [ ] `vdda` lệch không quá 0,05 V so với đồng hồ đo tại chân `3V3`.

## 5. Mức chấp nhận

Nhóm chưa chốt.
