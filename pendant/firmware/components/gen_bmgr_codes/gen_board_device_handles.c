/*
 * SPDX-FileCopyrightText: 2025 Espressif Systems (Shanghai) CO., LTD
 * SPDX-License-Identifier: LicenseRef-Espressif-Modified-MIT
 *
 * Auto-generated device handle definition file
 * DO NOT MODIFY THIS FILE MANUALLY
 *
 * See LICENSE file for details.
 */

#include <stddef.h>
#include "esp_board_device.h"
#include "dev_audio_codec.h"
#include "dev_button.h"
#include "dev_custom.h"
#include "dev_display_lcd.h"
#include "dev_fs_fat.h"
#include "dev_fs_spiffs.h"
#include "dev_gpio_expander.h"
#include "dev_lcd_touch.h"

// Device handle array
esp_board_device_handle_t g_esp_board_device_handles[] = {
    {
        .next = &g_esp_board_device_handles[1],
        .name = "axp2101_power_manager",
        .chip = "axp2101",
        .type = "custom",
        .device_handle = NULL,
        .init = dev_custom_init,
        .deinit = dev_custom_deinit
    },
    {
        .next = &g_esp_board_device_handles[2],
        .name = "gpio_expander",
        .chip = "tca9554",
        .type = "gpio_expander",
        .device_handle = NULL,
        .init = dev_gpio_expander_init,
        .deinit = dev_gpio_expander_deinit
    },
    {
        .next = &g_esp_board_device_handles[3],
        .name = "button_boot",
        .chip = NULL,
        .type = "button",
        .device_handle = NULL,
        .init = dev_button_init,
        .deinit = dev_button_deinit
    },
    {
        .next = &g_esp_board_device_handles[4],
        .name = "display_lcd",
        .chip = "co5300",
        .type = "display_lcd",
        .device_handle = NULL,
        .init = dev_display_lcd_init,
        .deinit = dev_display_lcd_deinit
    },
    {
        .next = &g_esp_board_device_handles[5],
        .name = "lcd_touch",
        .chip = "cst9217",
        .type = "lcd_touch",
        .device_handle = NULL,
        .init = dev_lcd_touch_init,
        .deinit = dev_lcd_touch_deinit
    },
    {
        .next = &g_esp_board_device_handles[6],
        .name = "audio_dac",
        .chip = "es8311",
        .type = "audio_codec",
        .device_handle = NULL,
        .init = dev_audio_codec_init,
        .deinit = dev_audio_codec_deinit
    },
    {
        .next = &g_esp_board_device_handles[7],
        .name = "audio_adc",
        .chip = "es7210",
        .type = "audio_codec",
        .device_handle = NULL,
        .init = dev_audio_codec_init,
        .deinit = dev_audio_codec_deinit
    },
    {
        .next = &g_esp_board_device_handles[8],
        .name = "fs_spiffs",
        .chip = NULL,
        .type = "fs_spiffs",
        .device_handle = NULL,
        .init = dev_fs_spiffs_init,
        .deinit = dev_fs_spiffs_deinit
    },
    {
        .next = &g_esp_board_device_handles[9],
        .name = "fs_sdcard",
        .chip = NULL,
        .type = "fs_fat",
        .device_handle = NULL,
        .init = dev_fs_fat_init,
        .deinit = dev_fs_fat_deinit
    },
    {
        .next = &g_esp_board_device_handles[10],
        .name = "imu_qmi8658",
        .chip = "qmi8658",
        .type = "custom",
        .device_handle = NULL,
        .init = dev_custom_init,
        .deinit = dev_custom_deinit
    },
    {
        .next = &g_esp_board_device_handles[11],
        .name = "rtc_pcf85063",
        .chip = "pcf85063",
        .type = "custom",
        .device_handle = NULL,
        .init = dev_custom_init,
        .deinit = dev_custom_deinit
    },
    {
        .next = NULL,
        .name = "gnss_lc76g",
        .chip = "lc76g",
        .type = "custom",
        .device_handle = NULL,
        .init = dev_custom_init,
        .deinit = dev_custom_deinit
    },
};
