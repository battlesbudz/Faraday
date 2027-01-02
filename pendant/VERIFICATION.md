# Orbital pendant verification

Nothing in this file was measured on the Waveshare board. The hardware has not
arrived. Numbers below come from an ESP-IDF build, a desktop LVGL render, and an
Espressif QEMU run with the display, touch, IMU, power chip, audio codecs and
BLE radio stubbed or skipped.

## What was built

The pendant UI is a round 466x466 LVGL 9.4 interface: watch face, Faraday wisp
sprite, captions, notifications, music controls, and a six-app launcher. The
phone sends time, captions, notifications, media state and weather over GATT
protocol version 2. Audio tasks stay at priority 6. The sprite timer skips a
frame when a mic packet was produced in the last 25 ms.

Desktop screenshots, rendered with the same `pendant_ui.c` used by the firmware:

- `pendant/docs/screenshots/home.png`
- `pendant/docs/screenshots/captions.png`
- `pendant/docs/screenshots/notifications.png`
- `pendant/docs/screenshots/music.png`
- `pendant/docs/screenshots/apps.png`
- `pendant/docs/screenshots/approval.png`

## Static budget

Measured with `idf.py size` on the shipping ESP32-S3 build after the UI revamp.

| Item | Measured | Budget | Margin |
| --- | --- | --- | --- |
| DIRAM static | 152,790 bytes of 341,760 | 220,000 bytes | 67,210 bytes under the budget |
| Flash image | 1,594,416 bytes | 3,000,000 bytes | 1,405,584 bytes |
| App partition | 8 MiB | image must fit | about 81% of the partition free |

`pendant/firmware/check_budget.py` fails the build check when DIRAM static use
exceeds 220,000 bytes or the flash image exceeds 3,000,000 bytes. The DIRAM
ceiling leaves the remaining internal RAM for NimBLE, Opus state, task stacks
and I2S DMA buffers, which are allocated at runtime and are not in the static
DIRAM total.

PSRAM is 8 MB and is not part of the static `idf.py size` report. The LVGL
adapter places its 466x50 double buffers in PSRAM.

## Emulator

Espressif QEMU `esp-develop-9.2.2-20261109` booted the shipping image far enough
to detect 8 MB of octal PSRAM, then stopped in CO5300 panel setup. QEMU does not
emulate that panel, the touch controller, the IMU, the AXP2101, or the audio
codecs.

A separate QEMU build (`ORBITAL_QEMU=1`) stubs the display flush, skips codec
init, feeds a fake 20 ms mic frame into Opus, and drives sprite, caption,
notification and screen changes. That build also skips NimBLE: starting the
controller in this QEMU image panics with `LoadStorePIFAddrError` during
`BLE_INIT`. The shipping firmware still starts NimBLE.

Stress result from that QEMU build, about 10 seconds:

| Measurement | Result |
| --- | --- |
| Minimum free internal heap | 221,367 bytes |
| Minimum free PSRAM | 8,285,920 bytes |
| Largest free internal block | 172,032 bytes |
| Longest Opus frame gap | 49 ms |
| Sprite frames dropped while audio was active | 99 |
| QEMU stress task stack high-water mark | 2,368 |

The 49 ms gap is under the 100 ms bench limit, but it was measured without BLE
notification cost. Dropped sprite frames show the UI yielding while the fake
audio path is active. Task stack high-water marks for the mic task were not
printed in this run. The mic task stack was raised from 8 KiB to 32 KiB after
an earlier QEMU panic at the first Opus encode.

## Published comparisons

These are other people's measurements, not results from this pendant.

- Espressif LVGL 9.6 on ESP32-S3 at 240 MHz kept a compact UI near the display
  refresh rate, with LVGL CPU in the tens of percent:
  https://docs.espressif.com/projects/esp-gsp/master/guide/performance/index.html
- Waveshare's LVGL performance note says buffer size and 240 MHz dominate frame
  rate, and that a buffer under 10% of the screen hurts badly:
  https://files.waveshare.com/wiki/common/Performance.pdf
  This firmware uses a 50-line partial buffer, about 11% of 466 lines.
- A Waveshare ESP32-S3 AMOLED LVGL example reports about 30-40 FPS in partial
  mode and about 60 FPS in direct mode:
  https://deepwiki.com/waveshareteam/ESP32-S3-Touch-AMOLED-2.06/8.4-memory-management-and-performance
- Espressif's ESP-ADF design note budgets about 50 KB internal RAM for BLE-only
  and about 8 KB for a reference I2S stream:
  https://docs.espressif.com/projects/esp-adf/en/release-v2.x/design-guide/design-considerations.html
- Espressif documents NimBLE as the smaller BLE host, with its own FreeRTOS
  thread:
  https://docs.espressif.com/projects/esp-idf/en/stable/esp32s3/api-reference/bluetooth/nimble/index.html
- Espressif QEMU ESP32-S3 PSRAM options, including octal `-m 8M`:
  https://github.com/espressif/esp-toolchain-docs/blob/main/qemu/esp32s3/README.md

Opus CPU on this exact 16 kHz mono, complexity 5 configuration was not found as
a published Espressif table. The QEMU run only shows that encode kept a sub-50 ms
frame gap when BLE was not involved.

## Verdicts

| Risk | Verdict |
| --- | --- |
| Firmware links for ESP32-S3 and stays inside the static budget | Proven by build |
| UI screens, sprite frames, approval card text | Proven by desktop LVGL render |
| UI, sprite updates and Opus encode can run together without exhausting heap | Proven in QEMU, with display and BLE stubbed |
| NimBLE plus the real radio | Unproven until the board. QEMU panicked in `BLE_INIT` |
| CO5300, touch, IMU, battery, mics and speaker | Unproven until the board |
| 75 kbit/s and no gap over 100 ms for 10 minutes | Unproven until the pocket test |
| LVGL and Opus fitting the CPU budget | Supported by the published ESP32-S3 LVGL and audio notes, not measured here |

## Orbital Emulator

The emulator app compiles the pendant LVGL UI, gesture detector, shared control
handler and Opus codec through the Android NDK. It listens on `127.0.0.1:17820`
with the TCP framing in `pendant/PROTOCOL.md`. The Faraday pendant setting
"Connect to the emulator on this phone" switches the phone link from BLE to that
loopback. BLE remains the default.

A host build of the shared control handler answered a protocol hello over
loopback, and the pendant module unit test `FirmwareLoopbackTest` read protocol
version 2 from that reply. The emulator unit tests passed, and the debug APK
built. None of this measures the real radio, the real sensors, or the physical
fit of the pendant.

## What the pocket test still must prove

The 10-minute pocket test in `pendant/BENCH-TEST.md` still has to show sustained
mic throughput of at least 75 kbit/s and no inter-packet gap over 100 ms, with
the phone in a pocket. It also has to show that the watch face, captions and
approval taps work on the real panel while that stream is running.
