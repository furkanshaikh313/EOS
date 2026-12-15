package org.delta.android;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The team in the fourth-generation DS games: Diamond, Pearl, Platinum, HeartGold and SoulSilver (English
 * releases), and ROM hacks that keep their formats.
 *
 * The party is found by its shape in main RAM (a capacity of 6, a count, then 236-byte records), so no
 * per-game address is needed; each record is decrypted by the documented Gen 4 format and must pass the
 * game's own checksum. The party sits in the game's copy of the save's general block, laid out as the
 * save file is (offsets from the documented save structure, as PKHeX and pret's decompilations give
 * them), and the block is confirmed by the dex's marker in it before anything else is read from it:
 * the player, the bag and the dex; the PC boxes follow in the storage block. Names, types, party icons,
 * the region map and the badges are read from the player's own cartridge, through the DS file system:
 * only the few files needed, never the whole ROM. Platinum is checked against a real cartridge and
 * save; the other games' offsets are from those sources alone, and each read is checked, so a wrong
 * guess shows nothing rather than nonsense.
 */
final class Gen4Reader extends GameInfo {
    private static final long RAM = 0x02000000L;
    private static final int RAM_SIZE = 4 * 1024 * 1024, CHUNK = 1024 * 1024;
    private static final int MON_SIZE = 236, BOXED_SIZE = 136, SPECIES_COUNT = 494, SPECIES_EGG = 494;
    private static final int BOXES = 18, BOX_SLOTS = 30, BOX_NAME = 0x28;
    private static final long DEX_MAGIC = 0xBEEFCAFEL;

    // Block order by ((personality & 0x3E000) >> 13) % 24.
    private static final String[] ORDER = {
            "ABCD", "ABDC", "ACBD", "ACDB", "ADBC", "ADCB", "BACD", "BADC", "BCAD", "BCDA", "BDAC", "BDCA",
            "CABD", "CADB", "CBAD", "CBDA", "CDAB", "CDBA", "DABC", "DACB", "DBAC", "DBCA", "DCAB", "DCBA"};

    // Where each game keeps its messages, base data and party icons. Each is checked by its content.
    private static final String[] MESSAGES = {"msgdata/pl_msg.narc", "msgdata/msg.narc", "a/0/2/7"};
    private static final String[] PERSONAL = {
            "poketool/personal/pl_personal.narc", "poketool/personal/personal.narc", "a/0/0/2"};
    private static final String[] GROWTH = {
            "poketool/personal/pl_growtbl.narc", "poketool/personal/growtbl.narc", "a/0/0/3"};
    private static final String[] ICONS = {
            "poketool/icongra/pl_poke_icon.narc", "poketool/icongra/poke_icon.narc", "a/0/2/0"};
    private static final String[] MOVES = {
            "poketool/waza/pl_waza_tbl.narc", "poketool/waza/waza_tbl.narc", "a/0/1/1"};

    /** A pocket: its name, where it starts in the bag and how many slots it has. */
    private record PocketPlace(String name, int offset, int slots) {}

    private static final PocketPlace[] SINNOH_BAG = {
            new PocketPlace("Items", 0, 165), new PocketPlace("Medicine", 0x51C, 40), new PocketPlace("Balls", 0x6BC, 15),
            new PocketPlace("TMs & HMs", 0x35C, 100), new PocketPlace("Berries", 0x5BC, 64), new PocketPlace("Mail", 0x4EC, 12),
            new PocketPlace("Battle Items", 0x6F8, 30), new PocketPlace("Key Items", 0x294, 50)};
    private static final PocketPlace[] JOHTO_BAG = {
            new PocketPlace("Items", 0, 165), new PocketPlace("Medicine", 0x520, 40), new PocketPlace("Balls", 0x6C0, 24),
            new PocketPlace("TMs & HMs", 0x35C, 101), new PocketPlace("Berries", 0x5C0, 64), new PocketPlace("Mail", 0x4F0, 12),
            new PocketPlace("Battle Items", 0x720, 13), new PocketPlace("Key Items", 0x294, 50)};

    /**
     * Where things are in each game's general block (the party's capacity word, the player's details,
     * the bag, the dex, the player's place), where the storage block may start after it, how its boxes are
     * laid out, the number of the code overlay that runs battles, where the event flags are, and the
     * bosses in the order the game expects them.
     */
    private record Layout(int party, int trainer, int bag, PocketPlace[] pockets, int dex, int location, int[] storage,
                          int boxData, int boxStride, int boxNames, int battleOverlay, int badgeTotal, int flags,
                          BossPlace[] bosses) {}

    /**
     * A boss: its title, its trainer number in the trainer data, the class it must have there (null for
     * any), the location name of its town (-1 for none known), and what marks it beaten: a badge bit (0-7
     * the first badge byte, 8-15 the second), an event flag, and whether finishing the game counts.
     */
    private record BossPlace(String title, int trainer, String kind, int place, int badge, int flag, boolean clear) {}

    private static final String LEADER = "Leader", ELITE = "Elite Four", CHAMPION = "Champion";
    /** The flag every Gen 4 game sets on first entering the Hall of Fame (FLAG_GAME_CLEAR in pret). */
    private static final int GAME_CLEAR = 0x964, TRAINER_FLAGS = 0x550;

    private static BossPlace gym(int number, int trainer, int place, int badge) {
        return new BossPlace("Gym " + number, trainer, LEADER, place, badge, -1, false);
    }

    private static BossPlace elite(int trainer, int place, int flag) {
        return new BossPlace("Elite Four", trainer, ELITE, place, -1, flag, true);
    }

    // Trainer numbers from pret's trainer constants; places from the Sinnoh location names (8 Oreburgh,
    // 9 Eterna, 10 Hearthome, 11 Pastoria, 12 Veilstone, 7 Canalave, 14 Snowpoint, 13 Sunyshore, 15 the league).
    private static final BossPlace[] DIAMOND_PEARL_BOSSES = {
            gym(1, 246, 8, 0), gym(2, 315, 9, 1), gym(3, 317, 12, 2), gym(4, 316, 11, 3), gym(5, 318, 10, 4),
            gym(6, 250, 7, 5), gym(7, 319, 14, 6), gym(8, 320, 13, 7),
            elite(261, 15, -1), elite(262, 15, -1), elite(263, 15, -1), elite(264, 15, -1),
            new BossPlace("Champion", 267, CHAMPION, 15, -1, -1, true)};
    // Platinum moves the third and fifth gyms; the league's own flags are FLAG_DEFEATED_AARON (176) onwards.
    private static final BossPlace[] PLATINUM_BOSSES = {
            gym(1, 246, 8, 0), gym(2, 315, 9, 1), gym(3, 318, 10, 4), gym(4, 317, 12, 2), gym(5, 316, 11, 3),
            gym(6, 250, 7, 5), gym(7, 319, 14, 6), gym(8, 320, 13, 7),
            elite(261, 15, 176), elite(262, 15, 177), elite(263, 15, 178), elite(264, 15, 179),
            new BossPlace("Champion", 267, CHAMPION, 15, -1, 180, true)};
    // pret pokeheartgold: include/constants/trainers.h and flags.h (FLAG_DEFEATED_WILL 0xE4 onwards).
    private static final BossPlace[] HEARTGOLD_SOULSILVER_BOSSES = {
            gym(1, 20, -1, 0), gym(2, 21, -1, 1), gym(3, 30, -1, 2), gym(4, 31, -1, 3), gym(5, 34, -1, 4),
            gym(6, 33, -1, 5), gym(7, 32, -1, 6), gym(8, 35, -1, 7),
            elite(245, -1, 0xE4), elite(247, -1, 0xE5), elite(418, -1, 0xE6), elite(246, -1, 0xE7),
            new BossPlace("Champion", 244, CHAMPION, -1, -1, -1, true),
            gym(9, 253, -1, 8), gym(10, 254, -1, 9), gym(11, 255, -1, 10), gym(12, 256, -1, 11), gym(13, 257, -1, 12),
            gym(14, 258, -1, 13), gym(15, 259, -1, 14), gym(16, 261, -1, 15),
            new BossPlace("Final challenge", 260, null, -1, -1, TRAINER_FLAGS + 260, false)};

