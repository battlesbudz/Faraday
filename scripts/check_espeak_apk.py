#!/usr/bin/env python3
"""Fail if espeak-ng or piper-phonemize material is packaged in an APK."""
from __future__ import annotations

import argparse
import subprocess
import tempfile
import zipfile
from pathlib import Path

FORBIDDEN_NAMES = (
    "espeak-ng-data",
    "piper-phonemize",
    "piper_phonemize",
    "libespeak",
)
FORBIDDEN_NATIVE = (
    b"Failed to initialize espeak-ng",
    b"ESPEAK_DATA_PATH",
    b"/usr/share/espeak-ng-data",
    b"piper-phonemize-lexicon.cc",
    b"Use espeak-ng to handle the OOV",
    b"Wrong version of espeak-ng-data",
)
FORBIDDEN_SYMBOLS = (
    "espeak_Initialize",
    "espeak_TextToPhonemes",
    "espeak_ng_",
)


def check_apk(apk: Path) -> None:
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        for name in names:
            lowered = name.lower()
            assert not any(token in lowered for token in FORBIDDEN_NAMES), f"Forbidden voice material packaged: {name}"
            if name.endswith((".onnx", ".txt", ".json")) and "espeak" in lowered:
                raise AssertionError(f"espeak asset packaged: {name}")
        native_entries = [name for name in names if name.endswith(".so")]
        with tempfile.TemporaryDirectory() as temporary:
            for name in native_entries:
                payload = archive.read(name)
                for marker in FORBIDDEN_NATIVE:
                    assert marker not in payload, f"{name} contains espeak-ng/piper-phonemize material: {marker!r}"
                path = Path(temporary) / Path(name).name
                path.write_bytes(payload)
                if payload.startswith(b"\x7fELF"):
                    symbols = subprocess.check_output(["nm", "-D", str(path)], text=True, stderr=subprocess.DEVNULL)
                    for symbol in FORBIDDEN_SYMBOLS:
                        assert symbol not in symbols, f"{name} exports {symbol}"
        assets = [name for name in names if name.startswith("assets/voice/")]
        assert "assets/voice/lexicon-en-gb.txt" in assets, "British lexicon missing from APK assets"
        assert "assets/voice/lexicon-fr.txt" in assets, "French lexicon missing from APK assets"
        for lexicon in ("assets/voice/lexicon-en-gb.txt", "assets/voice/lexicon-fr.txt"):
            text = archive.read(lexicon).decode("utf-8", errors="replace")
            assert "espeak-ng" not in text.lower() or "without espeak-ng" in text.lower()
            assert "||" in text
    print(f"No espeak-ng or piper-phonemize material found in {apk}.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    check_apk(parser.parse_args().apk)
