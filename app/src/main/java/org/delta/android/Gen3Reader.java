package org.delta.android;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The player's game in the third-generation GBA games: Ruby, Sapphire, Emerald, FireRed, LeafGreen
 * (Western releases), and games built on them, by decompilation or by editing the cartridge.
 *
 * What the cartridge holds (names, species data, icons, the map, where things are in memory) is worked
 * out once by {@link Gen3Data} and kept in the game's data pack; this class reads the running game's
 * memory with it. Records are encrypted and shuffled by the documented Gen 3 format, and each must pass
 * the game's own checksum, so a wrong address shows nothing rather than nonsense.
 */
final class Gen3Reader extends GameInfo {
    private static final int MON_SIZE = 100;

    // Substruct order by personality % 24: G(rowth)=0, A(ttacks)=1, E(Vs)=2, M(isc)=3.
    private static final String[] ORDER = {
            "GAEM", "GAME", "GEAM", "GEMA", "GMAE", "GMEA", "AGEM", "AGME", "AEGM", "AEMG", "AMGE", "AMEG",
            "EGAM", "EGMA", "EAGM", "EAMG", "EMGA", "EMAG", "MGAE", "MGEA", "MAGE", "MAEG", "MEGA", "MEAG"};

    private final File rom, packFile;
    private Gen3Data data;
    private boolean loaded;
    private int[] nationalToSpecies;
    private String[] dexNames;
    private final java.util.Map<Integer, Icon> iconCache = new java.util.HashMap<>();

    private Gen3Reader(File rom, File packFile) {
        this.rom = rom;
        this.packFile = packFile;
    }

    /**
     * From the cartridge header only: Game Freak's own header at 0x100 (a version from 1 to 5 and the name
     * "pokemon ... version"), which FireRed, LeafGreen, Emerald and games built on them have, or the game
     * code of Ruby and Sapphire, which have none. Japanese releases use another alphabet and are not read.
     */
    static GameInfo detect(byte[] header, File rom, File packFile) {
        if ((char) header[0xAF] == 'J') return null;
        String family = ascii(header, 0xAC, 3);
        if (family.equals("AXV") || family.equals("AXP")) return new Gen3Reader(rom, packFile);
        long version = Gen3Data.u32(header, 0x100);
        String name = ascii(header, 0x108, 7);
        if (version >= 1 && version <= 5 && name.equals("pokemon")) return new Gen3Reader(rom, packFile);
        return null;
    }

    private boolean building;

    /**
     * The game's data, from its pack. Reads run on the emulator's worker, so the pack is read (or, the first
     * time, built) on a thread of its own, and until it is ready the screens show what they show for an
     * unreadable game.
     */
    private synchronized Gen3Data data() {
        if (loaded) return data;
        if (!building) {
            building = true;
            Thread thread = new Thread(() -> {
                Gen3Data built = GamePacks.gen3(rom, packFile);
                synchronized (Gen3Reader.this) {
                    finish(built);
                }
            }, "game-data");
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.setDaemon(true);
            thread.start();
        }
        return data;
    }

    private void finish(Gen3Data found) {
        data = found;
        loaded = true;
        if (data != null) index();
    }

    private void index() {
        if (data.national == null) return;
        // Games with more species than the dex the save keeps still number them all.
        int highest = Math.max(data.dexCount, 0);
        for (int kind = 1; kind < data.national.length; ++kind) {
            if (data.national[kind] <= 2000) highest = Math.max(highest, data.national[kind]);
        }
        nationalToSpecies = new int[highest + 1];
        dexNames = new String[highest + 1];
        for (int kind = 1; kind < data.national.length; ++kind) {
            int n = data.national[kind];
            if (n < 1 || n > highest || nationalToSpecies[n] != 0) continue;
            nationalToSpecies[n] = kind;
            dexNames[n] = name(data.species, kind, null);
        }
    }

    private long address(int which) {
        Gen3Data found = data();
        return found == null ? 0 : found.ram[which];
    }

