"""Tests for deterministic full-suite sharding and its JUnit union proof."""
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import shard_unit_tests as shard


class ShardUnitTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.test_root = self.root / shard.TEST_ROOT
        self.test_root.mkdir(parents=True)
        self.rows = []
        for name, size in (("RootTest.kt", 7), ("pkg/A.kt", 19),
                           ("pkg/B.java", 11), ("pkg/C.kt", 5),
                           ("other/DTest.kt", 13), ("other/E.kt", 3)):
            path = self.test_root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("x" * size)
            relative = path.relative_to(self.test_root).with_suffix("")
            fqcn = shard.BASE_PACKAGE + "." + ".".join(relative.parts)
            self.rows.append((fqcn, path, size))

    def test_partition_is_complete_disjoint_deterministic_and_balanced(self):
        first = shard.partition(self.rows, 3)
        second = shard.partition(list(reversed(self.rows)), 3)
        self.assertEqual([[row[0] for row in b] for b in first],
                         [[row[0] for row in b] for b in second])
        flattened = [row[0] for bucket in first for row in bucket]
        self.assertCountEqual([row[0] for row in self.rows], flattened)
        self.assertEqual(len(flattened), len(set(flattened)))
        loads = [sum(row[2] for row in bucket) for bucket in first]
        self.assertLessEqual(max(loads) - min(loads), max(row[2] for row in self.rows))

    def test_source_fixtures_are_not_mistaken_for_test_classes(self):
        fixture = self.test_root / "FakeModelEngine.kt"
        fixture.write_text("class FakeModelEngine\n")
        annotated = self.test_root / "UnusualSuite.kt"
        annotated.write_text("class UnusualSuite { @org.junit.jupiter.api.Test fun works() {} }\n")
        multiple = self.test_root / "Multiple.kt"
        multiple.write_text("class AlphaTest\nclass Helper\nclass BetaTest { @Test fun works() {} }\n")
        top_level = self.test_root / "TopLevelSuite.kt"
        top_level.write_text("@Test fun works() {}\n")
        found = {row[0] for row in shard.test_classes(self.root)}
        self.assertNotIn(shard.BASE_PACKAGE + ".FakeModelEngine", found)
        self.assertIn(shard.BASE_PACKAGE + ".UnusualSuite", found)
        self.assertIn(shard.BASE_PACKAGE + ".AlphaTest", found)
        self.assertIn(shard.BASE_PACKAGE + ".BetaTest", found)
        self.assertNotIn(shard.BASE_PACKAGE + ".Multiple", found)
        self.assertIn(shard.BASE_PACKAGE + ".TopLevelSuiteKt", found)

    def test_empty_conventional_test_shell_is_excluded(self):
        empty_shell = self.test_root / "ReleaseJourneyMediaStoreShadowTest.kt"
        empty_shell.write_text("package com.battlesbudz.jarvis.v2.verification\n// pending test\n")
        real_test = self.test_root / "KeptTest.kt"
        real_test.write_text("class KeptTest\n")

        found = {row[0] for row in shard.test_classes(self.root)}
        self.assertNotIn(
            shard.BASE_PACKAGE + ".ReleaseJourneyMediaStoreShadowTest", found)
        self.assertIn(shard.BASE_PACKAGE + ".KeptTest", found)

    def test_abstract_declarations_are_excluded_but_concrete_siblings_remain(self):
        suite = self.test_root / "SharedJourneyTests.kt"
        suite.write_text(
            "abstract class AbstractJourneyTest { @Test fun inheritedCase() {} }\n"
            "class ConcreteJourneyTest { @Test fun concreteCase() {} }\n")

        found = {row[0] for row in shard.test_classes(self.root)}
        self.assertNotIn(shard.BASE_PACKAGE + ".AbstractJourneyTest", found)
        self.assertIn(shard.BASE_PACKAGE + ".ConcreteJourneyTest", found)

    def write_expected(self, path, names, index):
        Path(path).write_text(json.dumps({"schema": 1, "shard": index,
                                         "of": 2, "classes": names}))

    def write_xml(self, folder, classes):
        folder = Path(folder)
        folder.mkdir(parents=True, exist_ok=True)
        cases = "".join(f'<testcase classname="{name}" name="test{n}" />'
                        for n, name in enumerate(classes))
        (folder / "TEST-suite.xml").write_text(
            f'<testsuite tests="{len(classes)}">{cases}</testsuite>')

    def test_verify_passes_and_normalizes_nested_classes(self):
        first = shard.BASE_PACKAGE + ".pkg.A"
        second = shard.BASE_PACKAGE + ".other.DTest"
        expected_a, expected_b = self.root / "a.json", self.root / "b.json"
        self.write_expected(expected_a, [first], 0)
        self.write_expected(expected_b, [second], 1)
        results_a, results_b = self.root / "results-a", self.root / "results-b"
        self.write_xml(results_a, [first + "$Nested"])
        self.write_xml(results_b, [second])
        shard.verify([results_a, results_b], [expected_a, expected_b])

    def test_verify_fails_on_missing_or_duplicate_class(self):
        first = shard.BASE_PACKAGE + ".pkg.A"
        second = shard.BASE_PACKAGE + ".other.DTest"
        expected_a, expected_b = self.root / "a.json", self.root / "b.json"
        self.write_expected(expected_a, [first], 0)
        self.write_expected(expected_b, [second], 1)
        results_a, results_b = self.root / "results-a", self.root / "results-b"
        self.write_xml(results_a, [])
        self.write_xml(results_b, [second])
        with self.assertRaisesRegex(ValueError, "class mismatch"):
            shard.verify([results_a, results_b], [expected_a, expected_b])

        # Expected ownership is disjoint, but the report set catches a class
        # that actually ran on both runners.
        self.write_expected(expected_a, [first], 0)
        self.write_expected(expected_b, [second], 1)
        self.write_xml(results_a, [first])
        self.write_xml(results_b, [first, second])
        with self.assertRaisesRegex(ValueError, "executed by multiple shards"):
            shard.verify([results_a, results_b], [expected_a, expected_b])

        self.write_expected(expected_b, [first, second], 1)
        with self.assertRaisesRegex(ValueError, "assigned to multiple shards"):
            shard.verify([results_a, results_b], [expected_a, expected_b])


if __name__ == "__main__":
    unittest.main()
