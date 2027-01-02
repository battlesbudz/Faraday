/*
 * SPDX-FileCopyrightText: 2025 Espressif Systems (Shanghai) CO., LTD
 * SPDX-License-Identifier: LicenseRef-Espressif-Modified-MIT
 *
 * Auto-generated device configuration file
 * DO NOT MODIFY THIS FILE MANUALLY
 *
 * See LICENSE file for details.
 */

#include <stdlib.h>
#include "esp_board_device.h"
#include "dev_audio_codec.h"
#include "dev_button.h"
#include "dev_custom.h"
#include "dev_display_lcd.h"
#include "dev_fs_fat.h"
#include "dev_fs_spiffs.h"
#include "dev_gpio_expander.h"
#include "dev_lcd_touch.h"
#include "driver/i2c_master.h"
#include "driver/sdmmc_host.h"
#include "sdmmc_cmd.h"
#include "gen_board_device_custom.h"

// Device configuration structures
const static dev_custom_axp2101_power_manager_config_t esp_bmgr_axp2101_power_manager_cfg = {
    .name = "axp2101_power_manager",
    .type = "custom",
    .chip = "axp2101",
    .i2c_addr = 52,
    .frequency = 400000,
    .peripheral_count = 1,
    .peripheral_name = "i2c_master",
};

const static dev_io_expander_config_t esp_bmgr_gpio_expander_cfg = {
    .name = "gpio_expander",
    .type = "gpio_expander",
    .chip = "tca9554",
    .i2c_name = "i2c_master",
    .i2c_addr_count = 1,
    .i2c_addr = {64},
    .max_pins = 8,
    .gpio_mapping_enabled = false,
    .gpio_start_io_num = -1,
    .output_io_mask = 0,
    .output_io_level_mask = 0,
    .enable_mode_set = false,
    .output_io_mode_mask = 0,
    .io_pullup_mask = 0,
    .io_pulldown_mask = 0,
    .input_io_mask = 16,
};

const static dev_button_config_t esp_bmgr_button_boot_cfg = {
    .sub_type = "gpio",
    .button_timing_cfg = {
        .long_press_time = 2000,
        .short_press_time = 100,
    },
    .events_cfg = {
        .enabled_events = {
            .press_down = 1,
            .press_up = 1,
            .single_click = 1,
            .double_click = 1,
            .multi_click = 0,
            .long_press_start = 1,
            .long_press_hold = 0,
            .long_press_up = 1,
            .press_repeat = 0,
            .press_repeat_done = 0,
            .press_end = 0,
        },
    },
    .sub_cfg = {
        .gpio = {
            .gpio_name = "gpio_boot",
            .active_level = 0,
            .enable_power_save = false,
            .disable_pull = false,
        },
    },
    .name = "button_boot",
};

const static dev_display_lcd_config_t esp_bmgr_display_lcd_cfg = {
    .name = "display_lcd",
    .chip = "co5300",
    .sub_type = "spi",
    .lcd_width = 466,
    .lcd_height = 466,
    .swap_xy = false,
    .mirror_x = false,
    .mirror_y = false,
    .need_reset = true,
    .invert_color = false,
    .rgb_ele_order = LCD_RGB_ELEMENT_ORDER_RGB,
    .data_endian = LCD_RGB_DATA_ENDIAN_BIG,
    .bits_per_pixel = 16,
    .frame_format = DEV_DISPLAY_LCD_FRAME_FORMAT_RGB565_BE,
    .sub_cfg = {
        .spi = {
            .spi_name = "spi_display",
            .panel_config = {
                .reset_gpio_num = 39,
                .rgb_ele_order = LCD_RGB_ELEMENT_ORDER_RGB,
                .data_endian = LCD_RGB_DATA_ENDIAN_BIG,
                .bits_per_pixel = 16,
                .flags = {
                    .reset_active_high = false,
                },
                .vendor_config = NULL,
            },
            .io_spi_config = {
                .cs_gpio_num = 12,
                .dc_gpio_num = -1,
                .spi_mode = 0,
                .pclk_hz = 40000000,
                .trans_queue_depth = 10,
                .lcd_cmd_bits = 32,
                .lcd_param_bits = 8,
                .cs_ena_pretrans = 0,
                .cs_ena_posttrans = 0,
                .flags = {
                    .dc_high_on_cmd = false,
                    .dc_low_on_data = false,
                    .dc_low_on_param = false,
                    .octal_mode = false,
                    .quad_mode = true,
                    .sio_mode = false,
                    .lsb_first = false,
                    .cs_high_active = false,
                    .psram_dma_direct = false,
                },
            },
        },
    },
};

