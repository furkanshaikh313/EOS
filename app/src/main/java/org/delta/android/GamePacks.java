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
    /** The biggest cartridge read whole; larger files are not these games. */
    private static final long MOST = 64L * 1024 * 1024;

    private GamePacks() {}

    private static Object lock(File pack) {
        synchronized (LOCKS) {
            return LOCKS.computeIfAbsent(pack.getAbsolutePath(), k -> new Object());
        }
    }

    /**
     * Builds the pack of [rom] if its reader keeps one and it is missing or out of date. Returns at once
     * for games without one. Runs on a background thread.
     */
    static void prepare(Console console, File rom, File pack) {
        if (console != Console.GBA) return;
        byte[] header = new byte[0x200];
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            if (file.length() < header.length) return;
            file.readFully(header);
        } catch (IOException error) {
            return;
        }
        if (Gen3Reader.detect(header, rom, pack) != null) gen3(rom, pack);
    }

    /** The data of a third-generation game: from its pack, else read from [rom] and kept. Null when unreadable. */
    static Gen3Data gen3(File rom, File packFile) {
        synchronized (lock(packFile)) {
            // The library and the player run in processes of their own: a file lock keeps them from both
            // building the same pack, and the second then reads the first's.
            File lockFile = new File(packFile.getPath() + ".lock");
            try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(lockFile.toPath(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
                 java.nio.channels.FileLock ignored = channel.lock()) {
                return gen3Locked(rom, packFile);
            } catch (IOException error) {
                Logs.w("Could not lock the game's data; preparing it anyway", error);
                return gen3Locked(rom, packFile);
            }
        }
    }

    private static Gen3Data gen3Locked(File rom, File packFile) {
        {
            GamePack pack = GamePack.load(packFile, Gen3Data.FORMAT);
            if (pack != null) {
                if (pack.has("unreadable.txt")) return null;
                Gen3Data data = Gen3Data.load(pack);
                if (data != null) return data;
            }
            long started = System.nanoTime();
            Gen3Data data;
            try {
                if (rom.length() > MOST) return null;
                data = Gen3Data.extract(java.nio.file.Files.readAllBytes(rom.toPath()));
            } catch (IOException | OutOfMemoryError error) {
                Logs.w("Could not read the game to prepare its data: " + error);
                return null;
            } catch (RuntimeException error) {
                Logs.w("Preparing the game's data failed", error);
                data = null;
            }
            long millis = (System.nanoTime() - started) / 1_000_000;
            GamePack built;
            if (data == null) {
                built = new GamePack(Gen3Data.FORMAT);
                built.putText("unreadable.txt", new String[] {"EOS could not find this game's data."});
                Logs.i("Game data: nothing EOS can read in this game (" + millis + " ms)");
            } else {
                built = data.pack();
                Logs.i("Game data: prepared in " + millis + " ms, " + built.size() / 1024 + " KB. "
                        + String.join("; ", data.notes));
            }
            try {
                built.save(packFile);
            } catch (IOException error) {
                Logs.w("Could not keep the game's data; it will be prepared again next time", error);
            }
            return data;
        }
    }
}
