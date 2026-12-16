package org.delta.android;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The region map of the 3DS games, drawn from the player's own cartridge.
 *
 * X, Y, Omega Ruby and Alpha Sapphire have one picture and a screen layout with a named pane for each place: a
 * table gives each place's zone and its pane (the pane's name is that number in base 36), and each zone names the
 * outdoor zone it belongs to. Sun, Moon and their sequels have a picture for each island, where a point of the
 * world is at one scale and offset; the zones inside buildings and caves say where in the world they stand.
 *
 * Which files these are, the panes and the scale follow from the notes in PokeDaisy's source; only those facts are
 * used here, and each was checked against the cartridges. The picture format (ETC1) is from Khronos' public
 * description, the layout files from 3dbrew's. EOS ships none of this art.
 */
final class ThreeDsMap {
    private static final int AROUND = 8;
    /**
     * How a point of the world, in the game's units, falls on an island's picture: the scale, then what is added
     * across and down. Sun and Moon's as PokeDaisy measured them; the sequels' from the doors of the healing houses,
     * which the pictures show.
     */
    private static final float[] FIRST = {0.0059f, -11.99f, -26.09f}, SEQUEL = {256 / 50000f, 0, -1};
    private static final int ISLANDS = 5, ZONE7 = 0x54, ZONE6 = 56;

    private record Picture(int width, int height, int[] pixels) {}

    /** A place: which picture it is on and where, in pixels. */
    private record Spot(int picture, int x, int y, boolean outdoors) {}

    private final Picture[] pictures;
    private final GameInfo.Icon marker;
    private final Map<Integer, Spot> spots = new HashMap<>();
    private float[] scale = FIRST;

    private ThreeDsMap(Picture[] pictures, GameInfo.Icon marker) {
        this.pictures = pictures;
        this.marker = marker;
    }

    /**
     * The map before Alola, from the map screen's files in one [pack], the [places] table of [record] bytes a place,
     * and the games' [zones]; [name] is the picture's. Null when they are not as expected.
     */
    static ThreeDsMap region(byte[] pack, String name, byte[] places, int record, byte[] zones) {
        List<String> names = new ArrayList<>();
        int files = (int) u32(pack, 0);
        if (files < 1 || files > 1000 || 4 + 64 * files > pack.length) return null;
        for (int i = 0; i < files; ++i) {
            String each = text(pack, 4 + 64 * i, 64);
            if (each.endsWith(".bclim")) names.add(each);
        }
        Picture map = null, player = null;
        Map<String, float[]> panes = null;
        int number = 0;
        for (int i = 0; i + 0x28 <= pack.length; i += 4) {
            if (is(pack, i, "CLYT") && panes == null) panes = panes(pack, i);
            if (!is(pack, i, "CLIM") || !is(pack, i + 0x14, "imag")) continue;
            String each = number < names.size() ? names.get(number) : "";
            ++number;
            if (!each.equals(name) && !each.equals("hero_obj.bclim")) continue;
            int length = (int) u32(pack, i + 0x24), width = u16(pack, i + 0x1C), height = u16(pack, i + 0x1E);
            if (length > i) return null;
            Picture read = picture(pack, i - length, length, width, height, (int) u32(pack, i + 0x20));
            if (each.equals(name)) map = read;
            else player = read;
        }
        if (map == null || panes == null) return null;
        ThreeDsMap out = new ThreeDsMap(new Picture[]{map}, player == null ? null : new GameInfo.Icon(player.width, player.height, List.of(player.pixels)));
        Map<Integer, Spot> named = new HashMap<>();
        for (int at = 0; at + record <= places.length; at += record) {
            float[] pane = panes.get(Integer.toString(u16(places, at + 4), 36));
            if (pane == null) continue;
            // A pane's place is from the middle of the picture, upward.
            int x = Math.round(map.width / 2f + pane[0]), y = Math.round(map.height / 2f - pane[1]);
            if (x >= 0 && y >= 0 && x < map.width && y < map.height) named.putIfAbsent(u16(places, at), new Spot(0, x, y, false));
        }
        for (int zone = 0; ZONE6 * (zone + 1) <= zones.length; ++zone) {
            Spot spot = named.get(u16(zones, ZONE6 * zone + 0x1A));
            if (spot == null) spot = named.get(zone);
            if (spot != null) out.spots.put(zone, spot);
        }
        return out.spots.isEmpty() ? null : out;
    }

