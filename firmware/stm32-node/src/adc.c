#include "adc.h"

#include "aq_filter.h"
#include "board.h"

#define ADC_FULL_SCALE 4095.0f

// Giá trị VREFINT hãng đo khi xuất xưởng ở 3,3 V, 30 °C (datasheet STM32F411, mục VREFINT).
#define VREFIN_CAL_ADDR ((const volatile uint16_t *)0x1FFF7A2AU)
#define VREFIN_CAL_VDDA 3.3f
#define VREFIN_TYPICAL 1501.0f  // 1,21 V

enum { IN_PH, IN_TDS, IN_TEMP, IN_VREF, IN_COUNT };
static const uint32_t CHANNELS[IN_COUNT] = {ADC_CH_PH, ADC_CH_TDS, ADC_CH_TEMP, ADC_CHANNEL_VREFINT};

static ADC_HandleTypeDef hadc;
static uint16_t samples[IN_COUNT][ADC_BURST_SAMPLES];

void adc_init(void) {
  __HAL_RCC_GPIOA_CLK_ENABLE();
  __HAL_RCC_ADC1_CLK_ENABLE();
  GPIO_InitTypeDef gpio = {.Pin = ADC_PINS, .Mode = GPIO_MODE_ANALOG, .Pull = GPIO_NOPULL};
  HAL_GPIO_Init(ADC_PORT, &gpio);

  hadc.Instance = ADC1;
  hadc.Init.ClockPrescaler = ADC_CLOCK_SYNC_PCLK_DIV4;  // 96 / 4 = 24 MHz
  hadc.Init.Resolution = ADC_RESOLUTION_12B;
  hadc.Init.DataAlign = ADC_DATAALIGN_RIGHT;
  hadc.Init.ScanConvMode = DISABLE;
  hadc.Init.ContinuousConvMode = DISABLE;
  hadc.Init.DiscontinuousConvMode = DISABLE;
  hadc.Init.ExternalTrigConvEdge = ADC_EXTERNALTRIGCONVEDGE_NONE;
  hadc.Init.ExternalTrigConv = ADC_SOFTWARE_START;
  hadc.Init.NbrOfConversion = 1;
  hadc.Init.DMAContinuousRequests = DISABLE;
  hadc.Init.EOCSelection = ADC_EOC_SINGLE_CONV;
  if (HAL_ADC_Init(&hadc) != HAL_OK) board_panic("ADC init");
}

static uint16_t convert(uint32_t channel) {
  // 480 chu kỳ = 20 µs, đủ cho VREFINT (tối thiểu 10 µs).
  ADC_ChannelConfTypeDef cfg = {.Channel = channel, .Rank = 1, .SamplingTime = ADC_SAMPLETIME_480CYCLES};
  if (HAL_ADC_ConfigChannel(&hadc, &cfg) != HAL_OK || HAL_ADC_Start(&hadc) != HAL_OK ||
      HAL_ADC_PollForConversion(&hadc, 2) != HAL_OK) {
    board_panic("ADC convert");
  }
  return (uint16_t)HAL_ADC_GetValue(&hadc);
}

void adc_sample(unsigned index) {
  for (int i = 0; i < IN_COUNT; ++i) samples[i][index] = convert(CHANNELS[i]);
}

static aq_analog_t to_module_volts(aq_burst_t b, float vdda) {
  const float k = vdda / ADC_FULL_SCALE * DIVIDER_GAIN;
  aq_analog_t a = {b.mean * k, b.spread * k};
  return a;
}

void adc_finish(adc_result_t *out) {
  aq_burst_t b[IN_COUNT];
  for (int i = 0; i < IN_COUNT; ++i) aq_burst_reduce(samples[i], ADC_BURST_SAMPLES, &b[i]);

  float cal = (float)*VREFIN_CAL_ADDR;
  if (cal < 1400.0f || cal > 1600.0f) cal = VREFIN_TYPICAL;
  out->vdda = b[IN_VREF].mean > 0.0f ? VREFIN_CAL_VDDA * cal / b[IN_VREF].mean : VREFIN_CAL_VDDA;

  out->ph = to_module_volts(b[IN_PH], out->vdda);
  out->tds = to_module_volts(b[IN_TDS], out->vdda);
  out->temp_ratio = b[IN_TEMP].mean / ADC_FULL_SCALE;
  out->temp_spread = b[IN_TEMP].spread / ADC_FULL_SCALE;
}
