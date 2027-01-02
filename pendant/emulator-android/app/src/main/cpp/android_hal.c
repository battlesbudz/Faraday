#include "amoled_display.h"
#include "esp_lv_adapter.h"
#include "gatt_server.h"
#include "battery.h"
#include "pendant_ui.h"
#include "opus_pipe.h"
#include "orbital_protocol.h"

#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define W 466
#define H 466

static uint16_t fb[W * H];
static pthread_mutex_t ui_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t battery_percent = 87;
static uint8_t battery_flags = 0;
static uint16_t battery_mv = 3900;

typedef struct {
    uint8_t channel;
    uint16_t len;
    uint8_t data[320];
} OutFrame;

static OutFrame outbox[32];
static int out_head;
static int out_tail;
static pthread_mutex_t out_lock = PTHREAD_MUTEX_INITIALIZER;

static int16_t speaker_pcm[ORBITAL_FRAME_SAMPLES];
static int speaker_samples;

static void enqueue(uint8_t channel, const uint8_t *data, uint16_t len)
{
    if (len > sizeof(outbox[0].data)) {
        len = sizeof(outbox[0].data);
    }
    pthread_mutex_lock(&out_lock);
    int next = (out_tail + 1) % 32;
    if (next != out_head) {
        outbox[out_tail].channel = channel;
        outbox[out_tail].len = len;
        memcpy(outbox[out_tail].data, data, len);
        out_tail = next;
    }
    pthread_mutex_unlock(&out_lock);
}

int orbital_android_take_frame(uint8_t *channel, uint8_t *data, uint16_t *len)
{
    pthread_mutex_lock(&out_lock);
    if (out_head == out_tail) {
        pthread_mutex_unlock(&out_lock);
        return 0;
    }
    *channel = outbox[out_head].channel;
    *len = outbox[out_head].len;
    memcpy(data, outbox[out_head].data, *len);
    out_head = (out_head + 1) % 32;
    pthread_mutex_unlock(&out_lock);
    return 1;
}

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
    lv_display_t *disp = lv_display_create(W, H);
    static uint8_t buf[W * 40 * 2];
    lv_display_set_buffers(disp, buf, NULL, sizeof(buf), LV_DISPLAY_RENDER_MODE_PARTIAL);
    lv_display_set_flush_cb(disp, flush_cb);
    return disp;
}

int esp_lv_adapter_lock(int timeout_ms)
{
    (void)timeout_ms;
    pthread_mutex_lock(&ui_lock);
    return 0;
}

void esp_lv_adapter_unlock(void)
{
    pthread_mutex_unlock(&ui_lock);
}

int64_t esp_timer_get_time(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000 + ts.tv_nsec / 1000;
}

void orbital_notify_mic(const uint8_t *packet, size_t len)
{
    enqueue(2, packet, (uint16_t)len);
}

void orbital_notify_event(uint8_t kind, uint8_t code, uint16_t extra)
{
    uint8_t frame[4] = {kind, code, (uint8_t)(extra & 0xFF), (uint8_t)(extra >> 8)};
    enqueue(4, frame, 4);
}

void orbital_notify_control(const uint8_t *frame, size_t len)
{
    enqueue(1, frame, (uint16_t)len);
}

void orbital_set_battery_bytes(const uint8_t bytes[4])
{
    enqueue(6, bytes, 4);
}

void orbital_set_bench_bytes(const uint8_t bytes[16])
{
    enqueue(7, bytes, 16);
}

bool orbital_gatt_connected(void)
{
    return true;
}

void orbital_battery_read(uint8_t *percent, uint8_t *flags, uint16_t *millivolts)
{
    *percent = battery_percent;
    *flags = battery_flags;
    *millivolts = battery_mv;
}

void orbital_battery_start(void) {}

void orbital_android_set_battery(uint8_t percent, uint8_t flags)
{
    battery_percent = percent > 100 ? 100 : percent;
    battery_flags = flags;
    battery_mv = (uint16_t)(3300 + battery_percent * 9);
    uint8_t bytes[4] = {battery_percent, battery_flags, (uint8_t)(battery_mv & 0xFF), (uint8_t)(battery_mv >> 8)};
    orbital_set_battery_bytes(bytes);
    orbital_ui_set_battery(battery_percent, battery_flags);
}

void orbital_speaker_packet(const uint8_t *data, uint16_t len)
{
    if (!orbital_speaker_enabled || len < 10 || data[0] != ORBITAL_AUDIO_MAGIC) {
        return;
    }
    uint16_t opus_len = data[8] | (data[9] << 8);
    if (10 + opus_len > len) {
        return;
    }
    int samples = orbital_opus_decode(data + 10, opus_len, speaker_pcm, ORBITAL_FRAME_SAMPLES);
    speaker_samples = samples > 0 ? samples : 0;
    int peak = 0;
    for (int i = 0; i < speaker_samples; i++) {
        int v = speaker_pcm[i] < 0 ? -speaker_pcm[i] : speaker_pcm[i];
        if (v > peak) {
            peak = v;
        }
    }
    orbital_ui_set_sprite(3, (uint8_t)(peak > 255 ? 255 : peak * 255 / 12000));
}

int orbital_android_take_speaker(int16_t *pcm, int max_samples)
{
    int n = speaker_samples;
    if (n > max_samples) {
        n = max_samples;
    }
    if (n > 0) {
        memcpy(pcm, speaker_pcm, (size_t)n * sizeof(int16_t));
    }
    speaker_samples = 0;
    return n;
}

void orbital_android_copy_fb(uint16_t *dst)
{
    memcpy(dst, fb, sizeof(fb));
}

void orbital_android_tick(void)
{
    lv_tick_inc(16);
    lv_timer_handler();
}
