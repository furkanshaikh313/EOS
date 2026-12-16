package org.delta.android;

import java.util.List;

/**
 * The region map of HeartGold and SoulSilver, drawn from the player's own cartridge the way the map card
 * of the games' phone draws it: one 64x64 tile map over one 256-colour tile set.
 *
 * Layout from pret's pokeheartgold (src/application/pokegear/map, src/map_header.c): the archive a/1/4/4
 * holds the sprites' palette (0) and tiles (1), the map's tiles (10), the map (11) and its palette (20).
 * The map has one 8x8 tile for each cell of the world grid (file 0 of a/0/4/1), two rows further down.
 * Indoors, the ARM9 program's map header table gives the cell each map is in; for the few it gives none,
 * the game uses where the player last came out. Only the player's own region is shown, as the games keep
 * the other one closed until late. Each piece is checked before use, so a cartridge laid out otherwise
 * gets no map. EOS ships none of this art.
 */
final class JohtoMap {
    private static final int FILES = 70, HEAD_PALETTE = 0, HEADS = 1, TILES = 10, SCREEN = 11, PALETTE = 20;
    /** The sprite tiles the player's icon starts at: the boy's, then the girl's (cells 2 and 3 of the sprites). */
    private static final int[] HEAD_TILES = {8, 12};
    private static final int SCREEN_TILES = 64, COLOURS = 224, TILE = 8;
    private static final int COLUMNS = 47, ROWS = 17, DOWN = 2, HEIGHT = 20;
    /** The first and last column shown of each region; both show the road between them. */
    private static final int[][] REGIONS = {{0, 28}, {21, 46}};
    private static final int HEADER = 24;

    /** Where a map belongs: its location name's number, its matrix (0 for outdoors) and its cell on the region map. */
    record Place(int label, int matrix, int column, int row) {}

    private final int[][] pictures = new int[REGIONS.length][];
    private final SinnohMap.Grid grid;
    private final Place[] places;
    private final GameInfo.Icon[] heads = new GameInfo.Icon[2];

    private JohtoMap(SinnohMap.Grid grid, Place[] places) {
        this.grid = grid;
        this.places = places;
    }

    /** The map from the map card's archive and the matrix archive, or null when they are not as expected. */
    static JohtoMap from(byte[][] graphics, byte[][] matrices, Place[] places) {
        SinnohMap.Grid grid = SinnohMap.Grid.from(matrices);
        if (graphics == null || graphics.length != FILES || places == null || !fits(grid)) return null;
        int[] screen = DsImage.screen(graphics[SCREEN], SCREEN_TILES * TILE, SCREEN_TILES * TILE);
        int[] colours = DsImage.colours(graphics[PALETTE], COLOURS);
        byte[] tiles = graphics[TILES];
        int at = DsImage.bytePixels(tiles, TILE * TILE);
        if (screen == null || colours == null || at < 0) return null;
        JohtoMap map = new JohtoMap(grid, places);
        for (int region = 0; region < REGIONS.length; ++region) {
            int first = REGIONS[region][0], width = width(region);
            int[] out = new int[width * HEIGHT * TILE];
            for (int row = 0; row < HEIGHT; ++row) {
                for (int column = 0; column < width / TILE; ++column) {
                    int entry = screen[row * SCREEN_TILES + first + column], tile = at + TILE * TILE * (entry & 0x3FF);
                    if (tile + TILE * TILE > tiles.length) return null;
                    for (int i = 0; i < TILE * TILE; ++i) {
                        int x = i % TILE, y = i / TILE, colour = tiles[tile + i] & 0xFF;
                        if (colour >= COLOURS) return null;
                        if ((entry & 0x400) != 0) x = TILE - 1 - x;
                        if ((entry & 0x800) != 0) y = TILE - 1 - y;
                        out[(row * TILE + y) * width + column * TILE + x] = colours[colour];
                    }
                }
            }
            map.pictures[region] = out;
        }
        byte[] icons = graphics[HEADS];
        int iconsAt = DsImage.pixels(icons, 32 * (HEAD_TILES[1] + 4));
        int[] iconColours = DsImage.palette(graphics[HEAD_PALETTE], 0);
        if (iconsAt >= 0 && iconColours != null) {
            for (int i = 0; i < 2; ++i) {
                map.heads[i] = new GameInfo.Icon(16, 16, List.of(DsImage.sprite(icons, iconsAt, HEAD_TILES[i], 2, 2, iconColours)));
            }
        }
        return map;
    }

