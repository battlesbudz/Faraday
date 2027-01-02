# Orbital pendant firmware

ESP-IDF project for the Waveshare ESP32-S3-Touch-AMOLED-1.75.

Display, touch and audio bring-up reuse Waveshare's official example drivers:

- `components/amoled_display` from `examples/common/amoled_display`
- `components/amoled_audio` from `examples/common/amoled_audio`
- `components/bsp_extra` from `examples/esp-idf/05_Spec_Analyzer`

Those files are Apache-2.0 Waveshare/Espressif sources, copied as-is.

Protocol: `../PROTOCOL.md`.
Bench steps: `../BENCH-TEST.md`.

Build (ESP-IDF v6.1.1):

```bash
python -m pip install --upgrade esp-bmgr-assist
idf.py bmgr -b esp32_s3_touch_amoled_1_75
idf.py set-target esp32s3
idf.py build
```

Camera support is not included. GPIO17 is reserved for a later wake wire.
Hardware behaviour is unproven until the board is flashed.
