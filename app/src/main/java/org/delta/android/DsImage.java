package org.delta.android;

import java.util.ArrayList;
import java.util.List;

/**
 * The few pieces of the DS games' image files EOS reads: palettes (NCLR, "RLCN" in the file), 4-bit
 * and 8-bit tile images (NCGR, "RGCN") tile maps (NSCR, "RCSN") and cells (NCER, "RECN"). Each starts with a 16-byte header and then
 * one chunk, whose own header says where its data begins. Layout from the public format notes.
 */
final class DsImage {
    private DsImage() {}

    /** Whether [file] starts with [magic], as the DS stores it (byte-reversed, e.g. "RLCN"). */
    static boolean is(byte[] file, String magic) {
        return file != null && file.length >= 0x20 && GameInfo.ascii(file, 0, 4).equals(magic);
    }

    /** The 16 colours of [bank] in a palette file, in ARGB with colour 0 clear; null when it is too short. */
    static int[] palette(byte[] nclr, int bank) {
        if (!is(nclr, "RLCN")) return null;
        int data = 16 + 8 + (int) u32(nclr, 16 + 20);
        if (data + 32 * (bank + 1) > nclr.length) return null;
        int[] out = new int[16];
        for (int i = 1; i < 16; ++i) out[i] = colour(u16(nclr, data + 32 * bank + 2 * i));
        return out;
    }

    /** The first [count] colours of a palette file, all opaque, for 8-bit pictures; null when it is too short. */
    static int[] colours(byte[] nclr, int count) {
        if (!is(nclr, "RLCN")) return null;
        long data = 16 + 8 + u32(nclr, 16 + 20);
        if (data + 2L * count > nclr.length) return null;
        int[] out = new int[count];
        for (int i = 0; i < count; ++i) out[i] = colour(u16(nclr, (int) data + 2 * i));
        return out;
    }

    /** Where the pixels of a tile image start, or -1 when they are not 4 bits a pixel or run short of [least] bytes. */
    static int pixels(byte[] ncgr, int least) { return pixels(ncgr, 3, least); }

    /** The same for a picture of 8 bits a pixel. */
    static int bytePixels(byte[] ncgr, int least) { return pixels(ncgr, 4, least); }

    private static int pixels(byte[] ncgr, int depth, int least) {
        if (!is(ncgr, "RGCN") || ncgr.length < 16 + 0x20 || u32(ncgr, 16 + 12) != depth) return -1;
        long at = 16 + 8 + u32(ncgr, 16 + 0x1C);
        return at + least <= ncgr.length ? (int) at : -1;
    }

    /** The 16-bit entries of a tile map, [width] x [height] pixels as its header says; null when short. */
    static int[] screen(byte[] nscr, int width, int height) {
        if (!is(nscr, "RCSN") || u16(nscr, 16 + 8) != width || u16(nscr, 16 + 10) != height) return null;
        int count = width / 8 * (height / 8);
        if (16 + 20 + 2 * count > nscr.length) return null;
        int[] out = new int[count];
        for (int i = 0; i < count; ++i) out[i] = u16(nscr, 16 + 20 + 2 * i);
        return out;
    }

    /** Draws the 8x8 tile at [at] (4 bits a pixel) into [out] at ([x], [y]); colour 0 leaves what is there. */
    static void tile(byte[] data, int at, int[] out, int width, int x, int y, boolean flipX, boolean flipY, int[] colours) {
        for (int py = 0; py < 8; ++py) {
            for (int px = 0; px < 8; ++px) {
                int sx = flipX ? 7 - px : px, sy = flipY ? 7 - py : py;
                int value = data[at + sy * 4 + sx / 2] & 0xFF;
                int index = (sx & 1) != 0 ? value >> 4 : value & 15;
                if (index != 0) out[(y + py) * width + x + px] = colours[index];
            }
        }
    }

    /** One sprite of [tilesWide] x [tilesHigh] tiles laid out one after another (1D mapping), from tile [first]. */
    static int[] sprite(byte[] ncgr, int pixels, int first, int tilesWide, int tilesHigh, int[] colours) {
        int width = tilesWide * 8;
        int[] out = new int[width * tilesHigh * 8];
        for (int t = 0; t < tilesWide * tilesHigh; ++t) {
            tile(ncgr, pixels + 32 * (first + t), out, width, t % tilesWide * 8, t / tilesWide * 8, false, false, colours);
        }
        return out;
    }

    /** Widths and heights of sprites by shape (square, wide, tall) and size. */
    private static final int[][] SPRITE_SIZES = {{8, 8, 16, 16, 32, 32, 64, 64}, {16, 8, 32, 8, 32, 16, 64, 32}, {8, 16, 8, 32, 16, 32, 32, 64}};