const static dev_lcd_touch_config_t esp_bmgr_lcd_touch_cfg = {
    .name = "lcd_touch",
    .chip = "cst9217",
    .type = "lcd_touch",
    .sub_type = "i2c",
    .touch_config = {
        .x_max = 466,
        .y_max = 466,
        .rst_gpio_num = 40,
        .int_gpio_num = 11,
        .levels = {
            .reset = 0,
            .interrupt = 0,
        },
        .flags = {
            .swap_xy = false,
            .mirror_x = true,
            .mirror_y = true,
        },
        .process_coordinates = NULL,
        .interrupt_callback = NULL,
        .user_data = NULL,
        .driver_data = NULL,
    },
    .sub_cfg = {
        .i2c = {
            .i2c_name = "i2c_master",
            .i2c_addr_count = 1,
            .i2c_addr = {0xb4, 0x00, 0x00, 0x00},
            .io_i2c_config = {
                .dev_addr = 0,
                .control_phase_bytes = 1,
                .dc_bit_offset = 0,
                .lcd_cmd_bits = 8,
                .lcd_param_bits = 0,
                .scl_speed_hz = 400000,
                .flags = {
                    .dc_low_on_data = false,
                    .disable_control_phase = true,
                },
                .transaction_timeout_ms = 0,
            },
        },
    },
};

const static dev_audio_codec_config_t esp_bmgr_audio_dac_cfg = {
    .name = "audio_dac",
    .chip = "es8311",
    .type = "audio_codec",
    .data_if_type = 0,
    .adc_enabled = false,
    .dac_enabled = true,
    .pa_peripheral = {
        .name = "gpio_pa_control",
        .port = 46,
    },
    .reset_peripheral = {
        .name = NULL,
        .port = -1,
    },
    .i2c_cfg = {
        .name = "i2c_master",
        .port = 1,
        .address = 48,
        .frequency = 100000,
    },
    .i2s_cfg = {
        .name = "i2s_audio_out",
        .port = 1,
        .clk_src = 0,
        .tx_aux_out_io = -1,
        .tx_aux_out_line = 0,
        .tx_aux_out_invert = false,
    },
    .adc_data_cfg = {
        .periph_name = NULL,
        .sample_rate_hz = 0,
        .max_store_buf_size = 0,
        .conv_frame_size = 0,
        .conv_mode = 0,
        .format = 0,
        .pattern_num = 0,
        .cfg_mode = 0,
        .cfg = {
            .single_unit = {
                .unit_id = 0,
                .atten = 0,
                .bit_width = 0,
                .channel_id = {},
            },
        },
    },
    .codec_sys_cfg = {
        .is_master = false,
        .no_mclk = false,
    },
    .codec_adc_cfg = {
        .digital_mic = false,
        .label = "",
    },
    .codec_dac_cfg = {
        .ref_enable = false,
        .ref_dac_ch = 0,
        .real_adc_data_ch = 0,
    },
    .codec_pa_cfg = {
        .pa_pin = 46,
        .pa_active_low = false,
        .hw_gain = {
            .pa_gain = 0.0,
        },
    },
    .codec_reset_cfg = {
        .reset_pin = -1,
        .reset_active_low = true,
    },
    .codec_int_cfg = {
        .int_pin = -1,
        .int_active_high = false,
    },
    .metadata = NULL,
    .metadata_size = 0,
};

