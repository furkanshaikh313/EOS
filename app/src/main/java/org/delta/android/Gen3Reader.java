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
 *
 * A game rebuilt from the decompilation may have none of the original code EOS finds its addresses by. Then
 * the running game is searched instead ({@link #searchLive}): the party by its records' checksums, the
 * second save block by the player's name and number, the cells that point to the save blocks beside it, and
 * the map's header by its shape.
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
    private List<Wild> wild;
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

    /** The address [which] as the cartridge gave it, else as found in the running game (0 for neither). */
    private long address(int which) {
        Gen3Data found = data();
        if (found == null) return 0;
        if (found.ram[which] != 0) return found.ram[which];
        return switch (which) {
            case Gen3Data.PARTY -> liveParty;
            case Gen3Data.SAVE_BLOCK_1 -> liveBlock1;
            case Gen3Data.SAVE_BLOCK_2 -> liveBlock2;
            case Gen3Data.STORAGE -> liveStorage;
            case Gen3Data.MAP_HEADER -> liveMapHeader;
            default -> 0;
        };
    }

    @Override Team team(Memory memory) {
        searchLive(memory);
        long party = address(Gen3Data.PARTY), count = address(Gen3Data.PARTY_COUNT);
        if (party == 0) return unreadable();
        int size = PARTY_SIZE;
        // Found live, the party has no count beside it: it is as long as its records pass their checksums.
        if (count != 0) {
            byte[] counted = memory.read(count, 1);
            if (counted == null) return unreadable();
            size = counted[0] & 0xFF;
            if (size == 0) return noTeam();
            if (size > PARTY_SIZE) return unreadable();
        }
        byte[] raw = memory.read(party, size * MON_SIZE);
        if (raw == null) return unreadable();
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            Member member = decode(raw, i * MON_SIZE, false);
            // A wrong address fails the game's own checksum.
            if (member == null) break;
            members.add(member);
        }
        if (members.isEmpty() && count == 0) {
            // A party found live that no longer reads was a copy, or the game was reset: look again.
            if (++liveMisses >= 3) liveParty = 0;
            return unreadable();
        }
        liveMisses = 0;
        return members.isEmpty() ? unreadable() : new Team(members, null);
    }

    // --- addresses found in the running game ---

    private static final long EWRAM = 0x02000000L, IWRAM = 0x03000000L, LIVE_SEARCH_EVERY = 3_000_000_000L;
    private static final int EWRAM_SIZE = 0x40000, IWRAM_SIZE = 0x8000, COPY_WITHIN = 0x200;
    /** The party, the cells that point to the save blocks and the boxes, and the map's header, found live; 0 until found. */
    private long liveParty, liveBlock1, liveBlock2, liveStorage, liveMapHeader, lastLiveSearch;
    private int liveMisses;
    private String liveLogged;

    /**
     * For a game whose code did not give the addresses: looks for them in the running game, at most every 3
     * seconds until found. The party is a run of up to six 100-byte records that pass the game's checksum. The
     * second save block starts with the player's name, gender and number, the original trainer of the party;
     * the first save block keeps a copy of the party near its start, which tells it from the live one; the cells
     * that point to them lie beside each other in IWRAM, with the boxes' pointer next to them. The map's header
     * is a copy of the cartridge's: four pointers into it, then the music, the layout and a section the game has.
     */
    private synchronized void searchLive(Memory memory) {
        Gen3Data d = data();
        if (d == null) return;
        boolean party = d.ram[Gen3Data.PARTY] == 0 && liveParty == 0, blocks = d.ram[Gen3Data.SAVE_BLOCK_2] == 0 && liveBlock2 == 0;
        boolean header = d.ram[Gen3Data.MAP_HEADER] == 0 && liveMapHeader == 0 && d.places != null;
        if (!party && !blocks && !header) return;
        long now = System.nanoTime();
        if (lastLiveSearch != 0 && now - lastLiveSearch < LIVE_SEARCH_EVERY) return;
        lastLiveSearch = now;
        byte[] ewram = memory.read(EWRAM, EWRAM_SIZE), iwram = memory.read(IWRAM, IWRAM_SIZE);
        if (ewram == null || iwram == null) return;
        List<int[]> runs = new ArrayList<>();
        for (int at = 0; at + MON_SIZE <= ewram.length; at += 4) {
            if (!record(ewram, at) || at >= MON_SIZE && record(ewram, at - MON_SIZE)) continue;
            int length = 1;
            while (length < PARTY_SIZE && at + (length + 1) * MON_SIZE <= ewram.length && record(ewram, at + length * MON_SIZE)) ++length;
            runs.add(new int[] {at, length});
        }
        long block1 = 0, block2 = 0;
        if (blocks || party) {
            long[] found = saveBlocks(ewram, iwram, runs);
            if (found != null) {
                if (blocks) {
                    liveBlock1 = found[0];
                    liveBlock2 = found[1];
                    liveStorage = found[2];
                }
                block1 = found[3];
                block2 = found[4];
            }
        }
        if (party) {
            List<int[]> live = new ArrayList<>();
            for (int[] run : runs) {
                long at = EWRAM + run[0];
                if (block1 != 0 && at >= block1 && at < block1 + COPY_WITHIN) continue;
                if (block2 != 0 && Gen3Data.u32(ewram, run[0] + 4) != Gen3Data.u32(ewram, (int) (block2 - EWRAM) + 0x0A)) continue;
                live.add(run);
            }
            // The live party and the copy in the first save block start with the same member after a save.
            int[] pick = live.size() == 1 ? live.get(0) : null;
            if (pick == null && block1 != 0) {
                for (int[] run : runs) {
                    long at = EWRAM + run[0];
                    if (at < block1 || at >= block1 + COPY_WITHIN) continue;
                    for (int[] other : live) if (Gen3Data.u32(ewram, other[0]) == Gen3Data.u32(ewram, run[0])) pick = other;
                }
            }
            if (pick != null) liveParty = EWRAM + pick[0];
        }
        if (header) liveMapHeader = mapHeader(ewram, d);
        String found = "party " + hex(liveParty) + ", save blocks " + hex(liveBlock1) + " " + hex(liveBlock2)
                + ", boxes " + hex(liveStorage) + ", map header " + hex(liveMapHeader);
        if (!found.equals(liveLogged)) Logs.i("Game data: found live: " + found + " (" + runs.size() + " runs of records)");
        liveLogged = found;
    }

    private static String hex(long value) { return value == 0 ? "none" : Long.toHexString(value); }

    /** Whether a party record that passes the game's checksum, with a level and HP, is at [off]. */
    private static boolean record(byte[] raw, int off) {
        long personality = Gen3Data.u32(raw, off), otId = Gen3Data.u32(raw, off + 4);
        int stored = Gen3Data.u16(raw, off + 28), level = raw[off + 84] & 0xFF;
        int hp = Gen3Data.u16(raw, off + 86), maxHp = Gen3Data.u16(raw, off + 88);
        if (personality == 0 && otId == 0 || stored == 0 || level < 1 || level > 100 || maxHp == 0 || hp > maxHp) return false;
        long key = personality ^ otId;
        int sum = 0;
        for (int i = 0; i < 12; ++i) {
            long word = (Gen3Data.u32(raw, off + 0x20 + i * 4) ^ key) & 0xFFFFFFFFL;
            sum = (sum + (int) (word & 0xFFFF) + (int) (word >>> 16)) & 0xFFFF;
        }
        return sum == stored;
    }

    /**
     * The cells pointing to the first and second save blocks and the boxes, then the two blocks themselves; null
     * when not found. The second block is where a party member's original trainer name and number are, as the
     * player's; the first is the cell beside its cell whose block has a copy of a party near its start.
     */
    private static long[] saveBlocks(byte[] ewram, byte[] iwram, List<int[]> runs) {
        for (int[] run : runs) {
            int member = run[0];
            long trainer = Gen3Data.u32(ewram, member + 4);
            int nameLength = 0;
            while (nameLength < 7 && (ewram[member + 0x14 + nameLength] & 0xFF) != 0xFF) ++nameLength;
            if (nameLength == 0) continue;
            for (int at = 0; at + 0x10 <= ewram.length; at += 4) {
                if (Gen3Data.u32(ewram, at + 0x0A) != trainer || (ewram[at + 8] & 0xFF) > 1) continue;
                boolean same = (ewram[at + nameLength] & 0xFF) == 0xFF;
                for (int i = 0; i < nameLength && same; ++i) same = ewram[at + i] == ewram[member + 0x14 + i];
                if (!same) continue;
                long block2 = EWRAM + at;
                for (int cell = 0; cell + 4 <= iwram.length; cell += 4) {
                    if (Gen3Data.u32(iwram, cell) != block2) continue;
                    long one = 0, oneCell = 0, boxes = 0;
                    for (int near : new int[] {-4, 4, -8, 8}) {
                        int other = cell + near;
                        if (other < 0 || other + 4 > iwram.length) continue;
                        long target = Gen3Data.u32(iwram, other);
                        if (target >>> 24 != 2 || target == block2) continue;
                        boolean copy = false;
                        for (int[] each : runs) {
                            long start = EWRAM + each[0];
                            copy |= start >= target && start < target + COPY_WITHIN;
                        }
                        if (copy && one == 0) {
                            one = target;
                            oneCell = IWRAM + other;
                        } else if (boxes == 0) boxes = IWRAM + other;
                    }
                    if (one != 0) return new long[] {oneCell, IWRAM + cell, boxes, one, block2};
                }
            }
        }
        return null;
    }

    /** The map's header: four pointers into the cartridge, then music and layout numbers, and a section the game names. */
    private static long mapHeader(byte[] ewram, Gen3Data d) {
        long found = 0;
        for (int at = 0; at + 0x1C <= ewram.length; at += 4) {
            boolean pointers = true;
            for (int p = 0; p < 4 && pointers; ++p) {
                long value = Gen3Data.u32(ewram, at + 4 * p);
                pointers = value >= Gen3Data.ROM && value < Gen3Data.ROM + 0x02000000L;
            }
            if (!pointers) continue;
            int music = Gen3Data.u16(ewram, at + 0x10), layout = Gen3Data.u16(ewram, at + 0x12);
            int section = (ewram[at + 0x14] & 0xFF) - d.firstSection, weather = ewram[at + 0x16] & 0xFF, type = ewram[at + 0x17] & 0xFF;
            if (music == 0 || music > 0x1000 || layout == 0 || layout > 0x1000 || section < 0 || section >= d.places.length
                    || weather > 0x20 || type > 9) continue;
            // Only one place in memory may look like it, or it is not known which is the game's own.
            if (found != 0) return 0;
            found = EWRAM + at;
        }
        return found;
    }

    @Override Trainer trainer(Memory memory) {
        Gen3Data d = data();
        if (d == null || d.flags < 0) return null;
        String location = null;
        searchLive(memory);
        long mapHeader = address(Gen3Data.MAP_HEADER);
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
        // A pointer read in the middle of a reload shows nonsense: keep only what looks real. Some games (Unbound)
        // let money reach 999,999,999.
        boolean sane = cash <= 999_999_999 && minutes < 60 && hours <= 999;
        Trainer found = sane ? new Trainer(name.isEmpty() ? null : name, location, cash, Integer.bitCount(bits), 8, time(hours, minutes))
                : new Trainer(null, location, -1, -1, 8, null);
        if (d.badges != null) found = found.withBadges(d.badges);
        return d.kantoMap == null && d.hoennMap == null || mapHeader == 0 ? found : found.with(map(memory, one, second[8] != 0));
    }

    /** The two save blocks' addresses, through their pointers where the game moves them; null when unreadable. */
    private long[] blocks(Memory memory) {
        Gen3Data d = data();
        if (d == null) return null;
        long first = address(Gen3Data.SAVE_BLOCK_1), second = address(Gen3Data.SAVE_BLOCK_2);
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
            int place = d.pocketOffsets[p];
            byte[] raw = memory.read(Gen3Data.absolute(place) ? place : blocks[0] + place, 4 * d.pocketSizes[p]);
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
    @Override synchronized List<Wild> wild() {
        Gen3Data d = data();
        if (d == null || d.wild == null) return List.of();
        if (wild != null) return wild;
        List<Wild> out = new java.util.ArrayList<>();
        for (int i = 0; i + Gen3Data.WILD_FIELDS <= d.wild.length; i += Gen3Data.WILD_FIELDS) {
            String place = d.places == null ? null : name(d.places, d.wild[i] - d.firstSection, null);
            int kind = d.wild[i + 2];
            if (place == null) continue;
            int national = d.national != null && kind < d.national.length ? d.national[kind] : 0;
            out.add(new Wild(place, Gen3Data.WILD_METHODS[d.wild[i + 1]], name(d.species, kind, "No. " + kind),
                    national, d.wild[i + 3], d.wild[i + 4], d.wild[i + 5], d.wild[i + 6] == 1));
        }
        wild = java.util.Collections.unmodifiableList(out);
        return wild;
    }

    @Override Dex dex(Memory memory) {
        Gen3Data d = data();
        if (d == null || d.dex < 0 || d.dexCount <= 0) return null;
        long[] blocks = blocks(memory);
        if (blocks == null) return null;
        int bytes = (d.dexCount + 7) / 8;
        byte[] owned, seenFlags;
        if (d.dexFlags >= 0) {
            byte[] both = memory.read(blocks[0] + d.dexFlags, 2 * MOVED_DEX_MOST);
            if (both == null) return null;
            int length = movedDexLength(both, d.dexFlagBytes, d.dexCount);
            owned = java.util.Arrays.copyOfRange(both, 0, length);
            seenFlags = java.util.Arrays.copyOfRange(both, length, 2 * length);
            // The caught ones are those of the two that lie within the other.
            if (!within(owned, seenFlags) && within(seenFlags, owned)) {
                byte[] swap = owned;
                owned = seenFlags;
                seenFlags = swap;
            }
        } else {
            owned = memory.read(blocks[1] + d.dex + 0x10, bytes);
            seenFlags = memory.read(blocks[1] + d.dex + 0x44, bytes);
        }
        if (owned == null || seenFlags == null || owned.length < bytes || seenFlags.length < bytes) return null;
        java.util.BitSet seen = new java.util.BitSet(), caught = new java.util.BitSet();
        for (int n = 1; n <= d.dexCount; ++n) {
            int bit = n - 1;
            if ((owned[bit >> 3] >> (bit & 7) & 1) != 0) caught.set(n);
            if ((seenFlags[bit >> 3] >> (bit & 7) & 1) != 0) seen.set(n);
        }
        return new Dex(d.dexCount, seen, caught, dexNames == null ? null : dexNames.clone(),
                d.regional == null ? null : d.regional.clone());
    }

    private static final int MOVED_DEX_MOST = 256;
    /** The moved dex's array length, once a dex with something in it has shown it. */
    private int movedDexLength;

    /**
     * How long each of the moved dex's two arrays is. The game sizes them for a dex that may be larger than its
     * species (Unbound's hold 999 numbers for 905), so the length is found from the flags: the one, from the
     * least the species need, at which one array lies within the other and nothing is set past the last number,
     * with the most set; it is kept once a dex with something in it has shown it.
     */
    private int movedDexLength(byte[] both, int least, int count) {
        if (movedDexLength > 0) return movedDexLength;
        int best = least, bestSet = -1;
        for (int length = least; length <= MOVED_DEX_MOST; ++length) {
            byte[] a = java.util.Arrays.copyOfRange(both, 0, length), b = java.util.Arrays.copyOfRange(both, length, 2 * length);
            if (!within(a, b) && !within(b, a) || past(a, count) || past(b, count)) continue;
            int set = 0;
            for (int i = 0; i < 2 * length; ++i) set += Integer.bitCount(both[i] & 0xFF);
            if (set > bestSet) {
                best = length;
                bestSet = set;
            }
        }
        if (bestSet > 0) movedDexLength = best;
        return best;
    }

    /** Whether a flag past number [count] is set. */
    private static boolean past(byte[] flags, int count) {
        for (int bit = count; bit < flags.length * 8; ++bit) if ((flags[bit >> 3] >> (bit & 7) & 1) != 0) return true;
        return false;
    }

    /** Whether every flag set in [inner] is set in [outer]. */
    private static boolean within(byte[] inner, byte[] outer) {
        for (int i = 0; i < inner.length; ++i) if ((inner[i] & ~outer[i]) != 0) return false;
        return true;
    }

    private static final int BOXES = 14, BOX_SLOTS = 30, BOX_MON = 80, BOX_NAMES = 0x8344, BOX_NAME = 9;

    /** pret's struct PokemonStorage: the current box, then 14 boxes of 30 BoxPokemon at +4, then their names. */
    @Override List<Box> boxes(Memory memory) {
        Gen3Data d = data();
        long at = d == null ? 0 : address(Gen3Data.STORAGE);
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
        byte[] header = memory.read(address(Gen3Data.MAP_HEADER), 0x18);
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
     * stats, so their level comes from their experience, their HP is shown as unknown (0 of 0). Some games built
     * on FireRed's engine (Unbound among them) keep the four parts plain, in their first order, with no checksum;
     * a record with none is read that way, and must then hold a species the game has.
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
        boolean plain = stored == 0;
        if (plain) {
            if (personality == 0 && otId == 0) return null;
            System.arraycopy(raw, off + 0x20, block, 0, block.length);
        } else if (sum != stored) {
            return null;
        }
        String order = plain ? ORDER[0] : ORDER[(int) (personality % 24)];
        int growth = order.indexOf('G') * 12, attacks = order.indexOf('A') * 12, misc = order.indexOf('M') * 12;

        int kind = Gen3Data.u16(block, growth);
        if (kind == 0 || (boxed || plain) && kind >= Math.max(d.speciesCount, d.eggSpecies + 1)) return null;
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
