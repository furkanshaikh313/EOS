package org.delta.android;

import java.util.ArrayList;
import java.util.List;

/**
 * The region map of Diamond, Pearl and Platinum, drawn from the player's own cartridge the way the game's town map draws
 * its top screen: two tile maps (the sea and the land, then the roads and towns) over one tile set.
 *
 * Layout from pret's pokeplatinum (src/applications/town_map, res/graphics/town_map): the archive
 * graphic/tmap_gra.narc holds the palette (0), the player icons (10) and their palette (2), the tiles
 * (19) and the two maps (22 and 24). The world is a grid of 32x32-tile cells (the main map matrix, file
 * 0 of fielddata/mapmatrix/map_matrix.narc, says which map each cell belongs to), and the game puts
 * cell (x, z) at 7x + 25, 7z - 34 on the screen. Indoors it uses where the player last came out.
 * Diamond and Pearl's archives (pret's pokediamond, files/graphic/tmap_gra) number their files the same.
 * Each piece is checked before use, so a cartridge laid out otherwise gets no map. EOS ships none of
 * this art.
 */
final class SinnohMap {
    private static final int SCREEN_WIDTH = 256, SCREEN_HEIGHT = 192;
    /** The map inside its frame: the blue side bars and the bottom bar are left out. */
    private static final int LEFT = 16, RIGHT = 240, BOTTOM = 168;
    private static final int SPACING = 7, ORIGIN_X = 25, ORIGIN_Y = -34, CELL_TILES = 32;
    private static final int PALETTE = 0, HEAD_PALETTE = 2, HEADS = 10, TILES = 19, LAND = 22, ROADS = 24, FILES = 30;

    private final int[] pixels;
    private final Grid grid;
    private final GameInfo.Icon[] heads = new GameInfo.Icon[2];

    private SinnohMap(int[] pixels, Grid grid) {
        this.pixels = pixels;
        this.grid = grid;
    }

    /** The map from the town map archive and the map matrix archive, or null when they are not as expected. */
    static SinnohMap from(byte[][] graphics, byte[][] matrices) {
        if (graphics == null || graphics.length != FILES) return null;
        Grid grid = Grid.from(matrices);
        byte[] tiles = graphics[TILES];
        int at = DsImage.pixels(tiles, 32);
        int[] land = DsImage.screen(graphics[LAND], SCREEN_WIDTH, SCREEN_HEIGHT);
        int[] roads = DsImage.screen(graphics[ROADS], SCREEN_WIDTH, SCREEN_HEIGHT);
        int[][] banks = {DsImage.palette(graphics[PALETTE], 0), DsImage.palette(graphics[PALETTE], 1)};
        if (grid == null || at < 0 || land == null || roads == null || banks[0] == null || banks[1] == null) return null;
        int[] screen = new int[SCREEN_WIDTH * SCREEN_HEIGHT];
        for (int[] layer : new int[][] {land, roads}) {
            for (int i = 0; i < layer.length; ++i) {
                int entry = layer[i], tile = entry & 0x3FF, bank = entry >> 12;
                if (at + 32 * (tile + 1) > tiles.length || bank > 1) return null;
                DsImage.tile(tiles, at + 32 * tile, screen, SCREEN_WIDTH, i % 32 * 8, i / 32 * 8,
                        (entry & 0x400) != 0, (entry & 0x800) != 0, banks[bank]);
            }
        }
        int width = RIGHT - LEFT;
        int[] shown = new int[width * BOTTOM];
        for (int y = 0; y < BOTTOM; ++y) System.arraycopy(screen, y * SCREEN_WIDTH + LEFT, shown, y * width, width);

        SinnohMap map = new SinnohMap(shown, grid);
        byte[] icons = graphics[HEADS];
        int iconsAt = DsImage.pixels(icons, 2 * 128);
        int[] colours = DsImage.palette(graphics[HEAD_PALETTE], 0);
        if (iconsAt >= 0 && colours != null) {
            for (int frame = 0; frame < 2; ++frame) {
                map.heads[frame] = new GameInfo.Icon(16, 16, List.of(DsImage.sprite(icons, iconsAt, 4 * frame, 2, 2, colours)));
            }
        }
        return map;
    }

