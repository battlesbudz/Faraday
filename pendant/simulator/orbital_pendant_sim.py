#!/usr/bin/env python3
"""Orbital pendant simulator. Speaks pendant/PROTOCOL.md over TCP (and BLE if bleak is present)."""
from __future__ import annotations

import argparse
import math
import socket
import struct
import threading
import time

from orbital_protocol import (
    ADVERTISED_NAME,
    FRAME_MS,
    OP_CLEAR_CARD,
    OP_ENTER_BENCH,
    OP_HELLO,
    OP_HELLO_ACK,
    OP_LEAVE_BENCH,
    OP_REQUEST_BATTERY,
    OP_SET_CAPTION,
    OP_SET_STATUS,
    OP_SHOW_APPROVAL,
    OP_START_MIC,
    OP_START_SPEAKER,
    OP_STOP_MIC,
    OP_STOP_SPEAKER,
    OP_STREAM_STATE,
    SAMPLE_RATE_HZ,
    StreamState,
    audio_packet,
    battery,
    bench,
    control,
    hello_ack,
    parse_control,
    tcp_frame,
)

try:
    import opuslib  # type: ignore
except Exception:  # pragma: no cover - optional host codec
    opuslib = None

import ctypes
import ctypes.util

_libopus = None
try:
    _libopus = ctypes.CDLL(ctypes.util.find_library("opus") or "libopus.so.0")
    _libopus.opus_encoder_create.restype = ctypes.c_void_p
    _libopus.opus_encode.restype = ctypes.c_int
except Exception:
    _libopus = None


def tone_pcm(seq: int) -> bytes:
    samples = []
    for i in range(320):
        t = (seq * 320 + i) / SAMPLE_RATE_HZ
        samples.append(int(8000 * math.sin(2 * math.pi * 440 * t)))
    return struct.pack("<" + "h" * 320, *samples)


class Encoder:
    def __init__(self) -> None:
        self._enc = None
        self._ctypes_enc = None
        if opuslib is not None:
            self._enc = opuslib.Encoder(SAMPLE_RATE_HZ, 1, opuslib.APPLICATION_VOIP)
            self._enc.bitrate = 24000
        elif _libopus is not None:
            err = ctypes.c_int()
            self._ctypes_enc = _libopus.opus_encoder_create(SAMPLE_RATE_HZ, 1, 2048, ctypes.byref(err))

    def encode(self, pcm: bytes, seq: int) -> bytes:
        if self._enc is not None:
            return self._enc.encode(pcm, 320)
        if self._ctypes_enc:
            samples = (ctypes.c_int16 * 320).from_buffer_copy(pcm)
            out = (ctypes.c_ubyte * 400)()
            n = _libopus.opus_encode(self._ctypes_enc, samples, 320, out, 400)
            if n > 0:
                return bytes(out[:n])
        return bytes([(seq + i) & 0xFF for i in range(60)])


class Client:
    def __init__(self, conn: socket.socket) -> None:
        self.conn = conn
        self.state = StreamState()
        self.lock = threading.Lock()
        self.encoder = Encoder()
        self.alive = True
        self.last_ui = None

    def send(self, channel: int, payload: bytes) -> None:
        with self.lock:
            self.conn.sendall(tcp_frame(channel, payload))

    def handle(self, channel: int, payload: bytes) -> None:
        if channel == 1:
            opcode, body = parse_control(payload)
            self.on_control(opcode, body)
        elif channel == 3:
            pass  # speaker downlink accepted
        elif channel == 5:
            pass

    def on_control(self, opcode: int, body: bytes) -> None:
        if opcode == OP_HELLO:
            self.send(1, control(OP_HELLO_ACK, hello_ack()))
        elif opcode == OP_START_MIC:
            self.state.mic = True
            self.state.started_ms = int(time.time() * 1000)
        elif opcode == OP_STOP_MIC:
            self.state.mic = False
        elif opcode == OP_START_SPEAKER:
            self.state.speaker = True
        elif opcode == OP_STOP_SPEAKER:
            self.state.speaker = False
        elif opcode == OP_ENTER_BENCH:
            self.state.bench = True
            self.state.mic = True
            self.state.started_ms = int(time.time() * 1000)
            self.state.packets = 0
            self.state.bytes_sent = 0
            self.state.longest_gap_ms = 0
        elif opcode == OP_LEAVE_BENCH:
            self.state.bench = False
        elif opcode == OP_REQUEST_BATTERY:
            self.send(6, battery())
        elif opcode in (
            OP_SET_CAPTION, OP_SET_STATUS, OP_SHOW_APPROVAL, OP_CLEAR_CARD,
            0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18,
        ):
            self.last_ui = (opcode, body)
        self.send(1, control(OP_STREAM_STATE, bytes([int(self.state.mic), int(self.state.speaker), int(self.state.bench)])))

    def pump(self) -> None:
        last = time.time()
        while self.alive:
            if self.state.mic:
                now = time.time()
                gap = int((now - last) * 1000)
                if self.state.last_packet_ms and gap > self.state.longest_gap_ms:
                    self.state.longest_gap_ms = gap
                last = now
                pcm = tone_pcm(self.state.seq)
                opus = self.encoder.encode(pcm, self.state.seq)
                ts = int(now * 1000) - (self.state.started_ms or int(now * 1000))
                packet = audio_packet(self.state.seq, ts, opus)
                self.send(2, packet)
                self.state.seq = (self.state.seq + 1) & 0xFFFF
                self.state.packets += 1
                self.state.bytes_sent += len(packet)
                self.state.last_packet_ms = int(now * 1000)
                if self.state.bench and self.state.packets % 25 == 0:
                    elapsed = max(1, int(now * 1000) - self.state.started_ms)
                    kbps = int(self.state.bytes_sent * 8 / elapsed)
                    self.send(7, bench(elapsed, self.state.bytes_sent, self.state.packets, self.state.longest_gap_ms, kbps))
                time.sleep(FRAME_MS / 1000.0)
            else:
                time.sleep(0.02)


def read_frames(client: Client) -> None:
    buf = b""
    conn = client.conn
    try:
        while client.alive:
            chunk = conn.recv(4096)
            if not chunk:
                break
            buf += chunk
            while len(buf) >= 3:
                channel = buf[0]
                length = buf[1] | (buf[2] << 8)
                if len(buf) < 3 + length:
                    break
                payload = buf[3 : 3 + length]
                buf = buf[3 + length :]
                client.handle(channel, payload)
    finally:
        client.alive = False
        conn.close()


def serve(host: str, port: int) -> None:
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind((host, port))
    sock.listen(1)
    print(f"{ADVERTISED_NAME} simulator listening on {host}:{port}", flush=True)
    while True:
        conn, addr = sock.accept()
        print(f"client {addr}", flush=True)
        client = Client(conn)
        threading.Thread(target=client.pump, daemon=True).start()
        threading.Thread(target=read_frames, args=(client,), daemon=True).start()


def main() -> None:
    parser = argparse.ArgumentParser(description="Orbital pendant simulator")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=17801)
    args = parser.parse_args()
    serve(args.host, args.port)


if __name__ == "__main__":
    main()
