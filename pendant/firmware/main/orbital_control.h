#pragma once

#include <stdint.h>

/* Shared control and display handling for the ESP32 radio and the phone emulator. */
void orbital_control_handle(const uint8_t *data, uint16_t len);
void orbital_display_handle(const uint8_t *data, uint16_t len);