const static dev_audio_codec_config_t esp_bmgr_audio_adc_cfg = {
    .name = "audio_adc",
    .chip = "es7210",
    .type = "audio_codec",
    .data_if_type = 0,
    .adc_enabled = true,
    .dac_enabled = false,
    .pa_peripheral = {
        .name = NULL,
        .port = -1,
    },
    .reset_peripheral = {
        .name = NULL,
        .port = -1,
    },
    .i2c_cfg = {
        .name = "i2c_master",
        .port = 1,
        .address = 128,
        .frequency = 100000,
    },
    .i2s_cfg = {
        .name = "i2s_audio_in",
        .port = 1,
        .clk_src = 0,
        .tx_aux_out_io = -1,
        .tx_aux_out_line = 0,
        .tx_aux_out_invert = false,
    },
    .adc_data_cfg = {
        .periph_name = NULL,
        .sample_rate_hz = 0,
        .max_store_buf_size = 0,
        .conv_frame_size = 0,
        .conv_mode = 0,
        .format = 0,
        .pattern_num = 0,
        .cfg_mode = 0,
        .cfg = {
            .single_unit = {
                .unit_id = 0,
                .atten = 0,
                .bit_width = 0,
                .channel_id = {},
            },
        },
    },
    .codec_sys_cfg = {
        .is_master = false,
        .no_mclk = false,
    },
    .codec_adc_cfg = {
        .digital_mic = false,
        .label = "FL,FR,RE,NA",
    },
    .codec_dac_cfg = {
        .ref_enable = false,
        .ref_dac_ch = 0,
        .real_adc_data_ch = 0,
    },
    .codec_pa_cfg = {
        .pa_pin = -1,
        .pa_active_low = true,
        .hw_gain = {
            .pa_gain = 0.0,
        },
    },
    .codec_reset_cfg = {
        .reset_pin = -1,
        .reset_active_low = true,
    },
    .codec_int_cfg = {
        .int_pin = -1,
        .int_active_high = false,
    },
    .metadata = NULL,
    .metadata_size = 0,
};

const static dev_fs_spiffs_config_t esp_bmgr_fs_spiffs_cfg = {
    .name = "fs_spiffs",
    .base_path = "/spiffs",
    .partition_label = "storage",
    .max_files = 2,
    .format_if_mount_failed = false,
};

const static dev_fs_fat_config_t esp_bmgr_fs_sdcard_cfg = {
    .name = "fs_sdcard",
    .mount_point = "/sdcard",
    .frequency = SDMMC_FREQ_DEFAULT,
    .vfs_config = {
        .format_if_mount_failed = false,
        .max_files = 5,
        .allocation_unit_size = 16384,
    },
    .sub_type = "sdmmc",
    .sub_cfg = {
        .sdmmc = {
            .slot = SDMMC_HOST_SLOT_1,
            .bus_width = 1,
            .slot_flags = 0,
            .pins = {
                .clk = 2,
                .cmd = 1,
                .d0 = 3,
                .d1 = -1,
                .d2 = -1,
                .d3 = -1,
                .d4 = -1,
                .d5 = -1,
                .d6 = -1,
                .d7 = -1,
                .cd = -1,
                .wp = -1,
            },
            .ldo_chan_id = -1,
        },
    },
};

const static dev_custom_imu_qmi8658_config_t esp_bmgr_imu_qmi8658_cfg = {
    .name = "imu_qmi8658",
    .type = "custom",
    .chip = "qmi8658",
    .address = 107,
    .peripheral_count = 1,
    .peripheral_name = "i2c_master",
};

const static dev_custom_rtc_pcf85063_config_t esp_bmgr_rtc_pcf85063_cfg = {
    .name = "rtc_pcf85063",
    .type = "custom",
    .chip = "pcf85063",
    .address = 81,
    .peripheral_count = 1,
    .peripheral_name = "i2c_master",
};

const static dev_custom_gnss_lc76g_config_t esp_bmgr_gnss_lc76g_cfg = {
    .name = "gnss_lc76g",
    .type = "custom",
    .chip = "lc76g",
    .write_address = 80,
    .read_address = 84,
    .frequency = 100000,
    .peripheral_count = 1,
    .peripheral_name = "i2c_master",
};

// Device descriptor array
static const char* esp_bmgr_audio_adc_deps[] = {
    "audio_dac",
};

