"""Exercise the metadata guards on the exact public sampler binaries; no inference."""
import argparse
import json
from pathlib import Path
import struct
import tempfile

from repair_sampler_dependencies import (Elf, TARGETS, TARGET_BYTES, OUTPUTS,
    TOOL_SHA256, harden_and_verify, repair, sha)


def verify(input_dir, tool):
    checks = []
    with tempfile.TemporaryDirectory(prefix='sampler-contracts-') as temp:
        # Fingerprint and attempt the exact transform for both inputs before
        # enforcing any pin. This makes one CI failure useful for the next run.
        reports, failures = {}, []
        try:
            tool_sha = sha(tool.read_bytes())
            tool_error = None
        except OSError as error:
            tool_sha = None
            tool_error = f'{type(error).__name__}: {error}'
        tool_ok = tool_sha == TOOL_SHA256
        for name in TARGETS:
            try:
                original = (input_dir / name).read_bytes()
            except OSError as error:
                reports[name] = {'input_sha256': None, 'input_bytes': None,
                                 'expected_input_sha256': TARGETS[name],
                                 'expected_input_bytes': TARGET_BYTES.get(name),
                                 'input_unavailable': f'{type(error).__name__}: {error}',
                                 'output_sha256': None, 'output_bytes': None,
                                 'derivation_unavailable': 'input unavailable'}
                failures.append(f'{name} input unavailable: {type(error).__name__}: {error}; '
                                f'expected sha256={TARGETS[name]} bytes={TARGET_BYTES.get(name, "not pinned")}')
                continue
            input_sha = sha(original)
            report = {'input_sha256': input_sha, 'input_bytes': len(original),
                      'expected_input_sha256': TARGETS[name],
                      'expected_input_bytes': TARGET_BYTES.get(name)}
            reports[name] = report
            if input_sha != TARGETS[name] or (name in TARGET_BYTES and len(original) != TARGET_BYTES[name]):
                failures.append(f'{name} input: observed sha256={input_sha} bytes={len(original)}; '
                    f'expected sha256={TARGETS[name]} bytes={TARGET_BYTES.get(name, "not pinned")}')
            if tool_ok:
                try:
                    intermediate = Path(temp)/(name+'.observed')
                    intermediate.write_bytes(original)
                    import subprocess
                    subprocess.run([str(tool.resolve()), '--page-size', '16384', '--add-needed',
                                    'liblitertlm_jni.so', str(intermediate)], check=True, timeout=20,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                    patched = intermediate.read_bytes()
                    final, receipt = harden_and_verify(original, patched)
                    report.update(output_sha256=sha(final), output_bytes=len(final),
                                  expected_output_sha256=OUTPUTS[name],
                                  derivation='safe metadata transform succeeded')
                    if sha(final) != OUTPUTS[name]:
                        failures.append(f'{name} derived output: observed sha256={sha(final)} bytes={len(final)}; '
                                        f'expected sha256={OUTPUTS[name]} bytes=not pinned')
                except Exception as error:
                    report.update(output_sha256=None, output_bytes=None,
                                  derivation_unavailable=f'{type(error).__name__}: {error}')
                    failures.append(f'{name} derived output unavailable: {type(error).__name__}: {error}')
            else:
                report.update(output_sha256=None, output_bytes=None,
                              derivation_unavailable=f'PatchELF pin mismatch: observed sha256={tool_sha} '
                                                      f'expected sha256={TOOL_SHA256}')
        if not tool_ok:
            failures.append(f'PatchELF tool pin mismatch: observed sha256={tool_sha} expected sha256={TOOL_SHA256}'
                            + (f' unavailable={tool_error}' if tool_error else ''))
        if failures:
            details = '\n'.join(failures)
            inventory = json.dumps(reports, sort_keys=True)
            raise ValueError('Sampler derivation pin audit failed; no output accepted.\n'
                             + details + '\nObserved sampler inventory: ' + inventory)

        for name in TARGETS:
            original = (input_dir / name).read_bytes()
            path = Path(temp) / name
            receipt = repair(input_dir/name, path, tool)
            final = path.read_bytes()
            # Recreate the exact intermediate to test guards before hardening.
            import subprocess
            intermediate = Path(temp)/(name+'.intermediate')
            intermediate.write_bytes(original)
            subprocess.run([str(tool.resolve()), '--page-size', '16384', '--add-needed',
                            'liblitertlm_jni.so', str(intermediate)], check=True, timeout=20)
            patched = intermediate.read_bytes()
            result, _ = harden_and_verify(original, patched)
            assert result == final and sha(final) == OUTPUTS[name]
            checks.append(name+': exact output and reproducibility')
            elf, old = Elf(patched), Elf(original)

            def rejected(label, data):
                try:
                    harden_and_verify(original, bytes(data))
                except ValueError:
                    checks.append(name+': rejects '+label)
                else:
                    raise AssertionError(label)

            for section, label in [('.text', 'code corruption'), ('.rodata', 'readonly data corruption'),
                                   ('.rela.plt', 'relocation corruption'),
                                   ('.note.android.ident', 'platform note corruption')]:
                data = bytearray(patched)
                data[elf.section(section)[4]] ^= 1
                rejected(label, data)
            data = bytearray(patched)
            index = next(i for i, p in enumerate(elf.ph) if p[0] == 0x6474e552)
            struct.pack_into('<Q', data, elf.phoff+index*56+40, 16384)
            rejected('RELRO coverage change', data)
            data = bytearray(patched)
            index = next(i for i, p in enumerate(elf.ph) if p[0] == 1 and p not in old.ph)
            struct.pack_into('<I', data, elf.phoff+index*56+4, 7)
            rejected('metadata writable-executable', data)
            data = bytearray(patched)
            struct.pack_into('<q', data, elf.section('.dynamic')[4], 21)
            rejected('dynamic debugger write tag', data)
            data = bytearray(patched)
            data[elf.section('.dynstr')[4]+1] ^= 1
            rejected('old string-table prefix mutation', data)
            data = bytearray(patched)
            flag_index = next(i for i, (tag, _) in enumerate(elf.dynamic()) if tag == 30)
            flag_offset = elf.section('.dynamic')[4] + flag_index*16 + 8
            struct.pack_into('<Q', data, flag_offset, struct.unpack_from('<Q', data, flag_offset)[0] | 4)
            rejected('DF_TEXTREL', data)
            data = bytearray(patched)
            string_index = next(i for i, (tag, _) in enumerate(elf.dynamic()) if tag == 5)
            string_offset = elf.section('.dynamic')[4] + string_index*16 + 8
            struct.pack_into('<Q', data, string_offset, elf.section('.dynstr')[3]+1)
            rejected('dynamic string pointer mismatch', data)
            rejected('missing provider', original)
    return {'passed': True, 'check_count': len(checks), 'checks': checks,
            'android_load_proven': False, 'scope': 'Exact-input ELF derivation and mutation guards only'}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input-dir', type=Path, required=True)
    parser.add_argument('--tool', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    args.out.write_text(json.dumps(verify(args.input_dir, args.tool), indent=2)+'\n')
