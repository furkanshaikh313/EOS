package org.delta.android;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * What EOS worked out from one game's own files: names, sprites, tables, the region map and where the
 * game keeps its data in memory. It is built once, when the game is imported (or the first time it is
 * opened after an update that changed what is read), and kept beside the library, so opening the game
 * never reads the whole cartridge again.
 *
 * A zip of named entries: text as one line per entry ("species.txt"), numbers as little-endian arrays
 * (".i32", ".i64") and the rest as the game's own bytes (".bin"). [FORMAT] names what built it; a pack
 * from another version of the reader is built again. Unzipped, every part can be looked at, which helps
 * when a game reads wrongly.
 */
final class GamePack {
    /** An entry missing from a pack; a reader then goes without that part. */
    static final String NONE = "\u0000";
    private static final String FORMAT = "format.txt";

    private final Map<String, byte[]> entries = new TreeMap<>();

    /** A new pack, made by the reader named [format] (for example "gen3 v1"). */
    GamePack(String format) { putText(FORMAT, new String[] {format}); }

    private GamePack() {}

    String format() {
        String[] lines = text(FORMAT);
        return lines == null || lines.length == 0 ? null : lines[0];
    }

    boolean has(String name) { return entries.containsKey(name); }

    void put(String name, byte[] data) { if (data != null) entries.put(name, data); }

    byte[] bytes(String name) { return entries.get(name); }

    /** Lines of text; a null line is kept as [NONE]. */
    void putText(String name, String[] lines) {
        if (lines == null) return;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; ++i) {
            if (i > 0) out.append('\n');
            String line = lines[i] == null ? NONE : lines[i].replace('\n', ' ');
            out.append(line);
        }
        put(name, out.toString().getBytes(StandardCharsets.UTF_8));
    }

    String[] text(String name) {
        byte[] data = entries.get(name);
        if (data == null) return null;
        String all = new String(data, StandardCharsets.UTF_8);
        String[] lines = all.isEmpty() ? new String[] {""} : all.split("\n", -1);
        for (int i = 0; i < lines.length; ++i) if (NONE.equals(lines[i])) lines[i] = null;
        return lines;
    }

    /** A list of byte arrays (such as the files of an archive): their count, each one's length (-1 for none), then each. */
    void putFiles(String name, byte[][] files) {
        if (files == null) return;
        int size = 4 + 4 * files.length;
        for (byte[] file : files) size += file == null ? 0 : file.length;
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(files.length);
        for (byte[] file : files) out.putInt(file == null ? -1 : file.length);
        for (byte[] file : files) if (file != null) out.put(file);
        put(name, out.array());
    }

    byte[][] files(String name) {
        byte[] data = entries.get(name);
        if (data == null || data.length < 4) return null;
        ByteBuffer in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int count = in.getInt();
        if (count < 0 || 4L + 4L * count > data.length) return null;
        int[] lengths = new int[count];
        for (int i = 0; i < count; ++i) lengths[i] = in.getInt();
        byte[][] out = new byte[count][];
        for (int i = 0; i < count; ++i) {
            if (lengths[i] < 0) continue;
            if (lengths[i] > in.remaining()) return null;
            out[i] = new byte[lengths[i]];
            in.get(out[i]);
        }
        return out;
    }

    void putInts(String name, int[] values) {
        if (values == null) return;
        ByteBuffer out = ByteBuffer.allocate(4 * values.length).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) out.putInt(value);
        put(name, out.array());
    }

    int[] ints(String name) {
        byte[] data = entries.get(name);
        if (data == null) return null;
        ByteBuffer in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[data.length / 4];
        for (int i = 0; i < out.length; ++i) out[i] = in.getInt();
        return out;
    }

    void putLongs(String name, long[] values) {
        if (values == null) return;
        ByteBuffer out = ByteBuffer.allocate(8 * values.length).order(ByteOrder.LITTLE_ENDIAN);
        for (long value : values) out.putLong(value);
        put(name, out.array());
    }

    long[] longs(String name) {
        byte[] data = entries.get(name);
        if (data == null) return null;
        ByteBuffer in = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        long[] out = new long[data.length / 8];
        for (int i = 0; i < out.length; ++i) out[i] = in.getLong();
        return out;
    }

    /** Pictures as width, height, then ARGB pixels, one after another. */
    void putIcons(String name, List<GameInfo.Icon> icons) {
        if (icons == null) return;
        List<Integer> out = new ArrayList<>();
        for (GameInfo.Icon icon : icons) {
            out.add(icon == null ? 0 : icon.width());
            out.add(icon == null ? 0 : icon.height());
            out.add(icon == null ? 0 : icon.frames().size());
            if (icon != null) for (int[] frame : icon.frames()) for (int pixel : frame) out.add(pixel);
        }
        int[] flat = new int[out.size()];
        for (int i = 0; i < flat.length; ++i) flat[i] = out.get(i);
        putInts(name, flat);
    }

    List<GameInfo.Icon> icons(String name) {
        int[] flat = ints(name);
        if (flat == null) return null;
        List<GameInfo.Icon> out = new ArrayList<>();
        int at = 0;
        while (at + 3 <= flat.length) {
            int width = flat[at], height = flat[at + 1], frames = flat[at + 2];
            at += 3;
            if (width == 0 || height == 0 || frames == 0) {
                out.add(null);
                continue;
            }
            List<int[]> pictures = new ArrayList<>();
            for (int f = 0; f < frames && at + width * height <= flat.length; ++f, at += width * height) {
                pictures.add(java.util.Arrays.copyOfRange(flat, at, at + width * height));
            }
            out.add(new GameInfo.Icon(width, height, pictures));
        }
        return out;
    }

    /** Writes the pack in one piece: a reader never sees half of one. */
    void save(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Could not make " + parent);
        File partial = new File(file.getPath() + ".partial");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(partial))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        if (!partial.renameTo(file)) {
            if (!file.delete() || !partial.renameTo(file)) throw new IOException("Could not keep " + file);
        }
    }

    /** The pack in [file] if [format] built it; null when it is missing, damaged or from another version. */
    static GamePack load(File file, String format) {
        if (!file.isFile()) return null;
        GamePack pack = new GamePack();
        try (ZipInputStream zip = new ZipInputStream(new FileInputStream(file))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) pack.entries.put(entry.getName(), readAll(zip));
        } catch (IOException | RuntimeException error) {
            Logs.w("A game's data pack could not be read; it will be built again", error);
            return null;
        }
        return format.equals(pack.format()) ? pack : null;
    }

    /** Whether [file] holds a pack [format] built, reading only its format line. */
    static boolean current(File file, String format) {
        if (!file.isFile()) return false;
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file)) {
            ZipEntry entry = zip.getEntry(FORMAT);
            if (entry == null) return false;
            try (InputStream in = zip.getInputStream(entry)) {
                return format.equals(new String(readAll(in), StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException error) {
            return false;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        return out.toByteArray();
    }

    /** How big the pack is, for the log. */
    int size() {
        int total = 0;
        for (byte[] data : entries.values()) total += data.length;
        return total;
    }
}
