#pragma once

#include <stdint.h>

void orbital_ui_start(void);
void orbital_ui_set_status(const char *status, const char *caption);
void orbital_ui_show_approval(uint16_t card_id, const char *prompt);
void orbital_ui_clear_card(void);
void orbital_ui_set_bench(const char *text);
int orbital_ui_approval_visible(void);
void orbital_ui_on_gesture(uint8_t code);
void orbital_ui_set_time(uint32_t unix_seconds, int16_t tz_offset_min);
void orbital_ui_set_user_caption(const char *text);
void orbital_ui_set_reply_caption(const char *text);
void orbital_ui_set_sprite(uint8_t state, uint8_t level);
void orbital_ui_show_notification(uint16_t id, const char *text);
void orbital_ui_dismiss_notification(uint16_t id);
void orbital_ui_set_media(uint8_t flags, uint8_t volume, uint16_t position_s, uint16_t duration_s, const char *text);
void orbital_ui_set_weather(int16_t temp_c, const char *condition);
void orbital_ui_set_battery(uint8_t percent, uint8_t flags);
void orbital_ui_note_audio(void);
int orbital_ui_dropped_frames(void);
