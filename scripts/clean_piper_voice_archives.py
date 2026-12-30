#!/usr/bin/env python3
"""Copy pinned Piper archives with espeak-ng-data removed. Other files stay byte-identical."""
from __future__ import annotations

import argparse
import hashlib
import json
import tarfile
from pathlib import Path

SOURCES = {
    "northern": {
        "url": "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_GB-northern_english_male-medium.tar.bz2",
        "sha256": "2bb2c1e709f58c11f17c693b3b38f500e110e7f54f2651774ec48b8d41f12c55",
        "directory": "vits-piper-en_GB-northern_english_male-medium",
        "output": "vits-piper-en_GB-northern_english_male-medium-no-espeak.tar.bz2",
    },
    "french": {
        "url": "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-fr_FR-siwis-medium.tar.bz2",
        "sha256": "375909aa30842b3a4efa10b1beb1d761af792960ae6873b4d53889f96c66195b",
        "directory": "vits-piper-fr_FR-siwis-medium",
        "output": "vits-piper-fr_FR-siwis-medium-no-espeak.tar.bz2",
    },
}


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def is_espeak(relative: str) -> bool:
    return relative == "espeak-ng-data" or relative.startswith("espeak-ng-data/")


def members(archive: Path) -> dict[str, dict]:
    found = {}
    with tarfile.open(archive, "r:bz2") as tar:
        for member in tar.getmembers():
            parts = Path(member.name).parts
            relative = "" if len(parts) < 2 else str(Path(*parts[1:]))
            payload = b""
            if member.isfile():
                extracted = tar.extractfile(member)
                if extracted is None:
                    raise SystemExit(f"Could not read {member.name} from {archive}")
                payload = extracted.read()
            found[member.name] = {
                "relative": relative,
                "isdir": member.isdir(),
                "isfile": member.isfile(),
                "size": len(payload) if member.isfile() else 0,
                "sha256": sha256_bytes(payload) if member.isfile() else "",
            }
    return found


def clean_archive(source: Path, destination: Path) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tarfile.open(source, "r:bz2") as incoming, tarfile.open(destination, "w:bz2") as outgoing:
        for member in incoming.getmembers():
            parts = Path(member.name).parts
            relative = "" if len(parts) < 2 else str(Path(*parts[1:]))
            if is_espeak(relative):
                continue
            if member.isfile():
                extracted = incoming.extractfile(member)
                if extracted is None:
                    raise SystemExit(f"Could not copy {member.name}")
                outgoing.addfile(member, extracted)
            else:
                outgoing.addfile(member)


def compare(source: Path, cleaned: Path) -> dict:
    before = members(source)
    after = members(cleaned)
    removed = sorted(name for name, info in before.items() if is_espeak(info["relative"]))
    kept_before = {name: info for name, info in before.items() if name not in removed}
    missing = sorted(set(kept_before) - set(after))
    extra = sorted(set(after) - set(kept_before))
    changed = []
    identical = []
    for name, info in kept_before.items():
        other = after.get(name)
        if other is None:
            continue
        if info["isfile"] != other["isfile"] or info["isdir"] != other["isdir"] or info["sha256"] != other["sha256"] or info["size"] != other["size"]:
            changed.append(name)
        elif info["isfile"]:
            identical.append({"path": name, "sha256": info["sha256"], "size": info["size"]})
    leftover = sorted(name for name, info in after.items() if is_espeak(info["relative"]) or "espeak" in name.lower() or "piper-phonemize" in name.lower() or "piper_phonemize" in name.lower())
    return {
        "source": str(source),
        "cleaned": str(cleaned),
        "source_sha256": sha256_file(source),
        "cleaned_sha256": sha256_file(cleaned),
        "source_bytes": source.stat().st_size,
        "cleaned_bytes": cleaned.stat().st_size,
        "removed_espeak_entries": len(removed),
        "identical_kept_files": identical,
        "missing_kept_entries": missing,
        "unexpected_cleaned_entries": extra,
        "changed_kept_entries": changed,
        "espeak_left_in_cleaned_archive": leftover,
        "only_espeak_removed": not missing and not extra and not changed and not leftover and bool(removed),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source-dir", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    report = {"voices": {}}
    for name, spec in SOURCES.items():
        source = args.source_dir / f"{spec['directory']}.tar.bz2"
        if not source.is_file():
            source = args.source_dir / f"{name}.tar.bz2"
        if not source.is_file():
            raise SystemExit(f"Missing source archive for {name} in {args.source_dir}")
        digest = sha256_file(source)
        if digest != spec["sha256"]:
            raise SystemExit(f"{name} source checksum mismatch: {digest}")
        cleaned = args.out_dir / spec["output"]
        clean_archive(source, cleaned)
        comparison = compare(source, cleaned)
        if comparison["source_sha256"] != spec["sha256"]:
            raise SystemExit(f"{name} source checksum changed during comparison")
        if not comparison["only_espeak_removed"]:
            raise SystemExit(f"{name} cleaned archive is not an espeak-only removal: {json.dumps({k: comparison[k] for k in ('missing_kept_entries', 'unexpected_cleaned_entries', 'changed_kept_entries', 'espeak_left_in_cleaned_archive')})}")
        report["voices"][name] = {
            "upstream_url": spec["url"],
            "upstream_sha256": spec["sha256"],
            "cleaned_name": spec["output"],
            **comparison,
        }
        print(f"{name}: removed {comparison['removed_espeak_entries']} espeak entries; {len(comparison['identical_kept_files'])} kept files identical")
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
