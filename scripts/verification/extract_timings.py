#!/usr/bin/env python3
"""Extract non-gating startup and first-response timings from sandbox evidence."""

import argparse
import json
import re
import statistics
from pathlib import Path


DISPLAYED = re.compile(
    r"Displayed com\.battlesbudz\.jarvis\.v2/\.MainActivity:\s+\+(?:(\d+)s)?(\d+)ms"
)


def duration_ms(match):
    return int(match.group(1) or 0) * 1000 + int(match.group(2))


def aggregate(values):
    if not values:
        return {"n": 0, "min_ms": None, "median_ms": None, "max_ms": None}
    return {
        "n": len(values),
        "min_ms": min(values),
        "median_ms": statistics.median(values),
        "max_ms": max(values),
    }


def read_logcat(path):
    try:
        samples = [duration_ms(match) for line in path.read_text(errors="replace").splitlines()
                   if (match := DISPLAYED.search(line))]
    except (OSError, UnicodeError):
        samples = []
    return samples


def read_production_turns(path):
    try:
        data = json.loads(path.read_text())
        return data if isinstance(data, list) else []
    except (OSError, UnicodeError, json.JSONDecodeError):
        return []


def first_response(turns):
    speech_spans = []
    endpoint_spans = []
    for turn in turns:
        if not isinstance(turn, dict):
            continue
        offsets = turn.get("stageOffsetsMs")
        if not isinstance(offsets, dict):
            continue
        speech_ended = offsets.get("speech_ended")
        first_reply = offsets.get("first_reply_text")
        if isinstance(speech_ended, (int, float)) and isinstance(first_reply, (int, float)):
            speech_spans.append(first_reply - speech_ended)
        recognition_finalized = offsets.get("recognition_finalized")
        first_reply_ready = offsets.get("first_reply_text_ready")
        if isinstance(recognition_finalized, (int, float)) and isinstance(first_reply_ready, (int, float)):
            endpoint_spans.append(first_reply_ready - recognition_finalized)
    return {
        "speech_end_to_first_answer_text_ms": aggregate(speech_spans),
        "endpoint_to_first_answer_text_ready_ms": aggregate(endpoint_spans),
    }


def markdown_summary(report):
    def value(item):
        return "not recorded" if item is None else f"{item} ms"

    def series(item):
        if item["n"] == 0:
            return "not recorded"
        return f"n={item['n']}; min {item['min_ms']} ms; median {item['median_ms']} ms; max {item['max_ms']} ms"

    rows = [
        ("Profile", report["profile"]),
        ("Cold start", value(report["cold_start_ms"])),
        ("Warm start median", value(report["warm_start_median_ms"])),
        ("Displayed samples", ", ".join(f"{sample} ms" for sample in report["displayed_samples_ms"])
         or "not recorded"),
        ("Speech end to first answer text", series(report["first_response"]["speech_end_to_first_answer_text_ms"])),
        ("Endpoint to first answer text ready", series(report["first_response"]["endpoint_to_first_answer_text_ready_ms"])),
        ("Production turns", str(report["production_turns"])),
    ]
    return "## Startup and first-response timings (report only, non-gating)\n\n" + \
        "| Measurement | Value |\n| --- | --- |\n" + \
        "".join(f"| {name} | {measurement} |\n" for name, measurement in rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--evidence", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--summary", required=True, type=Path)
    parser.add_argument("--profile", default="30-phone-normal")
    args = parser.parse_args()

    try:
        displayed = read_logcat(args.evidence / "logcat.txt")
        turns = read_production_turns(args.evidence / "tests" / "pipeline_benchmark_production_samples.json")
        report = {
            "profile": args.profile,
            "cold_start_ms": displayed[0] if displayed else None,
            "displayed_samples_ms": displayed,
            "warm_start_median_ms": statistics.median(displayed[1:]) if len(displayed) > 1 else None,
            "first_response": first_response(turns),
            "production_turns": sum(isinstance(turn, dict) for turn in turns),
        }
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(json.dumps(report, indent=2) + "\n")
        args.summary.parent.mkdir(parents=True, exist_ok=True)
        args.summary.write_text(markdown_summary(report))
    except Exception:
        # This report is explicitly best-effort and must never affect the build.
        return 0
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
