#!/usr/bin/env python3
"""Deterministically split JVM test classes and prove shard report coverage.

Test files map to class names by the same path/stem convention as
select_unit_tests.py. Source declarations cover files with multiple or
differently named top-level test classes. JUnit class names are compared at
that class granularity: a nested class such as FooTest$Nested is normalized to
FooTest. Parameterized JUnit methods retain the same class name and need no
special handling. A report class that cannot be mapped to an expected class
is an error; differing top-level class names are not silently accepted.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shlex
import sys
import xml.etree.ElementTree as ET

BASE_PACKAGE = "com.battlesbudz.jarvis.v2"
TEST_ROOT = Path("app/src/test/java/com/battlesbudz/jarvis/v2")


def test_classes(repo):
    """Return test-bearing file classes, including classes in the root package.

    Most test files use a *Test/*Tests/*Spec suffix. A nonconventional name is
    still included when its source declares JUnit @Test methods or extends
    JUnit 3 TestCase. Plain fixtures in the test source tree are not test
    classes and cannot be expected in JUnit XML.
    """
    root = Path(repo)
    folder = root / TEST_ROOT
    rows = []
    if not folder.is_dir():
        raise ValueError(f"Missing JVM test source directory: {folder}")
    for path in sorted(folder.rglob("*")):
        if path.is_file() and path.suffix in (".kt", ".java"):
            source = path.read_text(encoding="utf-8")
            conventional_test_name = bool(re.search(r"(?:Test|Tests|Spec)$", path.stem))
            junit_test_source = bool(re.search(
                r"@(?:[\w.]+\.)?(?:ParameterizedTest|RepeatedTest|TestFactory|TestTemplate|Test|Theory)\b"
                r"|\b(?:extends\s+|:\s*)TestCase\b", source))
            if not conventional_test_name and not junit_test_source:
                continue
            relative = path.relative_to(folder).with_suffix("")
            package = ".".join((BASE_PACKAGE, *relative.parts[:-1]))
            declarations = re.findall(
                r"(?m)^((?:(?:public|internal|open|abstract|final|data|sealed|private|protected)\s+)*)"
                r"(?:class|object|interface|enum\s+class)\s+(\w+)", source)
            # A conventional filename alone is not evidence of a Gradle test
            # class: empty shells such as package + comment declare nothing.
            if conventional_test_name and not declarations and not junit_test_source:
                continue
            concrete_declarations = [name for modifiers, name in declarations
                                     if not re.search(r"\babstract\b", modifiers)]
            if declarations and not concrete_declarations:
                continue
            named_tests = [name for name in concrete_declarations
                           if re.search(r"(?:Test|Tests|Spec)$", name)]
            if named_tests:
                class_names = named_tests
            elif junit_test_source and concrete_declarations:
                # Support a file whose declared top-level test name differs
                # from the path-derived class used by the selector convention.
                class_names = concrete_declarations
            elif junit_test_source and path.suffix == ".kt":
                # Kotlin top-level @Test functions compile into a file facade.
                class_names = [relative.name + "Kt"]
            else:
                class_names = [relative.name]
            weight = path.stat().st_size / len(class_names)
            for class_name in class_names:
                rows.append((package + "." + class_name, path, weight))
    if not rows:
        raise ValueError(f"No JVM test classes found under {folder}")
    names = [row[0] for row in rows]
    if len(names) != len(set(names)):
        raise ValueError("Multiple JVM test files map to the same class name")
    return rows


def partition(rows, count):
    """LPT greedy bin packing, stable by class name for equal-size files."""
    if count < 1:
        raise ValueError("shard count must be positive")
    bins = [[] for _ in range(count)]
    loads = [0] * count
    for fqcn, path, weight in sorted(rows, key=lambda row: (-row[2], row[0])):
        index = min(range(count), key=lambda i: (loads[i], i))
        bins[index].append((fqcn, path, weight))
        loads[index] += weight
    return bins


def write_expected(path, shard, count, rows):
    payload = {
        "schema": 1,
        "shard": shard,
        "of": count,
        "classes": sorted(row[0] for row in rows),
    }
    Path(path).write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n")


def normalize_class(name):
    """Collapse nested/anonymous generated class suffixes to file class."""
    return name.split("$", 1)[0]


def verify(results_dirs, expected_files):
    if len(results_dirs) != len(expected_files) or not results_dirs:
        raise ValueError("provide one --expected file for every --results-dir")
    expected_by_shard = []
    executed_by_shard = []
    counts = []
    for index, (directory, expected_path) in enumerate(zip(results_dirs, expected_files)):
        raw = json.loads(Path(expected_path).read_text())
        classes = raw.get("classes") if isinstance(raw, dict) else raw
        if not isinstance(classes, list) or any(not isinstance(c, str) for c in classes):
            raise ValueError(f"Invalid expected class list: {expected_path}")
        expected = {normalize_class(c) for c in classes}
        if len(expected) != len(classes):
            raise ValueError(f"Duplicate expected classes in shard {index}")
        tests = set()
        executed = set()
        files = sorted(Path(directory).rglob("TEST-*.xml"))
        if not files:
            raise ValueError(f"No TEST-*.xml files found for shard {index}: {directory}")
        for xml_path in files:
            suite = ET.parse(xml_path).getroot()
            if suite.tag != "testsuite":
                raise ValueError(f"Expected testsuite XML in {xml_path}")
            cases = suite.findall("testcase")
            if int(suite.get("tests", "-1")) != len(cases):
                raise ValueError(f"JUnit testcase count mismatch in {xml_path}")
            if any(int(suite.get(key, "0")) != 0 for key in ("failures", "errors", "skipped")):
                raise ValueError(f"JUnit suite reports failures, errors, or skips in {xml_path}")
            for case in cases:
                classname, name = case.get("classname"), case.get("name")
                if not classname or not name:
                    raise ValueError(f"Unnamed JUnit testcase in {xml_path}")
                if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")):
                    raise ValueError(f"Failed, errored, or skipped JUnit testcase in {xml_path}")
                normalized = normalize_class(classname)
                executed.add(normalized)
                key = (classname, name)
                if key in tests:
                    raise ValueError(f"Duplicate JUnit testcase in shard {index}: {key}")
                tests.add(key)
        expected_by_shard.append(expected)
        executed_by_shard.append(executed)
        counts.append(len(tests))

    ownership = {}
    for index, expected in enumerate(expected_by_shard):
        for classname in expected:
            ownership.setdefault(classname, []).append(index)
    repeated = {name: shards for name, shards in ownership.items() if len(shards) > 1}
    if repeated:
        raise ValueError(f"Expected class assigned to multiple shards: {repeated}")

    all_expected = set().union(*expected_by_shard)
    all_executed = set().union(*executed_by_shard)
    duplicate_execution = {}
    for classname in all_executed:
        shards = [i for i, classes in enumerate(executed_by_shard) if classname in classes]
        if len(shards) > 1:
            duplicate_execution[classname] = shards
    if duplicate_execution:
        raise ValueError(f"Class executed by multiple shards: {duplicate_execution}")
    for index, (expected, executed) in enumerate(zip(expected_by_shard, executed_by_shard)):
        missing = expected - executed
        unexpected = executed - expected
        if missing or unexpected:
            raise ValueError(f"Shard {index} class mismatch: missing={sorted(missing)}, unexpected={sorted(unexpected)}")
    if all_executed != all_expected:
        raise ValueError(f"Union mismatch: missing={sorted(all_expected-all_executed)}, unexpected={sorted(all_executed-all_expected)}")
    for index, count in enumerate(counts):
        print(f"shard {index}: {count} tests, {len(executed_by_shard[index])} classes")
    print(f"total: {sum(counts)} tests, {len(all_executed)} classes")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default=".")
    parser.add_argument("--shard", type=int)
    parser.add_argument("--of", type=int)
    parser.add_argument("--expected-out")
    parser.add_argument("--github-output", action="store_true", help="write gradle_test_args to GITHUB_OUTPUT")
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--results-dir", action="append", default=[])
    parser.add_argument("--expected", action="append", default=[])
    args = parser.parse_args(argv)
    try:
        if args.verify:
            verify(args.results_dir, args.expected)
            return 0
        if args.shard is None or args.of is None or args.expected_out is None:
            parser.error("--shard, --of, and --expected-out are required outside verify mode")
        if not 0 <= args.shard < args.of:
            raise ValueError("shard index must satisfy 0 <= shard < of")
        rows = test_classes(args.repo)
        selected = partition(rows, args.of)[args.shard]
        if not selected:
            raise ValueError(f"Shard {args.shard} is empty; reduce --of")
        write_expected(args.expected_out, args.shard, args.of, selected)
        gradle_args = shlex.join([part for fqcn, _, _ in selected for part in ("--tests", fqcn)])
        if args.github_output:
            output = os.environ.get("GITHUB_OUTPUT")
            if not output:
                raise ValueError("GITHUB_OUTPUT is not set")
            with open(output, "a") as stream:
                stream.write(f"gradle_test_args={gradle_args}\n")
        print(gradle_args)
        return 0
    except (OSError, ValueError, json.JSONDecodeError, ET.ParseError) as error:
        print(f"shard_unit_tests: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
