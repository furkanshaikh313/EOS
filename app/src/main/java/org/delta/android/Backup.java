package org.delta.android;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Moves a player's data between installs in one ZIP. The first entry lists everything that follows, so an
 * incomplete or altered file is refused before anything on this phone changes.
 */
final class Backup {
    static final String MANIFEST = "eos-backup.json";
    /** Backups with 3DS saves need 2. Others stay readable by versions from before 3DS games. */
    private static final int FORMAT = 2;
    private static final long MAX_MANIFEST = 16L * 1024 * 1024, SPARE_SPACE = 64L * 1024 * 1024;
    private static final String ID = "[0-9a-f]{40}", NAME = "[A-Za-z0-9][A-Za-z0-9_-]*";
    // Only these are copied, in either direction. The rest can be rebuilt by the app.
    private static final String ALLOWED = "saves/" + ID + "/" + NAME + "\\.(sav|state|png|rtc)"
            + "|covers/" + ID + "\\.custom"
            + "|skins/[A-Z0-9]+/(" + NAME + "\\.deltaskin|choice\\.txt)"
            + "|skin-[A-Z0-9]+\\.deltaskin"
            + "|system/(bios7\\.bin|bios9\\.bin|firmware\\.bin|gba_bios\\.bin|disksys\\.rom)";
    private static final String HEX = "[0-9A-Fa-f]{8}", CONSOLE_ID = "[0-9A-Fa-f]{32}";
    // The 3DS core's own layout: what games saved on the SD card, and the console's own settings. Each match is one
    // whole save, which must not be mixed with another.
    private static final String THREE_DS = "threeds/save/Azahar/(sdmc/Nintendo 3DS/" + CONSOLE_ID + "/" + CONSOLE_ID
            + "/(title/" + HEX + "/" + HEX + "/data|extdata/" + HEX + "/" + HEX + ")"
            + "|nand/data/" + CONSOLE_ID + "/(sysdata|extdata)/" + HEX + "/" + HEX + ")";
    private static final Pattern THREE_DS_FILE = Pattern.compile("(" + THREE_DS + ")((/(?!\\.{1,2}(/|$))[^/\\\\\\x00]+)+)");
    private static final String ROM = "roms/" + ID + "\\.[a-z0-9]+";

    /** An unpacked and checked backup that has not been applied yet. */
    record Pending(JSONObject manifest, int conflicts) {}
    /** {@code missing} names the games whose saves came back but whose game files were not in the backup. */
    record Result(int games, int saves, List<String> missing) {}

    private final Context context;
    private final GameStore store;
    private final File root, staging;

    Backup(Context context) {
        this.context = context.getApplicationContext();
        store = GameStore.get(context);
        root = this.context.getFilesDir();
        staging = new File(root, "restoring");
    }

    // ---- Making a backup

    private static boolean allowed(String path) { return path.matches(ALLOWED) || THREE_DS_FILE.matcher(path).matches(); }

    long size(boolean games) {
        long total = 0;
        for (String path : paths(games)) total += new File(root, path).length();
        return total;
    }

    private List<String> paths(boolean games) {
        List<String> found = new ArrayList<>();
        collect(root, "", games, found, new ArrayList<>());
        return found;
    }

    /** @param empty receives folders without files, as a 3DS game can expect one that it made */
    private void collect(File directory, String prefix, boolean games, List<String> found, List<String> empty) {
        File[] files = directory.listFiles();
        if (files == null) return;
        if (files.length == 0 && !prefix.isEmpty()) {
            String path = prefix.substring(0, prefix.length() - 1);
            if (THREE_DS_FILE.matcher(path).matches()) empty.add(path);
        }
        for (File file : files) {
            String path = prefix + file.getName();
            if (file.isDirectory()) {
                if (path.matches("(saves|covers|skins|system|roms|threeds)(/.*)?")) collect(file, path + "/", games, found, empty);
            } else if (allowed(path) || games && path.matches(ROM)) found.add(path);
        }
    }

