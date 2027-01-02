# Pendant UI third-party sources

Only permissive licenses are used. No GPL, LGPL, AGPL, or unlicensed code or assets were copied.

## Chosen design

The watch face is adapted from the LVGL smartwatch demo. That demo is the official round-watch UI for LVGL: a black circular face, large split hour and minute, a date, and colored rim arcs, with swipe navigation. It was written for round displays and later moved from `lvgl/lvgl` to `lvgl/lv_demos`.

The music controls use the play, pause, previous, and next images from the LVGL music demo, which already ships in the LVGL 9.4 tree used by this firmware.

## Sources considered

| Source | License | Why it was or was not chosen |
| --- | --- | --- |
| LVGL smartwatch demo, `lvgl/lv_demos` `src/smartwatch`, originally `lvgl/lvgl` commit `c4bd86a` | MIT | Chosen. Official round watch face, swipe navigation, music and notification screens. Recommended size is 384x384, so the layout was scaled to 466x466. |
| LVGL music demo, `lvgl/lvgl` 9.4 `demos/music` | MIT | Chosen for the music control images only. The full demo is a rectangular player, not a watch face. |
| LVGL widgets demo | MIT | Not chosen. It is a desktop-style widget gallery, not a round watch. |
| Waveshare `ESP32-S3-Touch-AMOLED-1.75` examples, including `02_lvgl_demo_v9` and `03_esp-brookesia` | Apache-2.0 | Not chosen as the visual base. The LVGL example is a benchmark. Brookesia is a phone-style launcher and would pull a large framework onto a pendant. Board drivers from this Apache-2.0 tree were already reused earlier and are unchanged here. |
| ESP-Brookesia | Apache-2.0 | Not chosen. Phone UI framework, heavier than this pendant needs. |
| `charliejgallo/ESP32S3_AmoledOS` | MIT | Not chosen. Rich watch firmware, but built for the rectangular 368x448 AMOLED 1.8 board. |
| `linquant/jnkwatch` | Apache-2.0 | Considered. Round 466x466 LVGL watch with notifications, but a small unproven project compared with the LVGL demo. |
| `Normansrule/luxor-watch` | MIT, Inter font SIL OFL 1.1 | Considered. Round launcher and music screens. Not chosen because the LVGL smartwatch demo is the official round reference. Inter itself is used only as the source for fonts generated here. |
| `keylimesoda/movado-watch-esp32s3` | MIT | Not chosen. The face imitates a Movado dial, which is a third-party trade dress, and the firmware is not LVGL. |

## What was reused

- `pendant/firmware/main/pendant_ui.c`: watch-face structure adapted from `lv_demo_smartwatch.c` — black circular face, split hour and minute, date, and twelve rim arcs. Modified for the 466x466 pendant, Faraday sprite, battery, Bluetooth, and notification badge. The demo's Lottie files, rainbow background image, 164 px masked digits, and health/sports screens were not copied.
- `pendant/firmware/main/ui_assets/orbital_music_btn_*.c`: play, pause, previous, and next images copied from LVGL 9.4 `demos/music/assets`, renamed, and compiled without the demo guard.
- `pendant/licenses/LVGL-MIT.txt`: LVGL MIT license text.

## Attribution

LVGL and the smartwatch and music demos are Copyright (c) 2025 LVGL Kft, MIT license. See `pendant/licenses/LVGL-MIT.txt`.

Inter, used to generate `orbital_font_*.c`, is licensed under the SIL Open Font License 1.1. The generated bitmap fonts are build outputs of that font.
