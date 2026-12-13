import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import verify_sampler_derivation as target


class SamplerMismatchReporting(unittest.TestCase):
    def test_reports_both_input_and_derived_identities_before_failing(self):
        names = list(target.TARGETS)
        observed = {names[0]: b'observed opencl', names[1]: b'observed webgpu'}
        outputs = {names[0]: b'derived opencl', names[1]: b'derived webgpu'}
        fake_sha = lambda data: hashlib.sha256(data).hexdigest()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            inputs = root / 'inputs'
            inputs.mkdir()
            tool = root / 'patchelf'
            tool.write_bytes(b'pinned fixture tool')
            for name, payload in observed.items():
                (inputs / name).write_bytes(payload)
            expected_inputs = {name: fake_sha(b'expected ' + name.encode()) for name in names}
            expected_outputs = {name: fake_sha(b'expected output ' + name.encode()) for name in names}
            expected_output_bytes = {name: len(outputs[name]) for name in names}
            with patch.multiple(target, TARGETS=expected_inputs, TARGET_BYTES={},
                                OUTPUTS=expected_outputs, OUTPUT_BYTES=expected_output_bytes,
                                TOOL_SHA256=fake_sha(tool.read_bytes())), \
                 patch.object(target, 'harden_and_verify', side_effect=lambda original, _patched:
                              (outputs[next(name for name, payload in observed.items() if payload == original)], {})), \
                 patch('subprocess.run'):
                with self.assertRaises(ValueError) as raised:
                    target.verify(inputs, tool)
        message = str(raised.exception)
        for name in names:
            self.assertIn(name, message)
            self.assertIn(f'observed sha256={fake_sha(observed[name])} bytes={len(observed[name])}', message)
            self.assertIn(f'observed sha256={fake_sha(outputs[name])} bytes={len(outputs[name])}', message)
            self.assertIn(f'"output_sha256": "{fake_sha(outputs[name])}"', message)


if __name__ == '__main__':
    unittest.main()