    /** Alola's, from the file with the islands' pictures and the games' [zones]. */
    static ThreeDsMap islands(byte[] pack, byte[] zones, boolean sequel) {
        Picture[] pictures = new Picture[ISLANDS];
        for (int at = 0; at + 0x20 <= pack.length; at += 4) {
            if (!is(pack, at, "SARC") || !is(pack, at + 0x14, "SFAT")) continue;
            int count = u16(pack, at + 0x1A), names = at + 0x20 + 16 * count + 8, data = at + (int) u32(pack, at + 0x0C);
            for (int i = 0; i < count; ++i) {
                int entry = at + 0x20 + 16 * i;
                String name = text(pack, names + 4 * u16(pack, entry + 4), 64);
                if (!name.matches("timg/land_0[1-5]\\.bflim")) continue;
                int from = data + (int) u32(pack, entry + 8), end = data + (int) u32(pack, entry + 12), foot = end - 0x28;
                if (!is(pack, foot, "FLIM")) continue;
                int width = u16(pack, foot + 0x1C), height = u16(pack, foot + 0x1E);
                Picture read = picture(pack, from, foot - from, width, height, pack[foot + 0x22] & 0xFF);
                // Kept on its side.
                pictures[name.charAt(11) - '1'] = read == null || pack[foot + 0x23] != 8 ? read : turned(read);
            }
            break;
        }
        if (pictures[0] == null) return null;
        ThreeDsMap out = new ThreeDsMap(pictures, null);
        if (sequel) out.scale = SEQUEL;
        for (int zone = 0; ZONE7 * (zone + 1) <= zones.length; ++zone) {
            int at = ZONE7 * zone, island = zones[at + 0x3F] - 1;
            if (island < 0 || island >= ISLANDS || pictures[island] == null) continue;
            // A room of a place that is itself entered from outside is where that place is.
            int from = ZONE7 * u16(zones, at + 0x4C);
            if (from + ZONE7 > zones.length || u32(zones, from + 0x44) == 0) from = at;
            long x = u32(zones, from + 0x44), z = u32(zones, from + 0x48);
            boolean outdoors = x == 0 && z == 0;
            if (outdoors && zones[at + 0x4F] == 0) continue;
            if (outdoors) {
                x = (int) u32(zones, at + 0x10);
                z = (int) u32(zones, at + 0x18);
            }
            out.spots.put(zone, new Spot(island, out.across(x), out.down(z), outdoors));
        }
        return out;
    }

    /**
     * The map with the player in [zone]; on Alola's islands outdoors, at [x] and [z] of the world when known (else
     * NaN). Null when the zone is on no map.
     */
    GameInfo.WorldMap draw(int zone, float x, float z) {
        Spot spot = spots.get(zone);
        if (spot == null) return pictures.length > 1 ? null
                : new GameInfo.WorldMap(pictures[0].width, pictures[0].height, pictures[0].pixels, -1, -1, 0, 0, -1, -1, marker);
        Picture map = pictures[spot.picture];
        int across = spot.x, down = spot.y;
        if (spot.outdoors && !Float.isNaN(x) && !Float.isNaN(z)) {
            across = across(x);
            down = down(z);
        }
        if (across < 0 || down < 0 || across >= map.width || down >= map.height) {
            return new GameInfo.WorldMap(map.width, map.height, map.pixels, -1, -1, 0, 0, -1, -1, marker);
        }
        int left = Math.max(0, across - AROUND), top = Math.max(0, down - AROUND);
        return new GameInfo.WorldMap(map.width, map.height, map.pixels, left, top, Math.min(map.width, across + AROUND) - left,
                Math.min(map.height, down + AROUND) - top, across - 4, down - 4, marker);
    }

    private int across(float x) { return Math.round(scale[1] + scale[0] * x); }

    private int down(float z) { return Math.round(scale[2] + scale[0] * z); }

    // --- the files ---

    /** A layout's panes: how far each is from the middle, by name. */
    private static Map<String, float[]> panes(byte[] file, int start) {
        Map<String, float[]> out = new HashMap<>();
        int at = start + u16(file, start + 6), parts = (int) u32(file, start + 0x10);
        for (int i = 0; i < parts && at + 8 <= file.length; ++i) {
            int size = (int) u32(file, at + 4);
            if (size < 8) break;
            String kind = text(file, at, 4);
            if (kind.matches("(pan|pic|bnd|txt|wnd)1") && at + 0x2C <= file.length) {
                out.put(text(file, at + 0x0C, 16), new float[]{Float.intBitsToFloat((int) u32(file, at + 0x24)), Float.intBitsToFloat((int) u32(file, at + 0x28))});
            }
            at += size;
        }
        return out;
    }