    /**
     * The map with the player on map [mapId] at ([x], [z]) in tiles, or, when that map is not part of
     * the outdoor grid, at ([exitX], [exitZ]), where they last came out. [female] picks the icon.
     */
    GameInfo.WorldMap draw(int mapId, int x, int z, int exitX, int exitZ, boolean female) {
        int width = RIGHT - LEFT, height = BOTTOM;
        GameInfo.Icon marker = heads[female ? 1 : 0];
        List<Integer> cells = grid.cells(mapId);
        int spot;
        if (!cells.isEmpty()) {
            spot = grid.spot(cells, x, z);
        } else {
            spot = grid.cell(exitX, exitZ);
            if (spot >= 0) cells = grid.around(spot);
        }
        if (spot < 0) return new GameInfo.WorldMap(width, height, pixels, -1, -1, 0, 0, -1, -1, marker);
        int[] area = grid.bounds(cells);
        int half = SPACING / 2;
        return new GameInfo.WorldMap(width, height, pixels, screenX(area[0]) - half, screenY(area[1]) - half,
                area[2] * SPACING, area[3] * SPACING,
                screenX(spot % grid.columns) - 4, screenY(spot / grid.columns) - 4, marker);
    }

    /** The cell's centre, in the shown picture. */
    private static int screenX(int column) { return SPACING * column + ORIGIN_X - LEFT; }

    private static int screenY(int row) { return SPACING * row + ORIGIN_Y; }

    /** The world as the Gen 4 games lay it out: a grid of 32x32-tile cells, each naming the map it belongs to. */
    static final class Grid {
        final int columns, rows;
        final int[] maps;

        private Grid(int columns, int rows, int[] maps) {
            this.columns = columns;
            this.rows = rows;
            this.maps = maps;
        }

        /**
         * The main matrix, file 0: width, height, whether it names maps, whether it has heights, a name,
         * then each cell's map. Null when it is not one.
         */
        static Grid from(byte[][] matrices) {
            if (matrices == null || matrices.length == 0) return null;
            byte[] matrix = matrices[0];
            if (matrix.length < 5 || matrix[2] != 1) return null;
            int columns = matrix[0] & 0xFF, rows = matrix[1] & 0xFF, start = 5 + (matrix[4] & 0xFF);
            if (columns == 0 || rows == 0 || start + 2 * columns * rows > matrix.length) return null;
            int[] maps = new int[columns * rows];
            for (int i = 0; i < maps.length; ++i) maps[i] = DsImage.u16(matrix, start + 2 * i);
            return new Grid(columns, rows, maps);
        }

        /** The cell at ([x], [z]) in tiles, or -1 outside the world. */
        int cell(int x, int z) {
            if (x < 0 || z < 0) return -1;
            int column = x / CELL_TILES, row = z / CELL_TILES;
            return column < columns && row < rows ? row * columns + column : -1;
        }

        /** Every cell of map [mapId]; none when it is not outdoors. */
        List<Integer> cells(int mapId) {
            List<Integer> out = new ArrayList<>();
            if (mapId <= 0) return out;
            for (int i = 0; i < maps.length; ++i) if (maps[i] == mapId) out.add(i);
            return out;
        }

        /** The cells of the map [cell] is on, or that cell alone when it is on none. */
        List<Integer> around(int cell) { return maps[cell] != 0 ? cells(maps[cell]) : List.of(cell); }

        /**
         * Where on the map made of [cells] the place ([x], [z]) is. The saved place is only brought up to
         * date now and then: if it is not on this map, its middle.
         */
        int spot(List<Integer> cells, int x, int z) {
            int at = cell(x, z);
            return at >= 0 && cells.contains(at) ? at : middle(cells);
        }

        /** The left column, top row, width and height of [cells]. */
        int[] bounds(List<Integer> cells) {
            int left = columns, top = rows, right = -1, bottom = -1;
            for (int cell : cells) {
                left = Math.min(left, cell % columns);
                right = Math.max(right, cell % columns);
                top = Math.min(top, cell / columns);
                bottom = Math.max(bottom, cell / columns);
            }
            return new int[] {left, top, right - left + 1, bottom - top + 1};
        }

        /** The cell of [cells] nearest the middle of all of them. */
        private int middle(List<Integer> cells) {
            double cx = 0, cy = 0;
            for (int cell : cells) {
                cx += cell % columns;
                cy += cell / columns;
            }
            cx /= cells.size();
            cy /= cells.size();
            int best = cells.get(0);
            double nearest = Double.MAX_VALUE;
            for (int cell : cells) {
                double dx = cell % columns - cx, dy = cell / columns - cy, distance = dx * dx + dy * dy;
                if (distance < nearest) {
                    nearest = distance;
                    best = cell;
                }
            }
            return best;
        }
    }
}
