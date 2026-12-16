package org.eos.zipimport;

import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * Copies a game into a folder, straight from a .zip or as a plain file.
 *
 * <p>The zip is unpacked as it is read, so it never needs room for an extra copy. The game appears in the folder
 * only once it is complete; after a failure the folder is as it was. Calls block, so use a background thread.
 * Interrupting that thread cancels with an {@link InterruptedIOException}.
 */
public final class GameImport {
    public interface Progress {
        /** Called about every 20 MB on the importing thread. {@code percent} is -1 when the size is unknown. */
        void update(int percent, long bytesWritten);
    }

    /** Called when space runs low. Delete something and return true, or return false to stop the import. */
    public interface MakeRoom { boolean free(); }

    private static final String PART = ".import.part";

    private final File folder;
    private final String[] extensions;
    private long spare = 300_000_000L;
    private long reclaimable;
    private Progress progress = (percent, bytes) -> { };
    private MakeRoom makeRoom = () -> false;

    /** @param extensions the wanted file types without a dot, such as {@code "3ds", "cci"} */
    public GameImport(File folder, String... extensions) {
        this.folder = folder;
        this.extensions = extensions.clone();
    }

    /** Free space to leave on the device. 300 MB unless changed. */
    public GameImport spare(long bytes) { spare = bytes; return this; }

    public GameImport progress(Progress listener) { progress = listener; return this; }

    /** @param bytes how much {@code action} can free, so that games too big even then are refused at once */
    public GameImport makeRoom(long bytes, MakeRoom action) {
        reclaimable = bytes;
        makeRoom = action;
        return this;
    }

    /** Whether this name has one of the wanted extensions. */
    public boolean accepts(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String extension : extensions) {
            if (lower.endsWith("." + extension.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /**
     * Imports the first wanted game in a zip, at any folder depth.
     *
     * @param size the zip's size in bytes for progress, or -1
     * @return the finished file. It replaces a file with the same name.
     */
    public File fromZip(InputStream zip, long size) throws IOException {
        Counter source = new Counter(zip);
        try {
            ZipInputStream archive = new ZipInputStream(source);
            ZipEntry game = find(archive);
            return copy(archive, safeName(game.getName()), game.getSize(), source, size);
        } catch (ZipException | EOFException error) {
            boolean locked = String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT).contains("encrypted");
            throw locked ? failure(ImportException.Reason.PASSWORD, "The zip has a password", error)
                    : failure(ImportException.Reason.DAMAGED, "The zip is damaged", error);
        } catch (IllegalArgumentException error) { // Names that are not valid text.
            throw failure(ImportException.Reason.DAMAGED, "The zip is damaged", error);
        }
    }

    /** Imports a game that is not in a zip. {@code size} may be -1. */
    public File fromFile(InputStream file, String name, long size) throws IOException {
        Counter source = new Counter(file);
        return copy(source, safeName(name), size, source, size);
    }

    private ZipEntry find(ZipInputStream archive) throws IOException {
        List<String> names = new ArrayList<>();
        boolean any = false, nested = false;
        for (ZipEntry entry; (entry = archive.getNextEntry()) != null; ) {
            any = true;
            String name = safeName(entry.getName());
            if (entry.isDirectory() || name.startsWith("._")) continue; // macOS adds "._" companions.
            if (accepts(name)) return entry;
            if (names.size() < 1000) names.add(name);
            nested |= name.toLowerCase(Locale.ROOT).matches(".*\\.(zip|7z|rar)");
        }
        if (!any) throw new ZipException("Empty, or not a zip");
        throw new ImportException(nested ? ImportException.Reason.NESTED_ARCHIVE : ImportException.Reason.NO_GAME,
                nested ? "The zip holds another archive" : "The zip holds no game", names, -1, null);
    }

    private File copy(InputStream in, String name, long size, Counter source, long total) throws IOException {
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("The folder could not be made");
        if (size > folder.getUsableSpace() - spare + reclaimable) throw full(size);
        File part = new File(folder, PART), target = new File(folder, name);
        try {
            try (FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[1 << 18];
                long done = 0, checked = 0;
                for (int count; (count = in.read(buffer)) > 0; ) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled");
                    out.write(buffer, 0, count);
                    done += count;
                    if (done - checked < 20_000_000) continue;
                    checked = done;
                    if (folder.getUsableSpace() < spare && !makeRoom.free()) throw full(size);
                    progress.update(total > 0 ? (int) Math.min(99, source.read * 100 / total) : -1, done);
                }
            }
            if (target.exists() && !target.delete() || !part.renameTo(target)) {
                throw new IOException("The finished game could not be put in place");
            }
            return target;
        } finally {
            if (part.exists() && !part.delete()) part.deleteOnExit();
        }
    }

    private ImportException full(long size) {
        return new ImportException(ImportException.Reason.NO_SPACE, "Not enough space", Collections.emptyList(),
                size < 0 ? -1 : size + spare, null);
    }

    private static ImportException failure(ImportException.Reason reason, String message, Throwable cause) {
        return new ImportException(reason, message, Collections.emptyList(), -1, cause);
    }

    /** Only the last part of the path, so a zip cannot write outside the folder. */
    private static String safeName(String name) {
        String last = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
                .replaceAll("[\\p{Cntrl}:*?\"<>|]", "_");
        return last.isEmpty() || last.equals(".") || last.equals("..") ? "game" : last;
    }

    /** Counts what is read from the original file, so a zip can show progress too. */
    private static final class Counter extends FilterInputStream {
        long read;
        Counter(InputStream in) { super(in); }
        @Override public int read() throws IOException {
            int value = super.read();
            if (value >= 0) read++;
            return value;
        }
        @Override public int read(byte[] buffer, int from, int length) throws IOException {
            int count = super.read(buffer, from, length);
            if (count > 0) read += count;
            return count;
        }
    }
}
