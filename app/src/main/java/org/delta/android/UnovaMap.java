package org.delta.android;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The region map of Black, White and their sequels, drawn from the player's own cartridge the way the game's map screen
 * draws it: the land, and the roads and towns over it, each a 256x256 tile map in the same 256 colours.
 *
 * Layout worked out from the cartridges themselves: the archive a/0/8/5 (a/0/8/4 in the sequels) holds the palettes (0 the map's, 2
 * the small sprites'), the roads' tiles (5) and the land's (7), the sprites' tiles (8) and cells (12),
 * and the tile maps of the land (16) and the roads (17). The one file of the next archive lists the places: 54
 * bytes each, with the map it stands for at +0 and its point on the picture at +4 and +6. Each map of the
 * game belongs to the place with the same name, else to that of the map it is in, as its header says at
 * +24. Each piece is checked before use, so a cartridge laid out otherwise gets no map. EOS ships none of
 * this art.
 */
final class UnovaMap {
    private static final int FILES = 21, WIDTH = 256, HEIGHT = 168, PLACE = 54, HEADER = 48;
    private static final int PLAYER_CELL = 8, AROUND = 8;
    /** The name numbers of Black's city and White's forest, which stand on the same spot. */
    private static final int CITY = 50, FOREST = 51;

    private final int[] picture;
    private final GameInfo.Icon marker;
    /** Map numbers to points on the picture, x then y. */
    private final Map<Integer, int[]> points = new HashMap<>();
    /** Per name number, the first number with the same name: the sequels give some towns and roads two. */
    private final int[] same = new int[256];

    private UnovaMap(int[] picture, GameInfo.Icon marker) {
        this.picture = picture;
        this.marker = marker;
    }

    /** The map from its two archives, the [headers] of the game's maps and the places' [names], or null when they are not as expected. */
    static UnovaMap from(byte[][] graphics, byte[][] table, byte[] headers, String[] names) {
        if (graphics == null || graphics.length != FILES || table == null || table.length != 1 || headers == null) return null;
        int[] colours = DsImage.colours(graphics[0], 256);
        int[] out = new int[WIDTH * HEIGHT];
        if (colours == null || !layer(graphics[16], graphics[7], colours, out, false)
                || !layer(graphics[17], graphics[5], colours, out, true)) {
            return null;
        }
        // The figure stands on its point, so it is cut from the rows above it.
        int[] sprites = DsImage.colours(graphics[2], 256);
        int[] cell = sprites == null ? null : DsImage.cell(graphics[12], graphics[8], sprites, PLAYER_CELL, 64);
        GameInfo.Icon marker = null;
        if (cell != null) {
            int[] figure = new int[16 * 16];
            for (int y = 0; y < 16; ++y) System.arraycopy(cell, (14 + y) * 64 + 24, figure, 16 * y, 16);
            marker = new GameInfo.Icon(16, 16, List.of(figure));
        }
        UnovaMap map = new UnovaMap(out, marker);
        Map<String, Integer> first = new HashMap<>();
        for (int n = 0; n < map.same.length; ++n) {
            Integer known = n < names.length ? first.putIfAbsent(names[n], n) : null;
            map.same[n] = known == null ? n : known;
        }
        return map.place(table[0], headers) ? map : null;
    }

    /** Draws one tile map of 8-bit tiles into [out]; [over] leaves colour 0 clear. */
    private static boolean layer(byte[] screen, byte[] tiles, int[] colours, int[] out, boolean over) {
        int[] entries = DsImage.screen(screen, WIDTH, WIDTH);
        int at = DsImage.bytePixels(tiles, 64);
        if (entries == null || at < 0) return false;
        for (int t = 0; t < WIDTH / 8 * (HEIGHT / 8); ++t) {
            int entry = entries[t], from = at + 64 * (entry & 0x3FF);
            if (from + 64 > tiles.length) return false;
            for (int i = 0; i < 64; ++i) {
                int x = i % 8, y = i / 8, colour = tiles[from + i] & 0xFF;
                if (over && colour == 0) continue;
                if ((entry & 0x400) != 0) x = 7 - x;
                if ((entry & 0x800) != 0) y = 7 - y;
                out[(t / 32 * 8 + y) * WIDTH + t % 32 * 8 + x] = colours[colour];
            }
        }
        return true;
    }

    private boolean place(byte[] table, byte[] headers) {
        int maps = headers.length / HEADER;
        if (table.length == 0 || table.length % PLACE != 0) return false;
        Map<Integer, int[]> named = new HashMap<>();
        for (int at = 0; at < table.length; at += PLACE) {
            int map = DsImage.u16(table, at), x = DsImage.u16(table, at + 4), y = DsImage.u16(table, at + 6);
            if (map >= maps || x >= WIDTH || y >= HEIGHT) return false;
            named.putIfAbsent(label(headers, map), new int[] {x, y});
        }
        if (named.containsKey(CITY)) named.putIfAbsent(FOREST, named.get(CITY));
        else if (named.containsKey(FOREST)) named.put(CITY, named.get(FOREST));
        for (int map = 0; map < maps; ++map) {
            // A few steps out is enough: a room, its building, its town.
            for (int in = map, step = 0; step < 4 && in < maps; ++step) {
                int[] point = named.get(label(headers, in));
                if (point != null) {
                    points.put(map, point);
                    break;
                }
                in = DsImage.u16(headers, HEADER * in + 24);
            }
        }
        return true;
    }

    private int label(byte[] headers, int map) { return same[headers[HEADER * map + 26] & 0xFF]; }

    /** The map with the player on map [mapId], or without them when it has no place on it. */
    GameInfo.WorldMap draw(int mapId) {
        int[] at = points.get(mapId);
        if (at == null) return new GameInfo.WorldMap(WIDTH, HEIGHT, picture, -1, -1, 0, 0, -1, -1, marker);
        int left = Math.max(0, at[0] - AROUND), top = Math.max(0, at[1] - AROUND);
        return new GameInfo.WorldMap(WIDTH, HEIGHT, picture, left, top, Math.min(WIDTH, at[0] + AROUND) - left,
                Math.min(HEIGHT, at[1] + AROUND) - top, at[0] - 4, Math.max(0, at[1] - 13), marker);
    }
}
