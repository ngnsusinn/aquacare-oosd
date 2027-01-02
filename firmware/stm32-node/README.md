# AquaCare STM32 Firmware (`firmware/stm32-node`)

Firmware cho STM32F411CEU6 (WeAct Black Pill V3.0): đọc pH, TDS, nhiệt độ và mực nước mỗi giây, lọc nhiễu, hiệu chuẩn, báo lỗi đầu dò. Yêu cầu: `FR-MON-001`, `HW-001` đến `HW-004`, chân theo [`hardware/pinout.md`](../../hardware/pinout.md).

**Trạng thái:** đã build và chạy trong trình giả lập, **chưa chạy trên bo thật**. Số đo thật ghi vào [`hardware/sensor-accuracy.md`](../../hardware/sensor-accuracy.md).

Chưa làm ở bản này: khung UART có CRC với ESP32 (OOP-39), rơ-le, mặt nạ kênh. Ba chân rơ-le được để thả nổi nên rơ-le tắt.

## 1. Cấu trúc

| Thư mục | Nội dung |
|---|---|
| `lib/aq_core/` | Lọc nhiễu, đổi đơn vị, mã lỗi, hiệu chuẩn, lưu Flash. C thuần, không gọi phần cứng, nên unit test biên dịch được bằng `gcc` trên máy tính |
| `src/` | ADC, siêu âm, Flash, UART, lệnh và vòng đo |
| `include/board.h` | Chân và tỉ lệ chia áp |

## 2. Build và nạp

```bash
pip install platformio
cd firmware/stm32-node
pio run                 # mẫu thử: chia áp 10 kΩ / 15,1 kΩ
pio run -e blackpill_pcb   # PCB: chia áp 10 kΩ / 15 kΩ
```

