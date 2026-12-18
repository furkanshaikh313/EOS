package org.delta.android;

import org.eos.threeds.ThreeDs;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The 3DS games: X and Y, Omega Ruby and Alpha Sapphire, Sun and Moon, Ultra Sun and Ultra Moon.
 *
 * Their save file lies open on the phone and says where everything is, and while a game runs it works on the
 * same blocks in the console's memory, each at an address of its own. So this takes a piece of each block from
 * the save, looks for it in memory once, and from then on reads the block there, live. What is not found yet is
 * shown from the save. The team is a special case: the game plays with longer records (484 bytes), and a list
 * of pointers before them has their order.
 *
 * Save offsets from PKHeX's save classes (SAV6*, SAV7*, PlayerBag*, Zukan*, PK6, PK7) and the numbers of the
 * cartridge's archives from pk3DS; how far X, Y, Omega Ruby and Alpha Sapphire keep the zone and the team from the
 * boxes in memory, how a battle is kept, and where a live record has its battle numbers follow from the addresses and
 * notes in PKMN-NTR and PokeDaisy. Facts only, no code is taken from any of them. The team's list and the live position
 * were found in Ultra Sun, and the icon tables in Ultra Sun, X and Omega Ruby.
 *
 * What is read from the cartridge is kept in the game's data pack ({@link GamePack}), built once in the background. A
 * fan-made game made as a mod (a "romfs" folder of changed files and a patch of the program, as the 3DS core loads them)
 * is read with the mod's files in place of the cartridge's.
 */
final class ThreeDsReader extends GameInfo {
    private static final int STORED = 232, PARTY_MON = 260, LIVE_MON = 484, BOX_SIZE = 30;
    /** Where a record the game plays with has its battle numbers; in the save they come right after the rest. */
    private static final int LIVE_STATS = 0x158;
    /** The count comes right after the list of six pointers, which is this close before the first record. */
    private static final int COUNT = 4 * PARTY_SIZE, LIST_WITHIN = 0x400;
    private static final long SEARCH_EVERY = 5_000_000_000L;

    /** Types by these games' index. */
    private static final String[] TYPES7 = {"Normal", "Fighting", "Flying", "Poison", "Ground", "Rock", "Bug", "Ghost",
            "Steel", "Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon", "Dark", "Fairy"};

    private static final String[] ORDER = {
            "ABCD", "ABDC", "ACBD", "ACDB", "ADBC", "ADCB", "BACD", "BADC", "BCAD", "BCDA", "BDAC", "BDCA",
            "CABD", "CADB", "CBAD", "CBDA", "CDAB", "CDBA", "DABC", "DACB", "DBAC", "DBCA", "DCAB", "DCBA"};

    /** A pocket of the bag: its name, its offset in the bag, and its slots. */
    private record Slots(String name, int offset, int count) {}

    /**
     * What the guide, the map and the battles need: the archives of trainers, their teams and the map's pictures, the
     * text files of trainers' names and (in Alola) classes, the save's time of becoming champion (0 before that), and
     * where a fighter's record has its moves. Then, before Alola, the archive of the map's places and how many bytes
     * each has, where memory has the screen of a battle's commands, and the trainers of the gyms and the league with
     * the gyms' towns.
     */
    private record Story(int trainers, int teams, int names, int classes, int map, int fame, int moves, int spots, int spotSize,
                         long panel, int[] bosses, String[] towns) {}

    /**
     * Where one pair of games keeps things: in the save file, then on the cartridge (the archive of the English
     * game text, the files in it for species, moves, items and places, and the archives of base data, moves, zones,
     * icons and badges, -1 for none), for the games before Alola where memory has the zone and the team beside the boxes, and the story.
     */
    private record Layout(int size, int last, int bag, Slots[] pockets, int situation, int name, int party, int dex, int caught,
                          int seen, int seenSize, int misc, int money, int badges, int boxNames, int boxCount, int boxes,
                          int time, int text, int species, int moves, int items, int places, int personal, int move,
                          int zones, int icons, int badgeArt, int zoneBeforeBoxes, int partyAfterBoxes, Story story) {
        /** Sun and Moon and their sequels, which packed the bag and changed how the team is kept. */
        boolean alola() { return last > 721; }
    }

    private static final Layout XY = new Layout(0x65600, 721, 0x400, new Slots[]{
            new Slots("Items", 0, 400), new Slots("Medicine", 0x968, 64), new Slots("TMs & HMs", 0x7C0, 106),
            new Slots("Berries", 0xA68, 72), new Slots("Key Items", 0x640, 96)},
            0x1400, 0x14048, 0x14200, 0x15000, 8, 0x68, 0x60, 0x4200, 8, 0xC, 0x4400, 31, 0x22600, 0x1800,
            74, 80, 13, 96, 72, 218, 212, 12, 93, 113, 0x1F11A, 0x5BB30,
            new Story(38, 40, 21, -1, 69, 0x1220, 0x116, 68, 0x40, 0x08515980L,
                    new int[]{6, 76, 21, 22, 23, 24, 25, 26, 269, 271, 187, 270, 276},
                    new String[]{"Santalune City", "Cyllage City", "Shalour City", "Coumarine City", "Lumiose City", "Laverre City",
                            "Anistar City", "Snowbelle City"}));
    private static final Layout ORAS = new Layout(0x76000, 721, 0x400, new Slots[]{
            new Slots("Items", 0, 400), new Slots("Medicine", 0x970, 64), new Slots("TMs & HMs", 0x7C0, 108),
            new Slots("Berries", 0xA70, 72), new Slots("Key Items", 0x640, 96)},
            0x1400, 0x14048, 0x14200, 0x15000, 8, 0x68, 0x60, 0x4200, 8, 0xC, 0x4400, 31, 0x33000, 0x1800,
            73, 98, 14, 114, 90, 195, 189, 13, 91, 109, 0x2F992, 0x5D138,
            new Story(36, 38, 22, -1, 67, 0x1220, 0x116, 66, 0x3C, 0x0852FCF0L,
                    new int[]{561, 563, 567, 569, 570, 571, 552, 572, 553, 554, 555, 556, 557},
                    new String[]{"Rustboro City", "Dewford Town", "Mauville City", "Lavaridge Town", "Petalburg City", "Fortree City",
                            "Mossdeep City", "Sootopolis City"}));
    private static final Layout SM = new Layout(0x6BE00, 802, 0, new Slots[]{
            new Slots("Items", 0, 430), new Slots("Medicine", 0xB48, 64), new Slots("TMs", 0x998, 108),
            new Slots("Berries", 0xC48, 72), new Slots("Z-Crystals", 0xD68, 30), new Slots("Key Items", 0x6B8, 184)},
            0xE00, 0x1238, 0x1400, 0x2A00, 0x88, 0xF0, 0x8C, 0x4000, 4, -1, 0x4800, 32, 0x4E00, 0x40C00,
            32, 55, 113, 36, 67, 17, 11, 77, 62, -1, 0, 0,
            new Story(105, 106, 105, 106, 234, 0x4630, 0x1FC, -1, 0, 0, null, null));
    private static final Layout USUM = new Layout(0x6CC00, 807, 0, new Slots[]{
            new Slots("Items", 0, 427), new Slots("Medicine", 0xB74, 60), new Slots("TMs", 0x9C4, 108),
            new Slots("Berries", 0xC64, 67), new Slots("Z-Crystals", 0xD70, 35), new Slots("Roto Loto", 0xDFC, 11),
            new Slots("Key Items", 0x6AC, 198)},
            0x1000, 0x1438, 0x1600, 0x2C00, 0x88, 0xF0, 0x8C, 0x4400, 4, -1, 0x4C00, 32, 0x5200, 0x41000,
            32, 60, 118, 40, 72, 17, 11, 77, 62, -1, 0, 0,
            new Story(106, 107, 110, 111, 237, 0x4A30, 0x1FC, -1, 0, 0, null, null));

    /** A part of the save that the running game keeps at [live], or -1 while that is not known. */
    private static final class Block {
        final int offset, size;
        long live = -1;

        Block(int offset, int size) {
            this.offset = offset;
            this.size = size;
        }
    }

    /** The version of what is read into the pack; a pack of another version is built again. */
    static final String FORMAT = "3ds v1";

    private final File rom, saves, packFile;
    /** The game's mod folder (with "romfs" and "exefs"), whether or not it has one. */
    private final File mod;
    private final Layout at;
    private final String title;
    private final Block bag, dex, misc, boxNames, boxes, time;
    private final List<Block> blocks;

    private byte[] save;
    private long saveTime, lastSearch;
    /** The first of the six records the game plays with, and the list of pointers to them; -1 until found. */
    private long party = -1, list = -1;
    /** Where the player is, as last read; null when not known. */
    private Here here;
    private Team lastTeam;
    /** The team as last read live, in plain order. */
    private List<byte[]> mine = List.of();
    /** Where the game keeps the player's position, each with the zone and place it had when it was found. */
    private final Map<Long, Long> positions = new HashMap<>();
    /** How often positions were looked for since the team was found, and the last place, for the logs. */
    private int positionSearches;
    private String lastPlace = "";

    private boolean loaded, loading;
    private String[] species, moves, items, places;
    /** Per zone: the number of its place's name. */
    private int[] zonePlaces;
    private byte[][] personal;
    private byte[] basePp;
    /** Per species: its icon's number, the female one's, then one for each form when it has a list of them. */
    private int[][] iconNumbers;
    private byte[][] icons;
    /** For the guide: the trainers, their teams, and the text of trainers' names and (in Alola) classes. */
    private byte[][] trainerFiles, teamFiles;
    private String[] trainerNames, trainerClasses;
    /** The zones' table and the map's files, as the cartridge has them, kept for the pack. */
    private byte[] zoneTable, mapFile, spotFile;
    private final List<String> notes = new ArrayList<>();
    private List<Icon> badgeArt;
    private ThreeDsMap regionMap;
    private final Map<Integer, Icon> iconCache = new HashMap<>();

