#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Apps-only mode's measurements from a phone (AppModeMetrics), and a change checked against them.

    scripts/app-mode-metrics.py LOGS                 # one build: M1-M6
    scripts/app-mode-metrics.py BASELINE CANDIDATE   # the candidate against the baseline

LOGS is the ZIP of Settings > Support > Share logs, or an app-mode-metrics.jsonl. With two, the
exit status is 1 when the candidate meets a rollback condition (docs/app-mode.md, "Validation").
"""

import json
import statistics
import sys
import zipfile

NAME = "app-mode-metrics.jsonl"
STORM_MS = 5_000  # a process's processor time in one grace period (10 s): more than half a core


def events(path):
    if path.endswith(".zip"):
        with zipfile.ZipFile(path) as z:
            names = [n for n in (NAME + ".1", NAME) if n in z.namelist()]
            text = "".join(z.read(n).decode("utf-8", "replace") for n in names)
    else:
        with open(path, encoding="utf-8") as f:
            text = f.read()
    out = []
    for line in text.splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            out.append(json.loads(line))
        except json.JSONDecodeError:
            pass  # a line cut by a full disk or a kill
    return out


def pct(values, p):
    if not values:
        return None
    s = sorted(values)
    return s[min(len(s) - 1, max(0, round(p / 100 * (len(s) - 1))))]


def summary(evs):
    opens = [e for e in evs if e.get("ev") == "open"]
    rests = [e for e in evs if e.get("ev") == "rest"]
    wakes = [e for e in evs if e.get("ev") == "wake"]
    # M1, M2: the first footprint of each boot, at its first rest.
    first = {}
    for e in rests:
        if "fp" in e and e.get("boot") not in first:
            first[e.get("boot")] = e["fp"]
    fps = list(first.values())
    warm = [e["ms"] for e in opens if not e.get("cold")]
    storms = sorted({t["comm"] for e in rests for t in e.get("top_cpu", []) if t.get("cpu_ms", 0) > STORM_MS})
    crashes = [fp.get("crashes", 0) for fp in fps]
    return {
        "boots": len(first),
        "M1_footprint_mb": statistics.median([(f["pss_kb"] + f["swap_kb"]) / 1024 for f in fps]) if fps else None,
        "M2_procs": statistics.median([f["procs"] for f in fps]) if fps else None,
        "M3_warm_p50_ms": pct(warm, 50),
        "M3_warm_p90_ms": pct(warm, 90),
        "M3_wake_p90_ms": pct([e["ms"] for e in wakes], 90),
        "M4_cold_share": sum(1 for e in opens if e.get("cold")) / len(opens) if opens else None,
        "opens": len(opens),
        "M5_grace_cpu_p90_ms": pct([e["grace_cpu_ms"] for e in rests if "grace_cpu_ms" in e], 90),
        "M5_stopped_cpu_max_ms": max([e.get("stopped_cpu_ms", 0) for e in wakes], default=None),
        "M5_storms": storms,
        "M6_crashes_max": max(crashes) if crashes else None,
        "booted_ms_p50": pct([e["boot_ms"] for e in opens if e.get("boot_ms", 0) > 0], 50),
    }


def compare(base, cand):
    """Rollback conditions: each a reason, empty when the candidate may stay."""
    fails = []
    if cand["M5_storms"]:
        fails.append("a process used more than half a core while hidden: " + ", ".join(cand["M5_storms"]))
    for key, what in (("M3_warm_p90_ms", "warm opening P90"), ("M1_footprint_mb", "footprint")):
        if base[key] is not None and cand[key] is not None and cand[key] > base[key] * 1.05:
            fails.append("%s worse: %.0f against %.0f" % (what, cand[key], base[key]))
    if (base["M6_crashes_max"] is not None and cand["M6_crashes_max"] is not None
            and cand["M6_crashes_max"] > base["M6_crashes_max"]):
        fails.append("more crash reports: %d against %d" % (cand["M6_crashes_max"], base["M6_crashes_max"]))
    if cand["opens"] == 0:
        fails.append("no app was shown")
    return fails


def show(name, s):
    print(name)
    for k, v in s.items():
        print("  %-24s %s" % (k, "%.2f" % v if isinstance(v, float) else v))


def main(argv):
    if len(argv) not in (2, 3):
        print(__doc__.strip(), file=sys.stderr)
        return 2
    base = summary(events(argv[1]))
    show(argv[1], base)
    if len(argv) == 2:
        return 0
    cand = summary(events(argv[2]))
    show(argv[2], cand)
    fails = compare(base, cand)
    for f in fails:
        print("ROLLBACK: " + f)
    if not fails:
        print("kept: no rollback condition met")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
