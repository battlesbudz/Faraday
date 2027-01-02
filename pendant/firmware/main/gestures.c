#include "gestures.h"
#include "gatt_server.h"
#include "orbital_protocol.h"
#include "pendant_ui.h"

#include <math.h>
#include <stdlib.h>
#ifndef ORBITAL_ANDROID
#include "esp_board_device.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
/* qmi8658.h defines M_PI; IDF v6 picolibc already provides it. */
#ifdef M_PI
#undef M_PI
#endif
#include "qmi8658.h"
#else
#include <stdint.h>
int64_t esp_timer_get_time(void);
#endif

#ifndef ORBITAL_ANDROID
static const char *TAG = "gesture";
static qmi8658_dev_t *imu;
#endif
static int64_t last_emit_ms;
static int shake_count;
static int64_t shake_first_ms;
static float last_az = 1.0f;
static int covered_ms;

static int64_t now_ms(void)
{
    return esp_timer_get_time() / 1000;
}

static void emit_gesture(uint8_t code)
{
    int64_t t = now_ms();
    if (t - last_emit_ms < 350) {
        return;
    }
    last_emit_ms = t;
    orbital_notify_event(ORBITAL_EVENT_GESTURE, code, 0);
    orbital_ui_on_gesture(code);
#ifndef ORBITAL_ANDROID
    ESP_LOGI(TAG, "gesture %u", code);
#endif
}

void orbital_gestures_on_touch(int x, int y, int pressed)
{
    (void)y;
    if (!pressed) {
        return;
    }
    if (orbital_ui_approval_visible()) {
        uint8_t code = x < 233 ? ORBITAL_TOUCH_DECLINE : ORBITAL_TOUCH_APPROVE;
        orbital_notify_event(ORBITAL_EVENT_TOUCH, code, 0);
    } else {
        orbital_notify_event(ORBITAL_EVENT_TOUCH, ORBITAL_TOUCH_TAP, 0);
    }
}

void orbital_gestures_on_swipe(int dx, int dy)
{
    if (abs(dx) > abs(dy) && abs(dx) >= GESTURE_SWIPE_PX) {
        emit_gesture(dx < 0 ? ORBITAL_GESTURE_SWIPE_AWAY : ORBITAL_GESTURE_TURN_TO_SCROLL);
    } else if (abs(dy) >= GESTURE_SWIPE_PX) {
        emit_gesture(dy < 0 ? ORBITAL_GESTURE_SWIPE_UP : ORBITAL_GESTURE_SWIPE_DOWN);
    }
}

void orbital_gestures_on_imu(float ax, float ay, float az, float gz)
{
            float mag = sqrtf(ax * ax + ay * ay + az * az);
            if (mag > GESTURE_TAP_G && mag < GESTURE_SHAKE_G) {
                emit_gesture(ORBITAL_GESTURE_TAP_TO_ANSWER);
            }
            if (mag > GESTURE_SHAKE_G) {
                int64_t t = now_ms();
                if (shake_count == 0) {
                    shake_first_ms = t;
                }
                shake_count++;
                if (shake_count >= 2 && t - shake_first_ms <= GESTURE_SHAKE_WINDOW_MS) {
                    emit_gesture(ORBITAL_GESTURE_DOUBLE_SHAKE_UNDO);
                    shake_count = 0;
                }
            }
            if (last_az > GESTURE_FLIP_G && az < -GESTURE_FLIP_G) {
                emit_gesture(ORBITAL_GESTURE_FLIP_TO_SILENCE);
            }
            if (fabsf(az) < 0.25f && mag < 0.45f) {
                covered_ms += 20;
                if (covered_ms >= GESTURE_COVER_MS) {
                    emit_gesture(ORBITAL_GESTURE_COVER_TO_SILENCE);
                    covered_ms = 0;
                }
            } else {
                covered_ms = 0;
            }
            if (last_az < 0.4f && az > 0.7f && mag > 0.8f) {
                emit_gesture(ORBITAL_GESTURE_LIFT_TO_WAKE);
            }
            if (fabsf(gz) > GESTURE_TURN_DEG) {
                emit_gesture(ORBITAL_GESTURE_TURN_TO_SCROLL);
            }
            if (az > 0.75f && mag < 1.2f && last_az < 0.6f) {
                emit_gesture(ORBITAL_GESTURE_GLANCE_CARDS);
            }
            last_az = az;
}

#ifndef ORBITAL_ANDROID
static void imu_task(void *arg)
{
    (void)arg;
    qmi8658_data_t data;
    while (1) {
        if (imu && qmi8658_read_sensor_data(imu, &data) == ESP_OK) {
            orbital_gestures_on_imu(data.accelX, data.accelY, data.accelZ, data.gyroZ);
        }
        vTaskDelay(pdMS_TO_TICKS(20));
    }
}
#endif

void orbital_gestures_start(void)
{
#ifdef ORBITAL_ANDROID
    return;
#else
    void *handle = NULL;
    if (esp_board_device_init("imu_qmi8658") == ESP_OK &&
        esp_board_device_get_handle("imu_qmi8658", &handle) == ESP_OK) {
        imu = handle;
        ESP_LOGI(TAG, "QMI8658 ready");
    } else {
        ESP_LOGW(TAG, "QMI8658 init failed; gesture detection limited to touch");
    }
    xTaskCreate(imu_task, "imu", 4096, NULL, 4, NULL);
#endif
}
