#!/usr/bin/env python3
"""Fail the pendant firmware build when static memory exceeds the Orbital budget."""
from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

# ESP32-S3 DIRAM reported by idf.py size is 341760 bytes. Leave room for the
# NimBLE host, Opus encoder/decoder state and I2S DMA buffers allocated at runtime.
DIRAM_STATIC_LIMIT = 220_000
FLASH_IMAGE_LIMIT = 3_000_000
APP_PARTITION = 0x800000


def main() -> int:
    root = Path(__file__).resolve().parent
    raw = subprocess.check_output(
        ["idf.py", "size", "--format", "json2"],
        cwd=root,
        text=True,
    )
    # idf.py prints log lines before the JSON object.
    start = raw.find("{")
    end = raw.rfind("}")
    data = json.loads(raw[start : end + 1])
    diram = next(item["used"] for item in data["layout"] if item["name"] == "DIRAM")
    image = (root / "build" / "orbital_pendant.bin").stat().st_size
    print(f"DIRAM static used: {diram}")
    print(f"Flash image bytes: {image}")
    failed = False
    if int(diram) > DIRAM_STATIC_LIMIT:
        print(f"DIRAM budget exceeded: {diram} > {DIRAM_STATIC_LIMIT}")
        failed = True
    if image > FLASH_IMAGE_LIMIT or image > APP_PARTITION:
        print(f"Flash budget exceeded: {image}")
        failed = True
    if not failed:
        print(
            f"Budget OK. DIRAM headroom {DIRAM_STATIC_LIMIT - int(diram)} bytes, "
            f"flash headroom {FLASH_IMAGE_LIMIT - image} bytes."
        )
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
