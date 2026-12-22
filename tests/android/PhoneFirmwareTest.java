// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Host checks. Optionally pass an IPSW to compare its actual ZIP64 member directory. */
public final class PhoneFirmwareTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) throws IOException {
        Path root = Files.createTempDirectory("phone-root");
        Path stamp = root.resolve(".system-volume");
        Path data = root.resolve("private/var/.data-volume");
        try {
            check(!PhoneFirmware.ready(root.toFile()), "missing volumes");
            Files.write(stamp, "20F66\n".getBytes("US-ASCII"));
            check(!PhoneFirmware.ready(root.toFile()), "missing data");
            Files.createDirectories(data.getParent());
            Files.createFile(data);
            check(PhoneFirmware.ready(root.toFile()), "complete installation");
            Files.write(stamp, "24B156\n".getBytes("US-ASCII"));
            check(!PhoneFirmware.ready(root.toFile()), "old phone");
        } finally {
            Files.deleteIfExists(stamp);
            Files.deleteIfExists(data);
            Files.deleteIfExists(data.getParent());
            Files.deleteIfExists(root.resolve("private"));
            Files.deleteIfExists(root);
        }
        check(PhoneFirmware.URL.endsWith("/iPhone14,7_16.5_20F66_Restore.ipsw"), "wrong iPhone build");
        check(PhoneFirmware.IPSW_SIZE == 6_764_973_801L, "wrong IPSW size");
        check(PhoneFirmware.APP.equals("096-03536-083.dmg"), "App cryptex");
        String[] names = {"Firmware/all_flash/DeviceTree.d27ap.im4p", "096-03536-083.dmg",
                "096-03596-078.dmg", "096-03698-076.dmg"};
        long[] sizes = {49_750L, 10_485_760L, 2_902_458_368L, 5_227_222_637L};
        long[] crc = {0x205d5837L, 0x27c0c027L, 0x095bc46bL, 0xdae7d990L};
        check(names.length == PhoneFirmware.MEMBERS.length, "member count");
        long total = 0;
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            int method = i == 3 ? ZipEntry.STORED : ZipEntry.DEFLATED;
            long packed = PhoneFirmware.PACKED[i];
            total += packed;
            check(PhoneFirmware.MEMBERS[i].equals(name), name);
            check(PhoneFirmware.matches(i, method, packed, sizes[i], crc[i]), name);
            check(!PhoneFirmware.matches(i, 8 - method, packed, sizes[i], crc[i]), "method " + name);
            check(!PhoneFirmware.matches(i, method, packed + 1, sizes[i], crc[i]), "packed " + name);
            check(!PhoneFirmware.matches(i, method, packed, sizes[i] + 1, crc[i]), "expanded " + name);
            check(!PhoneFirmware.matches(i, method, packed, sizes[i], crc[i] ^ 1L), "checksum " + name);
            check(PhoneFirmware.complete(name, sizes[i]), "expanded file " + name);
            check(!PhoneFirmware.complete(name, sizes[i] - 1), "truncated file " + name);
        }
        check(total == 6_352_934_208L, "download bytes " + total);
        check(!PhoneFirmware.complete(names[0], 51_568L), "24B156 device tree");
        if (args.length != 0) {
            File file = new File(args[0]);
            check(file.length() == PhoneFirmware.IPSW_SIZE, "local IPSW size");
            try (ZipFile archive = new ZipFile(file)) {
                for (int i = 0; i < names.length; i++) {
                    ZipEntry m = archive.getEntry(names[i]);
                    check(m != null && PhoneFirmware.matches(i, m.getMethod(), m.getCompressedSize(),
                            m.getSize(), m.getCrc()), "local IPSW member " + names[i]);
                }
            }
        }
        System.out.println("PhoneFirmwareTest passed");
    }
}
