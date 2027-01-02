#include "lvgl.h"
#include "pendant_ui.h"

#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <time.h>

#define W 466
#define H 466

static uint16_t fb[W * H];
static lv_display_t *disp;

static void flush_cb(lv_display_t *d, const lv_area_t *area, uint8_t *px_map)
{
    uint16_t *src = (uint16_t *)px_map;
    for (int y = area->y1; y <= area->y2; y++) {
        for (int x = area->x1; x <= area->x2; x++) {
            if ((unsigned)x < W && (unsigned)y < H) {
                fb[y * W + x] = *src;
            }
            src++;
        }
    }
    lv_display_flush_ready(d);
}

lv_display_t *amoled_display_start(void)
{
    lv_init();
    disp = lv_display_create(W, H);
    static uint8_t buf[W * 40 * 2];
    lv_display_set_buffers(disp, buf, NULL, sizeof(buf), LV_DISPLAY_RENDER_MODE_PARTIAL);
    lv_display_set_flush_cb(disp, flush_cb);
    return disp;
}

int esp_lv_adapter_lock(int timeout_ms)
{
    (void)timeout_ms;
    return 0;
}

void esp_lv_adapter_unlock(void) {}

void orbital_gestures_on_touch(int x, int y, int pressed)
{
    (void)x;
    (void)y;
    (void)pressed;
}

void orbital_gestures_on_swipe(int dx, int dy)
{
    (void)dx;
    (void)dy;
}

void orbital_notify_event(uint8_t kind, uint8_t code, uint16_t extra)
{
    (void)kind;
    (void)code;
    (void)extra;
}

int64_t esp_timer_get_time(void)
{
    static int64_t t;
    t += 80000;
    return t;
}

void host_save(const char *path)
{
    const int out = 560;
    const int origin = (out - W) / 2;
    lv_tick_inc(220);
    lv_timer_handler();
    lv_refr_now(NULL);
    FILE *f = fopen(path, "wb");
    fprintf(f, "P6\n%d %d\n255\n", out, out);
    for (int y = 0; y < out; y++) {
        for (int x = 0; x < out; x++) {
            int sx = x - origin;
            int sy = y - origin;
            uint8_t rgb[3] = {18, 20, 24};
            int dx = sx - 233;
            int dy = sy - 233;
            if (sx >= 0 && sy >= 0 && sx < W && sy < H && dx * dx + dy * dy <= 233 * 233) {
                uint16_t c = fb[sy * W + sx];
                rgb[0] = (uint8_t)(((c >> 11) & 0x1F) * 255 / 31);
                rgb[1] = (uint8_t)(((c >> 5) & 0x3F) * 255 / 63);
                rgb[2] = (uint8_t)((c & 0x1F) * 255 / 31);
            } else if (dx * dx + dy * dy <= 268 * 268) {
                rgb[0] = 42;
                rgb[1] = 48;
                rgb[2] = 56;
            }
            fwrite(rgb, 1, 3, f);
        }
    }
    fclose(f);
}
