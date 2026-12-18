package org.delta.android;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.AtomicFile;

import org.eos.threeds.ThreeDs;

import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

final class GameStore extends SQLiteOpenHelper {
    static final int MAX_STATE = 128 * 1024 * 1024;
    // Reserved save-state slots. Other slots belong to the user.
    static final String AUTO = "auto", AUTO_OLD = "auto2", UNDO = "undo", BACKUP = "backup-";
    private static final int MAX_ARCHIVE_ENTRIES = 512, MAX_MOD_ENTRIES = 100_000;
    private static final long MAX_ARCHIVE_BYTES = 1024L * 1024 * 1024;
    private static final long PROGRESS_STEP = 16L * 1024 * 1024, SPARE_SPACE = 300L * 1000 * 1000;
    private static final String PARTIAL = ".part", CIA = "A .cia game has to be installed on a 3DS first. Use a .3ds or .cci copy.";
    private static final OutputStream DISCARD = new OutputStream() {
        @Override public void write(int ignored) {}
        @Override public void write(byte[] bytes, int offset, int length) {}
    };
    @SuppressLint("StaticFieldLeak") // The singleton is constructed with the application context.
    private static GameStore instance;

    static synchronized GameStore get(Context context) {
        if (instance == null) instance = new GameStore(context.getApplicationContext());
        return instance;
    }

    record Game(String id, String title, Console console, String extension, String cover, long played) {}
    record Cheat(String name, String code) {}

    private final Context context;

    private GameStore(Context context) {
        super(context, "delta-library.db", null, 1);
        this.context = context;
    }

    @Override public void onCreate(SQLiteDatabase database) {
        database.execSQL("CREATE TABLE games (id TEXT PRIMARY KEY, title TEXT NOT NULL, " +
                "console TEXT NOT NULL, extension TEXT NOT NULL, cover TEXT, played INTEGER NOT NULL DEFAULT 0)");
    }

