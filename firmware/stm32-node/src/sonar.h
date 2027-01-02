// Cảm biến siêu âm: phát TRIG, đo độ dài xung ECHO bằng input capture của TIM4.
#pragma once

#include "aq_channels.h"

// Khoảng cách giữa hai lần phát, đủ dài để tiếng vang lần trước tắt hẳn.
#define SONAR_PERIOD_MS 60

void sonar_init(void);
void sonar_trigger(void);
// Gọi sau sonar_trigger() đúng SONAR_PERIOD_MS.
aq_ping_t sonar_read(void);