    private ThreeDsReader(File rom, File saves, File mod, File packFile, String title, Layout at) {
        this.rom = rom;
        this.saves = saves;
        this.mod = mod;
        this.packFile = packFile;
        this.title = title;
        this.at = at;
        int bagSize = 0;
        for (Slots slots : at.pockets) bagSize = Math.max(bagSize, slots.offset + 4 * slots.count);
        bag = new Block(at.bag, bagSize);
        dex = new Block(at.dex, at.seen + 4 * at.seenSize);
        misc = new Block(at.misc + at.money, 0x100); // From the money on.
        boxNames = new Block(at.boxNames, 0x22 * at.boxCount);
        boxes = new Block(at.boxes, STORED * BOX_SIZE * at.boxCount);
        time = new Block(at.time, 8);
        blocks = List.of(bag, dex, misc, boxNames, boxes, time);
    }

    /**
     * By the game's title number; [data] is the folder with the core's files, [pack] where what is read from the
     * cartridge is kept. Null for any other game.
     */
    static GameInfo detect(File rom, File data, File pack) {
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            byte[] head = bytes(file, Cartridge.program(file), 0x200);
            if (u32(head, 0x11C) != 0x00040000L) return null;
            String title = String.format(Locale.ROOT, "%08x", u32(head, 0x118));
            Layout layout = switch (title) {
                case "00055d00", "00055e00" -> XY;
                case "0011c400", "0011c500" -> ORAS;
                case "00164800", "00175e00" -> SM;
                case "001b5000", "001b5100" -> USUM;
                default -> null;
            };
            if (layout == null) return null;
            File mod = modFolder(data, titleId(head));
            return new ThreeDsReader(rom, new File(data, "save/Azahar/sdmc/Nintendo 3DS"), mod, pack, title, layout);
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    /** The game's title number as the core names its folders (16 capital hex digits), or null for a file that is not a 3DS game. */
    static String titleId(File rom) {
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            return titleId(bytes(file, Cartridge.program(file), 0x200));
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    private static String titleId(byte[] head) {
        return String.format(Locale.ROOT, "%08X%08X", u32(head, 0x11C), u32(head, 0x118));
    }

    /** Where the core looks for the mod of the game [titleId], in the core's folder [data]. */
    static File modFolder(File data, String titleId) { return new File(data, "save/Azahar/load/mods/" + titleId); }

    // --- the team ---

    @Override synchronized Team team(Memory memory) {
        load();
        readSave();
        if (save == null) {
            return new Team(List.of(), "Save once inside the game. Then EOS can find your team and show it here.");
        }
        search();
        if (party >= 0) {
            for (int attempt = 0; attempt < 3; ++attempt) {
                // The game unscrambles a record while it works on it, so one that does not add up is tried again.
                Team team = live();
                if (team != null) return lastTeam = team;
                android.os.SystemClock.sleep(4);
            }
            if (lastTeam != null) return lastTeam;
        }
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < Math.min(PARTY_SIZE, save[at.party + PARTY_SIZE * PARTY_MON] & 0xFF); ++i) {
            byte[] mon = decode(save, at.party + i * PARTY_MON, true);
            if (mon != null) members.add(member(mon, true));
        }
        return members.isEmpty() ? noTeam() : new Team(members, null);
    }

    private Team live() {
        List<Member> members = new ArrayList<>();
        int count = PARTY_SIZE;
        int[] order = {0, 1, 2, 3, 4, 5};
        boolean listed = list >= 0;
        if (listed) {
            byte[] now = ThreeDs.read(list, COUNT + 4);
            order = now == null ? null : order(now, 0);
            if (order == null) return null;
            count = now[COUNT] & 0xFF;
            if (count > PARTY_SIZE) return null;
        }
        List<byte[]> records = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            byte[] mon = record(party + (long) order[i] * LIVE_MON);
            if (mon != null) {
                members.add(member(mon, true));
                records.add(mon);
            }
            else if (listed || i == 0) return null;
            else break;
        }
        mine = records;
        return members.isEmpty() ? noTeam() : new Team(members, null);
    }

    /** The record the game plays with at [address], in plain order as in the save; null when there is none. */
    private byte[] record(long address) {
        byte[] raw = ThreeDs.read(address, LIVE_STATS + PARTY_MON - STORED);
        if (raw == null) return null;
        System.arraycopy(raw, LIVE_STATS, raw, STORED, PARTY_MON - STORED);
        return decode(raw, 0, true);
    }

    /** Which record each of the six pointers at [off] means, or null when they are not six different ones in a row. */
    private static int[] order(byte[] data, int off) {
        long first = Long.MAX_VALUE;
        for (int i = 0; i < PARTY_SIZE; ++i) first = Math.min(first, u32(data, off + 4 * i));
        if (first < 0x08000000L) return null;
        int[] out = new int[PARTY_SIZE];
        int met = 0;
        for (int i = 0; i < PARTY_SIZE; ++i) {
            long apart = u32(data, off + 4 * i) - first;
            if (apart % LIVE_MON != 0 || apart / LIVE_MON >= PARTY_SIZE) return null;
            out[i] = (int) (apart / LIVE_MON);
            met |= 1 << out[i];
        }
        return met == 0x3F ? out : null;
    }

    // --- the save file, and the same blocks in memory ---

    /** The save file, read again whenever the game has written it. */
    private void readSave() {
        File file = saveFile();
        if (file == null || file.lastModified() == saveTime) return;
        try {
            long when = file.lastModified();
            byte[] data = Files.readAllBytes(file.toPath());
            Logs.i("3DS companion: save of " + data.length + " bytes for " + title);
            if (data.length != at.size || u16(data, at.name) == 0) {
                saveTime = when;
                return;
            }
            save = data;
            saveTime = when;
            lastSearch = 0;
        } catch (IOException error) {
            Logs.w("Could not read the 3DS save", error);
        }
    }

    /** The core keeps saves as the console does, below two folders named by the console's own numbers. */
    private File saveFile() {
        File[] consoles = saves.listFiles();
        if (consoles == null) return null;
        for (File console : consoles) {
            File[] cards = console.listFiles();
            if (cards == null) continue;
            for (File card : cards) {
                File found = new File(card, "title/00040000/" + title + "/data/00000001/main");
                if (found.isFile()) return found;
            }
        }
        return null;
    }

    /** What a searched piece of the save belongs to: a block, a team member by its number, or the position. */
    private record Key(byte[] bytes, Block block, int offset, boolean member) {}

    /** Looks for what is not found yet. It goes through all of the console's memory, so only now and then. */
    private void search() {
        // The game makes some of its records of the position only once it has begun, so it is worth looking again.
        boolean seek = at.alola() && positions.size() < 3 && positionSearches < 6;
        boolean missing = party < 0 || seek;
        for (Block block : blocks) missing |= block.live < 0;
        long wait = party < 0 || seek ? SEARCH_EVERY : 12 * SEARCH_EVERY;
        if (!missing || lastSearch != 0 && System.nanoTime() - lastSearch < wait) return;
        List<Key> keys = new ArrayList<>();
        for (Block block : blocks) {
            if (block.live >= 0) continue;
            for (int offset : pieces(block)) {
                int from = block.offset + offset;
                keys.add(new Key(Arrays.copyOfRange(save, from, from + Math.min(32, block.size)), block, offset, false));
            }
        }
        for (int i = 0; party < 0 && i < PARTY_SIZE; ++i) {
            int from = at.party + i * PARTY_MON;
            if (decode(save, from, true) != null) keys.add(new Key(Arrays.copyOfRange(save, from, from + 32), null, i, true));
        }
        if (seek) {
            // The save has the zone, four bytes of nothing, and then the place in it; the game has no gap.
            byte[] key = new byte[8];
            System.arraycopy(save, at.situation, key, 0, 4);
            System.arraycopy(save, at.situation + 8, key, 4, 4);
            if (party >= 0) ++positionSearches;
            keys.add(new Key(key, null, 0, false));
        }
        byte[][] wanted = new byte[keys.size()][];
        for (int i = 0; i < wanted.length; ++i) wanted[i] = keys.get(i).bytes;
        long begun = System.nanoTime();
        long[] found = ThreeDs.find(wanted, 24);
        lastSearch = System.nanoTime();
        Set<Long> tried = new HashSet<>();
        Map<Block, Integer> best = new HashMap<>();
        for (int i = 0; i + 1 < found.length; i += 2) {
            Key key = keys.get((int) found[i]);
            long address = found[i + 1];
            if (key.block != null) {
                int alike = alike(key.block, address - key.offset);
                if (alike >= 70 && alike > best.getOrDefault(key.block, 0)) {
                    best.put(key.block, alike);
                    key.block.live = address - key.offset;
                }
            } else if (!key.member) {
                byte[] now = ThreeDs.read(address, 8);
                if (now != null) positions.putIfAbsent(address, u32(now, 0) | u32(now, 4) << 32);
            }
            else if (list < 0) tryParty(address, key.offset, tried);
        }
        StringBuilder known = new StringBuilder();
        for (Block block : blocks) known.append(String.format(Locale.ROOT, " %x:%s", block.offset, block.live < 0 ? "no" : "yes"));
        Logs.i("3DS companion: team " + (party < 0 ? "not found" : list >= 0 ? "found, list " + (party - list) + " before it" : "found without its list") + ", "
                + "blocks" + known + ", " + positions.size() + " positions, "
                + (lastSearch - begun) / 1_000_000 + " ms");
    }

