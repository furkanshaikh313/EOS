package org.delta.android;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.List;

/**
 * Live details read from a running game's memory, for the monster-collecting series EOS recognises:
 * the team, on every system where those games keep one (Game Boy and Color, GBA, DS, and 3DS). Other games
 * get nothing, and the pause menu stays as it was.
 *
 * Written for EOS from public facts: addresses from the pret decompilations' symbol files
 * (github.com/pret, "symbols" branches) and the documented save formats. The idea came from studying
 * PokeDaisy (https://pokedaisy.com); no PokeDaisy code is used. Shown under neutral names ("Game info",
 * "Team"); see docs/DESIGN.md.
 */
abstract class GameInfo {
    /** Reads the emulated address space. Runs on the emulator worker. Null when the range is not mapped. */
    interface Memory { byte[] read(long address, int size); }

    /** [gender] is "♂", "♀" or null; [types] may be empty; [icon] is null when the ROM's art was not found. */
    record Member(String nickname, String species, int level, int hp, int maxHp, boolean egg, String status,
                  List<Move> moves, String gender, List<String> types, Icon icon) {}

    /** A known move and its power points; [maxPp] is 0 when the cartridge's move table was not found. */
    record Move(String name, int pp, int maxPp) {}

    /** Most PP after [ups] PP Ups, as the games work it out: a fifth of the base for each. */
    static int maxPp(int base, int ups) { return base + base / 5 * ups; }

    /** A party icon in ARGB, read from the player's ROM: one or more frames of [width] x [height]. */
    record Icon(int width, int height, List<int[]> frames) {}

    /** Type names by the index the GBA and DS games use (9 is the unused "???" type). */
    static final String[] TYPES = {"Normal", "Fighting", "Flying", "Poison", "Ground", "Rock", "Bug", "Ghost",
            "Steel", null, "Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon", "Dark"};

    /** One or two type names, without repeating a single type. */
    static List<String> types(String[] names, int first, int second) {
        List<String> out = new java.util.ArrayList<>();
        String a = name(names, first, null), b = name(names, second, null);
        if (a != null) out.add(a);
        if (b != null && !b.equals(a)) out.add(b);
        return out;
    }

    /**
     * The team, or why it could not be read, and what else EOS could read about the player. Each extra
     * part is null when this game has none EOS can read, or when it was not asked for.
     */
    record Team(List<Member> members, String problem, Trainer trainer, List<Pocket> bag, Dex dex,
                List<Box> boxes, Battle battle, Guide guide) {
        Team(List<Member> members, String problem) { this(members, problem, null, null, null, null, null, null); }

        Team with(Trainer found) { return new Team(members, problem, found, bag, dex, boxes, battle, guide); }

        Team withBag(List<Pocket> found) { return new Team(members, problem, trainer, found, dex, boxes, battle, guide); }

        Team withDex(Dex found) { return new Team(members, problem, trainer, bag, found, boxes, battle, guide); }

        Team withBoxes(List<Box> found) { return new Team(members, problem, trainer, bag, dex, found, battle, guide); }

        Team withBattle(Battle found) { return new Team(members, problem, trainer, bag, dex, boxes, found, guide); }

        Team withGuide(Guide found) { return new Team(members, problem, trainer, bag, dex, boxes, battle, found); }
    }

    /** What to read besides the team, the player and the battle; these cost more, so only on demand. */
    enum Part { BAG, DEX, BOXES, GUIDE }

    /**
     * A big fight on the way: a gym leader, an elite member or the champion. [title] says which in plain
     * words ("Gym 3", "Elite Four", "Champion"); [name] and [place] from the ROM where known (else null);
     * [team] their members with level, moves, types and icons as the ROM sets them (hp and maxHp may be 0
     * when not worked out); [beaten] from the game's own flags.
     */
    record Boss(String title, String name, String place, List<Member> team, boolean beaten) {}

    /**
     * The road ahead: the bosses in the order the game expects, and [next] the first not yet beaten, or -1
     * when all are. A level cap for challenge runs is the highest level in the next boss's team.
     */
    record Guide(List<Boss> bosses, int next) {}

    /** One pocket of the bag, in the game's order, with the game's own pocket name in plain words. */
    record Pocket(String name, List<Item> items) {}

    /** An item and how many; [count] is 1 for key items the game does not count. */
    record Item(String name, int count) {}

    /**
     * Dex progress by national number (bit n is species n; bit 0 unused). [total] is how many species
     * this game has; [names] by national number, or null; [regional] the regional dex order as national
     * numbers, or null when the game has none.
     */
    record Dex(int total, java.util.BitSet seen, java.util.BitSet caught, String[] names, int[] regional) {}

    /**
     * Where a species is found in the wild, from the cartridge's own encounter tables: the [place], how
     * ([method]: grass, water, rock smash or a rod), the levels, and the [chance] in percent of meeting it there
     * that way. [someTimes] when only at some times of day (a game with tables for the night, say).
     */
    record Wild(String place, String method, String species, int national, int low, int high, int chance,
                boolean someTimes) {}

    /** A PC box: its name and the members in it, in slot order, without the empty slots' places. */
    record Box(String name, List<Member> members) {}

    /** A battle in progress: the opposing side's active members (and their HP and moves), and whether wild. */
    record Battle(boolean wild, List<Member> foes) {}

