#pragma once

#include <stdint.h>

void orbital_ui_start(void);
void orbital_ui_set_status(const char *status, const char *caption);
void orbital_ui_show_approval(uint16_t card_id, const char *prompt);
void orbital_ui_clear_card(void);
void orbital_ui_set_bench(const char *text);
int orbital_ui_approval_visible(void);
