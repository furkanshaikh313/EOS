package org.delta.android;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;

/**
 * The region map of the Game Boy games (Red, Blue and Yellow; Gold, Silver and Crystal), drawn from the
 * player's own cartridge the way the game draws it: one screen of 20x18 tiles for each region, and the
 * tables that say which place each map belongs to, where it is on the screen and what it is called.
 *
 * Layout from pret's pokered, pokeyellow, pokegold and pokecrystal (engine/items/town_map.asm,
 * data/maps/town_map_entries.asm, engine/pokegear/pokegear.asm, data/maps/landmarks.asm). Nothing is read
 * from a fixed address: the pictures and tables are found through the game's own instructions that load
 * them, or by a shape only they have, and each is checked before it is used, so a ROM laid out otherwise
 * gets no map rather than a wrong one. EOS ships none of this art.
 */
final class TownMap {
    private static final int WIDE = 20, HIGH = 18, TILE = 16, BANK = 0x4000;
    private static final int[] GREYS = {0xFFF8F8F8, 0xFFA8A8A8, 0xFF585858, 0xFF181818};

    // --- First generation: LoadTownMap, LoadTownMapEntry and LoadWalkingPlayerSpriteGraphics ---

    /** Copies the map's 16 tiles to 0x9600: their address at 1, their bank at 10. */
    private static final int[] FIRST_TILES = {0x21, -1, -1, 0x11, 0x00, 0x96, 0x01, 0x00, 0x01, 0x3E, -1, 0xCD};
    /** Unpacks the screen, runs of one tile each, to the tile map: its address at 4. */
    private static final int[] FIRST_SCREEN = {0x21, 0xA0, 0xC3, 0x11, -1, -1, 0x1A, 0xA7, 0x28, -1, 0x47, 0xE6, 0x0F};
    /** Looks a map number up: the first indoor map at 1, the indoor table at 8, the outdoor table at 20. */
    private static final int[] FIRST_PLACES = {0xFE, -1, 0x38, -1, 0x01, 0x04, 0x00, 0x21, -1, -1, 0xBE, 0x38, -1,
            0x09, 0x18, -1, 0x23, 0x18, -1, 0x21, -1, -1, 0x4F};
    /** Loads the player's picture: in Red and Blue its address at 1 and bank at 26, in Yellow at 7 and 5. */
    private static final int[] RED_PLAYER = {0x11, -1, -1, 0x21, 0x00, 0x80, 0x18, -1, 0x11, -1, -1, 0x21, 0x00, 0x80,
            0x18, -1, 0x11, -1, -1, 0x21, 0x00, 0x80, 0xD5, 0xE5, 0x01, 0x0C, -1, 0xCD};
    private static final int[] YELLOW_PLAYER = {0xAF, 0xEA, -1, -1, 0x06, -1, 0x11, -1, -1, 0x18, -1, 0xFA, -1, -1,
            0xA7, 0x28, -1, 0x3D, 0x28, -1, 0x3D, 0x28, -1, 0xFA};
    /** The unused map between the towns and the routes, whose entry is a stand-in. */
    private static final int UNUSED_MAP = 0x0B;
    private static final int TOWN_MAP_PALETTE = 12;

    // --- Second generation: LoadTownMapGFX, TownMapPals and GetPlayerIcon ---

    /** Unpacks the map's 48 tiles to 0x9000 (address at 1, bank at 8); the two screens follow the code. */
    private static final int[] LATER_TILES = {0x21, -1, -1, 0x11, 0x00, 0x90, 0x01, 0x30, -1, 0xCD, -1, -1, 0xC9};
    /** The end of the code that gives each tile its palette; the palette numbers follow it. */
    private static final int[] LATER_PALETTES = {0xAF, 0xE1, 0x12, 0x13, 0x0B, 0x78, 0xB1, 0x20, -1, 0xC9};
    /** Gold and Silver: the player's picture at 2, its bank at 9. */
    private static final int[] GOLD_PLAYER = {0xF5, 0x11, -1, -1, 0x21, 0x00, 0x81, 0x01, 0x04, -1, 0xCD};
    /** Crystal: his picture at 1 and bank at 4, hers at 13 and 16. */
    private static final int[] CRYSTAL_PLAYER = {0x11, -1, -1, 0x06, -1, 0xFA, -1, -1, 0xCB, 0x47, 0x28, 0x05,
            0x11, -1, -1, 0x06, -1, 0xC9};
    private static final int LATER_TILE_COUNT = 48, PALETTED_TILES = 0x60, PALETTES = 6;
    /** The first landmarks' places (after the "special" entry 0), with the 8 and 16 the game adds. */
    private static final int[] LANDMARKS = {0, 0, -1, -1, 148, 116, -1, -1, 136, 116, -1, -1, 108, 116, -1, -1,
            108, 96, -1, -1, 104, 76, -1, -1, 92, 76, -1, -1};
    private static final int GROUPS = 26, MAP_ENTRY = 9, MAP_LANDMARK = 5, BREAK = 0x1F;

