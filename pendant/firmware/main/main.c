#include <string.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "nvs_flash.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "bsp_board_extra.h"
#include "orbital_protocol.h"
#include "gatt_server.h"
#include "opus_pipe.h"
#include "gestures.h"
#include "pendant_ui.h"
#include "battery.h"
#include "camera_placeholder.h"

static const char *TAG = "orbital";

static uint16_t mic_seq;
static int64_t stream_started_ms;
static uint32_t mic_bytes;
static uint32_t mic_packets;
static uint16_t longest_gap_ms;
static int64_t last_packet_ms;

static int64_t now_ms(void)
{
    return esp_timer_get_time() / 1000;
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
    int16_t pcm[ORBITAL_FRAME_SAMPLES];
    int samples = orbital_opus_decode(data + 10, opus_len, pcm, ORBITAL_FRAME_SAMPLES);
    if (samples <= 0) {
        return;
    }
    /* Playback path on this board is stereo; duplicate the mono frame. */
    int16_t stereo[ORBITAL_FRAME_SAMPLES * 2];
    for (int i = 0; i < samples; i++) {
        stereo[i * 2] = pcm[i];
        stereo[i * 2 + 1] = pcm[i];
    }
    size_t written = 0;
    bsp_extra_i2s_write(stereo, samples * 2 * sizeof(int16_t), &written, 40);
}

static void mic_task(void *arg)
{
    (void)arg;
    int16_t stereo[ORBITAL_FRAME_SAMPLES * 2];
    int16_t mono[ORBITAL_FRAME_SAMPLES];
    uint8_t opus[160];
    uint8_t packet[10 + 160];
    while (1) {
        if (!orbital_mic_enabled || !orbital_gatt_connected()) {
            vTaskDelay(pdMS_TO_TICKS(20));
            continue;
        }
        size_t bytes_read = 0;
        if (bsp_extra_i2s_read(stereo, sizeof(stereo), &bytes_read, 40) != ESP_OK) {
            continue;
        }
        for (int i = 0; i < ORBITAL_FRAME_SAMPLES; i++) {
            mono[i] = (int16_t)(((int)stereo[i * 2] + (int)stereo[i * 2 + 1]) / 2);
        }
        int encoded = orbital_opus_encode(mono, opus, sizeof(opus));
        if (encoded <= 0) {
            continue;
        }
        int64_t t = now_ms();
        if (stream_started_ms == 0) {
            stream_started_ms = t;
        }
        if (last_packet_ms != 0) {
            int gap = (int)(t - last_packet_ms);
            if (gap > longest_gap_ms) {
                longest_gap_ms = (uint16_t)gap;
            }
        }
        last_packet_ms = t;
        uint32_t ts = (uint32_t)(t - stream_started_ms);
        packet[0] = ORBITAL_AUDIO_MAGIC;
        packet[1] = 0;
        packet[2] = mic_seq & 0xFF;
        packet[3] = mic_seq >> 8;
        packet[4] = ts & 0xFF;
        packet[5] = (ts >> 8) & 0xFF;
        packet[6] = (ts >> 16) & 0xFF;
        packet[7] = (ts >> 24) & 0xFF;
        packet[8] = encoded & 0xFF;
        packet[9] = encoded >> 8;
        memcpy(packet + 10, opus, encoded);
        orbital_notify_mic(packet, 10 + encoded);
        mic_seq++;
        mic_bytes += 10 + encoded;
        mic_packets++;

        if (orbital_bench_enabled) {
            uint32_t elapsed = ts ? ts : 1;
            uint16_t kbps = (uint16_t)((mic_bytes * 8ULL) / elapsed);
            uint8_t bench[16] = {
                elapsed & 0xFF, (elapsed >> 8) & 0xFF, (elapsed >> 16) & 0xFF, (elapsed >> 24) & 0xFF,
                mic_bytes & 0xFF, (mic_bytes >> 8) & 0xFF, (mic_bytes >> 16) & 0xFF, (mic_bytes >> 24) & 0xFF,
                mic_packets & 0xFF, (mic_packets >> 8) & 0xFF, (mic_packets >> 16) & 0xFF, (mic_packets >> 24) & 0xFF,
                longest_gap_ms & 0xFF, longest_gap_ms >> 8,
                kbps & 0xFF, kbps >> 8,
            };
            if ((mic_packets % 25) == 0) {
                orbital_set_bench_bytes(bench);
                ESP_LOGI(TAG, "bench elapsed_ms=%u bytes=%u packets=%u kbps=%u longest_gap_ms=%u",
                         elapsed, mic_bytes, mic_packets, kbps, longest_gap_ms);
            }
            if (orbital_bench_duration_ms && elapsed >= orbital_bench_duration_ms) {
                ESP_LOGI(TAG, "bench complete kbps=%u longest_gap_ms=%u pass=%s",
                         kbps, longest_gap_ms,
                         (kbps >= 75 && longest_gap_ms <= 100) ? "yes" : "no");
                orbital_bench_enabled = false;
                orbital_mic_enabled = false;
            }
        }
    }
}

void app_main(void)
{
    ESP_ERROR_CHECK(nvs_flash_init());
    orbital_camera_placeholder_init();
    orbital_ui_start();
    if (bsp_extra_codec_init() != ESP_OK) {
        ESP_LOGE(TAG, "Waveshare audio init failed");
    }
    if (orbital_opus_init() != ESP_OK) {
        ESP_LOGE(TAG, "Opus init failed");
    }
    orbital_battery_start();
    orbital_gestures_start();
    orbital_gatt_start();
    xTaskCreate(mic_task, "mic", 8192, NULL, 6, NULL);
    ESP_LOGI(TAG, "Orbital pendant firmware started; hardware audio/BLE is unproven until the bench");
}
