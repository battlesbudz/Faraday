#!/usr/bin/env python3
"""The runtime voice-download check must fail on raw archives that still contain espeak data."""
from __future__ import annotations

import io
import tarfile
import tempfile
import unittest
from pathlib import Path

import check_espeak_voice_downloads as check


def write_archive(path: Path, members: dict[str, bytes]) -> None:
    with tarfile.open(path, "w:bz2") as tar:
        for name, payload in members.items():
            info = tarfile.TarInfo(name)
            info.size = len(payload)
            tar.addfile(info, io.BytesIO(payload))


class RawArchiveCheckTest(unittest.TestCase):
    def test_raw_archive_with_espeak_directory_fails(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive = Path(temporary) / "voice.tar.bz2"
            write_archive(archive, {
                "voice/tokens.txt": "ˈ ʃ\n".encode(),
                "voice/espeak-ng-data/en_dict": b"old",
            })
            with self.assertRaises(SystemExit):
                check.check_raw_archive(archive, {"tokens.txt"})

    def test_raw_archive_without_espeak_passes(self):
        with tempfile.TemporaryDirectory() as temporary:
            archive = Path(temporary) / "voice.tar.bz2"
            write_archive(archive, {
                "voice/tokens.txt": "ˈ ʃ\n".encode(),
                "voice/MODEL_CARD": b"License: CC-BY 4.0\n",
            })
            check.check_raw_archive(archive, {"tokens.txt", "MODEL_CARD"})

    def test_app_pins_use_faraday_release_urls(self):
        voices = check.app_voices()
        self.assertEqual(set(voices), {"PIPER_NORTHERN", "PIPER_FRENCH"})
        for spec in voices.values():
            self.assertIn("battlesbudz/Faraday/releases/download/piper-voices-no-espeak-v1/", spec["url"])
            self.assertNotIn("k2-fsa/sherpa-onnx", spec["url"])
            self.assertEqual(len(spec["sha256"]), 64)


if __name__ == "__main__":
    unittest.main()
