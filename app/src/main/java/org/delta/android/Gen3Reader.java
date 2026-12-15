package org.delta.android;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The team in the third-generation GBA games: Ruby, Sapphire, Emerald, FireRed, LeafGreen (Western
 * releases), and ROM hacks that keep their memory layout.
 *
 * Addresses: pret's pokeruby / pokefirered / pokeemerald symbol files. Records are encrypted and
 * shuffled by the documented Gen 3 format, and each must pass the game's own checksum, so a wrong
 * address shows nothing rather than nonsense. Names are read from the player's ROM.
 */
final class Gen3Reader extends GameInfo {
    private static final int MON_SIZE = 100;
    private static final int SPECIES_NAME = 11, MOVE_NAME = 13;
    private static final int SPECIES_EGG = 412;
    private static final long ROM = 0x08000000L;

    // Substruct order by personality % 24: G(rowth)=0, A(ttacks)=1, E(Vs)=2, M(isc)=3.
    private static final String[] ORDER = {
            "GAEM", "GAME", "GEAM", "GEMA", "GMAE", "GMEA", "AGEM", "AGME", "AEGM", "AEMG", "AMGE", "AMEG",
            "EGAM", "EGMA", "EAGM", "EAMG", "EMGA", "EMAG", "MGAE", "MGEA", "MAGE", "MAEG", "MEGA", "MEAG"};

    private final long party, count;
    private final Player player;
    private final File rom;
    private String[] species, moves, places;
    private KantoMap regionMap;
    private HoennMap hoennMap;
    private boolean namesLoaded;

    /**
     * Where the rest of the player's details live, from pret's symbol files and save-block layouts:
     * gMapHeader (its region map section at +0x14), the two save blocks (through pointers in FireRed,
     * LeafGreen and Emerald, which move them around; fixed in Ruby and Sapphire), money and its XOR key,
     * the event flags and the first badge flag. Ruby and Sapphire name their sections in an 8-byte table
     * from section 0; FireRed and LeafGreen in a pointer list from Kanto's first section, 0x58.
     */
    private record Player(long mapHeader, long block1, long block2, boolean pointers, int money, int key,
                          int flags, int badge, String firstPlace, int placeStride, int firstSection,
                          long storage, Bag bag, Fight fight, boolean kanto) {}

    /** The bag's pockets in the game's order: their names, offsets in the first save block and slot counts. */
    private record Bag(String[] names, int[] offsets, int[] sizes) {}

    /**
     * Where a battle lives: gMain (with its inBattle bit, 0x02 of the byte at [inBattle]), gBattleTypeFlags,
     * gBattlersCount and gBattleMons.
     */
    private record Fight(long main, int inBattle, long typeFlags, long count, long mons) {}

    private static final String[] KANTO_POCKETS = {"Items", "Key Items", "Balls", "TMs & HMs", "Berries"};
    private static final String[] HOENN_POCKETS = {"Items", "Balls", "TMs & HMs", "Berries", "Key Items"};

    // Pocket offsets and sizes: pret's SaveBlock1 in each game's include/global.h.
    private static final Player FIRERED = new Player(0x02036DFCL, 0x03005008L, 0x0300500CL, true,
            0x290, 0xF20, 0xEE0, 0x820, "PALLET TOWN", 4, 0x58, 0x03005010L,
            new Bag(KANTO_POCKETS, new int[] {0x310, 0x3B8, 0x430, 0x464, 0x54C}, new int[] {42, 30, 13, 58, 43}),
            new Fight(0x030030F0L, 0x439, 0x02022B4CL, 0x02023BCCL, 0x02023BE4L), true);
    private static final Player EMERALD = new Player(0x02037318L, 0x03005D8CL, 0x03005D90L, true,
            0x490, 0xAC, 0x1270, 0x867, "LITTLEROOT TOWN", 8, 0, 0x03005D94L,
            new Bag(HOENN_POCKETS, new int[] {0x560, 0x650, 0x690, 0x790, 0x5D8}, new int[] {30, 16, 64, 46, 30}),
            new Fight(0x030022C0L, 0x439, 0x02022FECL, 0x0202406CL, 0x02024084L), false);
    // Ruby and Sapphire keep the save blocks and the boxes (gPokemonStorage) at fixed places.
    private static final Player RUBY = new Player(0x0202E828L, 0x02025734L, 0x02024EA4L, false,
            0x490, -1, 0x1220, 0x807, "LITTLEROOT TOWN", 8, 0, 0x020300A0L,
            new Bag(HOENN_POCKETS, new int[] {0x560, 0x600, 0x640, 0x740, 0x5B0}, new int[] {20, 16, 64, 46, 20}),
            new Fight(0x03001770L, 0x43D, 0x020239F8L, 0x02024A68L, 0x02024A80L), false);

    private Gen3Reader(File rom, long party, long count, Player player) {
        this.rom = rom;
        this.party = party;
        this.count = count;
        this.player = player;
    }

    /** By the game code at 0xAC. Japanese releases use another alphabet and are not read. */
    static GameInfo detect(byte[] header, File rom) {
        String family = ascii(header, 0xAC, 3);
        char region = (char) header[0xAF];
        if ("EDFIS".indexOf(region) < 0) return null;
        // gPlayerParty and gPlayerPartyCount. US: pret's .sym files. Europe: Ruby and Sapphire sit
        // 0x10 later; the others match the US.
        return switch (family) {
            // The player's details are read only where their addresses are known (US Ruby and Sapphire).
            case "AXV", "AXP" -> region == 'E'
                    ? new Gen3Reader(rom, 0x03004360L, 0x03004350L, RUBY)
                    : new Gen3Reader(rom, 0x03004370L, 0x03004360L, null);
            case "BPE" -> new Gen3Reader(rom, 0x020244ECL, 0x020244E9L, EMERALD);
            case "BPR", "BPG" -> new Gen3Reader(rom, 0x02024284L, 0x02024029L, FIRERED);
            default -> null;
        };
    }

