#include "pendant_ui.h"
#include "gestures.h"
#include "gatt_server.h"
#include "orbital_protocol.h"
#include "wisp_frames.h"
#include "fonts/orbital_fonts.h"
#include "ui_assets/orbital_music_icons.h"
#include "amoled_display.h"
#include "esp_lv_adapter.h"
#include "lvgl.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef ESP_PLATFORM
#include "esp_heap_caps.h"
#else
#include <stdlib.h>
static void *heap_caps_malloc(size_t n, int caps)
{
    (void)caps;
    return malloc(n);
}
#define MALLOC_CAP_SPIRAM 0
#define MALLOC_CAP_8BIT 0
#endif

#define BG 0x061018
#define BG2 0x123044
#define CYAN 0x83E8FF
#define ICE 0xF4FDFF
#define GOLD 0xFFD18A
#define CORAL 0xFF8E8A
#define VIOLET 0xC4A6FF
#define CARD 0x163044

enum { SCR_HOME, SCR_CAPTIONS, SCR_NOTIFY, SCR_MUSIC, SCR_APPS, SCR_APP, SCR_COUNT };

static lv_obj_t *screens[SCR_COUNT];
static lv_obj_t *dots[5];
static lv_obj_t *clock_label;
static lv_obj_t *hour_label;
static lv_obj_t *minute_label;
static lv_obj_t *date_label;
static lv_obj_t *play_image;
static lv_obj_t *status_label;
static lv_obj_t *battery_fill;
static lv_obj_t *notify_badge;
static lv_obj_t *user_bubble;
static lv_obj_t *reply_bubble;
static lv_obj_t *history_label;
static lv_obj_t *notify_text;
static lv_obj_t *notify_app;
static lv_obj_t *media_title;
static lv_obj_t *media_artist;
static lv_obj_t *media_arc;
static lv_obj_t *play_label;
static lv_obj_t *app_title;
static lv_obj_t *app_body;
static lv_obj_t *app_arc;
static lv_obj_t *card;
static lv_obj_t *card_label;
static lv_obj_t *canvas;
static uint8_t *canvas_buf;

static int approval_visible;
static int current = SCR_HOME;
static int app_index;
static int sprite_state;
static int sprite_level;
static int anim_tick;
static int dropped_frames;
static int64_t last_audio_ms;
static uint32_t synced_unix;
static int16_t tz_offset_min;
static int64_t sync_local_ms;
static uint16_t notify_id;
static int unread;
static int battery_percent = -1;
static char history[6][96];
static int history_n;
static int timer_left_s = 60;
static int stopwatch_s;
static int stopwatch_on;
static int media_playing;
static char weather_text[48] = "Waiting for phone weather";

static const char *app_names[] = {"Timer", "Stopwatch", "Weather", "Light", "Find", "Settings"};

extern int64_t esp_timer_get_time(void);

static int64_t now_ms(void) { return esp_timer_get_time() / 1000; }
int orbital_ui_approval_visible(void) { return approval_visible; }
int orbital_ui_dropped_frames(void) { return dropped_frames; }
void orbital_ui_note_audio(void) { last_audio_ms = now_ms(); }

