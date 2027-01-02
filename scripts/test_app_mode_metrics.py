#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""scripts/app-mode-metrics.py: the summary of AppModeMetrics' lines, and the rollback conditions."""

import importlib.util
import json
import os
import tempfile
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("amm", os.path.join(HERE, "app-mode-metrics.py"))
amm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(amm)


def fp(pss, swap, procs, crashes=0):
    return {"procs": procs, "pss_kb": pss, "swap_kb": swap, "crashes": crashes, "largest": []}


def lines(footprint_mb, warm_ms, cold, storm=0, crashes=0):
    evs = [{"ev": "rest", "boot": 1, "grace_cpu_ms": 900, "top_cpu": [{"comm": "backboardd", "cpu_ms": storm}],
            "fp": fp(footprint_mb * 1024, 0, 150, crashes)},
           {"ev": "rest", "boot": 1, "fp": fp(1, 1, 1)}]  # a later footprint of the boot: not M1
    for i, ms in enumerate(warm_ms):
        evs.append({"ev": "open", "boot": 1, "ms": ms, "cold": False, "boot_ms": 0})
    for _ in range(cold):
        evs.append({"ev": "open", "boot": 1, "ms": 9000, "cold": True, "boot_ms": 0})
    evs.append({"ev": "wake", "boot": 1, "ms": 40, "stopped_cpu_ms": 0})
    return evs


class Metrics(unittest.TestCase):
    def write(self, evs, zipped=False):
        d = tempfile.mkdtemp()
        text = "\n".join(json.dumps(e) for e in evs) + "\n{cut"
        if not zipped:
            p = os.path.join(d, amm.NAME)
            with open(p, "w") as f:
                f.write(text)
            return p
        p = os.path.join(d, "logs.zip")
        with zipfile.ZipFile(p, "w") as z:
            z.writestr(amm.NAME, text)
        return p

    def test_summary(self):
        s = amm.summary(amm.events(self.write(lines(2000, [500, 700, 900], cold=1), zipped=True)))
        self.assertEqual(s["boots"], 1)
        self.assertEqual(s["M1_footprint_mb"], 2000)
        self.assertEqual(s["M2_procs"], 150)
        self.assertEqual(s["M3_warm_p50_ms"], 700)
        self.assertEqual(s["M4_cold_share"], 0.25)
        self.assertEqual(s["M5_storms"], [])

    def test_kept(self):
        base = amm.summary(lines(2000, [1500, 2000], cold=3))
        cand = amm.summary(lines(1500, [600, 800], cold=1))
        self.assertEqual(amm.compare(base, cand), [])

    def test_rollback(self):
        base = amm.summary(lines(2000, [600], cold=0))
        cand = amm.summary(lines(2200, [900], cold=0, storm=8000, crashes=2))
        fails = amm.compare(base, cand)
        self.assertEqual(len(fails), 4, fails)


if __name__ == "__main__":
    unittest.main()
