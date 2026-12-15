package org.delta.android;

import java.util.List;

/**
 * The region map of FireRed and LeafGreen, drawn from the player's own cartridge the way the game
 * draws it: four screens (Kanto and three of the Sevii Islands) of 8x8 tiles, and a table of where each
 * map section sits on them.
 *
 * Layout from pret's pokefirered (src/region_map.c and its symbol file). The table of section corners
 * is found by its first entries (Pallet Town at 4,11, Viridian City at 4,8, Pewter City at 4,4,
 * Cerulean City at 14,3), which appear once in the ROM; the art sits at fixed distances before it in
 * the same file's data, and each piece is checked before it is used, so a ROM laid out otherwise gets
 * no map rather than a wrong one. EOS ships none of this art.
 */
final class KantoMap {
    private static final long ROM = 0x08000000L;
    private static final int TILES_WIDE = 30, TILES_HIGH = 20, FIRST_SECTION = 0x58, SECTIONS = 198;
    /** The section grid starts this many tiles in from the screen's top-left corner. */
    private static final int GRID_INSET = 4;
    private static final byte[] FIRST_CORNERS = {4, 0, 11, 0, 4, 0, 8, 0, 4, 0, 4, 0, 14, 0, 3, 0};
    // Distances back from the corner table to the other data of region_map.c.
    private static final int PALETTE = 0x2B84, TILES = 0x2844, SEVII_SECTIONS = 0x3BC, NAMES = 0x1B4, NAME_COUNT = 109;
    private static final int[] SCREENS = {0x15C4, 0x1364, 0x1254, 0x1170};
    private static final int RED_HEAD = 0x293C, LEAF_HEAD = 0x28C4, RED_PALETTE = 0x2BE4, LEAF_PALETTE = 0x2BC4;
    /** Map types (constants/map_types.h) whose own size says nothing about where they are on the map. */
    private static final int UNDERGROUND = 4, INDOOR = 8, SECRET_BASE = 9;

    private final int[] palette = new int[80];
    private final byte[] tiles, corners, sizes, sevii;
    private final byte[][] screens = new byte[SCREENS.length][];
    private final int[][] drawn = new int[SCREENS.length][];
    private final int[][] crops = new int[SCREENS.length][];
    private final GameInfo.Icon redHead, leafHead;
    /** Where sMapNames, a pointer to each section's name from the first, starts in the ROM. */
    final int namesAt;

    private KantoMap(byte[] rom, int table) {
        for (int i = 0; i < palette.length; ++i) palette[i] = colour(u16(rom, table - PALETTE + 2 * i));
        tiles = lz(rom, table - TILES);
        for (int s = 0; s < SCREENS.length; ++s) screens[s] = lz(rom, table - SCREENS[s]);
        corners = java.util.Arrays.copyOfRange(rom, table, table + 4 * SECTIONS);
        sizes = java.util.Arrays.copyOfRange(rom, table + 4 * SECTIONS, table + 8 * SECTIONS);
        sevii = java.util.Arrays.copyOfRange(rom, table - SEVII_SECTIONS, table - SEVII_SECTIONS + 90);
        redHead = head(rom, table - RED_HEAD, table - RED_PALETTE);
        leafHead = head(rom, table - LEAF_HEAD, table - LEAF_PALETTE);
        namesAt = table - NAMES;
    }

    /** The map in [rom], or null when its data is not where FireRed and LeafGreen keep it. */
    static KantoMap find(byte[] rom) {
        for (int at = SCREENS[0]; at + 8 * SECTIONS <= rom.length; at += 4) {
            boolean match = true;
            for (int i = 0; i < FIRST_CORNERS.length && match; ++i) match = rom[at + i] == FIRST_CORNERS[i];
            if (!match) continue;
            if (!compressed(rom, at - TILES, 0x2000, 0x4000)) return null;
            for (int distance : SCREENS) {
                if (!compressed(rom, at - distance, TILES_WIDE * TILES_HIGH * 2, TILES_WIDE * TILES_HIGH * 2)) return null;
            }
            try {
                return new KantoMap(rom, at);
            } catch (RuntimeException error) {
                Logs.w("The region map data did not decode", error);
                return null;
            }
        }
        return null;
    }

