#pragma once

#include <stdint.h>

#define WISP_FRAME_W 168
#define WISP_FRAME_H 168

extern const uint32_t wisp_palette[8];
extern const uint8_t wisp_idle[WISP_FRAME_W * WISP_FRAME_H];
extern const uint8_t wisp_blink[WISP_FRAME_W * WISP_FRAME_H];
extern const uint8_t wisp_idle_bob[WISP_FRAME_W * WISP_FRAME_H];
extern const uint8_t wisp_listen[WISP_FRAME_W * WISP_FRAME_H];
extern const uint8_t wisp_think[WISP_FRAME_W * WISP_FRAME_H];
extern const uint8_t wisp_talk0[WISP_FRAME_W * WISP_FRAME_H];
extern const uint8_t wisp_talk1[WISP_FRAME_W * WISP_FRAME_H];
extern const uint8_t wisp_talk2[WISP_FRAME_W * WISP_FRAME_H];
