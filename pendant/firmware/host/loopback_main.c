/* Host loopback peripheral. Uses the shared firmware control handler. */
#include "orbital_control.h"
#include "gatt_server.h"
#include "battery.h"
#include "pendant_ui.h"
#include "gestures.h"

#include <arpa/inet.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdbool.h>
#include <unistd.h>

static int client_fd = -1;

static void send_frame(uint8_t channel, const uint8_t *payload, uint16_t len)
{
    if (client_fd < 0) {
        return;
    }
    uint8_t header[3] = {channel, (uint8_t)(len & 0xFF), (uint8_t)(len >> 8)};
    write(client_fd, header, 3);
    if (len) {
        write(client_fd, payload, len);
    }
}

void orbital_notify_control(const uint8_t *frame, size_t len) { send_frame(1, frame, (uint16_t)len); }
void orbital_notify_mic(const uint8_t *packet, size_t len) { send_frame(2, packet, (uint16_t)len); }
void orbital_notify_event(uint8_t kind, uint8_t code, uint16_t extra)
{
    uint8_t frame[4] = {kind, code, (uint8_t)(extra & 0xFF), (uint8_t)(extra >> 8)};
    send_frame(4, frame, 4);
}
void orbital_set_battery_bytes(const uint8_t bytes[4]) { send_frame(6, bytes, 4); }
void orbital_set_bench_bytes(const uint8_t bytes[16]) { send_frame(7, bytes, 16); }
bool orbital_gatt_connected(void) { return client_fd >= 0; }

void orbital_battery_read(uint8_t *percent, uint8_t *flags, uint16_t *millivolts)
{
    *percent = 87;
    *flags = 0;
    *millivolts = 3900;
}
void orbital_battery_start(void) {}

void orbital_ui_start(void) {}
void orbital_ui_set_status(const char *status, const char *caption) { (void)status; (void)caption; }
void orbital_ui_show_approval(uint16_t card_id, const char *prompt) { (void)card_id; (void)prompt; }
void orbital_ui_clear_card(void) {}
void orbital_ui_set_bench(const char *text) { (void)text; }
int orbital_ui_approval_visible(void) { return 0; }
void orbital_ui_on_gesture(uint8_t code) { (void)code; }
void orbital_ui_set_time(uint32_t unix_seconds, int16_t tz_offset_min) { (void)unix_seconds; (void)tz_offset_min; }
void orbital_ui_set_user_caption(const char *text) { (void)text; }
void orbital_ui_set_reply_caption(const char *text) { (void)text; }
void orbital_ui_set_sprite(uint8_t state, uint8_t level) { (void)state; (void)level; }
void orbital_ui_show_notification(uint16_t id, const char *text) { (void)id; (void)text; }
void orbital_ui_dismiss_notification(uint16_t id) { (void)id; }
void orbital_ui_set_media(uint8_t flags, uint8_t volume, uint16_t position_s, uint16_t duration_s, const char *text)
{
    (void)flags; (void)volume; (void)position_s; (void)duration_s; (void)text;
}
void orbital_ui_set_weather(int16_t temp_c, const char *condition) { (void)temp_c; (void)condition; }
void orbital_ui_set_battery(uint8_t percent, uint8_t flags) { (void)percent; (void)flags; }
void orbital_ui_note_audio(void) {}
int orbital_ui_dropped_frames(void) { return 0; }
void orbital_gestures_on_touch(int x, int y, int pressed) { (void)x; (void)y; (void)pressed; }
void orbital_gestures_on_swipe(int dx, int dy) { (void)dx; (void)dy; }

int main(int argc, char **argv)
{
    int port = argc > 1 ? atoi(argv[1]) : 17821;
    int server = socket(AF_INET, SOCK_STREAM, 0);
    int yes = 1;
    setsockopt(server, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons((uint16_t)port);
    inet_pton(AF_INET, "127.0.0.1", &addr.sin_addr);
    if (bind(server, (struct sockaddr *)&addr, sizeof(addr)) != 0 || listen(server, 1) != 0) {
        perror("bind");
        return 1;
    }
    client_fd = accept(server, NULL, NULL);
    while (client_fd >= 0) {
        uint8_t header[3];
        if (read(client_fd, header, 3) != 3) {
            break;
        }
        uint16_t len = (uint16_t)(header[1] | (header[2] << 8));
        uint8_t payload[512];
        if (len > sizeof(payload) || read(client_fd, payload, len) != len) {
            break;
        }
        if (header[0] == 1) {
            orbital_control_handle(payload, len);
        } else if (header[0] == 5) {
            orbital_display_handle(payload, len);
        }
    }
    return 0;
}
