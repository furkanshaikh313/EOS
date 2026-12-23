package org.delta.android;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything EOS needs from a third-generation cartridge, worked out once from the cartridge itself and
 * kept in a {@link GamePack}: names, species data, party icons, badges, the region map, the bosses, the
 * save's layout and where the game keeps its data in memory.
 *
 * Nothing is tied to one release. Each part is found in one of three ways, in this order:
 * <ol>
 * <li>The header Game Freak put at 0x100 of FireRed, LeafGreen and Emerald for other games to read the
 * cartridge (pret's struct GFRomHeader, src/rom_header_gf.c). It points to the species names, the base
 * stats, the icons, the items and the moves, and gives the save's layout: the flags, the bag's pockets and
 * the dex. Games built on these, by decompilation or by editing the cartridge, keep it up to date, because
 * their own tables are what it points to.</li>
 * <li>The game's own code. The small routines that use the party, the save blocks, the battle or the region
 * map hold those addresses next to them, as literal values the processor loads. EOS knows each routine by a
 * run of its instructions (taken from FireRed and Emerald, with calls left out as they move), finds it in
 * the cartridge and reads the address it loads. A game that moved its data in memory or replaced its map
 * art still has the routine. See [ANCHORS].</li>
 * <li>The shape of a table, for what neither reaches: the national dex order, experience curves, the
 * trainers and the badges; and everything in Ruby and Sapphire, which have no header.</li>
 * </ol>
 * Each part is checked before it is used; a part not found is left out, and the screens that need it
 * say so, rather than show something wrong.
 */
final class Gen3Data {
    /** Changes whenever what is read changes, so packs built before are built again. */
    static final String FORMAT = "gen3 v7";
    static final long ROM = 0x08000000L;

    enum Engine { RUBY_SAPPHIRE, EMERALD, FIRERED_LEAFGREEN }

    /** The memory addresses EOS reads, by name; each is 0 when not found. */
    static final String[] RAM = {"party", "partyCount", "mapHeader", "saveBlock1", "saveBlock2", "storage", "main",
            "battleType", "battlers", "battleMons"};
    static final int PARTY = 0, PARTY_COUNT = 1, MAP_HEADER = 2, SAVE_BLOCK_1 = 3, SAVE_BLOCK_2 = 4, STORAGE = 5,
            MAIN = 6, BATTLE_TYPE = 7, BATTLERS = 8, BATTLE_MONS = 9;

    static final int SPECIES_NAME = 11, MOVE_NAME = 13, ITEM_SIZE = 44, ITEM_NAME = 14, STATS_SIZE = 28,
            ICON_BYTES = 1024, MOVE_SIZE = 12, GROWTH_RATES = 6, NATIONAL_FIRST = 251;

    Engine engine;
    /** Whether the save blocks move and are reached through pointers (all but Ruby and Sapphire). */
    boolean pointers;
    final long[] ram = new long[RAM.length];
    /** The first save block's flags, money and bag; the second's money key and dex; -1 when unknown. */
    int flags = -1, money = -1, key = -1, badgeFlag = -1, clearFlag = -1, dex = -1, dexCount;
    /** Where gMain keeps its in-battle bit, as a byte offset. */
    int inBattle = -1;
    /**
     * The bag's pockets as the game shows them: names, and their offsets and slot counts in the first save block,
     * or, where the game keeps the bag elsewhere in memory, their addresses there ({@link #absolute}).
     */
    String[] pocketNames;
    int[] pocketOffsets, pocketSizes;
    /**
     * Where a game that moved its bag out of the first save block keeps the dex instead: its two flag arrays at
     * this offset there, each this many bytes; -1 for the second save block's own dex.
     */
    int dexFlags = -1, dexFlagBytes;

    /** Whether a pocket's place is an address in memory rather than an offset in the first save block. */
    static boolean absolute(int place) { return place >= 0x02000000; }

    String[] species, moves, items, places;
    /** The section number of places[0]. */
    int firstSection;
    int speciesCount, eggSpecies = -1;
    byte[] stats, basePp;
    /** The national number of each species (index 0 unused), and the regional dex as national numbers. */
    int[] national, regional;
    /**
     * The wild encounters, {@link #WILD_FIELDS} numbers each: the region map section, the method
     * ({@link #WILD_METHODS}), the species, the lowest and highest level, the chance in percent among that
     * method's encounters there, and 1 for one met only at some times of day (else 0).
     */
    int[] wild;
    long[] experience;
    byte[] iconPixels, iconPalettes, iconPaletteIndex;
    List<GameInfo.Icon> badges;
    /** The road ahead, as in Gen3Reader: "kanto", "hoenn", "ruby", or null when this game's bosses are not known. */
    String road;
    /** The bosses' trainer numbers and names; each team as its size, then species, level and four moves a member. */
    int[] bossIds, bossTeams;
    String[] bossNames;
    KantoMap kantoMap;
    HoennMap hoennMap;
    /** What was found and what was not, for the log. */
    final List<String> notes = new ArrayList<>();

    // --- reading a pack ---

    static Gen3Data load(GamePack pack) {
        Gen3Data data = new Gen3Data();
        String[] info = pack.text("engine.txt");
        if (info == null || info.length == 0) return null;
        data.engine = Engine.valueOf(info[0]);
        data.pointers = data.engine != Engine.RUBY_SAPPHIRE;
        long[] ram = pack.longs("memory.i64");
        if (ram != null) System.arraycopy(ram, 0, data.ram, 0, Math.min(ram.length, data.ram.length));
        int[] layout = pack.ints("save.i32");
        if (layout != null && layout.length >= 10) {
            data.flags = layout[0];
            data.money = layout[1];
            data.key = layout[2];
            data.badgeFlag = layout[3];
            data.clearFlag = layout[4];
            data.dex = layout[5];
            data.dexCount = layout[6];
            data.inBattle = layout[7];
            data.firstSection = layout[8];
            data.speciesCount = layout[9];
            data.eggSpecies = layout.length > 10 ? layout[10] : -1;
            if (layout.length > 12) {
                data.dexFlags = layout[11];
                data.dexFlagBytes = layout[12];
            }
        }
        data.pocketNames = pack.text("pockets.txt");
        data.pocketOffsets = pack.ints("pocket-offsets.i32");
        data.pocketSizes = pack.ints("pocket-sizes.i32");
        data.species = pack.text("species.txt");
        data.moves = pack.text("moves.txt");
        data.items = pack.text("items.txt");
        data.places = pack.text("places.txt");
        data.stats = pack.bytes("base-stats.bin");
        data.basePp = pack.bytes("move-pp.bin");
        data.national = pack.ints("national-dex.i32");
        data.regional = pack.ints("regional-dex.i32");
        data.wild = pack.ints("wild.i32");
        data.experience = pack.longs("experience.i64");
        data.iconPixels = pack.bytes("icons.bin");
        data.iconPalettes = pack.bytes("icon-palettes.bin");
        data.iconPaletteIndex = pack.bytes("icon-palette-index.bin");
        data.badges = pack.icons("badges.i32");
        String[] road = pack.text("road.txt");
        data.road = road == null || road.length == 0 || road[0] == null || road[0].isEmpty() ? null : road[0];
        data.bossIds = pack.ints("boss-ids.i32");
        data.bossTeams = pack.ints("boss-teams.i32");
        data.bossNames = pack.text("boss-names.txt");
        data.kantoMap = KantoMap.load(pack);
        data.hoennMap = data.kantoMap == null ? HoennMap.load(pack) : null;
        return data;
    }

    GamePack pack() {
        GamePack pack = new GamePack(FORMAT);
        pack.putText("engine.txt", new String[] {engine.name()});
        pack.putLongs("memory.i64", ram);
        String[] memory = new String[RAM.length];
        for (int i = 0; i < RAM.length; ++i) memory[i] = RAM[i] + " " + (ram[i] == 0 ? "not found" : Long.toHexString(ram[i]));
        pack.putText("memory.txt", memory);
        pack.putInts("save.i32", new int[] {flags, money, key, badgeFlag, clearFlag, dex, dexCount, inBattle, firstSection,
                speciesCount, eggSpecies, dexFlags, dexFlagBytes});
        pack.putText("pockets.txt", pocketNames);
        pack.putInts("pocket-offsets.i32", pocketOffsets);
        pack.putInts("pocket-sizes.i32", pocketSizes);
        pack.putText("species.txt", species);
        pack.putText("moves.txt", moves);
        pack.putText("items.txt", items);
        pack.putText("places.txt", places);
        pack.put("base-stats.bin", stats);
        pack.put("move-pp.bin", basePp);
        pack.putInts("national-dex.i32", national);
        if (wild != null) pack.putInts("wild.i32", wild);
        pack.putInts("regional-dex.i32", regional);
        pack.putLongs("experience.i64", experience);
        pack.put("icons.bin", iconPixels);
        pack.put("icon-palettes.bin", iconPalettes);
        pack.put("icon-palette-index.bin", iconPaletteIndex);
        pack.putIcons("badges.i32", badges);
        pack.putText("road.txt", new String[] {road == null ? "" : road});
        pack.putInts("boss-ids.i32", bossIds);
        pack.putInts("boss-teams.i32", bossTeams);
        pack.putText("boss-names.txt", bossNames);
        if (kantoMap != null) kantoMap.save(pack);
        if (hoennMap != null) hoennMap.save(pack);
        pack.putText("notes.txt", notes.toArray(new String[0]));
        return pack;
    }

    // --- working it out from the cartridge ---

    /** The data of the cartridge [rom], or null when it is not a third-generation game EOS can read. */
    static Gen3Data extract(byte[] rom) {
        if (rom.length < 0x200) return null;
        char region = (char) rom[0xAF];
        // Japanese releases use another alphabet.
        if (region == 'J') return null;
        Gen3Data data = new Gen3Data();
        int version = (int) u32(rom, 0x100);
        String family = new String(rom, 0xAC, 3, java.nio.charset.StandardCharsets.US_ASCII);
        if (version == 3 && header(rom)) data.engine = Engine.EMERALD;
        else if ((version == 4 || version == 5) && header(rom)) data.engine = Engine.FIRERED_LEAFGREEN;
        else if (family.equals("AXV") || family.equals("AXP")) data.engine = Engine.RUBY_SAPPHIRE;
        else return null;
        data.pointers = data.engine != Engine.RUBY_SAPPHIRE;
        data.notes.add("engine " + data.engine + ", game code " + family + region);
        data.readNames(rom);
        if (data.species == null) return null;
        data.readSpecies(rom);
        data.readAnchors(rom, region);
        data.readSaveLayout(rom);
        data.readPlaces(rom);
        data.readTables(rom);
        data.readMovedDex();
        data.readWild(rom);
        return data;
    }

    /** Whether the header at 0x100 points to a species name table that reads as names. */
    private static boolean header(byte[] rom) {
        int names = offset(rom, 0x144), stats = offset(rom, 0x1BC);
        return names >= 0 && stats >= 0 && names(rom, names, SPECIES_NAME, 8);
    }

    private void readNames(byte[] rom) {
        boolean header = engine != Engine.RUBY_SAPPHIRE;
        int speciesAt = header ? offset(rom, 0x144) : -1, movesAt = header ? offset(rom, 0x148) : -1;
        if (speciesAt < 0 || !names(rom, speciesAt, SPECIES_NAME, 8)) speciesAt = find(rom, SPECIES_NAME, 0xAC);
        if (movesAt < 0 || !names(rom, movesAt, MOVE_NAME, 8)) movesAt = find(rom, MOVE_NAME, 0xAE);
        if (speciesAt < 0) {
            notes.add("no species names");
            return;
        }
        // The names end where the next table starts (the move names follow them in the original games).
        int limit = 3000;
        if (movesAt > speciesAt) limit = Math.min(limit, (movesAt - speciesAt) / SPECIES_NAME);
        species = table(rom, speciesAt, SPECIES_NAME, countNames(rom, speciesAt, SPECIES_NAME, limit));
        if (movesAt >= 0) moves = table(rom, movesAt, MOVE_NAME, countNames(rom, movesAt, MOVE_NAME, 3000));
        notes.add(species.length + " species names, " + (moves == null ? 0 : moves.length) + " move names");
    }

    private void readSpecies(byte[] rom) {
        int icons = -1, palettes = -1, statsAt = -1, itemsAt = -1, battleMoves = -1;
        if (engine != Engine.RUBY_SAPPHIRE) {
            icons = offset(rom, 0x138);
            int ids = offset(rom, 0x13C), paletteTable = offset(rom, 0x140);
            statsAt = offset(rom, 0x1BC);
            itemsAt = offset(rom, 0x1C8);
            battleMoves = offset(rom, 0x1CC);
            if (icons >= 0) speciesCount = pointerRun(rom, icons, 3000);
            if (icons >= 0 && ids >= 0 && speciesCount > 0) {
                iconPaletteIndex = java.util.Arrays.copyOfRange(rom, ids, ids + speciesCount);
                iconPalettes = iconPalettes(rom, paletteTable);
                iconPixels = iconPixels(rom, icons, speciesCount);
            }
        } else {
            int[] art = findArt(rom);
            icons = art[0];
            statsAt = art[2];
            speciesCount = icons >= 0 ? 440 : 0;
            if (icons >= 0 && art[1] >= 0) {
                iconPaletteIndex = java.util.Arrays.copyOfRange(rom, icons + 4 * speciesCount, icons + 5 * speciesCount);
                iconPalettes = java.util.Arrays.copyOfRange(rom, art[1], art[1] + 96);
                iconPixels = iconPixels(rom, icons, speciesCount);
            }
        }
        if (speciesCount == 0) speciesCount = species.length;
        if (species.length > speciesCount) species = java.util.Arrays.copyOf(species, speciesCount);
        if (statsAt >= 0 && statsAt + STATS_SIZE * speciesCount <= rom.length) {
            stats = java.util.Arrays.copyOfRange(rom, statsAt, statsAt + STATS_SIZE * speciesCount);
        }
        // The egg: its own name where the game has one ("EGG", "Bad Egg"; the last such, as a spare slot
        // may be named Egg too), else the slot after the last name.
        for (int i = 1; i < species.length; ++i) {
            String name = species[i] == null ? "" : species[i].toUpperCase(java.util.Locale.ROOT);
            if (name.equals("EGG") || name.equals("BAD EGG")) eggSpecies = i;
        }
        if (eggSpecies < 0) eggSpecies = species.length;
        int moveCount = moves == null ? 355 : moves.length;
        if (battleMoves < 0) battleMoves = findBattleMoves(rom, moveCount);
        if (battleMoves >= 0) {
            basePp = new byte[moveCount];
            for (int m = 0; m < moveCount && battleMoves + m * MOVE_SIZE + 5 <= rom.length; ++m) basePp[m] = rom[battleMoves + m * MOVE_SIZE + 4];
        }
        items = itemsAt >= 0 ? items(rom, itemsAt) : findItems(rom);
        notes.add(speciesCount + " species, egg " + eggSpecies + ", icons " + (iconPixels != null) + ", base stats "
                + (stats != null) + ", " + (items == null ? 0 : items.length) + " items, move PP " + (basePp != null));
    }

    /** The icon palettes: a table of { palette pointer, tag } entries, up to six. */
    private static byte[] iconPalettes(byte[] rom, int table) {
        if (table < 0) return null;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < 6; ++i) {
            int at = offset(rom, table + 8 * i);
            if (at < 0 || !colours(rom, at, 16)) break;
            out.write(rom, at, 32);
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    /** Each species' icon, 1 KB of two 32x32 frames; all zero where a species has none. */
    private static byte[] iconPixels(byte[] rom, int table, int count) {
        byte[] out = new byte[count * ICON_BYTES];
        for (int k = 0; k < count; ++k) {
            int at = offset(rom, table + 4 * k);
            if (at >= 0 && at + ICON_BYTES <= rom.length) System.arraycopy(rom, at, out, k * ICON_BYTES, ICON_BYTES);
        }
        return out;
    }

    /**
     * gItems: entries with the name first, entry 0 "????????" and unnamed. The original games' are 44 bytes with
     * a 14-byte name and the description's pointer at 20; games rebuilt from the decompilation may have longer
     * entries and names (48 and 20), so the size, the name's length and where the pointer is are found from the
     * first entries. Read on while the name ends inside its length and the description is a pointer.
     */
    private static String[] items(byte[] rom, int at) {
        int[] layout = itemLayout(rom, at);
        if (layout == null) return null;
        int size = layout[0], name = layout[1], description = layout[2];
        List<String> out = new ArrayList<>();
        for (int e = at; e + size <= rom.length && out.size() < 3000; e += size) {
            if (!terminated(rom, e, name) || (out.size() > 0 && u32(rom, e + description) != 0 && offset(rom, e + description) < 0)) break;
            out.add(text(rom, e, name));
        }
        return out.size() < 2 ? null : out.toArray(new String[0]);
    }

    /** The item entries' size, name length and description offset, by entries 1 to 4; null when none fits. */
    private static int[] itemLayout(byte[] rom, int at) {
        for (int size : new int[] {ITEM_SIZE, 48, 52, 56, 40}) {
            for (int name : new int[] {20, ITEM_NAME}) {
                if (name + 4 > size) continue;
                boolean named = true;
                for (int k = 1; k <= 4 && named; ++k) {
                    int e = at + k * size;
                    named = terminated(rom, e, name) && letter(rom[e] & 0xFF);
                }
                if (!named) continue;
                for (int description = (name + 3) & ~3; description + 4 <= size; description += 4) {
                    boolean pointed = true;
                    for (int k = 1; k <= 4 && pointed; ++k) pointed = pointer(rom, at + k * size + description);
                    if (pointed) return new int[] {size, name, description};
                }
            }
        }
        return null;
    }

    /** Whether a character in the games' alphabet is a letter. */
    private static boolean letter(int c) { return c >= 0xBB && c <= 0xEE; }

    /** Ruby and Sapphire: the item table found by its first ball. */
    private static String[] findItems(byte[] rom) {
        byte[] first = encode("MASTER BALL");
        for (int at = ITEM_SIZE; at + ITEM_SIZE * 2 <= rom.length; at += 4) {
            if (!matches(rom, at, first) || u16(rom, at + ITEM_NAME) != 1 || u16(rom, at - ITEM_SIZE + ITEM_NAME) != 0) continue;
            return items(rom, at - ITEM_SIZE);
        }
        return null;
    }

    /** gBattleMoves: 12-byte entries, an empty entry 0, then Pound (40, Normal, 100%, 35 PP) and Karate Chop. */
    private static int findBattleMoves(byte[] rom, int count) {
        byte[] first = {40, 0, 100, 35}, second = {50, 1, 100, 25};
        for (int at = 0; at + MOVE_SIZE * count <= rom.length; at += 4) {
            if (!matches(rom, at + MOVE_SIZE + 1, first) || !matches(rom, at + 2 * MOVE_SIZE + 1, second)) continue;
            boolean empty = true;
            for (int i = 0; i < 8 && empty; ++i) empty = rom[at + i] == 0;
            if (empty) return at;
        }
        return -1;
    }

    /**
     * Ruby and Sapphire: gMonIconTable (followed by its palette indices), the icon palettes and the base
     * stats, by their shape. Returns { icons, palettes, stats } as file offsets, -1 where not found.
     */
    private static int[] findArt(byte[] rom) {
        final int count = 440, tag = 56000;
        int length = rom.length, icons = -1, palettes = -1, stats = -1;
        for (int at = 0; at + count * 5 <= length && icons < 0; at += 4) {
            if (!pointer(rom, at) || !pointer(rom, at + 4 * (count - 1))) continue;
            boolean found = true;
            for (int i = 0; i < count && found; ++i) found = pointer(rom, at + 4 * i) && (rom[at + 4 * count + i] & 0xFF) <= 2;
            if (found) icons = at;
        }
        for (int at = 0; at + 24 <= length && palettes < 0; at += 4) {
            if (u16(rom, at + 4) == tag && u16(rom, at + 12) == tag + 1 && u16(rom, at + 20) == tag + 2 && pointer(rom, at)) {
                palettes = (int) (u32(rom, at) - ROM);
            }
        }
        byte[] first = {45, 49, 49, 45, 65, 65};
        for (int at = STATS_SIZE; at + STATS_SIZE * count <= length && stats < 0; at += 4) {
            boolean match = true;
            for (int i = 0; i < first.length && match; ++i) match = rom[at + i] == first[i];
            for (int i = 1; i <= STATS_SIZE && match; ++i) match = rom[at - i] == 0;
            if (match) stats = at - STATS_SIZE;
        }
        return new int[] {icons, palettes, stats};
    }

    // --- the game's own code ---

    /**
     * Runs of instructions that load an address, by what the address is, for each engine. ".." is a byte
     * that may differ (a call's target). The address is the literal loaded by the instruction the run ends
     * with. Several runs a name: the value most of the runs found agree on is taken.
     */
    private static final Map<Engine, String[][]> ANCHORS = new HashMap<>();
    static {
        ANCHORS.put(Engine.FIRERED_LEAFGREEN, new String[][] {
                {"party", "30dc4846017801200840002806d10248", "0202484601780120084000280dd10548", "10481149401801780222114301700f4c"},
                {"partyCount", "0ce1........0b480b490968097c0b4a", "0028f0d1201c311c6422........0349", "08bc9846f0bc02bc0847000010b50248"},
                {"mapHeader", "4e464546e0b482b00020814680463149", "48680078814500d385e02f4a92462d4b", "64c864c164c864c156463168c918174a"},
                {"saveBlock1", "04600948........094809490160094a", "014802bc08470000215a410800b50748", "40002c18........012833d10022154f"},
                {"saveBlock2", "00240462446204600948........0948", "2c350003124800885086138593851148", "31e7903d0003f27f002a34d00b4c0b4d"},
                {"storage", "0a4a0a48081810600a4808182060094a", "8a460968264f26483a1c........254e", "24960302c0d93c08b995080800b50349"},
                {"main", "04701a480470................18480470184f", "002801d1........01bc004710b50b48", "00280fd1........000600280ad1064c"},
                {"battleType", "00d0013301319142f7db93420ed1094a", "........03b070bc01bc004700b50d48", "c83b0202542b0202dc3d020230b50448"},
                {"battlers", "0b4800684021084000280ed100240948", "074a0849116008480370516044700749", "06490020087006485060012048700549"},
                {"battleMons", "6746f872002391462348804610322248", "087200239146204fb8464c4610341f48", "4d4eb2467f2849d00025644658234b4a"},
                {"mapPalette", "c0212022........99e03cf23e081448", "e0990302cf0c0000........74e00548"},
                {"mapTiles", "964700005af23e08........62e00b49"},
                {"mapNames", "........286822494018012101802348", "024908e000000000a8ff2ef23e080448"},
                {"mapSevii", "0021164a107d104b98468e2837d9144c", "42005446101900784d1cc52825d00d4e"},
                {"screen0", "........0006000e01283dd143e00348"},
                {"screen1", "........35e09c083f08d49903020248"},
                {"screen2", "0000fc0a3f08d4990302d60400000248"},
                {"screen3", "00000c0c3f08d4990302860900000348"},
                {"corners", "0004050cb54202d3701e0004050c0d49"},
                {"sizes", "ac88ed8826480768b88a5838b8822448"},
                {"heroHead", "0000e89903020c5000039cf53e080a48"},
                {"heroineHead", "011c216006480068007a01280bd10448"},
                {"heroPalette", "80210cad696010890004084368602748"},
                {"heroinePalette", "........1e480068007a012801d11d48"},
        });
        ANCHORS.put(Engine.EMERALD, new String[][] {
                {"party", "6ee02889013028816420391c41430348", "4000814219d100240ce0642060430849", "0c48007884421fda0b4e642060430a49"},
                {"partyCount", "fbfb011cce204000814223d001340448", "2ae00000ec440202e944020200240c48", "e9440202cc033208ec44020201340448"},
                {"mapHeader", "0006000e0e2802d11422904650270d48", "c724240109190c4a6846........0b48", "8c5d0003800100051873030200b50948"},
                {"saveBlock1", "184e00245046043807990b1819881648", "aa18301c........3a68002a0bdb2a48", "........0006000e8442d1db00241e49"},
                {"saveBlock2", "08490860506210600748........0749", "fc260003124800885086138593851148", "02bc0847000000487047ac2302020148"},
                {"storage", "10600748........0749074808600749", "09490a48201808600948201828600949", "8a4609682b4f2b483a1c........2a48"},
                {"main", "1a4a14701a49fc231b01181c0880194f", "002801d1........01bc004700b5094a", "544a0202945d00030898020210b5074c"},
                {"battleType", "13496018017802200840002805d01148", "b07789e10000c0220003143000030748", "00d0013301319142f7db93420fd10a4a"},
                {"battlers", "174800684021084000280ed100241548", "1448906002208870d3600320c8701149", "21705546154a90466a6001266670144a"},
                {"battleMons", "6746f872002391462348804610322248", "087200239146204fb8464c4610341f48", "4d4eb2467f2849d000254e4658244b4a"},
                {"mapPalette", "0006........0006002800d0c7e00248"},
                {"mapTiles", "8330007800280ad0081c803000780249", "0022009220e044a103027cf759080248"},
                {"mapTilemap", "0006002800d0e7e02068803000780549", "1cfedce0000044a10302e0045a080248"},
                {"mapEntries", "2868028880888146be88fb880096204d", "f9fe2c4989460a68017d118006682a49", "0004070c10687f300021017012680e4b"},
                {"heroPalette", "134a0692802206ae030c104370601048"},
                {"heroTiles", "44a1030270b58ab000040904090c134a"},
                {"heroinePalette", "19480068007a012803d1184806901848"},
                {"heroineTiles", "44a1030219480068007a012803d11848"},
        });
    }

    /** What each anchor's runs led to: the value most agree on, or 0 when none were found. */
    final Map<String, Long> anchors = new HashMap<>();

    private void readAnchors(byte[] rom, char region) {
        String[][] table = ANCHORS.get(engine);
        if (table != null) {
            anchors.putAll(resolve(rom, table));
            for (int i = 0; i < RAM.length; ++i) {
                Long value = anchors.get(RAM[i]);
                if (value != null && inRam(value)) ram[i] = value;
            }
        } else if (region == 'E') {
            // Ruby and Sapphire (US), which no anchors were taken from: pret's symbol files.
            long[] ruby = {0x03004360L, 0x03004350L, 0x0202E828L, 0x02025734L, 0x02024EA4L, 0x020300A0L, 0x03001770L,
                    0x020239F8L, 0x02024A68L, 0x02024A80L};
            System.arraycopy(ruby, 0, ram, 0, ram.length);
        } else {
            // Ruby and Sapphire elsewhere in Europe keep the party 0x10 later and the rest unknown.
            ram[PARTY] = 0x03004370L;
            ram[PARTY_COUNT] = 0x03004360L;
        }
        List<String> missing = new ArrayList<>();
        for (int i = 0; i < RAM.length; ++i) if (ram[i] == 0) missing.add(RAM[i]);
        notes.add(missing.isEmpty() ? "all memory addresses found" : "memory addresses not found: " + missing);
    }

    /** Each name's value: the one most of its runs found, where each run is found in the cartridge. */
    static Map<String, Long> resolve(byte[] rom, String[][] table) {
        // One pass over the cartridge, looking each halfword up among the runs' first fixed halfwords.
        List<int[]> runs = new ArrayList<>();
        List<byte[]> fixedBytes = new ArrayList<>();
        List<boolean[]> fixedMask = new ArrayList<>();
        Map<Integer, List<Integer>> byFirst = new HashMap<>();
        for (int t = 0; t < table.length; ++t) {
            for (int s = 1; s < table[t].length; ++s) {
                String hex = table[t][s];
                int length = hex.length() / 2;
                byte[] bytes = new byte[length];
                boolean[] fixed = new boolean[length];
                for (int i = 0; i < length; ++i) {
                    String pair = hex.substring(2 * i, 2 * i + 2);
                    fixed[i] = !pair.equals("..");
                    if (fixed[i]) bytes[i] = (byte) Integer.parseInt(pair, 16);
                }
                int first = -1;
                for (int i = 0; i + 1 < length && first < 0; i += 2) if (fixed[i] && fixed[i + 1]) first = i;
                if (first < 0) continue;
                int index = runs.size();
                runs.add(new int[] {t, first, length});
                fixedBytes.add(bytes);
                fixedMask.add(fixed);
                byFirst.computeIfAbsent((bytes[first] & 0xFF) | (bytes[first + 1] & 0xFF) << 8, k -> new ArrayList<>()).add(index);
            }
        }
        List<Map<Long, Integer>> votes = new ArrayList<>();
        for (int t = 0; t < table.length; ++t) votes.add(new HashMap<>());
        for (int at = 0; at + 2 <= rom.length; at += 2) {
            List<Integer> candidates = byFirst.get(u16(rom, at));
            if (candidates == null) continue;
            for (int index : candidates) {
                int[] run = runs.get(index);
                int start = at - run[1], length = run[2];
                if (start < 0 || start + length > rom.length) continue;
                byte[] bytes = fixedBytes.get(index);
                boolean[] fixed = fixedMask.get(index);
                boolean same = true;
                for (int i = 0; i < length && same; ++i) same = !fixed[i] || rom[start + i] == bytes[i];
                if (!same) continue;
                long value = literal(rom, start + length - 2);
                if (value != 0) votes.get(run[0]).merge(value, 1, Integer::sum);
            }
        }
        Map<String, Long> out = new HashMap<>();
        for (int t = 0; t < table.length; ++t) {
            long best = 0;
            int most = 0;
            for (Map.Entry<Long, Integer> vote : votes.get(t).entrySet()) {
                if (vote.getValue() > most) {
                    most = vote.getValue();
                    best = vote.getKey();
                }
            }
            out.put(table[t][0], best);
        }
        return out;
    }

    /** The value the Thumb instruction at [at] loads, when it is LDR Rd, [PC, #n]; else 0. */
    private static long literal(byte[] rom, int at) {
        int instruction = u16(rom, at);
        if ((instruction & 0xF800) != 0x4800) return 0;
        int target = (at + 4 & ~3) + (instruction & 0xFF) * 4;
        return target + 4 <= rom.length ? u32(rom, target) : 0;
    }

    private int anchored(String name, int least) {
        Long value = anchors.get(name);
        if (value == null || value == 0) return -1;
        long at = value - ROM;
        return at >= 0 && at + least <= Integer.MAX_VALUE ? (int) at : -1;
    }

    static boolean inRam(long address) {
        long area = address >>> 24;
        return area == 2 || area == 3;
    }

    // --- the save's layout ---

    private static final String[] KANTO_POCKETS = {"Items", "Key Items", "Balls", "TMs & HMs", "Berries"};
    private static final String[] HOENN_POCKETS = {"Items", "Balls", "TMs & HMs", "Berries", "Key Items"};
    /** The pockets as kept in the save (items, key items, balls, TMs, berries), in the order each region shows them. */
    private static final int[] KANTO_ORDER = {0, 1, 2, 3, 4}, HOENN_ORDER = {0, 2, 3, 4, 1};

    /**
     * From the header: the flags (+0x50), the PC's items and the bag after them (+0xEC, with the pockets'
     * sizes at +0xDC), money just before the PC's items, the dex in the second save block (+0x58) and its
     * size (+0x70), and the game-clear flag (+0xDC). The money key and the first badge's flag sit where
     * the engine keeps them: FireRed's key ends the second save block, Emerald's is at 0xAC; the badges
     * are 12 flags before the game-clear flag in Kanto and 3 after it in Hoenn. Ruby and Sapphire, without
     * a header, from pret's pokeruby.
     */
    private void readSaveLayout(byte[] rom) {
        if (engine == Engine.RUBY_SAPPHIRE) {
            flags = 0x1220;
            money = 0x490;
            badgeFlag = 0x807;
            clearFlag = 0x804;
            dex = 0x18;
            dexCount = 386;
            inBattle = 0x43D;
            pocketNames = HOENN_POCKETS;
            pocketOffsets = new int[] {0x560, 0x600, 0x640, 0x740, 0x5B0};
            pocketSizes = new int[] {20, 16, 64, 46, 20};
            return;
        }
        boolean kanto = engine == Engine.FIRERED_LEAFGREEN;
        flags = (int) u32(rom, 0x150);
        dex = (int) u32(rom, 0x158);
        dexCount = (int) u32(rom, 0x170);
        clearFlag = (int) u32(rom, 0x1DC);
        int pc = (int) u32(rom, 0x1EC), pcCount = rom[0x1E9] & 0xFF;
        money = kanto ? kantoMoney(rom, pc) : pc - 8;
        key = kanto ? kantoKey(rom, (int) u32(rom, 0x188) - 4) : 0xAC;
        badgeFlag = kanto ? clearFlag - 12 : clearFlag + 3;
        inBattle = 0x439;
        int[] sizes = new int[5], offsets = new int[5];
        int at = pc + 4 * pcCount;
        for (int p = 0; p < 5; ++p) {
            sizes[p] = rom[0x1E4 + p] & 0xFF;
            offsets[p] = at;
            at += 4 * sizes[p];
        }
        int[] order = kanto ? KANTO_ORDER : HOENN_ORDER;
        pocketNames = kanto ? KANTO_POCKETS : HOENN_POCKETS;
        pocketOffsets = new int[5];
        pocketSizes = new int[5];
        for (int p = 0; p < 5; ++p) {
            pocketOffsets[p] = offsets[order[p]];
            pocketSizes[p] = sizes[order[p]];
        }
        notes.add("save layout from the header: flags 0x" + Integer.toHexString(flags) + ", money 0x" + Integer.toHexString(money)
                + (key < 0 ? " (plain)" : "") + ", bag " + java.util.Arrays.toString(sizes) + ", dex of " + dexCount);
        if (kanto) movedBag(rom, pc + 4 * pcCount);
    }

    /** Where the bag was in the first save block, for a game that moved it out; -1 for the others. */
    private int bagWas = -1;

    /**
     * Some games built on FireRed's engine (Unbound among them) keep a far larger bag in free memory and give
     * the game a table of its pockets: five pairs of an address and a slot count, in the save's pocket order,
     * each pocket starting where the one before ends. Their dex then takes the bag's old place.
     */
    private void movedBag(byte[] rom, int was) {
        int found = -1;
        for (int at = 0; at + 40 <= rom.length; at += 4) {
            boolean fits = true;
            for (int p = 0; p < 5 && fits; ++p) {
                long address = u32(rom, at + 8 * p), slots = u32(rom, at + 8 * p + 4);
                fits = address >= 0x02000000L && address < 0x02040000L && slots > 0 && slots <= 1000
                        && (p == 4 || u32(rom, at + 8 * p + 8) == address + 4 * slots);
            }
            if (!fits) continue;
            if (found >= 0) return; // Two such tables: not sure which.
            found = at;
        }
        if (found < 0) return;
        for (int p = 0; p < 5; ++p) {
            pocketOffsets[p] = (int) u32(rom, found + 8 * KANTO_ORDER[p]);
            pocketSizes[p] = (int) u32(rom, found + 8 * KANTO_ORDER[p] + 4);
        }
        bagWas = was;
        notes.add("bag moved to " + Integer.toHexString(pocketOffsets[0]) + ", pockets " + java.util.Arrays.toString(pocketSizes));
    }

    /**
     * A game that moved its bag keeps its larger dex where the bag was: the two flag arrays one after the other,
     * each at least long enough for its national dex (one bit a number, and a spare byte); the reader finds how
     * long. The national dex counts them.
     */
    private void readMovedDex() {
        if (bagWas < 0 || national == null) return;
        int highest = 0;
        for (int n : national) if (n <= 2000) highest = Math.max(highest, n);
        if (highest <= dexCount) return;
        dexCount = highest;
        dexFlags = bagWas;
        dexFlagBytes = highest / 8 + 1;
        notes.add("dex of " + highest + " where the bag was");
    }

    /**
     * Where a Kanto game keeps its money: just before the PC's items, at the offset its code adds to the
     * first save block most often (FireRed's coins and registered item sit between the two; games rebuilt
     * from the decomp may keep more there).
     */
    private static int kantoMoney(byte[] rom, int pc) {
        int best = pc - 8, bestCount = 0;
        for (int at = pc - 0x20; at < pc; at += 4) {
            int count = offsetBuilds(rom, at >> 2, 2);
            if (count > bestCount) {
                best = at;
                bestCount = count;
            }
        }
        return best;
    }

    /**
     * FireRed scrambles money and bag counts with a key ending the second save block, and its code
     * reaches for that key often; a game that does not (some rebuilt from the decomp keep them plain)
     * gets no key.
     */
    private static int kantoKey(byte[] rom, int key) {
        return key % 16 == 0 && key >> 4 < 256 && offsetBuilds(rom, key >> 4, 4) < 8 ? -1 : key;
    }

    /** How often the code builds a number as {@code movs rN, #imm} then {@code lsls rN, rN, #shift}. */
    private static int offsetBuilds(byte[] rom, int imm, int shift) {
        if (imm <= 0 || imm > 255) return 0;
        int count = 0;
        for (int i = 0; i + 3 < rom.length; i += 2) {
            int r = rom[i + 1] & 0xFF;
            if ((rom[i] & 0xFF) != imm || (r & 0xF8) != 0x20) continue;
            r &= 7;
            if ((rom[i + 2] & 0xFF) == (((shift << 6) | (r << 3) | r) & 0xFF) && (rom[i + 3] & 0xFF) == shift >> 2) count++;
        }
        return count;
    }

    // --- wild encounters ---

    static final int WILD_FIELDS = 7;
    static final String[] WILD_METHODS = {"Grass", "Water", "Rock Smash", "Old Rod", "Good Rod", "Super Rod"};
    private static final int WILD_ENTRY = 20;
    /** Slots per kind of encounter: walking, surfing, smashing rocks and fishing (all three rods). */
    private static final int[] WILD_SLOTS = {12, 5, 5, 10};
    /** Each slot's chance in percent, and for fishing which rod it belongs to (pret's wild_encounter.c). */
    private static final int[][] SLOT_CHANCES = {
            {20, 20, 10, 10, 10, 10, 5, 5, 4, 4, 1, 1}, {60, 30, 5, 4, 1}, {60, 30, 5, 4, 1},
            {70, 30, 60, 20, 20, 40, 40, 15, 4, 1}};
    private static final int[] ROD_OF_SLOT = {3, 3, 4, 4, 4, 5, 5, 5, 5, 5};
    /** The end of the map lookup (pret's Overworld_GetMapHeaderByGroupAndId), before its pointer to gMapGroups. */
    private static final byte[] MAP_GROUPS_CODE = {(byte) 0x80, 0x18, 0x00, 0x68, (byte) 0x89, 0x0B, 0x09, 0x18, 0x08, 0x68, 0x70, 0x47};

    /**
     * The wild encounters (pret's gWildMonHeaders): entries of a map's group and number, then four pointers, any
     * of them null, to walking, surfing, rock smashing and fishing lists (a rate, then slots of the lowest and
     * highest level and the species), ending with group and number 0xFF. The longest such table is the game's;
     * another whose maps are all in it holds the same places at some times of day (Unbound's night). Each map
     * is named by its header's region map section, through the table of map groups: found through the code that
     * reads it, else as the table through which every map in the encounters leads to a map header.
     */
    private void readWild(byte[] rom) {
        if (places == null) return;
        List<int[]> tables = new ArrayList<>();
        for (int at = 0; at + WILD_ENTRY <= rom.length; ) {
            int count = 0;
            while (at + WILD_ENTRY * (count + 1) + 2 <= rom.length && wildEntry(rom, at + WILD_ENTRY * count)) ++count;
            int end = at + WILD_ENTRY * count;
            if (count >= 3 && end + 2 <= rom.length && (rom[end] & 0xFF) == 0xFF && (rom[end + 1] & 0xFF) == 0xFF) {
                tables.add(new int[] {at, count});
                at = end;
            } else {
                at += 4;
            }
        }
        if (tables.isEmpty()) return;
        int[] main = tables.get(0);
        for (int[] table : tables) if (table[1] > main[1]) main = table;
        java.util.Set<Integer> mainMaps = new java.util.HashSet<>();
        for (int e = 0; e < main[1]; ++e) mainMaps.add(u16(rom, main[0] + WILD_ENTRY * e));
        List<int[]> used = new ArrayList<>();
        used.add(new int[] {main[0], main[1], 0});
        for (int[] table : tables) {
            if (table == main) continue;
            boolean inside = true;
            for (int e = 0; e < table[1] && inside; ++e) inside = mainMaps.contains(u16(rom, table[0] + WILD_ENTRY * e));
            if (inside) used.add(new int[] {table[0], table[1], 1});
        }
        long[] found = mapGroups(rom, main);
        if (found == null) {
            notes.add("wild encounters found, but not their maps");
            return;
        }
        int groups = (int) found[0];
        long scramble = found[1];
        Map<String, int[]> merged = new java.util.LinkedHashMap<>();
        for (int[] table : used) {
            for (int e = 0; e < table[1]; ++e) {
                int entry = table[0] + WILD_ENTRY * e;
                int header = mapHeader(rom, groups, scramble, rom[entry] & 0xFF, rom[entry + 1] & 0xFF);
                if (header < 0) continue;
                int section = rom[header + 0x14] & 0xFF;
                for (int kind = 0; kind < 4; ++kind) {
                    int info = offset(rom, entry + 4 + 4 * kind);
                    if (info < 0 || rom[info] == 0) continue;
                    int slots = offset(rom, info + 4);
                    for (int s = 0; s < WILD_SLOTS[kind]; ++s) {
                        int slot = slots + 4 * s, species = u16(rom, slot + 2);
                        int method = kind == 3 ? ROD_OF_SLOT[s] : kind;
                        String key = section + "," + method + "," + species + "," + table[2];
                        int[] record = merged.get(key);
                        if (record == null) {
                            record = new int[] {section, method, species, rom[slot] & 0xFF, rom[slot + 1] & 0xFF, 0, table[2]};
                            merged.put(key, record);
                        }
                        record[3] = Math.min(record[3], rom[slot] & 0xFF);
                        record[4] = Math.max(record[4], rom[slot + 1] & 0xFF);
                        // A place made of several maps (a cave's floors) keeps the best chance, not their sum.
                        record[5] = Math.max(record[5], slotChance(rom, slots, WILD_SLOTS[kind], kind, s, species));
                    }
                }
            }
        }
        wild = new int[merged.size() * WILD_FIELDS];
        int i = 0;
        for (int[] record : merged.values()) {
            System.arraycopy(record, 0, wild, i, WILD_FIELDS);
            i += WILD_FIELDS;
        }
        notes.add(merged.size() + " wild encounters in " + main[1] + " maps" + (used.size() > 1 ? ", and at some times of day" : ""));
    }

    /** One species' chance in a list: the sum of its slots' chances, within the same rod when fishing. */
    private static int slotChance(byte[] rom, int slots, int count, int kind, int slot, int species) {
        int sum = 0;
        for (int s = 0; s < count; ++s) {
            if (u16(rom, slots + 4 * s + 2) != species || kind == 3 && ROD_OF_SLOT[s] != ROD_OF_SLOT[slot]) continue;
            sum += SLOT_CHANCES[kind][s];
        }
        return sum;
    }

    /** Whether a wild encounter entry is at [entry]: some lists, each a rate of 0 or slots that look real. */
    private boolean wildEntry(byte[] rom, int entry) {
        if ((rom[entry] & 0xFF) == 0xFF && (rom[entry + 1] & 0xFF) == 0xFF) return false;
        boolean any = false;
        for (int kind = 0; kind < 4; ++kind) {
            long value = u32(rom, entry + 4 + 4 * kind);
            if (value == 0) continue;
            int info = offset(rom, entry + 4 + 4 * kind);
            if (info < 0 || info + 8 > rom.length) return false;
            if (rom[info] == 0) {
                any = true;
                continue;
            }
            int slots = offset(rom, info + 4);
            if (slots < 0 || slots + 4 * WILD_SLOTS[kind] > rom.length) return false;
            for (int s = 0; s < WILD_SLOTS[kind]; ++s) {
                int low = rom[slots + 4 * s] & 0xFF, high = rom[slots + 4 * s + 1] & 0xFF, species = u16(rom, slots + 4 * s + 2);
                if (low < 1 || low > high || high > 100 || species == 0 || species >= speciesCount) return false;
            }
            any = true;
        }
        return any;
    }

    /**
     * gMapGroups and the key its group pointers are scrambled with (0 for none), or null. Found through the code
     * that reads it, else the first table through which the maps lead to headers. A table found through that code may miss a map or two. Some hacks move the code and
     * scramble the group pointers: the new code keeps the table's address with the key in the word after it.
     */
    private long[] mapGroups(byte[] rom, int[] table) {
        for (int at = 0; at + MAP_GROUPS_CODE.length + 4 <= rom.length; at += 2) {
            if (rom[at] != MAP_GROUPS_CODE[0] || !matches(rom, at, MAP_GROUPS_CODE)) continue;
            int literal = at + MAP_GROUPS_CODE.length;
            if (literal % 4 != 0) continue;
            int groups = offset(rom, literal);
            if (groups < 0) continue;
            if (leads(rom, groups, 0, table, 20)) return new long[] {groups, 0};
            long address = u32(rom, literal);
            for (int use = 0; use + 8 <= rom.length; use += 4) {
                if (use == literal || u32(rom, use) != address) continue;
                long key = u32(rom, use + 4);
                if (key != 0 && leads(rom, groups, key, table, 20)) return new long[] {groups, key};
            }
        }
        // A table that starts a word early can lead too (its groups shifted by one): take the one the code names.
        int first = -1;
        for (int at = 0, tried = 0; at + 4 <= rom.length && tried < 16; at += 4) {
            if (mapHeader(rom, at, 0, rom[table[0]] & 0xFF, rom[table[0] + 1] & 0xFF) < 0 || !leads(rom, at, 0, table, 0)) continue;
            if (first < 0) first = at;
            ++tried;
            if (named(rom, at)) return new long[] {at, 0};
        }
        return first < 0 ? null : new long[] {first, 0};
    }

    /** Whether a word-aligned pointer to [at] is somewhere in the cartridge, as code keeps the tables it reads. */
    private static boolean named(byte[] rom, int at) {
        long address = ROM + at;
        for (int use = 0; use + 4 <= rom.length; use += 4) if (u32(rom, use) == address) return true;
        return false;
    }

    /** Whether a table's maps lead to headers through [groups]: all of them, or all but one in [slack] when slack > 0. */
    private static boolean leads(byte[] rom, int groups, long key, int[] table, int slack) {
        int missing = 0;
        for (int e = 0; e < table[1]; ++e) {
            int entry = table[0] + WILD_ENTRY * e;
            if (mapHeader(rom, groups, key, rom[entry] & 0xFF, rom[entry + 1] & 0xFF) < 0) ++missing;
        }
        return slack > 0 ? missing * slack <= table[1] : missing == 0;
    }

    /** The header of map [number] in [group], or -1: its layout and events are pointers into the cartridge. */
    private static int mapHeader(byte[] rom, int groups, long key, int group, int number) {
        if (groups < 0 || groups + 4 * group + 4 > rom.length) return -1;
        long target = (u32(rom, groups + 4 * group) ^ key) - ROM;
        int list = target >= 0 && target < rom.length ? (int) target : -1;
        int header = list < 0 ? -1 : offset(rom, list + 4 * number);
        if (header < 0 || header + 0x18 > rom.length || offset(rom, header) < 0 || offset(rom, header + 4) < 0) return -1;
        return header;
    }

    // --- places and the region map ---

    private void readPlaces(byte[] rom) {
        try {
            if (engine == Engine.FIRERED_LEAFGREEN) readKanto(rom);
            else if (engine == Engine.EMERALD) readHoenn(rom);
            else readRuby(rom);
        } catch (RuntimeException error) {
            Logs.w("The region map did not read", error);
            notes.add("region map failed: " + error);
        }
        notes.add((places == null ? 0 : places.length) + " places, map " + (kantoMap != null || hoennMap != null));
    }

    /** FireRed's engine: the section names from KANTO_MAPSEC_START (0x58), the map from its own pieces. */
    private void readKanto(byte[] rom) {
        firstSection = 0x58;
        int names = anchored("mapNames", 4);
        if (names >= 0) {
            List<String> out = new ArrayList<>();
            for (int e = names; e + 4 <= rom.length && out.size() < 256 - firstSection && pointer(rom, e); e += 4) {
                out.add(text(rom, offset(rom, e), 24));
            }
            if (out.size() >= 8) places = out.toArray(new String[0]);
        }
        if (places == null) places = kantoNames(rom);
        int[] screens = new int[4];
        for (int s = 0; s < 4; ++s) screens[s] = anchored("screen" + s, 4);
        kantoMap = KantoMap.from(rom, anchored("mapPalette", 160), anchored("mapTiles", 4), screens,
                anchored("mapSevii", 90), anchored("corners", 4), anchored("sizes", 4),
                anchored("heroHead", 4), anchored("heroPalette", 32), anchored("heroineHead", 4), anchored("heroinePalette", 32));
        if (kantoMap == null && places != null) {
            int[] at = KantoMap.findByData(rom, firstSection);
            if (at != null) {
                kantoMap = KantoMap.from(rom, at[0], at[1], new int[] {at[2], at[3], at[4], at[5]}, -1, at[6], at[7],
                        at[8], at[9], at[10], at[11]);
                if (kantoMap != null) notes.add("map found by its data");
            }
        }
    }

    /**
     * The section names when the code that reads them was not found (a game rebuilt from the decompilation): the
     * table of pointers to names whose first two are Pallet Town and Viridian City, as the sections start in
     * every game on FireRed's engine, in capitals or not.
     */
    private String[] kantoNames(byte[] rom) {
        for (int at = 0; at + 8 <= rom.length; at += 4) {
            int first = offset(rom, at);
            if (first < 0 || !text(rom, first, 24).equalsIgnoreCase("Pallet Town")) continue;
            int second = offset(rom, at + 4);
            if (second < 0 || !text(rom, second, 24).equalsIgnoreCase("Viridian City")) continue;
            List<String> out = new ArrayList<>();
            for (int e = at; e + 4 <= rom.length && out.size() < 256 - firstSection && pointer(rom, e); e += 4) {
                out.add(text(rom, offset(rom, e), 24));
            }
            notes.add("places found by their names");
            return out.toArray(new String[0]);
        }
        return null;
    }

    /** Emerald's engine: gRegionMapEntries (8 bytes: x, y, width, height, name pointer) names the sections from 0. */
    private void readHoenn(byte[] rom) {
        firstSection = 0;
        int entries = anchored("mapEntries", 8);
        if (entries < 0) {
            readRuby(rom);
            return;
        }
        List<String> out = new ArrayList<>();
        for (int e = entries; e + 8 <= rom.length && out.size() < 256 && pointer(rom, e + 4); e += 8) {
            out.add(text(rom, offset(rom, e + 4), 24));
        }
        if (out.size() < 8) return;
        places = out.toArray(new String[0]);
        hoennMap = HoennMap.from(rom, anchored("mapPalette", 64), anchored("mapTiles", 4), anchored("mapTilemap", 4),
                entries, places.length, anchored("heroPalette", 32), anchored("heroTiles", 128),
                anchored("heroinePalette", 32), anchored("heroineTiles", 128));
        if (hoennMap == null) hoennMap = HoennMap.find(rom, entries, places.length);
    }

    /** Ruby and Sapphire: the section names found by the first, and the map near them. */
    private void readRuby(byte[] rom) {
        firstSection = 0;
        byte[] first = encode("LITTLEROOT TOWN");
        for (int at = 0; at + first.length < rom.length && places == null; ++at) {
            if (!matches(rom, at, first)) continue;
            long target = ROM + at;
            for (int t = 0; t + 8 <= rom.length; t += 4) {
                if (u32(rom, t + 4) != target) continue;
                List<String> out = new ArrayList<>();
                for (int e = t; e + 8 <= rom.length && out.size() < 256 && pointer(rom, e + 4); e += 8) {
                    out.add(text(rom, offset(rom, e + 4), 20));
                }
                if (out.size() < 16) continue;
                places = out.toArray(new String[0]);
                hoennMap = HoennMap.find(rom, t, places.length);
                break;
            }
        }
    }

    // --- tables found by their shape: the dex orders, experience, badges and bosses ---

    private void readTables(byte[] rom) {
        national = findNational(rom, speciesCount);
        String first = places == null || places.length == 0 ? null : places[0];
        if (engine == Engine.FIRERED_LEAFGREEN && "PALLET TOWN".equalsIgnoreCase(first)) {
            regional = new int[151];
            for (int i = 0; i < 151; ++i) regional[i] = i + 1;
        } else if (engine != Engine.FIRERED_LEAFGREEN) {
            // Games built on these may keep the order but not the region; a wrong order is worse than none.
            regional = "LITTLEROOT TOWN".equalsIgnoreCase(first) ? findHoennOrder(rom) : null;
        }
        experience = findExperience(rom);
        if (engine != Engine.RUBY_SAPPHIRE) badges = findBadges(rom, engine == Engine.FIRERED_LEAFGREEN);
        readBosses(rom);
        notes.add("national dex " + (national != null) + ", regional dex " + (regional != null) + ", experience "
                + (experience != null) + ", badges " + (badges != null) + ", bosses " + (road == null ? "none" : road));
    }

    /**
     * The national number of each species (sSpeciesToNationalPokedexNum, from species 1): it runs 1, 2, ...
     * 251 before the third generation's own order begins. Index 0 unused; null when not found.
     */
    private static int[] findNational(byte[] rom, int count) {
        if (count < NATIONAL_FIRST + 2) return null;
        for (int at = 0; at + 2 * (count - 1) <= rom.length; at += 2) {
            if (u16(rom, at) != 1 || u16(rom, at + 2) != 2 || !runs(rom, at, 1, NATIONAL_FIRST)) continue;
            int[] out = new int[count];
            for (int kind = 1; kind < count; ++kind) out[kind] = u16(rom, at + 2 * (kind - 1));
            return out;
        }
        return null;
    }

    private static final int HOENN = 202;

    /** gHoennToNationalOrder: the regional dex as national numbers, beginning 252 to 289; null if not found. */
    private static int[] findHoennOrder(byte[] rom) {
        for (int at = 0; at + 2 * HOENN <= rom.length; at += 2) {
            if (u16(rom, at) != 252 || u16(rom, at + 2) != 253 || !runs(rom, at, 252, 38)) continue;
            int[] out = new int[HOENN];
            java.util.BitSet found = new java.util.BitSet();
            for (int i = 0; i < HOENN; ++i) found.set(out[i] = u16(rom, at + 2 * i));
            if (found.cardinality() == HOENN && !found.get(0)) return out;
        }
        return null;
    }

    private static boolean runs(byte[] rom, int at, int first, int count) {
        for (int i = 0; i < count; ++i) if (u16(rom, at + 2 * i) != first + i) return false;
        return true;
    }

    /** gExperienceTables: for each growth rate, the experience at levels 0 to 100; the first is the level cubed. */
    private static long[] findExperience(byte[] rom) {
        int length = GROWTH_RATES * 101;
        for (int at = 0; at + 4 * length <= rom.length; at += 4) {
            boolean cubes = true;
            for (int level = 0; level <= 10 && cubes; ++level) cubes = u32(rom, at + 4 * level) == (long) level * level * level;
            if (!cubes) continue;
            long[] out = new long[length];
            for (int i = 0; i < length; ++i) out[i] = u32(rom, at + 4 * i);
            return out;
        }
        return null;
    }

    private static final int SHEET = 0x400, BADGE_PALETTES = 0xE0;

    /**
     * The trainer card's badges (pret's trainer_card.c): the Hoenn and then the Kanto sheet, each 1 KB of
     * tiles LZ77-compressed, side by side, and their palettes 0xE0 and 0xC0 before the first. Badge i is tiles
     * 2i and 2i + 1 over 2i + 16 and 2i + 17. Taken only when exactly one such pair has real colours and the
     * game's code points at its palettes and at the sheet used.
     */
    private static List<GameInfo.Icon> findBadges(byte[] rom, boolean kanto) {
        List<int[]> pairs = new ArrayList<>();
        for (int at = BADGE_PALETTES; at + 4 <= rom.length; at += 4) {
            if (u32(rom, at) != (SHEET << 8 | 0x10)) continue;
            int[] end = new int[1];
            if (lz77(rom, at, end) == null) continue;
            int next = end[0] + 3 & ~3;
            if (next + 4 > rom.length || u32(rom, next) != (SHEET << 8 | 0x10) || lz77(rom, next, end) == null) continue;
            if (colours(rom, at - BADGE_PALETTES, 7 * 16)) pairs.add(new int[] {at, next});
        }
        java.util.Set<Long> wanted = new java.util.HashSet<>();
        for (int[] pair : pairs) {
            wanted.add(ROM + pair[0] - BADGE_PALETTES);
            wanted.add(ROM + pair[0] - BADGE_PALETTES + 32);
            wanted.add(ROM + pair[kanto ? 1 : 0]);
        }
        java.util.Set<Long> pointed = new java.util.HashSet<>();
        for (int at = 0; at + 4 <= rom.length && !wanted.isEmpty(); at += 4) {
            long value = u32(rom, at);
            if (wanted.contains(value)) pointed.add(value);
        }
        int[] chosen = null;
        for (int[] pair : pairs) {
            int palettes = pair[0] - BADGE_PALETTES, sheet = pair[kanto ? 1 : 0];
            if (!pointed.contains(ROM + palettes) || !pointed.contains(ROM + palettes + 32) || !pointed.contains(ROM + sheet)) continue;
            if (chosen != null) return null;
            chosen = new int[] {sheet, palettes + (kanto ? 32 : 0)};
        }
        return chosen == null ? null : badges(lz77(rom, chosen[0], new int[1]), rom, chosen[1]);
    }

    private static List<GameInfo.Icon> badges(byte[] sheet, byte[] rom, int palette) {
        int[] colours = new int[16];
        for (int i = 1; i < 16; ++i) colours[i] = argb(u16(rom, palette + 2 * i));
        List<GameInfo.Icon> out = new ArrayList<>();
        for (int badge = 0; badge < 8; ++badge) {
            int[] pixels = new int[16 * 16];
            boolean drawn = false;
            for (int part = 0; part < 4; ++part) {
                int tile = 2 * badge + part % 2 + 16 * (part / 2), left = part % 2 * 8, top = part / 2 * 8;
                for (int b = 0; b < 32; ++b) {
                    int value = sheet[tile * 32 + b] & 0xFF, x = left + b % 4 * 2, y = top + b / 4;
                    pixels[y * 16 + x] = colours[value & 15];
                    pixels[y * 16 + x + 1] = colours[value >> 4];
                    drawn |= value != 0;
                }
            }
            if (!drawn) return null;
            out.add(new GameInfo.Icon(16, 16, List.of(pixels)));
        }
        return out;
    }

    // The bosses of the original games, by trainer number (pret's include/constants/opponents.h).
    static final int[] KANTO_BOSSES = {414, 415, 416, 417, 418, 420, 419, 350, 410, 411, 412, 413, 440, 439, 438};
    static final int[] HOENN_BOSSES = {265, 266, 267, 268, 269, 270, 271, 272, 261, 262, 263, 264, 335};
    private static final int TRAINER_SIZE = 40, LEARNSET_FIRST = 1 << 9 | 33;

    /**
     * The bosses' names and teams, read from the trainer table, for the games whose bosses EOS knows: the
     * original ones, told apart from games built on them by their first place. Other games get no road.
     */
    private void readBosses(byte[] rom) {
        String first = places == null || places.length == 0 ? null : places[0];
        if (engine == Engine.FIRERED_LEAFGREEN && "PALLET TOWN".equalsIgnoreCase(first)) road = "kanto";
        else if (engine == Engine.EMERALD && "LITTLEROOT TOWN".equalsIgnoreCase(first)) road = "hoenn";
        else if (engine == Engine.RUBY_SAPPHIRE && "LITTLEROOT TOWN".equalsIgnoreCase(first)) road = "ruby";
        if (road == null) return;
        int[] ids = road.equals("kanto") ? KANTO_BOSSES : HOENN_BOSSES;
        int needed = 0;
        for (int id : ids) needed = Math.max(needed, id);
        int table = findTrainers(rom, needed), learnsets = findLearnsets(rom, eggSpecies);
        if (table < 0) {
            road = null;
            return;
        }
        List<Integer> found = new ArrayList<>(), teams = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int id : ids) {
            int entry = table + TRAINER_SIZE * id, flags = rom[entry] & 0xFF, size = rom[entry + 0x20] & 0xFF;
            if (!pointer(rom, entry + 0x24) || size == 0 || size > GameInfo.PARTY_SIZE) continue;
            int party = offset(rom, entry + 0x24), stride = (flags & 1) != 0 ? 16 : 8;
            if (party < 0 || party + stride * size > rom.length) continue;
            List<Integer> team = new ArrayList<>();
            team.add(size);
            boolean ok = true;
            for (int i = 0; i < size && ok; ++i) {
                int at = party + stride * i, level = rom[at + 2] & 0xFF, kind = u16(rom, at + 4);
                ok = kind > 0 && kind < eggSpecies && level >= 1 && level <= 100;
                int[] moves = new int[4];
                if ((flags & 1) != 0) {
                    for (int m = 0; m < 4; ++m) moves[m] = u16(rom, at + ((flags & 2) != 0 ? 8 : 6) + 2 * m);
                } else {
                    moves = defaultMoves(rom, learnsets, kind, level);
                }
                team.add(kind);
                team.add(level);
                for (int move : moves) team.add(move);
            }
            if (!ok) continue;
            found.add(id);
            names.add(text(rom, entry + 4, 12));
            teams.addAll(team);
        }
        bossIds = found.stream().mapToInt(Integer::intValue).toArray();
        bossTeams = teams.stream().mapToInt(Integer::intValue).toArray();
        bossNames = names.toArray(new String[0]);
    }

    /** Level-up moves a member has when its trainer gives none: each up to its level in turn, the oldest giving way. */
    private static int[] defaultMoves(byte[] rom, int learnsets, int kind, int level) {
        int[] out = new int[4];
        if (learnsets < 0) return out;
        int list = offset(rom, learnsets + 4 * kind), known = 0;
        for (int at = list; at >= 0 && at + 2 <= rom.length; at += 2) {
            int entry = u16(rom, at);
            if (entry == 0xFFFF || entry >> 9 > level) break;
            int move = entry & 0x1FF;
            boolean has = false;
            for (int i = 0; i < known; ++i) has |= out[i] == move;
            if (has) continue;
            if (known == 4) {
                System.arraycopy(out, 1, out, 0, 3);
                out[3] = move;
            } else {
                out[known++] = move;
            }
        }
        return out;
    }

    /** gTrainers: an empty entry 0, then entries that each look like a trainer, at least to [needed]. */
    private static int findTrainers(byte[] rom, int needed) {
        for (int at = 0; at + TRAINER_SIZE * (needed + 1) <= rom.length; at += 4) {
            if (u32(rom, at) != 0 || rom[at + 0x20] != 0 || u32(rom, at + 0x24) != 0) continue;
            boolean ok = true;
            for (int i = 1; i <= needed && ok; ++i) ok = trainerLike(rom, at + TRAINER_SIZE * i);
            if (ok) return at;
        }
        return -1;
    }

    private static boolean trainerLike(byte[] rom, int entry) {
        int size = rom[entry + 0x20] & 0xFF;
        return (rom[entry] & 0xFF) <= 3 && size <= GameInfo.PARTY_SIZE && (size == 0 || pointer(rom, entry + 0x24))
                && terminated(rom, entry + 4, 12);
    }

    /** gLevelUpLearnsets: entry 0 the same as entry 1, whose list starts with Tackle at level 1. */
    private static int findLearnsets(byte[] rom, int count) {
        for (int at = 0; at + 4 * count <= rom.length; at += 4) {
            if (!pointer(rom, at) || u32(rom, at) != u32(rom, at + 4) || u16(rom, (int) (u32(rom, at) - ROM)) != LEARNSET_FIRST) continue;
            boolean ok = true;
            for (int k = 2; k < count && ok; ++k) ok = pointer(rom, at + 4 * k);
            if (ok) return at;
        }
        return -1;
    }

    // --- reading the cartridge ---

    /** The file offset a pointer at [at] leads to, or -1 when it does not point into the cartridge. */
    static int offset(byte[] rom, int at) {
        if (at < 0 || at + 4 > rom.length) return -1;
        long target = u32(rom, at) - ROM;
        return target >= 0 && target < rom.length ? (int) target : -1;
    }

    static boolean pointer(byte[] rom, int at) { return offset(rom, at) >= 0; }

    /** How many pointers into the cartridge follow one another from [at], up to [limit]. */
    private static int pointerRun(byte[] rom, int at, int limit) {
        int count = 0;
        while (count < limit && pointer(rom, at + 4 * count)) ++count;
        return count;
    }

    /** Finds a table whose entry 0 starts with [firstLetter] ("?" or "-") and is followed by real names. */
    private static int find(byte[] rom, int stride, int firstLetter) {
        for (int at = 0; at + stride * 9 < rom.length; ++at) {
            if ((rom[at] & 0xFF) != firstLetter) continue;
            if (firstLetter == 0xAC && !questionMarks(rom, at)) continue;
            if (firstLetter == 0xAE && (rom[at + 1] & 0xFF) != 0xFF) continue;
            if (names(rom, at, stride, 8)) return at;
        }
        return -1;
    }

    private static boolean questionMarks(byte[] rom, int at) {
        for (int i = 0; i < 10; ++i) if ((rom[at + i] & 0xFF) != 0xAC) return false;
        return (rom[at + 10] & 0xFF) == 0xFF;
    }

    /** Whether entries 1..[count] at [stride] are each a terminated name of at least two letters. */
    private static boolean names(byte[] rom, int at, int stride, int count) {
        for (int i = 1; i <= count; ++i) {
            if (!name(rom, at + i * stride, stride)) return false;
        }
        return true;
    }

    private static boolean name(byte[] rom, int start, int stride) {
        if (start < 0 || start + stride > rom.length) return false;
        int length = 0;
        while (length < stride && (rom[start + length] & 0xFF) != 0xFF) {
            if (CHARS[rom[start + length] & 0xFF] == 0) return false;
            ++length;
        }
        return length >= 1 && length < stride;
    }

    /** How many entries from [at] read as names, up to [limit]. */
    private static int countNames(byte[] rom, int at, int stride, int limit) {
        int count = 1;
        while (count < limit && name(rom, at + count * stride, stride)) ++count;
        return count;
    }

    private static String[] table(byte[] rom, int at, int stride, int count) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < count && at + (i + 1) * stride <= rom.length; ++i) out.add(text(rom, at + i * stride, stride - 1));
        return out.toArray(new String[0]);
    }

    static boolean matches(byte[] rom, int at, byte[] text) {
        if (at < 0 || at + text.length > rom.length) return false;
        for (int i = 0; i < text.length; ++i) if (rom[at + i] != text[i]) return false;
        return true;
    }

    static boolean terminated(byte[] rom, int at, int length) {
        for (int i = 0; i < length && at + i < rom.length; ++i) if ((rom[at + i] & 0xFF) == 0xFF) return true;
        return false;
    }

    /** Whether [count] colours at [at] are all GBA colours (the top bit clear). */
    static boolean colours(byte[] rom, int at, int count) {
        if (at < 0 || at + 2 * count > rom.length) return false;
        for (int i = 0; i < count; ++i) if ((u16(rom, at + 2 * i) & 0x8000) != 0) return false;
        return true;
    }

    static int argb(int c) {
        return 0xFF000000 | scale(c & 31) << 16 | scale(c >> 5 & 31) << 8 | scale(c >> 10 & 31);
    }

    static int scale(int five) { return five << 3 | five >> 2; }

    /** The BIOS's LZ77 format; null when the data is not that. [end] gets where it stops. */
    static byte[] lz77(byte[] rom, int at, int[] end) {
        if (at < 0 || at + 4 > rom.length) return null;
        int size = (int) (u32(rom, at) >>> 8), p = at + 4, n = 0;
        if ((rom[at] & 0xFF) != 0x10 || size == 0 || size > 0x10000) return null;
        byte[] out = new byte[size];
        while (n < size) {
            if (p >= rom.length) return null;
            int flags = rom[p++] & 0xFF;
            for (int bit = 0; bit < 8 && n < size; ++bit) {
                if ((flags & 0x80 >> bit) == 0) {
                    if (p >= rom.length) return null;
                    out[n++] = rom[p++];
                    continue;
                }
                if (p + 1 >= rom.length) return null;
                int count = ((rom[p] & 0xFF) >> 4) + 3, distance = ((rom[p] & 15) << 8 | rom[p + 1] & 0xFF) + 1;
                p += 2;
                if (distance > n) return null;
                for (int i = 0; i < count && n < size; ++i, ++n) out[n] = out[n - distance];
            }
        }
        end[0] = p;
        return out;
    }

    // --- text: the Western character set (pret's charmap.txt) ---

    static final char[] CHARS = new char[256];
    static {
        String accented = "ÀÁÂÇÈÉÊËÌ\0ÎÏÒÓÔŒÙÚÛÑßàá\0çèéêëì\0îïòóôœùúûñºª\0&+";
        for (int i = 0; i < accented.length(); ++i) CHARS[i + 1] = accented.charAt(i);
        CHARS[0x00] = ' ';
        CHARS[0x35] = '=';
        CHARS[0x36] = ';';
        CHARS[0x51] = '¿';
        CHARS[0x52] = '¡';
        CHARS[0x5A] = 'Í';
        CHARS[0x5B] = '%';
        CHARS[0x5C] = '(';
        CHARS[0x5D] = ')';
        CHARS[0x68] = 'â';
        CHARS[0x6F] = 'í';
        CHARS[0x85] = '<';
        CHARS[0x86] = '>';
        String punctuation = "0123456789!?.-·…“”‘'♂♀¥,×/";
        for (int i = 0; i < punctuation.length(); ++i) CHARS[0xA1 + i] = punctuation.charAt(i);
        for (int i = 0; i < 26; ++i) {
            CHARS[0xBB + i] = (char) ('A' + i);
            CHARS[0xD5 + i] = (char) ('a' + i);
        }
        String symbols = "▶:ÄÖÜäöü";
        for (int i = 0; i < symbols.length(); ++i) CHARS[0xEF + i] = symbols.charAt(i);
    }

    static String text(byte[] bytes, int off, int max) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < max && off >= 0 && off + i < bytes.length; ++i) {
            int value = bytes[off + i] & 0xFF;
            if (value == 0xFF) break;
            char c = CHARS[value];
            out.append(c == 0 ? '?' : c);
        }
        return out.toString().trim();
    }

    /** [plain] in the games' character set, with its 0xFF terminator. */
    static byte[] encode(String plain) {
        byte[] out = new byte[plain.length() + 1];
        for (int i = 0; i < plain.length(); ++i) {
            char c = plain.charAt(i);
            for (int v = 0; v < 256; ++v) {
                if (CHARS[v] == c && (c != ' ' || v == 0)) {
                    out[i] = (byte) v;
                    break;
                }
            }
        }
        out[plain.length()] = (byte) 0xFF;
        return out;
    }

    static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) | (long) (b[off + 1] & 0xFF) << 8 | (long) (b[off + 2] & 0xFF) << 16
                | (long) (b[off + 3] & 0xFF) << 24);
    }
}
