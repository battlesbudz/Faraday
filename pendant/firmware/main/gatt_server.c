#include "gatt_server.h"
#include "orbital_protocol.h"
#include "pendant_ui.h"
#include "battery.h"

#include <string.h>
#include "esp_log.h"
#include "nvs_flash.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"

static const char *TAG = "gatt";

volatile bool orbital_mic_enabled;
volatile bool orbital_speaker_enabled;
volatile bool orbital_bench_enabled;
volatile uint32_t orbital_bench_duration_ms;

static uint16_t conn_handle = BLE_HS_CONN_HANDLE_NONE;
static uint16_t mic_handle, control_handle, event_handle, battery_handle, bench_handle;
static uint8_t battery_bytes[4] = {0, 0, 0, 0};
static uint8_t bench_bytes[16];
static uint8_t own_addr_type;

static const ble_uuid128_t uuid_svc = BLE_UUID128_INIT(ORBITAL_UUID_SERVICE);
static const ble_uuid128_t uuid_control = BLE_UUID128_INIT(ORBITAL_UUID_CONTROL);
static const ble_uuid128_t uuid_mic = BLE_UUID128_INIT(ORBITAL_UUID_MIC);
static const ble_uuid128_t uuid_speaker = BLE_UUID128_INIT(ORBITAL_UUID_SPEAKER);
static const ble_uuid128_t uuid_event = BLE_UUID128_INIT(ORBITAL_UUID_EVENT);
static const ble_uuid128_t uuid_display = BLE_UUID128_INIT(ORBITAL_UUID_DISPLAY);
static const ble_uuid128_t uuid_battery = BLE_UUID128_INIT(ORBITAL_UUID_BATTERY);
static const ble_uuid128_t uuid_bench = BLE_UUID128_INIT(ORBITAL_UUID_BENCH);

void orbital_speaker_packet(const uint8_t *data, uint16_t len);

static int append_read(struct os_mbuf *om, const void *data, uint16_t len)
{
    return os_mbuf_append(om, data, len) == 0 ? 0 : BLE_ATT_ERR_INSUFFICIENT_RES;
}

static void send_control(uint8_t opcode, const uint8_t *payload, uint8_t length)
{
    uint8_t frame[2 + 255];
    frame[0] = opcode;
    frame[1] = length;
    if (length && payload) {
        memcpy(frame + 2, payload, length);
    }
    orbital_notify_control(frame, 2 + length);
}