    /**
     * The map for [section], with the player at ([x], [y]) on a map of [mapWidth] x [mapHeight] blocks of
     * type [mapType]; [female] picks the icon.
     */
    GameInfo.WorldMap draw(int section, int mapType, int x, int y, int mapWidth, int mapHeight, boolean female) {
        int index = section - FIRST_SECTION;
        boolean known = index >= 0 && index < SECTIONS && u16(sizes, 4 * index) > 0;
        int screen = known ? screenOf(section) : 0;
        int[] pixels = render(screen);
        int[] crop = crops[screen];
        int width = crop[2] - crop[0], height = crop[3] - crop[1];
        int[] shown = new int[width * height];
        for (int row = 0; row < height; ++row) {
            System.arraycopy(pixels, (crop[1] + row) * TILES_WIDE * 8 + crop[0], shown, row * width, width);
        }
        GameInfo.Icon marker = female ? leafHead : redHead;
        if (!known) return new GameInfo.WorldMap(width, height, shown, -1, -1, 0, 0, -1, -1, marker);
        int left = u16(corners, 4 * index), top = u16(corners, 4 * index + 2);
        int across = u16(sizes, 4 * index), down = u16(sizes, 4 * index + 2);
        // Outdoors, the player's place within the section follows their place on the map, as the game does;
        // inside, the middle of the section.
        boolean inside = mapType == UNDERGROUND || mapType == INDOOR || mapType == SECRET_BASE;
        int spotX = left + across / 2, spotY = top + down / 2;
        if (!inside && mapWidth > 0 && mapHeight > 0) {
            spotX = left + Math.max(0, Math.min(across - 1, x * across / mapWidth));
            spotY = top + Math.max(0, Math.min(down - 1, y * down / mapHeight));
        }
        int originX = GRID_INSET * 8 - crop[0], originY = GRID_INSET * 8 - crop[1];
        return new GameInfo.WorldMap(width, height, shown, originX + left * 8, originY + top * 8, across * 8,
                down * 8, originX + spotX * 8, originY + spotY * 8, marker);
    }

    /** Each section's name, from the first Kanto one, read with [text] (the game's character set). */
    static String[] names(byte[] rom, int at, java.util.function.BiFunction<byte[], Integer, String> text) {
        String[] out = new String[NAME_COUNT];
        for (int i = 0; i < NAME_COUNT; ++i) {
            long pointer = (rom[at + 4 * i] & 0xFFL) | (rom[at + 4 * i + 1] & 0xFFL) << 8
                    | (rom[at + 4 * i + 2] & 0xFFL) << 16 | (rom[at + 4 * i + 3] & 0xFFL) << 24;
            int offset = (int) (pointer - ROM);
            out[i] = offset >= 0 && offset < rom.length ? text.apply(rom, offset) : null;
        }
        return out;
    }

    /** 0 for Kanto; 1, 2 or 3 for the screens of Sevii Islands 1-3, 4-5 and 6-7. */
    private int screenOf(int section) {
        for (int list = 0; list < 3; ++list) {
            for (int i = 0; i < 30; ++i) {
                int value = sevii[list * 30 + i] & 0xFF;
                if (value == 0) break;
                if (value == section) return list + 1;
            }
        }
        return 0;
    }

    private synchronized int[] render(int screen) {
        if (drawn[screen] != null) return drawn[screen];
        int width = TILES_WIDE * 8, height = TILES_HIGH * 8;
        int[] out = new int[width * height];
        byte[] map = screens[screen];
        for (int ty = 0; ty < TILES_HIGH; ++ty) {
            for (int tx = 0; tx < TILES_WIDE; ++tx) {
                int entry = u16(map, 2 * (ty * TILES_WIDE + tx));
                int tile = entry & 0x3FF, bank = entry >> 12;
                boolean flipX = (entry & 0x400) != 0, flipY = (entry & 0x800) != 0;
                for (int y = 0; y < 8; ++y) {
                    for (int x = 0; x < 8; ++x) {
                        int sx = flipX ? 7 - x : x, sy = flipY ? 7 - y : y;
                        int at = tile * 32 + sy * 4 + sx / 2;
                        int value = at < tiles.length ? (sx & 1) != 0 ? (tiles[at] >> 4) & 15 : tiles[at] & 15 : 0;
                        int colour = value == 0 ? palette[0] : bank * 16 + value < palette.length ? palette[bank * 16 + value] : palette[0];
                        out[(ty * 8 + y) * width + tx * 8 + x] = colour;
                    }
                }
            }
        }
        drawn[screen] = out;
        crops[screen] = trim(out, width, height);
        return out;
    }

