#include "camera_placeholder.h"
#include "driver/gpio.h"
#include "esp_log.h"

void orbital_camera_placeholder_init(void)
{
    gpio_config_t io = {
        .pin_bit_mask = 1ULL << ORBITAL_CAMERA_WAKE_GPIO,
        .mode = GPIO_MODE_OUTPUT,
        .pull_up_en = GPIO_PULLUP_DISABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    gpio_config(&io);
    gpio_set_level(ORBITAL_CAMERA_WAKE_GPIO, 0);
    ESP_LOGI("camera", "Camera wake GPIO%d reserved; camera support is not in this firmware",
             ORBITAL_CAMERA_WAKE_GPIO);
}
