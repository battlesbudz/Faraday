#!/usr/bin/env python3
"""Select release journey tests and Android profiles from a repository diff.

Unknown paths and unusable inputs always select the full journey matrix. A
scoped selection applies only to the main journey phase; downstream phases
remain governed by the release verification contract.
"""
import argparse
import fnmatch
import json
import os
from pathlib import Path
import subprocess
import sys

HERE = Path(__file__).resolve().parent
MAP_PATH = HERE / "journey_scope_map.json"
SCENARIOS_PATH = Path("scripts/verification/scenarios.json")
PROFILES_PATH = Path("scripts/verification/profiles.json")
FALLBACK_PROFILES = [
    "30-phone-normal", "35-phone-compact", "36-phone-normal",
    "36-foldable-compact", "36-16k-normal",
]


def _load_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def _matches_rule(path, rule):
    """Match one explicit rule: exact, prefix, suffix, glob, or named token."""
    if isinstance(rule, str):
        # Retain the map's documented shorthand: trailing slash means prefix.
        return path.startswith(rule) if rule.endswith("/") else path == rule
    if not isinstance(rule, dict) or len(rule) != 1:
        return False
    if "exact" in rule:
        return path == rule["exact"]
    if "prefix" in rule:
        return path.startswith(rule["prefix"])
    if "suffix" in rule:
        return path.endswith(rule["suffix"])
    if "glob" in rule:
        return fnmatch.fnmatchcase(path, rule["glob"])
    if "name_contains" in rule:
        return rule["name_contains"] in Path(path).name
    if "directory_files" in rule:
        directory = rule["directory_files"]
        return path.startswith(directory) and "/" not in path[len(directory):]
    return False


def _valid_rule(rule):
    if isinstance(rule, str):
        return bool(rule)
    return (isinstance(rule, dict) and len(rule) == 1 and
            next(iter(rule), None) in {
                "exact", "prefix", "suffix", "glob", "name_contains",
                "directory_files",
            } and isinstance(next(iter(rule.values())), str) and
            bool(next(iter(rule.values()))))


def _validate_map(data):
    if not isinstance(data, dict) or data.get("schema") != 1:
        raise ValueError("journey scope map has an unsupported schema")
    for key in ("always_run", "all_profiles", "reduced_profiles",
                "full_triggers", "areas"):
        if not isinstance(data.get(key), list):
            raise ValueError(f"journey scope map field {key!r} must be a list")
    if not data["always_run"] or not all(isinstance(x, str) for x in data["always_run"]):
        raise ValueError("journey scope map always_run must contain test names")
    if (not data["all_profiles"] or
            not all(isinstance(x, str) for x in data["all_profiles"])):
        raise ValueError("journey scope map all_profiles must contain profile ids")
    if (not data["reduced_profiles"] or
            not all(isinstance(x, str) for x in data["reduced_profiles"])):
        raise ValueError("journey scope map reduced_profiles must contain profile ids")
    if not all(_valid_rule(rule) for rule in data["full_triggers"]):
        raise ValueError("journey scope map contains an invalid full trigger rule")
    ids = set()
    for area in data["areas"]:
        if (not isinstance(area, dict) or not isinstance(area.get("id"), str) or
                not isinstance(area.get("paths"), list) or not area["paths"] or
                not isinstance(area.get("tests"), list) or not area["tests"] or
                area.get("profiles") not in ("all", "reduced")):
            raise ValueError("each area needs id, paths, tests, and all/reduced profiles")
        if not all(_valid_rule(rule) for rule in area["paths"]):
            raise ValueError(f"area {area.get('id')} contains an invalid path rule")
        if area["id"] in ids:
            raise ValueError(f"duplicate journey area id {area['id']!r}")
        ids.add(area["id"])
        if not all(isinstance(x, str) for x in area["tests"]):
            raise ValueError(f"area {area['id']} tests must be strings")
    return data