    private static boolean fits(SinnohMap.Grid grid) { return grid != null && grid.columns == COLUMNS && grid.rows == ROWS; }

    /**
     * The map header table in the ARM9 program: 24 bytes a map, with its region map cell at +2 (4 bits of
     * something else, then 6 for the column and 6 for the row), its matrix at +4 and its location name at
     * +0x12. Recognised by the world grid: every map on it must be an outdoor one with a name. Null when
     * no such table is there.
     */
    static Place[] places(byte[] arm9, byte[][] matrices, int names) {
        SinnohMap.Grid grid = SinnohMap.Grid.from(matrices);
        if (arm9 == null || !fits(grid)) return null;
        int[] outdoors = java.util.Arrays.stream(grid.maps).filter(map -> map != 0).distinct().sorted().toArray();
        if (outdoors.length < 50) return null;
        int last = outdoors[outdoors.length - 1];
        outer:
        for (int at = 0; at + HEADER * (last + 1) <= arm9.length; at += 4) {
            for (int map : outdoors) {
                int e = at + HEADER * map, label = arm9[e + 0x12] & 0xFF;
                if (DsImage.u16(arm9, e + 4) != 0 || label == 0 || label >= names) continue outer;
            }
            java.util.ArrayList<Place> out = new java.util.ArrayList<>();
            for (int e = at; e + HEADER <= arm9.length; e += HEADER) {
                int cell = DsImage.u16(arm9, e + 2), matrix = DsImage.u16(arm9, e + 4), label = arm9[e + 0x12] & 0xFF;
                int column = cell >> 4 & 63, row = cell >> 10;
                if (matrix >= matrices.length || label >= names || column >= COLUMNS || row >= ROWS) break;
                out.add(new Place(label, matrix, column, row));
            }
            if (out.size() > last) return out.toArray(new Place[0]);
        }
        return null;
    }

    /**
     * The map with the player on map [mapId] at ([x], [z]) in tiles; ([exitX], [exitZ]) is where they last
     * came out, and [female] picks the icon.
     */
    GameInfo.WorldMap draw(int mapId, int x, int z, int exitX, int exitZ, boolean female) {
        List<Integer> cells = grid.cells(mapId);
        int spot = -1;
        if (!cells.isEmpty()) {
            spot = grid.spot(cells, x, z);
        } else if (mapId > 0 && mapId < places.length && places[mapId].matrix != 0) {
            Place place = places[mapId];
            if (place.column != 0 || place.row != 0) spot = place.row * COLUMNS + place.column;
            else if (exitX > 0 || exitZ > 0) spot = grid.cell(exitX, exitZ);
            if (spot >= 0) cells = grid.around(spot);
        }
        GameInfo.Icon marker = heads[female ? 1 : 0];
        int region = spot >= 0 && isKanto(spot % COLUMNS, spot / COLUMNS) ? 1 : 0;
        int width = width(region), first = REGIONS[region][0];
        if (spot < 0) return new GameInfo.WorldMap(width, HEIGHT * TILE, pictures[region], -1, -1, 0, 0, -1, -1, marker);
        int[] area = grid.bounds(cells);
        return new GameInfo.WorldMap(width, HEIGHT * TILE, pictures[region], (area[0] - first) * TILE, (area[1] + DOWN) * TILE,
                area[2] * TILE, area[3] * TILE,
                (spot % COLUMNS - first) * TILE, (spot / COLUMNS + DOWN) * TILE, marker);
    }

    /** As the games divide them: east of column 21, but for the mountain between the two. */
    private static boolean isKanto(int column, int row) { return column > 21 && !(column == 25 && row == 8); }

    private static int width(int region) { return (REGIONS[region][1] - REGIONS[region][0] + 1) * TILE; }
}
