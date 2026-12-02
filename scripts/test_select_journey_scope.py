"""End-to-end contract tests for release journey scope selection."""
import contextlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent / "verification"))
import select_journey_scope as selector

ROOT = Path(__file__).resolve().parents[1]
MAP_PATH = ROOT / "scripts/verification/journey_scope_map.json"
SCENARIOS_PATH = ROOT / "scripts/verification/scenarios.json"
PROFILES_PATH = ROOT / "scripts/verification/profiles.json"
BENCHMARK = "app/src/main/java/com/battlesbudz/jarvis/v2/diagnostics/PipelineBenchmark.kt"
ALWAYS = [
    "test01_setupRequiresAnInstalledModel",
    "test81_smartTurnEndpointPersistsAndNativeControlMatchesPinnedModel",
    "test90_modelSelectionPersistsAcrossRecreation",
]
REDUCED = ["30-phone-normal", "35-phone-compact", "36-phone-normal"]
ALL = REDUCED + ["36-foldable-compact", "36-16k-normal"]


class JourneyScopeSelectorTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.repo = Path(self.temp.name) / "repo"
        self.repo.mkdir()
        for rel in ("scripts/verification/scenarios.json",
                    "scripts/verification/profiles.json"):
            destination = self.repo / rel
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / rel, destination)
        self.base_path = self.repo / BENCHMARK
        self.base_path.parent.mkdir(parents=True, exist_ok=True)
        self.base_path.write_text("package fixture\n// baseline\n", encoding="utf-8")
        self.git("init", "-q")
        self.git("config", "user.email", "journey-scope@example.invalid")
        self.git("config", "user.name", "Journey Scope Test")
        self.git("add", ".")
        self.git("commit", "-qm", "base")
        self.base = self.git("rev-parse", "HEAD").stdout.strip()

    def git(self, *args):
        return subprocess.run(["git", *args], cwd=self.repo, check=True,
                              text=True, capture_output=True)

    def commit(self, message="change"):
        self.git("add", "-A")
        changed = subprocess.run(["git", "diff", "--cached", "--quiet"], cwd=self.repo)
        if changed.returncode == 0:
            return self.git("rev-parse", "HEAD").stdout.strip()
        self.git("commit", "-qm", message)
        return self.git("rev-parse", "HEAD").stdout.strip()

    def add_path(self, rel, body="changed\n"):
        path = self.repo / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(body, encoding="utf-8")
        return path

    def select(self, head=None, extra=(), patch_map=None):
        head = head or self.commit()
        output = Path(self.temp.name) / "scope.json"
        args = ["--base", self.base, "--head", head, "--repo", str(self.repo),
                "--out", str(output), *extra]
        with mock.patch.object(selector, "MAP_PATH", patch_map or MAP_PATH):
            stdout = io.StringIO()
            with contextlib.redirect_stdout(stdout):
                code = selector.main(args)
        self.assertEqual(0, code, stdout.getvalue())
        return json.loads(output.read_text(encoding="utf-8")), stdout.getvalue()

    def test_unclassified_path_falls_back_to_full(self):
        self.add_path("app/src/main/java/com/battlesbudz/jarvis/v2/voice/Other.kt")
        result, _ = self.select()
        self.assertEqual("full", result["mode"])
        self.assertIsNone(result["tests"])
        self.assertIn("unclassified path", result["reason"])

    def test_each_required_trigger_class_falls_back_to_full(self):
        paths = [
            ".github/workflows/check.yml",
            "app/src/main/res/values/strings.xml",
            "app/src/main/java/com/battlesbudz/jarvis/v2/voice/PromptComposer.kt",
            "app/src/main/java/com/battlesbudz/jarvis/v2/JarvisRuntime.kt",
            "app/src/androidTest/java/example/JourneyTest.kt",
        ]
        for index, rel in enumerate(paths):
            with self.subTest(path=rel):
                self.add_path(rel, f"trigger {index}\n")
                result, _ = self.select()
                self.assertEqual("full", result["mode"])
                self.assertIsNone(result["tests"])
                self.assertIn("full trigger", result["reason"])
                self.git("reset", "--hard", self.base)

    def test_benchmark_change_scopes_exact_tests_and_reduced_profiles(self):
        self.base_path.write_text("package fixture\n// benchmark change\n", encoding="utf-8")
        result, output = self.select()
        expected = ALWAYS + [
            "test45_pipelineBenchmarksScoreOriginalAsrPersistAndExportRedactedEvidence"
        ]
        self.assertEqual("scoped", result["mode"])
        self.assertEqual(["benchmark"], result["areas"])
        self.assertEqual(expected, result["tests"])
        self.assertEqual(REDUCED, result["profiles"])
        self.assertIn("tests=" + ",".join(expected), output)

    def test_memory_and_memory_store_union_and_all_profiles(self):
        rel = "app/src/main/java/com/battlesbudz/jarvis/v2/memory/SQLiteMemoryStore.kt"
        self.add_path(rel)
        result, _ = self.select()
        self.assertEqual("scoped", result["mode"])
        self.assertEqual(["memory-store", "memory"], result["areas"])
        self.assertEqual(ALL, result["profiles"])
        self.assertEqual(ALWAYS + [
            "test34_sqliteMigrationPreservesHistoryAndEraseAcrossReopen",
            "test35_sqliteCorruptMigrationAndFailedEraseDoNotLoseData",
            "test36_sqliteExceedsLegacyByteLimitAndSerializesSeparateWriters",
            "test37_sourceArchiveRetainsExplicitHistoryAndExpiresWithoutFactLoss",
            "test38_sourceArchiveUpgradesV1RejectsSecretsAndRollsBackFailure",
            "test24_memoryManagerReviewsCorrectsSearchesAndErases",
            "test25_finalizedTextAndVoiceMemoryIsImmediatelyAvailableToPrompts",
            "test26_memoryCorrectionAndEraseRefreshApprovedPacket",
        ], result["tests"])

    def test_model_store_uses_all_profiles(self):
        self.add_path("app/src/main/java/com/battlesbudz/jarvis/v2/ai/ModelStore.kt")
        result, _ = self.select()
        self.assertEqual("scoped", result["mode"])
        self.assertEqual(["model-store"], result["areas"])
        self.assertEqual(ALL, result["profiles"])

    def test_rename_counts_old_and_new_paths(self):
        (self.repo / "app/src/main/java/com/battlesbudz/jarvis/v2/voice").mkdir()
        self.git("mv", BENCHMARK,
                 "app/src/main/java/com/battlesbudz/jarvis/v2/voice/Unmapped.kt")
        result, _ = self.select()
        self.assertEqual("full", result["mode"])
        self.assertIn("Unmapped.kt", result["reason"])

    def test_deleted_file_is_classified_by_its_old_path(self):
        self.base_path.unlink()
        result, _ = self.select()
        self.assertEqual("scoped", result["mode"])
        self.assertEqual(["benchmark"], result["areas"])
        self.assertEqual(REDUCED, result["profiles"])

    def test_empty_diff_falls_back_to_full(self):
        result, _ = self.select(head=self.base)
        self.assertEqual("full", result["mode"])
        self.assertIn("empty diff", result["reason"])

    def test_invalid_map_falls_back_to_full(self):
        invalid = Path(self.temp.name) / "invalid-map.json"
        invalid.write_text("{not json", encoding="utf-8")
        self.add_path("app/src/main/java/com/battlesbudz/jarvis/v2/voice/Unrelated.kt")
        result, _ = self.select(patch_map=invalid)
        self.assertEqual("full", result["mode"])
        self.assertIsNone(result["tests"])
        self.assertIn("map missing or invalid", result["reason"])

    def test_scoped_names_and_profiles_validate_against_real_contracts(self):
        test_names = set(json.loads(SCENARIOS_PATH.read_text())["tests"])
        profile_ids = {profile["id"] for profile in
                       json.loads(PROFILES_PATH.read_text())["profiles"]}
        for area in json.loads(MAP_PATH.read_text())["areas"]:
            self.assertTrue(set(area["tests"]).issubset(test_names), area["id"])
        self.assertTrue(set(ALWAYS).issubset(test_names))
        self.assertTrue(set(ALL).issubset(profile_ids))
        self.assertTrue(set(REDUCED).issubset(profile_ids))

    def test_force_full_writes_github_outputs_and_manifest(self):
        github_output = Path(self.temp.name) / "github-output"
        result, _ = self.select(extra=("--force-full", "--github-output", str(github_output)))
        self.assertEqual("full", result["mode"])
        self.assertEqual(ALL, result["profiles"])
        self.assertIsNone(result["tests"])
        emitted = github_output.read_text(encoding="utf-8")
        self.assertIn("mode=full", emitted)
        self.assertIn("profiles=" + ",".join(ALL), emitted)
        self.assertIn("tests=\n", emitted)


if __name__ == "__main__":
    unittest.main()
