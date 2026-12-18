package org.delta.android;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fifth-generation DS games: Black, White, Black 2 and White 2, in every release but the Japanese one
 * (whose message files are numbered differently).
 *
 * The game keeps its whole save in main RAM, laid out as in the save file, and works on it there. So
 * the party block is found first (by the documented address of the English releases, else by its shape:
 * a count, then 220-byte records that each pass the game's checksum, followed 0x600 on by the trainer
 * block), and everything else is read at its save-file offset from it. Offsets from PKHeX's Gen 5 save
 * classes (SAV5, SaveBlockAccessor5BW/B2W2, PK5, Zukan5, PlayerBag5*; MIT); the party addresses from
 * public DeSmuME scripts (EverOddish's PokeStreamer-Tools). That the save sits in RAM in this order, and
 * how the battle engine keeps its own copy of each member, was described by SoulSync's live reader
 * (hildlabs/SoulSync); no code is taken from either. Names, types, base PP, places, party icons,
 * badges and the region map come from the player's own cartridge, and are kept in the game's data pack
 * ({@link GamePack}), built once in the background, so fan-made games built on these read as they are.
 */
final class Gen5Reader extends GameInfo {
    private static final long RAM = 0x02000000L;
    private static final int RAM_SIZE = 4 * 1024 * 1024, CHUNK = 1024 * 1024;
    private static final int STORED = 136, PARTY_MON = 220, LAST_SPECIES = 649;

    // Save-file offsets, relative to the party block at 0x18E00.
    private static final int PARTY = 0x18E00;
    private static final int TRAINER = 0x19400 - PARTY, POSITION = 0x19500 - PARTY, BAG = 0x18400 - PARTY;
    private static final int BOX_NAMES = 0x4 - PARTY, BOXES = 0x400 - PARTY, BOX_COUNT = 24, BOX_SIZE = 30;

    /** Bag pockets in the game's order: offset in the bag block, slots, and a plain name. */
    private static final int[][] POCKETS = {{0x000, 310}, {0x7D8, 48}, {0x624, 109}, {0x898, 64}, {0x4D8, 83}};
    private static final String[] POCKET_NAMES = {"Items", "Medicine", "TMs & HMs", "Berries", "Key Items"};

    /** Types by the index these games use: the unused "???" type of the earlier games is gone. */
    private static final String[] TYPES5 = {"Normal", "Fighting", "Flying", "Poison", "Ground", "Rock", "Bug",
            "Ghost", "Steel", "Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon", "Dark"};

    private static final String[] ORDER = {
            "ABCD", "ABDC", "ACBD", "ACDB", "ADBC", "ADCB", "BACD", "BADC", "BCAD", "BCDA", "BDAC", "BDCA",
            "CABD", "CADB", "CBAD", "CBDA", "CDAB", "CDBA", "DABC", "DACB", "DBAC", "DBCA", "DCAB", "DCBA"};

    /** The version of what is read into the pack; a pack of another version is built again. */
    static final String FORMAT = "gen5 v1";

    private final File rom, packFile;
    /** Black 2 or White 2, whose later save blocks moved. */
    private final boolean sequel;
    /** Black or Black 2, where a few trainers differ from White's. */
    private final boolean black;
    /** The party block's address in the English release of this game, or -1. */
    private final long knownParty;
    private final int misc, pokedex;

    private long party = -1;
    private long[] partyPids = new long[0];
    private int[] partySpecies = new int[0];
    /** Set once the game's data is in, after everything it holds: read it before those. */
    private volatile boolean loaded;
    private boolean loading;
    /** For the guide: the trainers, their teams and their names. */
    private byte[][] trainerData, trainerTeams;
    private String[] trainerNames;
    /** The map's files as the cartridge has them, kept for the pack. */
    private byte[] mapHeaders;
    private byte[][] mapGraphics, mapTable;
    private final List<String> notes = new ArrayList<>();
    private String[] species, moves, items, places;
    /** Per map: the number of its place name, from the map header table. */
    private int[] mapNames;
    private UnovaMap regionMap;
    private List<Icon> badgeArt;
    private byte[][] personal;
    private byte[] basePp;
    private byte[] iconPalettes, paletteIndex;
    private int paletteCount;
    private byte[][] icons;
    private final Map<Integer, Icon> iconCache = new HashMap<>();

    /** Where the game keeps the map the player is on now, outside the save; -1 until found. */
    private long place = -1;
    private long lastPlaceScan, lastBattleScan;
    /** The battle engine's copies of each member, from the last scan that found a battle. */
    private long[] battleCopies = new long[0];

    private Gen5Reader(File rom, File packFile, boolean sequel, boolean black, long knownParty) {
        this.rom = rom;
        this.packFile = packFile;
        this.sequel = sequel;
        this.black = black;
        this.knownParty = knownParty;
        misc = (sequel ? 0x21100 : 0x21200) - PARTY;
        pokedex = (sequel ? 0x21400 : 0x21600) - PARTY;
    }

    /**
     * By the game code at 0x0C: IRB Black, IRA White, IRE Black 2, IRD White 2. The fourth letter is the
     * language: O English, F French, D German, I Italian, S Spanish, K Korean. Japanese (J) is left out.
     */
    static GameInfo detect(byte[] header, File rom, File packFile) {
        String family = ascii(header, 0x0C, 3);
        char region = (char) header[0x0F];
        if ("OFDISK".indexOf(region) < 0) return null;
        boolean english = region == 'O';
        // The first party record in the English releases, as public RAM scripts give it; 8 before it is
        // the block. Other releases are found by searching.
        return switch (family) {
            case "IRB" -> new Gen5Reader(rom, packFile, false, true, english ? 0x022349B4L - 8 : -1);
            case "IRA" -> new Gen5Reader(rom, packFile, false, false, english ? 0x022349D4L - 8 : -1);
            case "IRE" -> new Gen5Reader(rom, packFile, true, true, english ? 0x0221E3ECL - 8 : -1);
            case "IRD" -> new Gen5Reader(rom, packFile, true, false, english ? 0x0221E42CL - 8 : -1);
            default -> null;
        };
    }

    // --- the team ---

    @Override Team team(Memory memory) {
        load();
        if (party >= 0) {
            Team team = read(memory, party);
            if (team != null) return team;
            party = -1;
        }
        if (knownParty >= 0) {
            Team team = read(memory, knownParty);
            if (team != null) {
                party = knownParty;
                return team;
            }
        }
        byte[] ram = ram(memory);
        if (ram == null) return unreadable();
        for (int i = 0; i + 8 + PARTY_MON <= RAM_SIZE; i += 4) {
            long count = u32(ram, i + 4);
            if (count < 1 || count > PARTY_SIZE || !checksumOk(ram, i + 8)) continue;
            Team team = read(memory, RAM + i);
            if (team != null) {
                party = RAM + i;
                return team;
            }
        }
        return unreadable();
    }

    /** The team in the party block at [at], or null when what is there is not the player's party. */
    private Team read(Memory memory, long at) {
        byte[] head = memory.read(at, 8);
        if (head == null || !isTrainer(memory, at)) return null;
        long size = u32(head, 4);
        if (size > PARTY_SIZE) return null;
        // An empty party has nothing to check, so only one that was seen with members before counts.
        if (size == 0) {
            if (at != party) return null;
            partyPids = new long[0];
            partySpecies = new int[0];
            return noTeam();
        }
        byte[] raw = memory.read(at + 8, (int) size * PARTY_MON);
        if (raw == null) return null;
        List<Member> members = new ArrayList<>();
        long[] pids = new long[(int) size];
        int[] kinds = new int[(int) size];
        for (int i = 0; i < size; ++i) {
            Mon mon = Mon.decode(raw, i * PARTY_MON, true);
            if (mon == null) return null;
            members.add(member(mon, -1, -1, null));
            pids[i] = mon.pid;
            kinds[i] = mon.egg() ? 0 : mon.species();
        }
        partyPids = pids;
        partySpecies = kinds;
        return new Team(members, null);
    }

    /**
     * Whether the trainer block follows the party block at [at] as in the save: a name, a game version
     * of 20 to 23 (White, Black, White 2, Black 2) and a sane play time. An opponent's party in memory
     * looks like the player's; only this tells them apart.
     */
    private static boolean isTrainer(Memory memory, long at) {
        byte[] data = memory.read(at + TRAINER, 0x28);
        if (data == null) return false;
        int version = data[0x1F] & 0xFF;
        if (version < 20 || version > 23 || (data[0x26] & 0xFF) >= 60 || (data[0x27] & 0xFF) >= 60) return false;
        int first = u16(data, 4);
        if (first == 0 || first == 0xFFFF) return false;
        for (int i = 0; i < 8; ++i) if (u16(data, 4 + 2 * i) == 0xFFFF) return true;
        return false;
    }

    /** A decrypted record that passed the game's checksum. */
    private record Mon(long pid, byte[] body, byte[] stats, int a, int b, int c) {
        /** The record at [off], or null; [party] when it has the 84 bytes of battle stats too. */
        static Mon decode(byte[] raw, int off, boolean party) {
            long pid = u32(raw, off);
            int flags = u16(raw, off + 4), stored = u16(raw, off + 6);
            // The game decrypts a record while it works on it and sets these flags; then it is plain.
            byte[] body = (flags & 2) != 0 ? slice(raw, off + 8, 0x80) : crypt(raw, off + 8, 0x80, stored);
            int sum = 0;
            for (int i = 0; i < 0x80; i += 2) sum += u16(body, i);
            if ((sum & 0xFFFF) != stored) return null;
            byte[] stats = !party ? null
                    : (flags & 1) != 0 ? slice(raw, off + STORED, 0x54) : crypt(raw, off + STORED, 0x54, pid);
            String order = ORDER[(int) (((pid & 0x3E000) >> 13) % 24)];
            Mon mon = new Mon(pid, body, stats, order.indexOf('A') * 32, order.indexOf('B') * 32,
                    order.indexOf('C') * 32);
            int kind = mon.species();
            if (kind == 0 || kind > LAST_SPECIES) return null;
            if (party) {
                int level = stats[4] & 0xFF, hp = u16(stats, 6), maxHp = u16(stats, 8);
                if (level < 1 || level > 100 || maxHp == 0 || hp > maxHp) return null;
            }
            return mon;
        }

        int species() { return u16(body, a); }

        long ivs() { return u32(body, b + 0x10); }

        boolean egg() { return (ivs() & 0x40000000L) != 0; }

        int maxHp() { return u16(stats, 8); }
    }

    /** Whether the record at [off] passes the checksum: a cheap first test while searching memory. */
    private static boolean checksumOk(byte[] raw, int off) {
        if (u32(raw, off) == 0 && u16(raw, off + 6) == 0) return false;
        int flags = u16(raw, off + 4), stored = u16(raw, off + 6);
        if ((flags & ~3) != 0) return false;
        byte[] body = (flags & 2) != 0 ? slice(raw, off + 8, 0x80) : crypt(raw, off + 8, 0x80, stored);
        int sum = 0;
        for (int i = 0; i < 0x80; i += 2) sum += u16(body, i);
        return (sum & 0xFFFF) == stored;
    }

    /**
     * A member from a decoded record. HP, max HP and status come from the record's battle stats unless
     * given ([hp] >= 0, as the battle engine has them); a boxed record has none, so its level comes from
     * its experience and its HP is its full HP, as the PC heals.
     */
    private Member member(Mon mon, int hp, int status, String nicknameOverride) {
        byte[] body = mon.body;
        int kind = mon.species();
        boolean egg = mon.egg();
        int form = (body[mon.b + 0x18] & 0xFF) >> 3;
        byte[] base = personal(kind, form);
        int level, maxHp;
        long statusBits;
        if (mon.stats != null) {
            level = mon.stats[4] & 0xFF;
            maxHp = mon.maxHp();
            if (hp < 0) hp = u16(mon.stats, 6);
            statusBits = status >= 0 ? status : u32(mon.stats, 0);
        } else {
            level = base == null ? 1 : levelFor(base[0x15] & 0xFF, u32(body, mon.a + 8));
            if (kind == 292) maxHp = 1;
            else {
                int baseHp = base == null ? 0 : base[0] & 0xFF;
                int iv = (int) (mon.ivs() & 31), ev = body[mon.a + 0x10] & 0xFF;
                maxHp = (2 * baseHp + iv + ev / 4) * level / 100 + level + 10;
            }
            hp = maxHp;
            statusBits = 0;
        }
        List<Move> known = new ArrayList<>();
        if (!egg) {
            for (int m = 0; m < 4; ++m) {
                int move = u16(body, mon.b + m * 2);
                if (move == 0) continue;
                int pp = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
                known.add(new Move(name(moves, move, "Move " + move), body[mon.b + 8 + m] & 0xFF,
                        maxPp(pp, body[mon.b + 12 + m] & 3)));
            }
        }
        String kindName = egg ? "Egg" : name(species, kind, "No. " + kind);
        String nickname = nicknameOverride != null ? nicknameOverride : egg ? kindName : text(body, mon.c, 11);
        int sex = body[mon.b + 0x18] & 0xFF;
        String gender = egg || (sex & 4) != 0 ? null : (sex & 2) != 0 ? "♀" : "♂";
        List<String> types = egg || base == null ? List.of() : types(TYPES5, base[6] & 0xFF, base[7] & 0xFF);
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, maxHp, egg,
                status(statusBits), known, gender, types, egg ? null : icon(kind, (sex & 2) != 0));
    }

    /** Base data for a species in a form: other forms are kept after the last species, from a given index. */
    private byte[] personal(int kind, int form) {
        if (personal == null || kind >= personal.length || personal[kind].length < 0x22) return null;
        byte[] base = personal[kind];
        if (form > 0 && base.length > 0x20) {
            int first = u16(base, 0x1C), count = base[0x20] & 0xFF;
            int at = first + form - 1;
            if (first > LAST_SPECIES && form < count && at < personal.length && personal[at].length >= 0x22) return personal[at];
        }
        return base;
    }

    /** The level a record of [growth] rate has at [exp] experience. */
    static int levelFor(int growth, long exp) {
        int level = 1;
        while (level < 100 && experience(growth, level + 1) <= exp) ++level;
        return level;
    }

    /** Experience needed for level [n] in each of the six growth rates. */
    private static long experience(int growth, int n) {
        long cube = (long) n * n * n;
        return switch (growth) {
            case 1 -> n < 50 ? cube * (100 - n) / 50 : n < 68 ? cube * (150 - n) / 100
                    : n < 98 ? cube * ((1911 - 10 * n) / 3) / 500 : cube * (160 - n) / 100;
            case 2 -> n < 15 ? cube * ((n + 1) / 3 + 24) / 50 : n < 36 ? cube * (n + 14) / 50
                    : cube * (n / 2 + 32) / 50;
            case 3 -> 6 * cube / 5 - 15L * n * n + 100L * n - 140;
            case 4 -> 4 * cube / 5;
            case 5 -> 5 * cube / 4;
            default -> cube;
        };
    }

    // --- the player ---

    /**
     * The trainer block (name +0x04, play time +0x24), the misc block (money +0, badges +4), and the map:
     * the game's live position record when found, else the position block's map (+0x04), which changes
     * as the player goes through doors.
     */
    @Override Trainer trainer(Memory memory) {
        if (party < 0) return null;
        byte[] data = memory.read(party + TRAINER, 0x28);
        byte[] money = memory.read(party + misc, 8);
        if (data == null) return null;
        String name = text(data, 4, 8);
        int hours = u16(data, 0x24), minutes = data[0x26] & 0xFF;
        long cash = money == null ? -1 : u32(money, 0);
        int badges = money == null ? -1 : Integer.bitCount(money[4] & 0xFF);
        if (cash > 9999999) cash = -1;
        int map = map(memory, data);
        Trainer found = new Trainer(name.isEmpty() ? null : name, map < 0 ? null : name(places, mapNames[map], null), cash, badges, 8,
                minutes < 60 ? time(hours, minutes) : null);
        if (badgeArt != null) found = found.withBadges(badgeArt);
        return regionMap == null ? found : found.with(regionMap.draw(map));
    }

    /** The number of the map the player is on, or -1. */
    private int map(Memory memory, byte[] trainer) {
        if (mapNames == null || places == null) return -1;
        long map = -1;
        if (place >= 0 && !isPlace(memory.read(place, 0x40), 0, trainer)) place = -1;
        if (place < 0 && System.nanoTime() - lastPlaceScan > 10_000_000_000L) {
            lastPlaceScan = System.nanoTime();
            byte[] ram = ram(memory);
            long id = u32(trainer, 0x14);
            for (int i = 0; ram != null && i + 0x40 <= RAM_SIZE; i += 4) {
                if (u32(ram, i + 0x30) == id && isPlace(ram, i, trainer)) {
                    place = RAM + i;
                    break;
                }
            }
        }
        if (place >= 0) {
            byte[] at = memory.read(place, 4);
            if (at != null) map = u32(at, 0);
        }
        if (map < 0) {
            byte[] position = memory.read(party + POSITION, 8);
            if (position != null) map = u16(position, 4);
        }
        return map < 0 || map >= mapNames.length ? -1 : (int) map;
    }

    /**
     * The game's live record of where the player is: the map, coordinates each in the middle of a tile
     * (a fraction of 0x8000), and a copy of the trainer block 0x1C on, whose name and ID must match.
     */
    private boolean isPlace(byte[] data, int at, byte[] trainer) {
        if (data == null || at + 0x40 > data.length) return false;
        long map = u32(data, at);
        if (map == 0 || map >= mapNames.length || u16(data, at + 4) != 0x8000 || u16(data, at + 12) != 0x8000) return false;
        for (int i = 4; i < 0x18; ++i) if (data[at + 0x1C + i] != trainer[i]) return false;
        return true;
    }

    // --- the bag, the dex and the boxes, at their save offsets ---

    /** Five pockets of item number and count, each 4 bytes; any slot out of range means it is not a bag. */
    @Override List<Pocket> bag(Memory memory) {
        if (party < 0 || items == null) return null;
        byte[] data = memory.read(party + BAG, 0x9C0);
        if (data == null) return null;
        List<Pocket> out = new ArrayList<>();
        for (int p = 0; p < POCKETS.length; ++p) {
            List<Item> list = new ArrayList<>();
            for (int s = 0; s < POCKETS[p][1]; ++s) {
                int at = POCKETS[p][0] + 4 * s, item = u16(data, at), count = u16(data, at + 2);
                if (item == 0) continue;
                if (item >= items.length || count == 0 || count > 999) return null;
                list.add(new Item(name(items, item, "Item " + item), p == 4 ? 1 : count));
            }
            out.add(new Pocket(POCKET_NAMES[p], list));
        }
        return out;
    }

    /**
     * Caught flags at +0x08, then four regions of seen flags (by gender and shininess), 0x54 bytes each,
     * bit n - 1 for species n. Checked: nothing past the last species, caught only what was seen, and
     * every hatched party member caught.
     */
    @Override Dex dex(Memory memory) {
        if (party < 0) return null;
        byte[] data = memory.read(party + pokedex, 8 + 5 * 0x54);
        if (data == null) return null;
        BitSet seen = new BitSet(), caught = new BitSet();
        for (int region = 0; region < 5; ++region) {
            for (int bit = 0; bit < 0x54 * 8; ++bit) {
                if ((data[8 + region * 0x54 + bit / 8] >> (bit % 8) & 1) == 0) continue;
                if (bit >= LAST_SPECIES) return null;
                (region == 0 ? caught : seen).set(bit + 1);
            }
        }
        BitSet stray = (BitSet) caught.clone();
        stray.andNot(seen);
        if (!stray.isEmpty()) return null;
        byte[] raw = memory.read(party + 8, partyPids.length * PARTY_MON);
        for (int i = 0; raw != null && i < partyPids.length; ++i) {
            Mon mon = Mon.decode(raw, i * PARTY_MON, true);
            if (mon != null && !mon.egg() && !caught.get(mon.species())) return null;
        }
        int[] regional = null;
        if (!sequel) {
            // The first games' regional dex is national 494 to 649, in order.
            regional = new int[LAST_SPECIES - 494 + 1];
            for (int i = 0; i < regional.length; ++i) regional[i] = 494 + i;
        }
        return new Dex(LAST_SPECIES, seen, caught, species, regional);
    }

    /** 24 boxes of 30 records at 0x400, 0x1000 apart; names of 20 bytes at 0x04, 0x28 apart. */
    @Override List<Box> boxes(Memory memory) {
        if (party < 0) return null;
        byte[] names = memory.read(party + BOX_NAMES, 0x28 * BOX_COUNT);
        if (names == null) return null;
        List<Box> out = new ArrayList<>();
        int bad = 0;
        for (int box = 0; box < BOX_COUNT; ++box) {
            byte[] raw = memory.read(party + BOXES + 0x1000L * box, STORED * BOX_SIZE);
            if (raw == null) return null;
            List<Member> members = new ArrayList<>();
            for (int slot = 0; slot < BOX_SIZE; ++slot) {
                int off = slot * STORED;
                // An empty slot is all zeros, or zeros encrypted like any record: no number and no checksum.
                if (u32(raw, off) == 0 && u16(raw, off + 6) == 0) continue;
                Mon mon = Mon.decode(raw, off, false);
                if (mon == null) {
                    if (!checksumOk(raw, off) && ++bad > 3) return null;
                    continue;
                }
                members.add(member(mon, -1, -1, null));
            }
            String name = text(names, 0x28 * box, 10);
            out.add(new Box(name.isEmpty() ? "Box " + (box + 1) : name, members));
        }
        return out;
    }

    // --- the battle ---

    /**
     * The battle engine keeps its own copy of each member in the battle: a pointer to the record it was
     * made from, then the species (+0x0C), most HP (+0x0E), HP (+0x10), level (+0x18), and one word per
     * condition (+0x20 paralysis, +0x24 sleep, +0x28 freeze, +0x2C burn, +0x30 poison). Those whose
     * record is not one of the player's are the foes. A trainer's members have all six IVs equal; a
     * battle without such a member is wild. The copies are found by searching memory, at most every few
     * seconds, then followed until they stop matching their records.
     */
    @Override Battle battle(Memory memory) {
        if (party < 0) return null;
        List<long[]> found = new ArrayList<>();
        Map<Long, Mon> sources = new HashMap<>();
        for (long copy : battleCopies) {
            byte[] data = memory.read(copy, 0x34);
            if (data == null) continue;
            long source = u32(data, 0);
            if (!pointer(source)) continue;
            byte[] raw = memory.read(source, PARTY_MON);
            Mon mon = raw == null ? null : Mon.decode(raw, 0, true);
            if (mon != null && matches(data, 0, mon)) {
                sources.put(source, mon);
                found.add(new long[]{copy, source});
            }
        }
        Battle battle = battle(found, sources, memory);
        if (battle != null) return battle;
        battleCopies = new long[0];
        if (System.nanoTime() - lastBattleScan < 3_000_000_000L) return null;
        lastBattleScan = System.nanoTime();
        byte[] ram = ram(memory);
        if (ram == null) return null;
        found.clear();
        sources.clear();
        Set<Long> rejected = new HashSet<>();
        for (int i = 0; i + 0x34 <= RAM_SIZE; i += 4) {
            long source = u32(ram, i);
            if (!pointer(source) || rejected.contains(source)) continue;
            int kind = u16(ram, i + 0x0C), most = u16(ram, i + 0x0E), level = ram[i + 0x18] & 0xFF;
            if (kind == 0 || kind > LAST_SPECIES || most == 0 || u16(ram, i + 0x10) > most || level < 1 || level > 100) continue;
            Mon mon = sources.get(source);
            if (mon == null) {
                mon = Mon.decode(ram, (int) (source - RAM), true);
                if (mon == null) {
                    rejected.add(source);
                    continue;
                }
                sources.put(source, mon);
            }
            if (matches(ram, i, mon)) found.add(new long[]{RAM + i, source});
        }
        battle = battle(found, sources, memory);
        if (battle != null) {
            battleCopies = new long[found.size()];
            for (int i = 0; i < found.size(); ++i) battleCopies[i] = found.get(i)[0];
        }
        return battle;
    }

    private static boolean pointer(long at) {
        return at >= RAM && at + PARTY_MON <= RAM + RAM_SIZE && (at & 3) == 0;
    }

    private static boolean matches(byte[] copy, int at, Mon mon) {
        int most = u16(copy, at + 0x0E);
        return u16(copy, at + 0x0C) == mon.species() && most == mon.maxHp() && most != 0
                && u16(copy, at + 0x10) <= most;
    }

    /** The battle the copies describe, or null: the player must have members in it, and a foe still standing. */
    private Battle battle(List<long[]> copies, Map<Long, Mon> sources, Memory memory) {
        Set<Long> mine = new HashSet<>();
        for (long pid : partyPids) mine.add(pid);
        long partyEnd = party + 8 + (long) PARTY_SIZE * PARTY_MON;
        boolean player = false;
        // Per foe record, in the order the game keeps them: its lowest HP over its copies and a condition.
        java.util.TreeMap<Long, int[]> foes = new java.util.TreeMap<>();
        for (long[] pair : copies) {
            Mon mon = sources.get(pair[1]);
            if (mon == null) continue;
            if (mine.contains(mon.pid)) {
                player = true;
                continue;
            }
            if (pair[1] >= party && pair[1] < partyEnd) continue;
            byte[] copy = memory.read(pair[0], 0x34);
            if (copy == null) continue;
            int hp = u16(copy, 0x10), status = condition(copy);
            int[] seen = foes.get(pair[1]);
            if (seen == null) foes.put(pair[1], new int[]{hp, status});
            else {
                seen[0] = Math.min(seen[0], hp);
                if (seen[1] == 0) seen[1] = status;
            }
        }
        if (!player || foes.isEmpty()) return null;
        List<Member> out = new ArrayList<>();
        boolean standing = false, wild = true;
        Set<Long> pids = new HashSet<>();
        for (Map.Entry<Long, int[]> foe : foes.entrySet()) {
            Mon mon = sources.get(foe.getKey());
            if (!pids.add(mon.pid)) continue;
            long ivs = mon.ivs() & 0x3FFFFFFFL, first = ivs & 31;
            boolean trainers = true;
            for (int i = 1; i < 6; ++i) if ((ivs >> (5 * i) & 31) != first) trainers = false;
            if (trainers) wild = false;
            if (foe.getValue()[0] > 0) standing = true;
            out.add(member(mon, foe.getValue()[0], foe.getValue()[1], null));
        }
        return standing ? new Battle(wild, out) : null;
    }

    /** A battle copy's condition, as the status bits a record keeps it in. */
    private static int condition(byte[] copy) {
        if (u32(copy, 0x20) != 0) return 0x40;
        if (u32(copy, 0x24) != 0) return 0x01;
        if (u32(copy, 0x30) != 0) return 0x08;
        if (u32(copy, 0x2C) != 0) return 0x10;
        if (u32(copy, 0x28) != 0) return 0x20;
        return 0;
    }

    // --- the road ahead: gym leaders, the Elite Four and the last battles, from the ROM's trainer data ---

    /** One boss: a plain title, the trainer numbers (several when the game picks one), and its town's name in English. */
    private record Plan(String title, int[] ids, String town) {}

    /**
     * Trainer numbers as the Universal Randomizer's trainer tags give them. In the first games the first
     * leader is whichever of three brothers is strong against the starter, and the eighth differs by
     * version; the sequels' leaders all have one number each.
     */
    private List<Plan> plans() {
        List<Plan> out = new ArrayList<>();
        String league = "League";
        if (!sequel) {
            out.add(new Plan("Gym 1", new int[]{0x0C, 0x0B, 0x0D}, "Striaton City"));
            out.add(new Plan("Gym 2", new int[]{0x15}, "Nacrene City"));
            out.add(new Plan("Gym 3", new int[]{0x16}, "Castelia City"));
            out.add(new Plan("Gym 4", new int[]{0x17}, "Nimbasa City"));
            out.add(new Plan("Gym 5", new int[]{0x18}, "Driftveil City"));
            out.add(new Plan("Gym 6", new int[]{0x19}, "Mistralton City"));
            out.add(new Plan("Gym 7", new int[]{0x83}, "Icirrus City"));
            out.add(new Plan("Gym 8", new int[]{black ? 0x84 : 0x85}, "Opelucid City"));
            for (int id : new int[]{0xE4, 0xE6, 0xE7, 0xE5}) out.add(new Plan("Elite Four", new int[]{id}, league));
            out.add(new Plan("Final battle", new int[]{black ? 0x24B : 0x24A}, null));
            out.add(new Plan("Final battle", new int[]{0xE8}, null));
            out.add(new Plan("Champion", new int[]{0x197}, league));
        } else {
            String[] towns = {"Aspertia City", "Virbank City", "Castelia City", "Nimbasa City", "Driftveil City",
                    "Mistralton City", "Opelucid City", "Humilau City"};
            int[] leaders = {0x9C, 0x9D, 0x9A, 0x99, 0x9E, 0x9B, 0x9F, 0xA0};
            for (int g = 0; g < 8; ++g) out.add(new Plan("Gym " + (g + 1), new int[]{leaders[g]}, towns[g]));
            for (int id : new int[]{0x26, 0x28, 0x29, 0x27}) out.add(new Plan("Elite Four", new int[]{id}, league));
            out.add(new Plan("Champion", new int[]{0x155}, league));
        }
        return out;
    }

    private boolean guideLoaded;
    /** Per trainer number: its name and team as the ROM sets them, for the bosses only. */
    private final Map<Integer, Boss> bossTeams = new HashMap<>();

    /**
     * Trainer files (a/0/9/2 and a/0/9/3, or a/0/9/1 and a/0/9/2 in the sequels): 20 bytes a trainer,
     * byte 0 its team format (bit 0 moves, bit 1 held items), byte 1 its class, byte 3 how many; then per
     * member 8 bytes (strength, gender and ability, level, species, form), the item if any, the moves if
     * any. Names from the trainer name messages (190, or 382 in the sequels), by trainer number. Checked:
     * every boss has 1 to 6 members of real species and levels, each gym's strongest member is stronger
     * than the last gym's, and the Elite Four are equally strong. (Their classes don't help: nearly every
     * leader has one of their own.)
     */
    private synchronized void loadGuide() {
        if (guideLoaded || !load()) return;
        guideLoaded = true;
        if (species == null) return;
        try {
            byte[][] data = trainerData, teams = trainerTeams;
            String[] names = trainerNames;
            if (data == null || teams == null || data.length != teams.length || data.length < 0x250) return;
            Map<Integer, Boss> found = new HashMap<>();
            for (Plan plan : plans()) {
                for (int id : plan.ids) {
                    Boss boss = trainer(data[id], teams[id], name(names, id, null));
                    if (boss == null) return;
                    found.put(id, boss);
                }
            }
            int last = 0, elite = 0;
            for (Plan plan : plans()) {
                int top = 0;
                for (Member member : found.get(plan.ids[0]).team()) top = Math.max(top, member.level());
                if (plan.title.startsWith("Gym")) {
                    if (top <= last) return;
                    last = top;
                } else if (plan.title.equals("Elite Four")) {
                    if (top <= last || elite != 0 && top != elite) return;
                    elite = top;
                }
            }
            bossTeams.putAll(found);
        } catch (RuntimeException error) {
            Logs.w("Could not read the game's trainers", error);
        }
    }

    private Boss trainer(byte[] data, byte[] team, String name) {
        if (data.length < 20) return null;
        int format = data[0] & 0xFF, count = data[3] & 0xFF;
        int size = 8 + ((format & 2) != 0 ? 2 : 0) + ((format & 1) != 0 ? 8 : 0);
        if (count < 1 || count > PARTY_SIZE || team.length < count * size) return null;
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            int at = i * size, level = u16(team, at + 2), kind = u16(team, at + 4), form = u16(team, at + 6);
            if (kind < 1 || kind > LAST_SPECIES || level < 1 || level > 100) return null;
            List<Move> known = new ArrayList<>();
            if ((format & 1) != 0) {
                int moveAt = at + 8 + ((format & 2) != 0 ? 2 : 0);
                for (int m = 0; m < 4; ++m) {
                    int move = u16(team, moveAt + 2 * m);
                    if (move == 0) continue;
                    if (moves != null && move >= moves.length) return null;
                    int pp = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
                    known.add(new Move(name(moves, move, "Move " + move), pp, pp));
                }
            }
            byte[] base = personal(kind, form);
            String kindName = name(species, kind, "No. " + kind);
            members.add(new Member(kindName, kindName, level, 0, 0, false, null, known, null,
                    base == null ? List.of() : types(TYPES5, base[6] & 0xFF, base[7] & 0xFF), icon(kind)));
        }
        return new Boss(null, name, null, members, false);
    }

    /**
     * Gyms are beaten by their badge bits (the misc block's byte 4). The game's per-trainer flags are not
     * known here, so the Elite Four and the last battles count as beaten once the national dex is unlocked
     * (bit 0 of the dex block's word 4), which these games give only after them; the first games' champion
     * rematch after that is never marked.
     */
    @Override Guide guide(Memory memory) {
        if (party < 0) return null;
        loadGuide();
        if (bossTeams.isEmpty()) return null;
        byte[] money = memory.read(party + misc, 8);
        byte[] dexHead = memory.read(party + pokedex, 8);
        if (money == null || dexHead == null) return null;
        int badges = money[4] & 0xFF;
        boolean national = (dexHead[4] & 1) != 0;
        String[] towns = places;
        List<Boss> out = new ArrayList<>();
        int next = -1, gym = 0;
        for (Plan plan : plans()) {
            Boss boss;
            if (plan.ids.length > 1) {
                int pick = starterLeader();
                boss = pick >= 0 ? bossTeams.get(plan.ids[pick]) : null;
                if (boss == null) {
                    StringBuilder names = new StringBuilder();
                    for (int id : plan.ids) {
                        String n = bossTeams.get(id).name();
                        if (n == null) continue;
                        if (names.length() > 0) names.append(" / ");
                        names.append(n);
                    }
                    boss = new Boss(null, names.length() == 0 ? null : names.toString(), null, List.of(), false);
                }
            } else boss = bossTeams.get(plan.ids[0]);
            boolean beaten = plan.title.startsWith("Gym") ? (badges >> gym++ & 1) != 0
                    : national && !(plan.title.equals("Champion") && !sequel);
            String place = null;
            if (plan.town != null && towns != null) {
                for (String t : towns) {
                    if (t != null && (plan.town.equals("League") ? t.contains("League") : t.equals(plan.town))) {
                        place = t;
                        break;
                    }
                }
            }
            if (!beaten && next < 0) next = out.size();
            out.add(new Boss(plan.title, boss.name(), place, boss.team(), beaten));
        }
        return new Guide(out, next);
    }

    /**
     * Which of the first gym's three leaders the player meets, by the starter's line in the party: the
     * grass starter meets the fire leader (index 1), the fire starter the water one (2), the water
     * starter the grass one (0). -1 when no starter is in the party.
     */
    private int starterLeader() {
        for (int kind : partySpecies) {
            if (kind >= 495 && kind <= 497) return 1;
            if (kind >= 498 && kind <= 500) return 2;
            if (kind >= 501 && kind <= 503) return 0;
        }
        return -1;
    }

    @Override Icon speciesIcon(int national) {
        load();
        return icon(national);
    }

    /** All of main RAM, or null. */
    private static byte[] ram(Memory memory) {
        byte[] all = new byte[RAM_SIZE];
        for (int at = 0; at < RAM_SIZE; at += CHUNK) {
            byte[] part = memory.read(RAM + at, CHUNK);
            if (part == null || part.length < CHUNK) return null;
            System.arraycopy(part, 0, all, at, CHUNK);
        }
        return all;
    }

    /** The games' own stream: each 16-bit word XORed with the high half of a linear generator. */
    private static byte[] crypt(byte[] data, int off, int length, long seed) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i += 2) {
            seed = (seed * 0x41C64E6DL + 0x6073) & 0xFFFFFFFFL;
            int word = u16(data, off + i) ^ (int) (seed >>> 16);
            out[i] = (byte) word;
            out[i + 1] = (byte) (word >>> 8);
        }
        return out;
    }

    private static byte[] slice(byte[] data, int off, int length) {
        return java.util.Arrays.copyOfRange(data, off, off + length);
    }

    // --- the player's cartridge ---

    /**
     * Message archive a/0/0/2: species names in file 70 (90 in the sequels), moves 203 (403), items 54
     * (64), places 89 (109), as the Universal Randomizer's offsets table gives them for every release
     * but the Japanese. Base data a/0/1/6, moves a/0/2/1, map headers a/0/1/2, party icons a/0/0/7.
     */
    /**
     * Whether the game's data is in. Reads come from the emulator's side, so the first call starts getting it on a
     * thread of its own (from the pack, or building that); until then the screens show what they show for an
     * unreadable game.
     */
    private boolean load() {
        if (loaded) return true;
        synchronized (this) {
            if (loading) return loaded;
            loading = true;
        }
        Thread thread = new Thread(() -> {
            GamePack pack = null;
            try {
                pack = prepare();
            } catch (RuntimeException | OutOfMemoryError error) {
                Logs.w("Could not prepare the game's data", error);
            }
            synchronized (Gen5Reader.this) {
                if (pack != null) restore(pack);
                loaded = true;
            }
        }, "game-data");
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.setDaemon(true);
        thread.start();
        return false;
    }

    /** The game's data pack: the one kept, else built from the cartridge now. Not on the emulator's side. */
    GamePack prepare() {
        return GamePacks.get(packFile, FORMAT, () -> {
            Gen5Reader builder = new Gen5Reader(rom, packFile, sequel, black, knownParty);
            return builder.readCartridge() ? builder.pack() : null;
        });
    }

    /**
     * Message archive a/0/0/2: species names in file 70 (90 in the sequels), moves 203 (403), items 54
     * (64), places 89 (109), trainer names 190 (382), as the Universal Randomizer's offsets table gives
     * them for every release but the Japanese. Base data a/0/1/6, moves a/0/2/1, map headers a/0/1/2,
     * party icons a/0/0/7, trainers a/0/9/2 and a/0/9/3 (a/0/9/1 and a/0/9/2 in the sequels). False
     * when not even the species names are there.
     */
    private boolean readCartridge() throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            Cartridge cart = new Cartridge(file);
            byte[][] text = cart.narc("a/0/0/2");
            if (text == null) return false;
            species = messages(text, sequel ? 90 : 70, LAST_SPECIES + 1);
            if (species == null) return false;
            moves = messages(text, sequel ? 403 : 203, 559);
            items = messages(text, sequel ? 64 : 54, 600);
            places = messages(text, sequel ? 109 : 89, 100);
            trainerNames = messages(text, sequel ? 382 : 190, 300);
            byte[][] base = cart.narc("a/0/1/6");
            // A fan-made game may change any species' numbers, so only the records' shape is checked: one for each
            // species, long enough, with real types.
            if (base != null && base.length > LAST_SPECIES && base[1].length >= 0x22 && (base[1][6] & 0xFF) < TYPES5.length
                    && (base[1][7] & 0xFF) < TYPES5.length) {
                personal = base;
            }
            basePp = basePp(cart.narc("a/0/2/1"));
            byte[][] headers = cart.narc("a/0/1/2");
            if (headers != null && headers.length > 0 && places != null) {
                mapHeaders = headers[0];
                mapGraphics = cart.narc(sequel ? "a/0/8/4" : "a/0/8/5");
                mapTable = cart.narc(sequel ? "a/0/8/5" : "a/0/8/6");
            }
            badgeArt = sequel ? badges(cart.narc("a/0/3/9"), 68, 52, 31, 4) : badges(cart.narc("a/0/4/0"), 53, 45, 27, 2);
            loadIcons(cart);
            trainerData = cart.narc(sequel ? "a/0/9/1" : "a/0/9/2");
            trainerTeams = cart.narc(sequel ? "a/0/9/2" : "a/0/9/3");
        }
        return true;
    }

    /** Everything read, as a pack. */
    private GamePack pack() {
        GamePack pack = new GamePack(FORMAT);
        pack.putText("species.txt", species);
        pack.putText("moves.txt", moves);
        pack.putText("items.txt", items);
        pack.putText("places.txt", places);
        pack.putFiles("personal.files", personal);
        pack.put("move-pp.bin", basePp);
        pack.put("map-headers.bin", mapHeaders);
        pack.putFiles("map-graphics.files", mapGraphics);
        pack.putFiles("map-table.files", mapTable);
        pack.putIcons("badges.i32", badgeArt);
        if (icons != null) {
            pack.putFiles("icons.files", icons);
            pack.put("icon-palettes.bin", iconPalettes);
            pack.put("icon-palette-index.bin", paletteIndex);
        }
        pack.putFiles("trainers.files", trainerData);
        pack.putFiles("trainer-teams.files", trainerTeams);
        pack.putText("trainer-names.txt", trainerNames);
        notes.add(species.length + " species names, " + (moves == null ? 0 : moves.length) + " moves, "
                + (items == null ? 0 : items.length) + " items, " + (places == null ? 0 : places.length) + " places");
        notes.add("base data " + (personal != null) + ", icons " + (icons != null) + ", map " + (mapGraphics != null)
                + ", badges " + (badgeArt != null) + ", trainers " + (trainerData == null ? 0 : trainerData.length));
        pack.putText("notes.txt", notes.toArray(new String[0]));
        return pack;
    }

    /** Takes in what [pack] holds, and draws the map from it. */
    private void restore(GamePack pack) {
        species = pack.text("species.txt");
        moves = pack.text("moves.txt");
        items = pack.text("items.txt");
        places = pack.text("places.txt");
        personal = pack.files("personal.files");
        basePp = pack.bytes("move-pp.bin");
        badgeArt = pack.icons("badges.i32");
        icons = pack.files("icons.files");
        iconPalettes = pack.bytes("icon-palettes.bin");
        paletteIndex = pack.bytes("icon-palette-index.bin");
        if (icons == null || iconPalettes == null || paletteIndex == null) icons = null;
        else paletteCount = iconPalettes.length / 32;
        trainerData = pack.files("trainers.files");
        trainerTeams = pack.files("trainer-teams.files");
        trainerNames = pack.text("trainer-names.txt");
        byte[] table = pack.bytes("map-headers.bin");
        if (table != null && places != null) {
            int[] names = new int[table.length / 48];
            for (int i = 0; i < names.length; ++i) names[i] = table[48 * i + 26] & 0xFF;
            mapNames = names;
            try {
                regionMap = UnovaMap.from(pack.files("map-graphics.files"), pack.files("map-table.files"), table, places);
            } catch (RuntimeException error) {
                Logs.w("Could not draw the region map", error);
            }
        }
    }

    /**
     * The eight badges from the trainer card archive, which has [count] files: the first eight cells of
     * file [cells], with the tiles of file [tiles] and the colours of file [palette]. Found on the cartridges.
     */
    private static List<Icon> badges(byte[][] files, int count, int cells, int tiles, int palette) {
        if (files == null || files.length != count) return null;
        int[] colours = DsImage.colours(files[palette], 256);
        if (colours == null) return null;
        int[][] art = new int[8][];
        for (int b = 0; b < art.length; ++b) art[b] = DsImage.cell(files[cells], files[tiles], colours, b, 64);
        return DsImage.centred(art, 64);
    }

    /** The messages in file [index], when there are at least [least]; null otherwise. */
    private static String[] messages(byte[][] narc, int index, int least) {
        if (index >= narc.length) return null;
        String[] found = Messages.read(narc[index]);
        return found != null && found.length >= least ? found : null;
    }

    /**
     * Each move's base PP from its file in the move archive. The byte is found by the first move: 40
     * power, 100% accurate, 35 PP, in that order (byte 5 in these games).
     */
    private static byte[] basePp(byte[][] files) {
        if (files == null || files.length < 559 || files[1].length < 8) return null;
        int at = -1;
        for (int k = 2; k < 8; ++k) {
            if (files[1][k - 2] == 40 && files[1][k - 1] == 100 && files[1][k] == 35) { at = k; break; }
        }
        if (at < 0) return null;
        byte[] out = new byte[files.length];
        for (int m = 0; m < files.length; ++m) out[m] = files[m].length > at ? files[m][at] : 0;
        return out;
    }

    /**
     * Party icons: the archive's palette file and its 32x64 images (two frames). From the first image on,
     * each species has two files, the usual icon and a female one, which is empty for nearly all. Which
     * of the palettes a species uses is a byte table in the ARM9 program (which these games keep
     * compressed), found by the first 20 species' values, the same as in the fourth generation.
     */
    private void loadIcons(Cartridge cart) throws IOException {
        byte[][] files = cart.narc("a/0/0/7");
        if (files == null) return;
        byte[] palette = null;
        int start = -1;
        byte[][] images = new byte[files.length][];
        for (int i = 0; i < files.length; ++i) {
            byte[] plain = Lz.unpack(files[i]);
            if (plain == null || plain.length < 16) continue;
            String magic = ascii(plain, 0, 4);
            if (magic.equals("RLCN") && palette == null) palette = plain;
            else if (magic.equals("RGCN")) {
                if (start < 0) start = i;
                images[i] = plain;
            }
        }
        if (palette == null || start < 0) return;
        int step = files.length - start >= 2 * (LAST_SPECIES + 1) ? 2 : 1;
        if (files.length - start < step * (LAST_SPECIES + 1)) return;
        int data = 16 + 8 + (int) u32(palette, 16 + 20), size = (int) u32(palette, 16 + 16);
        int count = Math.min(size, palette.length - data) / 32;
        if (data < 0 || count < 3) return;
        byte[] arm9 = cart.bytes(u32(cart.header, 0x20), (int) u32(cart.header, 0x2C));
        byte[] table = paletteTable(arm9, count);
        if (table == null) {
            byte[] unpacked = Blz.unpack(arm9);
            if (unpacked != null) table = paletteTable(unpacked, count);
        }
        if (table == null) {
            Logs.w("The party icons' colours were not found");
            return;
        }
        byte[][] found = new byte[2 * (LAST_SPECIES + 1)][];
        for (int k = 0; k <= LAST_SPECIES; ++k) {
            found[2 * k] = images[start + step * k];
            if (step == 2) found[2 * k + 1] = images[start + 2 * k + 1];
        }
        iconPalettes = slice(palette, data, 32 * count);
        paletteCount = count;
        paletteIndex = table;
        icons = found;
    }

    /**
     * The palette of species 0 to the last, found by species 1 to 20; every value a palette there is.
     * These games keep two in each byte, the usual icon's in the low half and the female one's in the
     * high half; one to a byte, as the fourth generation has it, is read too, and doubled.
     */
    private static byte[] paletteTable(byte[] program, int palettes) {
        byte[] pairs = FIRST_PALETTES.clone();
        for (int i = 0; i < pairs.length; ++i) pairs[i] |= (byte) (pairs[i] << 4);
        for (byte[] key : List.of(pairs, FIRST_PALETTES)) {
            for (int at = indexOf(program, key, 1); at >= 0; at = indexOf(program, key, at + 1)) {
                if (at + LAST_SPECIES > program.length) break;
                byte[] table = slice(program, at - 1, LAST_SPECIES + 1);
                boolean ok = true;
                for (int i = 0; i < table.length; ++i) {
                    if (key != pairs && (table[i] & 0xFF) < 16) table[i] |= (byte) (table[i] << 4);
                    if ((table[i] & 0xF) >= palettes || (table[i] >> 4 & 0xF) >= palettes) { ok = false; break; }
                }
                if (ok) return table;
            }
        }
        return null;
    }

    /** Palette numbers of species 1 to 20, the same in the GBA and DS games. */
    private static final byte[] FIRST_PALETTES = {1, 1, 1, 0, 0, 0, 0, 2, 2, 1, 1, 0, 1, 2, 2, 0, 0, 0, 2, 1};

    private static int indexOf(byte[] data, byte[] key, int from) {
        outer:
        for (int i = from; i + key.length <= data.length; ++i) {
            for (int j = 0; j < key.length; ++j) if (data[i + j] != key[j]) continue outer;
            return i;
        }
        return -1;
    }

    /** Both 32x32 frames of a species' icon (an NCGR image of 32x64, 4 bits a pixel), colour 0 clear. */
    private Icon icon(int kind) { return icon(kind, false); }

    /** The same, or the [female] one where a species has its own. */
    private synchronized Icon icon(int kind, boolean female) {
        if (icons == null || kind < 0 || kind > LAST_SPECIES) return null;
        return iconCache.computeIfAbsent(2 * kind + (female && icons[2 * kind + 1] != null ? 1 : 0), k -> {
            byte[] image = icons[k];
            if (image == null || image.length < 0x30) return null;
            // The RAHC chunk at 16: height and width in tiles, bit depth (3 is 4 bits), whether the
            // pixels run in lines rather than tiles, and where they start, counted from 8 bytes in.
            int high = u16(image, 0x18), wide = u16(image, 0x1A);
            boolean lines = (image[0x24] & 1) != 0;
            int pixels = 16 + 8 + (int) u32(image, 16 + 0x1C);
            if (u32(image, 0x1C) != 3 || pixels < 0 || pixels + 1024 > image.length) return null;
            if (high != 0xFFFF && (high * 8 < 64 || wide * 8 != 32)) return null;
            int palette = 32 * Math.min(paletteCount - 1, paletteIndex[k / 2] >> (k % 2 * 4) & 0xF);
            int[] colours = new int[16];
            for (int i = 1; i < 16; ++i) {
                int c = u16(iconPalettes, palette + 2 * i);
                colours[i] = 0xFF000000 | scale(c & 31) << 16 | scale(c >> 5 & 31) << 8 | scale(c >> 10 & 31);
            }
            List<int[]> frames = new ArrayList<>();
            for (int frame = 0; frame < 2; ++frame) {
                int[] argb = new int[32 * 32];
                for (int i = 0; i < 512; ++i) {
                    int value = image[pixels + frame * 512 + i] & 0xFF, x, y;
                    if (lines) {
                        x = i % 16 * 2;
                        y = i / 16;
                    } else {
                        int tile = i / 32, b = i % 32;
                        x = tile % 4 * 8 + b % 4 * 2;
                        y = tile / 4 * 8 + b / 4;
                    }
                    argb[y * 32 + x] = colours[value & 15];
                    argb[y * 32 + x + 1] = colours[value >> 4];
                }
                frames.add(argb);
            }
            return new Icon(32, 32, frames);
        });
    }

    private static int scale(int five) { return five << 3 | five >> 2; }

    /** A DS cartridge image: its header, file name table and file allocation table. */
    private static final class Cartridge {
        final RandomAccessFile file;
        final byte[] header;
        final long names, table;

        Cartridge(RandomAccessFile file) throws IOException {
            this.file = file;
            header = bytes(0, 0x200);
            names = u32(header, 0x40);
            table = u32(header, 0x48);
        }

        byte[] bytes(long at, int length) throws IOException {
            if (at < 0 || length < 0 || at + length > file.length() || length > 32 * 1024 * 1024) {
                throw new IOException("Outside the cartridge");
            }
            byte[] out = new byte[length];
            file.seek(at);
            file.readFully(out);
            return out;
        }

        /** The file id at [path], or -1. Directories are walked from the root, id 0xF000. */
        int find(String path) throws IOException {
            int directory = 0xF000;
            String[] parts = path.split("/");
            for (int p = 0; p < parts.length; ++p) {
                byte[] entry = bytes(names + 8L * (directory & 0xFFF), 8);
                long at = names + u32(entry, 0);
                int id = u16(entry, 4), next = -1;
                while (true) {
                    file.seek(at++);
                    int kind = file.read();
                    if (kind <= 0) return -1;
                    String name = ascii(bytes(at, kind & 0x7F), 0, kind & 0x7F);
                    at += kind & 0x7F;
                    if ((kind & 0x80) != 0) {
                        int sub = u16(bytes(at, 2), 0);
                        at += 2;
                        if (name.equals(parts[p]) && p < parts.length - 1) { next = sub; break; }
                    } else {
                        if (name.equals(parts[p]) && p == parts.length - 1) return id;
                        ++id;
                    }
                }
                directory = next;
            }
            return -1;
        }

        /** The files inside the NARC archive at [path], or null. */
        byte[][] narc(String path) throws IOException {
            int id = find(path);
            if (id < 0) return null;
            byte[] entry = bytes(table + 8L * id, 8);
            byte[] data = bytes(u32(entry, 0), (int) (u32(entry, 4) - u32(entry, 0)));
            if (data.length < 16 || !ascii(data, 0, 4).equals("NARC")) return null;
            int at = u16(data, 12);
            if (!ascii(data, at, 4).equals("BTAF")) return null;
            int count = u16(data, at + 8);
            int files = at + (int) u32(data, at + 4);
            if (!ascii(data, files, 4).equals("BTNF")) return null;
            int image = files + (int) u32(data, files + 4);
            if (!ascii(data, image, 4).equals("GMIF")) return null;
            image += 8;
            byte[][] out = new byte[count][];
            for (int i = 0; i < count; ++i) {
                int start = image + (int) u32(data, at + 12 + 8 * i), end = image + (int) u32(data, at + 16 + 8 * i);
                if (start < image || end < start || end > data.length) return null;
                out[i] = java.util.Arrays.copyOfRange(data, start, end);
            }
            return out;
        }
    }

    /**
     * These games' message files: a header (sections, entries, then the sections' offsets from 12), and
     * per entry an offset and a length in characters. Each entry is XORed with a key that starts as its
     * last character XOR 0xFFFF and turns right by 3 bits per character, from the end backwards.
     */
    private static final class Messages {
        static String[] read(byte[] data) {
            if (data.length < 16) return null;
            int sections = u16(data, 0), count = u16(data, 2);
            if (sections == 0 || count == 0) return null;
            long section = u32(data, 12);
            if (section + 4 + 8L * count > data.length) return null;
            String[] out = new String[count];
            for (int i = 0; i < count; ++i) {
                long at = section + u32(data, (int) section + 4 + 8 * i);
                int length = u16(data, (int) section + 8 + 8 * i);
                if (length == 0 || at + 2L * length > data.length) {
                    out[i] = "";
                    continue;
                }
                int[] chars = new int[length];
                int key = u16(data, (int) at + 2 * (length - 1)) ^ 0xFFFF;
                for (int j = length - 1; j >= 0; --j) {
                    chars[j] = u16(data, (int) at + 2 * j) ^ key;
                    key = (key >>> 3 | key << 13) & 0xFFFF;
                }
                out[i] = text(chars[0] == 0xF100 ? unpack(chars) : chars);
            }
            return out;
        }

        /** A packed entry, as trainers' names are: after 0xF100, characters of 9 bits, lowest bits first, to 0x1FF. */
        private static int[] unpack(int[] words) {
            int[] out = new int[(words.length - 1) * 16 / 9 + 1];
            int bits = 0, have = 0, count = 0;
            for (int i = 1; i < words.length; ++i) {
                bits |= words[i] << have;
                have += 16;
                while (have >= 9) {
                    int c = bits & 0x1FF;
                    bits >>>= 9;
                    have -= 9;
                    if (c == 0x1FF) return java.util.Arrays.copyOf(out, count);
                    out[count++] = c;
                }
            }
            return java.util.Arrays.copyOf(out, count);
        }
    }

    /** Nintendo's LZ77 packing (0x10 and 0x11), which some DS and 3DS archives use; other files are returned as they are. */
    static final class Lz {
        static byte[] unpack(byte[] in) {
            if (in.length < 4 || (in[0] != 0x10 && in[0] != 0x11)) return in;
            boolean extended = in[0] == 0x11;
            int size = (int) (u32(in, 0) >>> 8), src = 4, dst = 0;
            if (size <= 0 || size > 1 << 22) return null;
            byte[] out = new byte[size];
            try {
                while (dst < size) {
                    int flags = in[src++] & 0xFF;
                    for (int bit = 0; bit < 8 && dst < size; ++bit, flags <<= 1) {
                        if ((flags & 0x80) == 0) {
                            out[dst++] = in[src++];
                            continue;
                        }
                        int b0 = in[src++] & 0xFF, length, disp;
                        if (!extended) {
                            int b1 = in[src++] & 0xFF;
                            length = (b0 >> 4) + 3;
                            disp = ((b0 & 0xF) << 8 | b1) + 1;
                        } else if (b0 >> 4 == 0) {
                            int b1 = in[src++] & 0xFF, b2 = in[src++] & 0xFF;
                            length = ((b0 & 0xF) << 4 | b1 >> 4) + 0x11;
                            disp = ((b1 & 0xF) << 8 | b2) + 1;
                        } else if (b0 >> 4 == 1) {
                            int b1 = in[src++] & 0xFF, b2 = in[src++] & 0xFF, b3 = in[src++] & 0xFF;
                            length = ((b0 & 0xF) << 12 | b1 << 4 | b2 >> 4) + 0x111;
                            disp = ((b2 & 0xF) << 8 | b3) + 1;
                        } else {
                            int b1 = in[src++] & 0xFF;
                            length = (b0 >> 4) + 1;
                            disp = ((b0 & 0xF) << 8 | b1) + 1;
                        }
                        if (disp > dst) return null;
                        for (int i = 0; i < length && dst < size; ++i, ++dst) out[dst] = out[dst - disp];
                    }
                }
            } catch (ArrayIndexOutOfBoundsException error) {
                return null;
            }
            return out;
        }
    }

    /**
     * The backwards LZ packing of the ARM9 program, and of 3DS programs. Its last 8 bytes give the packed length (low 24
     * bits) with the footer's length (high 8), and how many bytes unpacking adds; the packed part is
     * read from its end, each flag byte's bits high first: 0 a byte as it is, 1 a 16-bit pair of a
     * length (top 4 bits, + 3) and a distance back up (low 12, + 3).
     */
    static final class Blz {
        static byte[] unpack(byte[] code) {
            int n = code.length;
            // Footers of 12 bytes that the length may include.
            while (n >= 12 && (u32(code, n - 12) == 0xDEC00621L
                    || u32(code, n - 12) == 0 && u32(code, n - 8) == 0 && u32(code, n - 4) == 0)) n -= 12;
            if (n < 8) return null;
            long info = u32(code, n - 8), extra = u32(code, n - 4);
            int footer = (int) (info >>> 24), packed = (int) (info & 0xFFFFFF);
            if (footer < 8 || footer > 11 || packed < footer || packed > n || extra == 0 || extra > 8 << 20) return null;
            byte[] out = java.util.Arrays.copyOf(code, n + (int) extra);
            int src = n - footer, dst = out.length, stop = n - packed;
            while (src > stop && dst > stop) {
                int flags = code[--src] & 0xFF;
                for (int bit = 0; bit < 8 && src > stop && dst > stop; ++bit, flags <<= 1) {
                    if ((flags & 0x80) == 0) {
                        out[--dst] = code[--src];
                        continue;
                    }
                    if (src - 2 < stop) return null;
                    int pair = (code[src - 1] & 0xFF) << 8 | code[src - 2] & 0xFF;
                    src -= 2;
                    int length = (pair >> 12) + 3, disp = (pair & 0xFFF) + 3;
                    for (int i = 0; i < length && dst > stop; ++i) {
                        --dst;
                        if (dst + disp >= out.length) return null;
                        out[dst] = out[dst + disp];
                    }
                }
            }
            return dst == stop ? out : null;
        }
    }

    // --- text: these games store UTF-16, ending at 0xFFFF ---

    private static String text(byte[] bytes, int off, int max) {
        int[] chars = new int[max];
        for (int i = 0; i < max; ++i) chars[i] = u16(bytes, off + 2 * i);
        return text(chars).trim();
    }

    private static String text(int[] chars) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chars.length; ++i) {
            int c = chars[i];
            if (c == 0xFFFF || c == 0) break;
            if (c == 0xF000 && i + 2 < chars.length) {
                // A command: its kind, how many arguments, and the arguments.
                i += 2 + chars[i + 2];
                continue;
            }
            if (c == 0xFFFE) out.append(' ');
            else if (c == 0x246D) out.append('♂');
            else if (c == 0x246E) out.append('♀');
            else if (c >= 0x20 && (c < 0xD800 || c >= 0xE000) && c < 0xF000) out.append((char) c);
        }
        return out.toString();
    }

    private static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) | (long) (b[off + 1] & 0xFF) << 8 | (long) (b[off + 2] & 0xFF) << 16
                | (long) (b[off + 3] & 0xFF) << 24);
    }
}
