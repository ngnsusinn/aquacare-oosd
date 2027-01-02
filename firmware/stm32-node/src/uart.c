#include "uart.h"

#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>

#include "board.h"

#define RX_SIZE 256  // lũy thừa của 2

static UART_HandleTypeDef huart;
static volatile uint8_t rx[RX_SIZE];
static volatile uint16_t rx_head;
static uint16_t rx_tail;

void uart_init(void) {
  __HAL_RCC_GPIOA_CLK_ENABLE();
  __HAL_RCC_USART1_CLK_ENABLE();
  // Kéo lên để chân RX không trôi khi chưa nối ESP32.
  GPIO_InitTypeDef gpio = {.Pin = UART_PINS, .Mode = GPIO_MODE_AF_PP, .Pull = GPIO_PULLUP, .Speed = GPIO_SPEED_FREQ_MEDIUM, .Alternate = GPIO_AF7_USART1};
  HAL_GPIO_Init(UART_PORT, &gpio);

  huart.Instance = USART1;
  huart.Init.BaudRate = UART_BAUD;
  huart.Init.WordLength = UART_WORDLENGTH_8B;
  huart.Init.StopBits = UART_STOPBITS_1;
  huart.Init.Parity = UART_PARITY_NONE;
  huart.Init.Mode = UART_MODE_TX_RX;
  huart.Init.HwFlowCtl = UART_HWCONTROL_NONE;
  huart.Init.OverSampling = UART_OVERSAMPLING_16;
  HAL_UART_Init(&huart);

  HAL_NVIC_SetPriority(USART1_IRQn, 5, 0);
  HAL_NVIC_EnableIRQ(USART1_IRQn);
  __HAL_UART_ENABLE_IT(&huart, UART_IT_RXNE);
}

void USART1_IRQHandler(void) {
  const uint32_t sr = USART1->SR;
  if (sr & (USART_SR_RXNE | USART_SR_ORE | USART_SR_NE | USART_SR_FE)) {
    const uint8_t c = (uint8_t)USART1->DR;  // đọc SR rồi DR cũng xóa các cờ lỗi
    const uint16_t next = (uint16_t)((rx_head + 1U) & (RX_SIZE - 1U));
    if ((sr & USART_SR_RXNE) && !(sr & (USART_SR_NE | USART_SR_FE)) && next != rx_tail) {
      rx[rx_head] = c;
      rx_head = next;
    }
  }
}

void uart_printf(const char *fmt, ...) {
  char buf[256];
  va_list ap;
  va_start(ap, fmt);
  int n = vsnprintf(buf, sizeof(buf), fmt, ap);
  va_end(ap);
  if (n <= 0) return;
  if (n >= (int)sizeof(buf)) n = sizeof(buf) - 1;
  HAL_UART_Transmit(&huart, (uint8_t *)buf, (uint16_t)n, 100);
}

bool uart_read_line(char *buf, size_t size) {
  static char line[96];
  static size_t len;
  static bool overflow;
  while (rx_tail != rx_head) {
    const char c = (char)rx[rx_tail];
    rx_tail = (uint16_t)((rx_tail + 1U) & (RX_SIZE - 1U));
    if (c == '\r' || c == '\n') {
      const bool ok = len > 0 && !overflow && len < size;
      if (ok) {
        for (size_t i = 0; i < len; ++i) buf[i] = line[i];
        buf[len] = '\0';
      }
      len = 0;
      overflow = false;
      if (ok) return true;
    } else if (len < sizeof(line) - 1) {
      line[len++] = c;
    } else {
      overflow = true;
    }
  }
  return false;
}