    /**
     * Where the player is and how far they have come. Any part is null (or negative) when this game's
     * memory layout for it is not known.
     */
    record Trainer(String name, String location, long money, int badges, int badgeTotal, String playTime, WorldMap map,
                   List<Icon> badgeArt) {
        Trainer(String name, String location, long money, int badges, int badgeTotal, String playTime) {
            this(name, location, money, badges, badgeTotal, playTime, null, null);
        }

        Trainer with(WorldMap found) { return new Trainer(name, location, money, badges, badgeTotal, playTime, found, badgeArt); }

        /** [art]: each badge as the game draws it, in order, from the ROM; null when not found. */
        Trainer withBadges(List<Icon> art) { return new Trainer(name, location, money, badges, badgeTotal, playTime, map, art); }
    }

    /**
     * The region map as the game draws it, from the player's own cartridge: [pixels] in ARGB, [width] x
     * [height]. The player's area is the rectangle at [areaX], [areaY] of [areaWidth] x [areaHeight], and
     * the player stands on the 8x8 square at [spotX], [spotY]; both are -1 when the place is not on this
     * map. [marker] is the game's own icon of the player, or null.
     */
    record WorldMap(int width, int height, int[] pixels, int areaX, int areaY, int areaWidth, int areaHeight,
                    int spotX, int spotY, Icon marker) {}

    static final int PARTY_SIZE = 6;

    /** Reads the team. Runs on the emulator worker, so the game cannot change it mid-read. */
    abstract Team team(Memory memory);

    /** Reads the player's details, after [team]. Null when this game has none EOS can read. */
    Trainer trainer(Memory memory) { return null; }

    /** The bag's pockets. Null when this game's bag cannot be read. */
    List<Pocket> bag(Memory memory) { return null; }

    /** Dex progress. Null when not known for this game. */
    Dex dex(Memory memory) { return null; }

    /** The PC boxes. Null when not known for this game. */
    List<Box> boxes(Memory memory) { return null; }

    /** The bosses ahead, or null when not known for this game. */
    Guide guide(Memory memory) { return null; }

    /** Every wild encounter in this game, or an empty list when not known (or not read yet). Cheap to call. */
    List<Wild> wild() { return List.of(); }

    /** The battle in progress, or null when not in one or not known for this game. */
    Battle battle(Memory memory) { return null; }

    /** The team, the player, the battle and the [parts] asked for, each left null if it fails. */
    final Team read(Memory memory, java.util.Set<Part> parts) {
        Team read = team(memory);
        Trainer trainer = part("player's details", () -> trainer(memory));
        read = read.with(trainer).withBattle(part("battle", () -> battle(memory)));
        if (parts.contains(Part.BAG)) read = read.withBag(part("bag", () -> bag(memory)));
        if (parts.contains(Part.DEX)) read = read.withDex(part("dex", () -> dex(memory)));
        if (parts.contains(Part.BOXES)) read = read.withBoxes(part("boxes", () -> boxes(memory)));
        if (parts.contains(Part.GUIDE)) read = read.withGuide(part("guide", () -> guide(memory)));
        return read;
    }

    private static <T> T part(String name, java.util.function.Supplier<T> reader) {
        try {
            return reader.get();
        } catch (RuntimeException error) {
            Logs.w("Could not read the " + name, error);
            return null;
        }
    }

    /** The party icon for a national dex number, from the ROM, for dex lists. Null when not found. */
    Icon speciesIcon(int national) { return null; }

    static String time(int hours, int minutes) {
        return hours + ":" + (minutes < 10 ? "0" : "") + minutes;
    }

    /**
     * The reader for this game, or null. Reads only the cartridge header; [pack] is where the reader keeps
     * what it works out from the rest ({@link GamePack}). For 3DS see {@link ThreeDsReader#detect}.
     */
    static GameInfo detect(Console console, File rom, File pack) {
        byte[] header = new byte[0x200];
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            if (file.length() < header.length) return null;
            file.readFully(header);
        } catch (IOException error) {
            return null;
        }
        return switch (console) {
            case GBC -> GameBoyReader.detect(header, rom);
            case GBA -> Gen3Reader.detect(header, rom, pack);
            case DS -> {
                GameInfo found = Gen4Reader.detect(header, rom, pack);
                yield found != null ? found : Gen5Reader.detect(header, rom, pack);
            }
            default -> null;
        };
    }

    static Team noTeam() { return new Team(List.of(), "No team yet."); }

    static Team unreadable() {
        return new Team(List.of(), "EOS cannot read the team right now. Try again in a moment, outside menus "
                + "and battles; if it keeps failing, this version of the game is not supported.");
    }

    /** Sleep, poison, burn, freeze and paralysis share these bits from the first games on. */
    static String status(long value) {
        if ((value & 7) != 0) return "Asleep";
        if ((value & 0x88) != 0) return "Poisoned";
        if ((value & 0x10) != 0) return "Burned";
        if ((value & 0x20) != 0) return "Frozen";
        if ((value & 0x40) != 0) return "Paralyzed";
        return null;
    }

    static String name(String[] table, int id, String fallback) {
        return table != null && id >= 0 && id < table.length && table[id] != null && !table[id].isEmpty()
                ? table[id] : fallback;
    }

    static String ascii(byte[] bytes, int off, int length) {
        return new String(bytes, off, length, java.nio.charset.StandardCharsets.US_ASCII);
    }
}
