package org.delta.android;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.zip.CRC32;

/**
 * The team in the Game Boy games: Red, Blue and Yellow (first generation) and Gold, Silver and Crystal
 * (second), Western releases.
 *
 * Addresses: pret's pokered / pokeyellow / pokegold / pokecrystal symbol files (US). The records are
 * plain, with no checksum, so each one is checked against the party's species list, level and HP;
 * other releases that moved their memory show a notice rather than nonsense. Names come from the
 * player's ROM: at the US address when it holds a name table, otherwise found by searching for one.
 *
 * The bosses' teams and the region map (see [TownMap]) come from the ROM too, found by the shape of their
 * tables and the code that reads them rather than at fixed addresses.
 *
 * The PC boxes other than the current one live only in cartridge RAM, which the Game Boy core publishes
 * in its memory map at 0xA000 as one flat block (bank n at 0xA000 + n * 0x2000), so it is read there.
 */
final class GameBoyReader extends GameInfo {
    private static final int NAME = 11, SPECIES_NAME = 10, END = 0x50, EGG = 0xFD, LIST_END = 0xFF;
    private static final int BOX_SIZE = 20, BOX_NAME = 9, SRAM = 0xA000, SRAM_SIZE = 0x8000, BANK = 0x2000;

    /**
     * Where each game keeps the rest, in work RAM unless said otherwise (-1: this game has none).
     * [box] is the current box: wBoxCount in work RAM for the first generation, sBox in cartridge RAM
     * (as an offset into it) for the second.
     */
    private record Layout(int name, int money, int badges, int time, int bag, int keyItems, int balls, int tms,
                          int pcItems, int caught, int seen, int box, int boxNumber, int boxNames, int battle,
                          int enemy, int enemyName) {}

    /**
     * Where each game keeps the player's place and how far along the road ahead they are, in work RAM
     * (-1: this game has none). [map] is the map number (first generation), or the map group and number
     * (second), and [backup] the group and number it came from; [size] the map's height and width in
     * blocks; [gender] Crystal's wPlayerGender; [events] wEventFlags; [starter] wRivalStarter and [rival]
     * wRivalName; [hall] wNumHoFTeams. [later] is Yellow or Crystal, whose ROMs are laid out differently.
     */
    private record Journey(boolean later, int map, int backup, int size, int gender, int events, int starter,
                           int rival, int hall) {}

    private final boolean second;
    private final int count, mons, nicknames, stride;
    private final long speciesNamesAt, moveNamesAt;
    private final Layout where;
    private final Journey journey;
    private final File rom;
    private String[] speciesNames, moveNames, itemNames;
    private int[] tmMoves, dexOrder, johtoOrder;
    private List<Icon> badgeArt;
    private byte[] basePp;
    private TownMap townMap;
    /** The bosses' names and teams as the ROM sets them, in the road's order; null when not all were found. */
    private List<Fighter> fighters;
    private boolean namesLoaded;

    private GameBoyReader(File rom, boolean second, int count, int mons, int nicknames,
                          long speciesNamesAt, long moveNamesAt, Layout where, Journey journey) {
        this.rom = rom;
        this.second = second;
        this.count = count;
        this.mons = mons;
        this.nicknames = nicknames;
        this.stride = second ? 48 : 44;
        this.speciesNamesAt = speciesNamesAt;
        this.moveNamesAt = moveNamesAt;
        this.where = where;
        this.journey = journey;
    }

    /** By the cartridge title at 0x134; 0x14A is 0 on Japanese carts, which are not read. */
    static GameInfo detect(byte[] header, File rom) {
        if (header[0x14A] == 0) return null;
        String title = ascii(header, 0x134, 16);
        // wPartyCount, wPartyMons, wPartyMonNicks; then the ROM's species and move name tables; then the rest.
        if (title.startsWith("POKEMON RED") || title.startsWith("POKEMON BLUE")) {
            return new GameBoyReader(rom, false, 0xD163, 0xD16B, 0xD2B5, rom(0x07, 0x421E), rom(0x2C, 0x4000),
                    new Layout(0xD158, 0xD347, 0xD356, 0xDA41, 0xD31D, -1, -1, -1, 0xD53A, 0xD2F7, 0xD30A,
                            0xDA80, 0xD5A0, -1, 0xD057, 0xCFE5, 0xCFDA),
                    new Journey(false, 0xD35E, -1, 0xD368, -1, 0xD747, 0xD715, 0xD34A, 0xD5A2));
        }
        if (title.startsWith("POKEMON YELLOW")) {
            return new GameBoyReader(rom, false, 0xD162, 0xD16A, 0xD2B4, rom(0x3A, 0x4000), rom(0x2F, 0x4000),
                    new Layout(0xD157, 0xD346, 0xD355, 0xDA40, 0xD31C, -1, -1, -1, 0xD539, 0xD2F6, 0xD309,
                            0xDA7F, 0xD59F, -1, 0xD056, 0xCFE4, 0xCFD9),
                    new Journey(true, 0xD35D, -1, 0xD367, -1, 0xD746, 0xD714, 0xD349, 0xD5A1));
        }
        if (title.startsWith("POKEMON_GLD") || title.startsWith("POKEMON_SLV")) {
            return new GameBoyReader(rom, true, 0xDA22, 0xDA2A, 0xDB8C, rom(0x6C, 0x4B74), rom(0x6C, 0x5574),
                    new Layout(0xD1A3, 0xD573, 0xD57C, 0xD1EB, 0xD5B7, 0xD5E1, 0xD5FC, 0xD57E, 0xD616, 0xDBE4,
                            0xDC04, sram(1, 0xAD6C), 0xD8BC, 0xD8BF, 0xD116, 0xD0EF, 0xCAF6),
                    new Journey(false, 0xDA00, 0xD9F6, -1, -1, 0xD7B7, -1, -1, -1));
        }
        if (title.startsWith("PM_CRYSTAL")) {
            return new GameBoyReader(rom, true, 0xDCD7, 0xDCDF, 0xDE41, rom(0x14, 0x7384), rom(0x72, 0x5F29),
                    new Layout(0xD47D, 0xD84E, 0xD857, 0xD4C4, 0xD892, 0xD8BC, 0xD8D7, 0xD859, 0xD8F1, 0xDE99,
                            0xDEB9, sram(1, 0xAD10), 0xDB72, 0xDB75, 0xD22D, 0xD206, 0xC616),
                    new Journey(true, 0xDCB5, 0xDCAD, -1, 0xD472, 0xDA72, -1, -1, -1));
        }
        return null;
    }

    /** A banked ROM address (bank:addr, as in the .sym files) as a file offset. */
    private static long rom(int bank, int address) { return bank * 0x4000L + (address & 0x3FFF); }

    /** A banked cartridge RAM address (bank:addr, as in the .sym files) as an offset into the whole of it. */
    private static int sram(int bank, int address) { return bank * BANK + (address - SRAM); }