static void handle_control(const uint8_t *data, uint16_t len)
{
    if (len < 2) {
        return;
    }
    uint8_t opcode = data[0];
    uint8_t plen = data[1];
    if (len < 2 + plen) {
        return;
    }
    const uint8_t *payload = data + 2;
    switch (opcode) {
    case ORBITAL_OP_HELLO: {
        uint8_t ack[5] = {ORBITAL_PROTOCOL_VERSION, 0, 1, ORBITAL_CAPS & 0xFF, (ORBITAL_CAPS >> 8) & 0xFF};
        send_control(ORBITAL_OP_HELLO_ACK, ack, sizeof(ack));
        break;
    }
    case ORBITAL_OP_START_MIC:
        orbital_mic_enabled = true;
        break;
    case ORBITAL_OP_STOP_MIC:
        orbital_mic_enabled = false;
        break;
    case ORBITAL_OP_START_SPEAKER:
        orbital_speaker_enabled = true;
        break;
    case ORBITAL_OP_STOP_SPEAKER:
        orbital_speaker_enabled = false;
        break;
    case ORBITAL_OP_ENTER_BENCH:
        orbital_bench_enabled = true;
        orbital_mic_enabled = true;
        if (plen >= 4) {
            orbital_bench_duration_ms = (uint32_t)payload[0] | ((uint32_t)payload[1] << 8) |
                                        ((uint32_t)payload[2] << 16) | ((uint32_t)payload[3] << 24);
        } else {
            orbital_bench_duration_ms = 600000;
        }
        orbital_ui_set_status("Bench test", "Streaming microphone");
        break;
    case ORBITAL_OP_LEAVE_BENCH:
        orbital_bench_enabled = false;
        break;
    case ORBITAL_OP_REQUEST_BATTERY: {
        uint8_t percent, flags;
        uint16_t mv;
        orbital_battery_read(&percent, &flags, &mv);
        battery_bytes[0] = percent;
        battery_bytes[1] = flags;
        battery_bytes[2] = mv & 0xFF;
        battery_bytes[3] = mv >> 8;
        orbital_notify_event(ORBITAL_EVENT_BATTERY, percent, mv);
        break;
    }
    case ORBITAL_OP_SET_CAPTION: {
        char text[181];
        uint8_t n = plen > 180 ? 180 : plen;
        memcpy(text, payload, n);
        text[n] = 0;
        orbital_ui_set_status(NULL, text);
        break;
    }
    case ORBITAL_OP_SET_STATUS: {
        char text[81];
        uint8_t n = plen > 80 ? 80 : plen;
        memcpy(text, payload, n);
        text[n] = 0;
        orbital_ui_set_status(text, NULL);
        break;
    }
    case ORBITAL_OP_SHOW_APPROVAL: {
        if (plen < 2) {
            break;
        }
        uint16_t card = payload[0] | (payload[1] << 8);
        char prompt[161];
        uint8_t n = (uint8_t)(plen - 2);
        if (n > 160) {
            n = 160;
        }
        memcpy(prompt, payload + 2, n);
        prompt[n] = 0;
        orbital_ui_show_approval(card, prompt);
        break;
    }
    case ORBITAL_OP_CLEAR_CARD:
        orbital_ui_clear_card();
        break;
    case ORBITAL_OP_SET_TIME:
        if (plen >= 6) {
            uint32_t unix = (uint32_t)payload[0] | ((uint32_t)payload[1] << 8) |
                            ((uint32_t)payload[2] << 16) | ((uint32_t)payload[3] << 24);
            int16_t tz = (int16_t)(payload[4] | (payload[5] << 8));
            orbital_ui_set_time(unix, tz);
        }
        break;
    case ORBITAL_OP_USER_CAPTION:
    case ORBITAL_OP_REPLY_CAPTION:
    case ORBITAL_OP_NOTIFICATION:
    case ORBITAL_OP_WEATHER:
    case ORBITAL_OP_MEDIA_STATE: {
        char text[181];
        uint8_t n = plen > 180 ? 180 : plen;
        const uint8_t *body = payload;
        uint8_t body_len = n;
        if (opcode == ORBITAL_OP_NOTIFICATION && plen >= 2) {
            body = payload + 2;
            body_len = (uint8_t)(plen - 2);
        } else if (opcode == ORBITAL_OP_WEATHER && plen >= 2) {
            body = payload + 2;
            body_len = (uint8_t)(plen - 2);
        } else if (opcode == ORBITAL_OP_MEDIA_STATE && plen >= 6) {
            body = payload + 6;
            body_len = (uint8_t)(plen - 6);
        }
        if (body_len > 180) {
            body_len = 180;
        }
        memcpy(text, body, body_len);
        text[body_len] = 0;
        if (opcode == ORBITAL_OP_USER_CAPTION) {
            orbital_ui_set_user_caption(text);
        } else if (opcode == ORBITAL_OP_REPLY_CAPTION) {
            orbital_ui_set_reply_caption(text);
        } else if (opcode == ORBITAL_OP_NOTIFICATION) {
            uint16_t id = payload[0] | (payload[1] << 8);
            orbital_ui_show_notification(id, text);
        } else if (opcode == ORBITAL_OP_WEATHER) {
            int16_t temp = (int16_t)(payload[0] | (payload[1] << 8));
            orbital_ui_set_weather(temp, text);
        } else {
            orbital_ui_set_media(payload[0], payload[1],
                                 (uint16_t)(payload[2] | (payload[3] << 8)),
                                 (uint16_t)(payload[4] | (payload[5] << 8)), text);
        }
        break;
    }
    case ORBITAL_OP_SPRITE:
        if (plen >= 2) {
            orbital_ui_set_sprite(payload[0], payload[1]);
        }
        break;
    case ORBITAL_OP_DISMISS_NOTIFICATION:
        if (plen >= 2) {
            orbital_ui_dismiss_notification((uint16_t)(payload[0] | (payload[1] << 8)));
        }
        break;
    case ORBITAL_OP_FIND_PHONE_ACK:
        orbital_ui_set_status("Phone", "Found");
        break;
    default:
        send_control(ORBITAL_OP_ERROR, (const uint8_t *)"opcode", 6);
        break;
    }
    uint8_t state[3] = {orbital_mic_enabled, orbital_speaker_enabled, orbital_bench_enabled};
    send_control(ORBITAL_OP_STREAM_STATE, state, 3);
}

