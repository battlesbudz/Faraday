#!/usr/bin/env python3
import tempfile
import unittest
import zipfile
from pathlib import Path

from check_espeak_apk import check_apk


class EspeakApkCheckTest(unittest.TestCase):
    def test_clean_apk_passes(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "clean.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("assets/voice/lexicon-en-gb.txt", "hello || h ə l ə ʊ\n")
                archive.writestr("assets/voice/lexicon-fr.txt", "bonjour || b ɔ ̃ ʒ u ʁ\n")
                archive.writestr("lib/arm64-v8a/libsherpa-onnx-jni.so", b"sherpa-onnx lexicon frontend")
            check_apk(apk)

    def test_espeak_asset_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "dirty.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("assets/voice/lexicon-en-gb.txt", "hello || h ə l ə ʊ\n")
                archive.writestr("assets/voice/lexicon-fr.txt", "bonjour || b ɔ ̃ ʒ u ʁ\n")
                archive.writestr("assets/espeak-ng-data/en_dict", b"nope")
            with self.assertRaises(AssertionError):
                check_apk(apk)

    def test_native_espeak_marker_fails(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "native.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                archive.writestr("assets/voice/lexicon-en-gb.txt", "hello || h ə l ə ʊ\n")
                archive.writestr("assets/voice/lexicon-fr.txt", "bonjour || b ɔ ̃ ʒ u ʁ\n")
                archive.writestr("lib/arm64-v8a/libsherpa-onnx-jni.so", b"Failed to initialize espeak-ng")
            with self.assertRaises(AssertionError):
                check_apk(apk)


if __name__ == "__main__":
    unittest.main()
