#pragma once

#include <stdint.h>

void orbital_battery_start(void);
void orbital_battery_read(uint8_t *percent, uint8_t *flags, uint16_t *millivolts);