    private static Picture turned(Picture from) {
        int[] out = new int[from.pixels.length];
        for (int y = 0; y < from.height; ++y) {
            for (int x = 0; x < from.width; ++x) out[x * from.height + y] = from.pixels[y * from.width + x];
        }
        return new Picture(from.height, from.width, out);
    }

    /**
     * A picture in one of the console's formats: 8 (16 bits a pixel, 4 each) in squares of 8 by 8 in Morton order, or 10
     * and 11 (ETC1, with transparency in 11) in the same squares, each of four blocks. Rows are a power of two long.
     */
    private static Picture picture(byte[] data, int from, int length, int width, int height, int format) {
        int across = power(width), down = power(height), end = from + length;
        if (width < 1 || height < 1 || from < 0 || end > data.length || across * (long) down > 1 << 20) return null;
        int[] out = new int[width * height];
        if (format == 8) {
            for (int i = 0; i < across * down && from + 2 * i + 2 <= end; ++i) {
                int tile = i >> 6, x = tile % (across / 8) * 8 + (i & 1 | i >> 1 & 2 | i >> 2 & 4);
                int y = tile / (across / 8) * 8 + (i >> 1 & 1 | i >> 2 & 2 | i >> 3 & 4), pixel = u16(data, from + 2 * i);
                if (x < width && y < height) {
                    out[y * width + x] = (pixel & 15) * 17 << 24 | (pixel >> 12) * 17 << 16 | (pixel >> 8 & 15) * 17 << 8 | (pixel >> 4 & 15) * 17;
                }
            }
            return new Picture(width, height, out);
        }
        if (format != 10 && format != 11) return null;
        int size = format == 11 ? 16 : 8;
        int[] block = new int[16];
        for (int i = 0; i < across * down / 16 && from + size * (i + 1) <= end; ++i) {
            int at = from + size * i, tile = i >> 2;
            int left = tile % (across / 8) * 8 + (i & 1) * 4, top = tile / (across / 8) * 8 + (i >> 1 & 1) * 4;
            etc1(data, at + size - 8, block);
            for (int p = 0; p < 16; ++p) {
                int x = left + p / 4, y = top + p % 4; // Down first, then across.
                if (x >= width || y >= height) continue;
                int alpha = format == 10 ? 255 : (data[at + p / 2] >> (p % 2 * 4) & 15) * 17;
                out[y * width + x] = alpha == 0 ? 0 : alpha << 24 | block[p];
            }
        }
        return new Picture(width, height, out);
    }

    private static final int[][] STEPS = {{2, 8}, {5, 17}, {9, 29}, {13, 42}, {18, 60}, {24, 80}, {33, 106}, {47, 183}};

    /** One block of 4 by 4: two halves, each with a colour, and for each pixel how much lighter or darker it is. */
    private static void etc1(byte[] data, int at, int[] out) {
        long picks = u32(data, at), head = u32(data, at + 4);
        boolean rows = (head & 1) != 0, near = (head & 2) != 0;
        int[][] colours = new int[2][3];
        for (int c = 0; c < 3; ++c) {
            int pair = (int) (head >> (24 - 8 * c) & 0xFF);
            if (near) {
                int first = pair >> 3, second = first + ((pair & 7) << 29 >> 29) & 31;
                colours[0][c] = first << 3 | first >> 2;
                colours[1][c] = second << 3 | second >> 2;
            } else {
                colours[0][c] = (pair >> 4) * 17;
                colours[1][c] = (pair & 15) * 17;
            }
        }
        for (int p = 0; p < 16; ++p) {
            int half = (rows ? p % 4 : p / 4) >> 1;
            int step = STEPS[(int) (head >> (half == 0 ? 5 : 2) & 7)][(int) (picks >> p & 1)];
            if ((picks >> (p + 16) & 1) != 0) step = -step;
            int rgb = 0;
            for (int c = 0; c < 3; ++c) rgb = rgb << 8 | Math.max(0, Math.min(255, colours[half][c] + step));
            out[p] = rgb;
        }
    }

    private static int power(int size) { return Integer.highestOneBit(Math.max(8, size) * 2 - 1); }

    private static boolean is(byte[] data, int at, String magic) {
        if (at < 0 || at + magic.length() > data.length) return false;
        for (int i = 0; i < magic.length(); ++i) if (data[at + i] != magic.charAt(i)) return false;
        return true;
    }

    private static String text(byte[] data, int at, int most) {
        int end = at;
        while (end < data.length && end < at + most && data[end] != 0) ++end;
        return at >= end ? "" : GameInfo.ascii(data, at, end - at);
    }

    private static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    private static long u32(byte[] b, int off) { return u16(b, off) | (long) u16(b, off + 2) << 16; }
}
