/* Desktop LVGL renderer for the Orbital pendant screens. Not firmware. */
#include "lvgl.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define W 466
#define H 466

static uint16_t fb[W * H];

static void flush_cb(lv_display_t *disp, const lv_area_t *area, uint8_t *px_map)
{
    uint16_t *src = (uint16_t *)px_map;
    for (int y = area->y1; y <= area->y2; y++) {
        for (int x = area->x1; x <= area->x2; x++) {
            if (x >= 0 && x < W && y >= 0 && y < H) {
                fb[y * W + x] = *src;
            }
            src++;
        }
    }
    lv_display_flush_ready(disp);
}

static void save_ppm(const char *path)
{
    FILE *f = fopen(path, "wb");
    fprintf(f, "P6\n%d %d\n255\n", W, H);
    for (int i = 0; i < W * H; i++) {
        uint16_t c = fb[i];
        uint8_t rgb[3] = {
            (uint8_t)(((c >> 11) & 0x1F) * 255 / 31),
            (uint8_t)(((c >> 5) & 0x3F) * 255 / 63),
            (uint8_t)((c & 0x1F) * 255 / 31),
        };
        fwrite(rgb, 1, 3, f);
    }
    fclose(f);
}

static lv_obj_t *label(lv_obj_t *parent, const char *text, uint32_t color)
{
    lv_obj_t *obj = lv_label_create(parent);
    lv_label_set_text(obj, text);
    lv_obj_set_style_text_color(obj, lv_color_hex(color), 0);
    lv_obj_set_style_text_font(obj, &lv_font_montserrat_16, 0);
    return obj;
}

static void paint(const char *name, const char *title, const char *body, uint32_t accent)
{
    lv_obj_t *scr = lv_screen_active();
    lv_obj_clean(scr);
    lv_obj_set_style_bg_color(scr, lv_color_hex(0x071018), 0);
    lv_obj_t *ring = lv_obj_create(scr);
    lv_obj_set_size(ring, 430, 430);
    lv_obj_center(ring);
    lv_obj_set_style_radius(ring, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_bg_color(ring, lv_color_hex(0x0C1C28), 0);
    lv_obj_set_style_border_color(ring, lv_color_hex(accent), 0);
    lv_obj_set_style_border_width(ring, 3, 0);
    lv_obj_t *t = label(scr, title, accent);
    lv_obj_set_style_text_font(t, &lv_font_montserrat_24, 0);
    lv_obj_align(t, LV_ALIGN_TOP_MID, 0, 48);
    lv_obj_t *b = label(scr, body, 0xE4FCFF);
    lv_label_set_long_mode(b, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(b, 300);
    lv_obj_set_style_text_align(b, LV_TEXT_ALIGN_CENTER, 0);
    lv_obj_align(b, LV_ALIGN_CENTER, 0, 10);
    lv_timer_handler();
    lv_refr_now(NULL);
    save_ppm(name);
}

int main(void)
{
    lv_init();
    lv_display_t *disp = lv_display_create(W, H);
    static uint8_t buf[W * 40 * 2];
    lv_display_set_buffers(disp, buf, NULL, sizeof(buf), LV_DISPLAY_RENDER_MODE_PARTIAL);
    lv_display_set_flush_cb(disp, flush_cb);
    paint("home.ppm", "12:40", "Faraday\nBAT 87   BLE   1", 0x83E8FF);
    paint("captions.ppm", "Captions", "You  what time is it\nFaraday  It is noon.", 0xFFD18A);
    paint("notifications.ppm", "Notifications", "Messages\nMeet at the door", 0xFFB0AD);
    paint("music.ppm", "Music", "Night Drive\nOrbital Radio\nPrev   Play   Next", 0xC4A6FF);
    paint("apps.ppm", "Apps", "Timer   Stopwatch\nWeather   Flashlight\nFind phone   Settings", 0xFFD18A);
    paint("approval.ppm", "Approve?", "Approve send_message?\nDecline          Approve", 0x83E8FF);
    return 0;
}