    /** A place on a screen: its name (null when it did not read) and the middle of its square, in pixels. */
    private record Place(String name, int screen, int x, int y) {}

    private final Place[] places;
    /** Second generation: the landmark of each map, by group and number; null in the first. */
    private final int[][] landmarks;
    /** The pictures of the regions, or null when the art was not found; the places work without them. */
    private int[][] screens;
    private GameInfo.Icon him, her;

    private TownMap(Place[] places, int[][] landmarks) {
        this.places = places;
        this.landmarks = landmarks;
    }

    /** The map in [rom], or null when its places are not found; [text] reads a name of up to so many letters. */
    static TownMap find(byte[] rom, boolean second, boolean crystal, BiFunction<byte[], Integer, String> text) {
        try {
            TownMap map = second ? later(rom, crystal, text) : first(rom, text);
            if (map == null) return null;
            try {
                if (second) map.drawLater(rom, crystal);
                else map.drawFirst(rom);
            } catch (RuntimeException error) {
                Logs.w("The region map's picture did not decode", error);
                map.screens = null;
            }
            return map;
        } catch (RuntimeException error) {
            Logs.w("The region map's places did not decode", error);
            return null;
        }
    }

    /** The place of a first generation map number, or -1. */
    int place(int map) { return landmarks == null && known(map) ? map : -1; }

    /** The place of a second generation map, or -1; 0 for one that is nowhere, such as a link room. */
    int place(int group, int number) {
        if (landmarks == null || group < 1 || group > landmarks.length) return -1;
        int[] maps = landmarks[group - 1];
        return number >= 1 && number <= maps.length ? maps[number - 1] : -1;
    }

    /** What the game calls [place], or null. */
    String name(int place) { return known(place) ? places[place].name : null; }

    /** The picture with the player at [place], or with nobody on it when that is not known; null without art. */
    GameInfo.WorldMap draw(int place, boolean female) {
        if (screens == null) return null;
        Place at = known(place) ? places[place] : null;
        int[] pixels = screens[at == null ? 0 : at.screen];
        int width = WIDE * 8, height = pixels.length / width, top = HIGH * 8 - height;
        GameInfo.Icon marker = female && her != null ? her : him;
        if (at == null) return new GameInfo.WorldMap(width, height, pixels, -1, -1, 0, 0, -1, -1, marker);
        int x = Math.max(0, Math.min(width - 8, at.x - 4)), y = Math.max(0, Math.min(height - 8, at.y - 4 - top));
        return new GameInfo.WorldMap(width, height, pixels, x, y, 8, 8, x, y, marker);
    }

    private boolean known(int place) { return place >= 0 && place < places.length && places[place] != null; }

    // --- Red, Blue and Yellow ---

    /**
     * Outdoor maps have three bytes each (x in the low half of the first and y in the high, then the name's
     * address); indoor ones four, the first being the map number the entry stops before.
     */
    private static TownMap first(byte[] rom, BiFunction<byte[], Integer, String> text) {
        int code = find(rom, FIRST_PLACES, 0);
        if (code < 0) return null;
        int bank = code / BANK, indoors = u8(rom, code + 1);
        int inside = banked(bank, rom, code + 8), outside = banked(bank, rom, code + 20);
        if (inside != outside + 3 * indoors) return null;
        Place[] out = new Place[256];
        for (int map = 0; map < indoors; ++map) {
            if (map == UNUSED_MAP) continue;
            out[map] = first(rom, bank, outside + 3 * map, text);
        }
        int map = indoors;
        for (int at = inside; u8(rom, at) != 0xFF; at += 4) {
            int end = u8(rom, at);
            Place place = first(rom, bank, at + 1, text);
            if (end <= map) return null;
            while (map < end) out[map++] = place;
        }
        return new TownMap(out, null);
    }

