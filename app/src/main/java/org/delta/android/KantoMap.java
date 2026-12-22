package org.delta.android;

import java.util.List;

/**
 * The region map of FireRed and LeafGreen, and of games built on them, drawn from the player's own
 * cartridge the way the game draws it: up to four screens (in FireRed, Kanto and three of the Sevii
 * Islands) of 8x8 tiles, and a table of where each map section sits on them.
 *
 * Layout from pret's pokefirered (src/region_map.c). Every piece is where the game's own code points
 * ({@link Gen3Data} finds those places), so a game with its own region and art gets its own map. A game
 * with one screen uses it for every section. Each piece is checked before it is used, so a cartridge laid
 * out otherwise gets no map rather than a wrong one. EOS ships none of this art; what it reads is kept in
 * the game's data pack.
 */
final class KantoMap {
    private static final int TILES_WIDE = 30, TILES_HIGH = 20, FIRST_SECTION = 0x58, SECTIONS = 198, SCREENS = 4;
    /** The section grid starts this many tiles in from the screen's top-left corner. */
    private static final int GRID_INSET = 4;
    /** Map types (constants/map_types.h) whose own size says nothing about where they are on the map. */
    private static final int UNDERGROUND = 4, INDOOR = 8, SECRET_BASE = 9;

    private final int[] palette;
    private final byte[] tiles, corners, sizes, sevii;
    private final byte[][] screens;
    private final int[][] drawn = new int[SCREENS][];
    private final int[][] crops = new int[SCREENS][];
    private final GameInfo.Icon redHead, leafHead;

    private KantoMap(int[] palette, byte[] tiles, byte[][] screens, byte[] corners, byte[] sizes, byte[] sevii,
                     GameInfo.Icon redHead, GameInfo.Icon leafHead) {
        this.palette = palette;
        this.tiles = tiles;
        this.screens = screens;
        this.corners = corners;
        this.sizes = sizes;
        this.sevii = sevii;
        this.redHead = redHead;
        this.leafHead = leafHead;
    }

    /**
     * The map from its pieces' file offsets (-1 where not found): five palettes of 16 colours, the tiles
     * and each screen LZ77-compressed, the Sevii screens' section lists (three of 30), the section corners
     * and sizes (x and y, u16 each, from the first section), and each player's head and its palette. Null
     * when the palette, the tiles, the first screen or the corners are missing or do not decode.
     */
    static KantoMap from(byte[] rom, int paletteAt, int tilesAt, int[] screensAt, int seviiAt, int cornersAt, int sizesAt,
                         int heroAt, int heroPaletteAt, int heroineAt, int heroinePaletteAt) {
        try {
            if (paletteAt < 0 || tilesAt < 0 || screensAt[0] < 0 || cornersAt < 0) return null;
            if (!colours(rom, paletteAt, 80) || !compressed(rom, tilesAt, 0x20, 0x8000)) return null;
            int[] palette = new int[80];
            for (int i = 0; i < palette.length; ++i) palette[i] = colour(u16(rom, paletteAt + 2 * i));
            byte[] tiles = lz(rom, tilesAt);
            byte[][] screens = new byte[SCREENS][];
            // A screen may stop short of the last tiles (Unbound's does); the rest is blank.
            int screenBytes = TILES_WIDE * TILES_HIGH * 2;
            for (int s = 0; s < SCREENS; ++s) {
                int at = screensAt[s];
                if (at >= 0 && compressed(rom, at, screenBytes / 2, screenBytes)) {
                    screens[s] = java.util.Arrays.copyOf(lz(rom, at), screenBytes);
                } else if (s == 0) {
                    return null;
                } else {
                    screens[s] = screens[0];
                }
            }
            if (sizesAt < 0) sizesAt = cornersAt + 4 * SECTIONS;
            if (cornersAt + 4 * SECTIONS > rom.length || sizesAt + 4 * SECTIONS > rom.length) return null;
            byte[] corners = java.util.Arrays.copyOfRange(rom, cornersAt, cornersAt + 4 * SECTIONS);
            byte[] sizes = java.util.Arrays.copyOfRange(rom, sizesAt, sizesAt + 4 * SECTIONS);
            byte[] sevii = seviiAt >= 0 && seviiAt + 90 <= rom.length ? java.util.Arrays.copyOfRange(rom, seviiAt, seviiAt + 90) : new byte[90];
            GameInfo.Icon hero = heroAt >= 0 && heroPaletteAt >= 0 ? head(rom, heroAt, heroPaletteAt) : null;
            GameInfo.Icon heroine = heroineAt >= 0 && heroinePaletteAt >= 0 ? head(rom, heroineAt, heroinePaletteAt) : null;
            return new KantoMap(palette, tiles, screens, corners, sizes, sevii, hero, heroine);
        } catch (RuntimeException error) {
            Logs.w("The region map data did not decode", error);
            return null;
        }
    }