    @Override Team team(Memory memory) {
        // The team lives in work RAM bank 1; Color games switch banks, so a read can land mid-switch.
        byte[] list = memory.read(count, 1 + PARTY_SIZE + 1);
        if (list == null) return unreadable();
        int size = list[0] & 0xFF;
        if (size == 0) return noTeam();
        if (size > PARTY_SIZE || (list[1 + size] & 0xFF) != LIST_END) return unreadable();
        byte[] raw = memory.read(mons, size * stride);
        byte[] names = memory.read(nicknames, size * NAME);
        if (raw == null || names == null) return unreadable();
        loadNames();
        List<Member> members = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            Member member = decode(raw, i * stride, list[1 + i] & 0xFF, names, i * NAME);
            if (member == null) return unreadable();
            members.add(member);
        }
        return new Team(members, null);
    }

    private Member decode(byte[] raw, int off, int listed, byte[] names, int nameAt) {
        int kind = raw[off] & 0xFF;
        boolean egg = second && listed == EGG;
        if (!species(kind) || (!egg && kind != listed)) return null;
        int level = raw[off + (second ? 31 : 33)] & 0xFF;
        int hp = u16be(raw, off + (second ? 34 : 1)), maxHp = u16be(raw, off + (second ? 36 : 34));
        if (level < 1 || level > 100 || maxHp == 0 || hp > maxHp) return null;
        List<Move> known = egg ? List.of() : moves(raw, off + (second ? 2 : 8), off + (second ? 23 : 29));
        // Red, Blue and Yellow keep the types in the record (bytes 5 and 6); Gold, Silver and Crystal do not.
        List<String> types = second || egg ? List.of() : types(GB_TYPES, raw[off + 5] & 0xFF, raw[off + 6] & 0xFF);
        return member(kind, egg, text(names, nameAt, NAME), level, hp, maxHp,
                status(raw[off + (second ? 32 : 4)] & 0xFF), known, types);
    }

    /**
     * A member in a box: the first generation's 33-byte record (HP at 1, level at 3, status at 4, types
     * at 5 and 6, moves at 8, PP at 29) has no maximum HP, so it is 0; the second's 32 bytes (moves at 2,
     * PP at 23, level at 31) have no HP at all.
     */
    private Member stored(byte[] raw, int off, int listed, byte[] names, int nameAt) {
        int kind = raw[off] & 0xFF;
        boolean egg = second && listed == EGG;
        if (!species(kind) || (!egg && kind != listed)) return null;
        int level = raw[off + (second ? 31 : 3)] & 0xFF;
        if (level < 1 || level > 100) return null;
        List<Move> known = egg ? List.of() : moves(raw, off + (second ? 2 : 8), off + (second ? 23 : 29));
        if (second) return member(kind, egg, text(names, nameAt, NAME), level, 0, 0, null, known, List.of());
        return member(kind, false, text(names, nameAt, NAME), level, u16be(raw, off + 1), 0,
                status(raw[off + 4] & 0xFF), known, types(GB_TYPES, raw[off + 5] & 0xFF, raw[off + 6] & 0xFF));
    }

    private Member member(int kind, boolean egg, String nickname, int level, int hp, int maxHp, String status,
                          List<Move> known, List<String> types) {
        // First generation names are indexed by the game's internal number, from 1; second by the
        // national number, also from 1.
        String kindName = egg ? "Egg" : name(speciesNames, kind - 1, "No. " + kind);
        if (egg) nickname = kindName;
        return new Member(nickname.isEmpty() ? kindName : nickname, kindName, level, hp, maxHp, egg, status,
                known, null, types, null);
    }

    /** A species number this game has: internal 1-190 in the first generation, national 1-251 in the second. */
    private boolean species(int kind) { return kind >= 1 && kind <= (second ? 251 : 190); }

    /** Four move numbers at [movesAt] and their PP bytes at [ppAt]; empty slots are 0. */
    private List<Move> moves(byte[] raw, int movesAt, int ppAt) {
        List<Move> known = new ArrayList<>();
        for (int m = 0; m < 4; ++m) {
            int move = raw[movesAt + m] & 0xFF;
            if (move == 0) continue;
            // Current PP in the low six bits, PP Ups used in the top two; each Up adds a fifth, at most 7.
            int pp = raw[ppAt + m] & 0xFF;
            int base = basePp != null && move < basePp.length ? basePp[move] & 0xFF : 0;
            known.add(new Move(name(moveNames, move, "Move " + move), pp & 0x3F,
                    base + Math.min(base / 5, 7) * (pp >> 6)));
        }
        return known;
    }

    /** Type numbers in the Game Boy games (pret's constants/type_constants.asm). */
    private static final String[] GB_TYPES = new String[28];
    static {
        String[] low = {"Normal", "Fighting", "Flying", "Poison", "Ground", "Rock", null, "Bug", "Ghost", "Steel"};
        System.arraycopy(low, 0, GB_TYPES, 0, low.length);
        String[] high = {"Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon", "Dark"};
        System.arraycopy(high, 0, GB_TYPES, 20, high.length);
    }

    // --- the player ---

    /**
     * Name, money (three bytes: binary-coded decimal in the first generation, plain big-endian in the
     * second), badges (one byte of bits; the second generation has a Johto and a Kanto byte) and play time.
     * The place is left out when the memory there does not name a map this game has.
     */
    @Override Trainer trainer(Memory memory) {
        loadNames();
        byte[] name = memory.read(where.name, NAME), money = memory.read(where.money, 3);
        byte[] badges = memory.read(where.badges, 2), time = memory.read(where.time, 3);
        if (name == null || money == null || badges == null || time == null) return null;
        long cash = second ? (money[0] & 0xFFL) << 16 | (money[1] & 0xFF) << 8 | (money[2] & 0xFF) : bcd(money);
        int earned = Integer.bitCount(badges[0] & 0xFF) + (second ? Integer.bitCount(badges[1] & 0xFF) : 0);
        // First generation: hours, a "maxed" flag, minutes; second: hours (two bytes), minutes.
        int hours = second ? u16be(time, 0) : time[0] & 0xFF, minutes = time[2] & 0xFF;
        String player = text(name, 0, NAME);
        boolean sane = cash >= 0 && cash <= 999999 && minutes < 60 && hours <= 999;
        int place = sane ? place(memory) : -1;
        String location = place < 0 ? null : townMap.name(place);
        Trainer found = sane ? new Trainer(player.isEmpty() ? null : player, location, cash, earned, second ? 16 : 8,
                time(hours, minutes)) : new Trainer(null, null, -1, -1, second ? 16 : 8, null);
        if (townMap != null) {
            byte[] gender = journey.gender < 0 ? null : memory.read(journey.gender, 1);
            found = found.with(townMap.draw(place, gender != null && (gender[0] & 1) != 0));
        }
        return badgeArt == null ? found : found.withBadges(badgeArt);
    }

    /**
     * The player's place on the region map, or -1. The first generation's map number is taken only with a
     * map loaded (its size is not 0); the second's places link rooms and the like where the player came
     * from, as its own map does.
     */
    private int place(Memory memory) {
        if (townMap == null) return -1;
        byte[] map = memory.read(journey.map, 2);
        if (map == null) return -1;
        if (!second) {
            byte[] size = memory.read(journey.size, 2);
            return size == null || size[0] == 0 || size[1] == 0 ? -1 : townMap.place(map[0] & 0xFF);
        }
        int place = townMap.place(map[0] & 0xFF, map[1] & 0xFF);
        if (place != 0) return place;
        byte[] from = memory.read(journey.backup, 2);
        place = from == null ? -1 : townMap.place(from[0] & 0xFF, from[1] & 0xFF);
        return place == 0 ? -1 : place;
    }

    /** Six decimal digits, two to a byte; -1 when a nibble is not a digit. */
    private static long bcd(byte[] b) {
        long out = 0;
        for (int i = 0; i < 3; ++i) {
            int hi = (b[i] & 0xF0) >> 4, lo = b[i] & 0x0F;
            if (hi > 9 || lo > 9) return -1;
            out = out * 100 + hi * 10 + lo;
        }
        return out;
    }

    // --- the road ahead: gym leaders, the Elite Four, the champion and what follows ---

    /**
     * A boss: its trainer class and number within it (pret's constants/trainer_constants.asm), its place
     * (a map number in the first generation, a landmark in the second, counted as Crystal does), the badge
     * that shows it beaten or -1, and else its event flag (constants/event_flags.asm, event_constants.asm).
     */
    private record Rung(String title, int kind, int number, int place, int badge, int flag) {}

    /** A boss as the ROM sets them up; [name] null when the ROM's was not found. */
    private record Fighter(String name, List<Member> team) {}

    private static Rung gym(int number, int kind, int which, int place) {
        return new Rung("Gym " + number, kind, which, place, number - 1, -1);
    }

    private static Rung elite(int kind, int place, int flag) { return new Rung("Elite Four", kind, 1, place, -1, flag); }

    // The champion stands for three entries, one for each team the rival may have; the first is listed here.
    private static final Rung[] FIRST_ROAD = {
            gym(1, 0x22, 1, 2), gym(2, 0x23, 1, 3), gym(3, 0x24, 1, 5), gym(4, 0x25, 1, 6), gym(5, 0x26, 1, 7),
            gym(6, 0x28, 1, 10), gym(7, 0x27, 1, 8), gym(8, 0x1D, 3, 1),
            elite(0x2C, 9, 0x8E1), elite(0x21, 9, 0x8E9), elite(0x2E, 9, 0x8F1), elite(0x2F, 9, 0x8FE),
            new Rung("Champion", 0x2B, 1, 9, -1, 0x901)};
    private static final int SUMMIT = 0x762, GAME_CLEAR = 0x44;
    private static final Rung[] SECOND_ROAD = {
            gym(1, 1, 1, 6), gym(2, 3, 1, 12), gym(3, 2, 1, 16), gym(4, 4, 1, 22), gym(5, 6, 1, 27),
            gym(6, 7, 1, 33), gym(7, 5, 1, 36), gym(8, 8, 1, 41),
            elite(0x0B, 90, 0x5B8), elite(0x0F, 90, 0x5B9), elite(0x0D, 90, 0x5BA), elite(0x0E, 90, 0x5BB),
            new Rung("Champion", 0x10, 1, 90, -1, 0x5BC),
            gym(9, 0x11, 1, 51), gym(10, 0x12, 1, 55), gym(11, 0x13, 1, 61), gym(12, 0x15, 1, 71), gym(13, 0x1A, 1, 81),
            gym(14, 0x23, 1, 72), gym(15, 0x2E, 1, 84), gym(16, 0x40, 1, 49),
            new Rung("Final challenge", 0x3F, 1, 46, -1, SUMMIT)};

    /** Their own moves in the first generation's code: the rival's first and last members' third moves. */
    private static final int SKY_ATTACK = 143;
    private static final int[] RIVAL_MOVES = {59, 72, 126}; // Blizzard, Mega Drain, Fire Blast
    /** Red and Blue's internal numbers of the rival's starter, for teams 1, 2 and 3; Yellow keeps 1 to 3. */
    private static final int[] RIVAL_STARTERS = {0xB1, 0x99, 0xB0};

    private Rung[] road() { return second ? SECOND_ROAD : FIRST_ROAD; }

    /**
     * Leaders beaten by their badges; the Elite Four and champion by their event flags, which the games
     * clear for each new challenge, or by the Hall of Fame. The last fight of the second generation has no
     * flag of its own: its opponent is hidden once beaten, until the player enters the Hall of Fame again.
     */
    @Override Guide guide(Memory memory) {
        loadNames();
        if (fighters == null) return null;
        Rung[] road = road();
        byte[] badges = memory.read(where.badges, 2), events = memory.read(journey.events, 0x121);
        if (badges == null || events == null) return null;
        boolean clear;
        int team = -1;
        String rival = null;
        if (second) {
            clear = flag(events, GAME_CLEAR);
        } else {
            byte[] hall = memory.read(journey.hall, 1), starter = memory.read(journey.starter, 1);
            byte[] name = memory.read(journey.rival, NAME);
            if (hall == null || starter == null) return null;
            clear = hall[0] != 0;
            for (int i = 0; i < 3; ++i) if ((starter[0] & 0xFF) == (journey.later ? i + 1 : RIVAL_STARTERS[i])) team = i;
            if (name != null && letters(name, 0, NAME)) rival = text(name, 0, NAME);
        }
        List<Boss> bosses = new ArrayList<>();
        int next = -1;
        for (int i = 0; i < road.length; ++i) {
            Rung rung = road[i];
            boolean rivals = !second && i == road.length - 1;
            // Which team the rival has is not settled until they have chosen; then none is shown.
            Fighter fighter = rivals ? new Fighter(rival, team < 0 ? List.of() : fighters.get(i + team).team) : fighters.get(i);
            boolean beaten = rung.badge >= 0 ? (badges[rung.badge / 8] >> (rung.badge % 8) & 1) != 0
                    : rung.flag == SUMMIT ? clear && flag(events, SUMMIT) : clear || flag(events, rung.flag);
            // Gold and Silver have no Battle Tower, so the landmarks after it come one earlier.
            int place = second && !journey.later && rung.place > 29 ? rung.place - 1 : rung.place;
            bosses.add(new Boss(rung.title, fighter.name, townMap == null ? null : townMap.name(place), fighter.team, beaten));
            if (!beaten && next < 0) next = i;
        }
        return new Guide(bosses, next);
    }

    private static boolean flag(byte[] flags, int id) { return (flags[id / 8] >> (id % 8) & 1) != 0; }

    /**
     * Every boss's team, from the trainer classes' table of pointers: the first one by which all of them
     * read well, for a table that gives some nonsense is not to be trusted for the rest. Null when none does.
     */
    private List<Fighter> findFighters(byte[] image) {
        int classes = second ? journey.later ? 67 : 66 : 47;
        int stats = baseStats(image), learnsets = second ? -1 : pointers(image, 190, 0);
        if (stats < 0 || !second && learnsets < 0) return null;
        for (int table = pointers(image, classes, 0); table >= 0; table = pointers(image, classes, table + 1)) {
            List<Fighter> found = fighters(image, table, classes, stats, learnsets);
            if (found != null) return found;
        }
        return null;
    }

    private List<Fighter> fighters(byte[] image, int table, int classes, int stats, int learnsets) {
        String[] called = second ? null : classNames(image, classes);
        List<Fighter> out = new ArrayList<>();
        for (Rung rung : road()) {
            boolean rival = !second && rung.kind == 0x2B;
            for (int team = 0; team < (rival ? 3 : 1); ++team) {
                Fighter fighter = fighter(image, table, stats, learnsets, rung, rung.number + team);
                if (fighter == null) return null;
                out.add(second ? fighter : new Fighter(name(called, rung.kind, null), fighter.team));
            }
        }
        return out;
    }

    /**
     * The first generation's trainer class names, which hold its bosses' (the second has them beside their
     * teams). Two lists start alike; only the right one has a name for every class.
     */
    private static String[] classNames(byte[] image, int classes) {
        byte[] start = encode("YOUNGSTER@BUG CATCHER@");
        next:
        for (int list = find(image, start, 0); list >= 0; list = find(image, start, list + 1)) {
            int at = list;
            for (int i = 0; i < classes; ++i) {
                int end = at;
                while (end < image.length && (image[end] & 0xFF) != END && end - at < 14) ++end;
                if (end >= image.length || end - at == 14 || !letters(image, at, end - at)) continue next;
                at = end + 1;
            }
            return names(image, list, classes, 14);
        }
        return null;
    }

    /**
     * One trainer. First generation: a level and then the members, or 0xFF and then a level for each, ending
     * in 0; their moves are the ones they would know at that level but for a few set apart. Second: a name, a
     * kind (bit 0 their own moves, as every boss has, bit 1 held items), then level, species, item and
     * moves, ending in 0xFF.
     */
    private Fighter fighter(byte[] image, int table, int stats, int learnsets, Rung rung, int number) {
        int at = target(image, table, rung.kind - 1), bankEnd = Math.min(image.length, (table / 0x4000 + 1) * 0x4000);
        for (int skip = number; skip > 1; ++at) {
            if (at >= bankEnd) return null;
            if ((image[at] & 0xFF) == (second ? LIST_END : 0)) --skip;
        }
        String called = null;
        int kind = 0, shared = 0;
        if (second) {
            if (!letters(image, at, NAME)) return null;
            called = text(image, at, NAME);
            while (at < bankEnd && (image[at] & 0xFF) != END) ++at;
            if (at + 1 >= bankEnd || (kind = image[at + 1] & 0xFF) > 3) return null;
            at += 2;
        } else if ((shared = image[at++] & 0xFF) == 0xFF) {
            shared = 0;
        }
        List<int[]> members = new ArrayList<>(), moves = new ArrayList<>();
        while (true) {
            if (at + 8 > bankEnd) return null;
            if ((image[at] & 0xFF) == (second ? LIST_END : 0)) break;
            int level = shared > 0 ? shared : image[at++] & 0xFF, species = image[at++] & 0xFF;
            if (level < 1 || level > 100 || !species(species) || national(species) < 1 || members.size() == PARTY_SIZE) return null;
            if ((kind & 2) != 0) ++at;
            int[] known = new int[4];
            if ((kind & 1) != 0) {
                for (int m = 0; m < 4; ++m) known[m] = image[at++] & 0xFF;
            } else if (!second) {
                known = levelMoves(image, stats, learnsets, species, level);
                if (known == null) return null;
            }
            members.add(new int[] {level, species});
            moves.add(known);
        }
        if (members.isEmpty() || !second && !ownMoves(image, table, rung.kind, number, moves)) return null;
        List<Member> team = new ArrayList<>();
        for (int i = 0; i < members.size(); ++i) {
            int species = members.get(i)[1], entry = stats + (national(species) - 1) * statsSize();
            List<Move> known = new ArrayList<>();
            for (int move : moves.get(i)) {
                if (move == 0) continue;
                if (move > (second ? 251 : 165)) return null;
                int pp = basePp == null ? 0 : basePp[move] & 0xFF;
                known.add(new Move(name(moveNames, move, "Move " + move), pp, pp));
            }
            int type = entry + (second ? 7 : 6);
            team.add(member(species, false, "", members.get(i)[0], 0, 0, null, known,
                    types(GB_TYPES, image[type] & 0xFF, image[type + 1] & 0xFF)));
        }
        return new Fighter(called, team);
    }

    /** A species's national number, or 0 when the first generation's order was not found or leaves it out. */
    private int national(int kind) { return second ? kind : dexOrder == null ? 0 : dexOrder[kind - 1]; }

    /**
     * The moves a first generation trainer's member has: the four its base stats give, then each level-up
     * move up to its level in turn, skipping ones it knows, the oldest giving way once it knows four. Its
     * list starts after its evolutions, which end in 0, and ends in 0 itself.
     */
    private int[] levelMoves(byte[] image, int stats, int learnsets, int kind, int level) {
        int[] out = new int[4];
        int known = 0, at = target(image, learnsets, kind - 1);
        for (int m = 0; m < 4; ++m) {
            int move = image[stats + (national(kind) - 1) * statsSize() + 15 + m] & 0xFF;
            if (move != 0) out[known++] = move;
        }
        while (at < image.length && image[at] != 0) ++at;
        for (++at; at + 1 < image.length; at += 2) {
            int from = image[at] & 0xFF, move = image[at + 1] & 0xFF;
            if (from == 0 || from > level) return out;
            boolean has = false;
            for (int i = 0; i < known; ++i) has |= out[i] == move;
            if (has) continue;
            if (known == 4) System.arraycopy(out, 1, out, 0, 3);
            else ++known;
            out[known - 1] = move;
        }
        return null;
    }

    /**
     * Puts in the moves the first generation sets apart for its bosses; false when they are not where they
     * should be. Red and Blue: just before the classes' table, a (member, move) pair for each of the eight
     * gyms, then a (class, move) pair for each of the Elite Four's fifth member, ending in 0xFF, all for the
     * third move. Yellow: a list for each trainer (class, number), of member, slot and move, ending in 0,
     * found by the code that reads it.
     */
    private boolean ownMoves(byte[] image, int table, int kind, int number, List<int[]> moves) {
        if (!journey.later) {
            int elite = table - 9, gyms = elite - 16;
            if (gyms < 0 || (image[table - 1] & 0xFF) != LIST_END) return false;
            int gym = -1;
            for (int i = 0; i < 8; ++i) if (FIRST_ROAD[i].kind == kind) gym = FIRST_ROAD[i].badge;
            if (gym >= 0) return own(moves, image[gyms + 2 * gym] & 0xFF, 2, image[gyms + 2 * gym + 1] & 0xFF);
            for (int i = 0; i < 4; ++i) {
                if ((image[elite + 2 * i] & 0xFF) == kind) return own(moves, 4, 2, image[elite + 2 * i + 1] & 0xFF);
            }
            return kind == 0x2B && own(moves, 0, 2, SKY_ATTACK) && own(moves, 5, 2, RIVAL_MOVES[number - 1]);
        }
        int code = TownMap.find(image, new int[] {0x21, -1, -1, 0x2A, 0xFE, 0xFF, 0x28, -1, 0xB8, 0x20, -1, 0x2A, 0xB9, 0x20}, 0);
        if (code < 0 || code / 0x4000 != table / 0x4000) return false;
        int at = target(image, code + 1, 0);
        for (; at + 2 < image.length && (image[at] & 0xFF) != LIST_END; ++at) {
            boolean theirs = (image[at] & 0xFF) == kind && (image[at + 1] & 0xFF) == number;
            for (at += 2; at + 3 < image.length && image[at] != 0; at += 3) {
                if (theirs && !own(moves, image[at] - 1, image[at + 1] - 1, image[at + 2] & 0xFF)) return false;
            }
            if (theirs) return true;
        }
        return false;
    }

    private static boolean own(List<int[]> moves, int member, int slot, int move) {
        if (member < 0 || member >= moves.size() || slot < 0 || slot > 3 || move < 1) return false;
        moves.get(member)[slot] = move;
        return true;
    }

    private int statsSize() { return second ? 32 : 28; }

    /**
     * The base stats, an entry for each national number, which it starts with; -1 when not found. Red and
     * Blue keep the last species' (151) elsewhere, and no boss has it.
     */
    private int baseStats(byte[] image) {
        int size = statsSize(), count = second ? 251 : 150;
        for (int at = 0; at + size * count <= image.length; ++at) {
            int n = 0;
            while (n < count && (image[at + n * size] & 0xFF) == n + 1) ++n;
            if (n == count) return at;
        }
        return -1;
    }

    /**
     * A table of [count] two-byte pointers into its own ROM bank whose first points just past its end, as
     * the games lay out their lists, from [from]; -1 when there is none.
     */
    static int pointers(byte[] image, int count, int from) {
        for (int at = from; at + 2 * count <= image.length; ++at) {
            if (u16(image, at) != (at & 0x3FFF) + 0x4000 + 2 * count) continue;
            int i = 1;
            while (i < count && u16(image, at + 2 * i) >= 0x4000 && u16(image, at + 2 * i) < 0x8000) ++i;
            if (i == count) return at;
        }
        return -1;
    }

    /** Where entry [index] of the pointers at [table] points, in the same bank. */
    private static int target(byte[] image, int table, int index) {
        return (table & ~0x3FFF) + (u16(image, table + 2 * index) & 0x3FFF);
    }

    private static int u16(byte[] b, int off) { return (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8; }

    // --- the bag ---

    /**
     * First generation: one list of up to 20 items and the PC's 50. Second: items (20), key items (25,
     * uncounted), balls (12), a count for each TM and HM, and the PC's 50. Each list is a count, (item,
     * count) pairs or plain items, and 0xFF.
     */
    @Override List<Pocket> bag(Memory memory) {
        loadNames();
        List<Pocket> out = new ArrayList<>();
        List<Item> items = list(memory, where.bag, 20, true);
        if (items == null) return null;
        out.add(new Pocket("Items", items));
        if (second) {
            List<Item> keys = list(memory, where.keyItems, 25, false), balls = list(memory, where.balls, 12, true);
            List<Item> machines = machines(memory);
            if (keys == null || balls == null || machines == null) return null;
            out.add(new Pocket("Key Items", keys));
            out.add(new Pocket("Balls", balls));
            out.add(new Pocket("TMs & HMs", machines));
        }
        List<Item> pc = list(memory, where.pcItems, 50, true);
        if (pc != null) out.add(new Pocket("PC", pc));
        return out;
    }

    private List<Item> list(Memory memory, int address, int max, boolean counted) {
        int width = counted ? 2 : 1;
        byte[] raw = memory.read(address, 1 + max * width + 1);
        if (raw == null) return null;
        int size = raw[0] & 0xFF;
        if (size > max || (raw[1 + size * width] & 0xFF) != LIST_END) return null;
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            int id = raw[1 + i * width] & 0xFF, many = counted ? raw[2 + i * width] & 0xFF : 1;
            if (id == 0 || id == LIST_END || many < 1 || many > 99) return null;
            out.add(new Item(itemName(id), many));
        }
        return out;
    }

    /** The second generation's TM and HM pocket: a count for each of TM01-TM50, then HM01-HM07. */
    private List<Item> machines(Memory memory) {
        byte[] raw = memory.read(where.tms, 57);
        if (raw == null) return null;
        List<Item> out = new ArrayList<>();
        for (int i = 0; i < raw.length; ++i) {
            int many = raw[i] & 0xFF;
            if (many == 0) continue;
            if (many > 99) return null;
            out.add(new Item(machine(i), many));
        }
        return out;
    }

    /** "TM01" to "TM50", then "HM01"..., with the move it teaches when the ROM's table was found. */
    private String machine(int index) {
        int tms = 50;
        String label = index < tms ? String.format(java.util.Locale.ROOT, "TM%02d", index + 1) : String.format(java.util.Locale.ROOT, "HM%02d", index - tms + 1);
        if (tmMoves == null || index >= tmMoves.length) return label;
        String move = name(moveNames, tmMoves[index], null);
        return move == null ? label : label + " " + move;
    }

    private String itemName(int id) {
        if (!second && id >= 0xC4) {
            // Red, Blue and Yellow name their machines in code: HM01-HM05 from 0xC4, TM01-TM50 from 0xC9.
            return id >= 0xC9 ? (id - 0xC9 < 50 ? machine(id - 0xC9) : "Item " + id) : machine(50 + id - 0xC4);
        }
        String found = name(itemNames, id, null);
        if (found == null) return "Item " + id;
        // Gold, Silver and Crystal list their machines among the item names, as plain "TM01".
        if (second && found.length() == 4 && (found.startsWith("TM") || found.startsWith("HM"))) {
            try {
                int number = Integer.parseInt(found.substring(2));
                return machine(found.startsWith("TM") ? number - 1 : 50 + number - 1);
            } catch (NumberFormatException ignored) {
                return found;
            }
        }
        return found;
    }

    // --- the dex ---

    /** Two bit arrays in national order, bit 0 of the first byte for No. 1: 19 bytes (151), or 32 (251). */
    @Override Dex dex(Memory memory) {
        loadNames();
        int total = second ? 251 : 151, bytes = (total + 7) / 8;
        byte[] caught = memory.read(where.caught, bytes), seen = memory.read(where.seen, bytes);
        if (caught == null || seen == null) return null;
        BitSet had = new BitSet(total + 1), met = new BitSet(total + 1);
        for (int i = 0; i < bytes * 8; ++i) {
            boolean c = (caught[i / 8] >> (i % 8) & 1) != 0, s = (seen[i / 8] >> (i % 8) & 1) != 0;
            if (i >= total) break;
            // Every species caught was also seen; anything else is not the dex.
            if (c && !s) return null;
            if (c) had.set(i + 1);
            if (s) met.set(i + 1);
        }
        return new Dex(total, met, had, dexNames(total), second ? johtoOrder : null);
    }

    /** Names by national number: the second generation's are in that order; the first's through PokedexOrder. */
    private String[] dexNames(int total) {
        if (speciesNames == null) return null;
        String[] out = new String[total + 1];
        if (second) {
            for (int n = 1; n <= total; ++n) out[n] = name(speciesNames, n - 1, null);
            return out;
        }
        if (dexOrder == null) return null;
        for (int i = 0; i < dexOrder.length; ++i) {
            int national = dexOrder[i];
            if (national >= 1 && national <= total) out[national] = name(speciesNames, i, null);
        }
        return out;
    }

    // --- the PC boxes ---

    /**
     * Twelve boxes (first generation) or fourteen (second), of 20. The first generation keeps the current
     * box in work RAM and the others in cartridge RAM banks 2 and 3, each with a checksum, written when the
     * player changes boxes; until they first do (bit 7 of wCurrentBoxNum), the others are empty. The second
     * keeps the current box in cartridge RAM bank 1 (sBox) and the others in banks 2 and 3, and names them.
     * A box that does not check out is left out; null when even the current box cannot be read.
     */
    @Override List<Box> boxes(Memory memory) {
        loadNames();
        byte[] number = memory.read(where.boxNumber, 1);
        if (number == null) return null;
        int boxes = second ? 14 : 12, current = number[0] & (second ? 0xFF : 0x7F);
        if (current >= boxes) return null;
        int monSize = second ? 32 : 33, boxSize = boxSize(monSize);
        byte[] sram = memory.read(SRAM, SRAM_SIZE);
        byte[] names = second ? memory.read(where.boxNames, boxes * BOX_NAME) : null;
        List<Box> out = new ArrayList<>();
        if (second) {
            if (sram == null) return null;
            for (int b = 0; b < boxes; ++b) {
                int off = b == current ? where.box : (2 + b / 7) * BANK + (b % 7) * 0x450;
                List<Member> members = box(sram, off, monSize);
                if (members == null) {
                    if (b == current) return null;
                    continue;
                }
                boolean named = names != null && letters(names, b * BOX_NAME, BOX_NAME);
                out.add(new Box(named ? text(names, b * BOX_NAME, BOX_NAME) : "Box " + (b + 1), members));
            }
            return out;
        }
        byte[] live = memory.read(where.box, boxSize);
        List<Member> inUse = live == null ? null : box(live, 0, monSize);
        if (inUse == null) return null;
        boolean changed = (number[0] & 0x80) != 0;
        for (int b = 0; b < boxes; ++b) {
            List<Member> members;
            if (b == current) members = inUse;
            else if (!changed) members = List.of();
            else if (sram == null) continue;
            else {
                int bank = 2 + b / 6, off = bank * BANK + (b % 6) * boxSize;
                // sBank2IndividualBoxChecksums (bank:0xBA4D): each box's bytes summed, complemented.
                int sum = 0;
                for (int i = 0; i < boxSize; ++i) sum += sram[off + i] & 0xFF;
                if ((~sum & 0xFF) != (sram[bank * BANK + 0x1A4D + b % 6] & 0xFF)) continue;
                members = box(sram, off, monSize);
                if (members == null) continue;
            }
            out.add(new Box("Box " + (b + 1), members));
        }
        return out;
    }

    /** Count, species list ending 0xFF, 20 records, 20 original trainer names, 20 nicknames. */
    private static int boxSize(int monSize) { return 1 + BOX_SIZE + 1 + BOX_SIZE * monSize + 2 * BOX_SIZE * NAME; }

    private List<Member> box(byte[] raw, int off, int monSize) {
        if (off < 0 || off + boxSize(monSize) > raw.length) return null;
        int size = raw[off] & 0xFF;
        if (size > BOX_SIZE || (raw[off + 1 + size] & 0xFF) != LIST_END) return null;
        int records = off + 1 + BOX_SIZE + 1, nicks = records + BOX_SIZE * monSize + BOX_SIZE * NAME;
        List<Member> out = new ArrayList<>();
        for (int i = 0; i < size; ++i) {
            Member member = stored(raw, records + i * monSize, raw[off + 1 + i] & 0xFF, raw, nicks + i * NAME);
            if (member == null) return null;
            out.add(member);
        }
        return out;
    }

    // --- the battle ---

    /**
     * wIsInBattle / wBattleMode: 0 none, 1 wild, 2 trainer (and -1 for a lost one in the first generation).
     * The foe is wEnemyMon: first generation species 0, HP 1, status 4, types 5 and 6, moves 8, level 14,
     * max HP 15, PP 25; second species 0, moves 2, PP 8, level 13, status 14, HP 16, max HP 18, types 30.
     */
    @Override Battle battle(Memory memory) {
        byte[] mode = memory.read(where.battle, 1);
        if (mode == null || (mode[0] != 1 && mode[0] != 2)) return null;
        byte[] raw = read(memory, where.enemy, 32), nick = read(memory, where.enemyName, NAME);
        if (raw == null || nick == null) return null;
        loadNames();
        int kind = raw[0] & 0xFF, level = raw[second ? 13 : 14] & 0xFF;
        int hp = u16be(raw, second ? 16 : 1), maxHp = u16be(raw, second ? 18 : 15);
        if (!species(kind) || level < 1 || level > 100 || maxHp == 0 || hp > maxHp) return null;
        Member foe = member(kind, false, text(nick, 0, NAME), level, hp, maxHp,
                status(raw[second ? 14 : 4] & 0xFF), moves(raw, second ? 2 : 8, second ? 8 : 25),
                types(GB_TYPES, raw[second ? 30 : 5] & 0xFF, raw[second ? 31 : 6] & 0xFF));
        return new Battle(mode[0] == 1, List.of(foe));
    }

    /**
     * Work RAM as two 4 KB banks, which the core publishes as separate ranges: a read across 0xD000 (the
     * first generation's wEnemyMon runs from 0xCFE5 to 0xD004) is made in two parts.
     */
    private static byte[] read(Memory memory, int address, int size) {
        int split = 0xD000;
        if (address >= split || address + size <= split) return memory.read(address, size);
        byte[] low = memory.read(address, split - address), high = memory.read(split, address + size - split);
        if (low == null || high == null) return null;
        byte[] out = new byte[size];
        System.arraycopy(low, 0, out, 0, low.length);
        System.arraycopy(high, 0, out, low.length, high.length);
        return out;
    }

    // --- names and tables, from the player's cartridge ---

    private synchronized void loadNames() {
        if (namesLoaded) return;
        namesLoaded = true;
        try {
            if (rom.length() > 8L * 1024 * 1024) return;
            byte[] image = Files.readAllBytes(rom.toPath());
            int speciesCount = second ? 251 : 190, moveCount = second ? 251 : 165;
            int at = fixedNames(image, (int) speciesNamesAt) ? (int) speciesNamesAt
                    : find(image, encode(second ? "BULBASAUR@IVYSAUR@@@" : "RHYDON@@@@KANGASKHAN"));
            if (at >= 0) {
                speciesNames = new String[speciesCount];
                for (int i = 0; i < speciesCount && at + (i + 1) * SPECIES_NAME <= image.length; ++i) {
                    speciesNames[i] = text(image, at + i * SPECIES_NAME, SPECIES_NAME);
                }
            }
            at = listedNames(image, (int) moveNamesAt) ? (int) moveNamesAt : find(image, encode("POUND@KARATE CHOP@"));
            if (at >= 0) moveNames = names(image, at, moveCount, 16);
            basePp = findBasePp(image, second ? 7 : 6, moveCount);
            // Item names from item 1: the first generation's 83 items and 14 floor names; the second's 255.
            at = find(image, encode(second ? "MASTER BALL@ULTRA BALL@BRIGHTPOWDER@" : "MASTER BALL@ULTRA BALL@GREAT BALL@"));
            if (at >= 0 && listedNames(image, at)) itemNames = names(image, at, second ? 255 : 0x61, 13);
            tmMoves = second ? table(image, new int[] {223, 29, 174, 205, 46, 92, 192, 249}, 57, moveCount)
                    : table(image, new int[] {5, 13, 14, 18, 25, 92, 32, 34}, 55, moveCount);
            // PokedexOrder: each internal number's national number, from Rhydon (112), Kangaskhan (115)...
            if (!second) dexOrder = permutation(table(image, new int[] {112, 115, 32, 35, 21, 100, 34, 80}, 190, 0, 151), 151, true);
            // NewPokedexOrder: the Johto dex, from Chikorita (152) ... Feraligatr (160), Pidgey (16).
            if (second) johtoOrder = permutation(table(image, new int[] {152, 153, 154, 155, 156, 157, 158, 159, 160, 16}, 251, 251), 251, false);
            badgeArt = badges(image);
            townMap = TownMap.find(image, second, journey.later, GameBoyReader::placeName);
            fighters = findFighters(image);
        } catch (IOException error) {
            Logs.w("Could not read the game's name tables", error);
        } catch (RuntimeException error) {
            Logs.w("The game's tables are not laid out as expected", error);
        }
    }

    /** [count] terminated names from [at], indexed from 1; index 0 stays empty. */
    private static String[] names(byte[] image, int at, int count, int longest) {
        String[] out = new String[count + 1];
        for (int i = 1; i <= count && at < image.length; ++i) {
            int end = at;
            while (end < image.length && (image[end] & 0xFF) != END && end - at < longest) ++end;
            out[i] = text(image, at, end - at);
            at = end + 1;
        }
        return out;
    }

    /** A byte table of [count] entries that starts with [start], each 1..[max]; null when not found. */
    private static int[] table(byte[] image, int[] start, int count, int max) { return table(image, start, count, 1, max); }

    /** As above, each [min]..[max]. */
    private static int[] table(byte[] image, int[] start, int count, int min, int max) {
        byte[] pattern = new byte[start.length];
        for (int i = 0; i < start.length; ++i) pattern[i] = (byte) start[i];
        for (int at = find(image, pattern, 0); at >= 0; at = find(image, pattern, at + 1)) {
            if (at + count > image.length) return null;
            int[] out = new int[count];
            boolean fits = true;
            for (int i = 0; i < count && fits; ++i) {
                out[i] = image[at + i] & 0xFF;
                fits = out[i] >= min && out[i] <= max;
            }
            if (fits) return out;
        }
        return null;
    }

    /**
     * [table] when it names each of 1..[total] exactly once; the first generation's also has 0 for the
     * internal numbers with no species ([zeros]).
     */
    private static int[] permutation(int[] table, int total, boolean zeros) {
        if (table == null) return null;
        BitSet seen = new BitSet(total + 1);
        for (int value : table) {
            if (value == 0 && zeros) continue;
            if (value < 1 || value > total || seen.get(value)) return null;
            seen.set(value);
        }
        return seen.cardinality() == total ? table : null;
    }

    /**
     * Each move's base PP (byte 5), from the Moves table: [size]-byte entries from move 1, each starting
     * with its own number. Found by the first two: power 40 and 35 PP, then power 50 and 25 PP, both 100%
     * accurate (255). Indexed by move number; null when not found.
     */
    private static byte[] findBasePp(byte[] image, int size, int count) {
        for (int at = 0; at + size * count <= image.length; ++at) {
            int next = at + size;
            if (image[at] != 1 || image[at + 2] != 40 || (image[at + 4] & 0xFF) != 0xFF || image[at + 5] != 35
                    || image[next] != 2 || image[next + 2] != 50 || (image[next + 4] & 0xFF) != 0xFF
                    || image[next + 5] != 25 || image[at + 2 * size] != 3) {
                continue;
            }
            byte[] out = new byte[count + 1];
            for (int m = 1; m <= count; ++m) out[m] = image[at + (m - 1) * size + 5];
            return out;
        }
        return null;
    }

    /** Whether eight fixed-width names start at [at]. */
    private static boolean fixedNames(byte[] image, int at) {
        for (int i = 0; i < 8; ++i) {
            int start = at + i * SPECIES_NAME;
            if (start < 0 || start + SPECIES_NAME > image.length || !letters(image, start, SPECIES_NAME)) return false;
        }
        return true;
    }

    /** Whether eight terminated names follow one another from [at]. */
    private static boolean listedNames(byte[] image, int at) {
        for (int i = 0; i < 8; ++i) {
            if (at < 0 || at >= image.length) return false;
            int end = at;
            while (end < image.length && (image[end] & 0xFF) != END && end - at < 16) ++end;
            if (end - at < 2 || end - at >= 16 || !letters(image, at, end - at)) return false;
            at = end + 1;
        }
        return true;
    }

    /** At least two known characters before the end mark, and nothing unknown. */
    private static boolean letters(byte[] image, int at, int length) {
        int seen = 0;
        for (int i = 0; i < length; ++i) {
            int value = image[at + i] & 0xFF;
            if (value == END) break;
            if (CHARS[value] == 0 && SPECIAL[value] == null) return false;
            ++seen;
        }
        return seen >= 2;
    }

    private static int find(byte[] image, byte[] pattern) { return find(image, pattern, 0); }

    private static int find(byte[] image, byte[] pattern, int from) {
        outer:
        for (int at = Math.max(0, from); at + pattern.length <= image.length; ++at) {
            for (int i = 0; i < pattern.length; ++i) if (image[at + i] != pattern[i]) continue outer;
            return at;
        }
        return -1;
    }

    // --- badges, as the trainer card draws them ---

    /**
     * First generation: GymLeaderFaceAndBadgeTileGraphics, 64 tiles of 2bpp, each leader's face then
     * their badge, 2x2 tiles each. Second: BadgeGFX, the eight Johto badges as 2x2 sprites, then the
     * tiles of their shine. Found by the first badge tile and checked by a CRC-32 of the eight badges.
     */
    private List<Icon> badges(byte[] image) {
        byte[] first = second
                ? bytes(0x0f, 0x0f, 0x3f, 0x30, 0xf1, 0xce, 0xc5, 0xba, 0xd5, 0xaa, 0xd7, 0xab, 0xd6, 0xaa, 0xd6, 0xaa)
                : bytes(0x00, 0x00, 0x03, 0x03, 0x04, 0x04, 0x08, 0x08, 0x10, 0x10, 0x23, 0x20, 0x47, 0x40, 0x47, 0x40);
        int tile = 16, skip = second ? 4 : 8, lead = second ? 0 : 4, sum = second ? 0xdb5a6741 : 0x6c4d8f37;
        for (int at = find(image, first, 0); at >= 0; at = find(image, first, at + 1)) {
            int base = at - lead * tile;
            if (base < 0 || base + 8 * skip * tile > image.length) continue;
            CRC32 crc = new CRC32();
            for (int b = 0; b < 8; ++b) crc.update(image, base + (b * skip + lead) * tile, 4 * tile);
            if ((int) crc.getValue() != sum) continue;
            List<Icon> out = new ArrayList<>();
            for (int b = 0; b < 8; ++b) out.add(badge(image, base + (b * skip + lead) * tile));
            return out;
        }
        return null;
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; ++i) out[i] = (byte) values[i];
        return out;
    }

    /** Four shades from white to black. */
    private static final int[] SHADES = {0xFFF8F8F8, 0xFFA8A8A8, 0xFF585858, 0xFF181818};

    /**
     * One 16x16 badge from four tiles (top left, top right, bottom left, bottom right), in four greys; the
     * lightest shade is see-through where it reaches the edge, so the badge's outline shows on any colour.
     */
    private static Icon badge(byte[] image, int at) {
        int[] shade = new int[16 * 16];
        for (int t = 0; t < 4; ++t) {
            for (int y = 0; y < 8; ++y) {
                int lo = image[at + t * 16 + y * 2] & 0xFF, hi = image[at + t * 16 + y * 2 + 1] & 0xFF;
                for (int x = 0; x < 8; ++x) {
                    int bit = 7 - x;
                    shade[(t / 2 * 8 + y) * 16 + t % 2 * 8 + x] = (lo >> bit & 1) | (hi >> bit & 1) << 1;
                }
            }
        }
        boolean[] clear = new boolean[shade.length];
        java.util.ArrayDeque<Integer> open = new java.util.ArrayDeque<>();
        for (int i = 0; i < 16; ++i) {
            for (int edge : new int[] {i, 15 * 16 + i, i * 16, i * 16 + 15}) {
                if (shade[edge] == 0 && !clear[edge]) {
                    clear[edge] = true;
                    open.add(edge);
                }
            }
        }
        while (!open.isEmpty()) {
            int p = open.poll(), x = p % 16, y = p / 16;
            int[] near = {x > 0 ? p - 1 : -1, x < 15 ? p + 1 : -1, y > 0 ? p - 16 : -1, y < 15 ? p + 16 : -1};
            for (int q : near) {
                if (q >= 0 && !clear[q] && shade[q] == 0) {
                    clear[q] = true;
                    open.add(q);
                }
            }
        }
        int[] argb = new int[shade.length];
        for (int i = 0; i < argb.length; ++i) argb[i] = clear[i] ? 0 : SHADES[shade[i]];
        return new Icon(16, 16, List.of(argb));
    }

    // --- text: the Western character set (pret's charmap.asm); '@' is the end mark ---

    private static final char[] CHARS = new char[256];
    /** Characters that stand for more than one letter. */
    private static final String[] SPECIAL = new String[256];
    static {
        CHARS[0x7F] = ' ';
        for (int i = 0; i < 26; ++i) {
            CHARS[0x80 + i] = (char) ('A' + i);
            CHARS[0xA0 + i] = (char) ('a' + i);
        }
        String marks = "():;[]";
        for (int i = 0; i < marks.length(); ++i) CHARS[0x9A + i] = marks.charAt(i);
        CHARS[0xBA] = 'é'; // first generation
        String umlauts = "ÄÖÜäöü"; // second generation, German
        for (int i = 0; i < umlauts.length(); ++i) CHARS[0xC0 + i] = umlauts.charAt(i);
        CHARS[0xE0] = '\'';
        CHARS[0xE3] = '-';
        CHARS[0xE6] = '?';
        CHARS[0xE7] = '!';
        CHARS[0xE8] = '.';
        CHARS[0xE9] = '&';
        CHARS[0xEA] = 'é'; // second generation
        CHARS[0xEF] = '♂';
        CHARS[0xF0] = '¥';
        CHARS[0xF1] = '×';
        CHARS[0xF2] = '.';
        CHARS[0xF3] = '/';
        CHARS[0xF4] = ',';
        CHARS[0xF5] = '♀';
        for (int i = 0; i < 10; ++i) CHARS[0xF6 + i] = (char) ('0' + i);
        SPECIAL[0x4A] = "PKMN";
        SPECIAL[0x54] = "POKé";
        String[] first = {"'d", "'l", "'s", "'t", "'v"}; // first generation, from 0xBB; 'r and 'm at 0xE4
        for (int i = 0; i < first.length; ++i) SPECIAL[0xBB + i] = first[i];
        SPECIAL[0xE4] = "'r";
        SPECIAL[0xE5] = "'m";
        String[] later = {"'d", "'l", "'m", "'r", "'s", "'t", "'v"}; // second generation, from 0xD0
        for (int i = 0; i < later.length; ++i) SPECIAL[0xD0 + i] = later[i];
    }

    /** A place's name; 0x1F is a space the second generation's map may turn into a new line. */
    private static String placeName(byte[] image, int at) {
        byte[] name = java.util.Arrays.copyOfRange(image, at, Math.min(image.length, at + 24));
        for (int i = 0; i < name.length; ++i) if (name[i] == 0x1F) name[i] = 0x7F;
        return letters(name, 0, name.length) ? text(name, 0, name.length) : null;
    }

    private static byte[] encode(String text) {
        byte[] out = new byte[text.length()];
        for (int i = 0; i < text.length(); ++i) {
            char c = text.charAt(i);
            out[i] = (byte) (c == '@' ? END : c == ' ' ? 0x7F : 0x80 + (c - 'A'));
        }
        return out;
    }

    private static String text(byte[] bytes, int off, int max) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < max && off + i < bytes.length; ++i) {
            int value = bytes[off + i] & 0xFF;
            if (value == END) break;
            char c = CHARS[value];
            if (c == 0 && SPECIAL[value] != null) out.append(SPECIAL[value]);
            else out.append(c == 0 ? '?' : c);
        }
        return out.toString().trim();
    }

    private static int u16be(byte[] b, int off) { return (b[off] & 0xFF) << 8 | (b[off + 1] & 0xFF); }
}