    /** Whether the member at [address], number [index] in the save, is one of the records the game plays with. */
    private void tryParty(long address, int index, Set<Long> tried) {
        for (int slot = 0; slot < PARTY_SIZE; ++slot) {
            long first = address - (long) slot * LIVE_MON;
            if (!tried.add(first)) continue;
            byte[] before = ThreeDs.read(first - LIST_WITHIN, LIST_WITHIN);
            for (int off = LIST_WITHIN - COUNT - 4; before != null && off >= 0; off -= 4) {
                int count = before[off + COUNT];
                int[] order = count < 1 || count > PARTY_SIZE ? null : order(before, off);
                if (order == null) continue;
                // The list is also this close to a later record, but counted from there its members are not all there.
                for (int i = 0; i < count && order != null; ++i) if (record(first + (long) order[i] * LIVE_MON) == null) order = null;
                if (order == null) continue;
                party = first;
                list = first - LIST_WITHIN + off;
                return;
            }
        }
        // Without the list, the save's own order has to be there: this member, and the others on either side.
        if (party >= 0) return;
        long first = address - (long) index * LIVE_MON;
        int members = 0;
        for (int i = 0; i < PARTY_SIZE; ++i) {
            int from = at.party + i * PARTY_MON;
            if (decode(save, from, true) == null) continue;
            byte[] there = ThreeDs.read(first + (long) i * LIVE_MON, 8);
            if (there == null || !Arrays.equals(there, Arrays.copyOfRange(save, from, from + 8))) return;
            ++members;
        }
        if (members < 2) return;
        party = first;
        // What is before the team may tell where its order is.
        byte[] before = ThreeDs.read(first - 0xC0, 0xC0);
        StringBuilder words = new StringBuilder();
        for (int i = 0; before != null && i < before.length; i += 4) words.append(String.format(Locale.ROOT, " %08x", u32(before, i)));
        Logs.i("3DS companion: before the team" + words);
    }

    /** Up to three places in a block whose 32 bytes are the most varied, as the best to look for. */
    private int[] pieces(Block block) {
        if (block.size <= 32) return varied(block.offset, block.size) >= 5 ? new int[]{0} : new int[0];
        int end = Math.min(block.size - 32, 0x8000), third = Math.max(32, (end / 3 + 3) & ~3), count = 0;
        int[] out = new int[3];
        for (int part = 0; part < 3; ++part) {
            int best = 6, piece = -1;
            for (int i = part * third; i <= Math.min(end, (part + 1) * third - 4); i += 4) {
                int score = varied(block.offset + i, 32);
                // Starting with something varied too, as the search tells places apart by the first four bytes.
                if (score > best && varied(block.offset + i, 4) >= 3) {
                    best = score;
                    piece = i;
                }
            }
            if (piece >= 0) out[count++] = piece;
        }
        return Arrays.copyOf(out, count);
    }

    private int varied(int from, int size) {
        BitSet met = new BitSet(256);
        for (int i = 0; i < size; ++i) met.set(save[from + i] & 0xFF);
        return met.cardinality();
    }

    /** How much of the block's content, in percent, is also at [live]; empty parts prove nothing and are left out. */
    private int alike(Block block, long live) {
        byte[] there = ThreeDs.read(live, block.size);
        if (there == null) return 0;
        int same = 0, all = 0;
        for (int i = 0; i < block.size; ++i) {
            if (save[block.offset + i] == 0) continue;
            ++all;
            if (save[block.offset + i] == there[i]) ++same;
        }
        return all == 0 ? 0 : (int) (100L * same / all);
    }

    /** A block as the game has it now, or as the save has it. */
    private byte[] read(Block block) {
        byte[] now = block.live < 0 ? null : ThreeDs.read(block.live, block.size);
        return now != null ? now : Arrays.copyOfRange(save, block.offset, block.offset + block.size);
    }

    // --- one member ---

    /** The record at [off] in plain order, offsets as in the save formats; null when empty or not a record. */
    private byte[] decode(byte[] raw, int off, boolean full) {
        int size = full ? PARTY_MON : STORED;
        if (off < 0 || off + size > raw.length) return null;
        long key = u32(raw, off);
        byte[] body = crypt(raw, off + 8, STORED - 8, key);
        int sum = 0;
        for (int i = 0; i < body.length; i += 2) sum += u16(body, i);
        if ((sum & 0xFFFF) != u16(raw, off + 6)) return null;
        byte[] out = Arrays.copyOfRange(raw, off, off + size);
        String order = ORDER[(int) ((key >> 13 & 31) % 24)];
        for (int i = 0; i < 4; ++i) System.arraycopy(body, 56 * order.indexOf('A' + i), out, 8 + 56 * i, 56);
        int kind = u16(out, 8);
        if (kind == 0 || kind > at.last) return null;
        if (full) {
            System.arraycopy(crypt(raw, off + STORED, PARTY_MON - STORED, key), 0, out, STORED, PARTY_MON - STORED);
            int level = out[0xEC] & 0xFF;
            if (level < 1 || level > 100 || u16(out, 0xF2) == 0 || u16(out, 0xF0) > u16(out, 0xF2)) return null;
        }
        return out;
    }

