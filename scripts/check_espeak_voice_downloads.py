#!/usr/bin/env python3
"""Download the Piper archives pinned in TtsEngine.kt and fail if they contain espeak material."""
from __future__ import annotations

import argparse
import hashlib
import re
import tarfile
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ENGINE = ROOT / "app/src/main/java/com/battlesbudz/jarvis/v2/voice/TtsEngine.kt"
FORBIDDEN = ("espeak-ng", "espeak-ng-data", "piper-phonemize", "piper_phonemize", "libespeak")
KEEP = {
    "PIPER_NORTHERN": {
        "en_GB-northern_english_male-medium.onnx",
        "en_GB-northern_english_male-medium.onnx.json",
        "tokens.txt",
        "MODEL_CARD",
    },
    "PIPER_FRENCH": {
        "fr_FR-siwis-medium.onnx",
        "fr_FR-siwis-medium.onnx.json",
        "tokens.txt",
        "MODEL_CARD",
    },
}


def app_voices() -> dict[str, dict]:
    text = ENGINE.read_text(encoding="utf-8")
    voices = {}
    for name in ("PIPER_NORTHERN", "PIPER_FRENCH"):
        block = re.search(rf"{name}\((.*?)\),\n    PIPER_|{name}\((.*?)\);", text, re.S)
        if block is None:
            raise SystemExit(f"Could not read {name} from {ENGINE}")
        body = block.group(1) or block.group(2)
        strings = re.findall(r'"([^"]+)"', body)
        numbers = [int(value) for value in re.findall(r"\b(\d{7,})\b", body)]
        hashes = [value for value in strings if re.fullmatch(r"[0-9a-f]{64}", value)]
        urls = [value for value in strings if value.startswith("https://")]
        if len(numbers) < 1 or len(hashes) < 2 or len(urls) != 1:
            raise SystemExit(f"Could not parse pinned download fields for {name}")
        url = urls[0]
        if "k2-fsa/sherpa-onnx" in url or "tts-models" in url:
            raise SystemExit(f"{name} still points at an upstream archive that contains espeak-ng-data: {url}")
        voices[name] = {
            "url": url,
            "bytes": numbers[0],
            "sha256": hashes[0],
            "keep": KEEP[name],
        }
    return voices


def download(url: str, dest: Path, expected_bytes: int, expected_sha: str) -> None:
    urllib.request.urlretrieve(url, dest)
    data = dest.read_bytes()
    if len(data) != expected_bytes:
        raise SystemExit(f"Size mismatch for {url}: {len(data)} != {expected_bytes}")
    digest = hashlib.sha256(data).hexdigest()
    if digest != expected_sha:
        raise SystemExit(f"Checksum mismatch for {url}: {digest}")


def forbidden_name(name: str) -> bool:
    lowered = name.lower()
    return any(marker in lowered for marker in FORBIDDEN)


def check_raw_archive(archive: Path, keep: set[str]) -> None:
    names = []
    with tarfile.open(archive, "r:bz2") as tar:
        for member in tar.getmembers():
            names.append(member.name)
            if forbidden_name(member.name):
                raise SystemExit(f"Raw voice archive contains forbidden path: {member.name}")
            if member.isfile() and member.size <= 1_000_000:
                extracted = tar.extractfile(member)
                if extracted is None:
                    raise SystemExit(f"Could not read {member.name}")
                payload = extracted.read()
                lowered = payload.lower()
                for marker in FORBIDDEN:
                    if marker.encode() in lowered:
                        raise SystemExit(f"Raw voice archive file {member.name} contains {marker}")
    missing = [name for name in keep if not any(path.endswith("/" + name) or path == name for path in names)]
    if missing:
        raise SystemExit(f"Pinned voice files missing from raw archive: {missing}")


def check_filtered_install(archive: Path, keep: set[str]) -> None:
    with tempfile.TemporaryDirectory() as temporary:
        installed = Path(temporary) / "voice"
        installed.mkdir()
        with tarfile.open(archive, "r:bz2") as tar:
            for member in tar.getmembers():
                parts = Path(member.name).parts
                if len(parts) < 2:
                    continue
                relative = str(Path(*parts[1:]))
                if (
                    relative == "test_wavs"
                    or relative.startswith("test_wavs/")
                    or relative == "espeak-ng-data"
                    or relative.startswith("espeak-ng-data/")
                ):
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
        assert not missing, f"Pinned voice files missing after install extract: {sorted(missing)}"
        leaked = [name for name in names if forbidden_name(name)]
        assert not leaked, f"espeak material installed from runtime download: {leaked}"
        tokens = (installed / "tokens.txt").read_text(encoding="utf-8")
        assert "ˈ" in tokens and "ʃ" in tokens


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--cache", type=Path, default=Path("/tmp/faraday-voice-archives"))
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    for name, spec in app_voices().items():
        archive = args.cache / f"{name}.tar.bz2"
        digest = hashlib.sha256(archive.read_bytes()).hexdigest() if archive.is_file() else ""
        if digest != spec["sha256"] or archive.stat().st_size != spec["bytes"]:
            download(spec["url"], archive, spec["bytes"], spec["sha256"])
        check_raw_archive(archive, spec["keep"])
        check_filtered_install(archive, spec["keep"])
        print(f"{name} raw download matches the app pin and contains no espeak-ng or piper-phonemize data.")


if __name__ == "__main__":
    main()
