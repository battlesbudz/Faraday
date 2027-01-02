#pragma once

#include <stddef.h>
#include <stdint.h>
#include "esp_err.h"

esp_err_t orbital_opus_init(void);
int orbital_opus_encode(const int16_t *pcm, uint8_t *out, size_t out_max);
int orbital_opus_decode(const uint8_t *opus, size_t opus_len, int16_t *pcm, int max_samples);
