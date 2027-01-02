# Orbital pendant bench test

Nothing in this file has been run on hardware. Firmware compile and host tests
are the only verification so far. Treat every radio and audio number as unproven
until the pocket test finishes.

## What you need

- Waveshare ESP32-S3-Touch-AMOLED-1.75-B (cased)
- USB-C cable
- ESP-IDF **v6.1.1** (Waveshare examples for this board)
- A phone running a Faraday build that includes the pendant module
- Serial monitor at 2 000 000 baud if you use the Waveshare default console, or 115200 if you change it

## Flash the board

1. Install ESP-IDF v6.1.1 and open a shell with `export.sh` sourced.
2. From the repository root:

```bash
cd pendant/firmware
# Board Manager needs the non-C 1.75 definition.
python -m pip install --upgrade esp-bmgr-assist
idf.py bmgr -b esp32_s3_touch_amoled_1_75
idf.py set-target esp32s3
idf.py build
idf.py -p PORT flash monitor
```

Replace `PORT` with the USB serial device (`/dev/ttyACM0` on many Linux hosts).

3. Confirm the round display shows `Orbital` / `Waiting for phone`.
4. Confirm serial logs `Orbital pendant firmware started`.

If the board still has factory firmware, flashing this image replaces it. Keep a
copy of the Waveshare factory package if you want to restore the out-of-box demo.

## Connect Faraday

1. Grant Bluetooth scan and connect when Faraday asks.
2. Open pendant controls and scan. The advertised name starts with `Orbital`.
3. Wait until the link reports connected and a battery percent appears.

These steps are unproven until a phone build with the pendant module is installed.
This branch was compiled and unit-tested; no APK was produced.

## Ten-minute pocket test

Pass criteria, measured on the phone:

- duration: 10 minutes
- sustained GATT payload throughput: **at least 75 kbit/s**
- longest gap between mic packets: **no more than 100 ms**

Steps:

1. Start a voice session only if you also want the audio path; the bench meter
   itself only needs the BLE link.
2. On the phone, start **pendant bench mode**. Faraday sends Enter Bench with
   duration 600 000 ms and starts the mic stream.
3. Put the phone in a pocket. Leave the pendant outside or on a table as you
   would wear it. Do not cover the phone antenna with metal.
4. Wait 10 minutes. Watch serial logs for `bench elapsed_ms=... kbps=... longest_gap_ms=...`.
5. Read the phone meter: throughput, packet count, longest gap.

**Pass:** phone throughput ≥ 75 kbit/s **and** longest gap ≤ 100 ms for the full
10 minutes.

**Fail:** throughput under 75 kbit/s, any gap over 100 ms, or a disconnect.

The pendant also logs its own kbps and longest gap. Prefer the phone numbers:
they include Android scheduling and pocket attenuation.

## After the radio test

These checks are also unproven until hardware:

- Speak into the pendant and confirm Faraday hears you.
- Play a spoken reply and confirm the pendant speaker plays it.
- Try the nine gestures and the approve/decline card.
- Confirm battery percent changes while charging.

## Camera

Do not attach the camera board for this test. GPIO17 is reserved as a future
wake line. Photos are planned over Wi-Fi later.