    @Override Team team(Memory memory) {
        long party = address(Gen3Data.PARTY), count = address(Gen3Data.PARTY_COUNT);
        if (party == 0 || count == 0) return unreadable();
        byte[] counted = memory.read(count, 1);
        if (counted == null) return unreadable();
        int size = counted[0] & 0xFF;
        if (size == 0) return noTeam();
        if (size > PARTY_SIZE) return unreadable();
        byte[] raw = memory.read(party, size * MON_SIZE);
        if (raw == null) return unreadable();
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            Member member = decode(raw, i * MON_SIZE, false);
            // A wrong address fails the game's own checksum.
            if (member == null) return members.isEmpty() ? unreadable() : new Team(members, null);
            members.add(member);
        }
        return new Team(members, null);
    }

    @Override Trainer trainer(Memory memory) {
        Gen3Data d = data();
        if (d == null || d.flags < 0) return null;
        String location = null;
        long mapHeader = d.ram[Gen3Data.MAP_HEADER];
        byte[] header = mapHeader == 0 ? null : memory.read(mapHeader + 0x14, 1);
        if (header != null && d.places != null) location = name(d.places, (header[0] & 0xFF) - d.firstSection, null);
        long[] blocks = blocks(memory);
        if (blocks == null) return new Trainer(null, location, -1, -1, 8, null);
        long one = blocks[0], two = blocks[1];
        byte[] second = memory.read(two, 0x12);
        byte[] money = memory.read(one + d.money, 4);
        byte[] badges = memory.read(one + d.flags + d.badgeFlag / 8, 2);
        if (second == null || money == null || badges == null) return new Trainer(null, location, -1, -1, 8, null);
        long cash = Gen3Data.u32(money, 0);
        if (d.key >= 0) {
            byte[] key = memory.read(two + d.key, 4);
            if (key == null) return new Trainer(null, location, -1, -1, 8, null);
            cash ^= Gen3Data.u32(key, 0);
        }
        int bits = Gen3Data.u16(badges, 0) >> (d.badgeFlag % 8) & 0xFF;
        String name = Gen3Data.text(second, 0, 7);
        int hours = Gen3Data.u16(second, 0x0E), minutes = second[0x10] & 0xFF;
        // A pointer read in the middle of a reload shows nonsense: keep only what looks real.
        boolean sane = cash <= 999999 && minutes < 60 && hours <= 999;
        Trainer found = sane ? new Trainer(name.isEmpty() ? null : name, location, cash, Integer.bitCount(bits), 8, time(hours, minutes))
                : new Trainer(null, location, -1, -1, 8, null);
        if (d.badges != null) found = found.withBadges(d.badges);
        return d.kantoMap == null && d.hoennMap == null || mapHeader == 0 ? found : found.with(map(memory, one, second[8] != 0));
    }

    /** The two save blocks' addresses, through their pointers where the game moves them; null when unreadable. */
    private long[] blocks(Memory memory) {
        Gen3Data d = data();
        if (d == null) return null;
        long first = d.ram[Gen3Data.SAVE_BLOCK_1], second = d.ram[Gen3Data.SAVE_BLOCK_2];
        if (first == 0 || second == 0) return null;
        if (!d.pointers) return new long[] {first, second};
        byte[] a = memory.read(first, 4), b = memory.read(second, 4);
        if (a == null || b == null) return null;
        long one = Gen3Data.u32(a, 0), two = Gen3Data.u32(b, 0);
        return Gen3Data.inRam(one) && Gen3Data.inRam(two) ? new long[] {one, two} : null;
    }

    // --- the bag, the dex, the boxes and the battle ---

    /** The pockets, quantities unmasked with the low half of the save's key (all but Ruby and Sapphire). */
    @Override List<Pocket> bag(Memory memory) {
        Gen3Data d = data();
        if (d == null || d.pocketNames == null || d.items == null) return null;
        long[] blocks = blocks(memory);
        if (blocks == null) return null;
        int key = 0;
        if (d.key >= 0) {
            byte[] read = memory.read(blocks[1] + d.key, 4);
            if (read == null) return null;
            key = Gen3Data.u16(read, 0);
        }
        List<Pocket> out = new ArrayList<>();
        for (int p = 0; p < d.pocketNames.length; ++p) {
            byte[] raw = memory.read(blocks[0] + d.pocketOffsets[p], 4 * d.pocketSizes[p]);
            if (raw == null) return null;
            List<Item> items = new ArrayList<>();
            for (int s = 0; s < d.pocketSizes[p]; ++s) {
                int id = Gen3Data.u16(raw, 4 * s), count = Gen3Data.u16(raw, 4 * s + 2) ^ key;
                if (id == 0) continue;
                // A save block read mid-reload holds nonsense: show nothing rather than that.
                if (id >= d.items.length || count > 999) return null;
                items.add(new Item(name(d.items, id, "Item " + id), Math.max(count, 1)));
            }
            out.add(new Pocket(d.pocketNames[p], items));
        }
        return out;
    }

    /** The second save block's dex flags (pret's struct Pokedex): owned at +0x10, seen at +0x44. */
    @Override Dex dex(Memory memory) {
        Gen3Data d = data();
        if (d == null || d.dex < 0 || d.dexCount <= 0) return null;
        long[] blocks = blocks(memory);
        if (blocks == null) return null;
        int bytes = (d.dexCount + 7) / 8;
        byte[] owned = memory.read(blocks[1] + d.dex + 0x10, bytes), seenFlags = memory.read(blocks[1] + d.dex + 0x44, bytes);
        if (owned == null || seenFlags == null) return null;
        java.util.BitSet seen = new java.util.BitSet(), caught = new java.util.BitSet();
        for (int n = 1; n <= d.dexCount; ++n) {
            int bit = n - 1;
            if ((owned[bit >> 3] >> (bit & 7) & 1) != 0) caught.set(n);
            if ((seenFlags[bit >> 3] >> (bit & 7) & 1) != 0) seen.set(n);
        }
        return new Dex(d.dexCount, seen, caught, dexNames == null ? null : dexNames.clone(),
                d.regional == null ? null : d.regional.clone());
    }

    private static final int BOXES = 14, BOX_SLOTS = 30, BOX_MON = 80, BOX_NAMES = 0x8344, BOX_NAME = 9;

    /** pret's struct PokemonStorage: the current box, then 14 boxes of 30 BoxPokemon at +4, then their names. */
    @Override List<Box> boxes(Memory memory) {
        Gen3Data d = data();
        long at = d == null ? 0 : d.ram[Gen3Data.STORAGE];
        if (at == 0) return null;
        if (d.pointers) {
            byte[] read = memory.read(at, 4);
            if (read == null) return null;
            at = Gen3Data.u32(read, 0);
            if (!Gen3Data.inRam(at)) return null;
        }
        byte[] raw = memory.read(at, BOX_NAMES + BOXES * BOX_NAME);
        if (raw == null) return null;
        List<Box> out = new ArrayList<>();
        for (int b = 0; b < BOXES; ++b) {
            List<Member> members = new ArrayList<>();
            for (int s = 0; s < BOX_SLOTS; ++s) {
                // Empty slots, like damaged ones, fail the checksum and are left out.
                Member member = decode(raw, 4 + (b * BOX_SLOTS + s) * BOX_MON, true);
                if (member != null) members.add(member);
            }
            String name = Gen3Data.text(raw, BOX_NAMES + b * BOX_NAME, BOX_NAME - 1);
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
        Gen3Data d = data();
        if (d == null || d.inBattle < 0) return null;
        long main = d.ram[Gen3Data.MAIN], typeFlags = d.ram[Gen3Data.BATTLE_TYPE], battlersAt = d.ram[Gen3Data.BATTLERS],
                monsAt = d.ram[Gen3Data.BATTLE_MONS];
        if (main == 0 || typeFlags == 0 || battlersAt == 0 || monsAt == 0) return null;
        byte[] inBattle = memory.read(main + d.inBattle, 1);
        byte[] flags = memory.read(typeFlags, 4), count = memory.read(battlersAt, 1);
        if (inBattle == null || flags == null || count == null || (inBattle[0] & 0x02) == 0) return null;
        long type = Gen3Data.u32(flags, 0);
        int battlers = count[0] & 0xFF;
        if (type == 0 || (battlers != 2 && battlers != 4)) return null;
        byte[] mons = memory.read(monsAt, battlers * BATTLE_MON);
        if (mons == null) return null;
        List<Member> foes = new ArrayList<>();
        for (int b = 1; b < battlers; b += 2) {
            Member foe = battleMon(mons, b * BATTLE_MON);
            if (foe != null) foes.add(foe);
        }
        return foes.isEmpty() ? null : new Battle((type & TRAINER_BATTLE) == 0, foes);
    }

    /** One struct BattlePokemon (pret's include/pokemon.h): the live HP, level, moves, types and status. */
    private Member battleMon(byte[] raw, int off) {
        Gen3Data d = data();
        int kind = Gen3Data.u16(raw, off), level = raw[off + 0x2A] & 0xFF, hp = Gen3Data.u16(raw, off + 0x28),
                maxHp = Gen3Data.u16(raw, off + 0x2C);
        if (kind == 0 || kind >= d.eggSpecies || level < 1 || level > 100 || maxHp == 0 || hp > maxHp) return null;
        int ups = raw[off + 0x3B] & 0xFF;
        List<Move> known = new ArrayList<>();
        for (int m = 0; m < 4; ++m) {
            int move = Gen3Data.u16(raw, off + 0x0C + m * 2);
            if (move != 0) known.add(move(move, raw[off + 0x24 + m] & 0xFF, ups >> (2 * m) & 3));
        }
        String kindName = name(d.species, kind, "No. " + kind), nickname = Gen3Data.text(raw, off + 0x30, 10);
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, maxHp, false,
                status(Gen3Data.u32(raw, off + 0x4C)), known, gender(kind, Gen3Data.u32(raw, off + 0x48)),
                types(TYPES, raw[off + 0x21] & 0xFF, raw[off + 0x22] & 0xFF), icon(kind));
    }

    // --- the road ahead: gym leaders, the Elite Four and the champion ---

    /**
     * The bosses by trainer number (pret's include/constants/opponents.h), in the order the game expects:
     * the leaders, each gym's region map section, the Elite Four, the champion's variants (FireRed and
     * LeafGreen: by the player's starter, 0 Bulbasaur, 1 Squirtle, 2 Charmander; the rival takes the one
     * strong against it) and the league's section. Then the starter variable and rival's name in the
     * first save block (-1 if none). Known only for the original games; see {@link Gen3Data#road}.
     */
    private record Road(int[] leaders, int[] gyms, int[] elite, int[] champions, int league, int starterVar, int rivalName) {}

    private static final Road KANTO_ROAD = new Road(new int[] {414, 415, 416, 417, 418, 420, 419, 350},
            new int[] {0x5A, 0x5B, 0x5D, 0x5E, 0x5F, 0x62, 0x60, 0x59}, new int[] {410, 411, 412, 413},
            new int[] {440, 439, 438}, 0x61, 0x1000 + 2 * 0x31, 0x3A4C);
    // In Ruby and Sapphire trainer 272 is the eighth leader and 335 the champion; Emerald swaps who they are.
    private static final Road HOENN_ROAD = new Road(new int[] {265, 266, 267, 268, 269, 270, 271, 272},
            new int[] {10, 2, 9, 3, 7, 11, 13, 14}, new int[] {261, 262, 263, 264}, new int[] {335}, 15, -1, -1);
    private static final int TRAINER_FLAGS = 0x500, FLAG_BYTES = 0x120;

    private Road road() {
        Gen3Data d = data();
        if (d == null || d.road == null) return null;
        return d.road.equals("kanto") ? KANTO_ROAD : HOENN_ROAD;
    }

    /** Leaders beaten by their badges; the Elite Four and champion by their trainer flags or the game's end. */
    @Override Guide guide(Memory memory) {
        Road road = road();
        if (road == null) return null;
        Gen3Data d = data();
        long[] blocks = blocks(memory);
        if (blocks == null || d.bossIds == null) return null;
        byte[] flags = memory.read(blocks[0] + d.flags, FLAG_BYTES);
        if (flags == null) return null;
        int starter = -1;
        String rival = null;
        if (road.starterVar >= 0) {
            byte[] value = memory.read(blocks[0] + road.starterVar, 2), name = memory.read(blocks[0] + road.rivalName, 8);
            if (value != null) starter = Gen3Data.u16(value, 0);
            if (name != null) rival = Gen3Data.text(name, 0, 8);
        }
        boolean clear = flag(flags, d.clearFlag);
        List<Boss> bosses = new ArrayList<>();
        for (int i = 0; i < road.leaders.length; ++i) {
            bosses.add(boss("Gym " + (i + 1), road.leaders[i], road.gyms[i], null, flag(flags, d.badgeFlag + i)));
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
        Gen3Data d = data();
        String place = d.places == null ? null : name(d.places, section - d.firstSection, null);
        int at = 0;
        for (int b = 0; b < d.bossIds.length; ++b) {
            int size = d.bossTeams[at];
            if (d.bossIds[b] == id) {
                List<Member> team = new ArrayList<>();
                for (int i = 0; i < size; ++i) {
                    int m = at + 1 + 6 * i, kind = d.bossTeams[m], level = d.bossTeams[m + 1];
                    List<Move> known = new ArrayList<>();
                    for (int k = 0; k < 4; ++k) {
                        int move = d.bossTeams[m + 2 + k];
                        if (move == 0) continue;
                        int pp = d.basePp != null && move < d.basePp.length ? d.basePp[move] & 0xFF : 0;
                        known.add(move(move, pp, 0));
                    }
                    String kindName = name(d.species, kind, "No. " + kind);
                    team.add(new Member(kindName, kindName, level, 0, 0, false, null, known, null, speciesTypes(kind), icon(kind)));
                }
                String trainer = d.bossNames == null || b >= d.bossNames.length ? null : d.bossNames[b];
                return new Boss(title, name != null ? name : trainer == null || trainer.isEmpty() ? null : trainer, place, team, beaten);
            }
            at += 1 + 6 * size;
        }
        return new Boss(title, name, place, List.of(), beaten);
    }

    private static boolean flag(byte[] flags, int id) {
        return id >= 0 && id / 8 < flags.length && (flags[id / 8] >> (id % 8) & 1) != 0;
    }

    @Override Icon speciesIcon(int national) {
        data();
        return nationalToSpecies == null || national < 1 || national >= nationalToSpecies.length ? null : icon(nationalToSpecies[national]);
    }

    /**
     * The region map with the player on it: gMapHeader's section (+0x14) and map type (+0x17), the size of
     * its layout (the pointer at +0, width and height at +0 and +4), and the player's place in the first
     * save block (+0 and +2).
     */
    private WorldMap map(Memory memory, long block1, boolean female) {
        Gen3Data d = data();
        byte[] header = memory.read(d.ram[Gen3Data.MAP_HEADER], 0x18);
        byte[] position = memory.read(block1, 4);
        if (header == null || position == null) return null;
        byte[] layout = memory.read(Gen3Data.u32(header, 0), 8);
        int width = layout == null ? 0 : (int) Gen3Data.u32(layout, 0), height = layout == null ? 0 : (int) Gen3Data.u32(layout, 4);
        if (width > 1000 || height > 1000) width = height = 0;
        int section = header[0x14] & 0xFF, type = header[0x17] & 0xFF;
        short x = (short) Gen3Data.u16(position, 0), y = (short) Gen3Data.u16(position, 2);
        return d.kantoMap != null ? d.kantoMap.draw(section, type, x, y, width, height, female)
                : d.hoennMap.draw(section, type, x, y, width, height, female);
    }

    /**
     * A party member (100 bytes) or, when [boxed], a boxed one (the first 80): boxed members keep no live
     * stats, so their level comes from their experience, their HP is shown as unknown (0 of 0).
     */
    private Member decode(byte[] raw, int off, boolean boxed) {
        Gen3Data d = data();
        if (d == null) return null;
        long personality = Gen3Data.u32(raw, off), otId = Gen3Data.u32(raw, off + 4);
        int stored = Gen3Data.u16(raw, off + 28);
        long key = personality ^ otId;
        byte[] block = new byte[48];
        int sum = 0;
        for (int i = 0; i < 12; ++i) {
            long word = (Gen3Data.u32(raw, off + 0x20 + i * 4) ^ key) & 0xFFFFFFFFL;
            for (int b = 0; b < 4; ++b) block[i * 4 + b] = (byte) (word >>> (8 * b));
            sum = (sum + (int) (word & 0xFFFF) + (int) (word >>> 16)) & 0xFFFF;
        }
        if (stored == 0 || sum != stored) return null;
        String order = ORDER[(int) (personality % 24)];
        int growth = order.indexOf('G') * 12, attacks = order.indexOf('A') * 12, misc = order.indexOf('M') * 12;

        int kind = Gen3Data.u16(block, growth);
        if (kind == 0 || boxed && kind >= Math.max(d.speciesCount, d.eggSpecies + 1)) return null;
        int level = boxed ? level(kind, Gen3Data.u32(block, growth + 4)) : raw[off + 84] & 0xFF;
        int hp = boxed ? 0 : Gen3Data.u16(raw, off + 86), maxHp = boxed ? 0 : Gen3Data.u16(raw, off + 88);
        if (!boxed && (level < 1 || level > 100 || maxHp == 0 || hp > maxHp)) return null;
        boolean egg = kind == d.eggSpecies || (Gen3Data.u32(block, misc + 4) & 0x40000000L) != 0;

        List<Move> known = new ArrayList<>();
        if (!egg) {
            int ups = block[growth + 8] & 0xFF;
            for (int m = 0; m < 4; ++m) {
                int move = Gen3Data.u16(block, attacks + m * 2);
                if (move != 0) known.add(move(move, block[attacks + 8 + m] & 0xFF, ups >> (2 * m) & 3));
            }
        }
        String kindName = egg ? "Egg" : name(d.species, kind, "No. " + kind);
        String nickname = egg ? kindName : Gen3Data.text(raw, off + 8, 10);
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, maxHp, egg,
                boxed ? null : status(Gen3Data.u32(raw, off + 80)), known, egg ? null : gender(kind, personality),
                egg ? List.of() : speciesTypes(kind), icon(egg ? d.eggSpecies : kind));
    }

    private List<String> speciesTypes(int kind) {
        Gen3Data d = data();
        if (d.stats == null || kind < 0 || (kind + 1) * Gen3Data.STATS_SIZE > d.stats.length) return List.of();
        return types(TYPES, d.stats[kind * Gen3Data.STATS_SIZE + 6] & 0xFF, d.stats[kind * Gen3Data.STATS_SIZE + 7] & 0xFF);
    }

    private Move move(int move, int pp, int ups) {
        Gen3Data d = data();
        int base = d.basePp != null && move < d.basePp.length ? d.basePp[move] & 0xFF : 0;
        return new Move(name(d.moves, move, "Move " + move), pp, maxPp(base, ups));
    }

    /** The low byte of the personality against the species' share of females, as the games do. */
    private String gender(int kind, long personality) {
        Gen3Data d = data();
        if (d.stats == null || kind < 0 || (kind + 1) * Gen3Data.STATS_SIZE > d.stats.length) return null;
        int ratio = d.stats[kind * Gen3Data.STATS_SIZE + 16] & 0xFF;
        return ratio == 255 ? null : ratio == 254 ? "♀" : ratio == 0 ? "♂" : (personality & 0xFF) < ratio ? "♀" : "♂";
    }

    /** The level [experience] reaches at the species' growth rate (base stats +0x13), or -1 when not known. */
    private int level(int kind, long experience) {
        Gen3Data d = data();
        if (d.stats == null || d.experience == null || kind < 0 || (kind + 1) * Gen3Data.STATS_SIZE > d.stats.length) return -1;
        int rate = d.stats[kind * Gen3Data.STATS_SIZE + 0x13] & 0xFF;
        if (rate >= Gen3Data.GROWTH_RATES) return -1;
        int level = 1;
        while (level < 100 && d.experience[rate * 101 + level + 1] <= experience) ++level;
        return level;
    }

    /** Both 32x32 frames of a species' icon, 4 bits a pixel in 8x8 tiles, colour 0 clear. */
    private synchronized Icon icon(int kind) {
        Gen3Data d = data();
        if (d == null || d.iconPixels == null || d.iconPalettes == null || d.iconPaletteIndex == null || kind < 0
                || (kind + 1) * Gen3Data.ICON_BYTES > d.iconPixels.length || kind >= d.iconPaletteIndex.length) return null;
        return iconCache.computeIfAbsent(kind, k -> {
            int base = k * Gen3Data.ICON_BYTES;
            boolean blank = true;
            for (int i = 0; i < Gen3Data.ICON_BYTES && blank; ++i) blank = d.iconPixels[base + i] == 0;
            if (blank) return null;
            int palettes = d.iconPalettes.length / 32, palette = 32 * Math.min(palettes - 1, d.iconPaletteIndex[k] & 0xFF);
            int[] colours = new int[16];
            for (int i = 1; i < 16; ++i) colours[i] = Gen3Data.argb(Gen3Data.u16(d.iconPalettes, palette + 2 * i));
            List<int[]> frames = new ArrayList<>();
            for (int frame = 0; frame < 2; ++frame) {
                int[] argb = new int[32 * 32];
                for (int tile = 0; tile < 16; ++tile) {
                    int tx = tile % 4 * 8, ty = tile / 4 * 8;
                    for (int b = 0; b < 32; ++b) {
                        int value = d.iconPixels[base + frame * 512 + tile * 32 + b] & 0xFF;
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
}