    private static final Layout DIAMOND_PEARL = new Layout(0x90, 0x64, 0x624, SINNOH_BAG, 0x12DC, 0x1238,
            new int[] {0xC100}, 4, BOX_SLOTS * BOXED_SIZE, 0x11EE4, 11, 8, 0xFDC, DIAMOND_PEARL_BOSSES);
    private static final Layout PLATINUM = new Layout(0x98, 0x68, 0x630, SINNOH_BAG, 0x1328, 0x1280,
            new int[] {0xCF2C}, 4, BOX_SLOTS * BOXED_SIZE, 0x11EE4, 16, 8, 0xFEC, PLATINUM_BOSSES);
    // In the save file the storage block is moved to the next 0x100; in RAM it may follow straight on.
    private static final Layout HEARTGOLD_SOULSILVER = new Layout(0x90, 0x64, 0x644, JOHTO_BAG, 0x12B8, 0x1234,
            new int[] {0xF628, 0xF700}, 0, 0x1000, 0x12008, 12, 16, 0x10C4, HEARTGOLD_SOULSILVER_BOSSES);
    private static final String[] TRAINERS = {"poketool/trainer/trdata.narc", "a/0/5/5"};
    private static final String[] TRAINER_TEAMS = {"poketool/trainer/trpoke.narc", "a/0/5/6"};
    private static final String[] LEARNSETS = {"poketool/personal/wotbl.narc", "a/0/3/3"};

    // The battle's own record of each battler (pret pokeplatinum, include/battle/battle_mon.h).
    private static final int[] BATTLER_SIZES = {0xC0, 0xC4};
    private static final int BM_MOVES = 0x0C, BM_TYPES = 0x24, BM_PP = 0x2C, BM_UPS = 0x30, BM_LEVEL = 0x34,
            BM_NAME = 0x36, BM_HP = 0x4C, BM_MAX_HP = 0x50, BM_PERSONALITY = 0x68, BM_STATUS = 0x6C, BM_OT = 0x74,
            BM_GENDER = 0x7E;
    private static final long RESCAN_NANOS = 3_000_000_000L;
    private static final long CLOCK_NANOS = 3_000_000_000L;
    /** The play time last read, when to look for a block with a running clock, and every block's clock at the last look. */
    private long lastClock = -1, clockWait = CLOCK_NANOS, nextLook;
    private Map<Long, Long> lastClocks = Map.of();
    private Team lastTeam;
    /** Each party member as last read whole, by personality. */
    private final Map<Long, Member> known = new HashMap<>();
    private long lastRead;

    private final File rom;
    private final Layout layout;
    private final boolean platinum;
    private long party = -1;
    private boolean loaded;
    private String[] species, moves, places, items;
    /** Per map: the byte that names its location, from the map header table in the ARM9 program. */
    private byte[] mapLabels;
    private byte[][] personal, growth;
    private byte[] iconPalettes, paletteIndex, basePp;
    private byte[][] icons;
    private int[] regional;
    private List<Icon> badgeArt;
    private SinnohMap regionMap;
    private JohtoMap phoneMap;
    /** Message tables of short names, one of which names each trainer; and the trainer classes. */
    private final List<String[]> nameTables = new ArrayList<>();
    private String[] classes;
    /** The bosses as the ROM sets them, not yet marked beaten; empty when they could not be read. */
    private List<Boss> bosses;
    /** The battle code's load address and its first bytes: there only while a battle runs. */
    private long battleCodeAt = -1;
    private byte[] battleCode;
    /** Where the game lists its loaded code overlays, once found; and how many overlays the cartridge has. */
    private long overlayList = -1;
    private int overlays;
    private final Map<Integer, Icon> iconCache = new HashMap<>();
    /** The personality of each party member, from the last read: the battle's first battler is one of them. */
    private long[] partyKeys = new long[0];
    private long battlers = -1, lastScan;
    private int battlerSize, storage = -1;

    private Gen4Reader(File rom, Layout layout) {
        this.rom = rom;
        this.layout = layout;
        this.platinum = layout == PLATINUM;
    }

    /**
     * By the game code at 0x0C. English releases only: Japanese and Korean ones use other alphabets, and
     * the accented letters of the other European releases have not been checked.
     */
    static GameInfo detect(byte[] header, File rom) {
        String family = ascii(header, 0x0C, 3);
        char region = (char) header[0x0F];
        if (region != 'E' && region != 'P') return null;
        return switch (family) {
            case "ADA", "APA" -> new Gen4Reader(rom, DIAMOND_PEARL);
            case "CPU" -> new Gen4Reader(rom, PLATINUM);
            case "IPK", "IPG" -> new Gen4Reader(rom, HEARTGOLD_SOULSILVER);
            default -> null;
        };
    }

    @Override Team team(Memory memory) {
        load();
        if (party >= 0) {
            Team team = read(memory, party);
            long now = System.nanoTime();
            if (team != null) {
                lastTeam = team;
                lastRead = now;
                if (!stopped(memory)) return team;
            } else if (lastTeam != null && now - lastRead < CLOCK_NANOS) {
                return lastTeam; // The game is working on the records, as at the end of a battle.
            } else party = -1;
        }
        // Not found yet, it moved, or its clock stands still: look through main RAM, a megabyte at a time with some
        // overlap. A battle keeps copies of the party, and the game leaves behind the whole block it loaded from
        // the save. Only the block in use has a running clock; until that shows, the longest play time wins.
        Map<Long, Long> clocks = new HashMap<>();
        long fallback = -1, best = -1;
        for (long at = RAM; at < RAM + RAM_SIZE; at += CHUNK - 8) {
            int size = (int) Math.min(CHUNK, RAM + RAM_SIZE - at);
            byte[] ram = memory.read(at, size);
            if (ram == null) return unreadable();
            for (int i = 0; i + 8 <= size; i += 4) {
                if (u32(ram, i) != PARTY_SIZE || u32(ram, i + 4) > PARTY_SIZE) continue;
                long clock = clock(memory, at + i);
                if (read(memory, at + i) == null && clock < 0) continue; // The dex marker is proof enough.
                if (clock < 0) {
                    if (fallback < 0) fallback = at + i;
                    continue;
                }
                clocks.put(at + i, clock);
                if (best < 0 || clock > clocks.get(best)) best = at + i;
            }
        }
        long running = -1;
        for (Map.Entry<Long, Long> found : clocks.entrySet()) {
            Long before = lastClocks.get(found.getKey());
            if (before != null && !before.equals(found.getValue())) running = found.getKey();
        }
        lastClocks = clocks;
        if (running >= 0) party = running;
        else if (party < 0 || best >= 0 && clocks.get(best) > clock(memory, party)) party = best >= 0 ? best : fallback;
        Team team = party < 0 ? null : read(memory, party);
        return team != null ? team : unreadable();
    }

