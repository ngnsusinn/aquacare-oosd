// AquaCare STM32: đọc pH, TDS, nhiệt độ, mực nước mỗi giây và ghi ra USART1 (OOP-32).
#include <stdio.h>

#include "adc.h"
#include "app.h"
#include "aq_channels.h"
#include "board.h"
#include "flash_port.h"
#include "sonar.h"
#include "uart.h"

#define CYCLE_MS 1000U

static IWDG_HandleTypeDef hiwdg;
static app_t app;

void SysTick_Handler(void) { HAL_IncTick(); }

void board_panic(const char *what) {
  uart_printf("ERR phan cung: %s, cho khoi dong lai\r\n", what);
  for (;;) {
  }
}

// 96 MHz từ thạch anh 25 MHz. Thạch anh hỏng thì dùng dao động nội 16 MHz (sai số khoảng 1%).
static void clock_init(void) {
  __HAL_RCC_PWR_CLK_ENABLE();
  __HAL_PWR_VOLTAGESCALING_CONFIG(PWR_REGULATOR_VOLTAGE_SCALE1);

  RCC_OscInitTypeDef osc = {.OscillatorType = RCC_OSCILLATORTYPE_HSE, .HSEState = RCC_HSE_ON};
  osc.PLL.PLLState = RCC_PLL_ON;
  osc.PLL.PLLSource = RCC_PLLSOURCE_HSE;
  osc.PLL.PLLM = 25;
  osc.PLL.PLLN = 192;
  osc.PLL.PLLP = RCC_PLLP_DIV2;
  osc.PLL.PLLQ = 4;
  if (HAL_RCC_OscConfig(&osc) != HAL_OK) {
    osc.OscillatorType = RCC_OSCILLATORTYPE_HSI | RCC_OSCILLATORTYPE_HSE;
    osc.HSEState = RCC_HSE_OFF;
    osc.HSIState = RCC_HSI_ON;
    osc.HSICalibrationValue = RCC_HSICALIBRATION_DEFAULT;
    osc.PLL.PLLSource = RCC_PLLSOURCE_HSI;
    osc.PLL.PLLM = 16;
    HAL_RCC_OscConfig(&osc);
  }

  RCC_ClkInitTypeDef clk = {
      .ClockType = RCC_CLOCKTYPE_SYSCLK | RCC_CLOCKTYPE_HCLK | RCC_CLOCKTYPE_PCLK1 | RCC_CLOCKTYPE_PCLK2,
      .SYSCLKSource = RCC_SYSCLKSOURCE_PLLCLK,
      .AHBCLKDivider = RCC_SYSCLK_DIV1,
      .APB1CLKDivider = RCC_HCLK_DIV2,
      .APB2CLKDivider = RCC_HCLK_DIV1,
  };
  HAL_RCC_ClockConfig(&clk, FLASH_LATENCY_3);
}

static const char *reset_reason(void) {
  const uint32_t csr = RCC->CSR;
  __HAL_RCC_CLEAR_RESET_FLAGS();
  if (csr & RCC_CSR_PORRSTF) return "power";
  if (csr & RCC_CSR_IWDGRSTF) return "watchdog";
  if (csr & RCC_CSR_SFTRSTF) return "software";
  return "pin";
}

static void track_stability(aq_stability_t *st, aq_fault_t fault, float volts) {
  if (fault == AQ_OK) {
    aq_stability_push(st, volts);
  } else {
    aq_stability_reset(st);
  }
}

static void print_cycle(uint32_t seq, uint32_t t_ms, const adc_result_t *adc, aq_reading_t distance, bool temp_ok) {
  static const int DECIMALS[AQ_CH_COUNT] = {2, 0, 1, 1};
  char ch[AQ_CH_COUNT][20];
  for (int i = 0; i < AQ_CH_COUNT; ++i) {
    const aq_reading_t r = app.readings[i];
    if (r.fault == AQ_OK) {
      snprintf(ch[i], sizeof(ch[i]), "%.*f", DECIMALS[i], (double)r.value);
    } else {
      snprintf(ch[i], sizeof(ch[i]), "%s", aq_fault_name(r.fault));
    }
  }
  char dist[16] = "-";
  if (distance.fault == AQ_OK) snprintf(dist, sizeof(dist), "%.0f", (double)distance.value);

  // Phần sau dấu | là tín hiệu thô để đo đạc và dò lỗi, không phải số đo.
  uart_printf("DATA seq=%lu t_ms=%lu PH=%s TDS=%s TEMP=%s LEVEL=%s | ph_v=%.4f tds_v=%.4f temp_adc_v=%.4f dist_mm=%s vdda=%.3f tcomp=%d\r\n",
              (unsigned long)seq, (unsigned long)t_ms, ch[AQ_CH_PH], ch[AQ_CH_TDS], ch[AQ_CH_TEMP], ch[AQ_CH_LEVEL],
              (double)adc->ph.volts, (double)adc->tds.volts, (double)(adc->temp_ratio * adc->vdda), dist,
              (double)adc->vdda, temp_ok ? 1 : 0);
}