    void save(GamePack pack) {
        pack.putText("map.txt", new String[] {"kanto"});
        pack.putInts("map-palette.i32", palette);
        pack.put("map-tiles.bin", tiles);
        for (int s = 0; s < SCREENS; ++s) pack.put("map-screen" + s + ".bin", screens[s]);
        pack.put("map-corners.bin", corners);
        pack.put("map-sizes.bin", sizes);
        pack.put("map-sevii.bin", sevii);
        pack.putIcons("map-players.i32", java.util.Arrays.asList(redHead, leafHead));
    }

    static KantoMap load(GamePack pack) {
        String[] kind = pack.text("map.txt");
        if (kind == null || !"kanto".equals(kind[0])) return null;
        byte[][] screens = new byte[SCREENS][];
        for (int s = 0; s < SCREENS; ++s) screens[s] = pack.bytes("map-screen" + s + ".bin");
        int[] palette = pack.ints("map-palette.i32");
        byte[] tiles = pack.bytes("map-tiles.bin"), corners = pack.bytes("map-corners.bin"), sizes = pack.bytes("map-sizes.bin");
        if (palette == null || tiles == null || corners == null || sizes == null || screens[0] == null) return null;
        for (int s = 1; s < SCREENS; ++s) if (screens[s] == null) screens[s] = screens[0];
        byte[] sevii = pack.bytes("map-sevii.bin");
        List<GameInfo.Icon> players = pack.icons("map-players.i32");
        return new KantoMap(palette, tiles, screens, corners, sizes, sevii == null ? new byte[90] : sevii,
                players != null && players.size() > 0 ? players.get(0) : null,
                players != null && players.size() > 1 ? players.get(1) : null);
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

    /**
     * The map's pieces when the code that names them was not found (a game rebuilt from the decompilation, whose
     * compiler laid the code out anew), found as that code still finds them: through its pools of pointers. The
     * code that draws the map holds, side by side, pointers to the four screens (each a 30 by 20 tilemap,
     * compressed) and to the tiles (compressed, before the screens); the palette of 80 colours is the last one it
     * points to before the tiles, with the two players' palettes 0x60 and 0x40 before it, and their heads are the
     * last two 16 by 16 images before the tiles. The sections' corners and sizes are two tables the code points to
     * side by side, after the screens; a game that counts them from the first section of all (not Kanto's) starts
     * them with that section's empty corner. Returns the palette, tiles, four screens, corners, sizes, the heads
     * and their palettes (-1 for those not found), or null.
     */
    static int[] findByData(byte[] rom, int firstSection) {
        int screenBytes = TILES_WIDE * TILES_HIGH * 2, end = rom.length & ~3;
        for (int word = 0; word + 4 <= end; word += 4) {
            if (!compressed(rom, target(rom, word), screenBytes, screenBytes)) continue;
            // Gather what the pointers around this one point to.
            java.util.TreeSet<Integer> screens = new java.util.TreeSet<>();
            int tiles = -1, tilesWord = -1;
            for (int near = Math.max(0, word - 0x40); near <= word + 0x40 && near + 4 <= end; near += 4) {
                int at = target(rom, near);
                if (compressed(rom, at, screenBytes, screenBytes)) screens.add(at);
                else if (compressed(rom, at, 0x1000, 0x8000) && (tiles < 0 || at > tiles)) {
                    tiles = at;
                    tilesWord = near;
                }
            }
            if (screens.size() < SCREENS || tiles < 0 || tiles > screens.first() || screens.first() - tiles > 0x4000) continue;
            int[] out = new int[12];
            java.util.Arrays.fill(out, -1);
            out[1] = tiles;
            java.util.Iterator<Integer> each = screens.iterator();
            for (int s = 0; s < SCREENS; ++s) out[2 + s] = each.next();
            for (int near = Math.max(0, tilesWord - 0x80); near <= tilesWord + 0x80 && near + 4 <= end; near += 4) {
                int at = target(rom, near);
                if (at > out[0] && at + 160 <= tiles && tiles - at <= 0x800 && rom[at] != 0x10 && colours(rom, at, 80)) out[0] = at;
            }
            if (out[0] < 0) continue;
            if (!tables(rom, out, out[5], firstSection)) continue;
            int[] heads = new int[2];
            int found = 0;
            for (int at = (tiles - 4) & ~3; at > out[0] && found < 2; at -= 4) {
                if (compressed(rom, at, 0x80, 0x80)) heads[1 - found++] = at;
            }
            if (found == 2 && colours(rom, out[0] - 0x60, 16) && colours(rom, out[0] - 0x40, 16)) {
                out[8] = heads[0];
                out[9] = out[0] - 0x60;
                out[10] = heads[1];
                out[11] = out[0] - 0x40;
            }
            return out;
        }
        return null;
    }

    /**
     * The corners and sizes: pointers side by side to two tables of 4 bytes a section, one just after the other,
     * every corner on the map and every size within it.
     */
    private static boolean tables(byte[] rom, int[] out, int after, int firstSection) {
        int end = rom.length & ~3;
        for (int word = 0; word + 8 <= end; word += 4) {
            int corners = target(rom, word), sizes = target(rom, word + 4);
            if (corners < after || corners > after + 0x4000 || sizes <= corners) {
                int swap = corners;
                corners = sizes;
                sizes = swap;
            }
            if (corners < after || corners > after + 0x4000 || sizes <= corners) continue;
            int count = (sizes - corners) / 4;
            if ((sizes - corners) % 4 != 0 || count < 100 || count > 300 || sizes + 4 * count > rom.length) continue;
            boolean fit = true;
            for (int e = 0; e < count && fit; ++e) {
                fit = u16(rom, corners + 4 * e) < TILES_WIDE && u16(rom, corners + 4 * e + 2) < TILES_HIGH
                        && u16(rom, sizes + 4 * e) <= TILES_WIDE && u16(rom, sizes + 4 * e + 2) <= TILES_HIGH;
            }
            if (!fit) continue;
            if (u16(rom, corners) == 0 && u16(rom, corners + 2) == 0 && count > firstSection) {
                corners += 4 * firstSection;
                sizes += 4 * firstSection;
            }
            if (sizes + 4 * SECTIONS > rom.length || !inside(rom, corners, TILES_WIDE, TILES_HIGH, false)
                    || !inside(rom, sizes, TILES_WIDE, TILES_HIGH, true)) continue;
            out[6] = corners;
            out[7] = sizes;
            return true;
        }
        return false;
    }

    /** Whether the first section's two numbers fit the map, and whether its corner is set. */
    private static boolean inside(byte[] rom, int at, int wide, int high, boolean size) {
        int x = u16(rom, at), y = u16(rom, at + 2);
        return x < wide && y < high && (size ? x > 0 && y > 0 : x + y > 0);
    }

    /** Where a pointer at [word] points in the cartridge, or -1. */
    private static int target(byte[] rom, int word) {
        long value = (rom[word] & 0xFFL) | (rom[word + 1] & 0xFFL) << 8 | (rom[word + 2] & 0xFFL) << 16 | (rom[word + 3] & 0xFFL) << 24;
        value -= 0x08000000L;
        return value >= 0 && value < rom.length ? (int) value : -1;
    }

    private static boolean colours(byte[] rom, int at, int count) {
        if (at < 0 || at + 2 * count > rom.length) return false;
        for (int i = 0; i < count; ++i) if ((u16(rom, at + 2 * i) & 0x8000) != 0) return false;
        return true;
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
