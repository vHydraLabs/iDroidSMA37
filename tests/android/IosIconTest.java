// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/** IosIcon: Apple's CgBI PNG, made here as Xcode makes it, decoded back. */
public class IosIconTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void chunk(ByteArrayOutputStream out, String type, byte[] body) {
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        int n = body.length;
        out.write(n >>> 24); out.write(n >>> 16); out.write(n >>> 8); out.write(n);
        out.write(t, 0, 4);
        out.write(body, 0, n);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(body);
        long c = crc.getValue();
        out.write((int) (c >>> 24)); out.write((int) (c >>> 16)); out.write((int) (c >>> 8)); out.write((int) c);
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c, pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
        return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
    }

    /** A CgBI PNG of argb pixels: premultiplied BGRA, every row with filter row % 5, raw deflate. */
    static byte[] cgbi(int[] argb, int w, int h, boolean cgbiChunk, boolean zlibHeader) {
        int stride = w * 4;
        byte[] prev = new byte[stride];
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        for (int y = 0; y < h; y++) {
            byte[] line = new byte[stride];
            for (int x = 0; x < w; x++) {
                int p = argb[y * w + x], a = p >>> 24, r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
                line[x * 4] = (byte) ((b * a + 127) / 255);
                line[x * 4 + 1] = (byte) ((g * a + 127) / 255);
                line[x * 4 + 2] = (byte) ((r * a + 127) / 255);
                line[x * 4 + 3] = (byte) a;
            }
            int filter = y % 5;
            raw.write(filter);
            for (int i = 0; i < stride; i++) {
                int x = line[i] & 0xFF, left = i >= 4 ? line[i - 4] & 0xFF : 0, up = prev[i] & 0xFF,
                        ul = i >= 4 ? prev[i - 4] & 0xFF : 0;
                int pred = filter == 1 ? left : filter == 2 ? up : filter == 3 ? (left + up) >>> 1
                        : filter == 4 ? paeth(left, up, ul) : 0;
                raw.write((x - pred) & 0xFF);
            }
            prev = line;
        }
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION, !zlibHeader);
        d.setInput(raw.toByteArray());
        d.finish();
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        while (!d.finished()) z.write(buf, 0, d.deflate(buf));
        d.end();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        png.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}, 0, 8);
        if (cgbiChunk) chunk(png, "CgBI", new byte[] {0x50, 0x00, 0x20, 0x06});
        byte[] ihdr = {(byte) (w >>> 24), (byte) (w >>> 16), (byte) (w >>> 8), (byte) w,
                (byte) (h >>> 24), (byte) (h >>> 16), (byte) (h >>> 8), (byte) h, 8, 6, 0, 0, 0};
        chunk(png, "IHDR", ihdr);
        // Split as encoders do, across more than one IDAT.
        byte[] all = z.toByteArray();
        int half = all.length / 2;
        chunk(png, "IDAT", java.util.Arrays.copyOfRange(all, 0, half));
        chunk(png, "IDAT", java.util.Arrays.copyOfRange(all, half, all.length));
        chunk(png, "IEND", new byte[0]);
        return png.toByteArray();
    }

    public static void main(String[] args) throws IOException {
        int w = 60, h = 45;
        int[] argb = new int[w * h];
        Random random = new Random(7);
        for (int i = 0; i < argb.length; i++) {
            int a = i % 7 == 0 ? 0 : i % 3 == 0 ? 255 : 1 + random.nextInt(255);
            argb[i] = (a << 24) | (random.nextInt(256) << 16) | (random.nextInt(256) << 8) | random.nextInt(256);
        }
        int[] size = new int[3];
        int[] got = IosIcon.cgbiPixels(cgbi(argb, w, h, true, false), size);
        check(got != null, "a CgBI icon decodes");
        check(size[0] == w && size[1] == h && size[2] == 1, "its size, and that it is CgBI");
        for (int i = 0; i < argb.length; i++) {
            int want = argb[i], a = want >>> 24;
            check(got[i] >>> 24 == a, "alpha is kept exactly at " + i);
            if (a == 0) continue;
            // Premultiplying loses what a low alpha cannot hold: no more than one step of it.
            int slack = 255 / a + 1;
            for (int shift = 0; shift <= 16; shift += 8) {
                int d = Math.abs(((want >> shift) & 0xFF) - ((got[i] >> shift) & 0xFF));
                check(d <= slack, "channel within " + slack + " at " + i + " (off by " + d + ")");
            }
            if (a == 255) check(got[i] == want, "an opaque pixel is exact at " + i);
        }

        // An ordinary PNG is not CgBI: Android's own decoder takes it.
        int[] plain = new int[3];
        check(IosIcon.cgbiPixels(cgbi(argb, w, h, false, true), plain) == null && plain[2] == 0,
                "an ordinary PNG is left to Android");
        // Cut short: nothing, not a broken picture.
        byte[] whole = cgbi(argb, w, h, true, false);
        int[] cut = new int[3];
        check(IosIcon.cgbiPixels(java.util.Arrays.copyOf(whole, whole.length / 2), cut) == null,
                "a truncated icon decodes to nothing");
        check(IosIcon.cgbiPixels(new byte[10], new int[3]) == null, "too short for a PNG");

        // pngWidth reads IHDR past the CgBI chunk.
        File f = File.createTempFile("icon", ".png");
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(whole);
        }
        check(IosIcon.pngWidth(f) == w, "the width, past the CgBI chunk");
        check(f.delete(), "temporary file removed");
        System.out.println("IosIconTest: ok");
    }
}
