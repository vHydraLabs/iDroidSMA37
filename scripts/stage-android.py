#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Stage Hydra 16 under its own package without a mass source-tree rename."""
from pathlib import Path
import sys

SOURCE = Path(__file__).resolve().parents[1] / "app"
PACKAGE = b"dev.vhydra.a37"


def relocate(data):
    for sep in (b".", b"/", b"_"):
        data = data.replace(b"dev.idroid.panel".replace(b".", sep), PACKAGE.replace(b".", sep))
    return data


def stage(destination):
    destination.mkdir(parents=True, exist_ok=False)
    for path in SOURCE.rglob("*"):
        relative = path.relative_to(SOURCE)
        if relative.parts[0] not in ("AndroidManifest.xml", "src", "jni", "res") or not path.is_file():
            continue
        target = destination / relocate(relative.as_posix().encode()).decode()
        target.parent.mkdir(parents=True, exist_ok=True)
        data = path.read_bytes()
        if path.suffix in (".java", ".c", ".h", ".xml"):
            data = relocate(data)
        target.write_bytes(data)


if __name__ == "__main__":
    stage(Path(sys.argv[1]))
