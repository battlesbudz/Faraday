#pragma once

#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

void orbital_gatt_start(void);
bool orbital_gatt_connected(void);
void orbital_notify_mic(const uint8_t *packet, size_t len);
void orbital_notify_event(uint8_t kind, uint8_t code, uint16_t extra);
void orbital_notify_control(const uint8_t *frame, size_t len);
void orbital_set_battery_bytes(const uint8_t bytes[4]);
void orbital_set_bench_bytes(const uint8_t bytes[16]);

extern volatile bool orbital_mic_enabled;
extern volatile bool orbital_speaker_enabled;
extern volatile bool orbital_bench_enabled;
extern volatile uint32_t orbital_bench_duration_ms;
