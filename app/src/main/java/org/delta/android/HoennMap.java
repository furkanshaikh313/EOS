package org.delta.android;

import java.util.List;

/**
 * The region map of Ruby, Sapphire and Emerald, drawn from the player's own cartridge the way the game
 * draws it unzoomed: one screen of 8x8 tiles, 8 bits a pixel, on a 64x64 rotation-scaling background,
 * and the table of where each map section sits on it.
 *
 * Layout from pret's pokeruby and pokeemerald (src/region_map.c, include/region_map.h). The section table
 * (gRegionMapEntries: x, y, width, height and a name pointer, 8 bytes each) is found by its first name,
 * like the names; the art is the pair of compressed blocks shortly before it (the tiles, then the 64x64
 * tile map), the palette just before those, and the player icons beside them (after the tile map in
 * Emerald, before the palette in Ruby and Sapphire). Each piece is checked before it is used, so a ROM laid
 * out otherwise gets no map rather than a wrong one. Emerald and games built on it are read from where the
 * game's own code points instead ({@link #from}). Checked against pret's own copies of the art; not yet
 * against a cartridge. EOS ships none of this art.
 */
final class HoennMap {
    private static final long ROM = 0x08000000L;
    private static final int SCREEN_TILES_WIDE = 30, SCREEN_TILES_HIGH = 20, MAP_TILES = 64, TILE_BYTES = 64;
    /** A section's x and y count from this tile, where the game's cursor stops (MAPCURSOR_X_MIN, _Y_MIN). */
    private static final int GRID_X = 1, GRID_Y = 2;
    /** The tiles use colours 112 and up: the game loads the map's palette there. */
    private static final int FIRST_COLOUR = 112, COLOURS = 32;
    /** How far before the section table to look for the art: about 0x1D00 in Emerald, 0x1624 in Ruby. */
    private static final int SEARCH = 0x2400;
    /** Map types (constants/map_types.h) whose own size says nothing about where they are on the map. */
    private static final int UNDERGROUND = 4, INDOOR = 8, SECRET_BASE = 9;

    private final int[] palette;
    private final byte[] tiles, map, sections;
    private final GameInfo.Icon brendan, may;
    private int[] drawn, crop;

    private HoennMap(byte[] rom, int palette, byte[] tiles, byte[] map, byte[] sections, GameInfo.Icon brendan, GameInfo.Icon may) {
        this(colours(rom, palette), tiles, map, sections, brendan, may);
    }

    private HoennMap(int[] palette, byte[] tiles, byte[] map, byte[] sections, GameInfo.Icon brendan, GameInfo.Icon may) {
        this.palette = palette;
        this.tiles = tiles;
        this.map = map;
        this.sections = sections;
        this.brendan = brendan;
        this.may = may;
    }

    private static int[] colours(byte[] rom, int at) {
        int[] out = new int[COLOURS];
        for (int i = 0; i < COLOURS; ++i) out[i] = colour(u16(rom, at + 2 * i));
        return out;
    }

    /**
     * The map from its pieces' file offsets, as the game's own code points to them ({@link Gen3Data}): the
     * palette, the tiles and the 64x64 tile map (both LZ77-compressed), the section table of [count]
     * entries, and each player's icon (a palette, then 16x16 tiles). Null when a needed piece is missing
     * or does not check out; the icons may be missing.
     */
    static HoennMap from(byte[] rom, int palette, int tilesAt, int mapAt, int entries, int count,
                         int heroPalette, int heroTiles, int heroinePalette, int heroineTiles) {
        try {
            if (palette < 0 || tilesAt < 0 || mapAt < 0 || entries < 0 || entries + 8 * count > rom.length) return null;
            if (!colours(rom, palette, COLOURS) || !compressed(rom, tilesAt, 0x40, 0x10000)
                    || !compressed(rom, mapAt, MAP_TILES * MAP_TILES, MAP_TILES * MAP_TILES)) return null;
            int[] end = new int[1];
            byte[] tiles = lz(rom, tilesAt, end), map = lz(rom, mapAt, end);
            if (tiles == null || map == null || !fits(map, tiles.length / TILE_BYTES)) return null;
            byte[] sections = java.util.Arrays.copyOfRange(rom, entries, entries + 8 * count);
            GameInfo.Icon hero = heroPalette >= 0 && heroTiles >= 0 && colours(rom, heroPalette, 16) ? head(rom, heroTiles, heroPalette) : null;
            GameInfo.Icon heroine = heroinePalette >= 0 && heroineTiles >= 0 && colours(rom, heroinePalette, 16)
                    ? head(rom, heroineTiles, heroinePalette) : null;
            return new HoennMap(rom, palette, tiles, map, sections, hero, heroine);
        } catch (RuntimeException error) {
            Logs.w("The region map data did not decode", error);
            return null;
        }
    }

