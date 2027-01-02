/*
 * SPDX-FileCopyrightText: 2025 Espressif Systems (Shanghai) CO., LTD
 * SPDX-License-Identifier: LicenseRef-Espressif-Modified-MIT
 *
 * Auto-generated custom device structure definitions
 * DO NOT MODIFY THIS FILE MANUALLY
 *
 * See LICENSE file for details.
 */

#pragma once

#include <stdint.h>
#include <stdbool.h>

// Custom device structure definitions
// These structures are dynamically generated based on YAML configuration

// Structure definition for axp2101_power_manager
typedef struct {
    const char *name;           /*!< Custom device name */
    const char *type;           /*!< Device type: "custom" */
    const char *chip;           /*!< Chip name */
    int8_t       i2c_addr;
    int32_t      frequency;
    uint8_t     peripheral_count;
    const char *peripheral_name;
} dev_custom_axp2101_power_manager_config_t;

// Structure definition for imu_qmi8658
typedef struct {
    const char *name;           /*!< Custom device name */
    const char *type;           /*!< Device type: "custom" */
    const char *chip;           /*!< Chip name */
    int8_t       address;
    uint8_t     peripheral_count;
    const char *peripheral_name;
} dev_custom_imu_qmi8658_config_t;

// Structure definition for rtc_pcf85063
typedef struct {
    const char *name;           /*!< Custom device name */
    const char *type;           /*!< Device type: "custom" */
    const char *chip;           /*!< Chip name */
    int8_t       address;
    uint8_t     peripheral_count;
    const char *peripheral_name;
} dev_custom_rtc_pcf85063_config_t;

// Structure definition for gnss_lc76g
typedef struct {
    const char *name;           /*!< Custom device name */
    const char *type;           /*!< Device type: "custom" */
    const char *chip;           /*!< Chip name */
    int8_t       write_address;
    int8_t       read_address;
    int32_t      frequency;
    uint8_t     peripheral_count;
    const char *peripheral_name;
} dev_custom_gnss_lc76g_config_t;

