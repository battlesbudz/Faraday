#include <jni.h>
#include <stdint.h>
#include <string.h>

#include "orbital_control.h"
#include "opus_pipe.h"
#include "gestures.h"
#include "pendant_ui.h"
#include "gatt_server.h"
#include "orbital_protocol.h"

void orbital_android_copy_fb(uint16_t *dst);
void orbital_android_tick(void);
int orbital_android_take_frame(uint8_t *channel, uint8_t *data, uint16_t *len);
int orbital_android_take_speaker(int16_t *pcm, int max_samples);
void orbital_android_set_battery(uint8_t percent, uint8_t flags);
void orbital_speaker_packet(const uint8_t *data, uint16_t len);

static uint16_t mic_seq;
static uint32_t mic_bytes;
static uint32_t mic_packets;
static uint16_t longest_gap_ms;
static int64_t last_packet_ms;
static int64_t stream_started_ms;

int64_t esp_timer_get_time(void);

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_start(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    orbital_ui_start();
    orbital_opus_init();
    orbital_gestures_start();
    orbital_android_set_battery(87, 0);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_tick(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    orbital_android_tick();
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_copyFrame(JNIEnv *env, jclass cls, jshortArray out)
{
    (void)cls;
    jshort *dst = (*env)->GetShortArrayElements(env, out, NULL);
    orbital_android_copy_fb((uint16_t *)dst);
    (*env)->ReleaseShortArrayElements(env, out, dst, 0);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_control(JNIEnv *env, jclass cls, jbyteArray payload)
{
    (void)cls;
    jsize len = (*env)->GetArrayLength(env, payload);
    jbyte *data = (*env)->GetByteArrayElements(env, payload, NULL);
    orbital_control_handle((const uint8_t *)data, (uint16_t)len);
    (*env)->ReleaseByteArrayElements(env, payload, data, JNI_ABORT);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_display(JNIEnv *env, jclass cls, jbyteArray payload)
{
    (void)cls;
    jsize len = (*env)->GetArrayLength(env, payload);
    jbyte *data = (*env)->GetByteArrayElements(env, payload, NULL);
    orbital_display_handle((const uint8_t *)data, (uint16_t)len);
    (*env)->ReleaseByteArrayElements(env, payload, data, JNI_ABORT);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_speaker(JNIEnv *env, jclass cls, jbyteArray payload)
{
    (void)cls;
    jsize len = (*env)->GetArrayLength(env, payload);
    jbyte *data = (*env)->GetByteArrayElements(env, payload, NULL);
    orbital_speaker_packet((const uint8_t *)data, (uint16_t)len);
    (*env)->ReleaseByteArrayElements(env, payload, data, JNI_ABORT);
}

JNIEXPORT jint JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_takeSpeaker(JNIEnv *env, jclass cls, jshortArray out)
{
    (void)cls;
    jshort *pcm = (*env)->GetShortArrayElements(env, out, NULL);
    int n = orbital_android_take_speaker((int16_t *)pcm, 320);
    (*env)->ReleaseShortArrayElements(env, out, pcm, 0);
    return n;
}

JNIEXPORT jbyteArray JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_encodeMic(JNIEnv *env, jclass cls, jshortArray pcm)
{
    (void)cls;
    if (!orbital_mic_enabled) {
        return NULL;
    }
    jshort *samples = (*env)->GetShortArrayElements(env, pcm, NULL);
    uint8_t opus[160];
    int encoded = orbital_opus_encode((const int16_t *)samples, opus, sizeof(opus));
    (*env)->ReleaseShortArrayElements(env, pcm, samples, JNI_ABORT);
    if (encoded <= 0) {
        return NULL;
    }
    int64_t now = esp_timer_get_time() / 1000;
    if (stream_started_ms == 0) {
        stream_started_ms = now;
    }
    if (last_packet_ms != 0) {
        int gap = (int)(now - last_packet_ms);
        if (gap > longest_gap_ms) {
            longest_gap_ms = (uint16_t)gap;
        }
    }
    last_packet_ms = now;
    uint32_t ts = (uint32_t)(now - stream_started_ms);
    uint8_t packet[10 + 160];
    packet[0] = ORBITAL_AUDIO_MAGIC;
    packet[1] = 0;
    packet[2] = mic_seq & 0xFF;
    packet[3] = mic_seq >> 8;
    packet[4] = ts & 0xFF;
    packet[5] = (ts >> 8) & 0xFF;
    packet[6] = (ts >> 16) & 0xFF;
    packet[7] = (ts >> 24) & 0xFF;
    packet[8] = encoded & 0xFF;
    packet[9] = encoded >> 8;
    memcpy(packet + 10, opus, (size_t)encoded);
    mic_seq++;
    mic_bytes += 10 + encoded;
    mic_packets++;
    orbital_ui_note_audio();
    if (orbital_bench_enabled && (mic_packets % 25) == 0) {
        uint32_t elapsed = ts ? ts : 1;
        uint16_t kbps = (uint16_t)((mic_bytes * 8ULL) / elapsed);
        uint8_t bench[16] = {
            elapsed & 0xFF, (elapsed >> 8) & 0xFF, (elapsed >> 16) & 0xFF, (elapsed >> 24) & 0xFF,
            mic_bytes & 0xFF, (mic_bytes >> 8) & 0xFF, (mic_bytes >> 16) & 0xFF, (mic_bytes >> 24) & 0xFF,
            mic_packets & 0xFF, (mic_packets >> 8) & 0xFF, (mic_packets >> 16) & 0xFF, (mic_packets >> 24) & 0xFF,
            longest_gap_ms & 0xFF, longest_gap_ms >> 8,
            kbps & 0xFF, kbps >> 8,
        };
        orbital_set_bench_bytes(bench);
    }
    jbyteArray out = (*env)->NewByteArray(env, 10 + encoded);
    (*env)->SetByteArrayRegion(env, out, 0, 10 + encoded, (const jbyte *)packet);
    return out;
}

JNIEXPORT jint JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_takeFrame(JNIEnv *env, jclass cls, jbyteArray out)
{
    (void)cls;
    uint8_t channel = 0;
    uint16_t len = 0;
    uint8_t data[320];
    if (!orbital_android_take_frame(&channel, data, &len)) {
        return -1;
    }
    jbyte *dst = (*env)->GetByteArrayElements(env, out, NULL);
    dst[0] = (jbyte)channel;
    dst[1] = (jbyte)(len & 0xFF);
    dst[2] = (jbyte)(len >> 8);
    memcpy(dst + 3, data, len);
    (*env)->ReleaseByteArrayElements(env, out, dst, 0);
    return len;
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_touch(JNIEnv *env, jclass cls, jint x, jint y, jboolean pressed)
{
    (void)env;
    (void)cls;
    orbital_gestures_on_touch(x, y, pressed ? 1 : 0);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_swipe(JNIEnv *env, jclass cls, jint dx, jint dy)
{
    (void)env;
    (void)cls;
    orbital_gestures_on_swipe(dx, dy);
    orbital_ui_on_gesture(dy < 0 ? 0x04 : 0x05);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_imu(JNIEnv *env, jclass cls, jfloat ax, jfloat ay, jfloat az, jfloat gz)
{
    (void)env;
    (void)cls;
    orbital_gestures_on_imu(ax, ay, az, gz);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_battery(JNIEnv *env, jclass cls, jint percent)
{
    (void)env;
    (void)cls;
    uint8_t flags = percent <= 15 ? 0 : 0;
    orbital_android_set_battery((uint8_t)percent, flags);
}

JNIEXPORT void JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_syncClock(JNIEnv *env, jclass cls, jint unixSeconds, jint tzMinutes)
{
    (void)env;
    (void)cls;
    orbital_ui_set_time((uint32_t)unixSeconds, (int16_t)tzMinutes);
}

JNIEXPORT jint JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_longestGap(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    return longest_gap_ms;
}

JNIEXPORT jint JNICALL Java_com_battlesbudz_orbital_emulator_NativeFirmware_micBytes(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    return (jint)mic_bytes;
}