    private static Place first(byte[] rom, int bank, int at, BiFunction<byte[], Integer, String> text) {
        int x = u8(rom, at) & 15, y = u8(rom, at) >> 4;
        String name = text.apply(rom, banked(bank, rom, at + 1));
        // The game puts the player's 16x16 picture 12 pixels in and 5 down from eight times the place.
        return new Place(name, 0, x * 8 + 20, y * 8 + 12);
    }

    private void drawFirst(byte[] rom) {
        int code = find(rom, FIRST_TILES, 0), unpack = find(rom, FIRST_SCREEN, 0);
        if (code < 0 || unpack < 0) return;
        int tiles = banked(u8(rom, code + 10), rom, code + 1), at = banked(unpack / BANK, rom, unpack + 4);
        byte[] screen = new byte[WIDE * HIGH];
        int written = 0;
        for (int run = u8(rom, at); run != 0; run = u8(rom, ++at)) {
            int count = run & 15;
            if (count == 0 || written + count > screen.length) return;
            while (count-- > 0) screen[written++] = (byte) (run >> 4);
        }
        if (written != screen.length) return;
        int[] colours = firstColours(rom);
        // The top row is the game's line of text, so it is left out.
        screens = new int[][] {picture(rom, tiles, screen, 1, tile -> colours)};
        int walk = find(rom, RED_PLAYER, 0), bank = walk < 0 ? -1 : u8(rom, walk + 26), from = walk + 1;
        if (walk < 0 && (walk = find(rom, YELLOW_PLAYER, 0)) >= 0) {
            bank = u8(rom, walk + 5);
            from = walk + 7;
        }
        // Sprites show shades 1, 2 and 3 as the map's colours 0, 1 and 3.
        if (walk >= 0) him = figure(rom, banked(bank, rom, from), new int[] {0, colours[0], colours[1], colours[3]});
    }

    /**
     * The town map's entry in the table of palettes: four colours each, the first twelve (the towns') alike
     * but for their second. Yellow has two such tables, the later one for the Game Boy Color.
     */
    private static int[] firstColours(byte[] rom) {
        int found = -1;
        for (int at = 0; at + 8 * (TOWN_MAP_PALETTE + 1) <= rom.length; ++at) {
            if (u16(rom, at) != u16(rom, at + 8) || u16(rom, at + 4) != u16(rom, at + 12)) continue;
            boolean match = u16(rom, at) > u16(rom, at + 6) && colours(rom, at, 4 * (TOWN_MAP_PALETTE + 1))
                    && u16(rom, at) == u16(rom, at + 8 * TOWN_MAP_PALETTE);
            for (int p = 1; p < TOWN_MAP_PALETTE && match; ++p) {
                match = u16(rom, at + 8 * p) == u16(rom, at) && u16(rom, at + 8 * p + 2) != u16(rom, at + 8 * p - 6)
                        && u16(rom, at + 8 * p + 4) == u16(rom, at + 4) && u16(rom, at + 8 * p + 6) == u16(rom, at + 6);
            }
            if (match) found = at;
        }
        return found < 0 ? GREYS : palette(rom, found + 8 * TOWN_MAP_PALETTE);
    }

    // --- Gold, Silver and Crystal ---

    /**
     * Landmarks have four bytes each: x and y (from 8 left and 16 above the screen, as sprites count) and
     * the name's address. Each map's entry in its group's table names its landmark.
     */
    private static TownMap later(byte[] rom, boolean crystal, BiFunction<byte[], Integer, String> text) {
        // Crystal adds the Battle Tower, so the second region starts one later. Its last entry is the ship,
        // which the game shows on the first region's map.
        int count = crystal ? 96 : 95, kanto = crystal ? 47 : 46;
        int table = find(rom, LANDMARKS, 0);
        int[][] landmarks = landmarks(rom, count);
        if (table < 0 || landmarks == null) return null;
        Place[] out = new Place[count];
        for (int i = 1; i < count; ++i) {
            int at = table + 4 * i, x = u8(rom, at) - 8, y = u8(rom, at + 1) - 16;
            String name = text.apply(rom, banked(table / BANK, rom, at + 2));
            if (x < 4 || x > WIDE * 8 - 4 || y < 4 || y > HIGH * 8 - 4) return null;
            out[i] = new Place(name, i >= kanto && i < count - 1 ? 1 : 0, x, y);
        }
        return new TownMap(out, landmarks);
    }

