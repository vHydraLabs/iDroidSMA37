# SPDX-License-Identifier: GPL-3.0-or-later
"""tools/ios-copy.c: an iOS copied from the project's iDroid keeps what tar would lose."""

import os
import shutil
import socket
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "tools" / "ios-copy.c"
CC = shutil.which("cc") or shutil.which("gcc") or shutil.which("clang")


@unittest.skipUnless(CC and hasattr(os, "setxattr"), "needs a C compiler and extended attributes")
class IosCopyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp())
        cls.exe = cls.tmp / "ios-copy"
        subprocess.run([CC, "-O2", "-Wall", "-Wextra", "-Werror", "-o", str(cls.exe), str(SOURCE)], check=True)

    @classmethod
    def tearDownClass(cls):
        for d, subdirs, _ in os.walk(cls.tmp):
            for s in subdirs:
                p = os.path.join(d, s)
                if not os.path.islink(p):
                    os.chmod(p, 0o755)
        shutil.rmtree(cls.tmp)

    def setUp(self):
        self.src = Path(tempfile.mkdtemp(dir=self.tmp))
        self.dst = Path(tempfile.mkdtemp(dir=self.tmp)) / "in"
        try:
            os.setxattr(self.src, "user.probe", b"1")
        except OSError:
            self.skipTest("the file system keeps no user attributes")

    def copy(self, *extra):
        send = subprocess.Popen([str(self.exe), "send", str(self.src)], stdout=subprocess.PIPE)
        recv = subprocess.run([str(self.exe), "recv", str(self.dst), *extra], stdin=send.stdout,
                              capture_output=True, text=True)
        send.stdout.close()
        self.assertEqual(send.wait(), 0)
        return recv

    def test_round_trip(self):
        s = self.src
        (s / "root/sbin").mkdir(parents=True)
        (s / "root/a/firmware").mkdir(parents=True)
        (s / "firmware").mkdir()
        (s / "pad/firmware").mkdir(parents=True)
        (s / "pad/root/ro").mkdir(parents=True)
        launchd = s / "root/sbin/launchd"
        launchd.write_bytes(b"launchd")
        os.chmod(launchd, 0o4755)
        os.setxattr(launchd, "user.idroid.owner", b"\0\0\0\0\xf5\x01\0\0")
        os.setxattr(s / "root/a", "user.idroid.flags", b"a\0b")
        data = os.urandom(3 << 20)
        (s / "root/big").write_bytes(data)
        os.link(s / "root/big", s / "root/big2")
        with open(s / "root/sparse", "wb") as f:
            f.truncate(64 << 20)
            f.seek(40 << 20)
            f.write(b"mid")
        os.symlink("../sbin/launchd", s / "root/a/rel")
        os.symlink("/data/user/0/dev.idroid.panel/files/root", s / "root/abs")
        (s / "firmware/ipsw").write_bytes(b"x")
        (s / "pad/firmware/ipsw").write_bytes(b"y")
        (s / "root/a/firmware/keep").write_bytes(b"z")
        sock = socket.socket(socket.AF_UNIX)
        sock.bind(str(s / "root/g.sock"))
        sock.close()
        os.utime(s / "root/a", (1577923200, 1577923200))
        os.chmod(s / "pad/root/ro", 0o555)

        r = self.copy("dev.idroid.panel", "io.github.vhydralabs.hydra18")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertTrue(r.stdout.strip().splitlines()[-1].startswith("done "))
        d = self.dst
        self.assertEqual((d / "root/big").read_bytes(), data)
        self.assertEqual(os.stat(d / "root/big").st_ino, os.stat(d / "root/big2").st_ino)
        self.assertEqual(os.getxattr(d / "root/sbin/launchd", "user.idroid.owner"), b"\0\0\0\0\xf5\x01\0\0")
        self.assertEqual(os.getxattr(d / "root/a", "user.idroid.flags"), b"a\0b")
        self.assertEqual(os.stat(d / "root/sbin/launchd").st_mode & 0o7777, 0o4755)
        self.assertEqual(os.stat(d / "pad/root/ro").st_mode & 0o7777, 0o555)
        self.assertEqual(int(os.stat(d / "root/a").st_mtime), 1577923200)
        self.assertEqual(os.readlink(d / "root/a/rel"), "../sbin/launchd")
        self.assertEqual(os.readlink(d / "root/abs"), "/data/user/0/io.github.vhydralabs.hydra18/files/root")
        with open(d / "root/sparse", "rb") as f:
            f.seek(40 << 20)
            self.assertEqual(f.read(3), b"mid")
        self.assertEqual(os.path.getsize(d / "root/sparse"), 64 << 20)
        self.assertLess(os.stat(d / "root/sparse").st_blocks * 512, 1 << 20)
        self.assertTrue((d / "root/a/firmware/keep").exists())  # deep in the guest: iOS's own
        self.assertFalse((d / "firmware").exists())
        self.assertFalse((d / "pad/firmware").exists())
        self.assertFalse((d / "root/g.sock").exists())

        size = subprocess.run([str(self.exe), "size", str(s)], capture_output=True, text=True, check=True)
        self.assertGreater(int(size.stdout.split()[0]), len(data))

    def test_cut_stream_fails(self):
        (self.src / "f").write_bytes(os.urandom(1 << 20))
        send = subprocess.run([str(self.exe), "send", str(self.src)], capture_output=True, check=True)
        r = subprocess.run([str(self.exe), "recv", str(self.dst)], input=send.stdout[:1000], capture_output=True)
        self.assertNotEqual(r.returncode, 0)

    def test_paths_out_of_the_folder_are_refused(self):
        stream = bytes([ord("d")]) + (5).to_bytes(2, "little") + b"../up" + bytes(4 + 16 + 2)
        r = subprocess.run([str(self.exe), "recv", str(self.dst)], input=stream, capture_output=True)
        self.assertNotEqual(r.returncode, 0)
        self.assertFalse((self.dst.parent / "up").exists())


if __name__ == "__main__":
    unittest.main()