const esp_board_device_desc_t g_esp_board_devices[] = {
    {
        .next = &g_esp_board_devices[1],
        .name = "axp2101_power_manager",
        .chip = "axp2101",
        .type = "custom",
        .sub_type = NULL,
        .cfg = &esp_bmgr_axp2101_power_manager_cfg,
        .cfg_size = sizeof(esp_bmgr_axp2101_power_manager_cfg),
        .init_skip = false,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[2],
        .name = "gpio_expander",
        .chip = "tca9554",
        .type = "gpio_expander",
        .sub_type = NULL,
        .cfg = &esp_bmgr_gpio_expander_cfg,
        .cfg_size = sizeof(esp_bmgr_gpio_expander_cfg),
        .init_skip = false,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[3],
        .name = "button_boot",
        .chip = NULL,
        .type = "button",
        .sub_type = "gpio",
        .cfg = &esp_bmgr_button_boot_cfg,
        .cfg_size = sizeof(esp_bmgr_button_boot_cfg),
        .init_skip = false,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[4],
        .name = "display_lcd",
        .chip = "co5300",
        .type = "display_lcd",
        .sub_type = "spi",
        .cfg = &esp_bmgr_display_lcd_cfg,
        .cfg_size = sizeof(esp_bmgr_display_lcd_cfg),
        .init_skip = false,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[5],
        .name = "lcd_touch",
        .chip = "cst9217",
        .type = "lcd_touch",
        .sub_type = "i2c",
        .cfg = &esp_bmgr_lcd_touch_cfg,
        .cfg_size = sizeof(esp_bmgr_lcd_touch_cfg),
        .init_skip = false,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[6],
        .name = "audio_dac",
        .chip = "es8311",
        .type = "audio_codec",
        .sub_type = NULL,
        .cfg = &esp_bmgr_audio_dac_cfg,
        .cfg_size = sizeof(esp_bmgr_audio_dac_cfg),
        .init_skip = false,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[7],
        .name = "audio_adc",
        .chip = "es7210",
        .type = "audio_codec",
        .sub_type = NULL,
        .cfg = &esp_bmgr_audio_adc_cfg,
        .cfg_size = sizeof(esp_bmgr_audio_adc_cfg),
        .init_skip = false,
        .depends_on = esp_bmgr_audio_adc_deps,
        .depends_on_num = 1,
    },
    {
        .next = &g_esp_board_devices[8],
        .name = "fs_spiffs",
        .chip = NULL,
        .type = "fs_spiffs",
        .sub_type = NULL,
        .cfg = &esp_bmgr_fs_spiffs_cfg,
        .cfg_size = sizeof(esp_bmgr_fs_spiffs_cfg),
        .init_skip = true,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[9],
        .name = "fs_sdcard",
        .chip = NULL,
        .type = "fs_fat",
        .sub_type = "sdmmc",
        .cfg = &esp_bmgr_fs_sdcard_cfg,
        .cfg_size = sizeof(esp_bmgr_fs_sdcard_cfg),
        .init_skip = true,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[10],
        .name = "imu_qmi8658",
        .chip = "qmi8658",
        .type = "custom",
        .sub_type = NULL,
        .cfg = &esp_bmgr_imu_qmi8658_cfg,
        .cfg_size = sizeof(esp_bmgr_imu_qmi8658_cfg),
        .init_skip = true,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = &g_esp_board_devices[11],
        .name = "rtc_pcf85063",
        .chip = "pcf85063",
        .type = "custom",
        .sub_type = NULL,
        .cfg = &esp_bmgr_rtc_pcf85063_cfg,
        .cfg_size = sizeof(esp_bmgr_rtc_pcf85063_cfg),
        .init_skip = true,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
    {
        .next = NULL,
        .name = "gnss_lc76g",
        .chip = "lc76g",
        .type = "custom",
        .sub_type = NULL,
        .cfg = &esp_bmgr_gnss_lc76g_cfg,
        .cfg_size = sizeof(esp_bmgr_gnss_lc76g_cfg),
        .init_skip = true,
        .depends_on = NULL,
        .depends_on_num = 0,
    },
};