def _contracts(repo):
    scenarios = _load_json(repo / SCENARIOS_PATH)
    profiles = _load_json(repo / PROFILES_PATH)
    test_names = scenarios.get("tests")
    profile_entries = profiles.get("profiles")
    if not isinstance(test_names, list) or not all(isinstance(x, str) for x in test_names):
        raise ValueError("scenarios.json has no valid tests list")
    if (not isinstance(profile_entries, list) or
            not all(isinstance(x, dict) and isinstance(x.get("id"), str)
                    for x in profile_entries)):
        raise ValueError("profiles.json has no valid profile id list")
    return set(test_names), {entry["id"] for entry in profile_entries}


def _validate_map_contracts(map_data, test_contract, profile_contract):
    """Reject a structurally valid map that points outside current contracts."""
    if (len(set(map_data["all_profiles"])) != len(map_data["all_profiles"]) or
            set(map_data["all_profiles"]) != profile_contract):
        raise ValueError("map all_profiles must name every profiles.json id exactly once")
    if not set(map_data["reduced_profiles"]).issubset(profile_contract):
        raise ValueError("map reduced_profiles contains an id outside profiles.json")
    if not set(map_data["always_run"]).issubset(test_contract):
        raise ValueError("map always_run contains a name outside scenarios.json")
    for area in map_data["areas"]:
        if not set(area["tests"]).issubset(test_contract):
            raise ValueError(f"area {area['id']} contains a test outside scenarios.json")


def _load_map():
    return _validate_map(_load_json(MAP_PATH))


def _changed_paths(repo, base, head):
    """Return paths for base..head, or None when commits/diff are unusable."""
    if not base or not head or set(base) == {"0"} or set(head) == {"0"}:
        return None
    for revision in (base, head):
        probe = subprocess.run(
            ["git", "-C", str(repo), "cat-file", "-e", f"{revision}^{{commit}}"],
            capture_output=True,
        )
        if probe.returncode:
            return None
    diff = subprocess.run(
        ["git", "-C", str(repo), "diff", "--name-status", base, head],
        capture_output=True, text=True,
    )
    if diff.returncode:
        return None
    paths = []
    for line in diff.stdout.splitlines():
        fields = line.split("\t")
        if not fields or not fields[0]:
            continue
        status = fields[0]
        # Rename/copy records carry old and new path; deletions carry the old.
        paths.extend(fields[1:3] if status.startswith(("R", "C")) else fields[1:2])
    return [path for path in paths if path]


def _full(reason, base, head, map_data=None):
    profiles = (map_data.get("all_profiles") if isinstance(map_data, dict)
                and isinstance(map_data.get("all_profiles"), list)
                and all(isinstance(x, str) for x in map_data["all_profiles"])
                else FALLBACK_PROFILES)
    return {
        "schema": 1, "mode": "full", "base": base, "head": head,
        "profiles": list(profiles), "tests": None, "areas": [],
        "reason": " ".join(str(reason).split())[:500],
    }


