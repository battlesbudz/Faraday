#pragma once

#include <stdint.h>

/* First-pass tunable constants. Adjust on the bench; these are not measured. */
#define GESTURE_LIFT_DELTA_G 0.35f
#define GESTURE_TAP_G 1.8f
#define GESTURE_TAP_MAX_MS 180
#define GESTURE_SWIPE_PX 80
#define GESTURE_TURN_DEG 35.0f
#define GESTURE_FLIP_G 0.55f
#define GESTURE_SHAKE_G 2.2f
#define GESTURE_SHAKE_WINDOW_MS 600
#define GESTURE_GLANCE_MS 900
#define GESTURE_COVER_MS 700

void orbital_gestures_start(void);
void orbital_gestures_on_touch(int x, int y, int pressed);
void orbital_gestures_on_swipe(int dx, int dy);
void orbital_gestures_on_imu(float ax, float ay, float az, float gz);
