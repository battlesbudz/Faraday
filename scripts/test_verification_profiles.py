"""The declared emulator matrix and its required evidence cannot drift independently."""
import contextlib
import copy
from datetime import datetime, timedelta, timezone
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import subprocess
import sys
from verification.artifacts import ArtifactError
from verification.profiles import (artifact_name, artifact_requirements, load_profiles, PROFILES,
                                   select_artifacts)


class ProfileContractTest(unittest.TestCase):
    def setUp(self):
        self.original = json.loads(PROFILES.read_text())
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / 'profiles.json'

    def test_matrix_only_filters_in_contract_order_and_rejects_unknown_or_empty_ids(self):
        script = Path(__file__).parent / 'verification' / 'profiles.py'
        result = subprocess.run([sys.executable, str(script), 'matrix', '--only', '36-16k-normal,30-phone-normal'],
                                capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        matrix = json.loads(result.stdout)
        self.assertEqual(['30-phone-normal', '36-16k-normal'], [p['id'] for p in matrix['include']])
        for value in ('', 'unknown-profile', '30-phone-normal,'):
            with self.subTest(value=value):
                failed = subprocess.run([sys.executable, str(script), 'matrix', '--only', value],
                                        capture_output=True, text=True)
                self.assertNotEqual(0, failed.returncode)

    def test_select_scope_file_filters_profile_requirements(self):
        import verification.profiles as profiles_module
        scope_path = Path(self.temp.name) / 'scope.json'
        scope_path.write_text(json.dumps({'schema': 1, 'mode': 'scoped', 'profiles': ['36-16k-normal']}))
        manifest_path = Path(self.temp.name) / 'manifest.json'
        manifest_path.write_text('{}')
        requirements_seen = []
        def selected(*args, **kwargs):
            requirements_seen.extend(kwargs['requirements'])
            return [{'id': 456}]
        with patch.object(profiles_module, 'select_artifacts', side_effect=selected), \
             patch.object(sys, 'argv', ['profiles.py', 'select', '--manifest', str(manifest_path), '--run-id', '1',
                                        '--head-sha', 'a' * 40, '--scope-file', str(scope_path)]), \
             contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, profiles_module.main())
        self.assertEqual(1, len(requirements_seen))
        self.assertIn('36-16k-normal', requirements_seen[0][0])

    def test_all_declared_profiles_have_unique_required_artifacts_and_producers(self):
        profiles = load_profiles()
        requirements = artifact_requirements(profiles)
        self.assertEqual(len(profiles), len(requirements))
        self.assertEqual(len(profiles), len({name for name, _ in requirements}))
        for profile, (name, producer) in zip(profiles, requirements):
            self.assertEqual(artifact_name(profile), name)
            self.assertIn(f"{profile['id']} / {profile['apk']}", producer)
        self.assertEqual({30, 35, 36}, {p['api'] for p in profiles})
        self.assertEqual(5, len(profiles))
        self.assertTrue(any(p['api'] == 36 for p in profiles))
        self.assertTrue(any(p['screen_profile'] == 'foldable' for p in profiles))
        foldable = next(profile for profile in profiles if profile['screen_profile'] == 'foldable')
        self.assertEqual('pixel_fold', foldable['device_profile'])
        large_page = [p for p in profiles if p['page_size'] == 16384]
        self.assertEqual(1, len(large_page))
        self.assertEqual(('36-16k-normal', 36, 'google_apis_ps16k', 'app-release'),
                         tuple(large_page[0][key] for key in ('id', 'api', 'target', 'apk')))
        self.assertTrue(any(p['api'] == 35 and p['page_size'] == 4096 for p in profiles))
        self.assertEqual({'30-phone-normal': 900, '35-phone-compact': 900,
                          '36-phone-normal': 900, '36-foldable-compact': 1200,
                          '36-16k-normal': 900},
                         {p['id']: p['instrumentation_timeout'] for p in profiles})
        for profile in profiles:
            self.assertEqual(('ubuntu-latest', 'x86_64', 'kvm', 300, 40),
                             tuple(profile[key] for key in ('runner', 'arch', 'acceleration', 'boot_timeout', 'job_timeout')))

    def test_retired_api29_and_default_software_image_are_rejected(self):
        for changes in ({'api': 29}, {'target': 'default'}, {'runner': 'macos-15'},
                        {'arch': 'arm64-v8a'}, {'acceleration': 'software'}):
            contract = copy.deepcopy(self.original)
            contract['profiles'][0].update(changes)
            self.path.write_text(json.dumps(contract))
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                load_profiles(self.path)

    def test_duplicate_id_or_identical_profile_rejected(self):
        for change_id in (False, True):
            contract = copy.deepcopy(self.original)
            extra = copy.deepcopy(contract['profiles'][0])
            if change_id:
                extra['id'] = 'another-id'
            contract['profiles'].append(extra)
            self.path.write_text(json.dumps(contract))
            with self.subTest(change_id=change_id), self.assertRaisesRegex(ValueError, 'Duplicate'):
                load_profiles(self.path)

    def test_missing_or_invalid_required_fields_rejected(self):
        for key, value in [('api', True), ('apk', '../old'), ('id', 'bad/id'),
                           ('page_size', 8192), ('target', 'google_apis_ps16k'),
                           ('screen_profile', 'unverified'), ('device_profile', 'pixel_2;other')]:
            contract = copy.deepcopy(self.original)
            contract['profiles'][0][key] = value
            self.path.write_text(json.dumps(contract))
            with self.subTest(key=key), self.assertRaises(ValueError):
                load_profiles(self.path)
        contract = copy.deepcopy(self.original)
        del contract['profiles'][0]['page_size']
        self.path.write_text(json.dumps(contract))
        with self.assertRaises(ValueError):
            load_profiles(self.path)

    def test_empty_contract_rejected(self):
        self.path.write_text(json.dumps({'schema': 1, 'profiles': []}))
        with self.assertRaises(ValueError):
            load_profiles(self.path)

    def test_invalid_provisioning_values_and_timeout_types_rejected(self):
        for key, value in [('runner', 'self-hosted'), ('arch', 'armeabi-v7a'), ('acceleration', 'automatic'),
                           ('boot_timeout', True), ('boot_timeout', '900'), ('boot_timeout', 900.0),
                           ('boot_timeout', 299), ('boot_timeout', 901), ('job_timeout', False),
                           ('job_timeout', '60'), ('job_timeout', 60.0), ('job_timeout', 39), ('job_timeout', 91)]:
            contract = copy.deepcopy(self.original)
            contract['profiles'][0][key] = value
            self.path.write_text(json.dumps(contract))
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                load_profiles(self.path)

    def test_retired_software_budgets_cannot_reenter_supported_profiles(self):
        for index in range(len(self.original['profiles'])):
            for key, value in (('instrumentation_timeout', True), ('instrumentation_timeout', 900.0),
                               ('instrumentation_timeout', '900'), ('instrumentation_timeout', 899),
                               ('instrumentation_timeout', 901), ('instrumentation_timeout', 2400),
                               ('job_timeout', 60), ('job_timeout', 90), ('boot_timeout', 900)):
                contract = copy.deepcopy(self.original)
                contract['profiles'][index][key] = value
                self.path.write_text(json.dumps(contract))
                with self.subTest(index=index, key=key, value=value), self.assertRaises(ValueError):
                    load_profiles(self.path)

    def test_fold_main_capacity_is_exact_and_cannot_spread_to_other_profiles(self):
        for index, profile in enumerate(self.original['profiles']):
            allowed = 1200 if profile['id'] == '36-foldable-compact' else 900
            for value in (allowed - 1, allowed + 1, float(allowed), str(allowed),
                          900 if allowed == 1200 else 1200):
                contract = copy.deepcopy(self.original)
                contract['profiles'][index]['instrumentation_timeout'] = value
                self.path.write_text(json.dumps(contract))
                with self.subTest(profile=profile['id'], value=value), self.assertRaises(ValueError):
                    load_profiles(self.path)

    def test_fold_main_capacity_requires_the_named_device_configuration(self):
        for changes in ({'id': 'another-fold'}, {'api': 35}, {'apk': 'app-release'},
                        {'screen_profile': 'phone'}, {'device_profile': 'pixel_2'},
                        {'page_size': 16384, 'target': 'google_apis_ps16k'}):
            contract = copy.deepcopy(self.original)
            foldable = next(p for p in contract['profiles'] if p['id'] == '36-foldable-compact')
            foldable.update(changes)
            self.path.write_text(json.dumps(contract))
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                load_profiles(self.path)

    def test_provisioning_fields_are_required_and_cannot_be_silently_defaulted(self):
        for key in ('runner', 'arch', 'acceleration', 'boot_timeout', 'job_timeout', 'instrumentation_timeout'):
            contract = copy.deepcopy(self.original)
            del contract['profiles'][0][key]
            self.path.write_text(json.dumps(contract))
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, 'fields'):
                load_profiles(self.path)

    def test_exact_sdk_foldable_id_with_spaces_is_supported(self):
        contract = copy.deepcopy(self.original)
        foldable = next(profile for profile in contract['profiles'] if profile['screen_profile'] == 'foldable')
        foldable['device_profile'] = '7.6in Foldable'
        self.path.write_text(json.dumps(contract))
        actual = next(profile for profile in load_profiles(self.path) if profile['id'] == foldable['id'])
        self.assertEqual('7.6in Foldable', actual['device_profile'])

    def test_spaced_foldable_id_does_not_admit_arbitrary_or_unsafe_names(self):
        for value in ('pixel 2', 'Another Foldable', '7.6in Foldable ', ' 7.6in Foldable',
                      '7.6in  Foldable', '7.6in\tFoldable', '7.6in Foldable\n', '7.6in Foldable\r',
                      '7.6in\x00Foldable', '"7.6in Foldable"', "7.6in 'Foldable'", '7.6in Foldable;other',
                      '7.6in Foldable$(other)'):
            contract = copy.deepcopy(self.original)
            next(profile for profile in contract['profiles'] if profile['screen_profile'] == 'foldable')['device_profile'] = value
            self.path.write_text(json.dumps(contract))
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, 'device profile'):
                load_profiles(self.path)