    void save(GamePack pack) {
        pack.putText("map.txt", new String[] {"hoenn"});
        pack.putInts("map-palette.i32", palette);
        pack.put("map-tiles.bin", tiles);
        pack.put("map-tilemap.bin", map);
        pack.put("map-sections.bin", sections);
        pack.putIcons("map-players.i32", java.util.Arrays.asList(brendan, may));
    }

    static HoennMap load(GamePack pack) {
        String[] kind = pack.text("map.txt");
        if (kind == null || !"hoenn".equals(kind[0])) return null;
        int[] palette = pack.ints("map-palette.i32");
        byte[] tiles = pack.bytes("map-tiles.bin"), map = pack.bytes("map-tilemap.bin"), sections = pack.bytes("map-sections.bin");
        if (palette == null || tiles == null || map == null || sections == null) return null;
        List<GameInfo.Icon> players = pack.icons("map-players.i32");
        return new HoennMap(palette, tiles, map, sections, players != null && players.size() > 0 ? players.get(0) : null,
                players != null && players.size() > 1 ? players.get(1) : null);
    }

    /** The map in [rom] whose section table starts at [entries], or null when its art is not found. */
    static HoennMap find(byte[] rom, int entries, int count) {
        if (entries < 0 || count <= 0 || entries + 8 * count > rom.length) return null;
        for (int at = Math.max(0x40, entries - SEARCH) & ~3; at + 8 < entries; at += 4) {
            int[] end = new int[1];
            if (!compressed(rom, at, 0x1000, 0x8000) || size(rom, at) % TILE_BYTES != 0) continue;
            byte[] tiles = lz(rom, at, end);
            int next = end[0] + 3 & ~3;
            if (tiles == null || !compressed(rom, next, MAP_TILES * MAP_TILES, MAP_TILES * MAP_TILES)) continue;
            byte[] map = lz(rom, next, end);
            int palette = at - 2 * COLOURS;
            if (map == null || !colours(rom, palette, COLOURS) || !fits(map, tiles.length / TILE_BYTES)) continue;
            // Emerald keeps the icons (a palette, then 16x16 tiles, for each) after the tile map; Ruby and
            // Sapphire before the palette, and the grid of sections (bytes up to 0x58, MAPSEC_NONE) after it.
            int after = end[0] + 3 & ~3, icons = sectionGrid(rom, after) ? palette - 0x140 : after;
            boolean found = icons >= 0 && colours(rom, icons, 16) && colours(rom, icons + 0xA0, 16);
            byte[] sections = java.util.Arrays.copyOfRange(rom, entries, entries + 8 * count);
            return new HoennMap(rom, palette, tiles, map, sections,
                    found ? head(rom, icons + 0x20, icons) : null, found ? head(rom, icons + 0xC0, icons + 0xA0) : null);
        }
        return null;
    }

    /** Whether the 28x15 bytes at [at] could be Ruby and Sapphire's grid of section numbers. */
    private static boolean sectionGrid(byte[] rom, int at) {
        if (at + 28 * 15 > rom.length) return false;
        for (int i = 0; i < 28 * 15; ++i) if ((rom[at + i] & 0xFF) > 0x58) return false;
        return true;
    }

    /** Whether every tile the screen shows exists. */
    private static boolean fits(byte[] map, int tiles) {
        for (int y = 0; y < SCREEN_TILES_HIGH; ++y) {
            for (int x = 0; x < SCREEN_TILES_WIDE; ++x) if ((map[y * MAP_TILES + x] & 0xFF) >= tiles) return false;
        }
        return true;
    }

    /**
     * The map for [section], with the player at ([x], [y]) on a map of [mapWidth] x [mapHeight] blocks of
     * type [mapType]; [female] picks the icon.
     */
    GameInfo.WorldMap draw(int section, int mapType, int x, int y, int mapWidth, int mapHeight, boolean female) {
        int[] pixels = render();
        int width = crop[2] - crop[0], height = crop[3] - crop[1], screenWidth = SCREEN_TILES_WIDE * 8;
        int[] shown = new int[width * height];
        for (int row = 0; row < height; ++row) System.arraycopy(pixels, (crop[1] + row) * screenWidth + crop[0], shown, row * width, width);
        GameInfo.Icon marker = female ? may : brendan;
        boolean known = section >= 0 && 8 * section + 8 <= sections.length && sections[8 * section + 2] > 0 && sections[8 * section + 3] > 0;
        if (!known) return new GameInfo.WorldMap(width, height, shown, -1, -1, 0, 0, -1, -1, marker);
        int left = sections[8 * section] & 0xFF, top = sections[8 * section + 1] & 0xFF;
        int across = sections[8 * section + 2] & 0xFF, down = sections[8 * section + 3] & 0xFF;
        // Outdoors, the player's place within the section follows their place on the map, as the game does;
        // inside, the middle of the section.
        boolean inside = mapType == UNDERGROUND || mapType == INDOOR || mapType == SECRET_BASE;
        int spotX = left + across / 2, spotY = top + down / 2;
        if (!inside && mapWidth > 0 && mapHeight > 0) {
            spotX = left + Math.max(0, Math.min(across - 1, x * across / mapWidth));
            spotY = top + Math.max(0, Math.min(down - 1, y * down / mapHeight));
        }
        int originX = GRID_X * 8 - crop[0], originY = GRID_Y * 8 - crop[1];
        return new GameInfo.WorldMap(width, height, shown, originX + left * 8, originY + top * 8, across * 8,
                down * 8, originX + spotX * 8, originY + spotY * 8, marker);
    }