    /** Each map's landmark, by group and number, from the first table of groups whose every entry fits. */
    private static int[][] landmarks(byte[] rom, int count) {
        next:
        for (int at = GameBoyReader.pointers(rom, GROUPS, 0); at >= 0; at = GameBoyReader.pointers(rom, GROUPS, at + 1)) {
            int[][] out = new int[GROUPS][];
            for (int g = 0; g < GROUPS; ++g) {
                // The groups follow one another; the last one's end is not marked, so it stops at the first
                // entry that cannot be a map's.
                boolean last = g + 1 == GROUPS;
                int start = banked(at / BANK, rom, at + 2 * g);
                int size = last ? 32 : (banked(at / BANK, rom, at + 2 * g + 2) - start) / MAP_ENTRY;
                if (size < 1 || size > 128) continue next;
                int[] maps = new int[size];
                int read = 0;
                while (read < size && mapEntry(rom, start + MAP_ENTRY * read, count)) {
                    maps[read] = u8(rom, start + MAP_ENTRY * read + MAP_LANDMARK);
                    ++read;
                }
                if (read == 0 || read < size && !last) continue next;
                out[g] = Arrays.copyOf(maps, read);
            }
            return out;
        }
        return null;
    }

    /** Whether a map's entry could be at [at]: its environment 1 to 7, a banked address, and a landmark. */
    private static boolean mapEntry(byte[] rom, int at, int landmarks) {
        return at + MAP_ENTRY <= rom.length && u8(rom, at + 2) >= 1 && u8(rom, at + 2) <= 7
                && (u8(rom, at + 4) & 0xC0) == 0x40 && u8(rom, at + MAP_LANDMARK) < landmarks;
    }

    private void drawLater(byte[] rom, boolean crystal) {
        int code = find(rom, LATER_TILES, 0), size = WIDE * HIGH;
        while (code >= 0 && !screensAt(rom, code + LATER_TILES.length)) code = find(rom, LATER_TILES, code + 1);
        if (code < 0) return;
        int assign = find(rom, LATER_PALETTES, code / BANK * BANK);
        if (assign < 0 || assign / BANK != code / BANK) return;
        int numbers = assign + LATER_PALETTES.length;
        byte[] tiles = lz(rom, banked(u8(rom, code + 8), rom, code + 1), LATER_TILE_COUNT * TILE);
        if (tiles == null) return;
        List<int[][]> sets = laterColours(rom);
        // Crystal has a set of colours for him and then one for her; only the towns differ, so his will do.
        int[][] colours = sets.isEmpty() ? null : sets.get(0);
        screens = new int[2][];
        for (int region = 0; region < 2; ++region) {
            int from = code + LATER_TILES.length + region * (size + 1);
            byte[] screen = Arrays.copyOfRange(rom, from, from + size);
            screens[region] = picture(tiles, 0, screen, 0, tile -> {
                int pair = tile < PALETTED_TILES ? u8(rom, numbers + tile / 2) : 0;
                int number = (tile & 1) != 0 ? pair >> 4 : pair & 15;
                return colours == null || number >= PALETTES ? GREYS : colours[number];
            });
        }
        int people = peopleColours(rom);
        int[] red = people < 0 ? GREYS : palette(rom, people), blue = people < 0 ? GREYS : palette(rom, people + 8);
        int player = find(rom, crystal ? CRYSTAL_PLAYER : GOLD_PLAYER, 0);
        if (player < 0) return;
        if (!crystal) {
            him = figure(rom, banked(u8(rom, player + 9), rom, player + 2), red);
            return;
        }
        him = figure(rom, banked(u8(rom, player + 4), rom, player + 1), red);
        her = figure(rom, banked(u8(rom, player + 16), rom, player + 13), blue);
    }