    /** A boxed record has no battle numbers, so its level comes from its experience and its HP is full, as the PC heals. */
    private Member member(byte[] mon, boolean full) {
        int kind = u16(mon, 8), form = (mon[0x1D] & 0xFF) >> 3, sex = mon[0x1D] >> 1 & 3;
        long ivs = u32(mon, 0x74);
        boolean egg = (ivs & 0x40000000L) != 0;
        byte[] base = personal(kind, form);
        int level, hp, most;
        if (full) {
            level = mon[0xEC] & 0xFF;
            hp = u16(mon, 0xF0);
            most = u16(mon, 0xF2);
        } else {
            level = base == null ? 1 : Gen5Reader.levelFor(base[0x15] & 0xFF, u32(mon, 0x10));
            int baseHp = base == null ? 0 : base[0] & 0xFF;
            most = kind == 292 ? 1 : (2 * baseHp + (int) (ivs & 31) + (mon[0x1E] & 0xFF) / 4) * level / 100 + level + 10;
            hp = most;
        }
        List<Move> known = new ArrayList<>();
        for (int m = 0; m < 4 && !egg; ++m) {
            int move = u16(mon, 0x5A + 2 * m);
            if (move == 0) continue;
            int pp = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
            known.add(new Move(name(moves, move, "Move " + move), mon[0x62 + m] & 0xFF, maxPp(pp, mon[0x66 + m] & 3)));
        }
        String kindName = egg ? "Egg" : name(species, kind, "No. " + kind), nickname = egg ? kindName : text(mon, 0x40, 12);
        String gender = egg || sex > 1 ? null : sex == 1 ? "♀" : "♂";
        List<String> types = egg || base == null ? List.of() : types(TYPES7, base[6] & 0xFF, base[7] & 0xFF);
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, most, egg,
                full ? condition(mon[0xE8]) : null, known, gender, types, egg ? null : icon(kind, form, sex == 1));
    }

    /** These games keep one condition as a number, where the older ones had a bit for each. */
    private static String condition(int number) {
        return switch (number) {
            case 1 -> "Paralyzed";
            case 2 -> "Asleep";
            case 3 -> "Frozen";
            case 4 -> "Burned";
            case 5 -> "Poisoned";
            default -> null;
        };
    }

    /** Base data for a species in a form: other forms are kept after the last species, from a given index. */
    private byte[] personal(int kind, int form) {
        if (personal == null || kind >= personal.length || personal[kind].length < 0x22) return null;
        byte[] base = personal[kind];
        int first = u16(base, 0x1C), index = first + form - 1;
        return form > 0 && form < (base[0x20] & 0xFF) && first > at.last && index < personal.length
                && personal[index].length >= 0x22 ? personal[index] : base;
    }

    // --- the player, the bag, the dex and the boxes ---

    @Override synchronized Trainer trainer(Memory memory) {
        if (save == null) return null;
        String name = text(save, at.name, 12);
        byte[] purse = read(misc), now = read(time);
        long money = u32(purse, 0);
        int badges = at.badges < 0 ? -1 : Integer.bitCount(purse[at.badges - at.money] & 0xFF);
        int hours = u16(now, 0), minutes = now[2] & 0xFF;
        here = party < 0 ? null : at.alola() ? hereByVotes() : hereByBoxes();
        Trainer found = new Trainer(name.isEmpty() ? null : name, party < 0 ? "As of your last save" : here == null ? null : here.place,
                money > 9_999_999 ? -1 : money, badges, 8, minutes < 60 && hours <= 999 ? time(hours, minutes) : null);
        if (badgeArt != null) found = found.withBadges(badgeArt);
        return regionMap == null || here == null ? found : found.with(regionMap.draw(here.zone, here.x, here.z));
    }

    /** Where the player is: the zone, its place's name, and the point in it, NaN when not known. */
    private record Here(int zone, String place, float x, float z) {}

    /** The place that most of the game's own records of the player's position agree on, or null. */
    private Here hereByVotes() {
        Map<String, Integer> votes = new HashMap<>();
        Map<String, float[]> points = new HashMap<>();
        for (Map.Entry<Long, Long> position : positions.entrySet()) {
            byte[] data = ThreeDs.read(position.getKey(), 16);
            int zone = data == null || zonePlaces == null ? -1 : u16(data, 2);
            if (zone < 0 || zone >= zonePlaces.length) continue;
            String name = name(places, zonePlaces[zone], null);
            // One that follows the player counts for more than all that may be left over from loading the save.
            boolean moved = (u32(data, 0) | u32(data, 4) << 32) != position.getValue();
            if (name == null) continue;
            votes.merge(name + "\n" + zone, moved ? 100 : 1, Integer::sum);
            if (moved) points.put(name + "\n" + zone, new float[]{number(data, 4), number(data, 12)});
        }
        String place = votes.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        if (place == null) return null;
        if (!place.equals(lastPlace)) Logs.i("3DS companion: now in " + place.replace('\n', ' ') + ", votes " + votes.values());
        lastPlace = place;
        float[] point = points.getOrDefault(place, new float[]{Float.NaN, Float.NaN});
        int cut = place.indexOf('\n');
        return new Here(Integer.parseInt(place.substring(cut + 1)), place.substring(0, cut), point[0], point[1]);
    }

    /** Before Alola: the zone, at its known distance from the boxes, trusted only while the team is at its own. */
    private Here hereByBoxes() {
        if (boxes.live < 0) return null;
        byte[] data = ThreeDs.read(boxes.live - at.zoneBeforeBoxes, 0x1A);
        int zone = data == null ? -1 : u16(data, 0);
        boolean trusted = party - boxes.live == at.partyAfterBoxes;
        String name = !trusted || zonePlaces == null || zone < 0 || zone >= zonePlaces.length ? null : name(places, zonePlaces[zone], null);
        String now = zone + " " + name;
        if (!now.equals(lastPlace)) {
            Logs.i("3DS companion: zone " + now + ", team " + (party - boxes.live) + " after the boxes, expected " + at.partyAfterBoxes);
        }
        lastPlace = now;
        return name == null ? null : new Here(zone, name, number(data, 0x0E), number(data, 0x16));
    }

    /** A coordinate, or NaN when it cannot be one. */
    private static float number(byte[] data, int off) {
        float value = Float.intBitsToFloat((int) u32(data, off));
        return Math.abs(value) < 1_000_000 ? value : Float.NaN;
    }

    @Override synchronized List<Pocket> bag(Memory memory) {
        if (save == null || items == null) return null;
        byte[] data = read(bag);
        List<Pocket> out = new ArrayList<>();
        for (Slots slots : at.pockets) {
            List<Item> list = new ArrayList<>();
            for (int s = 0; s < slots.count; ++s) {
                // Alola's games pack the item, its count and flags into 32 bits; the others have two whole numbers.
                long entry = u32(data, slots.offset + 4 * s);
                int item = (int) (entry & (at.alola() ? 0x3FF : 0xFFFF));
                int count = (int) (at.alola() ? entry >> 10 & 0x3FF : entry >> 16);
                if (item == 0 || count == 0) continue;
                if (item >= items.length || count > 999) return null;
                list.add(new Item(name(items, item, "Item " + item), slots.name.equals("Key Items") ? 1 : count));
            }
            out.add(new Pocket(slots.name, list));
        }
        return out;
    }

    /** Caught flags, then seen flags by gender and shininess, bit n - 1 for species n. */
    @Override synchronized Dex dex(Memory memory) {
        if (save == null) return null;
        byte[] data = read(dex);
        BitSet seen = new BitSet(), caught = new BitSet();
        for (int n = 1; n <= at.last; ++n) {
            int bit = n - 1;
            if ((data[at.caught + bit / 8] >> bit % 8 & 1) != 0) caught.set(n);
            for (int region = 0; region < 4; ++region) {
                if ((data[at.seen + region * at.seenSize + bit / 8] >> bit % 8 & 1) != 0) seen.set(n);
            }
        }
        seen.or(caught);
        return new Dex(at.last, seen, caught, species, null);
    }

    @Override synchronized List<Box> boxes(Memory memory) {
        if (save == null) return null;
        byte[] names = read(boxNames), raw = read(boxes);
        List<Box> out = new ArrayList<>();
        for (int box = 0; box < at.boxCount; ++box) {
            List<Member> members = new ArrayList<>();
            for (int slot = 0; slot < BOX_SIZE; ++slot) {
                byte[] mon = decode(raw, (box * BOX_SIZE + slot) * STORED, false);
                if (mon != null) members.add(member(mon, false));
            }
            String name = text(names, 0x22 * box, 16);
            out.add(new Box(name.isEmpty() ? "Box " + (box + 1) : name, members));
        }
        return out;
    }

    @Override synchronized Icon speciesIcon(int national) {
        load();
        return icon(national, 0, false);
    }

    // --- the battle ---

    /** How much of a fighter's record is read, and how far around one the others are looked for. */
    private static final int FIGHTER = 0x280, NEAR = 0x40000;

    /** The records of those in the battle, by the game's addresses. */
    private long[] fighters = {};
    /** Other places that were seen to point at a fighter, and whether any known place ever did. */
    private final Set<Long> pointers = new HashSet<>();
    private boolean pointed;
    /** Where the screen of a battle's commands is, and where a fighter's record has its moves. */
    private long panel = -1;
    private int movesAt;
    private long lastPanelSearch, lastFighterSearch, stillSince;
    private int stillSearches;
    private float[] stillAt = {Float.NaN, Float.NaN}, battleAt;
    /** The first foe of the last battle read and of the one shown, and whether the player has walked on since then. */
    private long firstFoe, battleFoe;
    private boolean battleOver;

    /**
     * The battle engine has a record for each fighter: a pointer to the member it was made from, its species (+0x0C),
     * most HP (+0x0E), HP (+0x10) and level (+0x18), and its four moves, 14 bytes each (number, PP, most PP). Places
     * known to point at one lead to the first, and the others are near it. When none does, the team's own are looked
     * for in all of memory, but only while the player stands still, as in a battle, and less and less often.
     */
    @Override synchronized Battle battle(Memory memory) {
        long shift = shift();
        if (shift == 0 || mine.isEmpty()) return null;
        if (movesAt == 0) movesAt = at.story.moves;
        float x = here == null ? Float.NaN : here.x, z = here == null ? Float.NaN : here.z;
        long now = System.nanoTime();
        if (Float.compare(x, stillAt[0]) != 0 || Float.compare(z, stillAt[1]) != 0) {
            stillAt = new float[]{x, z};
            stillSince = now;
            stillSearches = 0;
        }
        Battle found = battle(fighters, shift);
        if (found == null) {
            long first = pointed(shift, now);
            if (first < 0 && !pointed) first = searched(shift, now);
            fighters = first < 0 ? new long[0] : around(first, shift);
            found = battle(fighters, shift);
            if (found != null && firstFoe != battleFoe) {
                Logs.i("3DS companion: battle, " + fighters.length + " records, " + found.foes().size() + " foes, wild " + found.wild());
            }
        }
        if (found == null) {
            battleFoe = 0;
            return null;
        }
        if (firstFoe != battleFoe) {
            battleFoe = firstFoe;
            battleAt = new float[]{x, z};
            battleOver = false;
        } else if (!battleOver && Math.abs(x - battleAt[0]) + Math.abs(z - battleAt[1]) > 1) {
            battleOver = true;
            Logs.i("3DS companion: the player walked on, so the battle is over");
        }
        if (!battleOver) return found;
        fighters = new long[0];
        return null;
    }

    /** What to add to one of the game's addresses for {@link ThreeDs#read}; 0 when not known. */
    private long shift() {
        if (party < 0) return 0;
        if (list < 0) {
            boolean usual = !at.alola() && boxes.live >= 0 && party - boxes.live == at.partyAfterBoxes;
            return usual ? party - (at == XY ? 0x08CE1CE8L : 0x08CF727CL) : 0;
        }
        byte[] now = ThreeDs.read(list, COUNT);
        if (now == null) return 0;
        long first = Long.MAX_VALUE;
        for (int i = 0; i < PARTY_SIZE; ++i) first = Math.min(first, u32(now, 4 * i));
        return heap(first) ? party - first : 0;
    }

    /** Whether [address] can be one of the game's own data. */
    private boolean heap(long address) {
        return (address & 3) == 0 && (at.alola() ? address >= 0x30000000L && address < 0x40000000L : address >= 0x08000000L && address < 0x10000000L);
    }

    /** A fighter that a known place points at, or -1. */
    private long pointed(long shift, long now) {
        for (long pointer : pointers) {
            byte[] word = ThreeDs.read(pointer + shift, 4);
            if (word != null && fighterAt(u32(word, 0), shift)) return u32(word, 0);
        }
        if (at.alola()) {
            // The start of the game's data has a table of what is in use, with the fighters in it during a battle.
            byte[] table = ThreeDs.read(0x30000000L + shift, 0x2000);
            for (int i = 0; table != null && i < table.length; i += 4) {
                long address = u32(table, i);
                if (!heap(address) || !fighterAt(address, shift)) continue;
                if (!pointed) Logs.i(String.format(Locale.ROOT, "3DS companion: a fighter from the table at %x", i));
                pointed = true;
                return address;
            }
            return -1;
        }
        if (panel < 0) panel = at.story.panel;
        byte[] screen = ThreeDs.read(panel + shift, 4);
        long first = screen == null ? -1 : commanded(u32(screen, 0), shift);
        if (first >= 0) {
            pointed = true;
            return first;
        }
        // Another version may have it elsewhere close by: a pointer to the commands, and which of two menus is up.
        if (pointed || now - stillSince < 2_000_000_000L || now - lastPanelSearch < SEARCH_EVERY) return -1;
        lastPanelSearch = now;
        long from = at.story.panel - NEAR;
        byte[] around = ThreeDs.read(from + shift, 2 * NEAR);
        for (int i = 0; around != null && i + 0x18 <= around.length; i += 4) {
            if (around[i + 0x17] != 1 && around[i + 0x17] != 2 || !heap(u32(around, i)) || !heap(u32(around, i + 4))) continue;
            first = commanded(u32(around, i), shift);
            if (first < 0) continue;
            panel = from + i;
            pointed = true;
            Logs.i(String.format(Locale.ROOT, "3DS companion: the battle's commands are at %x, not %x", panel, at.story.panel));
            return first;
        }
        return -1;
    }

    /** The player's fighter that the commands at [address] are for, if the foe's is there too; else -1. */
    private long commanded(long address, long shift) {
        byte[] both = heap(address) ? ThreeDs.read(address + 0xDC + shift, 12) : null;
        return both != null && fighterAt(u32(both, 0), shift) && fighterAt(u32(both, 8), shift) ? u32(both, 0) : -1;
    }

    /** One of the player's fighters, looked for in all of memory by its species and most HP; -1 when there is none. */
    private long searched(long shift, long now) {
        long wait = Math.min(60, 15L << Math.min(stillSearches, 4)) * 1_000_000_000L;
        if (now - stillSince < 4_000_000_000L || stillSearches > 0 && now - lastFighterSearch < wait) return -1;
        ++stillSearches;
        lastFighterSearch = now;
        byte[][] keys = new byte[mine.size()][];
        for (int i = 0; i < keys.length; ++i) {
            byte[] mon = mine.get(i);
            keys[i] = new byte[]{mon[8], mon[9], mon[0xF2], mon[0xF3]};
        }
        long[] found = ThreeDs.find(keys, 64);
        for (int i = 0; i + 1 < found.length; i += 2) {
            long address = found[i + 1] - 0x0C - shift;
            if (!fighterAt(address, shift)) continue;
            // What points at it now will do so in the next battle, so that this search is not needed again.
            byte[] itself = {(byte) address, (byte) (address >> 8), (byte) (address >> 16), (byte) (address >> 24)};
            long[] from = ThreeDs.find(new byte[][]{itself}, 12);
            StringBuilder words = new StringBuilder();
            for (int k = 0; k + 1 < from.length; k += 2) {
                pointers.add(from[k + 1] - shift);
                words.append(String.format(Locale.ROOT, " %x", from[k + 1] - shift));
            }
            Logs.i(String.format(Locale.ROOT, "3DS companion: a fighter at %x, pointed at from%s", address, words));
            return address;
        }
        return -1;
    }

    private boolean fighterAt(long address, long shift) {
        byte[] data = heap(address) ? ThreeDs.read(address + shift, FIGHTER) : null;
        return data != null && fighter(data, 0);
    }

    /** Whether [data] has a fighter's record at [off]. */
    private boolean fighter(byte[] data, int off) {
        int kind = u16(data, off + 0x0C), most = u16(data, off + 0x0E), level = data[off + 0x18] & 0xFF;
        if (kind < 1 || kind > at.last || most < 1 || most > 999 || u16(data, off + 0x10) > most || level < 1 || level > 100) return false;
        return heap(u32(data, off)) && (moves(data, off) || learn(data, off));
    }

    /** Whether one to four moves are where this game's records have them. */
    private boolean moves(byte[] data, int off) {
        if (moves == null) return false;
        for (int m = 0; m < 4; ++m) {
            int from = off + movesAt + 14 * m, move = u16(data, from), pp = data[from + 2] & 0xFF, most = data[from + 3] & 0xFF;
            if (move == 0 && m > 0) continue;
            if (move == 0 || move >= moves.length || most < 1 || most > 64 || pp > most) return false;
        }
        return true;
    }

    /** Finds where the records have their moves, if this is one of a member whose moves are known. */
    private boolean learn(byte[] data, int off) {
        for (byte[] mon : mine) {
            if (u16(mon, 8) != u16(data, off + 0x0C) || u16(mon, 0xF2) != u16(data, off + 0x0E) || mon[0xEC] != data[off + 0x18]) continue;
            outer:
            for (int from = 0x40; from + 56 <= FIGHTER; from += 2) {
                for (int m = 0; m < 4; ++m) if (u16(data, off + from + 14 * m) != u16(mon, 0x5A + 2 * m)) continue outer;
                int before = movesAt;
                movesAt = from;
                if (moves(data, off)) {
                    Logs.i(String.format(Locale.ROOT, "3DS companion: fighters have their moves at %x", from));
                    return true;
                }
                movesAt = before;
            }
        }
        return false;
    }

    private long[] around(long first, long shift) {
        long from = first - NEAR;
        byte[] data = ThreeDs.read(from + shift, 2 * NEAR);
        if (data == null) return new long[]{first};
        long[] out = new long[48];
        int count = 0;
        for (int i = 0; i + FIGHTER <= data.length && count < out.length; i += 4) if (fighter(data, i)) out[count++] = from + i;
        return Arrays.copyOf(out, count);
    }

    /** The battle these records are of, or null: the player must have a fighter in it, and a foe must still stand. */
    private Battle battle(long[] records, long shift) {
        boolean player = false, standing = false, strangers = false, known = false;
        // The engine may have more than one record of a fighter; the lowest HP is the latest.
        Map<Long, byte[]> foes = new TreeMap<>();
        Map<Long, byte[]> members = new HashMap<>();
        for (long address : records) {
            byte[] data = ThreeDs.read(address + shift, FIGHTER);
            if (data == null || !fighter(data, 0)) continue;
            long source = u32(data, 0);
            byte[] mon = members.computeIfAbsent(source, from -> behind(from, u16(data, 0x0C), shift));
            if (mine(data, mon)) player = true;
            else foes.merge(source, data, (a, b) -> u16(a, 0x10) <= u16(b, 0x10) ? a : b);
        }
        if (!player || foes.isEmpty()) return null;
        long id = u32(save, at.name - (at.alola() ? 0x38 : 0x48));
        List<Member> out = new ArrayList<>();
        firstFoe = 0;
        for (Map.Entry<Long, byte[]> foe : foes.entrySet()) {
            byte[] data = foe.getValue(), mon = members.get(foe.getKey());
            if (firstFoe == 0) firstFoe = foe.getKey() << 32 | (mon == null ? u16(data, 0x0C) : u32(mon, 0));
            if (u16(data, 0x10) > 0) standing = true;
            // A wild one is made with the player's own number, a trainer's is not.
            if (mon != null) {
                known = true;
                if (u32(mon, 0x0C) != id) strangers = true;
            }
            out.add(foe(data, mon));
        }
        return standing ? new Battle(known ? !strangers : foes.size() == 1, out) : null;
    }

    /** The member a fighter was made from: the game has an object for it that points at its record. */
    private byte[] behind(long source, int kind, long shift) {
        byte[] object = ThreeDs.read(source + shift, 16);
        for (int off : new int[]{4, 0, 8, 12}) {
            long address = object == null ? 0 : u32(object, off);
            byte[] mon = heap(address) ? record(address + shift) : null;
            if (mon != null && u16(mon, 8) == kind) return mon;
        }
        return null;
    }

    /** Whether a fighter is the player's: the same member, or when that is not known one of the same kind and first move. */
    private boolean mine(byte[] fighter, byte[] mon) {
        for (byte[] each : mine) {
            if (mon != null ? u32(mon, 0) == u32(each, 0) && u32(mon, 0x18) == u32(each, 0x18)
                    : u16(each, 8) == u16(fighter, 0x0C) && u16(each, 0x5A) == u16(fighter, movesAt)) return true;
        }
        return false;
    }

    private Member foe(byte[] data, byte[] mon) {
        int kind = u16(data, 0x0C), form = mon == null ? 0 : (mon[0x1D] & 0xFF) >> 3, sex = mon == null ? 3 : mon[0x1D] >> 1 & 3;
        List<Move> known = new ArrayList<>();
        for (int m = 0; m < 4; ++m) {
            int from = movesAt + 14 * m, move = u16(data, from);
            if (move != 0) known.add(new Move(name(moves, move, "Move " + move), data[from + 2] & 0xFF, data[from + 3] & 0xFF));
        }
        return foe(kind, form, sex, data[0x18] & 0xFF, u16(data, 0x10), u16(data, 0x0E), known);
    }

    /** Someone else's member: [sex] 0 male, 1 female, others not shown. */
    private Member foe(int kind, int form, int sex, int level, int hp, int most, List<Move> known) {
        byte[] base = personal(kind, form);
        String name = name(species, kind, "No. " + kind);
        return new Member(name, name, level, hp, most, false, null, known, sex > 1 ? null : sex == 1 ? "♀" : "♂",
                base == null ? List.of() : types(TYPES7, base[6] & 0xFF, base[7] & 0xFF), icon(kind, form, sex == 1));
    }

    // --- the road ahead ---

    /** A stop on Alola's road: who, of which class, and the crystal the player has once it is done. */
    private record Stop(String title, String who, String kind, String crystal, String place) {}

    private boolean guideLoaded;
    /** The bosses as the cartridge has them, none beaten; the item that shows one is, or null. */
    private final List<Boss> bosses = new ArrayList<>();
    private final List<String> crystals = new ArrayList<>();

    /**
     * Before Alola a gym is beaten by its badge, in Alola a grand trial by its crystal in the bag. The league counts as
     * beaten once the save has the time of becoming champion.
     */
    @Override synchronized Guide guide(Memory memory) {
        load();
        if (save == null || species == null) return null;
        if (!guideLoaded) {
            guideLoaded = true;
            try {
                loadGuide();
            } catch (IOException | RuntimeException error) {
                bosses.clear();
                Logs.w("Could not read the 3DS game's trainers", error);
            }
        }
        if (bosses.isEmpty()) return null;
        boolean champion = u32(save, at.story.fame) != 0;
        int badges = at.badges < 0 ? 0 : read(misc)[at.badges - at.money] & 0xFF, next = -1;
        Set<String> owned = new HashSet<>();
        List<Pocket> pockets = at.alola() ? bag(memory) : null;
        if (pockets != null) for (Pocket pocket : pockets) for (Item item : pocket.items()) owned.add(item.name());
        List<Boss> out = new ArrayList<>();
        for (int i = 0; i < bosses.size(); ++i) {
            Boss boss = bosses.get(i);
            String crystal = crystals.get(i);
            boolean beaten = crystal != null ? owned.contains(crystal) : at.alola() || i >= 8 ? champion : (badges >> i & 1) != 0;
            if (!beaten && next < 0) next = i;
            out.add(new Boss(boss.title(), boss.name(), boss.place(), boss.team(), beaten));
        }
        return new Guide(out, next);
    }

    private void loadGuide() throws IOException {
        Story story = at.story;
        byte[][] trainers = trainerFiles, teams = teamFiles;
        String[] names = trainerNames;
        if (trainers == null || teams == null || names == null || trainers.length != teams.length) return;
        if (!at.alola()) {
            for (int i = 0; i < story.bosses.length; ++i) {
                int id = story.bosses[i];
                List<Member> team = team(trainers[id], teams[id]);
                if (team == null) throw new IOException("Trainer " + id + " is not as expected");
                add(i < 8 ? "Gym " + (i + 1) : i < 12 ? "Elite Four" : "Champion", name(names, id, null), i < 8 ? story.towns[i] : "League", team, null);
            }
            return;
        }
        // Alola's are found by name, as the first of that name stronger than what came before.
        String[] classes = trainerClasses;
        if (classes == null) return;
        String elite = "Elite Four", trial = "Island Kahuna";
        boolean sequel = at == USUM;
        Stop[] road = {new Stop("Grand trial 1", "Hala", trial, "Fightinium Z", "Iki Town"),
                new Stop("Grand trial 2", "Olivia", trial, "Rockium Z", null),
                new Stop("Grand trial 3", "Nanu", trial, "Darkinium Z", null),
                new Stop("Grand trial 4", "Hapu", trial, "Groundium Z", null),
                new Stop(elite, sequel ? "Molayne" : "Hala", elite, null, "League"), new Stop(elite, "Olivia", elite, null, "League"),
                new Stop(elite, "Acerola", elite, null, "League"), new Stop(elite, "Kahili", elite, null, "League"),
                new Stop("Champion", sequel ? "Hau" : "Kukui", null, null, "League")};
        int strongest = 0, trials = 0;
        for (Stop stop : road) {
            if (stop.crystal != null) trials = strongest;
            int before = stop.title.equals(elite) ? trials : strongest;
            List<Member> best = null;
            int weakest = 101;
            for (int id = 1; id < trainers.length; ++id) {
                if (!stop.who.equals(name(names, id, null)) || trainers[id].length < 20) continue;
                if (stop.kind != null && !stop.kind.equals(name(classes, trainers[id][0] & 0xFF, null))) continue;
                List<Member> team = team(trainers[id], teams[id]);
                int top = team == null ? 0 : strongest(team);
                if (top <= before || top > weakest || top == weakest && !rival(team, sequel)) continue;
                weakest = top;
                best = team;
            }
            if (best == null) throw new IOException("No trainer for " + stop.title);
            strongest = Math.max(strongest, weakest);
            add(stop.title, stop.who, stop.place, best, stop.crystal);
        }
    }

    private void add(String title, String name, String town, List<Member> team, String crystal) {
        String place = null;
        for (String each : places) {
            if (town != null && each != null && (town.equals("League") ? each.contains("League") : each.equals(town))) {
                place = each;
                break;
            }
        }
        bosses.add(new Boss(title, name, place, team, false));
        crystals.add(crystal);
    }

    private static int strongest(List<Member> team) {
        int top = 0;
        for (Member member : team) top = Math.max(top, member.level());
        return top;
    }

    /**
     * Whether this is the last trainer's team for the player's own first partner: the sequels' has the one that is weak
     * to it, the first games' the one that is strong against it.
     */
    private boolean rival(List<Member> team, boolean weak) {
        int own = -1;
        byte[] stored = Arrays.copyOfRange(save, at.boxes, at.boxes + STORED * BOX_SIZE * at.boxCount);
        for (int i = 0; i < PARTY_SIZE + BOX_SIZE * at.boxCount && own < 0; ++i) {
            byte[] mon = i < PARTY_SIZE ? decode(save, at.party + i * PARTY_MON, true) : decode(stored, (i - PARTY_SIZE) * STORED, false);
            // Grass 722 to 724, fire to 727, water to 730.
            if (mon != null && u16(mon, 8) >= 722 && u16(mon, 8) <= 730) own = (u16(mon, 8) - 722) / 3;
        }
        if (own < 0) return false;
        String last = name(species, 724 + 3 * ((own + (weak ? 2 : 1)) % 3), null);
        for (Member member : team) if (member.species().equals(last)) return true;
        return false;
    }

    /**
     * A trainer's members, or null when the files are not as expected. Before Alola: 8 bytes each (level at 2, species
     * at 4, form at 6), then an item and four moves if the trainer's first byte says so (bits 1 and 0), and how many in
     * the byte before the items. In Alola 32 bytes each (level at 14, species at 16, form at 18, moves at 24).
     */
    private List<Member> team(byte[] trainer, byte[] data) {
        if (trainer.length < 8) return null;
        int format = trainer[0] & 3, count = trainer[at == ORAS ? 7 : 3] & 0xFF;
        int size = at.alola() ? 32 : 8 + (format & 2) + (format & 1) * 8;
        if (count < 1 || count > PARTY_SIZE || data.length < count * size) return null;
        List<Member> out = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            int from = size * i, level = at.alola() ? data[from + 14] & 0xFF : u16(data, from + 2);
            int kind = u16(data, from + (at.alola() ? 16 : 4)), form = u16(data, from + (at.alola() ? 18 : 6));
            if (kind < 1 || kind > at.last || level < 1 || level > 100) return null;
            List<Move> known = new ArrayList<>();
            for (int m = 0; m < 4 && (at.alola() || (format & 1) != 0); ++m) {
                int move = u16(data, from + (at.alola() ? 24 : 8 + (format & 2)) + 2 * m);
                if (move == 0) continue;
                int pp = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
                known.add(new Move(name(moves, move, "Move " + move), pp, pp));
            }
            out.add(foe(kind, form, 3, level, 0, 0, known));
        }
        return out;
    }

    // --- the player's cartridge ---

    /**
     * Starts getting the game's data on a thread of its own (from the pack, or building that), as the readers are asked
     * from the emulator's side; until it is ready the screens show what they show for an unreadable game.
     */
    private void load() {
        if (loaded || loading) return;
        loading = true;
        Thread thread = new Thread(() -> {
            GamePack pack = null;
            try {
                pack = prepare();
            } catch (RuntimeException | OutOfMemoryError error) {
                Logs.w("Could not prepare the 3DS game's data", error);
            }
            synchronized (ThreeDsReader.this) {
                if (pack != null) restore(pack);
                loaded = true;
            }
        }, "game-data");
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.setDaemon(true);
        thread.start();
    }

    /** The game's data pack: the one kept, else built from the cartridge (and its mod) now. Not on the emulator's side. */
    GamePack prepare() {
        return GamePacks.get(packFile, FORMAT, () -> new ThreeDsReader(rom, saves, mod, packFile, title, at).readCartridge());
    }

    /** Reads what the screens need from the cartridge, with the mod's files in place of its own; null when nothing is readable. */
    private GamePack readCartridge() throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            Cartridge cart = new Cartridge(file, mod);
            byte[][] text = cart.archive(at.text, at.species, at.moves, at.items, at.places);
            species = messages(text[at.species]);
            moves = messages(text[at.moves]);
            items = messages(text[at.items]);
            places = messages(text[at.places]);
            if (species.length <= at.last) return null;
            byte[][] base = cart.archive(at.personal);
            // Checked by the first species, whose HP and strength are the same in every game.
            if (base.length > at.last && base[1].length >= 0x22 && base[1][0] == 45 && base[1][1] == 49) personal = base;
            basePp = basePp(cart.archive(at.move));
            int size = at.alola() ? 0x54 : 56;
            zoneTable = zones(at.alola() ? cart.archive(at.zones, 0) : cart.archive(at.zones), size);
            if (zoneTable != null) {
                try {
                    mapFile = cart.archive(at.story.map, 0)[0];
                    if (!at.alola()) spotFile = cart.archive(at.story.spots, 0)[0];
                } catch (IOException | RuntimeException error) {
                    Logs.w("Could not read the 3DS game's map", error);
                }
            }
            byte[] code = cart.code();
            int table = iconTable(code, at.alola() ? new int[]{1, 2, 3, 5, 6, 7, 10, 11, 12} : new int[]{1, 2, 4, 5, 6, 9, 10, 11, 13});
            if (table >= 0) {
                iconNumbers = iconNumbers(code, table);
                icons = cart.archive(at.icons);
            } else Logs.w("The icons' order was not found");
            if (at.badgeArt >= 0) badgeArt = badges(cart.archive(at.badgeArt, 0)[0]);
            Story story = at.story;
            try {
                trainerFiles = cart.plain(story.trainers);
                teamFiles = cart.plain(story.teams);
                byte[][] names = story.classes < 0 ? cart.archive(at.text, story.names) : cart.archive(at.text, story.names, story.classes);
                trainerNames = messages(names[story.names]);
                if (story.classes >= 0) trainerClasses = messages(names[story.classes]);
            } catch (IOException | RuntimeException error) {
                Logs.w("Could not read the 3DS game's trainers", error);
            }
            if (cart.modded) notes.add("with its mod");
            return pack();
        }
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
        pack.put("zones.bin", zoneTable);
        pack.put("map.bin", mapFile);
        pack.put("map-spots.bin", spotFile);
        if (iconNumbers != null) {
            List<Integer> flat = new ArrayList<>();
            for (int[] numbers : iconNumbers) {
                flat.add(numbers.length);
                for (int number : numbers) flat.add(number);
            }
            int[] out = new int[flat.size()];
            for (int i = 0; i < out.length; ++i) out[i] = flat.get(i);
            pack.putInts("icon-numbers.i32", out);
            pack.putFiles("icons.files", icons);
        }
        pack.putIcons("badges.i32", badgeArt);
        pack.putFiles("trainers.files", trainerFiles);
        pack.putFiles("trainer-teams.files", teamFiles);
        pack.putText("trainer-names.txt", trainerNames);
        pack.putText("trainer-classes.txt", trainerClasses);
        notes.add(title + ": " + species.length + " species, " + moves.length + " moves, " + items.length + " items, "
                + places.length + " places");
        notes.add("base data " + (personal != null) + ", PP " + (basePp != null) + ", icons " + (icons == null ? 0 : icons.length)
                + ", badges " + (badgeArt != null) + ", map " + (mapFile != null) + ", trainers " + (trainerFiles == null ? 0 : trainerFiles.length));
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
        int[] flat = pack.ints("icon-numbers.i32");
        icons = pack.files("icons.files");
        if (flat != null && icons != null) {
            List<int[]> numbers = new ArrayList<>();
            for (int i = 0; i < flat.length && i + flat[i] < flat.length; i += 1 + flat[i]) {
                numbers.add(Arrays.copyOfRange(flat, i + 1, i + 1 + flat[i]));
            }
            iconNumbers = numbers.toArray(new int[0][]);
        } else icons = null;
        badgeArt = pack.icons("badges.i32");
        trainerFiles = pack.files("trainers.files");
        teamFiles = pack.files("trainer-teams.files");
        trainerNames = pack.text("trainer-names.txt");
        trainerClasses = pack.text("trainer-classes.txt");
        byte[] zones = pack.bytes("zones.bin");
        int size = at.alola() ? 0x54 : 56;
        if (zones != null && species != null && places != null) {
            zonePlaces = new int[zones.length / size];
            for (int i = 0; i < zonePlaces.length; ++i) zonePlaces[i] = u16(zones, size * i + 0x1C) & 0x1FF;
            regionMap = map(pack.bytes("map.bin"), pack.bytes("map-spots.bin"), zones);
        }
        Logs.i("3DS companion: " + title + ", " + (species == null ? 0 : species.length) + " species, icons "
                + (icons == null ? 0 : icons.length) + ", badges " + (badgeArt != null) + ", map " + (regionMap != null)
                + ", trainers " + (trainerFiles == null ? 0 : trainerFiles.length) + ", first " + name(species, 1, "?"));
    }

    /**
     * The table of the zones, [size] bytes each, with the number of its place's name in each. Before Alola it comes after the zones'
     * own files, so it is the file that has one entry for each file before it.
     */
    private byte[] zones(byte[][] files, int size) {
        for (int f = 0; f < files.length; ++f) {
            byte[] table = files[f];
            if (table == null || table.length == 0 || (at.alola() ? table.length % size != 0 : f == 0 || table.length != size * f)) continue;
            return table;
        }
        return null;
    }

    private ThreeDsMap map(byte[] pack, byte[] spots, byte[] zones) {
        if (pack == null || !at.alola() && spots == null) return null;
        try {
            if (at.alola()) return ThreeDsMap.islands(pack, zones, at == USUM);
            String picture = at == XY ? "townmap_bg1.bclim" : "poke_navi_map.bclim";
            return ThreeDsMap.region(pack, picture, spots, at.story.spotSize, zones);
        } catch (RuntimeException error) {
            Logs.w("Could not read the 3DS game's map", error);
            return null;
        }
    }

    /** Each move's base PP: one file a move, or one file that starts with where each move's data is. */
    private static byte[] basePp(byte[][] files) {
        byte[] pack = files.length == 1 ? files[0] : null;
        int count = pack == null ? files.length : u16(pack, 2);
        byte[] out = new byte[count];
        for (int m = 0; m < count; ++m) {
            byte[] from = pack == null ? files[m] : pack;
            int start = pack == null ? 0 : (int) u32(pack, 4 + 4 * m);
            if (start + 5 < from.length) out[m] = from[start + 5];
        }
        return count > 1 && out[1] == 35 ? out : null; // The first move has 35 in every game.
    }

    /**
     * The program's table of which icon a species has, 16 bytes each: the usual icon, the female one, the address
     * of a list for all its forms, and how many that has. Found by the icons of the [first] nine species.
     */
    private static int iconTable(byte[] code, int[] first) {
        outer:
        for (int i = 16; i + 16 * 1000 <= code.length; i += 4) {
            for (int s = 0; s < first.length; ++s) {
                if (u16(code, i + 16 * s) != first[s] || u16(code, i + 16 * s + 2) != first[s]) continue outer;
            }
            return i - 16;
        }
        return -1;
    }

    /**
     * Per species from the program's table at [table]: its icon, the female one, then the list for its forms when the
     * entry has one inside the program.
     */
    private int[][] iconNumbers(byte[] code, int table) {
        int[][] out = new int[at.last + 1][];
        for (int kind = 0; kind <= at.last; ++kind) {
            int entry = table + 16 * kind, forms = u16(code, entry + 12);
            long list = u32(code, entry + 4) - 0x100000;
            boolean listed = forms > 1 && list > 0 && list + 2L * forms <= code.length;
            int[] numbers = new int[2 + (listed ? forms : 0)];
            numbers[0] = u16(code, entry);
            numbers[1] = u16(code, entry + 2);
            for (int f = 0; listed && f < forms; ++f) numbers[2 + f] = u16(code, (int) list + 2 * f);
            out[kind] = numbers;
        }
        return out;
    }

    private Icon icon(int kind, int form, boolean female) {
        if (icons == null || iconNumbers == null || kind < 1 || kind > at.last || kind >= iconNumbers.length) return null;
        int[] numbers = iconNumbers[kind];
        int number = numbers[female ? 1 : 0];
        if (form > 0 && 2 + form < numbers.length) number = numbers[2 + form];
        return number <= 0 || number >= icons.length ? null : iconCache.computeIfAbsent(number, n -> at.alola() ? picture(icons[n]) : paletted(icons[n]));
    }

    /**
     * An icon before Alola: how many colours, then those (5 bits each, 1 for whether it shows), then 64 by 32 pixels
     * of 4 bits, or of 8 when there are more than 16 colours, in squares of 8 by 8 in Morton order.
     */
    private static Icon paletted(byte[] image) {
        if (image.length < 4 + 0x28 || u16(image, 0) != 2 || !ascii(image, image.length - 0x28, 4).equals("CLIM")) return null;
        int count = u16(image, 2), pixels = 4 + 2 * count;
        boolean small = count <= 16;
        if (pixels + (small ? 1024 : 2048) > image.length) return null;
        int[] out = new int[40 * 40];
        for (int i = 0; i < 2048; ++i) {
            int tile = i >> 6, value = small ? image[pixels + i / 2] >> (i % 2 == 0 ? 4 : 0) & 15 : image[pixels + i] & 0xFF;
            int across = tile % 8 * 8 + (i & 1 | i >> 1 & 2 | i >> 2 & 4);
            int down = tile / 8 * 8 + (i >> 1 & 1 | i >> 2 & 2 | i >> 3 & 4);
            if (across >= 40 || value >= count) continue;
            int colour = u16(image, 4 + 2 * value);
            if ((colour & 1) != 0) out[(down + 4) * 40 + across] = argb(colour);
        }
        return new Icon(40, 40, List.of(out));
    }

    /**
     * The eight badges from the trainer card's pictures, badge_01.bclim to badge_08.bclim in the one "darc" folder of
     * that file: 32 bits a pixel (alpha, blue, green, red), rows of a power of two, in squares of 8 by 8 in Morton order.
     */
    private static List<Icon> badges(byte[] file) {
        final int size = 96;
        int[][] art = new int[8][];
        for (int d = 0; d + 0x1C <= file.length; d += 4) {
            if (!ascii(file, d, 4).equals("darc")) continue;
            int table = d + (int) u32(file, d + 0x10), count = (int) u32(file, table + 8), names = table + 12 * count;
            for (int e = 0; e < count; ++e) {
                long name = u32(file, table + 12 * e);
                if (name >> 24 != 0) continue; // A folder.
                String title = text(file, names + (int) name, 14);
                if (!title.matches("badge_0[1-8]\\.bclim?")) continue;
                int at = d + (int) u32(file, table + 12 * e + 4), length = (int) u32(file, table + 12 * e + 8);
                int foot = at + length - 0x28, width = u16(file, foot + 0x1C), height = u16(file, foot + 0x1E);
                if (u32(file, foot + 0x20) != 9 || width > size || height > size) return null;
                int across = Integer.highestOneBit(Math.max(8, width) * 2 - 1);
                int[] out = new int[size * size];
                for (int i = 0; i < (length - 0x28) / 4; ++i) {
                    int tile = i >> 6, x = tile % (across / 8) * 8 + (i & 1 | i >> 1 & 2 | i >> 2 & 4);
                    int y = tile / (across / 8) * 8 + (i >> 1 & 1 | i >> 2 & 2 | i >> 3 & 4), p = at + 4 * i;
                    if (x >= width || y >= height || file[p] == 0) continue;
                    out[(y + (size - height) / 2) * size + x + (size - width) / 2] = (file[p] & 0xFF) << 24 | (file[p + 3] & 0xFF) << 16
                            | (file[p + 2] & 0xFF) << 8 | file[p + 1] & 0xFF;
                }
                art[title.charAt(7) - '1'] = out;
            }
        }
        for (int[] each : art) if (each == null) return null;
        return DsImage.centred(art, size);
    }

    private static int argb(int colour) {
        return 0xFF000000 | scale(colour >> 11 & 31) << 16 | scale(colour >> 6 & 31) << 8 | scale(colour >> 1 & 31);
    }

    /**
     * An icon of 40 by 30 in a picture of 64 by 32, 16 bits a pixel (5 for each colour, 1 for whether it shows).
     * It is kept on its side, in squares of 8 by 8 with the pixels of each in Morton order.
     */
    private static Icon picture(byte[] image) {
        if (image.length != 0x1000 + 0x28 || !ascii(image, 0x1000, 4).equals("FLIM")) return null;
        int[] out = new int[40 * 40];
        for (int i = 0; i < 2048; ++i) {
            int pixel = u16(image, 2 * i), tile = i >> 6;
            int down = 31 - (tile % 4 * 8 + (i & 1 | i >> 1 & 2 | i >> 2 & 4));
            int across = tile / 4 * 8 + (i >> 1 & 1 | i >> 2 & 2 | i >> 3 & 4);
            if ((pixel & 1) == 0 || across >= 40) continue;
            out[(down + 4) * 40 + across] = argb(pixel);
        }
        return new Icon(40, 40, List.of(out));
    }

    private static int scale(int five) { return five << 3 | five >> 2; }

    /**
     * A decrypted 3DS game: its program, and the archives of its main file system. Where the game has a mod, a file the
     * mod has (romfs/a/x/y/z, exefs/code.bin) is read in place of the cartridge's, and the program is patched as the mod
     * says (code.ips), as the core does.
     */
    private static final class Cartridge {
        final RandomAccessFile file;
        final long program, folders, files, content;
        final File mod;
        /** Whether anything was read from the mod. */
        boolean modded;

        Cartridge(RandomAccessFile file, File mod) throws IOException {
            this.file = file;
            this.mod = mod;
            program = program(file);
            long at = program + u32(bytes(file, program + 0x1B0, 4), 0) * 0x200;
            byte[] hashes = bytes(file, at, 0x60);
            if (!ascii(hashes, 0, 4).equals("IVFC")) throw new IOException("No readable files in this game");
            long block = 1L << u32(hashes, 0x4C);
            long system = at + (0x60 + u32(hashes, 8) + block - 1 & -block);
            byte[] head = bytes(file, system, 0x28);
            folders = system + u32(head, 0x0C);
            files = system + u32(head, 0x1C);
            content = system + u32(head, 0x24);
        }

        /** Where the game's own part starts: inside a cartridge image, or at the start of a lone program. */
        static long program(RandomAccessFile file) throws IOException {
            byte[] head = bytes(file, 0, 0x200);
            long at = ascii(head, 0x100, 4).equals("NCSD") ? u32(head, 0x120) * 0x200 : 0;
            if (!ascii(bytes(file, at + 0x100, 4), 0, 4).equals("NCCH")) throw new IOException("Not a 3DS game");
            return at;
        }

        /** The program as the game runs it: the mod's if it has one, else the cartridge's, then the mod's patch applied. */
        byte[] code() throws IOException {
            File own = mod == null ? null : new File(mod, "exefs/code.bin");
            byte[] code = own != null && own.isFile() && own.length() < 64 << 20 ? Files.readAllBytes(own.toPath()) : null;
            modded |= code != null;
            if (code == null) code = cartridgeCode();
            for (String patch : new String[]{"exefs/code.ips", "code.ips"}) {
                File ips = mod == null ? null : new File(mod, patch);
                if (ips == null || !ips.isFile() || ips.length() > 16 << 20) continue;
                byte[] patched = ips(code, Files.readAllBytes(ips.toPath()));
                if (patched == null) {
                    Logs.w("The mod's program patch could not be read");
                    break;
                }
                modded = true;
                return patched;
            }
            return code;
        }

        /**
         * An IPS patch applied: "PATCH", then records of a 3-byte offset and a 2-byte length (big-endian) with that many
         * bytes, or a length of 0 then a 2-byte count of one byte repeated, until "EOF". Null when it is not one.
         */
        static byte[] ips(byte[] code, byte[] patch) {
            if (patch.length < 8 || !ascii(patch, 0, 5).equals("PATCH")) return null;
            byte[] out = code;
            int at = 5;
            while (at + 3 <= patch.length) {
                if (ascii(patch, at, 3).equals("EOF")) return out;
                if (at + 5 > patch.length) return null;
                int offset = (patch[at] & 0xFF) << 16 | (patch[at + 1] & 0xFF) << 8 | patch[at + 2] & 0xFF;
                int length = (patch[at + 3] & 0xFF) << 8 | patch[at + 4] & 0xFF;
                at += 5;
                boolean run = length == 0;
                if (run) {
                    if (at + 3 > patch.length) return null;
                    length = (patch[at] & 0xFF) << 8 | patch[at + 1] & 0xFF;
                } else if (at + length > patch.length) return null;
                if (offset + length > out.length) out = Arrays.copyOf(out, offset + length);
                if (run) {
                    Arrays.fill(out, offset, offset + length, patch[at + 2]);
                    at += 3;
                } else {
                    System.arraycopy(patch, at, out, offset, length);
                    at += length;
                }
                if (out == code) out = code.clone();
            }
            return null;
        }

        /** The cartridge's program, unpacked where the game says it is packed. */
        private byte[] cartridgeCode() throws IOException {
            boolean packed = (bytes(file, program + 0x20D, 1)[0] & 1) != 0;
            long at = program + u32(bytes(file, program + 0x1A0, 4), 0) * 0x200;
            byte[] head = bytes(file, at, 0x200);
            for (int i = 0; i < 10; ++i) {
                if (!ascii(head, 16 * i, 5).equals(".code")) continue;
                byte[] code = bytes(file, at + 0x200 + u32(head, 16 * i + 8), (int) u32(head, 16 * i + 12));
                byte[] plain = packed ? Gen5Reader.Blz.unpack(code) : code;
                if (plain == null) throw new IOException("The program could not be unpacked");
                return plain;
            }
            throw new IOException("No program in this game");
        }

        /** Where the archive a/x/y/z starts, for the number xyz. */
        private long find(int number) throws IOException {
            long folder = 0;
            for (String part : new String[]{"a", "" + number / 100, "" + number / 10 % 10}) {
                long next = u32(bytes(file, folders + folder + 8, 4), 0);
                while (true) {
                    if (next == 0xFFFFFFFFL) throw new IOException("No archive " + number);
                    byte[] entry = bytes(file, folders + next, 0x18);
                    if (name(folders + next + 0x18, u32(entry, 0x14)).equals(part)) break;
                    next = u32(entry, 4);
                }
                folder = next;
            }
            long next = u32(bytes(file, folders + folder + 12, 4), 0);
            while (next != 0xFFFFFFFFL) {
                byte[] entry = bytes(file, files + next, 0x20);
                if (name(files + next + 0x20, u32(entry, 0x1C)).equals("" + number % 10)) return content + u32(entry, 8);
                next = u32(entry, 4);
            }
            throw new IOException("No archive " + number);
        }

        private String name(long at, long length) throws IOException {
            return new String(bytes(file, at, (int) Math.min(length, 64)), StandardCharsets.UTF_16LE);
        }

        /** The files in an archive, unpacked; only those [wanted] when any are named, with null for the rest. */
        byte[][] archive(int number, int... wanted) throws IOException { return files(number, true, wanted); }

        /** The same as they lie there, for those that are never packed but may look it. */
        byte[][] plain(int number) throws IOException { return files(number, false); }

        private byte[][] files(int number, boolean packed, int... wanted) throws IOException {
            File own = mod == null ? null : new File(mod, "romfs/a/" + number / 100 + "/" + number / 10 % 10 + "/" + number % 10);
            if (own != null && own.isFile()) {
                modded = true;
                try (RandomAccessFile modFile = new RandomAccessFile(own, "r")) {
                    return files(modFile, 0, number, packed, wanted);
                }
            }
            return files(file, find(number), number, packed, wanted);
        }

        private static byte[][] files(RandomAccessFile file, long at, int number, boolean packed, int... wanted) throws IOException {
            byte[] start = bytes(file, at, 0x1C);
            if (!ascii(start, 0, 4).equals("CRAG")) throw new IOException("Not an archive: " + number);
            int head = u16(start, 4);
            long data = u32(start, 0x10);
            byte[] lists = bytes(file, at, (int) data);
            int count = u16(lists, head + 8), entries = head + (int) u32(lists, head + 4) + 12;
            byte[][] out = new byte[count][];
            for (int i = 0; i < count; ++i) {
                boolean skip = wanted.length > 0;
                for (int each : wanted) if (each == i) skip = false;
                if (skip) continue;
                // A bit for each language the file comes in, then start, end and length for each; the first is enough.
                int entry = entries + (int) u32(lists, head + 12 + 4 * i);
                byte[] raw = u32(lists, entry) == 0 ? new byte[0]
                        : bytes(file, at + data + u32(lists, entry + 4), (int) u32(lists, entry + 12));
                byte[] plain = packed && raw.length > 8 && raw[0] == 0x11 ? Gen5Reader.Lz.unpack(raw) : raw;
                out[i] = plain == null ? raw : plain;
            }
            return out;
        }
    }

    /** A message file: per entry an offset and a length; its characters are XORed with a key that turns left by 3 bits. */
    private static String[] messages(byte[] data) {
        int count = u16(data, 2), section = (int) u32(data, 12), start = 0x7C89;
        String[] out = new String[count];
        for (int i = 0; i < count; ++i) {
            int from = section + (int) u32(data, section + 4 + 8 * i), length = u16(data, section + 8 + 8 * i), key = start;
            int[] chars = new int[length];
            for (int j = 0; j < length; ++j) {
                chars[j] = u16(data, from + 2 * j) ^ key;
                key = (key << 3 | key >> 13) & 0xFFFF;
            }
            out[i] = text(chars);
            start = start + 0x2983 & 0xFFFF;
        }
        return out;
    }

    // --- small things ---

    private static String text(byte[] bytes, int off, int max) {
        int[] chars = new int[max];
        for (int i = 0; i < max; ++i) chars[i] = u16(bytes, off + 2 * i);
        return text(chars).trim();
    }

    private static String text(int[] chars) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chars.length && chars[i] != 0; ++i) {
            int c = chars[i];
            if (c == 0x10 && i + 1 < chars.length) i += 1 + chars[i + 1]; // A command: how long it is, and what it says.
            else if (c == 0xE08E) out.append('♂');
            else if (c == 0xE08F) out.append('♀');
            else if (c >= 0x20 && (c < 0xD800 || c >= 0xF900)) out.append((char) c);
        }
        return out.toString();
    }

    /** The games' own stream: each 16-bit word XORed with the high half of a linear generator. */
    private static byte[] crypt(byte[] data, int off, int length, long seed) {
        byte[] out = new byte[length];
        int state = (int) seed;
        for (int i = 0; i < length; i += 2) {
            state = state * 0x41C64E6D + 0x6073;
            int word = u16(data, off + i) ^ state >>> 16;
            out[i] = (byte) word;
            out[i + 1] = (byte) (word >>> 8);
        }
        return out;
    }

    private static byte[] bytes(RandomAccessFile file, long at, int length) throws IOException {
        if (at < 0 || length < 0 || length > 64 << 20 || at + length > file.length()) throw new IOException("Outside the game file");
        byte[] out = new byte[length];
        file.seek(at);
        file.readFully(out);
        return out;
    }

    private static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    private static long u32(byte[] b, int off) { return u16(b, off) | (long) u16(b, off + 2) << 16; }
}
