package org.delta.android;

import android.content.Context;
import android.util.AtomicFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Installed skins and each console's chosen one. The choice lives in a file rather than in preferences,
 * because the library and the player run in separate processes.
 */
final class SkinStore {
    record Option(String id, String name) {}

    private static final String FILE = "file:", EXTENSION = ".deltaskin";
    private final Context context;
    private final Console console;

    SkinStore(Context context, Console console) {
        this.context = context;
        this.console = console;
    }

    private File directory() { return new File(context.getFilesDir(), "skins/" + console.name()); }
    /** Earlier versions kept one skin per console here. */
    private File legacy() { return new File(context.getFilesDir(), "skin-" + console.name() + EXTENSION); }

    List<Option> imported() {
        List<File> files = new ArrayList<>();
        if (legacy().isFile()) files.add(legacy());
        File[] found = directory().listFiles((dir, name) -> name.endsWith(EXTENSION));
        if (found != null) {
            Arrays.sort(found);
            files.addAll(Arrays.asList(found));
        }
        List<Option> result = new ArrayList<>();
        for (File file : files) {
            String name = "Imported skin";
            try {
                name = ControllerSkin.describe(file).name();
            } catch (Exception unreadable) {
                Logs.w("Could not read skin name", unreadable);
            }
            result.add(new Option(FILE + file.getName(), name));
        }
        return result;
    }

    List<Option> all() {
        List<Option> result = new ArrayList<>();
        for (BuiltInSkin skin : BuiltInSkin.values()) result.add(new Option(skin.id(), skin.title));
        result.addAll(imported());
        return result;
    }

    /** The skin file for an id, or null when the id is built in or no longer installed. */
    File file(String id) {
        if (id == null || !id.startsWith(FILE)) return null;
        String name = id.substring(FILE.length());
        if (!name.matches("[A-Za-z0-9-]+\\.deltaskin")) return null;
        File file = name.equals(legacy().getName()) ? legacy() : new File(directory(), name);
        return file.isFile() ? file : null;
    }

    boolean exists(String id) { return BuiltInSkin.find(id) != null || file(id) != null; }

    String choice() {
        File saved = new File(directory(), "choice.txt");
        if (saved.isFile()) {
            try {
                String id = new String(new AtomicFile(saved).readFully(), StandardCharsets.UTF_8);
                if (exists(id)) return id;
            } catch (IOException error) {
                Logs.w("Could not read skin choice", error);
            }
        } else if (legacy().isFile()) return FILE + legacy().getName();
        return (console == Console.NES ? BuiltInSkin.RETRO : BuiltInSkin.CLASSIC).id();
    }

    void choose(String id) throws IOException {
        Files.createDirectories(directory().toPath());
        GameStore.writeAtomically(new File(directory(), "choice.txt"),
                new ByteArrayInputStream(id.getBytes(StandardCharsets.UTF_8)), 256);
    }

    /** Adds a validated skin and makes it this console's choice. */
    void install(File source) throws IOException {
        Files.createDirectories(directory().toPath());
        for (Option option : imported()) {
            File existing = file(option.id());
            if (existing != null && existing.length() == source.length()
                    && Arrays.equals(Files.readAllBytes(existing.toPath()), Files.readAllBytes(source.toPath()))) {
                choose(option.id());
                return;
            }
        }
        File target = new File(directory(), System.currentTimeMillis() + EXTENSION);
        try (InputStream input = Files.newInputStream(source.toPath())) {
            GameStore.writeAtomically(target, input, ControllerSkin.MAX_SKIN);
        }
        choose(FILE + target.getName());
    }

    boolean remove(String id) {
        File file = file(id);
        return file == null || file.delete();
    }
}