    /** Whether the two regions' screens are at [at]: 360 tiles each, then 0xFF. */
    private static boolean screensAt(byte[] rom, int at) {
        int size = WIDE * HIGH;
        if (at + 2 * (size + 1) > rom.length) return false;
        for (int region = 0; region < 2; ++region, at += size + 1) {
            for (int i = 0; i < size; ++i) if (u8(rom, at + i) >= 0x80) return false;
            if (u8(rom, at + size) != 0xFF) return false;
        }
        return true;
    }

    /**
     * The map's six palettes: border, land, mountain, town, and land and mountain with a point of interest.
     * They share their first colour; the last two repeat the land's and the mountain's but for the fourth.
     */
    private static List<int[][]> laterColours(byte[] rom) {
        List<int[][]> out = new ArrayList<>();
        for (int at = 0; at + 8 * PALETTES <= rom.length; ++at) {
            int land = at + 8, mountain = at + 16, landPoint = at + 32, mountainPoint = at + 40;
            if (u16(rom, at) != u16(rom, land) || u16(rom, at) == 0 || u16(rom, at + 6) != 0 || !alike(rom, land, landPoint)
                    || !alike(rom, mountain, mountainPoint) || u16(rom, land + 4) == u16(rom, mountain + 4)
                    || u16(rom, land + 6) != 0 || u16(rom, landPoint + 6) == 0 || u16(rom, at) != u16(rom, mountain)
                    || u16(rom, at) != u16(rom, at + 24) || u16(rom, landPoint + 6) != u16(rom, mountainPoint + 6)
                    || !colours(rom, at, 4 * PALETTES)) {
                continue;
            }
            int[][] set = new int[PALETTES][];
            for (int p = 0; p < PALETTES; ++p) set[p] = palette(rom, at + 8 * p);
            out.add(set);
        }
        return out;
    }

    private static boolean alike(byte[] rom, int a, int b) {
        for (int i = 0; i < 6; ++i) if (rom[a + i] != rom[b + i]) return false;
        return true;
    }

    /**
     * The daytime palettes of people on the map, red then blue, or -1. Eight palettes for each time of day;
     * the first five share their first two colours, and their third stays the same at every time.
     */
    private static int peopleColours(byte[] rom) {
        for (int at = 0; at + 4 * 64 <= rom.length; ++at) {
            if (u16(rom, at + 2) == 0 || u16(rom, at + 2) != u16(rom, at + 10) || u16(rom, at + 6) != 0) continue;
            boolean match = colours(rom, at, 4 * 32) && u16(rom, at + 4) != u16(rom, at + 12);
            for (int time = 0; time < 4 && match; ++time) {
                for (int p = 0; p < 5 && match; ++p) {
                    int each = at + 64 * time + 8 * p;
                    match = u16(rom, each) == u16(rom, at + 64 * time) && u16(rom, each + 2) == u16(rom, at + 2)
                            && u16(rom, each + 4) == u16(rom, at + 8 * p + 4) && u16(rom, each + 6) == 0;
                }
            }
            if (match) return at + 64;
        }
        return -1;
    }

    // --- pictures ---

    private interface Colours { int[] of(int tile); }

    /** A screen from row [top] down, in ARGB, from 2-bits-a-pixel tiles at [tiles]. */
    private static int[] picture(byte[] data, int tiles, byte[] screen, int top, Colours colours) {
        int width = WIDE * 8;
        int[] out = new int[width * (HIGH - top) * 8];
        for (int ty = top; ty < HIGH; ++ty) {
            for (int tx = 0; tx < WIDE; ++tx) {
                int tile = screen[ty * WIDE + tx] & 0xFF;
                tile(data, tiles + tile * TILE, colours.of(tile), out, (ty - top) * 8 * width + tx * 8, width);
            }
        }
        return out;
    }

    private static void tile(byte[] data, int at, int[] colours, int[] out, int to, int width) {
        for (int y = 0; y < 8; ++y) {
            int low = u8(data, at + 2 * y), high = u8(data, at + 2 * y + 1);
            for (int x = 0; x < 8; ++x) out[to + y * width + x] = colours[low >> 7 - x & 1 | (high >> 7 - x & 1) << 1];
        }
    }