def decide(paths, base, head, map_data, test_contract, profile_contract):
    """Return a scoped or full manifest decision from changed repository paths."""
    all_profiles = map_data["all_profiles"]
    if not paths:
        return _full("empty diff; full journey scope", base, head, map_data)
    matched_areas = set()
    for path in paths:
        if any(_matches_rule(path, rule) for rule in map_data["full_triggers"]):
            trigger = next(rule for rule in map_data["full_triggers"]
                           if _matches_rule(path, rule))
            return _full(f"full trigger {trigger}: {path}", base, head, map_data)
        path_areas = [area["id"] for area in map_data["areas"]
                      if any(_matches_rule(path, rule) for rule in area["paths"])]
        if not path_areas:
            return _full(f"unclassified path: {path}", base, head, map_data)
        matched_areas.update(path_areas)

    by_id = {area["id"]: area for area in map_data["areas"]}
    areas = [area for area in map_data["areas"] if area["id"] in matched_areas]
    tests = list(map_data["always_run"])
    for area in areas:
        for name in area["tests"]:
            if name not in tests:
                tests.append(name)
    if any(area["profiles"] == "all" for area in areas):
        selected_profiles = list(all_profiles)
    else:
        selected = {profile for area in areas for profile in map_data["reduced_profiles"]}
        selected_profiles = [profile for profile in all_profiles if profile in selected]
    if not tests or not set(tests).issubset(test_contract):
        bad = sorted(set(tests) - test_contract)
        return _full(f"scoped test list is empty or outside scenarios.json: {bad}",
                     base, head, map_data)
    if not set(map_data["always_run"]).issubset(tests):
        return _full("scoped result omits always_run tests", base, head, map_data)
    if not selected_profiles or not set(selected_profiles).issubset(profile_contract):
        bad = sorted(set(selected_profiles) - profile_contract)
        return _full(f"scoped profiles are empty or outside profiles.json: {bad}",
                     base, head, map_data)
    if not set(all_profiles).issubset(profile_contract):
        bad = sorted(set(all_profiles) - profile_contract)
        return _full(f"map all_profiles differ from profiles.json: {bad}",
                     base, head, map_data)
    if not set(map_data["reduced_profiles"]).issubset(profile_contract):
        bad = sorted(set(map_data["reduced_profiles"]) - profile_contract)
        return _full(f"map reduced_profiles differ from profiles.json: {bad}",
                     base, head, map_data)
    area_names = ", ".join(area["id"] for area in areas)
    return {
        "schema": 1, "mode": "scoped", "base": base, "head": head,
        "profiles": selected_profiles, "tests": tests,
        "areas": [area["id"] for area in areas],
        "reason": f"matched journey areas: {area_names}",
    }


def _write_manifest(path, manifest):
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


def _emit(manifest, github_output):
    tests = "" if manifest["tests"] is None else ",".join(manifest["tests"])
    outputs = {
        "mode": manifest["mode"],
        "profiles": ",".join(manifest["profiles"]),
        "tests": tests,
        "reason": manifest["reason"].replace("\n", " "),
    }
    lines = [f"{key}={value}" for key, value in outputs.items()]
    for line in lines:
        print(line)
    target = github_output or os.environ.get("GITHUB_OUTPUT")
    if target:
        with open(target, "a", encoding="utf-8") as handle:
            handle.write("\n".join(lines) + "\n")


def run(args):
    map_data = None
    reason = None
    try:
        map_data = _load_map()
    except Exception as error:
        reason = f"journey scope map missing or invalid ({error}); full journey scope"
    contracts = None
    if not reason:
        try:
            contracts = _contracts(Path(args.repo))
            _validate_map_contracts(map_data, *contracts)
        except Exception as error:
            reason = f"journey scope map or contracts invalid ({error}); full journey scope"
            map_data = None
    if args.force_full:
        manifest = _full("--force-full requested", args.base, args.head, map_data)
    elif reason:
        manifest = _full(reason, args.base, args.head, map_data)
    else:
        paths = _changed_paths(Path(args.repo), args.base, args.head)
        if paths is None:
            manifest = _full("base/head unresolvable or git diff failed; full journey scope",
                             args.base, args.head, map_data)
        else:
            try:
                tests, profiles = contracts
                manifest = decide(paths, args.base, args.head, map_data, tests, profiles)
            except Exception as error:
                manifest = _full(
                    f"journey selector contract error ({error}); full journey scope",
                    args.base, args.head, map_data,
                )
    _write_manifest(args.out, manifest)
    _emit(manifest, args.github_output)
    print(f"Journey scope: {manifest['mode']} ({manifest['reason']})")
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True, help="diff base commit SHA")
    parser.add_argument("--head", required=True, help="diff head commit SHA")
    parser.add_argument("--repo", default=".", help="checkout root")
    parser.add_argument("--force-full", action="store_true",
                        help="force the full profile and journey-test set")
    parser.add_argument("--out", default="journey-scope.json",
                        help="manifest output path (default: journey-scope.json)")
    parser.add_argument("--github-output", help="append key/value outputs to this file")
    return run(parser.parse_args(argv))


if __name__ == "__main__":
    sys.exit(main())