    /** Whether the play time of the block being read has stood still for a while, checked less and less often. */
    private boolean stopped(Memory memory) {
        long now = System.nanoTime(), clock = clock(memory, party);
        if (clock >= 0 && clock != lastClock) {
            lastClock = clock;
            clockWait = CLOCK_NANOS;
            nextLook = now + clockWait;
            return false;
        }
        if (now < nextLook) return false;
        clockWait = Math.min(clockWait * 2, 20 * CLOCK_NANOS);
        nextLook = now + clockWait;
        return true;
    }

    /** The play time, in seconds, of the general block holding the party at [at], or -1 when there is none. */
    private long clock(Memory memory, long at) {
        long block = block(memory, at);
        byte[] time = block < 0 ? null : memory.read(block + layout.trainer + 0x22, 4);
        return time == null ? -1 : u16(time, 0) * 3600L + (time[2] & 0xFF) * 60 + (time[3] & 0xFF);
    }

    /** The general block holding the party at [at], or -1 when the dex marker is not where it belongs. */
    private long block(Memory memory, long at) {
        if (at < 0) return -1;
        long block = at - layout.party;
        byte[] magic = memory.read(block + layout.dex, 4);
        return magic != null && u32(magic, 0) == DEX_MAGIC ? block : -1;
    }

    /**
     * The player's details: the name (+0), ID (+0x10), money (+0x14), gender (+0x18), badges (+0x1A, and
     * HeartGold and SoulSilver's Kanto ones at +0x1F) and play time (+0x22) from the trainer part of the
     * block, and the map they are on from the start of the field state.
     */
    @Override Trainer trainer(Memory memory) {
        long block = block(memory, party);
        if (block < 0) return null;
        byte[] data = memory.read(block + layout.trainer, 0x28);
        byte[] where = memory.read(block + layout.location, 0x60);
        if (data == null) return null;
        String name = text(data, 0, 8);
        long money = u32(data, 0x14);
        int badges = Integer.bitCount(data[0x1A] & 0xFF);
        if (layout.badgeTotal > 8) badges += Integer.bitCount(data[0x1F] & 0xFF);
        int hours = u16(data, 0x22), minutes = data[0x24] & 0xFF;
        String location = null;
        long id = where == null ? -1 : u32(where, 0);
        if (id >= 0 && mapLabels != null && places != null && id < mapLabels.length) {
            location = name(places, mapLabels[(int) id] & 0xFF, null);
        }
        boolean sane = money <= 999999 && minutes < 60;
        Trainer found = new Trainer(name.isEmpty() ? null : name, location, sane ? money : -1, badges,
                layout.badgeTotal, sane ? time(hours, minutes) : null);
        if (badgeArt != null) found = found.withBadges(badgeArt);
        // Five places of 20 bytes (map, warp, x, z, facing): the player's, then where they last came out at the fifth.
        if (where != null && id >= 0 && (regionMap != null || phoneMap != null)) {
            int x = (int) u32(where, 8), z = (int) u32(where, 0xC), exitX = (int) u32(where, 0x58), exitZ = (int) u32(where, 0x5C);
            boolean female = data[0x18] != 0;
            found = found.with(regionMap != null ? regionMap.draw((int) id, x, z, exitX, exitZ, female)
                    : phoneMap.draw((int) id, x, z, exitX, exitZ, female));
        }
        return found;
    }

    /** The bag, pocket by pocket in the game's order: each slot an item number and a count, until an empty one. */
    @Override List<Pocket> bag(Memory memory) {
        long block = block(memory, party);
        if (block < 0) return null;
        int size = 0;
        for (PocketPlace place : layout.pockets) size = Math.max(size, place.offset + 4 * place.slots);
        byte[] bag = memory.read(block + layout.bag, size);
        if (bag == null) return null;
        List<Pocket> out = new ArrayList<>();
        for (PocketPlace place : layout.pockets) {
            List<Item> found = new ArrayList<>();
            for (int slot = 0; slot < place.slots; ++slot) {
                int item = u16(bag, place.offset + 4 * slot), count = u16(bag, place.offset + 4 * slot + 2);
                if (item == 0) break;
                if (count == 0 || count > 999 || (items != null && item >= items.length)) return null;
                found.add(new Item(name(items, item, "Item " + item), count));
            }
            out.add(new Pocket(place.name, found));
        }
        return out;
    }

    /** The dex: after its marker, a bit for each species caught, then one for each seen, from species 1. */
    @Override Dex dex(Memory memory) {
        long block = block(memory, party);
        if (block < 0) return null;
        byte[] dex = memory.read(block + layout.dex, 0x84);
        if (dex == null || u32(dex, 0) != DEX_MAGIC) return null;
        BitSet caught = new BitSet(), seen = new BitSet();
        for (int kind = 1; kind < SPECIES_COUNT; ++kind) {
            int bit = kind - 1;
            if ((dex[4 + bit / 8] >> (bit % 8) & 1) != 0) caught.set(kind);
            if ((dex[0x44 + bit / 8] >> (bit % 8) & 1) != 0) seen.set(kind);
        }
        seen.or(caught);
        return new Dex(SPECIES_COUNT - 1, seen, caught, species, regional);
    }

    /**
     * The PC boxes, from the storage block after the general one: 18 boxes of 30 stored records (136 bytes,
     * no party stats, so the level comes from experience and HP is unknown), then the boxes' names.
     */
    @Override List<Box> boxes(Memory memory) {
        long block = block(memory, party);
        if (block < 0) return null;
        long base = -1;
        String[] names = null;
        for (int i = 0; i < layout.storage.length && names == null; ++i) {
            if (storage >= 0 && storage != i) continue;
            base = block + layout.storage[i];
            names = boxNames(memory.read(base + layout.boxNames, BOXES * BOX_NAME));
            if (names != null) storage = i;
        }
        if (names == null) {
            storage = -1;
            return null;
        }
        byte[] data = memory.read(base + layout.boxData, BOXES * layout.boxStride);
        if (data == null) return null;
        List<Box> out = new ArrayList<>();
        for (int box = 0; box < BOXES; ++box) {
            List<Member> members = new ArrayList<>();
            for (int slot = 0; slot < BOX_SLOTS; ++slot) {
                Member member = stored(data, box * layout.boxStride + slot * BOXED_SIZE);
                if (member != null) members.add(member);
            }
            out.add(new Box(names[box], members));
        }
        return out;
    }

    /**
     * The bosses ahead: gym leaders by the badges (two bytes, 8 apart in the trainer part), the league by
     * its own event flags or the flag for finishing the game. Their teams are read from the ROM once.
     */
    @Override Guide guide(Memory memory) {
        long block = block(memory, party);
        if (block < 0) return null;
        List<Boss> found = bosses();
        if (found.isEmpty()) return null;
        byte[] badges = memory.read(block + layout.trainer + 0x1A, 6);
        byte[] flags = memory.read(block + layout.flags, GAME_CLEAR / 8 + 1);
        if (badges == null || flags == null) return null;
        int bits = (badges[0] & 0xFF) | (layout.badgeTotal > 8 ? (badges[5] & 0xFF) << 8 : 0);
        boolean clear = flag(flags, GAME_CLEAR);
        List<Boss> out = new ArrayList<>();
        int next = -1;
        for (int i = 0; i < found.size(); ++i) {
            BossPlace place = layout.bosses[i];
            Boss boss = found.get(i);
            boolean beaten = (place.badge >= 0 && (bits >> place.badge & 1) != 0)
                    || (place.flag >= 0 && flag(flags, place.flag)) || (place.clear && clear);
            out.add(new Boss(boss.title(), boss.name(), boss.place(), boss.team(), beaten));
            if (!beaten && next < 0) next = i;
        }
        return new Guide(out, next);
    }