    /** The player facing the screen: four tiles, the top two then the bottom two, shade 0 clear. */
    private static GameInfo.Icon figure(byte[] rom, int at, int[] colours) {
        if (at + 4 * TILE > rom.length) return null;
        int[] shown = colours.clone(), out = new int[16 * 16];
        shown[0] = 0;
        for (int t = 0; t < 4; ++t) tile(rom, at + t * TILE, shown, out, t / 2 * 8 * 16 + t % 2 * 8, 16);
        return new GameInfo.Icon(16, 16, List.of(out));
    }

    private static int[] palette(byte[] rom, int at) {
        int[] out = new int[4];
        for (int i = 0; i < 4; ++i) {
            int bgr = u16(rom, at + 2 * i);
            out[i] = 0xFF000000 | scale(bgr & 31) << 16 | scale(bgr >> 5 & 31) << 8 | scale(bgr >> 10 & 31);
        }
        return out;
    }

    private static int scale(int five) { return five << 3 | five >> 2; }

    /** Whether [count] colours at [at] all leave the top bit clear. */
    private static boolean colours(byte[] rom, int at, int count) {
        for (int i = 0; i < count; ++i) if ((u16(rom, at + 2 * i) & 0x8000) != 0) return false;
        return true;
    }

    /**
     * The second generation's compression (pret's home/decompress.asm): a command in the top three bits and
     * a length less one in the rest, until 0xFF. 0 copies bytes, 1 repeats one, 2 alternates two, 3 writes
     * zeros; 4, 5 and 6 copy earlier output as it is, with each byte's bits reversed, or backwards, from a
     * distance back (one byte, top bit set) or a place from the start (two); 7 gives a longer length. Null
     * unless it gives [size] bytes or more, and no more than one screen's tiles.
     */
    static byte[] lz(byte[] rom, int at, int size) {
        byte[] out = new byte[0x1000];
        int written = 0;
        while (at + 1 < rom.length && u8(rom, at) != 0xFF) {
            int command = u8(rom, at) >> 5, length = (u8(rom, at) & 31) + 1;
            if (command == 7) {
                command = u8(rom, at) >> 2 & 7;
                length = ((u8(rom, at) & 3) << 8 | u8(rom, at + 1)) + 1;
                ++at;
            }
            ++at;
            if (written + length > out.length || command == 7) return null;
            if (command < 4) {
                int given = command == 0 ? length : command == 3 ? 0 : command;
                if (at + given > rom.length) return null;
                for (int i = 0; i < length; ++i) out[written++] = given == 0 ? 0 : rom[at + i % given];
                at += given;
                continue;
            }
            int from = u8(rom, at++);
            if ((from & 0x80) != 0) from = written - (from & 0x7F) - 1;
            else from = from << 8 | u8(rom, at++);
            int step = command == 6 ? -1 : 1;
            for (int i = 0; i < length; ++i, from += step) {
                if (from < 0 || from >= written) return null;
                out[written++] = command == 5 ? (byte) (Integer.reverse(out[from]) >>> 24) : out[from];
            }
        }
        return written < size ? null : out;
    }

    // --- bytes ---

    /** The offset of a two-byte address at [at] that points into the switched bank [bank]; throws if it does not. */
    private static int banked(int bank, byte[] rom, int at) {
        int address = u16(rom, at);
        if (address < BANK || address >= 2 * BANK) throw new IllegalStateException("Not a banked address");
        return bank * BANK + address - BANK;
    }

    /** Where [pattern] is, from [from]; -1 in it matches any byte. */
    static int find(byte[] rom, int[] pattern, int from) {
        outer:
        for (int at = Math.max(0, from); at + pattern.length <= rom.length; ++at) {
            for (int i = 0; i < pattern.length; ++i) {
                if (pattern[i] >= 0 && u8(rom, at + i) != pattern[i]) continue outer;
            }
            return at;
        }
        return -1;
    }

    private static int u8(byte[] data, int at) { return data[at] & 0xFF; }

    private static int u16(byte[] data, int at) { return u8(data, at) | u8(data, at + 1) << 8; }
}
