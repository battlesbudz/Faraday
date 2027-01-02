# Orbital pendant GATT protocol (version 2)

This document is the contract for the three implementations:

- `pendant/firmware` — ESP-IDF peripheral on the Waveshare ESP32-S3-Touch-AMOLED-1.75
- `pendant/android` — Faraday Bluetooth module (central)
- `pendant/simulator` — software peripheral that speaks the same bytes

Nothing in this file has been measured on hardware. Throughput, gap, PHY and
interval numbers are bench targets, not verified results.

## Roles and radio

The pendant is a Bluetooth Low Energy GATT **peripheral**. The phone is the
**central**. The ESP32-S3 has Bluetooth LE only: no Classic, no A2DP/HFP, no
LE Audio isochronous channels. Audio travels as a custom GATT stream of Opus
frames.

Advertised local name prefix: `Orbital`.
The peripheral includes the 128-bit service UUID in the advertising packet.

## UUIDs

| Role | UUID |
| --- | --- |
| Service | `6f726269-7461-4c00-a001-00000000f001` |
| Control (Write + Notify) | `6f726269-7461-4c00-a001-00000000f002` |
| Mic uplink (Notify) | `6f726269-7461-4c00-a001-00000000f003` |
| Speaker downlink (Write Without Response) | `6f726269-7461-4c00-a001-00000000f004` |
| Event (Notify) | `6f726269-7461-4c00-a001-00000000f005` |
| Display (Write) | `6f726269-7461-4c00-a001-00000000f006` |
| Battery (Read + Notify) | `6f726269-7461-4c00-a001-00000000f007` |
| Bench (Read + Notify) | `6f726269-7461-4c00-a001-00000000f008` |
| CCCD | `00002902-0000-1000-8000-00805f9b34fb` |

The client enables notifications on Control, Mic uplink, Event, Battery and Bench
after connecting. It requests ATT MTU 517 and connection priority HIGH
(11.25–15 ms) when the platform allows it.

## Byte order

All multi-byte integers are little-endian.

## Audio

| Field | Value |
| --- | --- |
| Codec | Opus |
| Sample rate | 16 000 Hz |
| Channels | 1 (mono) |
| Frame duration | 20 ms (320 samples) |
| Target bitrate | 24 000 bit/s CBR |
| PCM format after decode | signed 16-bit little-endian |

A 20 ms frame at 24 kbps is about 60 bytes of Opus. One frame fits in a single
notification or write-without-response once the ATT MTU is at least 73
(10-byte header + 60-byte payload + 3-byte ATT header).

### Audio packet (Mic uplink and Speaker downlink)

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 1 | Magic `0xA1` |
| 1 | 1 | Flags. Bit 0 = end of utterance. Bit 1 = packet-loss concealment hint. Other bits reserved, must be 0. |
| 2 | 2 | Sequence, wrapping `uint16` |
| 4 | 4 | Timestamp, milliseconds since stream start |
| 8 | 2 | Opus payload length |
| 10 | N | Opus payload |

The receiver measures the gap as the host monotonic interval between consecutive
accepted mic packets. A gap longer than 100 ms fails the bench test.

## Control opcodes (phone → pendant, Control characteristic)

Each control write is `opcode:u8 | length:u8 | payload[length]`.

| Opcode | Name | Payload |
| --- | --- | --- |
| `0x01` | Hello | `protocol_version:u8` (1 or 2) |
| `0x02` | Start mic stream | empty |
| `0x03` | Stop mic stream | empty |
| `0x04` | Start speaker stream | empty |
| `0x05` | Stop speaker stream | empty |
| `0x06` | Enter bench mode | `duration_ms:u32` (600 000 for the 10-minute pocket test) |
| `0x07` | Leave bench mode | empty |
| `0x08` | Request battery | empty |
| `0x09` | Set caption | UTF-8 text, max 180 bytes |
| `0x0A` | Show approval card | `card_id:u16` then UTF-8 prompt, max 160 bytes |
| `0x0B` | Clear card | empty |
| `0x0C` | Set status | UTF-8 text, max 80 bytes |
| `0x10` | Set time | `unix_seconds:u32`, `tz_offset_min:i16` |
| `0x11` | User caption | UTF-8 speech text, max 180 bytes |
| `0x12` | Reply caption | UTF-8 spoken reply, max 180 bytes |
| `0x13` | Sprite state | `state:u8`, `level:u8`. State: 0 idle, 1 listen, 2 think, 3 talk |
| `0x14` | Notification | `id:u16`, then UTF-8 `title\nbody`, max 180 bytes |
| `0x15` | Dismiss notification | `id:u16` |
| `0x16` | Media state | `flags:u8` (bit 0 playing), `volume:u8`, `position_s:u16`, `duration_s:u16`, then UTF-8 `title\nartist` |
| `0x17` | Weather | `temp_c:i16`, then UTF-8 condition, max 40 bytes |
| `0x18` | Find-phone ack | empty |

Control notifications use the same framing with pendant → phone opcodes:

| Opcode | Name | Payload |
| --- | --- | --- |
| `0x81` | Hello ack | `protocol_version:u8`, `firmware_major:u8`, `firmware_minor:u8`, `caps:u16` |
| `0x82` | Stream state | `mic:u8`, `speaker:u8`, `bench:u8` (0/1) |
| `0x83` | Error | `code:u8`, UTF-8 message |

Capability bits in Hello ack: bit 0 mic, bit 1 speaker, bit 2 touch, bit 3 IMU,
bit 4 battery, bit 5 bench, bit 6 display, bit 7 UI v2 (captions, notifications,
media, weather, apps). Camera is **not** advertised. GPIO17 is reserved as a
future camera wake line.

Approval cards use the control opcode only. The display characteristic must not
prepend a card id to the prompt. Clear card (`0x0B`) is sent when the approval
ends.

## Event characteristic (pendant → phone)

`kind:u8 | code:u8 | extra:u16`

| kind | Meaning | code |
| --- | --- | --- |
| `0x01` | Gesture | see gesture table |
| `0x02` | Touch | `0x01` tap, `0x02` approve, `0x03` decline |
| `0x03` | Battery | percent 0–100 in `code`; `extra` millivolts |
| `0x04` | Bench tick | unused; live stats also live on the Bench characteristic |
| `0x05` | Media command | `0x01` play/pause, `0x02` next, `0x03` previous, `0x04` volume up, `0x05` volume down |
| `0x06` | Notification dismiss | `extra` is the notification id |
| `0x07` | Find phone | unused |
| `0x08` | App command | `code` is the app id |

### Gestures

| code | Name | First-pass detection (tunable) |
| --- | --- | --- |
| `0x01` | Lift to Wake | accel magnitude rises through `LIFT_DELTA_G` after being near 1 g face-down/flat, then settles |
| `0x02` | Tap to Answer | short accel spike `TAP_G` with duration under `TAP_MAX_MS` |
| `0x03` | Swipe Away | touch swipe left beyond `SWIPE_PX` (touch, not IMU) |
| `0x04` | Swipe Up | touch swipe up |
| `0x05` | Swipe Down | touch swipe down |
| `0x06` | Turn to Scroll | gyro Z integral beyond `TURN_DEG` while held facing the user |
| `0x07` | Flip to Silence | accel Z crosses from positive to negative beyond `FLIP_G` |
| `0x08` | Double-Shake Undo | two accel peaks above `SHAKE_G` within `SHAKE_WINDOW_MS` |
| `0x09` | Glance Cards | brief lift-and-hold facing the user under `GLANCE_MS` |
| `0x0A` | Cover to Silence | proximity/touch large contact or accel near 0 g with screen covered (`COVER_MS`) |

Touch approve/decline are reported as Touch events when the approval card is
visible: left half decline, right half approve. Swipe Away also declines.

## Display characteristic

`screen:u8 | length:u16 | utf-8`

| screen | Meaning |
| --- | --- |
| `0x01` | Status / caption. Payload is `status\ncaption` |
| `0x02` | Approval card. Payload is the prompt only. A leading `card_id` line is ignored if present. |
| `0x03` | Bench HUD. Payload is free text with kbps and longest gap |

## Battery characteristic

4 bytes: `percent:u8 | flags:u8 | millivolts:u16`
Flags: bit 0 charging, bit 1 USB present.

## Bench characteristic

16 bytes:

| Offset | Size | Field |
| --- | --- | --- |
| 0 | 4 | elapsed_ms |
| 4 | 4 | mic_bytes |
| 8 | 4 | mic_packets |
| 12 | 2 | longest_gap_ms |
| 14 | 2 | bitrate_kbps (integer) |

Pass criteria for the first pocket test, measured on the **phone**:

- sustained mic throughput ≥ 75 kbit/s of GATT payload (headers + Opus)
- no inter-packet gap > 100 ms
- duration 10 minutes
- phone in a pocket

The 75 kbit/s figure is about 3× the 24 kbit/s Opus target, matching the
feasibility note. It is a link-capacity check, not a claim that Opus needs
75 kbit/s.

## Simulator TCP framing

When the simulator cannot advertise BLE, it listens on TCP. Each frame is:

`channel:u8 | length:u16 | payload[length]`

| channel | Characteristic |
| --- | --- |
| 1 | Control write (phone→pendant) or Control notify (pendant→phone) |
| 2 | Mic notify |
| 3 | Speaker write |
| 4 | Event notify |
| 5 | Display write |
| 6 | Battery |
| 7 | Bench |

The Android module's unit tests speak this framing to the simulator process and
also use an in-memory fake transport with the same payloads.

## Future camera (not in this protocol version)

A later camera board may use one wake GPIO from the pendant (GPIO17 reserved)
and send photos to the phone over Wi-Fi. This protocol does not carry image data.

Audio streaming keeps priority over UI updates. If the pendant is busy encoding
or notifying Opus frames, it may drop sprite animation frames rather than delay
the audio task.