static void paint_round(lv_obj_t *obj, uint32_t color)
{
    lv_obj_set_style_bg_color(obj, lv_color_hex(color), 0);
    lv_obj_set_style_bg_opa(obj, LV_OPA_COVER, 0);
    lv_obj_set_style_radius(obj, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_border_width(obj, 0, 0);
    lv_obj_set_style_pad_all(obj, 0, 0);
}

static lv_obj_t *label(lv_obj_t *parent, const char *text, uint32_t color, const lv_font_t *font)
{
    lv_obj_t *obj = lv_label_create(parent);
    lv_label_set_text(obj, text);
    lv_obj_set_style_text_color(obj, lv_color_hex(color), 0);
    lv_obj_set_style_text_font(obj, font, 0);
    lv_obj_set_style_text_align(obj, LV_TEXT_ALIGN_CENTER, 0);
    return obj;
}

static void refresh_dots(void)
{
    int page = current == SCR_APP ? SCR_APPS : current;
    for (int i = 0; i < 5; i++) {
        if (!dots[i]) {
            continue;
        }
        lv_obj_set_style_bg_color(dots[i], lv_color_hex(i == page ? CYAN : 0x355064), 0);
        lv_obj_set_size(dots[i], i == page ? 12 : 8, i == page ? 12 : 8);
    }
}

static void show_screen(int id)
{
    if (id < 0 || id >= SCR_COUNT) {
        return;
    }
    for (int i = 0; i < SCR_COUNT; i++) {
        if (!screens[i]) {
            continue;
        }
        if (i == id) {
            lv_obj_clear_flag(screens[i], LV_OBJ_FLAG_HIDDEN);
            lv_obj_fade_in(screens[i], 180, 0);
        } else {
            lv_obj_add_flag(screens[i], LV_OBJ_FLAG_HIDDEN);
        }
    }
    current = id;
    refresh_dots();
}

static lv_obj_t *make_screen(lv_obj_t *parent)
{
    lv_obj_t *scr = lv_obj_create(parent);
    lv_obj_set_size(scr, 466, 466);
    lv_obj_set_style_bg_color(scr, lv_color_hex(BG), 0);
    lv_obj_set_style_bg_grad_color(scr, lv_color_hex(BG2), 0);
    lv_obj_set_style_bg_grad_dir(scr, LV_GRAD_DIR_VER, 0);
    lv_obj_set_style_border_width(scr, 0, 0);
    lv_obj_set_style_radius(scr, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_pad_all(scr, 0, 0);
    lv_obj_clear_flag(scr, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_center(scr);
    return scr;
}

static void blit_sprite(const uint8_t *src)
{
    if (!canvas_buf) {
        return;
    }
    uint8_t *dst = canvas_buf;
    for (int i = 0; i < WISP_FRAME_W * WISP_FRAME_H; i++) {
        uint32_t c = wisp_palette[src[i] & 7];
        dst[i * 4 + 0] = c & 0xFF;
        dst[i * 4 + 1] = (c >> 8) & 0xFF;
        dst[i * 4 + 2] = (c >> 16) & 0xFF;
        dst[i * 4 + 3] = (c >> 24) & 0xFF;
    }
    lv_obj_invalidate(canvas);
}

static const uint8_t *sprite_frame(void)
{
    if (sprite_state == 1) {
        return wisp_listen;
    }
    if (sprite_state == 2) {
        return wisp_think;
    }
    if (sprite_state == 3) {
        if (sprite_level > 160) {
            return wisp_talk2;
        }
        if (sprite_level > 60) {
            return wisp_talk1;
        }
        return wisp_talk0;
    }
    if ((anim_tick % 36) < 2) {
        return wisp_blink;
    }
    return (anim_tick & 8) ? wisp_idle_bob : wisp_idle;
}

static void refresh_clock(void)
{
    time_t now = time(NULL);
    if (synced_unix) {
        now = (time_t)synced_unix + (time_t)((now_ms() - sync_local_ms) / 1000) + tz_offset_min * 60;
    }
    struct tm tm_now;
    gmtime_r(&now, &tm_now);
    char clock[8];
    char hour[4];
    char minute[4];
    char date[32];
    snprintf(clock, sizeof(clock), "%02d:%02d", tm_now.tm_hour, tm_now.tm_min);
    snprintf(hour, sizeof(hour), "%02d", tm_now.tm_hour);
    snprintf(minute, sizeof(minute), "%02d", tm_now.tm_min);
    snprintf(date, sizeof(date), "%02d / %02d", tm_now.tm_mon + 1, tm_now.tm_mday);
    if (clock_label) {
        lv_label_set_text(clock_label, clock);
    }
    if (hour_label) {
        lv_label_set_text(hour_label, hour);
    }
    if (minute_label) {
        lv_label_set_text(minute_label, minute);
    }
    if (date_label) {
        lv_label_set_text(date_label, date);
    }
}

static void anim_cb(lv_timer_t *timer)
{
    (void)timer;
    if (last_audio_ms && now_ms() - last_audio_ms < 25) {
        dropped_frames++;
        refresh_clock();
        return;
    }
    anim_tick++;
    blit_sprite(sprite_frame());
    if (canvas) {
        lv_obj_align(canvas, LV_ALIGN_CENTER, 0, 28 + ((anim_tick / 6) % 3) - 1);
    }
    refresh_clock();
    if (timer_left_s > 0 && (anim_tick % 12) == 0) {
        timer_left_s--;
    }
    if (stopwatch_on && (anim_tick % 12) == 0) {
        stopwatch_s++;
    }
    if (current == SCR_APP && app_body) {
        char line[32];
        if (app_index == 0) {
            snprintf(line, sizeof(line), "%d", timer_left_s);
            lv_label_set_text(app_body, line);
            if (app_arc) {
                lv_arc_set_value(app_arc, timer_left_s * 100 / 60);
            }
        } else if (app_index == 1) {
            snprintf(line, sizeof(line), "%d", stopwatch_s);
            lv_label_set_text(app_body, line);
        }
    }
}

static void push_history(const char *who, const char *text)
{
    if (!text || !text[0]) {
        return;
    }
    if (history_n == 6) {
        memmove(history[0], history[1], sizeof(history) - sizeof(history[0]));
        history_n = 5;
    }
    snprintf(history[history_n], sizeof(history[0]), "%s", text);
    (void)who;
    history_n++;
    if (!history_label) {
        return;
    }
    char joined[600] = {0};
    for (int i = 0; i < history_n; i++) {
        strncat(joined, history[i], sizeof(joined) - strlen(joined) - 2);
        strncat(joined, "\n", sizeof(joined) - strlen(joined) - 1);
    }
    lv_label_set_text(history_label, joined);
}

static void card_event(lv_event_t *e)
{
    if (lv_event_get_code(e) != LV_EVENT_CLICKED && lv_event_get_code(e) != LV_EVENT_PRESSED) {
        return;
    }
    lv_indev_t *indev = lv_indev_active();
    lv_point_t p = {233, 233};
    if (indev) {
        lv_indev_get_point(indev, &p);
    }
    orbital_gestures_on_touch(p.x, p.y, 1);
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
    static int x0, y0, down;
    if (code == LV_EVENT_PRESSED) {
        down = 1;
        x0 = p.x;
        y0 = p.y;
        if (!approval_visible) {
            orbital_gestures_on_touch(p.x, p.y, 1);
        }
    } else if (code == LV_EVENT_RELEASED && down) {
        int dx = p.x - x0;
        int dy = p.y - y0;
        down = 0;
        if (approval_visible) {
            orbital_gestures_on_touch(x0, y0, 1);
            return;
        }
        if (abs(dx) > 40 || abs(dy) > 40) {
            orbital_gestures_on_swipe(dx, dy);
            if (abs(dx) >= abs(dy)) {
                show_screen(dx < 0 ? (current + 1) % 5 : (current + 4) % 5);
            }
        } else if (current == SCR_APPS) {
            /* Hit-test the circular launcher. */
            for (int i = 0; i < 6; i++) {
                float ang = (-90.0f + i * 60.0f) * 3.14159f / 180.0f;
                int cx = 233 + (int)(cosf(ang) * 128.0f);
                int cy = 250 + (int)(sinf(ang) * 128.0f);
                if ((p.x - cx) * (p.x - cx) + (p.y - cy) * (p.y - cy) < 40 * 40) {
                    app_index = i;
                    show_screen(SCR_APP);
                    if (app_title) {
                        lv_label_set_text(app_title, app_names[i]);
                    }
                    if (i == 0) {
                        timer_left_s = 60;
                    } else if (i == 1) {
                        stopwatch_on = !stopwatch_on;
                    } else if (i == 3) {
                        lv_obj_set_style_bg_color(screens[SCR_APP], lv_color_hex(0xFFFFFF), 0);
                        lv_obj_set_style_bg_grad_dir(screens[SCR_APP], LV_GRAD_DIR_NONE, 0);
                    } else if (i == 4) {
                        orbital_notify_event(ORBITAL_EVENT_FIND_PHONE, 1, 0);
                    } else if (app_body) {
                        lv_label_set_text(app_body, i == 2 ? weather_text : "Orbital");
                    }
                    break;
                }
            }
        } else if (current == SCR_MUSIC) {
            orbital_notify_event(ORBITAL_EVENT_MEDIA, p.x < 170 ? 3 : p.x > 296 ? 2 : 1, 0);
        } else if (current == SCR_NOTIFY && notify_id) {
            orbital_notify_event(ORBITAL_EVENT_NOTIFICATION_DISMISS, 0, notify_id);
            orbital_ui_dismiss_notification(notify_id);
        } else if (current == SCR_APP) {
            show_screen(SCR_APPS);
        }
    }
}

static void stroke(lv_obj_t *parent, const lv_point_precise_t *pts, uint32_t n, uint32_t color)
{
    lv_obj_t *line = lv_line_create(parent);
    lv_line_set_points(line, pts, n);
    lv_obj_set_style_line_color(line, lv_color_hex(color), 0);
    lv_obj_set_style_line_width(line, 3, 0);
    lv_obj_set_style_line_rounded(line, true, 0);
}

static void draw_app_icon(lv_obj_t *btn, int index, uint32_t color)
{
    static lv_point_precise_t timer_hand[] = {{36, 22}, {36, 38}, {48, 44}};
    static lv_point_precise_t watch_hand[] = {{36, 24}, {36, 40}, {46, 40}};
    static lv_point_precise_t sun[] = {{36, 18}, {36, 26}};
    static lv_point_precise_t bolt[] = {{40, 16}, {30, 36}, {38, 36}, {32, 56}};
    static lv_point_precise_t glass[] = {{42, 42}, {54, 54}};
    static lv_point_precise_t gear[] = {{36, 16}, {36, 24}, {36, 48}, {36, 56}, {16, 36}, {24, 36}, {48, 36}, {56, 36}};
    if (index == 0 || index == 1) {
        lv_obj_t *ring = lv_arc_create(btn);
        lv_obj_remove_style_all(ring);
        lv_obj_set_size(ring, 36, 36);
        lv_obj_center(ring);
        lv_arc_set_bg_angles(ring, 0, 360);
        lv_obj_set_style_arc_width(ring, 3, LV_PART_MAIN);
        lv_obj_set_style_arc_color(ring, lv_color_hex(color), LV_PART_MAIN);
        lv_obj_remove_flag(ring, LV_OBJ_FLAG_CLICKABLE);
        stroke(btn, index == 0 ? timer_hand : watch_hand, 3, color);
    } else if (index == 2) {
        lv_obj_t *sun_core = lv_obj_create(btn);
        lv_obj_set_size(sun_core, 18, 18);
        lv_obj_center(sun_core);
        paint_round(sun_core, color);
        stroke(btn, sun, 2, color);
    } else if (index == 3) {
        stroke(btn, bolt, 4, color);
    } else if (index == 4) {
        lv_obj_t *lens = lv_arc_create(btn);
        lv_obj_remove_style_all(lens);
        lv_obj_set_size(lens, 28, 28);
        lv_obj_align(lens, LV_ALIGN_CENTER, -4, -4);
        lv_arc_set_bg_angles(lens, 0, 360);
        lv_obj_set_style_arc_width(lens, 3, LV_PART_MAIN);
        lv_obj_set_style_arc_color(lens, lv_color_hex(color), LV_PART_MAIN);
        lv_obj_remove_flag(lens, LV_OBJ_FLAG_CLICKABLE);
        stroke(btn, glass, 2, color);
    } else {
        stroke(btn, gear, 2, color);
        stroke(btn, gear + 2, 2, color);
        stroke(btn, gear + 4, 2, color);
        stroke(btn, gear + 6, 2, color);
        lv_obj_t *hub = lv_obj_create(btn);
        lv_obj_set_size(hub, 14, 14);
        lv_obj_center(hub);
        paint_round(hub, color);
    }
}

static lv_obj_t *icon_button(lv_obj_t *parent, int icon, uint32_t color, int x, int y)
{
    lv_obj_t *btn = lv_obj_create(parent);
    lv_obj_set_size(btn, 72, 72);
    lv_obj_set_pos(btn, x - 36, y - 36);
    paint_round(btn, 0x143246);
    lv_obj_set_style_border_width(btn, 2, 0);
    lv_obj_set_style_border_color(btn, lv_color_hex(color), 0);
    lv_obj_set_style_shadow_width(btn, 18, 0);
    lv_obj_set_style_shadow_color(btn, lv_color_hex(color), 0);
    lv_obj_set_style_shadow_opa(btn, LV_OPA_40, 0);
    if (icon >= 0) {
        draw_app_icon(btn, icon, color);
    }
    lv_obj_clear_flag(btn, LV_OBJ_FLAG_SCROLLABLE);
    return btn;
}

static void build_home(lv_obj_t *scr)
{
    /* Rim arcs adapted from the LVGL smartwatch demo watch face. */
    static const uint32_t rim[] = {
        0x179DD6, 0x193E8D, 0x83E8FF, 0x5FB136, 0xF6D10E, 0xFFD18A,
        0xEF7916, 0xFF8E8A, 0xC4A6FF, 0x792672, 0x179DD6, 0x83E8FF,
    };
    lv_obj_set_style_bg_color(scr, lv_color_hex(0x000000), 0);
    lv_obj_set_style_bg_grad_dir(scr, LV_GRAD_DIR_NONE, 0);
    for (int i = 0; i < 12; i++) {
        lv_obj_t *arc = lv_arc_create(scr);
        lv_obj_remove_style_all(arc);
        lv_obj_set_size(arc, 450, 450);
        lv_obj_center(arc);
        lv_arc_set_bg_angles(arc, 0, 24);
        lv_arc_set_rotation(arc, i * 30);
        lv_obj_remove_flag(arc, LV_OBJ_FLAG_CLICKABLE);
        lv_obj_set_style_arc_width(arc, 10, LV_PART_MAIN);
        lv_obj_set_style_arc_color(arc, lv_color_hex(rim[i]), LV_PART_MAIN);
        lv_obj_set_style_arc_opa(arc, LV_OPA_70, LV_PART_MAIN);
    }

    lv_obj_t *glow = lv_obj_create(scr);
    lv_obj_set_size(glow, 236, 236);
    lv_obj_align(glow, LV_ALIGN_CENTER, 0, 46);
    paint_round(glow, 0x0C2A36);
    lv_obj_set_style_shadow_width(glow, 40, 0);
    lv_obj_set_style_shadow_color(glow, lv_color_hex(CYAN), 0);
    lv_obj_set_style_shadow_opa(glow, LV_OPA_30, 0);

    hour_label = label(scr, "00", ICE, &orbital_font_72);
    lv_obj_align(hour_label, LV_ALIGN_TOP_MID, -52, 78);
    minute_label = label(scr, "00", CYAN, &orbital_font_72);
    lv_obj_align(minute_label, LV_ALIGN_TOP_MID, 52, 78);
    clock_label = hour_label;
    date_label = label(scr, "-- / --", GOLD, &orbital_font_22);
    lv_obj_align(date_label, LV_ALIGN_TOP_MID, 0, 154);

    lv_obj_t *batt = lv_obj_create(scr);
    lv_obj_set_size(batt, 34, 16);
    lv_obj_set_pos(batt, 78, 168);
    lv_obj_set_style_bg_opa(batt, LV_OPA_TRANSP, 0);
    lv_obj_set_style_border_width(batt, 2, 0);
    lv_obj_set_style_border_color(batt, lv_color_hex(CYAN), 0);
    lv_obj_set_style_radius(batt, 4, 0);
    lv_obj_set_style_pad_all(batt, 2, 0);
    battery_fill = lv_obj_create(batt);
    lv_obj_set_size(battery_fill, 8, 8);
    lv_obj_align(battery_fill, LV_ALIGN_LEFT_MID, 0, 0);
    paint_round(battery_fill, CYAN);
    lv_obj_set_style_radius(battery_fill, 2, 0);

    lv_obj_t *bt = lv_obj_create(scr);
    lv_obj_set_size(bt, 28, 36);
    lv_obj_set_pos(bt, 352, 156);
    lv_obj_set_style_bg_opa(bt, LV_OPA_TRANSP, 0);
    lv_obj_set_style_border_width(bt, 0, 0);
    lv_obj_set_style_pad_all(bt, 0, 0);
    static lv_point_precise_t rune[] = {{14, 2}, {14, 34}, {4, 24}, {24, 12}, {14, 2}, {24, 24}, {4, 12}};
    lv_obj_t *bt_line = lv_line_create(bt);
    lv_line_set_points(bt_line, rune, 7);
    lv_obj_set_style_line_color(bt_line, lv_color_hex(VIOLET), 0);
    lv_obj_set_style_line_width(bt_line, 3, 0);
    notify_badge = label(scr, "", CORAL, &orbital_font_22);
    lv_obj_align(notify_badge, LV_ALIGN_TOP_MID, 78, 78);

    canvas_buf = heap_caps_malloc(WISP_FRAME_W * WISP_FRAME_H * 4, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    canvas = lv_canvas_create(scr);
    if (canvas_buf) {
        lv_canvas_set_buffer(canvas, canvas_buf, WISP_FRAME_W, WISP_FRAME_H, LV_COLOR_FORMAT_ARGB8888);
    }
    lv_obj_set_size(canvas, WISP_FRAME_W, WISP_FRAME_H);
    lv_obj_align(canvas, LV_ALIGN_CENTER, 0, 28);
    status_label = NULL;
    blit_sprite(wisp_idle);
}

static lv_obj_t *bubble(lv_obj_t *parent, uint32_t color, int y)
{
    lv_obj_t *box = lv_obj_create(parent);
    lv_obj_set_size(box, 300, 78);
    lv_obj_align(box, LV_ALIGN_TOP_MID, 0, y);
    lv_obj_set_style_bg_color(box, lv_color_hex(color), 0);
    lv_obj_set_style_radius(box, 28, 0);
    lv_obj_set_style_border_width(box, 0, 0);
    lv_obj_t *text = label(box, "", ICE, &orbital_font_22);
    lv_label_set_long_mode(text, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(text, 260);
    lv_obj_center(text);
    return text;
}

static void build_captions(lv_obj_t *scr)
{
    lv_obj_t *title = label(scr, "Captions", GOLD, &orbital_font_28);
    lv_obj_align(title, LV_ALIGN_TOP_MID, 0, 48);
    user_bubble = bubble(scr, 0x0E3A4A, 100);
    reply_bubble = bubble(scr, 0x2A2448, 190);
    history_label = label(scr, "", VIOLET, &orbital_font_22);
    lv_label_set_long_mode(history_label, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(history_label, 280);
    lv_obj_align(history_label, LV_ALIGN_BOTTOM_MID, 0, -62);
}

static void build_notify(lv_obj_t *scr)
{
    lv_obj_t *title = label(scr, "Alerts", CORAL, &orbital_font_28);
    lv_obj_align(title, LV_ALIGN_TOP_MID, 0, 52);
    lv_obj_t *card_obj = lv_obj_create(scr);
    lv_obj_set_size(card_obj, 320, 168);
    lv_obj_align(card_obj, LV_ALIGN_CENTER, 0, 8);
    lv_obj_set_style_bg_color(card_obj, lv_color_hex(CARD), 0);
    lv_obj_set_style_radius(card_obj, 32, 0);
    lv_obj_set_style_border_width(card_obj, 0, 0);
    lv_obj_set_style_shadow_width(card_obj, 24, 0);
    lv_obj_set_style_shadow_color(card_obj, lv_color_hex(CORAL), 0);
    lv_obj_t *icon = lv_obj_create(card_obj);
    lv_obj_set_size(icon, 48, 48);
    lv_obj_align(icon, LV_ALIGN_TOP_MID, 0, 12);
    paint_round(icon, CORAL);
    notify_app = label(icon, "N", ICE, &orbital_font_22);
    lv_obj_center(notify_app);
    notify_text = label(card_obj, "No notifications", ICE, &orbital_font_22);
    lv_label_set_long_mode(notify_text, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(notify_text, 270);
    lv_obj_align(notify_text, LV_ALIGN_BOTTOM_MID, 0, -16);
}

static void build_music(lv_obj_t *scr)
{
    media_arc = lv_arc_create(scr);
    lv_obj_set_size(media_arc, 400, 400);
    lv_obj_center(media_arc);
    lv_arc_set_rotation(media_arc, 140);
    lv_arc_set_bg_angles(media_arc, 0, 260);
    lv_arc_set_range(media_arc, 0, 100);
    lv_obj_remove_style(media_arc, NULL, LV_PART_KNOB);
    lv_obj_set_style_arc_color(media_arc, lv_color_hex(0x24485A), LV_PART_MAIN);
    lv_obj_set_style_arc_color(media_arc, lv_color_hex(VIOLET), LV_PART_INDICATOR);
    lv_obj_set_style_arc_width(media_arc, 12, LV_PART_MAIN);
    lv_obj_set_style_arc_width(media_arc, 12, LV_PART_INDICATOR);
    media_title = label(scr, "Nothing playing", ICE, &orbital_font_28);
    lv_obj_set_width(media_title, 280);
    lv_label_set_long_mode(media_title, LV_LABEL_LONG_WRAP);
    lv_obj_align(media_title, LV_ALIGN_CENTER, 0, -28);
    media_artist = label(scr, "Phone playback", CYAN, &orbital_font_22);
    lv_obj_align(media_artist, LV_ALIGN_CENTER, 0, 12);
    lv_obj_t *prev = lv_image_create(scr);
    lv_image_set_src(prev, &orbital_music_btn_prev);
    lv_obj_set_pos(prev, 96, 300);
    play_image = lv_image_create(scr);
    lv_image_set_src(play_image, &orbital_music_btn_pause);
    lv_obj_set_pos(play_image, 194, 292);
    lv_obj_t *next = lv_image_create(scr);
    lv_image_set_src(next, &orbital_music_btn_next);
    lv_obj_set_pos(next, 292, 300);
}

static void build_apps(lv_obj_t *scr)
{
    lv_obj_t *title = label(scr, "Apps", GOLD, &orbital_font_28);
    lv_obj_align(title, LV_ALIGN_TOP_MID, 0, 46);
    static const uint32_t colors[] = {CYAN, GOLD, VIOLET, ICE, CORAL, GOLD};
    for (int i = 0; i < 6; i++) {
        float ang = (-90.0f + i * 60.0f) * 3.14159f / 180.0f;
        int x = 233 + (int)(cosf(ang) * 128.0f);
        int y = 250 + (int)(sinf(ang) * 128.0f);
        icon_button(scr, i, colors[i], x, y);
    }
}

static void build_app(lv_obj_t *scr)
{
    app_arc = lv_arc_create(scr);
    lv_obj_set_size(app_arc, 280, 280);
    lv_obj_center(app_arc);
    lv_arc_set_rotation(app_arc, 135);
    lv_arc_set_bg_angles(app_arc, 0, 270);
    lv_arc_set_range(app_arc, 0, 100);
    lv_obj_remove_style(app_arc, NULL, LV_PART_KNOB);
    lv_obj_set_style_arc_color(app_arc, lv_color_hex(CYAN), LV_PART_INDICATOR);
    app_title = label(scr, "App", GOLD, &orbital_font_28);
    lv_obj_align(app_title, LV_ALIGN_TOP_MID, 0, 58);
    app_body = label(scr, "", ICE, &orbital_font_64);
    lv_obj_align(app_body, LV_ALIGN_CENTER, 0, 8);
}

void orbital_ui_start(void)
{
    lv_display_t *display = amoled_display_start();
    if (!display || esp_lv_adapter_lock(-1) != ESP_OK) {
        return;
    }
    lv_obj_t *root = lv_screen_active();
    lv_obj_set_style_bg_color(root, lv_color_hex(0x02080C), 0);
    lv_obj_add_event_cb(root, touch_cb, LV_EVENT_ALL, NULL);
    for (int i = 0; i < SCR_COUNT; i++) {
        screens[i] = make_screen(root);
        lv_obj_add_event_cb(screens[i], touch_cb, LV_EVENT_ALL, NULL);
    }
    build_home(screens[SCR_HOME]);
    build_captions(screens[SCR_CAPTIONS]);
    build_notify(screens[SCR_NOTIFY]);
    build_music(screens[SCR_MUSIC]);
    build_apps(screens[SCR_APPS]);
    build_app(screens[SCR_APP]);

    for (int i = 0; i < 5; i++) {
        dots[i] = lv_obj_create(root);
        paint_round(dots[i], 0x355064);
        lv_obj_set_pos(dots[i], 193 + i * 18, 404);
    }

    card = lv_obj_create(root);
    lv_obj_set_size(card, 340, 210);
    lv_obj_align(card, LV_ALIGN_CENTER, 0, 8);
    lv_obj_set_style_bg_color(card, lv_color_hex(0x173246), 0);
    lv_obj_set_style_radius(card, 36, 0);
    lv_obj_set_style_border_width(card, 2, 0);
    lv_obj_set_style_border_color(card, lv_color_hex(CYAN), 0);
    lv_obj_add_flag(card, LV_OBJ_FLAG_HIDDEN);
    lv_obj_add_flag(card, LV_OBJ_FLAG_CLICKABLE);
    lv_obj_add_event_cb(card, card_event, LV_EVENT_ALL, NULL);
    card_label = label(card, "", ICE, &orbital_font_22);
    lv_label_set_long_mode(card_label, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(card_label, 290);
    lv_obj_align(card_label, LV_ALIGN_TOP_MID, 0, 22);
    lv_obj_t *decline = icon_button(card, -1, CORAL, 86, 150);
    static lv_point_precise_t cross_a[] = {{24, 24}, {48, 48}};
    static lv_point_precise_t cross_b[] = {{48, 24}, {24, 48}};
    stroke(decline, cross_a, 2, CORAL);
    stroke(decline, cross_b, 2, CORAL);
    lv_obj_add_event_cb(decline, card_event, LV_EVENT_ALL, NULL);
    lv_obj_t *approve = icon_button(card, -1, CYAN, 254, 150);
    static lv_point_precise_t check[] = {{20, 38}, {32, 50}, {54, 24}};
    stroke(approve, check, 3, CYAN);
    lv_obj_add_event_cb(approve, card_event, LV_EVENT_ALL, NULL);

    show_screen(SCR_HOME);
    refresh_clock();
    lv_timer_create(anim_cb, 80, NULL);
    esp_lv_adapter_unlock();
}

static int lock_ui(void) { return esp_lv_adapter_lock(40) == ESP_OK; }

void orbital_ui_set_status(const char *status, const char *caption)
{
    if (!lock_ui()) {
        return;
    }
    if (status && status_label) {
        lv_label_set_text(status_label, status);
    }
    if (caption && user_bubble) {
        lv_label_set_text(user_bubble, caption);
    }
    esp_lv_adapter_unlock();
}

void orbital_ui_show_approval(uint16_t card_id, const char *prompt)
{
    (void)card_id;
    const char *text = prompt ? prompt : "Allow this?";
    if (text[0] >= '0' && text[0] <= '9') {
        const char *nl = strchr(text, '\n');
        if (nl && nl[1]) {
            text = nl + 1;
        }
    }
    approval_visible = 1;
    if (lock_ui()) {
        lv_label_set_text(card_label, text);
        lv_obj_clear_flag(card, LV_OBJ_FLAG_HIDDEN);
        lv_obj_move_foreground(card);
        for (int i = 0; i < SCR_COUNT; i++) {
            if (screens[i]) {
                lv_obj_add_flag(screens[i], LV_OBJ_FLAG_HIDDEN);
            }
        }
        esp_lv_adapter_unlock();
    }
}

void orbital_ui_clear_card(void)
{
    approval_visible = 0;
    if (card && lock_ui()) {
        lv_obj_add_flag(card, LV_OBJ_FLAG_HIDDEN);
        show_screen(current);
        esp_lv_adapter_unlock();
    }
}

void orbital_ui_set_bench(const char *text) { orbital_ui_set_status("Bench", text); }

void orbital_ui_on_gesture(uint8_t code)
{
    if (!lock_ui()) {
        return;
    }
    switch (code) {
    case ORBITAL_GESTURE_LIFT_TO_WAKE:
    case ORBITAL_GESTURE_TAP_TO_ANSWER:
        show_screen(SCR_HOME);
        sprite_state = 1;
        break;
    case ORBITAL_GESTURE_SWIPE_AWAY:
        show_screen(SCR_HOME);
        break;
    case ORBITAL_GESTURE_SWIPE_UP:
        show_screen(SCR_APPS);
        break;
    case ORBITAL_GESTURE_SWIPE_DOWN:
        show_screen(SCR_CAPTIONS);
        break;
    case ORBITAL_GESTURE_GLANCE_CARDS:
        show_screen(SCR_NOTIFY);
        break;
    case ORBITAL_GESTURE_TURN_TO_SCROLL:
        show_screen((current + 1) % 5);
        break;
    case ORBITAL_GESTURE_FLIP_TO_SILENCE:
    case ORBITAL_GESTURE_COVER_TO_SILENCE:
        sprite_state = 0;
        if (status_label) {
            lv_label_set_text(status_label, "Silenced");
        }
        break;
    default:
        break;
    }
    esp_lv_adapter_unlock();
}

void orbital_ui_set_time(uint32_t unix_seconds, int16_t offset)
{
    synced_unix = unix_seconds;
    tz_offset_min = offset;
    sync_local_ms = now_ms();
}

void orbital_ui_set_user_caption(const char *text)
{
    if (!lock_ui()) {
        return;
    }
    if (user_bubble) {
        lv_label_set_text(user_bubble, text ? text : "");
    }
    push_history("You", text);
    sprite_state = 1;
    show_screen(SCR_CAPTIONS);
    esp_lv_adapter_unlock();
}

void orbital_ui_set_reply_caption(const char *text)
{
    if (!lock_ui()) {
        return;
    }
    if (reply_bubble) {
        lv_label_set_text(reply_bubble, text ? text : "");
    }
    push_history("Faraday", text);
    sprite_state = 3;
    show_screen(SCR_CAPTIONS);
    esp_lv_adapter_unlock();
}

void orbital_ui_set_sprite(uint8_t state, uint8_t level)
{
    sprite_state = state;
    sprite_level = level;
}

void orbital_ui_show_notification(uint16_t id, const char *text)
{
    notify_id = id;
    unread++;
    if (!lock_ui()) {
        return;
    }
    if (notify_text) {
        lv_label_set_text(notify_text, text ? text : "");
    }
    if (notify_app && text) {
        char initial[2] = {text[0] ? text[0] : 'N', 0};
        lv_label_set_text(notify_app, initial);
    }
    if (notify_badge) {
        char badge[8];
        snprintf(badge, sizeof(badge), "%d", unread);
        lv_label_set_text(notify_badge, badge);
    }
    show_screen(SCR_NOTIFY);
    esp_lv_adapter_unlock();
}

void orbital_ui_dismiss_notification(uint16_t id)
{
    if (id && id != notify_id) {
        return;
    }
    notify_id = 0;
    if (unread > 0) {
        unread--;
    }
    if (!lock_ui()) {
        return;
    }
    if (notify_text) {
        lv_label_set_text(notify_text, "No notifications");
    }
    esp_lv_adapter_unlock();
}

void orbital_ui_set_media(uint8_t flags, uint8_t volume, uint16_t position_s, uint16_t duration_s, const char *text)
{
    (void)volume;
    media_playing = flags & 1;
    if (!lock_ui()) {
        return;
    }
    const char *nl = text ? strchr(text, '\n') : NULL;
    if (media_title) {
        if (nl) {
            char title[80];
            size_t n = (size_t)(nl - text);
            if (n > 79) {
                n = 79;
            }
            memcpy(title, text, n);
            title[n] = 0;
            lv_label_set_text(media_title, title);
            lv_label_set_text(media_artist, nl + 1);
        } else {
            lv_label_set_text(media_title, text ? text : "Nothing playing");
        }
    }
    if (media_arc && duration_s) {
        lv_arc_set_value(media_arc, (position_s * 100) / duration_s);
    }
    if (play_image) {
        lv_image_set_src(play_image, media_playing ? &orbital_music_btn_pause : &orbital_music_btn_play);
    }
    show_screen(SCR_MUSIC);
    esp_lv_adapter_unlock();
}

void orbital_ui_set_weather(int16_t temp_c, const char *condition)
{
    snprintf(weather_text, sizeof(weather_text), "%d C\n%s", (int)temp_c, condition ? condition : "");
}

void orbital_ui_set_battery(uint8_t percent, uint8_t flags)
{
    (void)flags;
    battery_percent = percent;
    if (!battery_fill || !lock_ui()) {
        return;
    }
    int width = 4 + (percent * 22) / 100;
    lv_obj_set_width(battery_fill, width);
    lv_obj_set_style_bg_color(battery_fill, lv_color_hex(percent < 20 ? CORAL : CYAN), 0);
    esp_lv_adapter_unlock();
}
