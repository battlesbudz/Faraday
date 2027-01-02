#include "opus_pipe.h"
#include "orbital_protocol.h"
#include "esp_log.h"

#if __has_include("opus.h")
#include "opus.h"
#define ORBITAL_HAVE_OPUS 1
#else
#define ORBITAL_HAVE_OPUS 0
#endif

static const char *TAG = "opus";

#if ORBITAL_HAVE_OPUS
static OpusEncoder *encoder;
static OpusDecoder *decoder;
#endif

esp_err_t orbital_opus_init(void)
{
#if ORBITAL_HAVE_OPUS
    int err = 0;
    encoder = opus_encoder_create(ORBITAL_SAMPLE_RATE_HZ, 1, OPUS_APPLICATION_VOIP, &err);
    if (err != OPUS_OK || encoder == NULL) {
        ESP_LOGE(TAG, "encoder create failed %d", err);
        return ESP_FAIL;
    }
    opus_encoder_ctl(encoder, OPUS_SET_BITRATE(ORBITAL_OPUS_BITRATE));
    opus_encoder_ctl(encoder, OPUS_SET_COMPLEXITY(5));
    decoder = opus_decoder_create(ORBITAL_SAMPLE_RATE_HZ, 1, &err);
    if (err != OPUS_OK || decoder == NULL) {
        ESP_LOGE(TAG, "decoder create failed %d", err);
        return ESP_FAIL;
    }
    ESP_LOGI(TAG, "Opus 16 kHz mono %d bit/s ready", ORBITAL_OPUS_BITRATE);
    return ESP_OK;
#else
    ESP_LOGE(TAG, "opus.h missing; add the 78/esp-opus component");
    return ESP_ERR_NOT_SUPPORTED;
#endif
}

int orbital_opus_encode(const int16_t *pcm, uint8_t *out, size_t out_max)
{
#if ORBITAL_HAVE_OPUS
    return opus_encode(encoder, pcm, ORBITAL_FRAME_SAMPLES, out, (opus_int32)out_max);
#else
    (void)pcm;
    (void)out;
    (void)out_max;
    return -1;
#endif
}

int orbital_opus_decode(const uint8_t *opus, size_t opus_len, int16_t *pcm, int max_samples)
{
#if ORBITAL_HAVE_OPUS
    return opus_decode(decoder, opus, (opus_int32)opus_len, pcm, max_samples, 0);
#else
    (void)opus;
    (void)opus_len;
    (void)pcm;
    (void)max_samples;
    return -1;
#endif
}
