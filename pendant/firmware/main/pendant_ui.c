#include "pendant_ui.h"
#include "gestures.h"
#include "amoled_display.h"
#include "esp_lv_adapter.h"
#include "lvgl.h"

#include <stdio.h>
#include <string.h>

static lv_obj_t *status_label;
static lv_obj_t *caption_label;
static lv_obj_t *card;
static lv_obj_t *card_label;
static int approval_visible;
static int touch_x, touch_y, touch_down;
static int swipe_x0, swipe_y0;

int orbital_ui_approval_visible(void)
{
    return approval_visible;
}

static void touch_cb(lv_event_t *e)
{
    lv_event_code_t code = lv_event_get_code(e);
    lv_indev_t *indev = lv_indev_active();
    if (!indev) {
        return;
    }
    lv_point_t p;
    lv_indev_get_point(indev, &p);
    if (code == LV_EVENT_PRESSED) {
        touch_down = 1;
        touch_x = p.x;
        touch_y = p.y;
        swipe_x0 = p.x;
        swipe_y0 = p.y;
        orbital_gestures_on_touch(p.x, p.y, 1);
    } else if (code == LV_EVENT_RELEASED && touch_down) {
        orbital_gestures_on_swipe(p.x - swipe_x0, p.y - swipe_y0);
        touch_down = 0;
    }
}

void orbital_ui_start(void)
{
    lv_display_t *display = amoled_display_start();
    if (!display) {
        return;
    }
    if (esp_lv_adapter_lock(-1) != ESP_OK) {
        return;
    }
    lv_obj_t *scr = lv_screen_active();
    lv_obj_set_style_bg_color(scr, lv_color_hex(0x101418), 0);
    lv_obj_add_event_cb(scr, touch_cb, LV_EVENT_ALL, NULL);

    status_label = lv_label_create(scr);
    lv_label_set_text(status_label, "Orbital");
    lv_obj_set_style_text_color(status_label, lv_color_hex(0xE8EEF4), 0);
    lv_obj_align(status_label, LV_ALIGN_TOP_MID, 0, 48);

    caption_label = lv_label_create(scr);
    lv_label_set_long_mode(caption_label, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(caption_label, 320);
    lv_label_set_text(caption_label, "Waiting for phone");
    lv_obj_set_style_text_color(caption_label, lv_color_hex(0xB8C4D0), 0);
    lv_obj_align(caption_label, LV_ALIGN_CENTER, 0, 0);

    card = lv_obj_create(scr);
    lv_obj_set_size(card, 340, 180);
    lv_obj_align(card, LV_ALIGN_CENTER, 0, 20);
    lv_obj_add_flag(card, LV_OBJ_FLAG_HIDDEN);
    card_label = lv_label_create(card);
    lv_label_set_long_mode(card_label, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(card_label, 300);
    lv_label_set_text(card_label, "");
    lv_obj_t *hint = lv_label_create(card);
    lv_label_set_text(hint, "Left decline    Right approve");
    lv_obj_align(hint, LV_ALIGN_BOTTOM_MID, 0, -8);

    esp_lv_adapter_unlock();
}

static void lock_set(lv_obj_t *label, const char *text)
{
    if (!label || !text) {
        return;
    }
    if (esp_lv_adapter_lock(50) == ESP_OK) {
        lv_label_set_text(label, text);
        esp_lv_adapter_unlock();
    }
}

void orbital_ui_set_status(const char *status, const char *caption)
{
    if (status) {
        lock_set(status_label, status);
    }
    if (caption) {
        lock_set(caption_label, caption);
    }
}

void orbital_ui_show_approval(uint16_t card_id, const char *prompt)
{
    (void)card_id;
    approval_visible = 1;
    if (esp_lv_adapter_lock(50) == ESP_OK) {
        lv_label_set_text(card_label, prompt ? prompt : "Approve?");
        lv_obj_clear_flag(card, LV_OBJ_FLAG_HIDDEN);
        esp_lv_adapter_unlock();
    }
}

void orbital_ui_clear_card(void)
{
    approval_visible = 0;
    if (card && esp_lv_adapter_lock(50) == ESP_OK) {
        lv_obj_add_flag(card, LV_OBJ_FLAG_HIDDEN);
        esp_lv_adapter_unlock();
    }
}

void orbital_ui_set_bench(const char *text)
{
    lock_set(caption_label, text);
}
