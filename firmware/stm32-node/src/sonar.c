#include "sonar.h"

#include <stdbool.h>

#include "board.h"

#define TRIG_US 20

static TIM_HandleTypeDef htim;
static bool stuck_before_trigger;

void sonar_init(void) {
  __HAL_RCC_GPIOB_CLK_ENABLE();
  __HAL_RCC_TIM4_CLK_ENABLE();

  HAL_GPIO_WritePin(TRIG_PORT, TRIG_PIN, GPIO_PIN_RESET);
  GPIO_InitTypeDef trig = {.Pin = TRIG_PIN, .Mode = GPIO_MODE_OUTPUT_PP, .Pull = GPIO_NOPULL, .Speed = GPIO_SPEED_FREQ_LOW};
  HAL_GPIO_Init(TRIG_PORT, &trig);
  // Rút cảm biến thì điện trở chia áp kéo ECHO về 0.
  GPIO_InitTypeDef echo = {.Pin = ECHO_PIN, .Mode = GPIO_MODE_AF_PP, .Pull = GPIO_NOPULL, .Alternate = GPIO_AF2_TIM4};
  HAL_GPIO_Init(ECHO_PORT, &echo);

  // APB1 = HCLK / 2 nên clock của TIM4 bằng HCLK. Đếm 1 µs, tràn sau 65,5 ms > SONAR_PERIOD_MS.
  htim.Instance = TIM4;
  htim.Init.Prescaler = HAL_RCC_GetPCLK1Freq() * 2U / 1000000U - 1U;
  htim.Init.CounterMode = TIM_COUNTERMODE_UP;
  htim.Init.Period = 0xFFFF;
  htim.Init.ClockDivision = TIM_CLOCKDIVISION_DIV1;
  htim.Init.AutoReloadPreload = TIM_AUTORELOAD_PRELOAD_DISABLE;
  if (HAL_TIM_IC_Init(&htim) != HAL_OK) board_panic("TIM4 init");

  // Cùng chân PB6: kênh 1 chốt sườn lên, kênh 2 chốt sườn xuống.
  TIM_IC_InitTypeDef ic = {.ICPolarity = TIM_ICPOLARITY_RISING, .ICSelection = TIM_ICSELECTION_DIRECTTI, .ICPrescaler = TIM_ICPSC_DIV1, .ICFilter = 8};
  if (HAL_TIM_IC_ConfigChannel(&htim, &ic, TIM_CHANNEL_1) != HAL_OK) board_panic("TIM4 CH1");
  ic.ICPolarity = TIM_ICPOLARITY_FALLING;
  ic.ICSelection = TIM_ICSELECTION_INDIRECTTI;
  if (HAL_TIM_IC_ConfigChannel(&htim, &ic, TIM_CHANNEL_2) != HAL_OK) board_panic("TIM4 CH2");
  HAL_TIM_IC_Start(&htim, TIM_CHANNEL_1);
  HAL_TIM_IC_Start(&htim, TIM_CHANNEL_2);
}

void sonar_trigger(void) {
  stuck_before_trigger = HAL_GPIO_ReadPin(ECHO_PORT, ECHO_PIN) == GPIO_PIN_SET;
  TIM4->SR = 0;  // xóa cờ bắt sườn của lần trước

  HAL_GPIO_WritePin(TRIG_PORT, TRIG_PIN, GPIO_PIN_SET);
  const uint16_t start = (uint16_t)TIM4->CNT;
  while ((uint16_t)(TIM4->CNT - start) < TRIG_US) {
  }
  HAL_GPIO_WritePin(TRIG_PORT, TRIG_PIN, GPIO_PIN_RESET);
}

aq_ping_t sonar_read(void) {
  aq_ping_t p = {AQ_PING_NO_ECHO, 0};
  const uint32_t sr = TIM4->SR;
  const uint16_t rise = (uint16_t)TIM4->CCR1;
  const uint16_t fall = (uint16_t)TIM4->CCR2;

  if (stuck_before_trigger) {
    p.status = AQ_PING_STUCK_HIGH;
  } else if (!(sr & TIM_SR_CC1IF)) {
    p.status = AQ_PING_NO_ECHO;
  } else if (!(sr & TIM_SR_CC2IF)) {
    p.status = AQ_PING_STUCK_HIGH;
  } else if (sr & (TIM_SR_CC1OF | TIM_SR_CC2OF)) {
    p.status = AQ_PING_GLITCH;  // nhiều hơn một xung
  } else {
    p.status = AQ_PING_OK;
    p.echo_us = (uint16_t)(fall - rise);
  }
  return p;
}
