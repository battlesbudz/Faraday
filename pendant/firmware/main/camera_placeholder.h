#pragma once

/*
 * Future NULLLAB ESP32-S3 CAM link. Not implemented in this round.
 * One wake GPIO from the pendant: GPIO17 on the 8-pin header.
 * Photos travel over Wi-Fi to the phone, not over this BLE audio protocol.
 */
#define ORBITAL_CAMERA_WAKE_GPIO 17

void orbital_camera_placeholder_init(void);
