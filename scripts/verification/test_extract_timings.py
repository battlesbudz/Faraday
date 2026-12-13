"""Tests for the best-effort sandbox timing report."""

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("extract_timings.py")


class ExtractTimingsTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.evidence = self.root / "evidence"
        self.out = self.root / "timings.json"
        self.summary = self.root / "timings.md"

    def run_script(self, profile=None):
        command = [sys.executable, str(SCRIPT), "--evidence", str(self.evidence),
                   "--out", str(self.out), "--summary", str(self.summary)]
        if profile:
            command.extend(["--profile", profile])
        return subprocess.run(command, check=False, capture_output=True, text=True)

    def test_displayed_samples_parse_cold_and_warm_start(self):
        self.evidence.mkdir()
        (self.evidence / "logcat.txt").write_text(
            "12-02 ActivityTaskManager: Displayed com.battlesbudz.jarvis.v2/.MainActivity: +1s644ms\n"
            "12-02 ActivityTaskManager: Displayed com.battlesbudz.jarvis.v2/.MainActivity: +381ms\n"
            "12-02 ActivityTaskManager: Displayed com.battlesbudz.jarvis.v2/.MainActivity: +2s5ms\n")
        result = self.run_script()
        self.assertEqual(0, result.returncode)
        report = json.loads(self.out.read_text())
        self.assertEqual(1644, report["cold_start_ms"])
        self.assertEqual([1644, 381, 2005], report["displayed_samples_ms"])
        self.assertEqual(1193, report["warm_start_median_ms"])

    def test_production_samples_aggregate_available_spans(self):
        sample_dir = self.evidence / "tests"
        sample_dir.mkdir(parents=True)
        turns = [
            {"stageOffsetsMs": {"speech_ended": 100, "first_reply_text": 250,
                                 "recognition_finalized": 120, "first_reply_text_ready": 300}},
            {"stageOffsetsMs": {"speech_ended": 200, "first_reply_text": 500,
                                 "recognition_finalized": 220, "first_reply_text_ready": 420}},
            {"stageOffsetsMs": {"speech_ended": 10}},
        ]
        (sample_dir / "pipeline_benchmark_production_samples.json").write_text(json.dumps(turns))
        result = self.run_script("30-phone-normal")
        self.assertEqual(0, result.returncode)
        report = json.loads(self.out.read_text())
        self.assertEqual(3, report["production_turns"])
        self.assertEqual({"n": 2, "min_ms": 150, "median_ms": 225.0, "max_ms": 300},
                         report["first_response"]["speech_end_to_first_answer_text_ms"])
        self.assertEqual({"n": 2, "min_ms": 180, "median_ms": 190.0, "max_ms": 200},
                         report["first_response"]["endpoint_to_first_answer_text_ready_ms"])

    def test_missing_evidence_writes_nulls_and_exits_zero(self):
        result = self.run_script()
        self.assertEqual(0, result.returncode)
        report = json.loads(self.out.read_text())
        self.assertIsNone(report["cold_start_ms"])
        self.assertEqual([], report["displayed_samples_ms"])
        self.assertIsNone(report["warm_start_median_ms"])
        self.assertEqual(0, report["production_turns"])
        self.assertEqual(0, report["first_response"]["speech_end_to_first_answer_text_ms"]["n"])
        self.assertIn("not recorded", self.summary.read_text())


if __name__ == "__main__":
    unittest.main()