static int gatt_access(uint16_t conn, uint16_t attr, struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    const ble_uuid_t *uuid = ctxt->chr->uuid;
    (void)conn;
    (void)attr;
    (void)arg;
    if (ble_uuid_cmp(uuid, &uuid_control.u) == 0) {
        if (ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
            uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
            uint8_t buf[257];
            if (len > sizeof(buf)) {
                return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
            }
            ble_hs_mbuf_to_flat(ctxt->om, buf, sizeof(buf), NULL);
            handle_control(buf, len);
        }
        return 0;
    }
    if (ble_uuid_cmp(uuid, &uuid_speaker.u) == 0 && ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
        uint8_t buf[256];
        if (len > sizeof(buf)) {
            return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        }
        ble_hs_mbuf_to_flat(ctxt->om, buf, sizeof(buf), NULL);
        orbital_speaker_packet(buf, len);
        return 0;
    }
    if (ble_uuid_cmp(uuid, &uuid_display.u) == 0 && ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
        uint8_t buf[256];
        if (len < 3 || len > sizeof(buf)) {
            return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        }
        ble_hs_mbuf_to_flat(ctxt->om, buf, sizeof(buf), NULL);
        uint8_t screen = buf[0];
        uint16_t tlen = buf[1] | (buf[2] << 8);
        if (3 + tlen > len) {
            return BLE_ATT_ERR_INVALID_ATTR_VALUE_LEN;
        }
        char text[200];
        if (tlen > 199) {
            tlen = 199;
        }
        memcpy(text, buf + 3, tlen);
        text[tlen] = 0;
        if (screen == ORBITAL_SCREEN_BENCH) {
            orbital_ui_set_bench(text);
        } else if (screen == ORBITAL_SCREEN_APPROVAL) {
            char *prompt = text;
            char *nl = strchr(text, '\n');
            if (nl && text[0] >= '0' && text[0] <= '9') {
                prompt = nl + 1;
            }
            orbital_ui_show_approval(0, prompt);
        } else {
            orbital_ui_set_status("Faraday", text);
        }
        return 0;
    }
    if (ble_uuid_cmp(uuid, &uuid_battery.u) == 0) {
        return append_read(ctxt->om, battery_bytes, sizeof(battery_bytes));
    }
    if (ble_uuid_cmp(uuid, &uuid_bench.u) == 0) {
        return append_read(ctxt->om, bench_bytes, sizeof(bench_bytes));
    }
    return 0;
}

static const struct ble_gatt_svc_def gatt_svcs[] = {
    {
        .type = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid = &uuid_svc.u,
        .characteristics = (struct ble_gatt_chr_def[]){
            {.uuid = &uuid_control.u, .access_cb = gatt_access, .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_NOTIFY, .val_handle = &control_handle},
            {.uuid = &uuid_mic.u, .access_cb = gatt_access, .flags = BLE_GATT_CHR_F_NOTIFY, .val_handle = &mic_handle},
            {.uuid = &uuid_speaker.u, .access_cb = gatt_access, .flags = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_NO_RSP},
            {.uuid = &uuid_event.u, .access_cb = gatt_access, .flags = BLE_GATT_CHR_F_NOTIFY, .val_handle = &event_handle},
            {.uuid = &uuid_display.u, .access_cb = gatt_access, .flags = BLE_GATT_CHR_F_WRITE},
            {.uuid = &uuid_battery.u, .access_cb = gatt_access, .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_NOTIFY, .val_handle = &battery_handle},
            {.uuid = &uuid_bench.u, .access_cb = gatt_access, .flags = BLE_GATT_CHR_F_READ | BLE_GATT_CHR_F_NOTIFY, .val_handle = &bench_handle},
            {0},
        },
    },
    {0},
};