    @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
        throw new IllegalStateException("Missing Delta library migration");
    }

    List<Game> games() {
        ArrayList<Game> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("games", null, null, null,
                null, null, "played DESC, title COLLATE NOCASE")) {
            while (cursor.moveToNext()) result.add(readGame(cursor));
        }
        return result;
    }

    Game find(String id) {
        if (id == null || !id.matches("[0-9a-f]{40}")) return null;
        try (Cursor cursor = getReadableDatabase().query("games", null, "id = ?", new String[]{id},
                null, null, null)) {
            return cursor.moveToFirst() ? readGame(cursor) : null;
        }
    }

    private static Game readGame(Cursor cursor) {
        return new Game(cursor.getString(cursor.getColumnIndexOrThrow("id")),
                cursor.getString(cursor.getColumnIndexOrThrow("title")),
                Console.valueOf(cursor.getString(cursor.getColumnIndexOrThrow("console"))),
                cursor.getString(cursor.getColumnIndexOrThrow("extension")),
                cursor.getString(cursor.getColumnIndexOrThrow("cover")),
                cursor.getLong(cursor.getColumnIndexOrThrow("played")));
    }

    private File directory(String name) {
        File dir = new File(context.getFilesDir(), name);
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IllegalStateException("Could not create " + name);
        }
        return dir;
    }

    File rom(Game game) { return new File(directory("roms"), game.id() + "." + game.extension()); }
    File systemDirectory() { return directory("system"); }
    /** The 3DS core keeps every game's saves here in its own layout, as a 3DS does on its SD card. */
    File threeDsDirectory() { return directory("threeds"); }
    File saveDirectory(Game game) { return directory("saves/" + game.id()); }
    /** What EOS worked out from the game's own files, kept so it is not worked out again ({@link GamePack}). */
    File pack(Game game) { return new File(directory("packs"), game.id() + ".pack"); }
    File battery(Game game) { return new File(saveDirectory(game), "battery.sav"); }
    File clock(Game game) { return new File(saveDirectory(game), "clock.rtc"); }
    File state(Game game, String slot) { return new File(saveDirectory(game), game.console().core + "-" + slot + ".state"); }
    File thumbnail(Game game, String slot) { return new File(saveDirectory(game), game.console().core + "-" + slot + ".png"); }

    /** Slots that hold a state for this game's core, newest first. */
    List<String> slots(Game game) {
        String prefix = game.console().core + "-", suffix = ".state";
        List<String> result = new ArrayList<>();
        String[] names = saveDirectory(game).list();
        if (names == null) return result;
        for (String name : names) {
            if (name.startsWith(prefix) && name.endsWith(suffix)) {
                result.add(name.substring(prefix.length(), name.length() - suffix.length()));
            }
        }
        java.util.Map<String, Long> saved = new java.util.HashMap<>();
        for (String slot : result) saved.put(slot, state(game, slot).lastModified());
        result.sort((a, b) -> Long.compare(saved.get(b), saved.get(a)));
        return result;
    }

    void copyState(Game game, String from, String to) throws IOException {
        Files.copy(state(game, from).toPath(), state(game, to).toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        File picture = thumbnail(game, from);
        if (picture.isFile()) {
            Files.copy(picture.toPath(), thumbnail(game, to).toPath(), StandardCopyOption.REPLACE_EXISTING);
        } else Files.deleteIfExists(thumbnail(game, to).toPath());
    }

    boolean deleteState(Game game, String slot) {
        File state = state(game, slot);
        new AtomicFile(state).delete();
        File picture = thumbnail(game, slot);
        if (!picture.delete() && picture.exists()) Logs.w("Could not remove thumbnail");
        return !state.exists();
    }

    File cover(Game game) { return new File(directory("covers"), game.id() + ".custom"); }

    void markPlayed(Game game) {
        ContentValues values = new ContentValues();
        values.put("played", System.currentTimeMillis());
        getWritableDatabase().update("games", values, "id = ?", new String[]{game.id()});
    }

    void rename(Game game, String title) {
        ContentValues values = new ContentValues();
        values.put("title", title);
        getWritableDatabase().update("games", values, "id = ?", new String[]{game.id()});
    }

    void remove(Game game) {
        getWritableDatabase().delete("games", "id = ?", new String[]{game.id()});
        if (!rom(game).delete() && rom(game).exists()) Logs.w("Could not remove ROM " + game.id());
        if (!pack(game).delete() && pack(game).exists()) Logs.w("Could not remove the data pack of " + game.id());
        new File(pack(game).getPath() + ".lock").delete();
    }

    record ImportResult(int added, int duplicates, List<String> errors) {}

    /** An import that was cut off by Android leaves its unfinished copy, which can be gigabytes. */
    synchronized void removePartial() {
        File[] files = directory("roms").listFiles((folder, name) -> name.endsWith(PARTIAL));
        if (files != null) for (File file : files) if (!file.delete()) Logs.w("Could not remove an unfinished import");
    }

    /** @param progress told how many bytes of the current game are copied, for large games */
    synchronized ImportResult importDocuments(List<Uri> uris, LongConsumer progress) {
        List<String> errors = new ArrayList<>();
        int[] counts = new int[2];
        for (Uri uri : uris) {
            String name = displayName(uri);
            try (InputStream source = open(uri)) {
                if ("zip".equals(Console.extension(name))) {
                    importArchive(source, counts, errors, progress);
                } else {
                    counts[importRom(source, name, errors, progress) ? 0 : 1]++;
                }
            } catch (IOException | RuntimeException error) {
                errors.add(name + " — " + error.getMessage());
            }
        }
        return new ImportResult(counts[0], counts[1], errors);
    }

    private void importArchive(InputStream source, int[] counts, List<String> errors, LongConsumer progress) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(source)) {
            long remaining = MAX_ARCHIVE_BYTES;
            int entries = 0, supported = 0, sdFiles = 0;
            boolean cia = false;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entries == 0 && entry.getName().equals(Backup.MANIFEST)) {
                    throw new IOException("This is an EOS backup. Use Settings → Files & backup → Restore a backup.");
                }
                if (++entries > MAX_ARCHIVE_ENTRIES) throw new IOException("Archive has too many entries");
                String path = entry.getName().replace('\\', '/');
                String name = path.substring(path.lastIndexOf('/') + 1);
                Console console = Console.forFile(name);
                boolean install = "cia".equals(Console.extension(name));
                // A 3DS game may be larger than everything else together. Free space is its limit.
                boolean large = console == Console.N3DS || install;
                LimitedInput entryInput = new LimitedInput(zip, large ? Console.N3DS.maxSize() : Math.min(Console.DS.maxSize(), remaining));
                cia |= install;
                File sd = entry.isDirectory() || console != null || path.startsWith("__MACOSX/") || name.startsWith(".") ? null : sdCardFile(path);
                if (sd != null) {
                    // 3DS homebrew comes with files it reads from the SD card, such as its data, under "3ds/".
                    LimitedInput sdInput = new LimitedInput(zip, Console.N3DS.maxSize());
                    writeSdCardFile(sd, sdInput, progress);
                    sdFiles++;
                    zip.closeEntry();
                    continue;
                }
                if (!entry.isDirectory() && !path.startsWith("__MACOSX/") && !name.startsWith(".") && console != null) {
                    supported++;
                    try {
                        counts[importRom(entryInput, name, errors, progress) ? 0 : 1]++;
                    } catch (IOException | RuntimeException error) {
                        if (entryInput.exceeded || error instanceof ZipException || error instanceof EOFException) throw error;
                        errors.add(name + " — " + error.getMessage());
                    }
                }
                // Bound decompression of ignored members too. ZipInputStream.closeEntry drains them.
                transfer(entryInput, DISCARD, Long.MAX_VALUE);
                if (!large) remaining -= entryInput.count;
                zip.closeEntry();
            }
            if (sdFiles > 0) Logs.i("Import: put " + sdFiles + " files on the 3DS SD card");
            if (supported == 0 && sdFiles > 0) errors.add(sdFiles + " files were put on the 3DS SD card, but there was no game in the ZIP.");
            else if (supported == 0) throw new IOException(cia ? CIA : "No supported games in the ZIP");
        } catch (ZipException | EOFException error) {
            throw new IOException(String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT).contains("encrypted")
                    ? "This ZIP has a password. Extract it first, then import the game inside."
                    : "This ZIP is damaged or incomplete.", error);
        }
    }

    /** The 3DS core's SD card, laid out as a 3DS's: its saves in "Nintendo 3DS", homebrew in "3ds". */
    File sdCard() { return new File(threeDsDirectory(), "save/Azahar/sdmc"); }

    /**
     * Where a file of a homebrew ZIP goes on the 3DS SD card: one inside a "3ds" folder, at the top of the ZIP or
     * one folder down, keeps its path from there. Null for any other file, and for any path that would leave the card.
     */
    File sdCardFile(String path) {
        String[] parts = path.split("/");
        for (int i = 0; i < Math.min(2, parts.length - 1); ++i) {
            if (!parts[i].equalsIgnoreCase("3ds")) continue;
            File out = new File(sdCard(), "3ds");
            for (int j = i + 1; j < parts.length; ++j) {
                String part = parts[j];
                if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf('\\') >= 0 || part.indexOf(0) >= 0) return null;
                out = new File(out, part);
            }
            return out;
        }
        return null;
    }

    private void writeSdCardFile(File target, InputStream input, LongConsumer progress) throws IOException {
        File folder = target.getParentFile();
        if (folder == null || !folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) {
            throw new IOException("Could not make a folder on the 3DS SD card");
        }
        File partial = new File(folder, target.getName() + PARTIAL);
        try {
            try (OutputStream out = new FileOutputStream(partial)) {
                copyRom(input, out, Console.N3DS.maxSize(), partial, progress);
            }
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(partial.toPath());
        }
    }

    /** The folder of [game]'s mod, which the 3DS core reads in place of the cartridge's files; null when it is not a 3DS game. */
    File modFolder(Game game) {
        String id = game.console() == Console.N3DS ? ThreeDsReader.titleId(rom(game)) : null;
        return id == null ? null : ThreeDsReader.modFolder(threeDsDirectory(), id);
    }

    boolean hasMod(Game game) {
        File folder = modFolder(game);
        String[] inside = folder == null ? null : folder.list();
        return inside != null && inside.length > 0;
    }

    /**
     * Puts the 3DS mod in the ZIP at [uri] in place of [game]'s mod, as the core and the companion read them: whatever
     * is in a "romfs" or "exefs" folder keeps its path from there, wherever that folder is in the ZIP (such as under
     * luma/titles/(title number)), and a lone code.ips, code.bps or code.bin goes in "exefs". Returns what to tell the
     * player. The game's data pack is made again, from the mod.
     */
    synchronized String installMod(Game game, Uri uri) throws IOException {
        String id = ThreeDsReader.titleId(rom(game));
        if (id == null) throw new IOException("This game's title number could not be read, so a mod cannot be added.");
        File folder = ThreeDsReader.modFolder(threeDsDirectory(), id);
        File staging = new File(folder.getParentFile(), id + PARTIAL);
        deleteTree(staging);
        int count = 0, entries = 0;
        String other = null;
        try (InputStream source = open(uri); ZipInputStream zip = new ZipInputStream(source)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_MOD_ENTRIES) throw new IOException("This mod has too many files.");
                String path = entry.getName().replace('\\', '/');
                if (entry.isDirectory() || path.startsWith("__MACOSX/")) continue;
                String[] parts = path.split("/");
                for (String part : parts) if (part.matches("[0-9A-Fa-f]{16}") && !part.equalsIgnoreCase(id)) other = part.toUpperCase(Locale.ROOT);
                File target = modFile(staging, parts);
                if (target == null) continue;
                File parent = target.getParentFile();
                if (parent == null || !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw new IOException("Could not make the mod's folders");
                try (OutputStream out = new FileOutputStream(target)) {
                    copyRom(new LimitedInput(zip, Console.N3DS.maxSize()), out, Console.N3DS.maxSize(), target, bytes -> {});
                }
                count++;
                zip.closeEntry();
            }
        } catch (ZipException | EOFException error) {
            deleteTree(staging);
            throw new IOException("This ZIP is damaged or incomplete.", error);
        } catch (IOException | RuntimeException error) {
            deleteTree(staging);
            throw error;
        }
        if (count == 0) {
            deleteTree(staging);
            throw new IOException("There is no romfs or exefs folder in this ZIP, so it is not a 3DS mod.");
        }
        deleteTree(folder);
        if (!staging.renameTo(folder)) {
            deleteTree(staging);
            throw new IOException("Could not put the mod in place");
        }
        Files.deleteIfExists(pack(game).toPath());
        Logs.i("Mod: " + count + " files for " + id + (other == null ? "" : ", made for " + other));
        return "Mod added (" + count + " files)." + (other == null ? ""
                : " It names another copy of the game (" + other + "), so it may not work with this one.");
    }

    /** Takes [game]'s mod away; the game's data pack is made again, from the cartridge. */
    synchronized void removeMod(Game game) throws IOException {
        File folder = modFolder(game);
        if (folder != null) deleteTree(folder);
        Files.deleteIfExists(pack(game).toPath());
    }

    /** Where a ZIP entry of a mod goes in [root], or null for one that is not part of it or would leave it. */
    private static File modFile(File root, String[] parts) {
        int from = -1;
        for (int i = 0; i < parts.length - 1 && from < 0; ++i) {
            if (parts[i].equalsIgnoreCase("romfs") || parts[i].equalsIgnoreCase("exefs")) from = i;
        }
        File out;
        if (from >= 0) {
            out = new File(root, parts[from].toLowerCase(Locale.ROOT));
            from++;
        } else if (parts[parts.length - 1].matches("(?i)code\\.(ips|bps|bin)")) {
            out = new File(root, "exefs");
            from = parts.length - 1;
        } else return null;
        for (int i = from; i < parts.length; ++i) {
            String part = parts[i];
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.indexOf(0) >= 0) return null;
            out = new File(out, i == parts.length - 1 && from == parts.length - 1 ? part.toLowerCase(Locale.ROOT) : part);
        }
        return out;
    }

    private static void deleteTree(File file) throws IOException {
        if (!file.exists()) return;
        File[] inside = file.isDirectory() && !Files.isSymbolicLink(file.toPath()) ? file.listFiles() : null;
        if (inside != null) for (File each : inside) deleteTree(each);
        Files.deleteIfExists(file.toPath());
    }

    private static final class LimitedInput extends InputStream {
        private final InputStream input;
        private final long limit;
        long count;
        boolean exceeded;

        LimitedInput(InputStream input, long limit) {
            this.input = input;
            this.limit = limit;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            int read = input.read(bytes, offset, (int) Math.min(length, limit - count + 1));
            if (read > 0) count += read;
            if (count > limit) {
                exceeded = true;
                throw new IOException("Archive exceeds the import size limit");
            }
            return read;
        }
    }

    private boolean importRom(InputStream source, String name, List<String> errors, LongConsumer progress) throws IOException {
        Console console = Console.forFile(name);
        if (console == null) throw new IOException("cia".equals(Console.extension(name)) ? CIA : "Unsupported game format");
        File temporary = File.createTempFile("rom-", PARTIAL, directory("roms"));
        try {
            MessageDigest sha1;
            try {
                sha1 = MessageDigest.getInstance("SHA-1");
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
            try (DigestOutputStream out = new DigestOutputStream(new FileOutputStream(temporary), sha1)) {
                if (copyRom(source, out, console.maxSize(), temporary, progress) == 0) throw new IOException("Empty game file");
            }
            StringBuilder identifier = new StringBuilder(40);
            for (byte value : sha1.digest()) identifier.append(String.format(Locale.ROOT, "%02x", value & 255));
            String id = identifier.toString();
            Game existing = find(id);
            if (existing != null) {
                if (!rom(existing).isFile()) Files.move(temporary.toPath(), rom(existing).toPath(), StandardCopyOption.REPLACE_EXISTING);
                return false;
            }
            String title = name.substring(0, name.lastIndexOf('.')).trim();
            String artwork = null;
            String[] metadata = metadata(id);
            if (metadata != null) {
                if (metadata[0] != null && !metadata[0].trim().isEmpty()) title = metadata[0];
                artwork = metadata[1];
            }
            if (console == Console.N3DS && ThreeDs.encrypted(temporary)) {
                errors.add(name + " — added, but this copy looks encrypted, so it will probably not open. Use a decrypted copy.");
            }
            Game game = new Game(id, title.isEmpty() ? name : title, console, Console.extension(name), artwork, 0);
            File destination = rom(game);
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            try {
                insert(game);
            } catch (RuntimeException error) {
                Files.deleteIfExists(destination.toPath());
                throw error;
            }
            return true;
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    /** Copies a game, stopping before it fills the phone. */
    private static long copyRom(InputStream input, OutputStream output, long limit, File target, LongConsumer progress) throws IOException {
        byte[] buffer = new byte[256 * 1024];
        long total = 0, next = PROGRESS_STEP;
        for (int read; (read = input.read(buffer)) != -1;) {
            total += read;
            if (total > limit) throw new IOException("File exceeds the allowed size");
            output.write(buffer, 0, read);
            if (total < next) continue;
            next = total + PROGRESS_STEP;
            if (target.getUsableSpace() < SPARE_SPACE) throw new IOException("There is not enough free space on this phone for this game.");
            progress.accept(total);
        }
        return total;
    }

    private void insert(Game game) {
        ContentValues values = new ContentValues();
        values.put("id", game.id());
        values.put("title", game.title());
        values.put("console", game.console().name());
        values.put("extension", game.extension());
        values.put("cover", game.cover());
        values.put("played", game.played());
        getWritableDatabase().insertOrThrow("games", null, values);
    }

    /** Adds a game from a backup. A game that is already here keeps its own details. */
    synchronized boolean restore(Game game, File rom) throws IOException {
        Game existing = find(game.id());
        File destination = rom(existing == null ? game : existing);
        if (!destination.isFile()) Files.move(rom.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
        if (existing != null) return false;
        insert(game);
        return true;
    }

    private String[] metadata(String id) {
        try {
            try (SQLiteDatabase database = openMetadata(false);
                 Cursor cursor = database.rawQuery("SELECT r.releaseTitleName, r.releaseCoverFront " +
                         "FROM ROMs g JOIN RELEASES r ON g.romID = r.romID " +
                         "WHERE g.romHashSHA1 = ? ORDER BY r.releaseID LIMIT 1",
                         new String[]{id.toUpperCase(Locale.ROOT)})) {
                return cursor.moveToFirst() ? new String[]{cursor.getString(0), cursor.getString(1)} : null;
            }
        } catch (IOException | SQLiteException error) {
            Logs.w("Game metadata unavailable", error);
            return null;
        }
    }

    List<Cheat> cheats(Game game) throws IOException {
        int romId;
        try (SQLiteDatabase metadata = openMetadata(false);
             Cursor rows = metadata.rawQuery("SELECT romID FROM ROMs WHERE romHashSHA1 = ? LIMIT 1",
                     new String[]{game.id().toUpperCase(Locale.ROOT)})) {
            if (!rows.moveToFirst()) return new ArrayList<>();
            romId = rows.getInt(0);
        }
        List<Cheat> result = new ArrayList<>();
        try (SQLiteDatabase cheats = openMetadata(true);
             Cursor rows = cheats.rawQuery("SELECT cheatName, cheatCode FROM CHEATS " +
                     "WHERE romID = ? ORDER BY cheatName COLLATE NOCASE LIMIT 500", new String[]{Integer.toString(romId)})) {
            while (rows.moveToNext()) result.add(new Cheat(rows.getString(0), rows.getString(1)));
        }
        return result;
    }

    private synchronized SQLiteDatabase openMetadata(boolean cheats) throws IOException {
        String name = cheats ? "cheatbase-v1.sqlite" : "openvgdb-v3.sqlite";
        File file = new File(directory("metadata"), name);
        if (!file.isFile()) {
            if (cheats) {
                try (ZipInputStream zip = new ZipInputStream(context.getAssets().open("cheatbase.zip"))) {
                    ZipEntry entry;
                    while ((entry = zip.getNextEntry()) != null) {
                        if ("cheatbase.sqlite".equals(entry.getName())) {
                            writeAtomically(file, zip, 64L * 1024 * 1024);
                            break;
                        }
                    }
                }
            } else {
                try (InputStream input = context.getAssets().open("openvgdb.sqlite")) {
                    writeAtomically(file, input, 64L * 1024 * 1024);
                }
            }
        }
        return SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY);
    }

    String displayName(Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        } catch (RuntimeException error) {
            Logs.w("Document name unavailable", error);
        }
        String part = uri.getLastPathSegment();
        return part == null ? "Document" : part;
    }

    InputStream open(Uri uri) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        InputStream input = resolver.openInputStream(uri);
        if (input == null) throw new IOException("Could not open document");
        return input;
    }

    static long transfer(InputStream input, OutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        for (int read; (read = input.read(buffer)) != -1;) {
            total += read;
            if (total > limit) throw new IOException("File exceeds the allowed size");
            output.write(buffer, 0, read);
        }
        return total;
    }

    static void writeAtomically(File target, InputStream input, long limit) throws IOException {
        AtomicFile file = new AtomicFile(target);
        FileOutputStream out = file.startWrite();
        try {
            if (transfer(input, out, limit) == 0) throw new IOException("File is empty");
            file.finishWrite(out);
        } catch (IOException | RuntimeException error) {
            file.failWrite(out);
            throw error;
        }
    }
}
