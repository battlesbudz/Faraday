"""Synthetic coverage for the sampler verifier's supported relocation formats."""
import struct
import unittest

from repair_sampler_dependencies import (dynamic_relocations,
    plain_rela_relocations, relr_relocations, section_relocations,
    relocation_audit, REVIEWED_RELOCATION_WIDTHS)


class FakeElf:
    def __init__(self, sections):
        self.sections = {name: (index, (0, kind, 0, 0, 0, len(data), 0, 0, 8, entsize))
                         for index, (name, kind, data, entsize) in enumerate(sections)}
        self.data = {name: payload for name, _, payload, _ in sections}
        # One original writable LOAD spanning the synthetic relocation slots.
        self.ph = [(1, 6, 0, 0x1000, 0, 0x1000, 0x1000, 0x1000)]

    def section(self, name):
        return self.sections[name][1]

    def bytes_for(self, section):
        name = next(name for name, (_, candidate) in self.sections.items() if candidate is section)
        return self.data[name]


class RelocationFormatsTest(unittest.TestCase):
    def test_plain_rela_reads_offset_and_info(self):
        data = struct.pack('<QQqQQq', 0x1230, (2 << 32) | 1027, -8,
                           0x4560, (1 << 32) | 257, 99)
        self.assertEqual(plain_rela_relocations(data),
                         [(0x1230, (2 << 32) | 1027), (0x4560, (1 << 32) | 257)])

    def test_plain_sht_rela_selected_for_rela_dyn(self):
        data = struct.pack('<QQq', 0x3000, (1 << 32) | 1025, 4)
        elf = FakeElf([('.rela.dyn', 4, data, 24)])
        self.assertEqual(section_relocations(elf, '.rela.dyn'),
                         [(0x3000, (1 << 32) | 1025)])

    def test_relr_addresses_and_bitmap_slots_are_relative(self):
        # Address relocates 0x1000. Bitmap bits 1 and 3 target the next and
        # third slots; the following address is independently based at 0x2000.
        data = struct.pack('<QQQ', 0x1000, 0x0b, 0x2000)
        self.assertEqual(relr_relocations(data),
                         [(0x1000, 1027), (0x1008, 1027), (0x1018, 1027),
                          (0x2000, 1027)])

    def test_relr_section_selected_by_sht_relr(self):
        elf = FakeElf([('.relr.dyn', 19, struct.pack('<Q', 0x8000), 8)])
        self.assertEqual(dynamic_relocations(elf), [(0x8000, 1027)])

    def test_both_rela_and_relr_sections_are_verified(self):
        rela = struct.pack('<QQq', 0x4000, 1026, 0)
        relr = struct.pack('<Q', 0x5000)
        elf = FakeElf([('.rela.dyn', 4, rela, 24), ('.relr.dyn', 19, relr, 8)])
        self.assertEqual(dynamic_relocations(elf), [(0x4000, 1026), (0x5000, 1027)])

    def test_reviewed_tls_and_irelative_kinds_have_slot_widths(self):
        # Canonical AArch64 numbering: 1028 DTPMOD64, 1029 DTPREL64,
        # 1030 TPREL64, 1031 TLSDESC (16-byte descriptor), 1032 IRELATIVE.
        self.assertEqual([REVIEWED_RELOCATION_WIDTHS[k] for k in range(1028, 1033)],
                         [8, 8, 8, 16, 8])
        entries = b''.join(struct.pack('<QQq', 0x1100 + i * 0x20, kind, 0)
                           for i, kind in enumerate(range(1028, 1033)))
        elf = FakeElf([('.rela.dyn', 4, entries, 24)])
        counts, violations = relocation_audit(elf)
        self.assertEqual(counts, {kind: 1 for kind in range(1028, 1033)})
        self.assertEqual(violations, [])

    def test_histogram_includes_unreviewed_copy_and_reports_range_violation(self):
        entries = struct.pack('<QQqQQq', 0x1ff8, 1031, 0, 0x1200, 1024, 0)
        elf = FakeElf([('.rela.dyn', 4, entries, 24)])
        counts, violations = relocation_audit(elf)
        self.assertEqual(counts, {1024: 1, 1031: 1})
        # TLSDESC needs both words inside the original writable LOAD.
        self.assertEqual(violations, [{'kind': 1031, 'offset': 0x1ff8, 'width': 16}])


if __name__ == '__main__':
    unittest.main()