    @Override Team team(Memory memory) {
        byte[] counted = memory.read(count, 1);
        if (counted == null) return unreadable();
        int size = counted[0] & 0xFF;
        if (size == 0) return noTeam();
        if (size > PARTY_SIZE) return unreadable();
        byte[] raw = memory.read(party, size * MON_SIZE);
        if (raw == null) return unreadable();
        loadNames();
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            Member member = decode(raw, i * MON_SIZE, false);
            // A wrong address (a hack that moved its memory) fails the game's own checksum.
            if (member == null) return members.isEmpty() ? unreadable() : new Team(members, null);
            members.add(member);
        }
        return new Team(members, null);
    }

    @Override Trainer trainer(Memory memory) {
        if (player == null) return null;
        loadNames();
        String location = null;
        byte[] header = memory.read(player.mapHeader + 0x14, 1);
        if (header != null && places != null) location = name(places, (header[0] & 0xFF) - player.firstSection, null);
        long[] blocks = blocks(memory);
        if (blocks == null) return new Trainer(null, location, -1, -1, 8, null);
        long one = blocks[0], two = blocks[1];
        byte[] second = memory.read(two, 0x12);
        byte[] money = memory.read(one + player.money, 4);
        byte[] badges = memory.read(one + player.flags + player.badge / 8, 2);
        if (second == null || money == null || badges == null) return new Trainer(null, location, -1, -1, 8, null);
        long cash = u32(money, 0);
        if (player.key >= 0) {
            byte[] key = memory.read(two + player.key, 4);
            if (key == null) return new Trainer(null, location, -1, -1, 8, null);
            cash ^= u32(key, 0);
        }
        int bits = u16(badges, 0) >> (player.badge % 8) & 0xFF;
        String name = text(second, 0, 7);
        int hours = u16(second, 0x0E), minutes = second[0x10] & 0xFF;
        // A pointer read in the middle of a reload shows nonsense: keep only what looks real.
        boolean sane = cash <= 999999 && minutes < 60 && hours <= 999;
        Trainer found = sane ? new Trainer(name.isEmpty() ? null : name, location, cash, Integer.bitCount(bits), 8, time(hours, minutes))
                : new Trainer(null, location, -1, -1, 8, null);
        if (badgeArt != null) found = found.withBadges(badgeArt);
        return regionMap == null && hoennMap == null ? found : found.with(map(memory, one, second[8] != 0));
    }

    /** The two save blocks' addresses, through their pointers where the game moves them; null when unreadable. */
    private long[] blocks(Memory memory) {
        if (!player.pointers) return new long[] {player.block1, player.block2};
        byte[] a = memory.read(player.block1, 4), b = memory.read(player.block2, 4);
        if (a == null || b == null) return null;
        long one = u32(a, 0), two = u32(b, 0);
        return inRam(one) && inRam(two) ? new long[] {one, two} : null;
    }

    /** Whether [address] is in the GBA's work RAM (EWRAM or IWRAM), where the game keeps its data. */
    private static boolean inRam(long address) {
        long area = address >>> 24;
        return area == 2 || area == 3;
    }

    // --- the bag, the dex, the boxes and the battle ---

    /** The pockets, quantities unmasked with the low half of the save's key (FireRed, LeafGreen, Emerald). */
    @Override List<Pocket> bag(Memory memory) {
        if (player == null) return null;
        loadNames();
        long[] blocks = blocks(memory);
        if (blocks == null || itemNames == null) return null;
        int key = 0;
        if (player.key >= 0) {
            byte[] read = memory.read(blocks[1] + player.key, 4);
            if (read == null) return null;
            key = u16(read, 0);
        }
        Bag bag = player.bag;
        List<Pocket> out = new ArrayList<>();
        for (int p = 0; p < bag.names.length; ++p) {
            byte[] raw = memory.read(blocks[0] + bag.offsets[p], 4 * bag.sizes[p]);
            if (raw == null) return null;
            List<Item> items = new ArrayList<>();
            for (int s = 0; s < bag.sizes[p]; ++s) {
                int id = u16(raw, 4 * s), count = u16(raw, 4 * s + 2) ^ key;
                if (id == 0) continue;
                // A save block read mid-reload holds nonsense: show nothing rather than that.
                if (id >= itemNames.length || count > 999) return null;
                items.add(new Item(name(itemNames, id, "Item " + id), Math.max(count, 1)));
            }
            out.add(new Pocket(bag.names[p], items));
        }
        return out;
    }

    private static final int NATIONAL = 386, DEX_OWNED = 0x28, DEX_SEEN = 0x5C, DEX_BYTES = 52;

    /** The second save block's dex flags (pret's struct Pokedex at +0x18): owned at +0x10, seen at +0x44. */
    @Override Dex dex(Memory memory) {
        if (player == null) return null;
        loadNames();
        long[] blocks = blocks(memory);
        if (blocks == null) return null;
        byte[] flags = memory.read(blocks[1] + DEX_OWNED, DEX_SEEN - DEX_OWNED + DEX_BYTES);
        if (flags == null) return null;
        java.util.BitSet seen = new java.util.BitSet(), caught = new java.util.BitSet();
        for (int n = 1; n <= NATIONAL; ++n) {
            int bit = n - 1;
            if ((flags[bit >> 3] >> (bit & 7) & 1) != 0) caught.set(n);
            if ((flags[DEX_SEEN - DEX_OWNED + (bit >> 3)] >> (bit & 7) & 1) != 0) seen.set(n);
        }
        int[] regional = player.kanto ? KANTO_ORDER : hoennOrder;
        return new Dex(NATIONAL, seen, caught, dexNames == null ? null : dexNames.clone(),
                regional == null ? null : regional.clone());
    }

    private static final int[] KANTO_ORDER = new int[151];
    static { for (int i = 0; i < 151; ++i) KANTO_ORDER[i] = i + 1; }

    private static final int BOXES = 14, BOX_SLOTS = 30, BOX_MON = 80, BOX_NAMES = 0x8344, BOX_NAME = 9;

    /** pret's struct PokemonStorage: the current box, then 14 boxes of 30 BoxPokemon at +4, then their names. */
    @Override List<Box> boxes(Memory memory) {
        if (player == null) return null;
        long at = player.storage;
        if (player.pointers) {
            byte[] read = memory.read(at, 4);
            if (read == null) return null;
            at = u32(read, 0);
            if (!inRam(at)) return null;
        }
        byte[] raw = memory.read(at, BOX_NAMES + BOXES * BOX_NAME);
        if (raw == null) return null;
        loadNames();
        List<Box> out = new ArrayList<>();
        for (int b = 0; b < BOXES; ++b) {
            List<Member> members = new ArrayList<>();
            for (int s = 0; s < BOX_SLOTS; ++s) {
                // Empty slots, like damaged ones, fail the checksum and are left out.
                Member member = decode(raw, 4 + (b * BOX_SLOTS + s) * BOX_MON, true);
                if (member != null) members.add(member);
            }
            String name = text(raw, BOX_NAMES + b * BOX_NAME, BOX_NAME - 1);
            out.add(new Box(name.isEmpty() ? "Box " + (b + 1) : name, members));
        }
        return out;
    }

    private static final int BATTLE_MON = 0x58, TRAINER_BATTLE = 0x08;

    /**
     * The foes' gBattleMons entries while gMain's inBattle bit is set. Battlers 1 and 3 stand on the
     * opposing side in every battle but link ones.
     */
    @Override Battle battle(Memory memory) {
        Fight fight = player == null ? null : player.fight;
        if (fight == null) return null;
        byte[] main = memory.read(fight.main + fight.inBattle, 1);
        byte[] flags = memory.read(fight.typeFlags, 4), count = memory.read(fight.count, 1);
        if (main == null || flags == null || count == null || (main[0] & 0x02) == 0) return null;
        long type = u32(flags, 0);
        int battlers = count[0] & 0xFF;
        if (type == 0 || (battlers != 2 && battlers != 4)) return null;
        byte[] mons = memory.read(fight.mons, battlers * BATTLE_MON);
        if (mons == null) return null;
        loadNames();
        List<Member> foes = new ArrayList<>();
        for (int b = 1; b < battlers; b += 2) {
            Member foe = battleMon(mons, b * BATTLE_MON);
            if (foe != null) foes.add(foe);
        }
        return foes.isEmpty() ? null : new Battle((type & TRAINER_BATTLE) == 0, foes);
    }

    /** One struct BattlePokemon (pret's include/pokemon.h): the live HP, level, moves, types and status. */
    private Member battleMon(byte[] raw, int off) {
        int kind = u16(raw, off), level = raw[off + 0x2A] & 0xFF, hp = u16(raw, off + 0x28), maxHp = u16(raw, off + 0x2C);
        if (kind == 0 || kind >= SPECIES_EGG || level < 1 || level > 100 || maxHp == 0 || hp > maxHp) return null;
        int ups = raw[off + 0x3B] & 0xFF;
        List<Move> known = new ArrayList<>();
        for (int m = 0; m < 4; ++m) {
            int move = u16(raw, off + 0x0C + m * 2);
            if (move != 0) known.add(move(move, raw[off + 0x24 + m] & 0xFF, ups >> (2 * m) & 3));
        }
        String kindName = name(species, kind, "No. " + kind), nickname = text(raw, off + 0x30, 10);
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, maxHp, false,
                status(u32(raw, off + 0x4C)), known, gender(kind, u32(raw, off + 0x48)),
                types(TYPES, raw[off + 0x21] & 0xFF, raw[off + 0x22] & 0xFF), icon(kind));
    }

    // --- the road ahead: gym leaders, the Elite Four and the champion ---

    /**
     * The bosses by trainer number (pret's include/constants/opponents.h), in the order the game expects:
     * the leaders, each gym's region map section, the Elite Four, the champion's variants (FireRed and
     * LeafGreen: by the player's starter, 0 Bulbasaur, 1 Squirtle, 2 Charmander; the rival takes the one
     * strong against it) and the league's section. Then the flags and save-block places to judge progress:
     * the game-clear flag, and the starter variable and rival's name in the first save block (-1 if none).
     */
    private record Road(int[] leaders, int[] gyms, int[] elite, int[] champions, int league, int clearFlag,
                        int starterVar, int rivalName) {}

    private static final Road KANTO_ROAD = new Road(new int[] {414, 415, 416, 417, 418, 420, 419, 350},
            new int[] {0x5A, 0x5B, 0x5D, 0x5E, 0x5F, 0x62, 0x60, 0x59}, new int[] {410, 411, 412, 413},
            new int[] {440, 439, 438}, 0x61, 0x82C, 0x1000 + 2 * 0x31, 0x3A4C);
    // In Ruby and Sapphire trainer 272 is the eighth leader and 335 the champion; Emerald swaps who they are.
    private static final Road HOENN_ROAD = new Road(new int[] {265, 266, 267, 268, 269, 270, 271, 272},
            new int[] {10, 2, 9, 3, 7, 11, 13, 14}, new int[] {261, 262, 263, 264}, new int[] {335}, 15, 0x864, -1, -1);
    private static final Road RUBY_ROAD = new Road(HOENN_ROAD.leaders, HOENN_ROAD.gyms, HOENN_ROAD.elite,
            HOENN_ROAD.champions, 15, 0x804, -1, -1);
    private static final int TRAINER_FLAGS = 0x500, FLAG_BYTES = 0x120;

    /** A boss as the ROM sets them up: the name in the trainer table and the team with its moves. */
    private record Fighter(String name, List<Member> team) {}

    private java.util.Map<Integer, Fighter> fighters;

    private Road road() {
        return player == FIRERED ? KANTO_ROAD : player == EMERALD ? HOENN_ROAD : player == RUBY ? RUBY_ROAD : null;
    }

    /** Leaders beaten by their badges; the Elite Four and champion by their trainer flags or the game's end. */
    @Override Guide guide(Memory memory) {
        Road road = road();
        if (road == null) return null;
        loadNames();
        long[] blocks = blocks(memory);
        if (fighters == null || blocks == null) return null;
        byte[] flags = memory.read(blocks[0] + player.flags, FLAG_BYTES);
        if (flags == null) return null;
        int starter = -1;
        String rival = null;
        if (road.starterVar >= 0) {
            byte[] value = memory.read(blocks[0] + road.starterVar, 2), name = memory.read(blocks[0] + road.rivalName, 8);
            if (value != null) starter = u16(value, 0);
            if (name != null) rival = text(name, 0, 8);
        }
        boolean clear = flag(flags, road.clearFlag);
        List<Boss> bosses = new ArrayList<>();
        for (int i = 0; i < road.leaders.length; ++i) {
            bosses.add(boss("Gym " + (i + 1), road.leaders[i], road.gyms[i], null, flag(flags, player.badge + i)));
        }
        for (int id : road.elite) bosses.add(boss("Elite Four", id, road.league, null, clear || flag(flags, TRAINER_FLAGS + id)));
        boolean champion = clear;
        for (int id : road.champions) champion |= flag(flags, TRAINER_FLAGS + id);
        int id = starter >= 0 && starter < road.champions.length ? road.champions[starter] : road.champions[road.champions.length - 1];
        bosses.add(boss("Champion", id, road.league, rival == null || rival.isEmpty() ? null : rival, champion));
        int next = -1;
        for (int i = 0; i < bosses.size() && next < 0; ++i) if (!bosses.get(i).beaten()) next = i;
        return new Guide(bosses, next);
    }

    private Boss boss(String title, int id, int section, String name, boolean beaten) {
        Fighter fighter = fighters.get(id);
        String place = places == null ? null : name(places, section - player.firstSection, null);
        if (fighter == null) return new Boss(title, name, place, List.of(), beaten);
        return new Boss(title, name != null ? name : fighter.name.isEmpty() ? null : fighter.name, place, fighter.team, beaten);
    }

    private static boolean flag(byte[] flags, int id) {
        return id >= 0 && id / 8 < flags.length && (flags[id / 8] >> (id % 8) & 1) != 0;
    }

    private static final int TRAINER_SIZE = 40, LEARNSET_FIRST = 1 << 9 | 33;

    /** Each boss's name and team, read once from the trainer table; null when the table is not found. */
    private java.util.Map<Integer, Fighter> findFighters(byte[] image, Road road) {
        if (road == null) return null;
        int needed = 0;
        for (int[] ids : new int[][] {road.leaders, road.elite, road.champions}) for (int id : ids) needed = Math.max(needed, id);
        int table = findTrainers(image, needed), learnsets = findLearnsets(image);
        if (table < 0) return null;
        java.util.Map<Integer, Fighter> out = new java.util.HashMap<>();
        for (int[] ids : new int[][] {road.leaders, road.elite, road.champions}) {
            for (int id : ids) {
                Fighter fighter = fighter(image, table + TRAINER_SIZE * id, learnsets);
                if (fighter != null) out.put(id, fighter);
            }
        }
        return out;
    }

    /**
     * pret's struct Trainer (40 bytes): party flags (bit 0 its own moves, bit 1 held items), the name at +4,
     * the party size at +0x20 and its pointer at +0x24. Members are 8 bytes (level at +2, species at +4),
     * 16 with their own moves (at +6, or +8 after a held item).
     */
    private Fighter fighter(byte[] image, int entry, int learnsets) {
        int flags = image[entry] & 0xFF, size = image[entry + 0x20] & 0xFF;
        if (!pointer(image, entry + 0x24) || size == 0 || size > PARTY_SIZE) return null;
        int party = (int) (u32(image, entry + 0x24) - ROM), stride = (flags & 1) != 0 ? 16 : 8;
        if (party + stride * size > image.length) return null;
        List<Member> team = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            int at = party + stride * i, level = image[at + 2] & 0xFF, kind = u16(image, at + 4);
            if (kind == 0 || kind >= SPECIES_EGG || level < 1 || level > 100) return null;
            int[] ids = new int[4];
            if ((flags & 1) != 0) {
                for (int m = 0; m < 4; ++m) ids[m] = u16(image, at + ((flags & 2) != 0 ? 8 : 6) + 2 * m);
            } else {
                ids = defaultMoves(image, learnsets, kind, level);
            }
            List<Move> known = new ArrayList<>();
            for (int move : ids) {
                if (move == 0) continue;
                int pp = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
                known.add(move(move, pp, 0));
            }
            String kindName = name(species, kind, "No. " + kind);
            List<String> types = stats != null && kind < SPECIES_COUNT
                    ? types(TYPES, stats[kind * STATS_SIZE + 6] & 0xFF, stats[kind * STATS_SIZE + 7] & 0xFF) : List.of();
            team.add(new Member(kindName, kindName, level, 0, 0, false, null, known, null, types, icon(kind)));
        }
        return new Fighter(text(image, entry + 4, 12), team);
    }

    /**
     * The moves a member has when its trainer gives none, as the game works them out: each level-up move
     * up to its level in turn, skipping ones it knows, the oldest giving way once it knows four. Learnsets
     * are u16 lists (level << 9 | move) ending in 0xFFFF.
     */
    private static int[] defaultMoves(byte[] image, int learnsets, int kind, int level) {
        int[] out = new int[4];
        if (learnsets < 0) return out;
        int list = (int) (u32(image, learnsets + 4 * kind) - ROM), known = 0;
        for (int at = list; at >= 0 && at + 2 <= image.length; at += 2) {
            int entry = u16(image, at);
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

    /**
     * gTrainers: an empty entry 0, then entries that each look like a trainer (party flags up to 3, a
     * terminated name, up to six members behind a ROM pointer), at least to the highest number needed.
     */
    private static int findTrainers(byte[] image, int needed) {
        for (int at = 0; at + TRAINER_SIZE * (needed + 1) <= image.length; at += 4) {
            if (u32(image, at) != 0 || image[at + 0x20] != 0 || u32(image, at + 0x24) != 0) continue;
            boolean ok = true;
            for (int i = 1; i <= needed && ok; ++i) ok = trainerLike(image, at + TRAINER_SIZE * i);
            if (ok) return at;
        }
        return -1;
    }

    private static boolean trainerLike(byte[] image, int entry) {
        int size = image[entry + 0x20] & 0xFF;
        return (image[entry] & 0xFF) <= 3 && size <= PARTY_SIZE && (size == 0 || pointer(image, entry + 0x24))
                && terminated(image, entry + 4, 12);
    }

    /**
     * gLevelUpLearnsets: a pointer per species, entry 0 the same as entry 1, whose list starts with Tackle
     * at level 1; every entry must point into the ROM. -1 when not found.
     */
    private static int findLearnsets(byte[] image) {
        for (int at = 0; at + 4 * SPECIES_EGG <= image.length; at += 4) {
            if (!pointer(image, at) || u32(image, at) != u32(image, at + 4) || u16(image, (int) (u32(image, at) - ROM)) != LEARNSET_FIRST) continue;
            boolean ok = true;
            for (int k = 2; k < SPECIES_EGG && ok; ++k) ok = pointer(image, at + 4 * k);
            if (ok) return at;
        }
        return -1;
    }

    @Override Icon speciesIcon(int national) {
        loadNames();
        return nationalToSpecies == null || national < 1 || national > NATIONAL ? null : icon(nationalToSpecies[national]);
    }

    /**
     * The region map with the player on it: gMapHeader's section (+0x14) and map type (+0x17), the size of
     * its layout (the pointer at +0, width and height at +0 and +4), and the player's place in the first
     * save block (+0 and +2).
     */
    private WorldMap map(Memory memory, long block1, boolean female) {
        byte[] header = memory.read(player.mapHeader, 0x18);
        byte[] position = memory.read(block1, 4);
        if (header == null || position == null) return null;
        byte[] layout = memory.read(u32(header, 0), 8);
        int width = layout == null ? 0 : (int) u32(layout, 0), height = layout == null ? 0 : (int) u32(layout, 4);
        if (width > 1000 || height > 1000) width = height = 0;
        int section = header[0x14] & 0xFF, type = header[0x17] & 0xFF;
        short x = (short) u16(position, 0), y = (short) u16(position, 2);
        return regionMap != null ? regionMap.draw(section, type, x, y, width, height, female)
                : hoennMap.draw(section, type, x, y, width, height, female);
    }

    /**
     * A party member (100 bytes) or, when [boxed], a boxed one (the first 80): boxed members keep no live
     * stats, so their level comes from their experience, their HP is shown as unknown (0 of 0).
     */
    private Member decode(byte[] raw, int off, boolean boxed) {
        long personality = u32(raw, off), otId = u32(raw, off + 4);
        int stored = u16(raw, off + 28);
        long key = personality ^ otId;
        byte[] block = new byte[48];
        int sum = 0;
        for (int i = 0; i < 12; ++i) {
            long word = (u32(raw, off + 0x20 + i * 4) ^ key) & 0xFFFFFFFFL;
            for (int b = 0; b < 4; ++b) block[i * 4 + b] = (byte) (word >>> (8 * b));
            sum = (sum + (int) (word & 0xFFFF) + (int) (word >>> 16)) & 0xFFFF;
        }
        if (stored == 0 || sum != stored) return null;
        String order = ORDER[(int) (personality % 24)];
        int growth = order.indexOf('G') * 12, attacks = order.indexOf('A') * 12, misc = order.indexOf('M') * 12;

        int kind = u16(block, growth);
        if (kind == 0 || boxed && kind > SPECIES_EGG) return null;
        int level = boxed ? level(kind, u32(block, growth + 4)) : raw[off + 84] & 0xFF;
        int hp = boxed ? 0 : u16(raw, off + 86), maxHp = boxed ? 0 : u16(raw, off + 88);
        if (!boxed && (level < 1 || level > 100 || maxHp == 0 || hp > maxHp)) return null;
        boolean egg = kind == SPECIES_EGG || (u32(block, misc + 4) & 0x40000000L) != 0;

        List<Move> known = new ArrayList<>();
        if (!egg) {
            int ups = block[growth + 8] & 0xFF;
            for (int m = 0; m < 4; ++m) {
                int move = u16(block, attacks + m * 2);
                if (move != 0) known.add(move(move, block[attacks + 8 + m] & 0xFF, ups >> (2 * m) & 3));
            }
        }
        String kindName = egg ? "Egg" : name(species, kind, "No. " + kind);
        String nickname = egg ? kindName : text(raw, off + 8, 10);
        List<String> types = !egg && stats != null && kind < SPECIES_COUNT
                ? types(TYPES, stats[kind * STATS_SIZE + 6] & 0xFF, stats[kind * STATS_SIZE + 7] & 0xFF) : List.of();
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, maxHp, egg,
                boxed ? null : status(u32(raw, off + 80)), known, egg ? null : gender(kind, personality), types,
                icon(egg ? SPECIES_EGG : kind));
    }

    private Move move(int move, int pp, int ups) {
        int base = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
        return new Move(name(moves, move, "Move " + move), pp, maxPp(base, ups));
    }

    /** The low byte of the personality against the species' share of females, as the games do. */
    private String gender(int kind, long personality) {
        if (stats == null || kind >= SPECIES_COUNT) return null;
        int ratio = stats[kind * STATS_SIZE + 16] & 0xFF;
        return ratio == 255 ? null : ratio == 254 ? "♀" : ratio == 0 ? "♂" : (personality & 0xFF) < ratio ? "♀" : "♂";
    }

    /** The level [experience] reaches at the species' growth rate (base stats +0x13), or -1 when not known. */
    private int level(int kind, long experience) {
        if (stats == null || experienceTable == null || kind >= SPECIES_COUNT) return -1;
        int rate = stats[kind * STATS_SIZE + 0x13] & 0xFF;
        if (rate >= GROWTH_RATES) return -1;
        int level = 1;
        while (level < 100 && experienceTable[rate * 101 + level + 1] <= experience) ++level;
        return level;
    }

    // --- party icons, decoded from the player's own cartridge; EOS ships no game art ---

    private static final int SPECIES_COUNT = 440, STATS_SIZE = 28, ICON_PALETTE_TAG = 56000, ICON_BYTES = 1024;
    // Copied out of the ROM image, which is then let go: about half a megabyte in all.
    private byte[][] iconPixels;
    private byte[] iconPalettes, paletteIndex, stats, basePp;
    private final java.util.Map<Integer, Icon> iconCache = new java.util.HashMap<>();

    private void keepArt(byte[] rom) {
        int[] found = findArt(rom);
        int icons = found[0], palettes = found[1], table = found[2];
        if (table >= 0) stats = java.util.Arrays.copyOfRange(rom, table, table + STATS_SIZE * SPECIES_COUNT);
        basePp = findBasePp(rom);
        if (icons < 0 || palettes < 0 || palettes + 96 > rom.length) return;
        iconPalettes = java.util.Arrays.copyOfRange(rom, palettes, palettes + 96);
        paletteIndex = java.util.Arrays.copyOfRange(rom, icons + 4 * SPECIES_COUNT, icons + 5 * SPECIES_COUNT);
        iconPixels = new byte[SPECIES_COUNT][];
        for (int k = 0; k < SPECIES_COUNT; ++k) {
            int at = (int) (u32(rom, icons + 4 * k) - ROM);
            if (at >= 0 && at + ICON_BYTES <= rom.length) iconPixels[k] = java.util.Arrays.copyOfRange(rom, at, at + ICON_BYTES);
        }
    }

    /**
     * Finds gMonIconTable (followed by gMonIconPaletteIndices), the icon palettes and the base stats, by
     * their shape rather than fixed addresses, so other revisions and hacks that keep them are found too.
     * Returns { icons, palettes, stats } as file offsets, -1 where not found.
     */
    private static int[] findArt(byte[] rom) {
        int length = rom.length, icons = -1, palettes = -1, stats = -1;
        for (int at = 0; at + SPECIES_COUNT * 5 <= length && icons < 0; at += 4) {
            if (!pointer(rom, at) || !pointer(rom, at + 4 * (SPECIES_COUNT - 1))) continue;
            boolean found = true;
            for (int i = 0; i < SPECIES_COUNT && found; ++i) {
                found = pointer(rom, at + 4 * i) && (rom[at + 4 * SPECIES_COUNT + i] & 0xFF) <= 2;
            }
            if (found) icons = at;
        }
        // gMonIconPaletteTable: { palette, tag } with tags 56000, 56001, 56002.
        for (int at = 0; at + 24 <= length && palettes < 0; at += 4) {
            if (u16(rom, at + 4) == ICON_PALETTE_TAG && u16(rom, at + 12) == ICON_PALETTE_TAG + 1
                    && u16(rom, at + 20) == ICON_PALETTE_TAG + 2 && pointer(rom, at)) {
                palettes = (int) (u32(rom, at) - ROM);
            }
        }
        // Base stats: an empty entry 0, then the first species' 45/49/49/45/65/65.
        byte[] first = {45, 49, 49, 45, 65, 65};
        for (int at = STATS_SIZE; at + STATS_SIZE * SPECIES_COUNT <= length && stats < 0; at += 4) {
            boolean match = true;
            for (int i = 0; i < first.length && match; ++i) match = rom[at + i] == first[i];
            for (int i = 1; i <= STATS_SIZE && match; ++i) match = rom[at - i] == 0;
            if (match) stats = at - STATS_SIZE;
        }
        return new int[] {icons, palettes, stats};
    }

    private static final int MOVE_SIZE = 12, MOVE_COUNT = 355;

    /**
     * Each move's base PP, from gBattleMoves: 12-byte entries, an empty entry 0, then the first two moves
     * (power 40, Normal, 100%, 35 PP; power 50, Fighting, 100%, 25 PP). Null when not found.
     */
    private static byte[] findBasePp(byte[] rom) {
        byte[] first = {40, 0, 100, 35}, second = {50, 1, 100, 25};
        for (int at = 0; at + MOVE_SIZE * MOVE_COUNT <= rom.length; at += 4) {
            if (!matches(rom, at + MOVE_SIZE + 1, first) || !matches(rom, at + 2 * MOVE_SIZE + 1, second)) continue;
            boolean empty = true;
            for (int i = 0; i < 8 && empty; ++i) empty = rom[at + i] == 0;
            if (!empty) continue;
            byte[] out = new byte[MOVE_COUNT];
            for (int m = 0; m < MOVE_COUNT; ++m) out[m] = rom[at + m * MOVE_SIZE + 4];
            return out;
        }
        return null;
    }

    private static boolean pointer(byte[] rom, int at) {
        long value = u32(rom, at);
        return value >= ROM && value < ROM + rom.length;
    }

    /** Both 32x32 frames of a species' icon, 4 bits a pixel in 8x8 tiles, colour 0 clear. */
    private synchronized Icon icon(int kind) {
        if (iconPixels == null || kind < 0 || kind >= SPECIES_COUNT || iconPixels[kind] == null) return null;
        return iconCache.computeIfAbsent(kind, k -> {
            byte[] image = iconPixels[k];
            int pixels = 0, palette = 32 * Math.min(2, paletteIndex[k] & 0xFF);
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

    // --- the item names, dex order, experience curves and badges, also from the cartridge ---

    private static final int ITEM_SIZE = 44, ITEM_NAME = 14, SPECIES_ENTRIES = 411, HOENN = 202, GROWTH_RATES = 6;
    private String[] itemNames, dexNames;
    private int[] nationalToSpecies, hoennOrder;
    private long[] experienceTable;
    private List<Icon> badgeArt;

    private void keepTables(byte[] image) {
        itemNames = findItems(image);
        int[] national = findNational(image);
        if (national != null) {
            nationalToSpecies = new int[NATIONAL + 1];
            dexNames = new String[NATIONAL + 1];
            for (int kind = 1; kind < national.length; ++kind) {
                int n = national[kind];
                if (n < 1 || n > NATIONAL || nationalToSpecies[n] != 0) continue;
                nationalToSpecies[n] = kind;
                dexNames[n] = name(species, kind, null);
            }
        }
        if (player != null && !player.kanto) hoennOrder = findHoennOrder(image);
        experienceTable = findExperience(image);
        if (player == FIRERED || player == EMERALD) badgeArt = findBadges(image, player.kanto);
        fighters = findFighters(image, road());
    }

    /**
     * gItems: 44-byte entries, the name (14 bytes) first and the item's own number at +14: entry 0 is
     * unnamed, entry 1 the first ball. Read on while each entry's name ends inside its 14 bytes.
     */
    private static String[] findItems(byte[] image) {
        byte[] first = encode("MASTER BALL");
        for (int at = ITEM_SIZE; at + ITEM_SIZE * 2 <= image.length; at += 4) {
            if (!matches(image, at, first) || u16(image, at + ITEM_NAME) != 1 || u16(image, at - ITEM_SIZE + ITEM_NAME) != 0) continue;
            List<String> out = new ArrayList<>();
            for (int e = at - ITEM_SIZE; e + ITEM_SIZE <= image.length && out.size() < 1000 && terminated(image, e, ITEM_NAME); e += ITEM_SIZE) {
                out.add(text(image, e, ITEM_NAME));
            }
            return out.toArray(new String[0]);
        }
        return null;
    }

    private static boolean terminated(byte[] image, int at, int length) {
        for (int i = 0; i < length; ++i) if ((image[at + i] & 0xFF) == 0xFF) return true;
        return false;
    }

    /**
     * The national number of each species by its internal number (sSpeciesToNationalPokedexNum, from
     * species 1): it runs 1, 2, ... 251 before the third generation's own order begins. Index 0 unused.
     */
    private static int[] findNational(byte[] image) {
        for (int at = 0; at + 2 * SPECIES_ENTRIES <= image.length; at += 2) {
            if (u16(image, at) != 1 || u16(image, at + 2) != 2 || !runs(image, at, 1, 251)) continue;
            int[] out = new int[SPECIES_ENTRIES + 1];
            java.util.BitSet found = new java.util.BitSet();
            for (int kind = 1; kind <= SPECIES_ENTRIES; ++kind) found.set(out[kind] = u16(image, at + 2 * (kind - 1)));
            if (found.nextClearBit(1) > NATIONAL) return out;
        }
        return null;
    }

    /** gHoennToNationalOrder: the regional dex as national numbers, beginning 252 to 289; null if not found. */
    private static int[] findHoennOrder(byte[] image) {
        for (int at = 0; at + 2 * HOENN <= image.length; at += 2) {
            if (u16(image, at) != 252 || u16(image, at + 2) != 253 || !runs(image, at, 252, 38)) continue;
            int[] out = new int[HOENN];
            java.util.BitSet found = new java.util.BitSet();
            for (int i = 0; i < HOENN; ++i) found.set(out[i] = u16(image, at + 2 * i));
            if (found.cardinality() == HOENN && found.length() <= NATIONAL + 1 && !found.get(0)) return out;
        }
        return null;
    }

    /** Whether [count] u16 values at [at] count up from [first]. */
    private static boolean runs(byte[] image, int at, int first, int count) {
        for (int i = 0; i < count; ++i) if (u16(image, at + 2 * i) != first + i) return false;
        return true;
    }

    /**
     * gExperienceTables: for each growth rate, the experience at levels 0 to 100; the first rate's
     * is the level cubed (0, 1, 8, 27, ...).
     */
    private static long[] findExperience(byte[] image) {
        int length = GROWTH_RATES * 101;
        for (int at = 0; at + 4 * length <= image.length; at += 4) {
            boolean cubes = true;
            for (int level = 0; level <= 10 && cubes; ++level) cubes = u32(image, at + 4 * level) == (long) level * level * level;
            if (!cubes) continue;
            long[] out = new long[length];
            for (int i = 0; i < length; ++i) out[i] = u32(image, at + 4 * i);
            return out;
        }
        return null;
    }

    private static final int SHEET = 0x400, BADGE_PALETTES = 0xE0;

    /**
     * The trainer card's badges, as FireRed, LeafGreen and Emerald keep them (pret's trainer_card.c): the
     * Hoenn and then the Kanto sheet, each 1 KB of tiles LZ77-compressed, side by side, and their two
     * palettes 0xE0 and 0xC0 before the first, with five more of the card's palettes between. Badge i is
     * tiles 2i and 2i + 1 over 2i + 16 and 2i + 17 of its sheet. Taken only when exactly one such pair has
     * real colours there and the game's code points at its palettes and at the sheet used.
     */
    private static List<Icon> findBadges(byte[] image, boolean kanto) {
        List<int[]> pairs = new ArrayList<>();
        for (int at = BADGE_PALETTES; at + 4 <= image.length; at += 4) {
            if (u32(image, at) != (SHEET << 8 | 0x10)) continue;
            int[] end = new int[1];
            if (lz77(image, at, end) == null) continue;
            int next = end[0] + 3 & ~3;
            if (next + 4 > image.length || u32(image, next) != (SHEET << 8 | 0x10) || lz77(image, next, end) == null) continue;
            if (colours(image, at - BADGE_PALETTES, 7 * 16)) pairs.add(new int[] {at, next});
        }
        java.util.Set<Long> wanted = new java.util.HashSet<>();
        for (int[] pair : pairs) {
            wanted.add(ROM + pair[0] - BADGE_PALETTES);
            wanted.add(ROM + pair[0] - BADGE_PALETTES + 32);
            wanted.add(ROM + pair[kanto ? 1 : 0]);
        }
        java.util.Set<Long> pointed = new java.util.HashSet<>();
        for (int at = 0; at + 4 <= image.length && !wanted.isEmpty(); at += 4) {
            long value = u32(image, at);
            if (wanted.contains(value)) pointed.add(value);
        }
        int[] chosen = null;
        for (int[] pair : pairs) {
            int palettes = pair[0] - BADGE_PALETTES, sheet = pair[kanto ? 1 : 0];
            if (!pointed.contains(ROM + palettes) || !pointed.contains(ROM + palettes + 32) || !pointed.contains(ROM + sheet)) continue;
            if (chosen != null) return null;
            chosen = new int[] {sheet, palettes + (kanto ? 32 : 0)};
        }
        return chosen == null ? null : badges(lz77(image, chosen[0], new int[1]), image, chosen[1]);
    }

    /** Whether [count] colours at [at] are all GBA colours (the top bit clear). */
    private static boolean colours(byte[] image, int at, int count) {
        if (at < 0 || at + 2 * count > image.length) return false;
        for (int i = 0; i < count; ++i) if ((u16(image, at + 2 * i) & 0x8000) != 0) return false;
        return true;
    }

    /** The eight 16x16 badges of a 128x16 sheet, colour 0 clear; null if any is blank. */
    private static List<Icon> badges(byte[] sheet, byte[] image, int palette) {
        int[] colours = new int[16];
        for (int i = 1; i < 16; ++i) colours[i] = argb(u16(image, palette + 2 * i));
        List<Icon> out = new ArrayList<>();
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
            out.add(new Icon(16, 16, List.of(pixels)));
        }
        return out;
    }

    private static int argb(int c) {
        return 0xFF000000 | scale(c & 31) << 16 | scale(c >> 5 & 31) << 8 | scale(c >> 10 & 31);
    }

    /**
     * The BIOS's LZ77 format: a 0x10 byte and the 24-bit size, then groups of eight blocks led by a flag
     * byte, each a literal byte or a 2-byte back-reference. Null when the data is not that; [end] gets
     * where it stops.
     */
    private static byte[] lz77(byte[] image, int at, int[] end) {
        int size = (int) (u32(image, at) >>> 8), p = at + 4, n = 0;
        if ((image[at] & 0xFF) != 0x10 || size == 0 || size > 0x10000) return null;
        byte[] out = new byte[size];
        while (n < size) {
            if (p >= image.length) return null;
            int flags = image[p++] & 0xFF;
            for (int bit = 0; bit < 8 && n < size; ++bit) {
                if ((flags & 0x80 >> bit) == 0) {
                    if (p >= image.length) return null;
                    out[n++] = image[p++];
                    continue;
                }
                if (p + 1 >= image.length) return null;
                int count = ((image[p] & 0xFF) >> 4) + 3, distance = ((image[p] & 15) << 8 | image[p + 1] & 0xFF) + 1;
                p += 2;
                if (distance > n) return null;
                for (int i = 0; i < count && n < size; ++i, ++n) out[n] = out[n - distance];
            }
        }
        end[0] = p;
        return out;
    }

    // --- names, read from the player's own cartridge rather than bundled ---

    private synchronized void loadNames() {
        if (namesLoaded) return;
        namesLoaded = true;
        try {
            if (rom.length() > 32L * 1024 * 1024) return;
            byte[] image = Files.readAllBytes(rom.toPath());
            int speciesAt = fromHeader(image, 0x144, 0xAC), movesAt = fromHeader(image, 0x148, 0xAE);
            if (speciesAt < 0) speciesAt = find(image, SPECIES_NAME, 0xAC);
            if (movesAt < 0) movesAt = find(image, MOVE_NAME, 0xAE);
            if (speciesAt >= 0) species = table(image, speciesAt, SPECIES_NAME, 1000);
            if (movesAt >= 0) moves = table(image, movesAt, MOVE_NAME, 1000);
            keepArt(image);
            keepTables(image);
            int[] placesAt = {-1};
            if (player != null) places = findPlaces(image, player, placesAt);
            // In Ruby, Sapphire and Emerald the names table is also the map's table of sections.
            if (places != null && !player.kanto) hoennMap = HoennMap.find(image, placesAt[0], places.length);
            if (player == FIRERED) regionMap = KantoMap.find(image);
            // The map's own name table sits beside it and is the one the game uses; prefer it.
            if (regionMap != null) places = KantoMap.names(image, regionMap.namesAt, (data, at) -> text(data, at, 20));
        } catch (IOException error) {
            Logs.w("Could not read the game's name tables", error);
        } catch (OutOfMemoryError error) {
            Logs.w("Not enough memory to read the game's name tables");
        }
    }

    /**
     * The names of the region map's sections. The first section's name is found as text, then the table
     * that points to it: pointers 4 bytes apart (FireRed, LeafGreen) or at +4 of 8-byte entries (Ruby,
     * Sapphire, Emerald), read until an entry no longer points into the ROM. [tableAt] gets where it starts.
     */
    private static String[] findPlaces(byte[] image, Player player, int[] tableAt) {
        byte[] first = encode(player.firstPlace);
        for (int at = 0; at + first.length < image.length; ++at) {
            if (!matches(image, at, first)) continue;
            long target = ROM + at;
            int pointerAt = player.placeStride == 4 ? 0 : 4;
            for (int t = 0; t + 8 <= image.length; t += 4) {
                if (u32(image, t + pointerAt) != target) continue;
                List<String> out = new ArrayList<>();
                for (int e = t; e + 8 <= image.length && out.size() < 256 && pointer(image, e + pointerAt); e += player.placeStride) {
                    out.add(text(image, (int) (u32(image, e + pointerAt) - ROM), 20));
                }
                if (out.size() < 16) continue;
                tableAt[0] = t;
                return out.toArray(new String[0]);
            }
        }
        return null;
    }

    private static boolean matches(byte[] image, int at, byte[] text) {
        for (int i = 0; i < text.length; ++i) if (image[at + i] != text[i]) return false;
        return true;
    }

    /** [plain] in the games' character set, with its 0xFF terminator. */
    private static byte[] encode(String plain) {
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

    /**
     * FireRed, LeafGreen, Emerald and the hacks built from their decompilations keep a header at 0x100
     * with pointers to the species names (+0x44) and move names (+0x48). Ruby and Sapphire have none.
     */
    private static int fromHeader(byte[] image, int field, int firstLetter) {
        if (image.length < field + 4) return -1;
        long pointer = u32(image, field) - ROM;
        if (pointer < 0 || pointer >= image.length) return -1;
        int at = (int) pointer;
        int stride = firstLetter == 0xAC ? SPECIES_NAME : MOVE_NAME;
        return (image[at] & 0xFF) == firstLetter && names(image, at, stride, 8) ? at : -1;
    }

    /** Finds a table whose entry 0 starts with [firstLetter] ("?" or "-") and is followed by real names. */
    private static int find(byte[] image, int stride, int firstLetter) {
        for (int at = 0; at + stride * 9 < image.length; ++at) {
            if ((image[at] & 0xFF) != firstLetter) continue;
            if (firstLetter == 0xAC && !questionMarks(image, at)) continue;
            if (firstLetter == 0xAE && (image[at + 1] & 0xFF) != 0xFF) continue;
            if (names(image, at, stride, 8)) return at;
        }
        return -1;
    }

    private static boolean questionMarks(byte[] image, int at) {
        for (int i = 0; i < 10; ++i) if ((image[at + i] & 0xFF) != 0xAC) return false;
        return (image[at + 10] & 0xFF) == 0xFF;
    }

    /** Whether entries 1..[count] at [stride] are each a terminated name of at least two letters. */
    private static boolean names(byte[] image, int at, int stride, int count) {
        for (int i = 1; i <= count; ++i) {
            int start = at + i * stride;
            if (start + stride > image.length) return false;
            int length = 0;
            while (length < stride && (image[start + length] & 0xFF) != 0xFF) {
                if (CHARS[image[start + length] & 0xFF] == 0) return false;
                ++length;
            }
            if (length < 2 || length == stride) return false;
        }
        return true;
    }

    private static String[] table(byte[] image, int at, int stride, int limit) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < limit && at + (i + 1) * stride <= image.length; ++i) {
            out.add(text(image, at + i * stride, stride - 1));
        }
        return out.toArray(new String[0]);
    }

    // --- text: the Western character set (pret's charmap.txt) ---

    private static final char[] CHARS = new char[256];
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

    private static String text(byte[] bytes, int off, int max) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < max && off + i < bytes.length; ++i) {
            int value = bytes[off + i] & 0xFF;
            if (value == 0xFF) break;
            char c = CHARS[value];
            out.append(c == 0 ? '?' : c);
        }
        return out.toString().trim();
    }

    private static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) | (long) (b[off + 1] & 0xFF) << 8 | (long) (b[off + 2] & 0xFF) << 16
                | (long) (b[off + 3] & 0xFF) << 24);
    }
}
