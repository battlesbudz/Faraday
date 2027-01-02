#!/usr/bin/env python3
"""Generate indexed Faraday wisp frames for the pendant. Based on the app's cyan flame mascot."""
from __future__ import annotations

import math
from pathlib import Path

W = H = 168
PALETTE = [
    (0, 0, 0, 0),
    (6, 57, 74, 255),
    (20, 90, 110, 255),
    (131, 232, 255, 255),
    (228, 252, 255, 255),
    (255, 209, 138, 255),
    (255, 176, 173, 255),
    (8, 28, 40, 255),
]


def put(px: list[int], x: int, y: int, c: int) -> None:
    if 0 <= x < W and 0 <= y < H:
        px[y * W + x] = c


def disk(px: list[int], cx: float, cy: float, r: float, c: int) -> None:
    rr = r * r
    for y in range(int(cy - r) - 1, int(cy + r) + 2):
        for x in range(int(cx - r) - 1, int(cx + r) + 2):
            if (x - cx) ** 2 + (y - cy) ** 2 <= rr:
                put(px, x, y, c)


def frame(kind: str, mouth: int, blink: bool, bob: int) -> list[int]:
    px = [0] * (W * H)
    s = W / 96.0
    cy = 52 * s + bob
    # flame body
    for y in range(H):
        for x in range(W):
            nx = (x - 48 * s) / (28.0 * s)
            ny = (y - cy) / (34.0 * s)
            crest = math.sin((x - 40 * s) / (9.0 * s)) * 4 * s
            if nx * nx * 0.85 + (ny + 0.15) ** 2 < 1.05 and y > 18 * s + crest:
                edge = nx * nx + (ny + 0.1) ** 2
                put(px, x, y, 4 if edge < 0.35 else 3 if edge < 0.75 else 2)
    # crest
    disk(px, 58 * s, 16 * s + bob, 7 * s, 3)
    disk(px, 62 * s, 12 * s + bob, 4 * s, 4)
    # eyes
    eye_y = cy - 8 * s
    if blink:
        for x in range(int(34 * s), int(44 * s)):
            put(px, x, int(eye_y), 7)
        for x in range(int(54 * s), int(64 * s)):
            put(px, x, int(eye_y), 7)
    else:
        disk(px, 39 * s, eye_y, 4.2 * s, 7)
        disk(px, 59 * s, eye_y, 4.2 * s, 7)
        disk(px, 40 * s, eye_y - s, 1.6 * s, 4)
        disk(px, 60 * s, eye_y - s, 1.6 * s, 4)
    # mouth
    my = cy + 10 * s
    if kind == "listen":
        disk(px, 49 * s, my, 3 * s, 1)
    elif kind == "think":
        for x in range(int(42 * s), int(56 * s)):
            put(px, x, int(my), 1)
    elif mouth >= 2:
        disk(px, 49 * s, my + s, 5 * s, 1)
        disk(px, 49 * s, my + s, 2.5 * s, 6)
    elif mouth == 1:
        for x in range(int(43 * s), int(56 * s)):
            put(px, x, int(my), 1)
            put(px, x, int(my + s), 1)
    else:
        for x in range(int(44 * s), int(55 * s)):
            put(px, x, int(my), 1)
    if kind == "talk":
        disk(px, 72 * s, cy - 18 * s, 2 * s, 5)
    return px


def main() -> None:
    frames = {
        "idle": frame("idle", 0, False, 0),
        "blink": frame("idle", 0, True, 0),
        "idle_bob": frame("idle", 0, False, -2),
        "listen": frame("listen", 0, False, 0),
        "think": frame("think", 0, False, 1),
        "talk0": frame("talk", 0, False, 0),
        "talk1": frame("talk", 1, False, -1),
        "talk2": frame("talk", 2, False, 0),
    }
    out = Path(__file__).resolve().parents[1] / "main" / "wisp_frames.c"
    lines = [
        '#include "wisp_frames.h"',
        "",
        "const uint32_t wisp_palette[8] = {",
    ]
    for r, g, b, a in PALETTE:
        lines.append(f"    0x{a:02X}{r:02X}{g:02X}{b:02X},")
    lines.append("};")
    lines.append("")
    for name, px in frames.items():
        lines.append(f"const uint8_t wisp_{name}[{W * H}] = {{")
        for i in range(0, len(px), 24):
            chunk = ", ".join(str(v) for v in px[i : i + 24])
            lines.append(f"    {chunk},")
        lines.append("};")
        lines.append("")
    out.write_text("\n".join(lines) + "\n")
    print(f"wrote {out}")


if __name__ == "__main__":
    main()
