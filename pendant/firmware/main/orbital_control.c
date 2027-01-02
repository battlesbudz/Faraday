#include "orbital_control.h"
#include "orbital_protocol.h"
#include "gatt_server.h"
#include "pendant_ui.h"
#include "battery.h"

#include <string.h>

volatile bool orbital_mic_enabled;
volatile bool orbital_speaker_enabled;
volatile bool orbital_bench_enabled;
volatile uint32_t orbital_bench_duration_ms;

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

void orbital_control_handle(const uint8_t *data, uint16_t len)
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
            uint32_t unix_seconds = (uint32_t)payload[0] | ((uint32_t)payload[1] << 8) |
                            ((uint32_t)payload[2] << 16) | ((uint32_t)payload[3] << 24);
            int16_t tz = (int16_t)(payload[4] | (payload[5] << 8));
            orbital_ui_set_time(unix_seconds, tz);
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

void orbital_display_handle(const uint8_t *data, uint16_t len)
{
    if (len < 3) {
        return;
    }
    uint8_t screen = data[0];
    uint16_t tlen = data[1] | (data[2] << 8);
    if (3 + tlen > len) {
        return;
    }
    char text[200];
    if (tlen > 199) {
        tlen = 199;
    }
    memcpy(text, data + 3, tlen);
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
}
