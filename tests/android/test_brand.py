# SPDX-License-Identifier: GPL-3.0-or-later

"""Hydra 18's identity and guest version, checked without an Android SDK or a device."""

from pathlib import Path
import re
import sys
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"
APP_ID = "io.github.vhydralabs.hydra18"
JAVA = ROOT / "app/src/dev/idroid/panel"
# Where the upstream project's name is meant: the attribution, and iOS's older helper app.
UPSTREAM_STRINGS = {"about_upstream", "about_trademark"}


def read(path):
    return (ROOT / path).read_text(encoding="utf-8")


def resources():
    for path in sorted((ROOT / "app/res").glob("values*/*.xml")):
        for node in ET.parse(path).getroot():
            if node.tag in ("string", "plurals", "string-array"):
                yield path.parent.name, node.get("name"), "".join(node.itertext())


class Identity(unittest.TestCase):
    def test_name(self):
        app = ET.parse(ROOT / "app/AndroidManifest.xml").getroot().find("application")
        self.assertEqual(app.get(ANDROID + "label"), "@string/app_name")
        names = [(q, text) for q, name, text in resources() if name == "app_name"]
        self.assertEqual(names, [("values", "Hydra 18")])

    def test_no_old_name_in_text(self):
        left = [(q, name) for q, name, text in resources()
                if name not in UPSTREAM_STRINGS and "iDroid" in text.replace("iDroid Clip", "")]
        self.assertEqual(left, [])

    def test_application_id(self):
        root = ET.parse(ROOT / "app/AndroidManifest.xml").getroot()
        self.assertEqual(root.get("package"), APP_ID)
        authorities = {p.get(ANDROID + "authorities") for p in root.iter("provider")}
        self.assertEqual(authorities, {f"{APP_ID}.{n}" for n in ("files", "logs", "privilege", "shizuku")})
        for java, suffix in (("IosFiles", "files"), ("LogProvider", "logs"), ("PrivilegeBinderProvider", "privilege")):
            self.assertIn(f'AUTHORITY = "{APP_ID}.{suffix}"', (JAVA / f"{java}.java").read_text(encoding="utf-8"))
        self.assertIn(f'PACKAGE_ID = "{APP_ID}"', (JAVA / "MacDesktop.java").read_text(encoding="utf-8"))
        self.assertIn(f"PKG={APP_ID}\n", read("scripts/device.sh"))
        self.assertIn(f'android:targetPackage="{APP_ID}"', read("app/res/xml/shortcuts.xml"))
        # The classes stay in their Java package, so the manifest names them in full.
        for tag in ("activity", "service", "provider"):
            for node in root.iter(tag):
                self.assertFalse(node.get(ANDROID + "name").startswith("."), node.get(ANDROID + "name"))
        self.assertIn("--custom-package dev.idroid.panel", read("scripts/build-apk.sh"))

    def test_updates_come_from_this_fork(self):
        self.assertIn('REPO = "vHydraLabs/iDroidSMA37"', (JAVA / "UpdateSite.java").read_text(encoding="utf-8"))
        self.assertIn("NAME=Hydra18-", read(".github/workflows/apk.yml"))

    def test_picture_is_generated(self):
        sys.path.insert(0, str(ROOT / "tools"))
        sys.dont_write_bytecode = True
        import gen_logo
        for path, text in gen_logo.outputs().items():
            self.assertEqual(read(path), text, f"{path}: run python3 tools/gen_logo.py")


class Resources(unittest.TestCase):
    def test_java_names_only_what_exists(self):
        have = {}
        for path in (ROOT / "app/res/values").glob("*.xml"):
            for node in ET.parse(path).getroot():
                have.setdefault(node.tag, set()).add((node.get("name") or "").replace(".", "_"))
        missing = {(path.name, kind, name) for path in JAVA.glob("*.java")
                   for kind, name in re.findall(r"(?<![\w.])R\.(string|color|dimen|plurals)\.(\w+)",
                                                path.read_text(encoding="utf-8"))
                   if name not in have.get(kind, set())}
        self.assertEqual(missing, set())


class Version(unittest.TestCase):
    """The name says 18; the system that is booted is still the one the profiles name."""

    def test_profiles_are_not_relabelled(self):
        profiles = re.findall(r'\b(?:PHONE|WATCH|PAD|MAC)\("[^"]+", "[^"]+", "[^"]+", "(\w+)", "([\d.]+)", "(\w+)"',
                              (JAVA / "Device.java").read_text(encoding="utf-8"))
        self.assertEqual(len(profiles), 4)
        for system, version, build in profiles:
            self.assertTrue(version.startswith("27."), (system, version, build))

    def test_about_says_which_system_runs(self):
        texts = {(q, name): text for q, name, text in resources()}
        for qualifier in ("values", "values-es"):
            self.assertIn("%1$s %2$s", texts[qualifier, "about_system"])
        self.assertIn("getString(R.string.about_system, device.system, device.version)",
                      (JAVA / "SettingsActivity.java").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
