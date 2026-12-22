// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Arrays;

/** iPhone 14 only. Member order and expanded lengths match tools/fwprep/install.go. */
final class PhoneFirmware {
    private PhoneFirmware() {}

    static final String MODEL = "iPhone14,7", VERSION = "16.5", BUILD = "20F66";
    static final String FILE = MODEL + "_" + VERSION + "_" + BUILD + "_Restore.ipsw";
    static final String URL = "https://updates.cdn-apple.com/2023SpringFCS/fullrestores/032-85186/"
            + "492CE2DB-EEE7-4294-939F-2E9C5CB3A9DF/" + FILE;
    static final long IPSW_SIZE = 6_764_973_801L;

    // ZIP64 directory of Apple's 20F66 restore archive. Both cryptexes are DEFLATE
    // streams. The System DMG is stored directly and spans more than 4 GiB.
    static final String APP = "096-03536-083.dmg";
    static final String[] MEMBERS = {
            "Firmware/all_flash/DeviceTree.d27ap.im4p", APP, "096-03596-078.dmg", "096-03698-076.dmg"
    };
    static final long[] PACKED = {49_770L, 2_379_179L, 1_123_282_622L, 5_227_222_637L};
    private static final long[] EXPANDED = {49_750L, 10_485_760L, 2_902_458_368L, 5_227_222_637L};
    private static final long[] CRC = {0x205d5837L, 0x27c0c027L, 0x095bc46bL, 0xdae7d990L};

    static boolean matches(int index, int method, long packed, long expanded, long crc) {
        return packed == PACKED[index] && expanded == EXPANDED[index] && crc == CRC[index]
                && method == (packed == expanded ? 0 : 8);
    }

    static boolean complete(String member, long length) {
        for (int i = 0; i < MEMBERS.length; i++)
            if (MEMBERS[i].equals(member)) return length == EXPANDED[i];
        return false;
    }

    /** fwprep publishes the build marker only after both volumes are ready. */
    static boolean ready(File root) {
        File stamp = new File(root, ".system-volume");
        byte[] expected = (BUILD + "\n").getBytes(StandardCharsets.US_ASCII);
        try {
            return Files.isRegularFile(stamp.toPath(), LinkOption.NOFOLLOW_LINKS)
                    && stamp.length() == expected.length
                    && Arrays.equals(expected, Files.readAllBytes(stamp.toPath()))
                    && new File(root, "private/var/.data-volume").isFile();
        } catch (IOException e) {
            return false;
        }
    }
}
