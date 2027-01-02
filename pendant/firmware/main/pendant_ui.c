#include "pendant_ui.h"
#include "gestures.h"
#include "gatt_server.h"
#include "orbital_protocol.h"
#include "wisp_frames.h"
#include "amoled_display.h"
#include "esp_lv_adapter.h"
#include "lvgl.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define ORBITAL_BG 0x071018
#define ORBITAL_CYAN 0x83E8FF
#define ORBITAL_ICE 0xE4FCFF
#define ORBITAL_GOLD 0xFFD18A
#define ORBITAL_CORAL 0xFFB0AD
#define ORBITAL_VIOLET 0xC4A6FF
#define ORBITAL_CARD 0x122433

enum { SCR_HOME, SCR_CAPTIONS, SCR_NOTIFY, SCR_MUSIC, SCR_APPS, SCR_APP, SCR_COUNT };

static lv_obj_t *screens[SCR_COUNT];
static lv_obj_t *clock_label;
static lv_obj_t *date_label;
static lv_obj_t *status_label;
static lv_obj_t *battery_label;
static lv_obj_t *link_label;
static lv_obj_t *notify_badge;
static lv_obj_t *sprite_img;
static lv_obj_t *user_caption;
static lv_obj_t *reply_caption;
static lv_obj_t *history_label;
static lv_obj_t *notify_card;
static lv_obj_t *notify_text;
static lv_obj_t *notify_history;
static lv_obj_t *media_title;
static lv_obj_t *media_artist;
static lv_obj_t *media_progress;
static lv_obj_t *app_title;
static lv_obj_t *app_body;
static lv_obj_t *card;
static lv_obj_t *card_label;
static lv_obj_t *canvas;
static uint8_t canvas_buf[WISP_FRAME_W * WISP_FRAME_H * 2];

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
static char history[6][96];
static int history_n;
static int timer_left_s;
static int stopwatch_s;
static int stopwatch_on;
static int brightness = 80;
static char weather_text[48] = "Weather from phone";

static const char *app_names[] = {"Timer", "Stopwatch", "Weather", "Flashlight", "Find phone", "Settings"};

extern int64_t esp_timer_get_time(void);

static int64_t now_ms(void)
{
    return esp_timer_get_time() / 1000;
}

int orbital_ui_approval_visible(void) { return approval_visible; }
int orbital_ui_dropped_frames(void) { return dropped_frames; }

void orbital_ui_note_audio(void) { last_audio_ms = now_ms(); }

static void show_screen(int id)
{
    if (id < 0 || id >= SCR_COUNT) {
        return;
    }
    for (int i = 0; i < SCR_COUNT; i++) {
        if (screens[i]) {
            if (i == id) {
                lv_obj_clear_flag(screens[i], LV_OBJ_FLAG_HIDDEN);
            } else {
                lv_obj_add_flag(screens[i], LV_OBJ_FLAG_HIDDEN);
            }
        }
    }
    current = id;
}