class FakeClock:
    def __init__(self):
        self.now = 0.0
        self.sleeps = []

    def monotonic(self):
        return self.now

    def sleep(self, seconds):
        self.sleeps.append(seconds)
        self.now += seconds


class ProfileSelectionWaitTest(unittest.TestCase):
    RUN_ID = 35755200903
    SHA = 'a' * 40

    @staticmethod
    def iso(seconds):
        return (datetime(2026, 9, 22, 16, 0, tzinfo=timezone.utc) +
                timedelta(seconds=seconds)).isoformat().replace('+00:00', 'Z')

    def manifest(self, *, status='completed', conclusion='success'):
        profile = load_profiles()[0]
        requirement = artifact_requirements([profile])[0]
        name, producer = requirement
        completed = status == 'completed'
        data = {
            'schema': 1, 'repository': 'owner/repo',
            'run': {'id': self.RUN_ID, 'head_sha': self.SHA, 'attempt': 1},
            'jobs': [{'name': producer, 'attempt': 1, 'run_id': self.RUN_ID,
                      'head_sha': self.SHA, 'status': status,
                      'conclusion': conclusion if completed else None,
                      'started_at': self.iso(0),
                      'completed_at': self.iso(100) if completed else None}],
            'artifacts': [{'id': 1, 'name': name,
                           'workflow_run': {'id': self.RUN_ID, 'head_sha': self.SHA},
                           'created_at': self.iso(90), 'expired': False,
                           'archive_download_url':
                               'https://api.github.com/repos/owner/repo/actions/artifacts/1/zip'}],
        }
        return data, requirement

    def settle(self, data, requirement, clock, **kwargs):
        with contextlib.redirect_stderr(io.StringIO()):
            return select_artifacts(data, run_id=self.RUN_ID, head_sha=self.SHA,
                                    requirements=[requirement], sleep=clock.sleep,
                                    monotonic=clock.monotonic, **kwargs)

    def test_not_complete_then_complete_succeeds(self):
        clock = FakeClock()
        data, requirement = self.manifest(status='in_progress')
        complete, _ = self.manifest()
        refetches = []

        def refetch(current):
            refetches.append(current)
            return complete

        selected = self.settle(data, requirement, clock, refetch=refetch)
        self.assertEqual([1], [item['id'] for item in selected])
        self.assertEqual(1, len(refetches))
        self.assertEqual([10], clock.sleeps)

    def test_completed_failure_fails_fast_without_waiting(self):
        clock = FakeClock()
        data, requirement = self.manifest(conclusion='failure')

        def refetch(current):
            raise AssertionError('must not refetch a completed producer')

        with self.assertRaisesRegex(ArtifactError, 'Latest producer did not succeed'):
            self.settle(data, requirement, clock, refetch=refetch, require_success=True)
        self.assertEqual([], clock.sleeps)

    def test_still_incomplete_after_window_raises_the_same_error(self):
        clock = FakeClock()
        data, requirement = self.manifest(status='in_progress')
        incomplete, _ = self.manifest(status='in_progress')

        with self.assertRaisesRegex(
                ArtifactError, f'Incomplete producer job: {requirement[1]}'):
            self.settle(data, requirement, clock, refetch=lambda current: incomplete,
                        wait_seconds=35)
        self.assertEqual([10, 15, 10], clock.sleeps)


if __name__ == '__main__':
    unittest.main()
