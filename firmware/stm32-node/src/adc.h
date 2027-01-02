// Đọc pH, TDS, NTC qua ADC1, dùng VREFINT để tính nguồn 3,3 V thực tế.
#pragma once

#include "aq_channels.h"

// 40 mẫu cách nhau 1 ms là đúng hai chu kỳ 50 Hz, nên nhiễu điện lưới tự triệt tiêu khi lấy trung bình.
#define ADC_BURST_SAMPLES 40

typedef struct {
  aq_analog_t ph;     // V tại ngõ ra module
  aq_analog_t tds;    // V tại ngõ ra module
  float temp_ratio;   // ADC / toàn thang
  float temp_spread;  // cùng đơn vị với temp_ratio
  float vdda;         // V
} adc_result_t;

void adc_init(void);
// Lấy một mẫu của cả bốn kênh. `index` từ 0 đến ADC_BURST_SAMPLES - 1.
void adc_sample(unsigned index);
void adc_finish(adc_result_t *out);