static int gap_event(struct ble_gap_event *event, void *arg)
{
    (void)arg;
    switch (event->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (event->connect.status == 0) {
            conn_handle = event->connect.conn_handle;
            ESP_LOGI(TAG, "connected");
        } else {
            ble_gap_adv_start(own_addr_type, NULL, BLE_HS_FOREVER, &(struct ble_gap_adv_params){.conn_mode = BLE_GAP_CONN_MODE_UND, .disc_mode = BLE_GAP_DISC_MODE_GEN}, gap_event, NULL);
        }
        return 0;
    case BLE_GAP_EVENT_DISCONNECT:
        conn_handle = BLE_HS_CONN_HANDLE_NONE;
        orbital_mic_enabled = false;
        orbital_speaker_enabled = false;
        ESP_LOGI(TAG, "disconnected");
        ble_gap_adv_start(own_addr_type, NULL, BLE_HS_FOREVER, &(struct ble_gap_adv_params){.conn_mode = BLE_GAP_CONN_MODE_UND, .disc_mode = BLE_GAP_DISC_MODE_GEN}, gap_event, NULL);
        return 0;
    case BLE_GAP_EVENT_MTU:
        ESP_LOGI(TAG, "mtu %d", event->mtu.value);
        return 0;
    default:
        return 0;
    }
}

static void advertise(void)
{
    struct ble_hs_adv_fields fields = {0};
    fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    fields.name = (uint8_t *)"Orbital";
    fields.name_len = 7;
    fields.name_is_complete = 1;
    fields.uuids128 = (ble_uuid128_t *)&uuid_svc;
    fields.num_uuids128 = 1;
    fields.uuids128_is_complete = 1;
    ble_gap_adv_set_fields(&fields);
    struct ble_gap_adv_params params = {
        .conn_mode = BLE_GAP_CONN_MODE_UND,
        .disc_mode = BLE_GAP_DISC_MODE_GEN,
    };
    ble_gap_adv_start(own_addr_type, NULL, BLE_HS_FOREVER, &params, gap_event, NULL);
}

static void on_sync(void)
{
    ble_hs_id_infer_auto(0, &own_addr_type);
    advertise();
}

static void host_task(void *param)
{
    (void)param;
    nimble_port_run();
    nimble_port_freertos_deinit();
}

void orbital_gatt_start(void)
{
    nimble_port_init();
    ble_svc_gap_init();
    ble_svc_gatt_init();
    ble_gatts_count_cfg(gatt_svcs);
    ble_gatts_add_svcs(gatt_svcs);
    ble_svc_gap_device_name_set("Orbital");
    ble_hs_cfg.sync_cb = on_sync;
    nimble_port_freertos_init(host_task);
}

bool orbital_gatt_connected(void)
{
    return conn_handle != BLE_HS_CONN_HANDLE_NONE;
}

static void notify(uint16_t handle, const uint8_t *data, size_t len)
{
    if (conn_handle == BLE_HS_CONN_HANDLE_NONE) {
        return;
    }
    struct os_mbuf *om = ble_hs_mbuf_from_flat(data, len);
    if (om) {
        ble_gatts_notify_custom(conn_handle, handle, om);
    }
}

void orbital_notify_mic(const uint8_t *packet, size_t len)
{
    notify(mic_handle, packet, len);
}

void orbital_notify_event(uint8_t kind, uint8_t code, uint16_t extra)
{
    uint8_t frame[4] = {kind, code, extra & 0xFF, extra >> 8};
    notify(event_handle, frame, sizeof(frame));
}

void orbital_notify_control(const uint8_t *frame, size_t len)
{
    notify(control_handle, frame, len);
}

void orbital_set_battery_bytes(const uint8_t bytes[4])
{
    memcpy(battery_bytes, bytes, 4);
    notify(battery_handle, battery_bytes, 4);
}

void orbital_set_bench_bytes(const uint8_t bytes[16])
{
    memcpy(bench_bytes, bytes, 16);
    notify(bench_handle, bench_bytes, 16);
}
