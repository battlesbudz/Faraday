"""Orbital pendant protocol helpers. Keep in lockstep with pendant/PROTOCOL.md."""
from __future__ import annotations

import struct
from dataclasses import dataclass

VERSION = 2
SAMPLE_RATE_HZ = 16000
FRAME_MS = 20
FRAME_SAMPLES = 320
OPUS_BITRATE = 24000
AUDIO_MAGIC = 0xA1
ADVERTISED_NAME = "Orbital-Sim"

SERVICE = "6f726269-7461-4c00-a001-00000000f001"
CONTROL = "6f726269-7461-4c00-a001-00000000f002"
MIC = "6f726269-7461-4c00-a001-00000000f003"
SPEAKER = "6f726269-7461-4c00-a001-00000000f004"
EVENT = "6f726269-7461-4c00-a001-00000000f005"
DISPLAY = "6f726269-7461-4c00-a001-00000000f006"
BATTERY = "6f726269-7461-4c00-a001-00000000f007"
BENCH = "6f726269-7461-4c00-a001-00000000f008"

OP_HELLO = 0x01
OP_START_MIC = 0x02
OP_STOP_MIC = 0x03
OP_START_SPEAKER = 0x04
OP_STOP_SPEAKER = 0x05
OP_ENTER_BENCH = 0x06
OP_LEAVE_BENCH = 0x07
OP_REQUEST_BATTERY = 0x08
OP_SET_CAPTION = 0x09
OP_SHOW_APPROVAL = 0x0A
OP_CLEAR_CARD = 0x0B
OP_SET_STATUS = 0x0C
OP_SET_TIME = 0x10
OP_USER_CAPTION = 0x11
OP_REPLY_CAPTION = 0x12
OP_SPRITE = 0x13
OP_NOTIFICATION = 0x14
OP_DISMISS_NOTIFICATION = 0x15
OP_MEDIA_STATE = 0x16
OP_WEATHER = 0x17
OP_FIND_PHONE_ACK = 0x18
OP_HELLO_ACK = 0x81
OP_STREAM_STATE = 0x82
OP_ERROR = 0x83

CAPS = 1 | 2 | 4 | 8 | 16 | 32 | 64 | 128


def control(opcode: int, payload: bytes = b"") -> bytes:
    if len(payload) > 255:
        raise ValueError("control payload too long")
    return bytes([opcode, len(payload)]) + payload


def parse_control(frame: bytes) -> tuple[int, bytes]:
    if len(frame) < 2:
        raise ValueError("truncated control")
    opcode, length = frame[0], frame[1]
    if len(frame) < 2 + length:
        raise ValueError("truncated control payload")
    return opcode, frame[2 : 2 + length]


def audio_packet(seq: int, timestamp_ms: int, opus: bytes, flags: int = 0) -> bytes:
    return struct.pack("<BBHIH", AUDIO_MAGIC, flags, seq & 0xFFFF, timestamp_ms & 0xFFFFFFFF, len(opus)) + opus


def parse_audio(packet: bytes) -> tuple[int, int, int, bytes]:
    magic, flags, seq, ts, length = struct.unpack_from("<BBHIH", packet)
    if magic != AUDIO_MAGIC:
        raise ValueError("bad audio magic")
    return flags, seq, ts, packet[10 : 10 + length]


def event(kind: int, code: int, extra: int = 0) -> bytes:
    return struct.pack("<BBH", kind, code, extra)


def battery(percent: int = 87, flags: int = 0, millivolts: int = 3920) -> bytes:
    return struct.pack("<BBH", percent, flags, millivolts)


def bench(elapsed_ms: int, mic_bytes: int, mic_packets: int, longest_gap_ms: int, bitrate_kbps: int) -> bytes:
    return struct.pack("<IIIHH", elapsed_ms, mic_bytes, mic_packets, longest_gap_ms, bitrate_kbps)


def hello_ack() -> bytes:
    return bytes([VERSION, 0, 1, CAPS & 0xFF, (CAPS >> 8) & 0xFF])


def tcp_frame(channel: int, payload: bytes) -> bytes:
    return struct.pack("<BH", channel, len(payload)) + payload


def display(screen: int, text: str) -> bytes:
    raw = text.encode("utf-8")
    return struct.pack("<BH", screen, len(raw)) + raw


@dataclass
class StreamState:
    mic: bool = False
    speaker: bool = False
    bench: bool = False
    seq: int = 0
    started_ms: int = 0
    packets: int = 0
    bytes_sent: int = 0
    longest_gap_ms: int = 0
    last_packet_ms: int = 0
