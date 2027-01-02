#pragma once
#define ESP_OK 0
int esp_lv_adapter_lock(int timeout_ms);
void esp_lv_adapter_unlock(void);
