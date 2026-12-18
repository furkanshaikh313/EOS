package org.delta.android;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds and keeps each game's {@link GamePack}. The library builds them in the background as games are
 * imported, so a game's screens are ready before it is first played; a game opened before its pack is
 * ready builds it then. Either way it is built once, and again only when EOS changes what it reads.
 */
final class GamePacks {
    private static final Map<String, Object> LOCKS = new HashMap<>();
    /** The biggest GBA cartridge read whole; larger files are not these games. */
    private static final long MOST = 64L * 1024 * 1024;
    private static final String UNREADABLE = "unreadable.txt";

    /** Works out a game's pack from its files; null when there is nothing in them EOS can read. */
    interface Builder {
        GamePack build() throws IOException;
    }

    private GamePacks() {}

    private static Object lock(File pack) {
        synchronized (LOCKS) {
            return LOCKS.computeIfAbsent(pack.getAbsolutePath(), k -> new Object());
        }
    }

    /**
     * Builds the pack of [rom] if its reader keeps one and it is missing or out of date. Returns at once
     * for games without one. [threeDs] is the 3DS core's folder, where a 3DS game's mod is. Runs on a
     * background thread.
     */
    static void prepare(Console console, File rom, File pack, File threeDs) {
        if (console == Console.N3DS) {
            if (ThreeDsReader.detect(rom, threeDs, pack) instanceof ThreeDsReader reader && !GamePack.current(pack, ThreeDsReader.FORMAT)) {
                reader.prepare();
            }
            return;
        }
        if (console != Console.GBA && console != Console.DS) return;
        byte[] header = new byte[0x200];
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            if (file.length() < header.length) return;
            file.readFully(header);
        } catch (IOException error) {
            return;
        }
        // Most times the library opens, every pack is already there: check only its format line.
        if (console == Console.GBA) {
            if (!GamePack.current(pack, Gen3Data.FORMAT) && Gen3Reader.detect(header, rom, pack) != null) gen3(rom, pack);
        } else {
            GameInfo reader = Gen4Reader.detect(header, rom, pack);
            if (reader instanceof Gen4Reader gen4 && !GamePack.current(pack, Gen4Reader.FORMAT)) gen4.prepare();
            if (reader == null && Gen5Reader.detect(header, rom, pack) instanceof Gen5Reader gen5
                    && !GamePack.current(pack, Gen5Reader.FORMAT)) gen5.prepare();
        }
    }

    /** The data of a third-generation game: from its pack, else read from [rom] and kept. Null when unreadable. */
    static Gen3Data gen3(File rom, File packFile) {
        GamePack pack = get(packFile, Gen3Data.FORMAT, () -> {
            if (rom.length() > MOST) return null;
            Gen3Data data = Gen3Data.extract(java.nio.file.Files.readAllBytes(rom.toPath()));
            return data == null ? null : data.pack();
        });
        return pack == null ? null : Gen3Data.load(pack);
    }

    /**
     * The pack at [packFile] made in [format]: the one kept, else one built by [builder] and kept. Null when
     * the game has nothing EOS can read, which is kept too, so it is not tried again on every launch.
     */
    static GamePack get(File packFile, String format, Builder builder) {
        synchronized (lock(packFile)) {
            // The library and the player run in processes of their own: a file lock keeps them from both
            // building the same pack, and the second then reads the first's.
            File lockFile = new File(packFile.getPath() + ".lock");
            try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(lockFile.toPath(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
                 java.nio.channels.FileLock ignored = channel.lock()) {
                return getLocked(packFile, format, builder);
            } catch (IOException error) {
                Logs.w("Could not lock the game's data; preparing it anyway", error);
                return getLocked(packFile, format, builder);
            }
        }
    }

    private static GamePack getLocked(File packFile, String format, Builder builder) {
        GamePack kept = GamePack.load(packFile, format);
        if (kept != null) return kept.has(UNREADABLE) ? null : kept;
        long started = System.nanoTime();
        GamePack built;
        try {
            built = builder.build();
        } catch (IOException | OutOfMemoryError error) {
            // Not kept: the file may be readable another time.
            Logs.w("Could not read the game to prepare its data: " + error);
            return null;
        } catch (RuntimeException error) {
            Logs.w("Preparing the game's data failed", error);
            built = null;
        }
        long millis = (System.nanoTime() - started) / 1_000_000;
        GamePack saved = built;
        if (built == null) {
            saved = new GamePack(format);
            saved.putText(UNREADABLE, new String[] {"EOS could not find this game's data."});
            Logs.i("Game data: nothing EOS can read in this game (" + millis + " ms)");
        } else {
            String[] notes = built.text("notes.txt");
            Logs.i("Game data: prepared in " + millis + " ms, " + built.size() / 1024 + " KB. "
                    + (notes == null ? "" : String.join("; ", notes)));
        }
        try {
            saved.save(packFile);
        } catch (IOException error) {
            Logs.w("Could not keep the game's data; it will be prepared again next time", error);
        }
        return built;
    }
}
