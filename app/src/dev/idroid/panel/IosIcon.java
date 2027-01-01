// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * The icons of iOS apps, as their bundles have them (AppMode). Xcode writes an app's icon images
 * as Apple's "CgBI" PNG: a CgBI chunk before IHDR, a raw deflate stream with no zlib header, and
 * premultiplied BGRA pixels, none of which Android's decoder reads. Plain Java, with no Android
 * class, for tests/android/IosIconTest.java.
 */
final class IosIcon {
    private IosIcon() { }

    static int pngWidth(File f) {
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            byte[] head = new byte[8];
            in.readFully(head);
            // Chunks up to IHDR (a CgBI chunk may come first).
            for (int i = 0; i < 4; i++) {
                int length = in.readInt();
                byte[] type = new byte[4];
                in.readFully(type);
                if ("IHDR".equals(new String(type, StandardCharsets.US_ASCII))) return in.readInt();
                if (in.skipBytes(length + 4) != length + 4) return 0;
            }
        } catch (IOException e) {
            return 0;
        }
        return 0;
    }

    /**
     * A CgBI PNG's pixels, as Android's ARGB: null where it is none or of a kind not handled.
     * size: its width and height, and 1 where it is CgBI at all (0: an ordinary PNG, or none).
     * 
     */
    static int[] cgbiPixels(byte[] data, int[] size) {
        size[0] = size[1] = size[2] = 0;
        if (data.length < 33) return null;
        int width = 0, height = 0, depth = 0, colour = 0, interlace = 0;
        boolean cgbi = false;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        int at = 8;
        while (at + 8 <= data.length) {
            int length = readInt(data, at);
            String type = new String(data, at + 4, 4, StandardCharsets.US_ASCII);
            int body = at + 8;
            if (length < 0 || body + length > data.length) break;
            switch (type) {
                case "CgBI": cgbi = true; break;
                case "IHDR":
                    width = readInt(data, body);
                    height = readInt(data, body + 4);
                    depth = data[body + 8] & 0xFF;
                    colour = data[body + 9] & 0xFF;
                    interlace = data[body + 12] & 0xFF;
                    break;
                case "IDAT": idat.write(data, body, length); break;
                default: break;
            }
            if ("IEND".equals(type)) break;
            at = body + length + 4;
        }
        if (!cgbi) return null;
        size[2] = 1;
        // Icons are 8-bit RGBA (colour type 6), not interlaced; nothing else is handled here.
        if (depth != 8 || colour != 6 || interlace != 0 || width <= 0 || height <= 0
                || width > 4096 || height > 4096) return null;
        int stride = width * 4;
        byte[] raw = new byte[(stride + 1) * height];
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(idat.toByteArray());
            int got = 0;
            while (got < raw.length && !inflater.finished()) {
                int n = inflater.inflate(raw, got, raw.length - got);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                got += n;
            }
            if (got < raw.length) return null;
        } catch (DataFormatException e) {
            return null;
        } finally {
            inflater.end();
        }
        byte[] line = new byte[stride], previous = new byte[stride];
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            int filter = raw[y * (stride + 1)] & 0xFF;
            System.arraycopy(raw, y * (stride + 1) + 1, line, 0, stride);
            unfilter(filter, line, previous, 4);
            for (int x = 0; x < width; x++) {
                int b = line[x * 4] & 0xFF, g = line[x * 4 + 1] & 0xFF,
                        r = line[x * 4 + 2] & 0xFF, a = line[x * 4 + 3] & 0xFF;
                if (a != 0 && a != 255) {  // premultiplied
                    r = Math.min(255, (r * 255 + a / 2) / a);
                    g = Math.min(255, (g * 255 + a / 2) / a);
                    b = Math.min(255, (b * 255 + a / 2) / a);
                }
                pixels[y * width + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
            byte[] t = previous;
            previous = line;
            line = t;
        }
        size[0] = width;
        size[1] = height;
        return pixels;
    }

    private static int readInt(byte[] d, int at) {
        return ((d[at] & 0xFF) << 24) | ((d[at + 1] & 0xFF) << 16) | ((d[at + 2] & 0xFF) << 8) | (d[at + 3] & 0xFF);
    }

    /** PNG's five scanline filters, undone in place. */
    private static void unfilter(int filter, byte[] line, byte[] prev, int bpp) {
        for (int i = 0; i < line.length; i++) {
            int x = line[i] & 0xFF;
            int a = i >= bpp ? line[i - bpp] & 0xFF : 0;
            int b = prev[i] & 0xFF;
            int c = i >= bpp ? prev[i - bpp] & 0xFF : 0;
            switch (filter) {
                case 1: x += a; break;
                case 2: x += b; break;
                case 3: x += (a + b) >>> 1; break;
                case 4: {
                    int p = a + b - c, pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
                    x += pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
                    break;
                }
                default: break;
            }
            line[i] = (byte) x;
        }
    }
}
