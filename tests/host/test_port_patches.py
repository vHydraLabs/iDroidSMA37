# SPDX-License-Identifier: GPL-3.0-or-later
"""tools/port_patches.py without a firmware: its masking and the list of patches it reads."""

import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "..", "tools"))
import port_patches  # noqa: E402


class PortPatchesTest(unittest.TestCase):
    def test_branches_match_whatever_their_target(self):
        self.assertEqual(port_patches.mask(0x94000001), port_patches.mask(0x94012345))
        self.assertNotEqual(port_patches.mask(0x94000001), port_patches.mask(0x14000001))  # bl, b

    def test_registers_are_kept(self):
        self.assertNotEqual(port_patches.mask(0xF9400420), port_patches.mask(0xF9400421))  # ldr
        self.assertEqual(port_patches.mask(0xD503237F), 0xD503237F)

    def test_reads_the_check_log(self):
        with tempfile.NamedTemporaryFile("w", suffix=".log", delete=False) as f:
            f.write("patch 0x184301bb4 fits 1\npatch 0x1846ba540 unverified 2\n"
                    "2 patches: 1 fit, 0 differ, 1 unverified, 0 unmapped\n")
        self.addCleanup(os.remove, f.name)
        self.assertEqual(list(port_patches.patches(f.name)),
                         [(0x184301BB4, 1), (0x1846BA540, 2)])


if __name__ == "__main__":
    unittest.main()