    /**
     * One cell (a picture made of sprites) of a cell file (NCER, "RECN") with its 4-bit tiles, in
     * [colours], all of a palette file's 256. The cell's point is in the middle of a [size] x [size]
     * square; what falls outside is left out. Null when the file is not as expected.
     */
    static int[] cell(byte[] ncer, byte[] ncgr, int[] colours, int cell, int size) {
        int tiles = pixels(ncgr, 0);
        if (!is(ncer, "RECN") || tiles < 0 || ncer.length < 0x30 || cell >= u16(ncer, 0x18)) return null;
        int count = u16(ncer, 0x18), entry = (u16(ncer, 0x1A) & 1) != 0 ? 16 : 8, shift = (int) u32(ncer, 0x20) & 7;
        long table = 0x18 + u32(ncer, 0x1C), at = table + (long) entry * cell;
        if (table < 0 || table + (long) entry * count > ncer.length) return null;
        int sprites = u16(ncer, (int) at);
        long first = table + (long) entry * count + u32(ncer, (int) at + 4);
        if (first < 0 || first + 6L * sprites > ncer.length) return null;
        int[] out = new int[size * size];
        // The first sprite is in front.
        for (int s = sprites - 1; s >= 0; --s) {
            int a = u16(ncer, (int) first + 6 * s), b = u16(ncer, (int) first + 6 * s + 2), c = u16(ncer, (int) first + 6 * s + 4);
            if (a >> 14 == 3) return null;
            int wide = SPRITE_SIZES[a >> 14][(b >> 14) * 2], high = SPRITE_SIZES[a >> 14][(b >> 14) * 2 + 1];
            int left = size / 2 + ((b & 0x1FF) << 23 >> 23), top = size / 2 + (byte) a, from = tiles + 32 * ((c & 0x3FF) << shift);
            if (from + wide * high / 2 > ncgr.length) return null;
            for (int y = 0; y < high; ++y) {
                for (int x = 0; x < wide; ++x) {
                    int sx = (b & 0x1000) != 0 ? wide - 1 - x : x, sy = (b & 0x2000) != 0 ? high - 1 - y : y;
                    int value = ncgr[from + 32 * (sy / 8 * (wide / 8) + sx / 8) + sy % 8 * 4 + sx % 8 / 2] & 0xFF;
                    int index = (sx & 1) != 0 ? value >> 4 : value & 15, px = left + x, py = top + y;
                    if (index != 0 && px >= 0 && py >= 0 && px < size && py < size) out[py * size + px] = colours[(c >> 12) * 16 + index];
                }
            }
        }
        return out;
    }

    /** Square pictures of [size], each cut to what is drawn and centred in a box that fits them all; null when one is empty. */
    static List<GameInfo.Icon> centred(int[][] art, int size) {
        int[][] bounds = new int[art.length][];
        int width = 0, height = 0;
        for (int n = 0; n < art.length; ++n) {
            if (art[n] == null) return null;
            int left = size, top = size, right = 0, bottom = 0;
            for (int i = 0; i < art[n].length; ++i) {
                if (art[n][i] == 0) continue;
                left = Math.min(left, i % size);
                right = Math.max(right, i % size + 1);
                top = Math.min(top, i / size);
                bottom = Math.max(bottom, i / size + 1);
            }
            if (right <= left || bottom <= top) return null;
            bounds[n] = new int[] {left, top, right - left, bottom - top};
            width = Math.max(width, right - left);
            height = Math.max(height, bottom - top);
        }
        List<GameInfo.Icon> out = new ArrayList<>();
        for (int n = 0; n < art.length; ++n) {
            int[] cut = new int[width * height], box = bounds[n];
            int x = (width - box[2]) / 2, y = (height - box[3]) / 2;
            for (int row = 0; row < box[3]; ++row) {
                System.arraycopy(art[n], (box[1] + row) * size + box[0], cut, (y + row) * width + x, box[2]);
            }
            out.add(new GameInfo.Icon(width, height, List.of(cut)));
        }
        return out;
    }

    static int colour(int bgr) {
        return 0xFF000000 | scale(bgr & 31) << 16 | scale(bgr >> 5 & 31) << 8 | scale(bgr >> 10 & 31);
    }

    private static int scale(int five) { return five << 3 | five >> 2; }

    static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) | (long) (b[off + 1] & 0xFF) << 8 | (long) (b[off + 2] & 0xFF) << 16
                | (long) (b[off + 3] & 0xFF) << 24);
    }
}