    /** {left, top, right, bottom}, inside any border of rows and columns of a single colour. */
    private static int[] trim(int[] pixels, int width, int height) {
        int left = 0, top = 0, right = width, bottom = height;
        while (top < bottom - 8 && plainRow(pixels, width, top, left, right)) ++top;
        while (bottom > top + 8 && plainRow(pixels, width, bottom - 1, left, right)) --bottom;
        while (left < right - 8 && plainColumn(pixels, width, left, top, bottom)) ++left;
        while (right > left + 8 && plainColumn(pixels, width, right - 1, top, bottom)) --right;
        return new int[] {left, top, right, bottom};
    }

    private static boolean plainRow(int[] pixels, int width, int y, int from, int to) {
        for (int x = from + 1; x < to; ++x) if (pixels[y * width + x] != pixels[y * width + from]) return false;
        return true;
    }

    private static boolean plainColumn(int[] pixels, int width, int x, int from, int to) {
        for (int y = from + 1; y < to; ++y) if (pixels[y * width + x] != pixels[from * width + x]) return false;
        return true;
    }

    /** A 16x16 icon: four 8x8 tiles, 4 bits a pixel, colour 0 clear. */
    private static GameInfo.Icon head(byte[] rom, int imageAt, int paletteAt) {
        if (!compressed(rom, imageAt, 128, 128)) return null;
        byte[] image = lz(rom, imageAt);
        int[] argb = new int[16 * 16];
        for (int tile = 0; tile < 4; ++tile) {
            for (int b = 0; b < 32; ++b) {
                int value = image[tile * 32 + b] & 0xFF;
                int x = tile % 2 * 8 + b % 4 * 2, y = tile / 2 * 8 + b / 4;
                for (int half = 0; half < 2; ++half) {
                    int index = half == 0 ? value & 15 : value >> 4;
                    argb[y * 16 + x + half] = index == 0 ? 0 : colour(u16(rom, paletteAt + 2 * index));
                }
            }
        }
        return new GameInfo.Icon(16, 16, List.of(argb));
    }

    private static boolean compressed(byte[] rom, int at, int least, int most) {
        if (at < 0 || at + 4 > rom.length || rom[at] != 0x10) return false;
        int size = (rom[at + 1] & 0xFF) | (rom[at + 2] & 0xFF) << 8 | (rom[at + 3] & 0xFF) << 16;
        return size >= least && size <= most;
    }

    /** The GBA BIOS's LZ77 format (type 0x10): flags a byte at a time, back references of 3 to 18 bytes. */
    private static byte[] lz(byte[] rom, int at) {
        int size = (rom[at + 1] & 0xFF) | (rom[at + 2] & 0xFF) << 8 | (rom[at + 3] & 0xFF) << 16;
        byte[] out = new byte[size];
        int read = at + 4, written = 0;
        while (written < size) {
            int flags = rom[read++] & 0xFF;
            for (int bit = 0; bit < 8 && written < size; ++bit) {
                if ((flags & (0x80 >> bit)) == 0) {
                    out[written++] = rom[read++];
                    continue;
                }
                int value = (rom[read] & 0xFF) << 8 | (rom[read + 1] & 0xFF);
                read += 2;
                int length = (value >> 12) + 3, back = (value & 0xFFF) + 1;
                for (int i = 0; i < length && written < size; ++i, ++written) out[written] = out[written - back];
            }
        }
        return out;
    }

    private static int colour(int bgr) {
        return 0xFF000000 | scale(bgr & 31) << 16 | scale(bgr >> 5 & 31) << 8 | scale(bgr >> 10 & 31);
    }

    private static int scale(int five) { return five << 3 | five >> 2; }

    private static int u16(byte[] data, int at) { return (data[at] & 0xFF) | (data[at + 1] & 0xFF) << 8; }
}
