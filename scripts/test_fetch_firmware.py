# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for resumable firmware downloads and the compressed iOS 16 cryptexes."""

import importlib.util
from pathlib import Path
import tempfile
import unittest
import zlib

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("fetch_firmware", ROOT / "docker/fetch-firmware.py")
fetch_firmware = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(fetch_firmware)


class ShortBodyResponse:
    status = 206

    def __init__(self, request):
        self.headers = {"Content-Range": "bytes 0-15/16"}

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def read(self, size):
        return b""


class FetchFirmwareTest(unittest.TestCase):
    def test_streaming_cryptex(self):
        plain = b"test data" * 800000
        encoder = zlib.compressobj(wbits=-zlib.MAX_WBITS)
        packed = encoder.compress(plain) + encoder.flush()
        crc = zlib.crc32(plain)
        for desc, data, size, expected_crc in [
            ("valid", packed, len(plain), crc),
            ("bad CRC", packed, len(plain), crc ^ 1),
            ("truncated", packed[:-1], len(plain), crc),
            ("trailing bytes", packed + b"!", len(plain), crc),
            ("oversized", packed, len(plain) - 1, crc),
        ]:
            with self.subTest(desc), tempfile.TemporaryDirectory() as out:
                path = Path(out) / "cryptex.dmg"
                member = {"basename": path.name, "data": 0, "csize": len(data), "usize": size, "method": 8, "crc": expected_crc}
                path.with_suffix(".dmg.part").write_bytes(data)
                if desc == "valid":
                    fetch_firmware.fetch_member("", out, member)
                    self.assertEqual(path.read_bytes(), plain)
                    self.assertEqual(list(path.parent.iterdir()), [path])
                else:
                    with self.assertRaises(RuntimeError):
                        fetch_firmware.fetch_member("", out, member)
                    self.assertEqual(list(path.parent.iterdir()), [])

    def test_short_body_is_retried_then_fails(self):
        calls = []
        sleeps = []
        original_open = fetch_firmware.urllib.request.urlopen
        original_sleep = fetch_firmware.time.sleep

        def urlopen(request, **kwargs):
            calls.append(request)
            if len(calls) > 30:
                raise KeyboardInterrupt("short body looped without backoff")
            return ShortBodyResponse(request)

        fetch_firmware.urllib.request.urlopen = urlopen
        fetch_firmware.time.sleep = lambda seconds: sleeps.append(seconds)
        try:
            with tempfile.TemporaryDirectory() as out:
                member = {"basename": "member.bin", "data": 0, "csize": 16, "usize": 16, "method": 0, "crc": 0}
                with self.assertRaises(RuntimeError):
                    fetch_firmware.fetch_member("https://example.invalid/archive.ipsw", out, member)
                if len(calls) != 11 or not sleeps:
                    self.fail(f"calls={len(calls)} sleeps={sleeps}")
        finally:
            fetch_firmware.urllib.request.urlopen = original_open
            fetch_firmware.time.sleep = original_sleep


if __name__ == "__main__":
    unittest.main()
