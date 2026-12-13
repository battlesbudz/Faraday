#!/usr/bin/env python3
"""Summarize a nightly monkey fuzz run for triage.

Reads the post-run logcat dump and writes a small text summary: the seed
and event count, how many FATAL EXCEPTION blocks belong to the app
process, how many ANRs mention the app, and the deduplicated crash
signatures (exception line plus the first app stack frame). Report-only:
always exits 0.

Usage: fuzz_summary.py <logcat-file> <output-file> <seed> <event-count>
"""

import re
import sys
from pathlib import Path

APP_PACKAGE = "com.battlesbudz.jarvis.v2"


def main(argv):
    logcat_path, out_path, seed, events = argv[1], argv[2], argv[3], argv[4]
    try:
        log = Path(logcat_path).read_text(errors="replace").splitlines()
    except OSError:
        log = []
    fatal_indexes = [i for i, line in enumerate(log) if "FATAL EXCEPTION" in line]
    crashes = []
    for index in fatal_indexes:
        block = []
        for line in log[index:index + 120]:
            if block and "FATAL EXCEPTION" in line:
                break
            block.append(line)
        if not any("Process: " + APP_PACKAGE in line for line in block):
            continue
        exception = next(
            (line.strip() for line in block
             if re.search(r"(?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*(?:Exception|Error|Throwable)(?::|$)", line)),
            "exception class unavailable")
        frame = next(
            (line.strip() for line in block if "at com.battlesbudz" in line),
            "com.battlesbudz stack frame unavailable")
        crashes.append(f"{exception} | {frame}")
    signatures = list(dict.fromkeys(crashes))
    anr_count = sum("ANR in " + APP_PACKAGE in line for line in log)
    summary = [
        f"seed: {seed}",
        f"event_count: {events}",
        f"fatal_exception_count_app_process: {len(crashes)}",
        f"anr_count: {anr_count}",
        "deduplicated_crash_signatures:",
    ]
    summary.extend(f"  - {signature}" for signature in signatures)
    if not signatures:
        summary.append("  - none")
    Path(out_path).write_text("\n".join(summary) + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