static lv_obj_t *make_screen(lv_obj_t *parent)
{
    lv_obj_t *scr = lv_obj_create(parent);
    lv_obj_set_size(scr, 466, 466);
    lv_obj_set_style_bg_color(scr, lv_color_hex(ORBITAL_BG), 0);
    lv_obj_set_style_border_width(scr, 0, 0);
    lv_obj_set_style_radius(scr, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_pad_all(scr, 0, 0);
    lv_obj_clear_flag(scr, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_center(scr);
    return scr;
}

static lv_obj_t *label(lv_obj_t *parent, const char *text, uint32_t color, const lv_font_t *font)
{
    lv_obj_t *obj = lv_label_create(parent);
    lv_label_set_text(obj, text);
    lv_obj_set_style_text_color(obj, lv_color_hex(color), 0);
    lv_obj_set_style_text_font(obj, font, 0);
    return obj;
}

static void blit_sprite(const uint8_t *src)
{
    uint16_t *dst = (uint16_t *)canvas_buf;
    for (int i = 0; i < WISP_FRAME_W * WISP_FRAME_H; i++) {
        uint32_t c = wisp_palette[src[i] & 7];
        uint8_t a = (c >> 24) & 0xFF;
        uint8_t r = (c >> 16) & 0xFF;
        uint8_t g = (c >> 8) & 0xFF;
        uint8_t b = c & 0xFF;
        if (a == 0) {
            dst[i] = 0x0883; /* #071018 background */
        } else {
            dst[i] = (uint16_t)(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
        }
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
    if ((anim_tick % 40) == 0) {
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
    char date[16];
    snprintf(clock, sizeof(clock), "%02d:%02d", tm_now.tm_hour, tm_now.tm_min);
    snprintf(date, sizeof(date), "%02d/%02d", tm_now.tm_mon + 1, tm_now.tm_mday);
    if (clock_label) {
        lv_label_set_text(clock_label, clock);
    }
    if (date_label) {
        lv_label_set_text(date_label, date);
    }
}

static void anim_cb(lv_timer_t *timer)
{
    (void)timer;
    /* Audio owns the deadline. Skip sprite frames while mic packets are in flight. */
    if (last_audio_ms && now_ms() - last_audio_ms < 25) {
        dropped_frames++;
        refresh_clock();
        return;
    }
    anim_tick++;
    blit_sprite(sprite_frame());
    refresh_clock();
    if (timer_left_s > 0 && (anim_tick % 12) == 0) {
        timer_left_s--;
    }
    if (stopwatch_on && (anim_tick % 12) == 0) {
        stopwatch_s++;
    }
    if (current == SCR_APP && app_body) {
        char line[48];
        if (app_index == 0) {
            snprintf(line, sizeof(line), "%d s", timer_left_s);
            lv_label_set_text(app_body, line);
        } else if (app_index == 1) {
            snprintf(line, sizeof(line), "%d s", stopwatch_s);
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
    snprintf(history[history_n], sizeof(history[0]), "%s  %s", who, text);
    history_n++;
    if (!history_label) {
        return;
    }
    char joined[600];
    joined[0] = 0;
    for (int i = 0; i < history_n; i++) {
        strncat(joined, history[i], sizeof(joined) - strlen(joined) - 2);
        strncat(joined, "\n", sizeof(joined) - strlen(joined) - 1);
    }
    lv_label_set_text(history_label, joined);
}

static void card_event(lv_event_t *e)
{
    lv_event_code_t code = lv_event_get_code(e);
    if (code != LV_EVENT_CLICKED && code != LV_EVENT_PRESSED) {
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
            } else if (current == SCR_APPS && dy < 0) {
                app_index = (app_index + 1) % 6;
            }
        } else if (current == SCR_APPS) {
            show_screen(SCR_APP);
            if (app_title) {
                lv_label_set_text(app_title, app_names[app_index]);
            }
            if (app_index == 0) {
                timer_left_s = 60;
            } else if (app_index == 1) {
                stopwatch_on = !stopwatch_on;
            } else if (app_index == 3) {
                lv_obj_set_style_bg_color(screens[SCR_APP], lv_color_hex(0xFFFFFF), 0);
            } else if (app_index == 4) {
                orbital_notify_event(ORBITAL_EVENT_FIND_PHONE, 1, 0);
            } else if (app_index == 5 && app_body) {
                char about[64];
                snprintf(about, sizeof(about), "Brightness %d\nOrbital UI", brightness);
                lv_label_set_text(app_body, about);
            }
            if (app_index == 2 && app_body) {
                lv_label_set_text(app_body, weather_text);
            }
        } else if (current == SCR_MUSIC) {
            orbital_notify_event(ORBITAL_EVENT_MEDIA, p.x < 180 ? 3 : p.x > 286 ? 2 : 1, 0);
        } else if (current == SCR_NOTIFY && notify_id) {
            orbital_notify_event(ORBITAL_EVENT_NOTIFICATION_DISMISS, 0, notify_id);
            orbital_ui_dismiss_notification(notify_id);
        }
    }
}

static void build_home(lv_obj_t *scr)
{
    clock_label = label(scr, "00:00", ORBITAL_ICE, &lv_font_montserrat_28);
    lv_obj_set_style_text_font(clock_label, &lv_font_montserrat_24, 0);
    lv_obj_align(clock_label, LV_ALIGN_TOP_MID, 0, 36);
    date_label = label(scr, "--/--", ORBITAL_GOLD, &lv_font_montserrat_16);
    lv_obj_align(date_label, LV_ALIGN_TOP_MID, 0, 68);
    battery_label = label(scr, "BAT --", ORBITAL_CYAN, &lv_font_montserrat_16);
    lv_obj_align(battery_label, LV_ALIGN_LEFT_MID, 28, -150);
    link_label = label(scr, "BLE", ORBITAL_VIOLET, &lv_font_montserrat_16);
    lv_obj_align(link_label, LV_ALIGN_RIGHT_MID, -28, -150);
    notify_badge = label(scr, "", ORBITAL_CORAL, &lv_font_montserrat_16);
    lv_obj_align(notify_badge, LV_ALIGN_TOP_MID, 70, 40);
    canvas = lv_canvas_create(scr);
    lv_canvas_set_buffer(canvas, canvas_buf, WISP_FRAME_W, WISP_FRAME_H, LV_COLOR_FORMAT_RGB565);
    lv_obj_align(canvas, LV_ALIGN_CENTER, 0, 8);
    sprite_img = canvas;
    status_label = label(scr, "Orbital", ORBITAL_CYAN, &lv_font_montserrat_20);
    lv_obj_align(status_label, LV_ALIGN_BOTTOM_MID, 0, -48);
    blit_sprite(wisp_idle);
}

static void build_captions(lv_obj_t *scr)
{
    lv_obj_t *title = label(scr, "Captions", ORBITAL_GOLD, &lv_font_montserrat_20);
    lv_obj_align(title, LV_ALIGN_TOP_MID, 0, 40);
    user_caption = label(scr, "You", ORBITAL_CYAN, &lv_font_montserrat_16);
    lv_label_set_long_mode(user_caption, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(user_caption, 300);
    lv_obj_align(user_caption, LV_ALIGN_TOP_MID, 0, 90);
    reply_caption = label(scr, "Faraday", ORBITAL_ICE, &lv_font_montserrat_16);
    lv_label_set_long_mode(reply_caption, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(reply_caption, 300);
    lv_obj_align(reply_caption, LV_ALIGN_TOP_MID, 0, 160);
    history_label = label(scr, "", ORBITAL_VIOLET, &lv_font_montserrat_16);
    lv_label_set_long_mode(history_label, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(history_label, 300);
    lv_obj_set_height(history_label, 140);
    lv_obj_align(history_label, LV_ALIGN_BOTTOM_MID, 0, -36);
    lv_obj_add_flag(history_label, LV_OBJ_FLAG_SCROLLABLE);
}

static void build_notify(lv_obj_t *scr)
{
    lv_obj_t *title = label(scr, "Notifications", ORBITAL_CORAL, &lv_font_montserrat_20);
    lv_obj_align(title, LV_ALIGN_TOP_MID, 0, 40);
    notify_card = lv_obj_create(scr);
    lv_obj_set_size(notify_card, 320, 140);
    lv_obj_align(notify_card, LV_ALIGN_CENTER, 0, -10);
    lv_obj_set_style_bg_color(notify_card, lv_color_hex(ORBITAL_CARD), 0);
    lv_obj_set_style_radius(notify_card, 24, 0);
    notify_text = label(notify_card, "No notifications", ORBITAL_ICE, &lv_font_montserrat_16);
    lv_label_set_long_mode(notify_text, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(notify_text, 280);
    lv_obj_center(notify_text);
    notify_history = label(scr, "Swipe a card away to dismiss", ORBITAL_VIOLET, &lv_font_montserrat_16);
    lv_label_set_long_mode(notify_history, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(notify_history, 300);
    lv_obj_align(notify_history, LV_ALIGN_BOTTOM_MID, 0, -40);
}

static void build_music(lv_obj_t *scr)
{
    lv_obj_t *title = label(scr, "Music", ORBITAL_VIOLET, &lv_font_montserrat_20);
    lv_obj_align(title, LV_ALIGN_TOP_MID, 0, 48);
    media_title = label(scr, "Nothing playing", ORBITAL_ICE, &lv_font_montserrat_20);
    lv_label_set_long_mode(media_title, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(media_title, 300);
    lv_obj_align(media_title, LV_ALIGN_CENTER, 0, -20);
    media_artist = label(scr, "Phone playback", ORBITAL_CYAN, &lv_font_montserrat_16);
    lv_obj_align(media_artist, LV_ALIGN_CENTER, 0, 16);
    media_progress = lv_bar_create(scr);
    lv_obj_set_size(media_progress, 240, 10);
    lv_obj_align(media_progress, LV_ALIGN_CENTER, 0, 52);
    lv_bar_set_range(media_progress, 0, 100);
    lv_obj_t *hint = label(scr, "Prev    Play    Next", ORBITAL_GOLD, &lv_font_montserrat_16);
    lv_obj_align(hint, LV_ALIGN_BOTTOM_MID, 0, -56);
}

static void build_apps(lv_obj_t *scr)
{
    lv_obj_t *title = label(scr, "Apps", ORBITAL_GOLD, &lv_font_montserrat_20);
    lv_obj_align(title, LV_ALIGN_TOP_MID, 0, 48);
    for (int i = 0; i < 6; i++) {
        lv_obj_t *chip = label(scr, app_names[i], i == 0 ? ORBITAL_CYAN : ORBITAL_ICE, &lv_font_montserrat_16);
        lv_obj_align(chip, LV_ALIGN_CENTER, (i % 2 ? 70 : -70), -40 + (i / 2) * 36);
    }
    lv_obj_t *hint = label(scr, "Tap to open", ORBITAL_VIOLET, &lv_font_montserrat_16);
    lv_obj_align(hint, LV_ALIGN_BOTTOM_MID, 0, -48);
}

static void build_app(lv_obj_t *scr)
{
    app_title = label(scr, "App", ORBITAL_GOLD, &lv_font_montserrat_24);
    lv_obj_align(app_title, LV_ALIGN_TOP_MID, 0, 56);
    app_body = label(scr, "", ORBITAL_ICE, &lv_font_montserrat_20);
    lv_label_set_long_mode(app_body, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(app_body, 280);
    lv_obj_align(app_body, LV_ALIGN_CENTER, 0, 0);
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
    lv_obj_t *root = lv_screen_active();
    lv_obj_set_style_bg_color(root, lv_color_hex(ORBITAL_BG), 0);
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

    card = lv_obj_create(root);
    lv_obj_set_size(card, 340, 190);
    lv_obj_align(card, LV_ALIGN_CENTER, 0, 16);
    lv_obj_set_style_bg_color(card, lv_color_hex(0x1A3044), 0);
    lv_obj_set_style_radius(card, 28, 0);
    lv_obj_add_flag(card, LV_OBJ_FLAG_HIDDEN);
    lv_obj_add_flag(card, LV_OBJ_FLAG_CLICKABLE);
    lv_obj_add_event_cb(card, card_event, LV_EVENT_ALL, NULL);
    card_label = lv_label_create(card);
    lv_label_set_long_mode(card_label, LV_LABEL_LONG_WRAP);
    lv_obj_set_width(card_label, 300);
    lv_obj_set_style_text_font(card_label, &lv_font_montserrat_16, 0);
    lv_obj_set_style_text_color(card_label, lv_color_hex(ORBITAL_ICE), 0);
    lv_label_set_text(card_label, "");
    lv_obj_align(card_label, LV_ALIGN_TOP_MID, 0, 16);
    lv_obj_t *decline = label(card, "Decline", ORBITAL_CORAL, &lv_font_montserrat_16);
    lv_obj_align(decline, LV_ALIGN_BOTTOM_LEFT, 24, -16);
    lv_obj_add_flag(decline, LV_OBJ_FLAG_CLICKABLE);
    lv_obj_add_event_cb(decline, card_event, LV_EVENT_ALL, NULL);
    lv_obj_t *approve = label(card, "Approve", ORBITAL_CYAN, &lv_font_montserrat_16);
    lv_obj_align(approve, LV_ALIGN_BOTTOM_RIGHT, -24, -16);
    lv_obj_add_flag(approve, LV_OBJ_FLAG_CLICKABLE);
    lv_obj_add_event_cb(approve, card_event, LV_EVENT_ALL, NULL);

    show_screen(SCR_HOME);
    refresh_clock();
    lv_timer_create(anim_cb, 80, NULL);
    esp_lv_adapter_unlock();
}

static int lock_ui(void)
{
    return esp_lv_adapter_lock(40) == ESP_OK;
}

void orbital_ui_set_status(const char *status, const char *caption)
{
    if (!lock_ui()) {
        return;
    }
    if (status && status_label) {
        lv_label_set_text(status_label, status);
    }
    if (caption && user_caption) {
        lv_label_set_text(user_caption, caption);
    }
    if (status && link_label) {
        lv_label_set_text(link_label, "BLE");
    }
    esp_lv_adapter_unlock();
}

void orbital_ui_show_approval(uint16_t card_id, const char *prompt)
{
    (void)card_id;
    const char *text = prompt ? prompt : "Approve?";
    /* A legacy display payload may still start with "1\n". Drop that line. */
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
        esp_lv_adapter_unlock();
    }
}

void orbital_ui_clear_card(void)
{
    approval_visible = 0;
    if (card && lock_ui()) {
        lv_obj_add_flag(card, LV_OBJ_FLAG_HIDDEN);
        esp_lv_adapter_unlock();
    }
}

void orbital_ui_set_bench(const char *text)
{
    orbital_ui_set_status("Bench test", text);
}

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
        if (notify_id) {
            orbital_ui_dismiss_notification(notify_id);
        } else {
            show_screen(SCR_HOME);
        }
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
    case ORBITAL_GESTURE_FLIP_TO_SILENCE:
    case ORBITAL_GESTURE_COVER_TO_SILENCE:
        sprite_state = 0;
        if (status_label) {
            lv_label_set_text(status_label, "Silenced");
        }
        break;
    case ORBITAL_GESTURE_TURN_TO_SCROLL:
        show_screen((current + 1) % 5);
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
    if (user_caption) {
        lv_label_set_text(user_caption, text ? text : "");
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
    if (reply_caption) {
        lv_label_set_text(reply_caption, text ? text : "");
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
    if (notify_badge) {
        lv_label_set_text(notify_badge, unread ? "!" : "");
    }
    esp_lv_adapter_unlock();
}

void orbital_ui_set_media(uint8_t flags, uint8_t volume, uint16_t position_s, uint16_t duration_s, const char *text)
{
    (void)volume;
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
    if (media_progress && duration_s) {
        lv_bar_set_value(media_progress, (position_s * 100) / duration_s, LV_ANIM_OFF);
    }
    if (status_label && (flags & 1)) {
        lv_label_set_text(status_label, "Playing");
    }
    esp_lv_adapter_unlock();
}

void orbital_ui_set_weather(int16_t temp_c, const char *condition)
{
    snprintf(weather_text, sizeof(weather_text), "%d C  %s", (int)temp_c, condition ? condition : "");
}

void orbital_ui_set_battery(uint8_t percent, uint8_t flags)
{
    if (!battery_label || !lock_ui()) {
        return;
    }
    char text[16];
    snprintf(text, sizeof(text), (flags & 1) ? "BAT %u+" : "BAT %u", percent);
    lv_label_set_text(battery_label, text);
    esp_lv_adapter_unlock();
}