static void finish_cycle(uint32_t t_ms, const aq_ping_t pings[AQ_PING_COUNT]) {
  static uint32_t seq;
  adc_result_t adc;
  adc_finish(&adc);

  // Nhiệt độ tính trước vì pH và TDS cần để bù.
  app.readings[AQ_CH_TEMP] =
      aq_smoother_update(&app.smoothers[AQ_CH_TEMP], aq_temp_convert(adc.temp_ratio, adc.temp_spread));
  const bool temp_ok = app.readings[AQ_CH_TEMP].fault == AQ_OK;
  const float temp_c = temp_ok ? app.readings[AQ_CH_TEMP].value : AQ_TEMP_FALLBACK_C;

  app.readings[AQ_CH_PH] =
      aq_smoother_update(&app.smoothers[AQ_CH_PH], aq_ph_convert(adc.ph, temp_c, &app.calib));
  app.readings[AQ_CH_TDS] =
      aq_smoother_update(&app.smoothers[AQ_CH_TDS], aq_tds_convert(adc.tds, temp_c, &app.calib));

  const aq_reading_t distance = aq_level_distance(pings);
  app.readings[AQ_CH_LEVEL] =
      aq_smoother_update(&app.smoothers[AQ_CH_LEVEL], aq_level_convert(distance, &app.calib));

  track_stability(&app.ph_volts, aq_ph_signal_fault(adc.ph), adc.ph.volts);
  track_stability(&app.tds_volts, aq_tds_signal_fault(adc.tds), adc.tds.volts);

  print_cycle(++seq, t_ms, &adc, distance, temp_ok);
}

static void poll_cli(void) {
  char line[96];
  if (uart_read_line(line, sizeof(line))) cli_handle(&app, line);
}

static void wait_until(uint32_t tick) {
  while ((int32_t)(HAL_GetTick() - tick) < 0) {
  }
}

int main(void) {
  HAL_Init();
  clock_init();
  uart_init();
  uart_printf("\r\nBOOT fw=%s reset=%s hclk=%lu\r\n", FW_VERSION, reset_reason(), (unsigned long)HAL_RCC_GetHCLKFreq());

  // Khoảng 8 giây (LSI 32 kHz / 256), dài hơn lần xóa Flash lâu nhất.
  hiwdg.Instance = IWDG;
  hiwdg.Init.Prescaler = IWDG_PRESCALER_256;
  hiwdg.Init.Reload = 1000;
  HAL_IWDG_Init(&hiwdg);

  if (!aq_store_load(&app.store, &flash_port, &app.calib)) {
    uart_printf("INFO chua co he so hieu chuan trong Flash\r\n");
  }
  cli_print_calib(&app);

  adc_init();
  sonar_init();

  uint32_t start = HAL_GetTick();
  for (;;) {
    HAL_IWDG_Refresh(&hiwdg);

    for (unsigned i = 0; i < ADC_BURST_SAMPLES; ++i) {
      wait_until(start + i);
      adc_sample(i);
    }

    aq_ping_t pings[AQ_PING_COUNT];
    uint32_t t = HAL_GetTick();
    for (int i = 0; i < AQ_PING_COUNT; ++i) {
      sonar_trigger();
      t += SONAR_PERIOD_MS;
      wait_until(t);
      pings[i] = sonar_read();
    }

    finish_cycle(start, pings);

    start += CYCLE_MS;
    while ((int32_t)(HAL_GetTick() - start) < 0) poll_cli();
    // Lệnh ghi Flash có thể làm trễ quá một chu kỳ, khi đó bắt đầu lại từ bây giờ.
    if (HAL_GetTick() - start > CYCLE_MS) start = HAL_GetTick();
  }
}
