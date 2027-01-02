#include "battery.h"
#include "gatt_server.h"
#include "pendant_ui.h"

#include "esp_board_device.h"
#include "esp_board_periph.h"
#include "esp_log.h"
#include "driver/i2c_master.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "gen_board_device_custom.h"

static const char *TAG = "battery";
static i2c_master_dev_handle_t pmu;
static uint8_t last_percent;
static uint8_t last_flags;
static uint16_t last_mv = 3700;

static esp_err_t read_reg(uint8_t reg, uint8_t *out, size_t len)
{
    return i2c_master_transmit_receive(pmu, &reg, 1, out, len, 100);
}

void orbital_battery_read(uint8_t *percent, uint8_t *flags, uint16_t *millivolts)
{
    *percent = last_percent;
    *flags = last_flags;
    *millivolts = last_mv;
}

static void battery_task(void *arg)
{
    (void)arg;
    while (1) {
        if (pmu) {
            uint8_t pct = 0, status = 0, v[2] = {0};
            if (read_reg(0xA4, &pct, 1) == ESP_OK) {
                last_percent = pct > 100 ? 100 : pct;
            }
            if (read_reg(0x00, &status, 1) == ESP_OK) {
                last_flags = 0;
                if (status & 0x20) {
                    last_flags |= 0x02; /* VBUS */
                }
                if (status & 0x04) {
                    last_flags |= 0x01; /* charging, first-pass mask */
                }
            }
            if (read_reg(0x34, v, 2) == ESP_OK) {
                last_mv = (uint16_t)(((v[0] & 0x1F) << 8) | v[1]);
            }
            uint8_t bytes[4] = {last_percent, last_flags, (uint8_t)(last_mv & 0xFF), (uint8_t)(last_mv >> 8)};
            orbital_set_battery_bytes(bytes);
            orbital_ui_set_battery(last_percent, last_flags);
        }
        vTaskDelay(pdMS_TO_TICKS(5000));
    }
}

void orbital_battery_start(void)
{
    void *config = NULL;
    if (esp_board_device_get_config("axp2101_power_manager", &config) != ESP_OK) {
        ESP_LOGW(TAG, "AXP2101 config missing");
        return;
    }
    const dev_custom_axp2101_power_manager_config_t *pmu_cfg = config;
    void *handle = NULL;
    if (esp_board_periph_get_handle(pmu_cfg->peripheral_name, &handle) != ESP_OK) {
        /* Display/touch already brought the shared I2C bus up in most boots. */
        if (esp_board_device_init("axp2101_power_manager") == ESP_OK) {
            esp_board_periph_get_handle(pmu_cfg->peripheral_name, &handle);
        }
    }
    if (!handle) {
        ESP_LOGW(TAG, "I2C bus for AXP2101 unavailable");
        return;
    }
    i2c_device_config_t dev = {
        .dev_addr_length = I2C_ADDR_BIT_LEN_7,
        .device_address = pmu_cfg->i2c_addr,
        .scl_speed_hz = pmu_cfg->frequency,
    };
    if (i2c_master_bus_add_device(handle, &dev, &pmu) != ESP_OK) {
        ESP_LOGW(TAG, "AXP2101 device add failed");
        pmu = NULL;
        return;
    }
    xTaskCreate(battery_task, "battery", 3072, NULL, 3, NULL);
}
