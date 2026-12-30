#!/usr/bin/env python3
"""Verify runtime Piper archives install without retaining espeak-ng-data."""
from __future__ import annotations

import argparse
import hashlib
import tarfile
import tempfile
import urllib.request
from pathlib import Path

VOICES = {
    "northern": {
        "url": "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_GB-northern_english_male-medium.tar.bz2",
        "sha256": "2bb2c1e709f58c11f17c693b3b38f500e110e7f54f2651774ec48b8d41f12c55",
        "keep": {
            "en_GB-northern_english_male-medium.onnx",
            "en_GB-northern_english_male-medium.onnx.json",
            "tokens.txt",
            "MODEL_CARD",
        },
    },
    "french": {
        "url": "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-fr_FR-siwis-medium.tar.bz2",
        "sha256": "375909aa30842b3a4efa10b1beb1d761af792960ae6873b4d53889f96c66195b",
        "keep": {
            "fr_FR-siwis-medium.onnx",
            "fr_FR-siwis-medium.onnx.json",
            "tokens.txt",
            "MODEL_CARD",
        },
    },
}


def skip(relative: str) -> bool:
    return (
        relative == "test_wavs"
        or relative.startswith("test_wavs/")
        or relative == "espeak-ng-data"
        or relative.startswith("espeak-ng-data/")
    )


def download(url: str, dest: Path, expected: str) -> None:
    urllib.request.urlretrieve(url, dest)
    digest = hashlib.sha256(dest.read_bytes()).hexdigest()
    if digest != expected:
        raise SystemExit(f"Checksum mismatch for {url}: {digest}")


def check_archive(archive: Path, keep: set[str]) -> None:
    with tempfile.TemporaryDirectory() as temporary:
        installed = Path(temporary) / "voice"
        installed.mkdir()
        with tarfile.open(archive, "r:bz2") as tar:
            for member in tar.getmembers():
                parts = Path(member.name).parts
                if len(parts) < 2:
                    continue
                relative = str(Path(*parts[1:]))
                if skip(relative):
                    continue
                target = installed / relative
                if member.isdir():
                    target.mkdir(parents=True, exist_ok=True)
                    continue
                target.parent.mkdir(parents=True, exist_ok=True)
                extracted = tar.extractfile(member)
                assert extracted is not None
                target.write_bytes(extracted.read())
        names = {path.relative_to(installed).as_posix() for path in installed.rglob("*") if path.is_file()}
        missing = keep - names
        assert not missing, f"Pinned voice files missing after filtered extract: {sorted(missing)}"
        leaked = [name for name in names if "espeak" in name or "piper-phonemize" in name or "piper_phonemize" in name]
        assert not leaked, f"espeak material installed from runtime download: {leaked}"
        tokens = (installed / "tokens.txt").read_text(encoding="utf-8")
        assert "ˈ" in tokens and "ʃ" in tokens


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--cache", type=Path, default=Path("/tmp/faraday-voice-archives"))
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    for name, spec in VOICES.items():
        archive = args.cache / f"{name}.tar.bz2"
        if not archive.is_file() or hashlib.sha256(archive.read_bytes()).hexdigest() != spec["sha256"]:
            download(spec["url"], archive, spec["sha256"])
        check_archive(archive, spec["keep"])
        print(f"{name} runtime download installs without espeak-ng-data.")


if __name__ == "__main__":
    main()
