# AquaCare · Biên bản rà soát thiết kế (OOP-10)

Rà soát [sơ đồ nguyên lý](aquacare-schematic.pdf) bản 0.3, [bảng chân](pinout.md) và [danh sách đầu cắm](connectors.md) theo HW-001 đến HW-008. Ngày rà soát: 19/12/2026.

> **Chưa xác nhận trên thiết bị thật.** Hai bo và cảm biến chưa giao. Kết luận dưới đây dựa trên file KiCad và tài liệu của hãng. Mục nào cần đo thì ghi **Chờ hàng về**.

## 1. Kết luận

- Thiết kế có đủ các khối OOP-10 yêu cầu.
- Bốn trường hợp lỗi trong Jira đều đạt ở mức thiết kế.
- KiCad ERC: 0 lỗi, 0 cảnh báo.
- Còn 9 mục phải kiểm tra trên thiết bị thật, xem [mục 5](#5-kiểm-tra-khi-hàng-về).
- Ba quyết định thiết kế đã được chấp nhận ở mẫu thử, xem [mục 6](#6-quyết-định-thiết-kế).

## 2. Đối chiếu HW-001 đến HW-008

| Mã | Yêu cầu | Thiết kế | Kết quả |
|---|---|---|---|
| HW-001 | pH vào ADC qua đầu phân cực 3 hoặc 4 chân, dải 0–14 | J1 (XH 3 chân) → chia áp 10k/15k → PA1. Phần trở kháng cao nằm trên module pH, cổng J1 chỉ nhận tín hiệu đã khuếch đại | Đạt trên sơ đồ. Dải đo: **Chờ hàng về** |
| HW-002 | TDS Meter V1.0 vào ADC qua đầu phân cực, bù nhiệt, 0–1.000 ppm | J2 (XH 3 chân) → chia áp 10k/15k → PA2. Bù nhiệt lấy từ NTC ở PA3 | Đạt trên sơ đồ. Ngõ ra module: **Chờ hàng về** |
| HW-003 | Nhiệt độ nước qua đầu phân cực, 0–60 °C | J3 (XH 2 chân), NTC 10k với điện trở 10k lên 3,3 V → PA3 | Đạt trên sơ đồ. Sai số: **Chờ hàng về** |
| HW-004 | Mực nước qua đầu phân cực | J4 (XH 4 chân), TRIG từ PB7, ECHO qua chia áp vào PB6 (TIM4_CH1) | Đạt trên sơ đồ. Mức ECHO: **Chờ hàng về** |
| HW-005 | 3 kênh rơ-le cách ly quang, đầu nối phân cực cho bơm, sục khí, máy cho ăn | PB12, PB13, PA8 → PC817 → module rơ-le → J5, J6, J7. PA8 có timer phần cứng TIM1_CH1 | Đạt trên sơ đồ. Nguyên mẫu dùng module rơ-le rời, chưa gắn thẳng lên bo. Mức kích: **Chờ hàng về** |
| HW-006 | Liên kết STM32 ↔ ESP32 bằng UART hoặc SPI | UART chéo TX–RX: PA9 → GPIO18, GPIO17 → PA10, cùng mức 3,3 V, chung GND | Đạt phần dây nối. Khung dữ liệu và CRC thuộc firmware, Sprint 2 |
| HW-007 | Flash trên ESP32 cho cấu hình, OTA kép, bộ đệm | Chọn ESP32-S3 N16R8, flash 16 MB. Không dùng GPIO33–37 vì nối với flash và PSRAM | Đạt phần chọn bo. Phân vùng thuộc firmware, Sprint 2 |
| HW-008 | Camera IP ít nhất 1080p, 15–30 fps | Camera Tapo dùng Wi-Fi và adapter riêng, không nối vào bo nên không có trên sơ đồ | Ngoài sơ đồ. Mã C200 hay C222 và số khung hình: **Chờ hàng về** (OOP-11) |

## 3. Bốn trường hợp lỗi trong Jira

### 3.1 Không chân nào dùng hai lần: đạt

- 10 chân STM32 và 2 chân ESP32 trong `pinout.md` đều khác nhau.
- Cả 12 vị trí khớp với netlist xuất từ KiCad.
- Mỗi dây tín hiệu chỉ chạm một chân STM32. Chỉ hai dây UART chạm thêm một chân ESP32.
- ECHO dùng TIM4, máy cho ăn dùng TIM1, nên không tranh nhau timer.

### 3.2 Không đầu cắm ngoài nào cắm ngược được: đạt theo tài liệu hãng

| Cổng | Cách chống cắm ngược |
|---|---|
| J1–J4 | Vỏ JST XH có gờ định hướng |
| J5, J6 | Vỏ JST VH có khóa |
| J7 | Vỏ XT30 vát góc |
| J10, J11 | Jack tròn, cắm chiều nào cực tính cũng như nhau |

Giới hạn còn lại:

- J1 và J2 cùng loại nên có thể bị cắm lẫn. Khi đó số đo sai nhưng điện áp vào STM32 vẫn dưới 3,3 V. J5 và J6 cũng có thể bị cắm lẫn. Cần dán nhãn dây.
- J7 khác loại với J5 và J6, để máy cho ăn không cắm nhầm sang cổng không có timer tự ngắt.
- Đế cắm hai bo (J20–J23) nằm trong hộp và không tự chống cắm ngược. Phải in dấu chân 1 trên mạch.

### 3.3 Điện áp cảm biến nằm trong dải ADC (0–3,3 V): đạt theo tính toán

| Tín hiệu | Ngõ ra module | Tại chân STM32 |
|---|---|---|
| pH (PA1) | 0–5,0 V | 0–3,00 V |
| pH, trường hợp xấu nhất | 5,25 V, điện trở lệch 1% | 3,18 V |
| TDS (PA2) | 0–2,3 V | 0–1,38 V |
| Nhiệt độ (PA3) | NTC ở 60 °C đến 0 °C | 0,66–2,54 V |
| ECHO (PB6, chân số) | 5,0 V | 3,00 V |

- Chia áp: 15 ÷ (10 + 15) = 0,6.
- Mẫu thử dùng 10 kΩ nối tiếp 5,1 kΩ thay cho 15 kΩ: 15,1 ÷ (10 + 15,1) ≈ 0,602. Trường hợp xấu nhất vẫn là 3,18 V.
- NTC tính với B = 3950 và nguồn 3,3 V: 2.486 Ω ở 60 °C, 33.621 Ω ở 0 °C.
- ECHO không phải tín hiệu ADC. Dòng này kiểm tra để chân STM32 không nhận quá 3,3 V.

### 3.4 Rơ-le cách ly với MCU: đạt trên sơ đồ

- Mạch điều khiển dùng adapter 1 và `GND`. Rơ-le và tải dùng adapter 2 và `GND2`.
- Trên netlist, hai phía chỉ gặp nhau tại ba opto U1, U2, U3. Bỏ ba opto ra thì không còn đường dẫn điện nào giữa hai phía.
- Cả ba opto có LED (chân 1, 2) ở phía MCU, transistor (chân 3, 4) ở phía tải.
- Dòng LED khoảng 6,4 mA, với sụt áp LED 1,2 V.
- Khi lắp, không được nối `GND` với `GND2`.

## 4. Lỗi đã phát hiện và sửa trong lúc rà soát

| Vấn đề | Cách xử lý |
|---|---|
| Cắm nhầm dây pH vào cổng TDS có thể đưa 5 V vào ADC | Thêm chia áp R6/R7 cho TDS |
| Đầu cắm máy cho ăn giống bơm và sục khí | Đổi J7 sang XT30 |
| Jack nguồn chưa có mã | Chọn PJ-102AH |
| Cắm USB khi adapter 1 đang cấp điện có thể đưa điện ngược vào cổng USB | **Mạch chưa chặn được.** Ghi cảnh báo trên sơ đồ và trong `pinout.md`: rút adapter 1 trước khi cắm USB |
| Diode nguồn SS34 là loại dán, khó hàn trên bo đục lỗ | Đổi sang 1N5822 chân cắm |

## 5. Kiểm tra khi hàng về

- [ ] **Hai bo:** chữ in trên từng chân khớp với J20–J23.
- [ ] **pH:** đo ngõ PO khi cấp 5 V, không quá 5,25 V.
- [ ] **TDS:** đo ngõ ra, nằm trong 0–2,3 V. Xem thứ tự ba chân.
- [ ] **NTC:** khoảng 10 kΩ ở 25 °C.
- [ ] **Mực nước:** bo đang ở chế độ Trig/Echo, nhận được TRIG 3,3 V, ECHO tại PB6 từ 2,31 V đến 3,3 V.
- [ ] **Rơ-le:** đúng bản 5 V, kích mức thấp, tắt khi IN để hở, đóng được khi PC817 kéo IN xuống. **Thử trước khi nối tải.**
- [ ] **Nguồn:** hai adapter có cực dương ở lõi giữa, vừa jack. Đo dòng khởi động của ba tải, tổng không quá 3 A.
- [ ] **Đầu cắm:** thử cắm ngược từng cổng ngoài, và thử cắm J7 sang J5, J6. Tất cả phải không cắm được.
- [ ] **Cách ly:** khi chưa cấp điện, đo giữa `GND` và `GND2` phải không thông mạch.

Nếu một mục không đạt, sửa sơ đồ và bảng chân trước khi làm PCB ở Sprint 2.

## 6. Quyết định thiết kế

Ngày 20/12/2026, người phụ trách phần cứng đã chấp nhận ba điểm dưới đây. Nhóm xác nhận khi review PR.

1. **Dải đo TDS:** HW-002 trong SRS đổi từ 0–2.000 ppm xuống 0–1.000 ppm cho nguyên mẫu, theo TDS Meter V1.0.
2. **Rơ-le:** dùng module rời thay vì gắn trên bo, thêm PC817 phía trước module để bảo đảm cách ly.
3. **Rủi ro USB** ở mục 4: tạm chấp nhận ở mẫu thử, với quy tắc rút adapter 1 rồi mới cắm USB. Mạch chặn sẽ xem xét khi làm PCB.

## 7. Cách kiểm tra lại

```bash
kicad-cli sch erc --severity-all --exit-code-violations hardware/kicad/aquacare/aquacare.kicad_sch
kicad-cli sch export pdf --no-background-color --exclude-pdf-property-popups \
  -o hardware/aquacare-schematic.pdf hardware/kicad/aquacare/aquacare.kicad_sch
kicad-cli sch export netlist -o /tmp/aquacare.net hardware/kicad/aquacare/aquacare.kicad_sch
```

Kết quả trên dùng KiCad 10.0.8. ERC chỉ kiểm tra cách nối trên sơ đồ, không chứng minh mạch chạy đúng trên thiết bị thật.