    /** The screen the game shows unzoomed: the map's top-left 30x20 tiles, one byte a tile, one a pixel. */
    private synchronized int[] render() {
        if (drawn != null) return drawn;
        int width = SCREEN_TILES_WIDE * 8, height = SCREEN_TILES_HIGH * 8;
        int[] out = new int[width * height];
        for (int ty = 0; ty < SCREEN_TILES_HIGH; ++ty) {
            for (int tx = 0; tx < SCREEN_TILES_WIDE; ++tx) {
                int tile = map[ty * MAP_TILES + tx] & 0xFF;
                for (int y = 0; y < 8; ++y) {
                    for (int x = 0; x < 8; ++x) {
                        int value = (tiles[tile * TILE_BYTES + y * 8 + x] & 0xFF) - FIRST_COLOUR;
                        out[(ty * 8 + y) * width + tx * 8 + x] = palette[value >= 0 && value < COLOURS ? value : 0];
                    }
                }
            }
        }
        crop = trim(out, width, height);
        return drawn = out;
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

    /** A 16x16 icon: four 8x8 tiles, 4 bits a pixel, uncompressed, colour 0 clear. */
    private static GameInfo.Icon head(byte[] rom, int imageAt, int paletteAt) {
        if (imageAt + 128 > rom.length) return null;
        int[] argb = new int[16 * 16];
        for (int tile = 0; tile < 4; ++tile) {
            for (int b = 0; b < 32; ++b) {
                int value = rom[imageAt + tile * 32 + b] & 0xFF;
                int x = tile % 2 * 8 + b % 4 * 2, y = tile / 2 * 8 + b / 4;
                for (int half = 0; half < 2; ++half) {
                    int index = half == 0 ? value & 15 : value >> 4;
                    argb[y * 16 + x + half] = index == 0 ? 0 : colour(u16(rom, paletteAt + 2 * index));
                }
            }
        }
        return new GameInfo.Icon(16, 16, List.of(argb));
    }

    /** Whether [count] colours at [at] are all GBA colours (the top bit clear). */
    private static boolean colours(byte[] rom, int at, int count) {
        if (at < 0 || at + 2 * count > rom.length) return false;
        for (int i = 0; i < count; ++i) if ((u16(rom, at + 2 * i) & 0x8000) != 0) return false;
        return true;
    }

    private static int size(byte[] rom, int at) {
        return (rom[at + 1] & 0xFF) | (rom[at + 2] & 0xFF) << 8 | (rom[at + 3] & 0xFF) << 16;
    }

    private static boolean compressed(byte[] rom, int at, int least, int most) {
        if (at < 0 || at + 4 > rom.length || rom[at] != 0x10) return false;
        int size = size(rom, at);
        return size >= least && size <= most;
    }

    /** The GBA BIOS's LZ77 format (type 0x10); null when the data runs out or points back too far. */
    private static byte[] lz(byte[] rom, int at, int[] end) {
        byte[] out = new byte[size(rom, at)];
        int read = at + 4, written = 0;
        while (written < out.length) {
            if (read >= rom.length) return null;
            int flags = rom[read++] & 0xFF;
            for (int bit = 0; bit < 8 && written < out.length; ++bit) {
                if ((flags & (0x80 >> bit)) == 0) {
                    if (read >= rom.length) return null;
                    out[written++] = rom[read++];
                    continue;
                }
                if (read + 1 >= rom.length) return null;
                int value = (rom[read] & 0xFF) << 8 | (rom[read + 1] & 0xFF);
                read += 2;
                int length = (value >> 12) + 3, back = (value & 0xFFF) + 1;
                if (back > written) return null;
                for (int i = 0; i < length && written < out.length; ++i, ++written) out[written] = out[written - back];
            }
        }
        end[0] = read;
        return out;
    }

    private static int colour(int bgr) {
        return 0xFF000000 | scale(bgr & 31) << 16 | scale(bgr >> 5 & 31) << 8 | scale(bgr >> 10 & 31);
    }

    private static int scale(int five) { return five << 3 | five >> 2; }

    private static int u16(byte[] data, int at) { return (data[at] & 0xFF) | (data[at + 1] & 0xFF) << 8; }
}
