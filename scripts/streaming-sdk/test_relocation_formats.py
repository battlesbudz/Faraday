"""Synthetic coverage for the sampler verifier's supported relocation formats."""
import struct
import unittest

from repair_sampler_dependencies import (dynamic_relocations,
    plain_rela_relocations, relr_relocations, section_relocations)


class FakeElf:
    def __init__(self, sections):
        self.sections = {name: (index, (0, kind, 0, 0, 0, len(data), 0, 0, 8, entsize))
                         for index, (name, kind, data, entsize) in enumerate(sections)}
        self.data = {name: payload for name, _, payload, _ in sections}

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


if __name__ == '__main__':
    unittest.main()
