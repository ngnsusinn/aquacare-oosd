// Chân và hằng số phần cứng, theo hardware/pinout.md (bản 0.4).
#pragma once

#include "stm32f4xx_hal.h"

#define FW_VERSION "stm32-0.1.0"

// PA1 PH_ADC (ADC1_IN1), PA2 TDS_ADC (ADC1_IN2), PA3 TEMP_ADC (ADC1_IN3)
#define ADC_PORT GPIOA
#define ADC_PINS (GPIO_PIN_1 | GPIO_PIN_2 | GPIO_PIN_3)
#define ADC_CH_PH ADC_CHANNEL_1
#define ADC_CH_TDS ADC_CHANNEL_2
#define ADC_CH_TEMP ADC_CHANNEL_3

// PB6 ECHO (TIM4_CH1, input capture), PB7 TRIG
#define ECHO_PORT GPIOB
#define ECHO_PIN GPIO_PIN_6
#define TRIG_PORT GPIOB
#define TRIG_PIN GPIO_PIN_7

// PA9 UART_STM_TX, PA10 UART_STM_RX (USART1)
#define UART_PORT GPIOA
#define UART_PINS (GPIO_PIN_9 | GPIO_PIN_10)
#define UART_BAUD 115200U

// PUMP_RLY (PB12), AIR_RLY (PB13), FEEDER_RLY (PA8): bản này không dùng. Ba chân giữ trạng thái
// thả nổi sau reset nên opto ngắt và rơ-le tắt.

// Chia áp pH và TDS: 10 kΩ phía trên, phía dưới chọn trong platformio.ini theo mẫu thử hay PCB.
#define DIVIDER_HIGH_OHM 10000.0f
#ifndef AQ_DIVIDER_LOW_OHM
#error "Thiếu AQ_DIVIDER_LOW_OHM, build bằng platformio.ini của dự án"
#endif
#define DIVIDER_GAIN ((DIVIDER_HIGH_OHM + AQ_DIVIDER_LOW_OHM) / AQ_DIVIDER_LOW_OHM)

// Dừng lại chờ watchdog khởi động lại bo. Dùng khi ngoại vi trong chip không chạy.
void board_panic(const char *what);