    void write(OutputStream output, boolean games) throws IOException {
        List<String> paths = paths(games);
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(output, 64 * 1024))) {
            zip.setLevel(Deflater.BEST_SPEED);
            zip.putNextEntry(new ZipEntry(MANIFEST));
            zip.write(manifest(paths, games).toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            for (String path : paths) {
                zip.putNextEntry(new ZipEntry(path));
                try (InputStream input = Files.newInputStream(new File(root, path).toPath())) {
                    GameStore.transfer(input, zip, Long.MAX_VALUE);
                }
                zip.closeEntry();
            }
        }
    }

    private JSONObject manifest(List<String> paths, boolean games) throws IOException {
        try {
            JSONArray files = new JSONArray(), library = new JSONArray();
            for (String path : paths) {
                File file = new File(root, path);
                files.put(new JSONObject().put("path", path).put("size", file.length())
                        .put("modified", file.lastModified()));
            }
            for (GameStore.Game game : store.games()) {
                library.put(new JSONObject().put("id", game.id()).put("title", game.title())
                        .put("console", game.console().name()).put("extension", game.extension())
                        .putOpt("cover", game.cover()).put("played", game.played()));
            }
            JSONObject settings = new JSONObject();
            String[] saved = new File(context.getDataDir(), "shared_prefs").list();
            if (saved != null) for (String file : saved) {
                String name = file.endsWith(".xml") ? file.substring(0, file.length() - 4) : "";
                if (!isSettings(name)) continue;
                JSONObject values = new JSONObject();
                for (Map.Entry<String, ?> entry : preferences(name).getAll().entrySet()) {
                    Object value = entry.getValue();
                    if (!accepts(name, entry.getKey(), value)) Logs.w("Setting not backed up: " + entry.getKey());
                    // Through text, because 1.1f as a double would come back as 1.100000023841858.
                    else values.put(entry.getKey(), value instanceof Float ? Double.parseDouble(value.toString()) : value);
                }
                settings.put(name, values);
            }
            List<String> folders = new ArrayList<>();
            collect(new File(root, "threeds"), "threeds/", false, new ArrayList<>(), folders);
            boolean threeDs = !folders.isEmpty();
            for (String path : paths) threeDs |= path.startsWith("threeds/");
            return new JSONObject().put("format", threeDs ? FORMAT : 1).put("games", games).put("files", files)
                    .put("folders", new JSONArray(folders))
                    .put("library", library).put("settings", settings);
        } catch (JSONException impossible) {
            throw new IOException("Could not describe the backup", impossible);
        }
    }

    // ---- Reading a backup

    /** Unpacks next to the live data and checks every file. Nothing in use is touched. */
    Pending open(InputStream source) throws IOException {
        discard();
        boolean complete = false;
        try (ZipInputStream zip = new ZipInputStream(source)) {
            ZipEntry entry = zip.getNextEntry();
            if (entry == null || !MANIFEST.equals(entry.getName())) throw new IOException("This is not an EOS backup.");
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            GameStore.transfer(zip, text, MAX_MANIFEST);
            JSONObject manifest = new JSONObject(new String(text.toByteArray(), StandardCharsets.UTF_8));
            if (manifest.getInt("format") > FORMAT) {
                throw new IOException("This backup needs a newer version of EOS.");
            }
            Map<String, JSONObject> expected = new HashMap<>();
            long total = 0;
            JSONArray files = manifest.getJSONArray("files");
            for (int i = 0; i < files.length(); ++i) {
                JSONObject file = files.getJSONObject(i);
                String path = file.getString("path");
                if (!allowed(path) && !path.matches(ROM) || file.getLong("size") < 0) throw damaged(null);
                expected.put(path, file);
                total += file.getLong("size");
                if (total < 0) throw damaged(null);
            }
            if (total + SPARE_SPACE > root.getUsableSpace()) {
                throw new IOException("Not enough free space. This backup needs about " + (total + SPARE_SPACE) / 1_000_000 + " MB.");
            }
            while ((entry = zip.getNextEntry()) != null) {
                JSONObject file = expected.remove(entry.getName());
                if (file == null) throw damaged(null);
                unpack(zip, entry.getName(), file);
            }
            if (!expected.isEmpty()) throw damaged(null);
            JSONArray folders = manifest.optJSONArray("folders");
            for (int i = 0; folders != null && i < folders.length(); ++i) {
                String path = folders.getString(i);
                if (!THREE_DS_FILE.matcher(path).matches()) throw damaged(null);
                Files.createDirectories(new File(staging, path).toPath());
            }
            int conflicts = threeDsConflicts();
            for (File game : children(new File(staging, "saves"))) if (conflicts(game)) ++conflicts;
            complete = true;
            return new Pending(manifest, conflicts);
        } catch (JSONException | java.util.zip.ZipException | java.io.EOFException error) {
            throw damaged(error);
        } finally {
            if (!complete) discard();
        }
    }

    private void unpack(InputStream zip, String path, JSONObject file) throws IOException, JSONException {
        File target = new File(staging, path);
        Files.createDirectories(target.getParentFile().toPath());
        MessageDigest sha1;
        try {
            sha1 = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        long size = file.getLong("size"), copied;
        // The stream must stay open for the next entry.
        InputStream input = new DigestInputStream(new FilterInputStream(zip) {
            @Override public void close() {}
        }, sha1);
        try (OutputStream output = Files.newOutputStream(target.toPath())) {
            copied = GameStore.transfer(input, output, size);
        }
        if (copied != size) throw damaged(null);
        if (path.matches(ROM)) {
            StringBuilder id = new StringBuilder(40);
            for (byte value : sha1.digest()) id.append(String.format(Locale.ROOT, "%02x", value & 255));
            if (!target.getName().startsWith(id + ".")) throw damaged(null);
        }
        long modified = file.getLong("modified");
        if (modified > 0 && !target.setLastModified(modified)) Logs.w("Could not keep the date of " + path);
    }

    private static IOException damaged(Exception cause) {
        return new IOException("This backup is damaged or incomplete. Nothing was changed.", cause);
    }

    void discard() {
        delete(staging);
    }

    private static void delete(File file) {
        for (File child : children(file)) delete(child);
        if (!file.delete() && file.exists()) Logs.w("Could not remove " + file.getName());
    }

    private static File[] children(File directory) {
        File[] files = directory.listFiles();
        return files == null ? new File[0] : files;
    }

    // ---- Applying it

    /**
     * Adds the backup to what is here. Where both have progress in a game, {@code preferBackup} decides which
     * one continues, and the other one's automatic save becomes an ordinary save.
     */
    Result apply(Pending pending, boolean preferBackup) throws IOException {
        stopPlayer();
        try {
            int games = addGames(pending.manifest().getJSONArray("library"));
            JSONObject settings = pending.manifest().getJSONObject("settings");
            int saves = 0;
            List<String> missing = new ArrayList<>();
            for (File from : children(new File(staging, "saves"))) {
                String name = "game-" + from.getName();
                JSONObject values = settings.optJSONObject(name);
                values = values == null ? new JSONObject() : values;
                settings.put(name, values);
                saves += mergeSaves(from, values, preferBackup);
                if (store.find(from.getName()) == null) missing.add(title(pending.manifest(), from.getName()));
            }
            saves += mergeThreeDs(preferBackup);
            for (String directory : new String[]{"covers", "skins", "system"}) addMissing(directory);
            for (File file : children(staging)) if (file.isFile()) addMissing(file.getName());
            addSettings(settings);
            return new Result(games, saves, missing);
        } catch (JSONException error) {
            throw new IOException("Some of this backup could not be read.", error);
        } finally {
            discard();
        }
    }

    /** The player keeps its own copy of the settings in memory and would write it over the restored ones. */
    private void stopPlayer() {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        List<ActivityManager.RunningAppProcessInfo> running = manager == null ? null : manager.getRunningAppProcesses();
        if (running == null) return;
        for (ActivityManager.RunningAppProcessInfo process : running) {
            if (process.processName.matches(".*:(emulation|threeds)")) android.os.Process.killProcess(process.pid);
        }
    }

    private int addGames(JSONArray library) throws IOException, JSONException {
        int added = 0;
        for (int i = 0; i < library.length(); ++i) {
            JSONObject item = library.getJSONObject(i);
            String id = item.getString("id"), extension = item.getString("extension");
            Console console = Console.forFile("game." + extension);
            File rom = new File(staging, "roms/" + id + "." + extension);
            if (!id.matches(ID) || console == null || !rom.isFile()) continue;
            if (store.restore(new GameStore.Game(id, item.getString("title"), console, extension,
                    item.isNull("cover") ? null : item.getString("cover"), item.getLong("played")), rom)) ++added;
        }
        return added;
    }

    private static String title(JSONObject manifest, String id) throws JSONException {
        JSONArray library = manifest.getJSONArray("library");
        for (int i = 0; i < library.length(); ++i) {
            if (id.equals(library.getJSONObject(i).getString("id"))) return library.getJSONObject(i).getString("title");
        }
        return "A removed game";
    }

    private File live(File game) { return new File(root, "saves/" + game.getName()); }

    private static boolean isAuto(File file) { return file.getName().endsWith("-" + GameStore.AUTO + ".state"); }

    private static boolean isProgress(File file) { return file.getName().equals("battery.sav") || isAuto(file); }

    /** The cartridge clock belongs to its in-game save, but alone it is not progress worth asking about. */
    private static boolean isClock(File file) { return file.getName().equals("clock.rtc"); }

    /** Whether both sides have progress, and it is not the same progress. */
    private boolean conflicts(File from) throws IOException {
        File to = live(from);
        Set<String> names = new HashSet<>();
        boolean here = false, incoming = false;
        for (File file : children(to)) if (isProgress(file)) here |= names.add(file.getName());
        for (File file : children(from)) if (isProgress(file)) {
            incoming = true;
            names.add(file.getName());
        }
        if (!here || !incoming) return false;
        for (String name : names) if (!same(new File(from, name), new File(to, name))) return true;
        return false;
    }

    private static boolean same(File one, File two) throws IOException {
        // A missing file also has length 0, and an empty save is possible.
        if (!one.isFile() || !two.isFile() || one.length() != two.length()) return false;
        try (InputStream a = new java.io.BufferedInputStream(Files.newInputStream(one.toPath()));
             InputStream b = new java.io.BufferedInputStream(Files.newInputStream(two.toPath()))) {
            for (int value; (value = a.read()) != -1; ) if (value != b.read()) return false;
            return true;
        }
    }

    private int mergeSaves(File from, JSONObject settings, boolean preferBackup) throws IOException, JSONException {
        File to = live(from);
        Files.createDirectories(to.toPath());
        int added = 0;
        if (conflicts(from)) {
            // Keep the side that does not continue, before anything is replaced.
            File loser = preferBackup ? to : from;
            String label = preferBackup ? "Before restore" : "From backup";
            for (File file : children(loser)) {
                if (isAuto(file) && !contains(to, file, true)) {
                    keep(file, to, label, settings);
                    ++added;
                } else if (file.getName().equals("battery.sav")) {
                    Files.copy(file.toPath(), new File(to, "battery-" + System.currentTimeMillis() + ".sav").toPath(),
                            StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
            for (File file : children(loser)) {
                // An automatic save from the other side would otherwise load over the chosen in-game save.
                if (isAuto(file)) {
                    Files.deleteIfExists(picture(file).toPath());
                    Files.delete(file.toPath());
                } else if ((isProgress(file) || isClock(file)) && !preferBackup) Files.delete(file.toPath());
            }
        }
        // Read before the loop moves it: the clock follows the backup's in-game save, not its own.
        boolean incomingSave = new File(from, "battery.sav").isFile();
        for (File file : children(from)) {
            String name = file.getName();
            File target = new File(to, name);
            if (name.endsWith(".png")) continue; // Pictures travel with their save.
            if (!name.endsWith(".state")) {
                if (!target.exists() || isProgress(file) || isClock(file) && incomingSave) {
                    if (!same(file, target) && !isClock(file)) ++added;
                    move(file, target);
                }
                continue;
            }
            String slot = slot(name);
            boolean mine = !slot.equals(GameStore.AUTO_OLD) && !slot.equals(GameStore.UNDO) && !slot.startsWith(GameStore.BACKUP);
            if (isAuto(file) || !target.exists()) {
                if (!same(file, target)) ++added;
                move(picture(file), picture(target));
                move(file, target);
            } else if (mine && !contains(to, file, false)) {
                // The same slot holds a different save here, so keep both.
                String old = settings.optString("name-" + slot, slot.equals("quick") ? "Quick save"
                        : slot.matches("[123]") ? "Slot " + slot : "Save state");
                keep(file, to, old + " (from backup)", settings);
                ++added;
            }
        }
        return added;
    }

    // ---- 3DS saves

    /** Every 3DS save in the backup, as paths. */
    private Set<String> threeDsSaves() {
        List<String> files = new ArrayList<>(), empty = new ArrayList<>();
        collect(new File(staging, "threeds"), "threeds/", false, files, empty);
        files.addAll(empty);
        Set<String> saves = new TreeSet<>();
        for (String file : files) {
            Matcher match = THREE_DS_FILE.matcher(file);
            if (match.matches()) saves.add(match.group(1));
        }
        return saves;
    }

    /** The console's own settings change each time a game runs, so a difference there is not worth asking about. */
    private static boolean isGameSave(String save) { return save.contains("/sdmc/"); }

    private int threeDsConflicts() throws IOException {
        int games = 0, extra = 0;
        for (String save : threeDsSaves()) {
            File here = new File(root, save);
            if (!isGameSave(save) || !here.isDirectory() || sameTree(new File(staging, save), here)) continue;
            if (save.contains("/title/")) ++games;
            else ++extra; // Belongs to one of the games, or stands alone.
        }
        return Math.max(games, Math.min(extra, 1));
    }

    /** Takes over whole saves only. The one that does not continue is kept in {@code threeds/replaced}. */
    private int mergeThreeDs(boolean preferBackup) throws IOException {
        int added = 0;
        File replaced = new File(root, "threeds/replaced/" + System.currentTimeMillis());
        for (String save : threeDsSaves()) {
            File from = new File(staging, save), to = new File(root, save);
            if (to.exists()) {
                if (!isGameSave(save) || sameTree(from, to)) continue;
                File keep = new File(replaced, save);
                Files.createDirectories(keep.getParentFile().toPath());
                Files.move((preferBackup ? to : from).toPath(), keep.toPath());
                if (!preferBackup) continue;
            }
            Files.createDirectories(to.getParentFile().toPath());
            Files.move(from.toPath(), to.toPath());
            if (isGameSave(save)) ++added;
        }
        return added;
    }

    private static boolean sameTree(File one, File two) throws IOException {
        if (one.isDirectory() != two.isDirectory()) return false;
        if (!one.isDirectory()) return same(one, two);
        File[] files = children(one);
        if (files.length != children(two).length) return false;
        for (File file : files) if (!sameTree(file, new File(two, file.getName()))) return false;
        return true;
    }

    private static String slot(String name) {
        return name.substring(name.indexOf('-') + 1, name.length() - ".state".length());
    }

    private static File picture(File state) {
        String name = state.getName();
        return new File(state.getParentFile(), name.substring(0, name.length() - ".state".length()) + ".png");
    }

    /** Whether a save with the same content is already here, so that restoring twice adds nothing. */
    private static boolean contains(File directory, File state, boolean manualOnly) throws IOException {
        for (File file : children(directory)) {
            if (file.getName().endsWith(".state") && !file.equals(state) && !(manualOnly && !slot(file.getName()).startsWith("m"))
                    && same(file, state)) return true;
        }
        return false;
    }

    private static void keep(File state, File directory, String label, JSONObject settings) throws IOException, JSONException {
        String core = state.getName().substring(0, state.getName().indexOf('-'));
        long number = System.currentTimeMillis();
        while (new File(directory, core + "-m" + number + ".state").exists()) ++number;
        File target = new File(directory, core + "-m" + number + ".state");
        Files.copy(state.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        if (picture(state).isFile()) Files.copy(picture(state).toPath(), picture(target).toPath());
        settings.put("name-m" + number, label);
    }

    private static void move(File from, File to) throws IOException {
        if (from.isFile()) Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private void addMissing(String path) throws IOException {
        File from = new File(staging, path), to = new File(root, path);
        if (from.isDirectory()) {
            Files.createDirectories(to.toPath());
            for (File child : children(from)) addMissing(path + "/" + child.getName());
        } else if (!to.exists()) move(from, to);
    }

    // ---- Settings

    private static boolean isSettings(String name) {
        return name.matches("settings|playback(-3ds)?|controller-mappings|game-" + ID);
    }

    /** Guards against values of the wrong type, which would crash the app each time it reads them. */
    private static boolean accepts(String name, String key, Object value) {
        return switch (name) {
            // Microphone use depends on a permission that a new install does not have yet.
            case "settings" -> value instanceof Boolean && !key.equals("mic");
            case "controller-mappings" -> value instanceof Integer;
            case "playback", "playback-3ds" -> key.startsWith("collapsed-") ? value instanceof Boolean
                    : (key.startsWith("speed-") || key.equals("skin-opacity")) && value instanceof Number;
            default -> key.equals("skin") || key.startsWith("cheat") || key.startsWith("name-") ? value instanceof String
                    : (key.startsWith("lock-") || key.equals("top-screen-only") || key.equals("compatible")) && value instanceof Boolean;
        };
    }

    /** Adds only what is not set here. */
    private void addSettings(JSONObject settings) throws JSONException {
        for (Iterator<String> names = settings.keys(); names.hasNext(); ) {
            String name = names.next();
            if (!isSettings(name)) continue;
            SharedPreferences current = preferences(name);
            SharedPreferences.Editor editor = current.edit();
            JSONObject values = settings.getJSONObject(name);
            for (Iterator<String> keys = values.keys(); keys.hasNext(); ) {
                String key = keys.next();
                Object value = values.get(key);
                if (current.contains(key) || !accepts(name, key, value)) continue;
                if (value instanceof Boolean flag) editor.putBoolean(key, flag);
                else if (value instanceof String text) editor.putString(key, text);
                else if (name.startsWith("playback")) editor.putFloat(key, ((Number) value).floatValue());
                else editor.putInt(key, (Integer) value);
            }
            if (!editor.commit()) Logs.w("Could not restore " + name);
        }
    }

    /** Most of these belong to the player's process, so this must notice when the file has changed. */
    @SuppressWarnings("deprecation")
    private SharedPreferences preferences(String name) {
        return context.getSharedPreferences(name, Context.MODE_MULTI_PROCESS);
    }
}