**Rút adapter 1 và tháo bo khỏi đế trước khi cắm USB**, theo [mục 3 của bảng chân](../../hardware/pinout.md#3-nguồn).

- **USB-C (DFU):** giữ `BOOT0`, bấm rồi thả `NRST`, thả `BOOT0`, sau đó chạy
  `dfu-util -a 0 -s 0x08000000:leave -D .pio/build/blackpill/firmware.bin`
- **ST-Link:** nối `SWDIO`, `SWCLK`, `GND` rồi chạy `pio run -t upload`

Nạp lại theo hai cách trên không mất hệ số hiệu chuẩn. Chỉ lệnh xóa toàn bộ chip (*full chip erase*) mới làm mất.

## 3. Nhật ký và lệnh

USART1, 115200 8N1. Cần mạch USB–UART mức **3,3 V**: RX nối `PA9`, TX nối `PA10`, GND chung, **không nối chân nguồn**. Tháo ESP32 khỏi đế khi dùng `PA10` để gõ lệnh, vì hai bên cùng phát vào một dây.

```text
DATA seq=25 t_ms=24002 PH=6.86 TDS=500 TEMP=28.0 LEVEL=57.1 | ph_v=2.5451 tds_v=1.2002 temp_adc_v=1.5416 dist_mm=400 vdda=3.300 tcomp=1
DATA seq=31 t_ms=30002 PH=PROBE_OPEN TDS=505 TEMP=28.0 LEVEL=57.1 | ...
```

- Trước dấu `|` là kết quả: số đo (pH, ppm, °C, %) **hoặc** mã lỗi, không bao giờ có cả hai.
- Sau dấu `|` là tín hiệu thô để dò lỗi: điện áp ngõ ra module pH và TDS, điện áp tại `PA3`, khoảng cách siêu âm, nguồn 3,3 V thực tế. `tcomp=0` là đang bù bằng 25 °C vì kênh nhiệt độ lỗi.
- `seq` tăng đều từng đơn vị, dùng để kiểm tra mất mẫu. Ngay sau lệnh ghi Flash có thể trễ vài giây.

| Lệnh | Tác dụng |
|---|---|
| `show` | In hệ số đang dùng |
| `cal ph <pH>` | Lấy một điểm hiệu chuẩn pH |
| `cal tds <ppm>` | Hiệu chuẩn hệ số K của TDS |
| `set tank <mm đáy> <mm đầy>` | Khoảng cách từ cảm biến tới đáy bể và tới vạch đầy |

## 4. Hiệu chuẩn

Làm một lần trước khi đo. Chưa hiệu chuẩn thì pH và mực nước báo `NOT_CALIBRATED`.

1. **pH:** nhúng đầu dò pH và NTC vào dung dịch thứ nhất, chờ ít nhất 15 giây, gõ `cal ph 6.86`. Rửa đầu dò, nhúng dung dịch thứ hai, chờ rồi gõ `cal ph 4.00`. Nhập đúng trị số trên nhãn ở nhiệt độ lúc đo. Hai dung dịch phải cách nhau ít nhất 2 pH.
2. **TDS:** nhúng đầu dò TDS và NTC vào dung dịch chuẩn (50–1.000 ppm), chờ rồi gõ `cal tds 500`.
3. **Mực nước:** đo bằng thước rồi gõ `set tank 600 250`. Cảm biến phải cách vạch đầy **ít nhất 20 cm** vì có vùng mù.

Firmware từ chối khi tín hiệu chưa ổn định, kênh nhiệt độ đang lỗi hoặc độ nhạy đầu dò bất thường, và giữ hệ số cũ. Hệ số nằm ở sector 6–7 của Flash, có CRC. Mất điện giữa lúc ghi thì dùng lại bản trước đó.

## 5. Cách đo

| Kênh | Cách tính |
|---|---|
| Chung | 40 mẫu ADC trong 40 ms (hai chu kỳ 50 Hz), bỏ 25% cao nhất và 25% thấp nhất, lấy trung bình, rồi làm mượt giữa các chu kỳ. Sau khi đổi môi trường nước, chờ khoảng 15 giây số mới ổn định |
| pH | Đường thẳng qua hai điểm chuẩn, độ dốc bù nhiệt độ theo Nernst |
| TDS | Công thức của hãng cho TDS Meter V1.0, bù 2%/°C, nhân hệ số K |
| Nhiệt độ | NTC 10 kΩ B3950, đo theo tỉ lệ nên không phụ thuộc nguồn 3,3 V |
| Mực nước | Trung vị 5 lần phát, tốc độ âm thanh ở 25 °C, đổi ra % theo `set tank` |

## 6. Mã lỗi

Có lỗi thì báo ngay trong chu kỳ đó. Hết lỗi phải qua 3 chu kỳ tốt liên tiếp mới trả số lại, để dây chập chờn không lọt ra số ngẫu nhiên.

| Mã | pH | TDS | Nhiệt độ | Mực nước |
|---|---|---|---|---|
| `PROBE_OPEN` | dưới 0,20 V | dưới 0,015 V | hở mạch NTC | không có ECHO |
| `PROBE_SHORT` | trên 4,60 V | trên 2,60 V | chập NTC | ECHO luôn ở mức cao |
| `SIGNAL_UNSTABLE` | dao động trên 0,20 V | dao động trên 0,20 V | dao động trên 3% | các lần phát lệch nhau trên 3 cm |
| `OUT_OF_RANGE` | ngoài 0–14 | trên 1.000 ppm | ngoài 0–60 °C | ngoài 20–450 cm, hoặc thấp hơn đáy bể quá 5% |
| `NOT_CALIBRATED` | chưa `cal ph` | | | chưa `set tank` |

Điện áp của pH và TDS tính tại ngõ ra module. Các ngưỡng đặt theo tài liệu linh kiện, cần xem lại sau khi đo trên mạch thật. Danh sách mã này là đề xuất của firmware, hợp đồng API chưa quy định (V-35).

**Giới hạn của mạch hiện tại:**

- Rút cáp tín hiệu pH (`J1`) thì phát hiện được. Rút riêng **điện cực khỏi đầu BNC** thì không chắc: ngõ vào module thả nổi và có thể ra một điện áp giống nước trung tính.
- Với pH và TDS, hở dây và chập xuống GND đều cho 0 V nên cùng báo `PROBE_OPEN`.
- Đầu dò TDS để ngoài không khí hoặc nhúng nước cất (dưới khoảng 6 ppm) cũng báo `PROBE_OPEN`.
- Nước cao hơn vạch đầy thì giữ ở 100%.