    private static boolean flag(byte[] flags, int number) {
        return number / 8 < flags.length && (flags[number / 8] >> (number % 8) & 1) != 0;
    }

    /**
     * Each boss's team from the trainer data: a header per trainer (how its members are stored at +0,
     * its class at +1, how many at +3), then per member an IV scale, the level, the species (low 10 bits),
     * an item and four moves when the header says so, and (not in Diamond and Pearl) a ball seal. Without
     * moves, the game gives the last four the species learns by that level. Empty when any boss is not
     * where it should be.
     */
    private synchronized List<Boss> bosses() {
        if (bosses != null) return bosses;
        load();
        bosses = List.of();
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            Cartridge cart = new Cartridge(file);
            byte[][] trainers = null, teams = null, learnsets = null;
            for (int i = 0; i < TRAINERS.length && trainers == null; ++i) {
                byte[][] headers = cart.narc(TRAINERS[i]), members = cart.narc(TRAINER_TEAMS[i]);
                if (headers != null && members != null && headers.length == members.length) {
                    trainers = headers;
                    teams = members;
                }
            }
            for (String path : LEARNSETS) {
                byte[][] files = cart.narc(path);
                if (files != null && files.length >= SPECIES_COUNT && files[1].length >= 2 && u16(files[1], 0) == (33 | 1 << 9)) {
                    learnsets = files;
                    break;
                }
            }
            if (trainers == null || classes == null) return bosses;
            String[] names = null;
            for (String[] table : nameTables) if (table.length == trainers.length) names = table;
            List<Boss> out = new ArrayList<>();
            for (BossPlace place : layout.bosses) {
                if (place.trainer >= trainers.length || trainers[place.trainer].length < 4) return bosses;
                byte[] header = trainers[place.trainer];
                if (place.kind != null && !place.kind.equals(name(classes, header[1] & 0xFF, null))) return bosses;
                List<Member> team = trainerTeam(header, teams[place.trainer], learnsets);
                if (team == null) return bosses;
                out.add(new Boss(place.title, name(names, place.trainer, null),
                        place.place >= 0 ? name(places, place.place, null) : null, team, false));
            }
            bosses = out;
        } catch (IOException | RuntimeException error) {
            Logs.w("Could not read the game's trainers", error);
        }
        return bosses;
    }

    private List<Member> trainerTeam(byte[] header, byte[] data, byte[][] learnsets) {
        int type = header[0] & 0xFF, count = header[3] & 0xFF;
        if (count == 0 || count > PARTY_SIZE) return null;
        boolean hasMoves = (type & 1) != 0, hasItem = (type & 2) != 0;
        int base = 6 + (hasItem ? 2 : 0) + (hasMoves ? 8 : 0), stride = data.length / count;
        if (stride != base && stride != base + 2) return null;
        List<Member> out = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            int at = i * stride, level = data[at + 2] & 0xFF, kind = u16(data, at + 4) & 0x3FF;
            if (kind == 0 || kind >= SPECIES_COUNT || level < 1 || level > 100) return null;
            int[] chosen = new int[4];
            if (hasMoves) {
                for (int m = 0; m < 4; ++m) chosen[m] = u16(data, at + 6 + (hasItem ? 2 : 0) + 2 * m);
            } else {
                chosen = learned(learnsets, kind, level);
            }
            List<Move> known = new ArrayList<>();
            for (int move : chosen) {
                if (move == 0) continue;
                int pp = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
                known.add(new Move(name(moves, move, "Move " + move), pp, pp));
            }
            String kindName = name(species, kind, "No. " + kind);
            List<String> types = personal == null || personal[kind] == null ? List.of()
                    : types(TYPES, personal[kind][6] & 0xFF, personal[kind][7] & 0xFF);
            out.add(new Member(kindName, kindName, level, 0, 0, false, null, known, null, types, icon(kind)));
        }
        return out;
    }

    /** The last four moves [kind] learns by [level]: each learnset entry is a move (9 bits) and its level above. */
    private static int[] learned(byte[][] learnsets, int kind, int level) {
        int[] out = new int[4];
        if (learnsets == null || kind >= learnsets.length) return out;
        byte[] set = learnsets[kind];
        int count = 0;
        for (int at = 0; at + 2 <= set.length; at += 2) {
            int entry = u16(set, at), move = entry & 0x1FF;
            if (entry == 0xFFFF || entry >> 9 > level) break;
            boolean known = false;
            for (int k = 0; k < count; ++k) known |= out[k] == move;
            if (known) continue;
            if (count < 4) {
                out[count++] = move;
            } else {
                System.arraycopy(out, 1, out, 0, 3);
                out[3] = move;
            }
        }
        return out;
    }

    /** The 18 names, each up to 20 characters and ended, or null when these bytes are not box names. */
    private static String[] boxNames(byte[] data) {
        if (data == null) return null;
        String[] out = new String[BOXES];
        int named = 0;
        for (int box = 0; box < BOXES; ++box) {
            boolean ended = false;
            for (int c = 0; c < 20 && !ended; ++c) ended = u16(data, box * BOX_NAME + 2 * c) == 0xFFFF;
            if (!ended) return null;
            out[box] = text(data, box * BOX_NAME, 20);
            if (!out[box].isEmpty() && !out[box].contains("?")) ++named;
        }
        return named >= BOXES / 2 ? out : null;
    }

    @Override Icon speciesIcon(int national) {
        load();
        return national >= 1 && national < SPECIES_COUNT ? icon(national) : null;
    }

    /**
     * The opposing side while a battle runs. The battle code is loaded only then, so that comes first, though
     * it can stay behind in memory afterwards: the game's list of loaded overlays says whether it is in use. The
     * battle's records of the four battlers (pret's BattleMon) are then found by the first, which is always
     * one of the player's party, and kept while they stay valid. Wild ones carry the player's own ID.
     */
    @Override Battle battle(Memory memory) {
        if (party < 0 || battleCode == null || partyKeys.length == 0) return null;
        byte[] code = memory.read(battleCodeAt, battleCode.length);
        if (code == null || !java.util.Arrays.equals(code, battleCode)) return null;
        if (overlayList >= 0 && !battleLoaded(memory.read(overlayList, OVERLAY_LIST), 0)) return null;
        Battle found = overlayList >= 0 && battlers >= 0 ? battleAt(memory, battlers, battlerSize) : null;
        if (found != null) return found;
        long now = System.nanoTime();
        if (lastScan != 0 && now - lastScan < RESCAN_NANOS) return null;
        lastScan = now;
        battlers = -1;
        if (overlayList < 0) overlayList = findOverlayList(memory);
        if (overlayList < 0) return null;
        for (long at = RAM; at < RAM + RAM_SIZE; at += CHUNK - 8) {
            int size = (int) Math.min(CHUNK, RAM + RAM_SIZE - at);
            byte[] ram = memory.read(at, size);
            if (ram == null) return null;
            for (int i = 0; i + 4 <= size; i += 4) {
                if (!isPartyKey(u32(ram, i))) continue;
                long record = at + i - BM_PERSONALITY;
                for (int stride : BATTLER_SIZES) {
                    for (int slot = 0; slot < 4; ++slot) {
                        found = battleAt(memory, record - (long) slot * stride, stride);
                        if (found == null) continue;
                        battlers = record - (long) slot * stride;
                        battlerSize = stride;
                        return found;
                    }
                }
            }
        }
        return null;
    }

    // Every game here keeps the same list (pret's poke_overlay.c and game_overlay.c): three regions of eight
    // entries, each an overlay's number and whether it is loaded now. Unloading clears only the second.
    private static final int OVERLAY_SLOTS = 8, OVERLAY_LIST = 3 * OVERLAY_SLOTS * 8;

    /** The list's address, found while a battle runs: it is the only such list with the battle code loaded. */
    private long findOverlayList(Memory memory) {
        for (long at = RAM; at < battleCodeAt; at += CHUNK - OVERLAY_LIST) {
            byte[] ram = memory.read(at, (int) Math.min(CHUNK, RAM + RAM_SIZE - at));
            if (ram == null) return -1;
            for (int i = 0; i + OVERLAY_LIST <= ram.length; i += 4) if (battleLoaded(ram, i)) return at + i;
        }
        return -1;
    }

    /** Whether [data] holds the list of loaded overlays at [off], with the battle code among those in main RAM. */
    private boolean battleLoaded(byte[] data, int off) {
        if (data == null) return false;
        boolean battle = false;
        for (int slot = 0; slot < 3 * OVERLAY_SLOTS; ++slot) {
            long id = u32(data, off + 8 * slot), loaded = u32(data, off + 8 * slot + 4);
            if (id >= overlays || loaded > 1) return false;
            battle |= slot < OVERLAY_SLOTS && loaded == 1 && id == layout.battleOverlay;
        }
        return battle;
    }

    private boolean isPartyKey(long personality) {
        for (long key : partyKeys) if (key == personality) return true;
        return false;
    }

    /** The battle whose four battler records start at [at], or null when they do not look like one. */
    private Battle battleAt(Memory memory, long at, int stride) {
        byte[] data = memory.read(at, 4 * stride);
        if (data == null || !isBattler(data, 0) || !isPartyKey(u32(data, BM_PERSONALITY))) return null;
        long player = -1;
        long block = block(memory, party);
        byte[] id = block < 0 ? null : memory.read(block + layout.trainer + 0x10, 4);
        if (id != null) player = u32(id, 0);
        List<Member> foes = new ArrayList<>();
        boolean wild = true;
        for (int slot = 1; slot < 4; slot += 2) {
            int off = slot * stride;
            if (!isBattler(data, off) || isPartyKey(u32(data, off + BM_PERSONALITY))) continue;
            foes.add(battler(data, off));
            wild &= u32(data, off + BM_OT) == player;
        }
        return foes.isEmpty() ? null : new Battle(wild, foes);
    }

    private static boolean isBattler(byte[] data, int off) {
        int kind = u16(data, off), level = data[off + BM_LEVEL] & 0xFF;
        long hp = u32(data, off + BM_HP), maxHp = u32(data, off + BM_MAX_HP);
        if (kind == 0 || kind >= SPECIES_COUNT || level < 1 || level > 100 || maxHp == 0 || maxHp > 999 || hp > maxHp) {
            return false;
        }
        for (int c = 0; c < 11; ++c) if (u16(data, off + BM_NAME + 2 * c) == 0xFFFF) return true;
        return false;
    }

    private Member battler(byte[] data, int off) {
        int kind = u16(data, off);
        List<Move> known = new ArrayList<>();
        for (int m = 0; m < 4; ++m) {
            int move = u16(data, off + BM_MOVES + 2 * m);
            if (move == 0) continue;
            int base = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
            known.add(new Move(name(moves, move, "Move " + move), data[off + BM_PP + m] & 0xFF,
                    maxPp(base, data[off + BM_UPS + m] & 3)));
        }
        String kindName = name(species, kind, "No. " + kind);
        String nickname = text(data, off + BM_NAME, 11);
        int sex = data[off + BM_GENDER] & 15;
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, data[off + BM_LEVEL] & 0xFF,
                (int) u32(data, off + BM_HP), (int) u32(data, off + BM_MAX_HP), false, status(u32(data, off + BM_STATUS)),
                known, sex == 0 ? "♂" : sex == 1 ? "♀" : null,
                types(TYPES, data[off + BM_TYPES] & 0xFF, data[off + BM_TYPES + 1] & 0xFF), icon(kind));
    }

    /** The team at [at], or null when what is there is not a party. */
    private Team read(Memory memory, long at) {
        byte[] head = memory.read(at, 8);
        if (head == null || u32(head, 0) != PARTY_SIZE) return null;
        int size = (int) u32(head, 4);
        if (size > PARTY_SIZE) return null;
        // An empty party has nothing to check, so only one that was seen full before counts.
        if (size == 0) return at == party ? noTeam() : null;
        byte[] raw = memory.read(at + 8, size * MON_SIZE);
        if (raw == null) return null;
        List<Member> members = new ArrayList<>();
        long[] keys = new long[size];
        for (int i = 0; i < size; ++i) {
            Member member = decode(raw, i * MON_SIZE);
            keys[i] = u32(raw, i * MON_SIZE);
            // Out in the field the game decrypts and encrypts records all the time, so one is often caught halfway.
            if (member == null) member = known.get(keys[i]);
            else known.put(keys[i], member);
            if (member == null) return null;
            members.add(member);
        }
        partyKeys = keys;
        return new Team(members, null);
    }

    /** The decrypted 128 bytes after a record's 8-byte header, or null when they fail the checksum. */
    private static byte[] body(byte[] raw, int off) {
        int flags = u16(raw, off + 4), stored = u16(raw, off + 6);
        // The game decrypts a record while it works on it and sets these flags; then it is plain.
        byte[] body = (flags & 2) != 0 ? slice(raw, off + 8, 0x80) : crypt(raw, off + 8, 0x80, stored);
        int sum = 0;
        for (int i = 0; i < 0x80; i += 2) sum += u16(body, i);
        return (sum & 0xFFFF) == stored ? body : null;
    }

    private Member decode(byte[] raw, int off) {
        long personality = u32(raw, off);
        byte[] body = body(raw, off);
        if (body == null) return null;
        int flags = u16(raw, off + 4);
        byte[] battle = (flags & 1) != 0 ? slice(raw, off + 0x88, 0x64) : crypt(raw, off + 0x88, 0x64, personality);
        int level = battle[4] & 0xFF, hp = u16(battle, 6), maxHp = u16(battle, 8);
        if (level < 1 || level > 100 || maxHp == 0 || hp > maxHp) return null;
        return member(body, personality, level, hp, maxHp, status(u32(battle, 0)));
    }

    /** A boxed record at [off], or null for an empty or unreadable slot. Its level comes from experience. */
    private Member stored(byte[] raw, int off) {
        if (u32(raw, off) == 0 && u16(raw, off + 6) == 0) return null;
        byte[] body = body(raw, off);
        if (body == null) return null;
        long personality = u32(raw, off);
        int a = ORDER[(int) (((personality & 0x3E000) >> 13) % 24)].indexOf('A') * 32;
        int level = level(u16(body, a), u32(body, a + 8));
        return member(body, personality, level, 0, 0, null);
    }

    /** The level for [experience], by the species' growth rate (byte 0x13 of its base data); -1 when unknown. */
    private int level(int kind, long experience) {
        if (personal == null || growth == null || kind <= 0 || kind >= personal.length || personal[kind].length <= 0x13) {
            return -1;
        }
        int rate = personal[kind][0x13] & 0xFF;
        if (rate >= growth.length) return -1;
        int level = 1;
        while (level < 100 && u32(growth[rate], 4 * (level + 1)) <= experience) ++level;
        return level;
    }

    private Member member(byte[] body, long personality, int level, int hp, int maxHp, String status) {
        String order = ORDER[(int) (((personality & 0x3E000) >> 13) % 24)];
        int a = order.indexOf('A') * 32, b = order.indexOf('B') * 32, c = order.indexOf('C') * 32;
        int kind = u16(body, a);
        if (kind == 0 || kind >= SPECIES_COUNT) return null;
        boolean egg = (u32(body, b + 0x10) & 0x40000000L) != 0;

        List<Move> known = new ArrayList<>();
        if (!egg) {
            for (int m = 0; m < 4; ++m) {
                int move = u16(body, b + m * 2);
                if (move == 0) continue;
                int base = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
                known.add(new Move(name(moves, move, "Move " + move), body[b + 8 + m] & 0xFF,
                        maxPp(base, body[b + 12 + m] & 3)));
            }
        }
        String kindName = egg ? "Egg" : name(species, kind, "No. " + kind);
        String nickname = egg ? kindName : text(body, c, 11);
        int sex = body[b + 0x18] & 0xFF;
        String gender = egg || (sex & 4) != 0 ? null : (sex & 2) != 0 ? "♀" : "♂";
        List<String> types = egg || personal == null || personal[kind] == null ? List.of()
                : types(TYPES, personal[kind][6] & 0xFF, personal[kind][7] & 0xFF);
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, maxHp, egg,
                status, known, gender, types, icon(egg ? SPECIES_EGG : kind));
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

    // --- the player's cartridge: the DS file system, NARC archives and the encrypted message files ---

    private synchronized void load() {
        if (loaded) return;
        loaded = true;
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            Cartridge cart = new Cartridge(file);
            for (String path : MESSAGES) {
                byte[][] narc = cart.narc(path);
                if (narc == null) continue;
                for (byte[] messages : narc) {
                    String[] found = Messages.read(messages);
                    if (found == null) continue;
                    if (species == null && isSpecies(found)) species = found;
                    else if (moves == null && isMoves(found)) moves = found;
                    else if (places == null && isPlaces(found)) places = found;
                    else if (items == null && isItems(found)) items = found;
                    else if (classes == null && isClasses(found)) classes = found;
                    else if (isNameTable(found)) nameTables.add(found);
                }
                if (species != null) break;
            }
            for (String path : PERSONAL) {
                byte[][] narc = cart.narc(path);
                if (narc != null && narc.length > SPECIES_COUNT && narc[1].length >= 8
                        && narc[1][0] == 45 && narc[1][1] == 49 && narc[1][5] == 65) {
                    personal = narc;
                    break;
                }
            }
            for (String path : GROWTH) {
                if ((growth = growth(cart.narc(path))) != null) break;
            }
            for (String path : MOVES) {
                if ((basePp = basePp(cart.narc(path))) != null) break;
            }
            byte[] arm9 = program(cart.bytes(u32(cart.header, 0x20), (int) u32(cart.header, 0x2C)), u32(cart.header, 0x28));
            for (String path : ICONS) {
                if (loadIcons(cart, path, arm9)) break;
            }
            if (places != null && layout != HEARTGOLD_SOULSILVER) mapLabels = findMaps(arm9, places.length);
            regional = regional(cart.narc(platinum ? "poketool/pl_pokezukan.narc" : "poketool/pokezukan.narc"));
            loadBattleCode(cart);
            if (platinum) badgeArt = badges(cart.narc("graphic/trainer_case.narc"));
            // Diamond and Pearl's town map archive has the same 30 files as Platinum's; each is checked.
            if (layout == HEARTGOLD_SOULSILVER) {
                byte[][] matrices = cart.narc("a/0/4/1");
                JohtoMap.Place[] found = JohtoMap.places(arm9, matrices, places == null ? 256 : places.length);
                if (found != null) {
                    mapLabels = new byte[found.length];
                    for (int i = 0; i < found.length; ++i) mapLabels[i] = (byte) found[i].label();
                }
                phoneMap = JohtoMap.from(cart.narc("a/1/4/4"), matrices, found);
            } else {
                regionMap = SinnohMap.from(cart.narc("graphic/tmap_gra.narc"), cart.narc("fielddata/mapmatrix/map_matrix.narc"));
            }
        } catch (IOException | RuntimeException error) {
            Logs.w("Could not read the game's files", error);
        } catch (OutOfMemoryError error) {
            Logs.w("Not enough memory to read the game's files");
        }
    }

    /**
     * The experience needed for each level, one file of 101 counts per growth rate. Recognised by the
     * medium-fast rate (file 0): a million at level 100.
     */
    private static byte[][] growth(byte[][] files) {
        if (files == null || files.length < 6) return null;
        for (byte[] file : files) if (file.length < 4 * 101) return null;
        return u32(files[0], 400) == 1_000_000 ? files : null;
    }

    /**
     * The regional dex as national numbers: the archive gives each species its regional number (0 for
     * none). Recognised by the first starter of Diamond and Pearl as number 1.
     */
    private static int[] regional(byte[][] files) {
        if (files == null || files.length == 0 || files[0].length < 2 * SPECIES_COUNT || u16(files[0], 2 * 387) != 1) {
            return null;
        }
        int count = 0;
        for (int kind = 1; kind < SPECIES_COUNT; ++kind) count = Math.max(count, u16(files[0], 2 * kind));
        if (count == 0 || count >= SPECIES_COUNT) return null;
        int[] out = new int[count];
        for (int kind = 1; kind < SPECIES_COUNT; ++kind) {
            int number = u16(files[0], 2 * kind);
            if (number > 0) out[number - 1] = kind;
        }
        for (int kind : out) if (kind == 0) return null;
        return out;
    }

    /**
     * The battle code overlay's load address and first 32 bytes, from the ARM9 overlay table (32 bytes an
     * entry: id, address, size, ..., file id at +24 and flags at +28, bit 24 for compressed).
     */
    private void loadBattleCode(Cartridge cart) throws IOException {
        long table = u32(cart.header, 0x50);
        int entries = (int) (u32(cart.header, 0x54) / 32);
        overlays = entries;
        for (int i = 0; i < entries; ++i) {
            byte[] entry = cart.bytes(table + 32L * i, 32);
            if (u32(entry, 0) != layout.battleOverlay) continue;
            byte[] code = cart.file((int) u32(entry, 24));
            if ((u32(entry, 28) & 0x01000000L) != 0) code = unpack(code);
            if (code == null || code.length < 32) return;
            byte[] start = slice(code, 0, 32);
            boolean blank = true;
            for (byte b : start) blank &= b == 0;
            if (blank) return;
            battleCodeAt = u32(entry, 4);
            battleCode = start;
            return;
        }
    }

    /** The words that end the settings block every DS program starts with; the packed end is 8 bytes before. */
    private static final byte[] SETTINGS_END = {0x21, 0x06, (byte) 0xC0, (byte) 0xDE, (byte) 0xDE, (byte) 0xC0, 0x06, 0x21};

    /**
     * The main program as it runs, loaded at [base]: HeartGold and SoulSilver store theirs packed, and the
     * settings block says where the packed part ends (0 when it is plain). As it was when that cannot be read.
     */
    private static byte[] program(byte[] arm9, long base) {
        int settings = indexOf(arm9, SETTINGS_END);
        if (settings < 8) return arm9;
        long end = u32(arm9, settings - 8);
        if (end == 0 || end - base < 8 || end - base > arm9.length) return arm9;
        byte[] out = unpack(slice(arm9, 0, (int) (end - base)));
        return out == null ? arm9 : out;
    }

    /**
     * The DS's backward LZ format for code: a footer gives the packed part's length, the header's length
     * and how much it grows; the packed part is read from its end, with references back up the output.
     */
    private static byte[] unpack(byte[] data) {
        if (data.length < 8) return null;
        long footer = u32(data, data.length - 8);
        int headerLength = (int) (footer >>> 24), packed = (int) (footer & 0xFFFFFF);
        int grows = (int) u32(data, data.length - 4);
        if (packed > data.length || headerLength > packed || grows < 0 || grows > 8 * 1024 * 1024) return null;
        byte[] out = java.util.Arrays.copyOf(data, data.length + grows);
        int read = data.length - headerLength, end = data.length - packed, write = out.length;
        while (read > end) {
            int flags = data[--read] & 0xFF;
            for (int bit = 0; bit < 8 && read > end; ++bit, flags <<= 1) {
                if ((flags & 0x80) == 0) {
                    if (write <= 0) return null;
                    out[--write] = data[--read];
                    continue;
                }
                if (read - 2 < end) return null;
                int value = (data[--read] & 0xFF) << 8;
                value |= data[--read] & 0xFF;
                int length = (value >> 12) + 3, distance = (value & 0xFFF) + 3;
                for (int k = 0; k < length; ++k) {
                    if (write <= 0 || write + distance - 1 >= out.length) return null;
                    --write;
                    out[write] = out[write + distance];
                }
            }
        }
        return out;
    }

    /**
     * Platinum's eight badges as its badge case draws them: one 64x64 sprite each in the case's sprite
     * tiles (file 33 of the trainer case archive), each in its own badge palette (files 16 to 23). Not
     * all sit at the same place in their sprite, so each is cut to its own size and centred in the
     * largest. Layout from pret's pokeplatinum (res/graphics/trainer_case).
     */
    private static List<Icon> badges(byte[][] files) {
        if (files == null || files.length != 66) return null;
        int pixels = DsImage.pixels(files[33], 8 * 64 * 32);
        if (pixels < 0) return null;
        int[][] art = new int[8][], bounds = new int[8][];
        int width = 0, height = 0;
        for (int b = 0; b < 8; ++b) {
            int[] colours = DsImage.palette(files[16 + b], 0);
            if (colours == null) return null;
            art[b] = DsImage.sprite(files[33], pixels, 64 * b, 8, 8, colours);
            int left = 64, top = 64, right = 0, bottom = 0;
            for (int i = 0; i < art[b].length; ++i) {
                if (art[b][i] == 0) continue;
                left = Math.min(left, i % 64);
                right = Math.max(right, i % 64 + 1);
                top = Math.min(top, i / 64);
                bottom = Math.max(bottom, i / 64 + 1);
            }
            if (right <= left || bottom <= top) return null;
            bounds[b] = new int[] {left, top, right - left, bottom - top};
            width = Math.max(width, right - left);
            height = Math.max(height, bottom - top);
        }
        List<Icon> out = new ArrayList<>();
        for (int b = 0; b < 8; ++b) {
            int[] cut = new int[width * height], box = bounds[b];
            int x = (width - box[2]) / 2, y = (height - box[3]) / 2;
            for (int row = 0; row < box[3]; ++row) {
                System.arraycopy(art[b], (box[1] + row) * 64 + box[0], cut, (y + row) * width + x, box[2]);
            }
            out.add(new Icon(width, height, List.of(cut)));
        }
        return out;
    }

    /**
     * Each move's base PP, byte 6 of its 16-byte file in the move archive. The archive is recognised by
     * its first move: power 40, Normal, 100% accurate, 35 PP.
     */
    private static byte[] basePp(byte[][] files) {
        if (files == null || files.length < 400 || files[1].length < 16 || files[1][3] != 40 || files[1][4] != 0
                || files[1][5] != 100 || files[1][6] != 35) {
            return null;
        }
        byte[] out = new byte[files.length];
        for (int m = 0; m < files.length; ++m) out[m] = files[m].length > 6 ? files[m][6] : 0;
        return out;
    }

    /** Species names: entry 0 is a row of dashes and entry 25 the famous electric mouse, in every language here. */
    private static boolean isSpecies(String[] names) {
        return names.length > SPECIES_COUNT && names[0].matches("-+") && names[25].equalsIgnoreCase("Pikachu");
    }

    /** Move names: entry 0 is a single dash, about 468 of them, in mixed case (an upper-case copy also exists). */
    private static boolean isMoves(String[] names) {
        return names.length >= 460 && names.length <= 480 && names[0].equals("-")
                && !names[1].equals(names[1].toUpperCase(java.util.Locale.ROOT));
    }

    /** Trainer classes: the gym, league and champion titles are among them. */
    private static boolean isClasses(String[] names) {
        List<String> all = List.of(names);
        return names.length >= 50 && names.length <= 200 && all.contains(LEADER) && all.contains(ELITE) && all.contains(CHAMPION);
    }

    /** A long table of short, plain names (one of these names each trainer). */
    private static boolean isNameTable(String[] names) {
        if (names.length < 500 || names.length > 1200) return false;
        int plain = 0;
        for (String name : names) if (!name.isEmpty() && name.length() <= 12 && !name.contains("?")) ++plain;
        return plain >= names.length * 9 / 10;
    }

    /** Item names: entry 1 is the best ball, by itself (a plural copy and an upper-case copy also exist). */
    private static boolean isItems(String[] names) {
        return names.length >= 400 && names.length <= 700 && names[1].equals("Master Ball");
    }

    /**
     * Party icons: file 0 of the archive is the palette, file 7 + species each icon. Which of the three
     * palettes a species uses is a byte table in the ARM9 program, found by the first 20 species' values.
     */
    private boolean loadIcons(Cartridge cart, String path, byte[] arm9) throws IOException {
        byte[][] files = cart.narc(path);
        if (files == null || files.length < 7 + SPECIES_COUNT + 1 || !ascii(files[0], 0, 4).equals("RLCN")) return false;
        byte[] palette = files[0];
        int data = 16 + 8 + (int) u32(palette, 16 + 20);
        if (data + 96 > palette.length) return false;
        int table = indexOf(arm9, FIRST_PALETTES);
        if (table < 1 || table - 1 + SPECIES_COUNT + 1 > arm9.length) return false;
        iconPalettes = slice(palette, data, 96);
        paletteIndex = slice(arm9, table - 1, SPECIES_COUNT + 1);
        icons = new byte[SPECIES_COUNT + 1][];
        for (int k = 0; k <= SPECIES_COUNT; ++k) icons[k] = files[7 + k];
        return true;
    }

    /** Location names: the first town of the region is entry 1, after the "Mystery Zone" placeholder. */
    private static boolean isPlaces(String[] names) {
        return names.length >= 100 && names.length <= 300 && names[1].equals("Twinleaf Town");
    }

    /**
     * The map header table: 24 bytes a map, the location's name number at +0x12 and its sign style
     * (a small number) at +0x13; over 550 maps, the first named "Mystery Zone" (0). Returns each map's
     * name number, or null.
     */
    private static byte[] findMaps(byte[] arm9, int names) {
        for (int at = 0; at + 24 * 550 <= arm9.length; at += 4) {
            if (arm9[at + 0x12] != 0) continue;
            int count = 0;
            for (int e = at; e + 24 <= arm9.length; e += 24, ++count) {
                if ((arm9[e + 0x12] & 0xFF) >= names || (arm9[e + 0x13] & 0xFF) > 15) break;
            }
            if (count < 550) continue;
            byte[] out = new byte[count];
            for (int i = 0; i < count; ++i) out[i] = arm9[at + 24 * i + 0x12];
            return out;
        }
        return null;
    }

    /** Palette numbers of species 1 to 20, the same in the GBA and DS games. */
    private static final byte[] FIRST_PALETTES = {1, 1, 1, 0, 0, 0, 0, 2, 2, 1, 1, 0, 1, 2, 2, 0, 0, 0, 2, 1};

    private static int indexOf(byte[] data, byte[] key) {
        outer:
        for (int i = 0; i + key.length <= data.length; ++i) {
            for (int j = 0; j < key.length; ++j) if (data[i + j] != key[j]) continue outer;
            return i;
        }
        return -1;
    }

    /** Both 32x32 frames of a species' icon (an NCGR image), 4 bits a pixel in 8x8 tiles, colour 0 clear. */
    private synchronized Icon icon(int kind) {
        if (icons == null || kind < 0 || kind >= icons.length) return null;
        return iconCache.computeIfAbsent(kind, k -> {
            byte[] image = icons[k];
            if (image.length < 16 + 0x20 + 1024 || !ascii(image, 0, 4).equals("RGCN")) return null;
            // The RAHC chunk at 16 gives where its pixels start, counted from 8 bytes in.
            int pixels = 16 + 8 + (int) u32(image, 16 + 0x1C);
            if (pixels + 1024 > image.length) return null;
            int palette = 32 * Math.min(2, paletteIndex[k] & 0xFF);
            int[] colours = new int[16];
            for (int i = 1; i < 16; ++i) {
                int c = u16(iconPalettes, palette + 2 * i);
                colours[i] = 0xFF000000 | scale(c & 31) << 16 | scale(c >> 5 & 31) << 8 | scale(c >> 10 & 31);
            }
            List<int[]> frames = new ArrayList<>();
            for (int frame = 0; frame < 2; ++frame) {
                int[] argb = new int[32 * 32];
                for (int tile = 0; tile < 16; ++tile) {
                    int tx = tile % 4 * 8, ty = tile / 4 * 8;
                    for (int b = 0; b < 32; ++b) {
                        int value = image[pixels + frame * 512 + tile * 32 + b] & 0xFF;
                        int x = tx + b % 4 * 2, y = ty + b / 4;
                        argb[y * 32 + x] = colours[value & 15];
                        argb[y * 32 + x + 1] = colours[value >> 4];
                    }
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
                    int kind = read(at++);
                    if (kind == 0) return -1;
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

        private int read(long at) throws IOException {
            file.seek(at);
            return file.read();
        }

        /** The whole of file [id], by the allocation table. */
        byte[] file(int id) throws IOException {
            byte[] entry = bytes(table + 8L * id, 8);
            return bytes(u32(entry, 0), (int) (u32(entry, 4) - u32(entry, 0)));
        }

        /** The files inside the NARC archive at [path], or null. */
        byte[][] narc(String path) throws IOException {
            int id = find(path);
            if (id < 0) return null;
            byte[] data = file(id);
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
     * The games' message files: every entry's place and every character are XORed with running keys. Some
     * entries (trainer names) are packed after a 0xF100 mark: 9-bit characters, 15 bits to each word.
     */
    private static final class Messages {
        static int[] unpack(int[] chars) {
            if (chars.length == 0 || chars[0] != 0xF100) return chars;
            int[] out = new int[chars.length * 15 / 9 + 1];
            int count = 0, bits = 0, held = 0;
            for (int i = 1; i < chars.length; ++i) {
                held |= (chars[i] & 0x7FFF) << bits;
                bits += 15;
                while (bits >= 9) {
                    int c = held & 0x1FF;
                    held >>>= 9;
                    bits -= 9;
                    if (c == 0x1FF) return java.util.Arrays.copyOf(out, count);
                    out[count++] = c;
                }
            }
            return java.util.Arrays.copyOf(out, count);
        }

        static String[] read(byte[] data) {
            if (data.length < 4) return null;
            int count = u16(data, 0), key = u16(data, 2) * 0x2FD & 0xFFFF;
            if (count == 0 || 4 + 8L * count > data.length) return null;
            String[] out = new String[count];
            for (int i = 0; i < count; ++i) {
                long k = key * (i + 1) & 0xFFFF, k32 = k | k << 16;
                long at = u32(data, 4 + 8 * i) ^ k32, length = u32(data, 8 + 8 * i) ^ k32;
                if (at + 2 * length > data.length || length > 1000) return null;
                int ck = 0x91BD3 * (i + 1) & 0xFFFF;
                int[] chars = new int[(int) length];
                for (int j = 0; j < length; ++j) {
                    chars[j] = u16(data, (int) at + 2 * j) ^ ck;
                    ck = ck + 0x493D & 0xFFFF;
                }
                out[i] = text(unpack(chars));
            }
            return out;
        }
    }

    // --- text: the Western character set the DS games share ---

    private static String text(byte[] bytes, int off, int max) {
        int[] chars = new int[max];
        for (int i = 0; i < max; ++i) chars[i] = u16(bytes, off + 2 * i);
        return text(chars).trim();
    }

    private static final String PUNCTUATION = "!?,.…·/‘’“”„«»()♂♀+-*#=&~:;";

    private static String text(int[] chars) {
        StringBuilder out = new StringBuilder();
        for (int c : chars) {
            if (c == 0xFFFF) break;
            if (c >= 0x121 && c <= 0x12A) out.append((char) ('0' + c - 0x121));
            else if (c >= 0x12B && c <= 0x144) out.append((char) ('A' + c - 0x12B));
            else if (c >= 0x145 && c <= 0x15E) out.append((char) ('a' + c - 0x145));
            else if (c >= 0x1AB && c < 0x1AB + PUNCTUATION.length()) out.append(PUNCTUATION.charAt(c - 0x1AB));
            else if (c == 0x188) out.append('é');
            else if (c == 0x1DE) out.append(' ');
            else out.append('?');
        }
        return out.toString();
    }

    private static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) | (long) (b[off + 1] & 0xFF) << 8 | (long) (b[off + 2] & 0xFF) << 16
                | (long) (b[off + 3] & 0xFF) << 24);
    }
}
