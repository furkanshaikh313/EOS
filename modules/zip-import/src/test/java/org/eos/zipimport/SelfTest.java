package org.eos.zipimport;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Runs without a test library: {@code gradlew :zip-import:selfTest}. */
final class SelfTest {
    private static File folder;
    private static int passed;

    public static void main(String[] arguments) throws Exception {
        folder = Files.createTempDirectory("zip-import").toFile();
        byte[] game = new byte[3_000_000], old = {1, 2, 3};
        new Random(1).nextBytes(game);
        byte[] good = zip("read me.txt", old, "__MACOSX/a/._Game.3ds", old, "a/b/Game.3DS", game);

        File made = importer().fromZip(new ByteArrayInputStream(good), good.length);
        check("finds the game in a folder", made.equals(new File(folder, "Game.3DS")) && same(made, game));
        Files.write(new File(folder, "Game.3DS").toPath(), old);
        importer().fromZip(new ByteArrayInputStream(good), -1);
        check("replaces a file with the same name", same(made, game));

        byte[] damaged = good.clone();
        Arrays.fill(damaged, good.length / 2, good.length / 2 + 64, (byte) 0);
        fails("damaged", damaged, ImportException.Reason.DAMAGED);
        fails("cut short", Arrays.copyOf(good, good.length / 2), ImportException.Reason.DAMAGED);
        fails("not a zip", "hello".getBytes(StandardCharsets.UTF_8), ImportException.Reason.DAMAGED);
        fails("empty file", new byte[0], ImportException.Reason.DAMAGED);
        byte[] locked = zip("Game.3ds", game);
        locked[6] |= 1;
        fails("password", locked, ImportException.Reason.PASSWORD);
        check("names what it found", fails("no game", zip("x/a.cia", old), ImportException.Reason.NO_GAME).names.contains("a.cia"));
        fails("nested", zip("more.7z", old), ImportException.Reason.NESTED_ARCHIVE);

        byte[] escape = zip("../../outside.3ds", old);
        check("stays in the folder", importer().fromZip(new ByteArrayInputStream(escape), -1).equals(new File(folder, "outside.3ds"))
                && !new File(folder.getParentFile().getParentFile(), "outside.3ds").exists());

        boolean[] asked = {false};
        try {
            importer().spare(Long.MAX_VALUE / 4).fromFile(new ByteArrayInputStream(game), "big.3ds", game.length);
            check("refuses without space", false);
        } catch (ImportException error) {
            check("refuses without space", error.reason == ImportException.Reason.NO_SPACE && error.neededBytes > game.length);
        }
        byte[] large = new byte[45_000_000];
        int[] updates = {0, 0};
        importer().spare(Long.MAX_VALUE / 4).makeRoom(Long.MAX_VALUE / 2, () -> asked[0] = true)
                .progress((percent, bytes) -> { updates[0]++; updates[1] = percent; })
                .fromFile(new ByteArrayInputStream(large), "large.3ds", large.length);
        check("asks for room and reports progress", asked[0] && updates[0] == 2 && updates[1] > 80);

        Thread.currentThread().interrupt();
        try {
            importer().fromFile(new ByteArrayInputStream(game), "stopped.3ds", game.length);
            check("cancels", false);
        } catch (InterruptedIOException expected) {
            check("cancels", Thread.interrupted() && !new File(folder, "stopped.3ds").exists());
        }
        check("leaves no partial files", folder.listFiles((parent, name) -> name.endsWith(".part")).length == 0);
        for (File file : folder.listFiles()) file.delete();
        folder.delete();
        System.out.println(passed + " checks passed");
    }

    private static GameImport importer() { return new GameImport(folder, "3ds", "cci").spare(0); }

    private static ImportException fails(String label, byte[] zip, ImportException.Reason reason) throws IOException {
        byte[] before = Files.readAllBytes(new File(folder, "Game.3DS").toPath());
        try {
            importer().fromZip(new ByteArrayInputStream(zip), zip.length);
        } catch (ImportException error) {
            check(label, error.reason == reason && same(new File(folder, "Game.3DS"), before));
            return error;
        }
        throw new AssertionError(label + " was accepted");
    }

    private static byte[] zip(Object... items) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (int i = 0; i < items.length; i += 2) {
                out.putNextEntry(new ZipEntry((String) items[i]));
                out.write((byte[]) items[i + 1]);
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static boolean same(File file, byte[] wanted) throws IOException {
        return Arrays.equals(Files.readAllBytes(file.toPath()), wanted);
    }

    private static void check(String label, boolean ok) {
        if (!ok) throw new AssertionError("FAILED: " + label);
        passed++;
        System.out.println("ok  " + label);
    }
}
