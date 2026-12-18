package org.delta.android;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.eos.threeds.ThreeDs;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LibraryActivity extends Activity {
    static final String PLAY_GAME = "org.delta.android.PLAY";
    private static final int IMPORT = 1, ART = 2, BIOS = 3, SAVE_IN = 4, SAVE_OUT = 5, SKIN = 6, MICROPHONE = 7, BACK_UP = 8, RESTORE = 9, MOD = 10;
    private static final long IMAGE_LIMIT = 12L * 1024 * 1024;
    private static final ExecutorService STORAGE = Executors.newSingleThreadExecutor();
    private static final ExecutorService ARTWORK = Executors.newFixedThreadPool(2);
    /** Prepares games' data packs one at a time, behind everything else, so their screens are ready on first play. */
    private static final ExecutorService PACKS = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            work.run();
        }, "game-data");
        thread.setDaemon(true);
        return thread;
    });
    private static final java.util.Set<String> PREPARED = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private GameStore store;
    private TextView heading, empty, progress;
    private GameAdapter adapter;
    private LinearLayout filters;
    private Button importButton, restoreButton;
    private Console filter;
    private List<GameStore.Game> games = Collections.emptyList();
    private String query = "", selectedId, selectedBios;
    private String requestedGame;
    private boolean busy, backupGames;
    /** A backup or restore outlives this screen, and games must stay closed until it ends. */
    private static boolean transferring;
    private boolean launching;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = GameStore.get(this);
        if (saved != null) {
            selectedId = saved.getString("selected");
            selectedBios = saved.getString("bios");
            backupGames = saved.getBoolean("backup-games");
            if (saved.getString("filter") != null) filter = Console.valueOf(saved.getString("filter"));
            query = saved.getString("query", "");
        }
        build();
        if (transferring) {
            setBusy(true, "Still working… Keep EOS open.");
            awaitTransfer();
        } else if (saved == null) STORAGE.execute(store::removePartial);
        if (saved == null) acceptShortcut(getIntent());
    }

    /** For work that an earlier copy of this screen started. */
    private void awaitTransfer() {
        progress.postDelayed(() -> {
            if (isDestroyed()) return;
            if (transferring) awaitTransfer();
            else {
                setBusy(false);
                refresh();
            }
        }, 500);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        acceptShortcut(intent);
    }

    private void acceptShortcut(Intent intent) {
        if (PLAY_GAME.equals(intent.getAction())) requestedGame = intent.getStringExtra("game");
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("selected", selectedId);
        out.putString("bios", selectedBios);
        out.putBoolean("backup-games", backupGames);
        out.putString("query", query);
        if (filter != null) out.putString("filter", filter.name());
    }

    @Override protected void onResume() {
        super.onResume();
        launching = false;
        refresh();
        if (requestedGame != null) {
            GameStore.Game game = store.find(requestedGame);
            requestedGame = null;
            if (game != null) play(game);
        }
    }

    private void build() {
        LinearLayout content = Ui.column(this);
        content.setBackgroundColor(Ui.BACKGROUND);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.eos_icon);
        logo.setContentDescription(null);
        top.addView(logo, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView brand = Ui.text(this, "EOS", 25, Ui.INK, true);
        LinearLayout.LayoutParams brandLayout = new LinearLayout.LayoutParams(0, -2, 1);
        brandLayout.leftMargin = dp(12);
        top.addView(brand, brandLayout);
        importButton = Ui.button(this, "Import", true);
        importButton.setOnClickListener(v -> openDocument(IMPORT, "*/*", true));
        top.addView(importButton);
        Button settings = Ui.button(this, "Settings", false);
        LinearLayout.LayoutParams settingsLayout = new LinearLayout.LayoutParams(-2, -2);
        settingsLayout.leftMargin = dp(8);
        top.addView(settings, settingsLayout);
        settings.setOnClickListener(v -> settings());
        content.addView(top, spaced(12));

        EditText search = new EditText(this);
        search.setSingleLine();
        search.setTextSize(16);
        search.setTextColor(Ui.INK);
        search.setHintTextColor(Ui.MUTED);
        search.setHint("Search games");
        search.setText(query);
        search.setImeOptions(EditorInfo.IME_ACTION_DONE);
        search.setPadding(dp(16), 0, dp(16), 0);
        search.setBackground(Ui.rounded(this, Ui.PANEL, 14));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString();
                applyFilter();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams searchLayout = new LinearLayout.LayoutParams(-1, dp(50));
        searchLayout.bottomMargin = dp(12);
        content.addView(search, searchLayout);

        HorizontalScrollView strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        filters = new LinearLayout(this);
        strip.addView(filters);
        content.addView(strip, spaced(18));
        renderFilters();

        heading = Ui.text(this, "Library", 28, Ui.INK, true);
        content.addView(heading, spaced(8));
        progress = Ui.text(this, "Importing…", 14, Ui.MUTED, false);
        progress.setVisibility(View.GONE);
        content.addView(progress, spaced(8));
        FrameLayout gallery = new FrameLayout(this);
        GridView grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(146));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing(dp(12));
        grid.setHorizontalSpacing(dp(12));
        grid.setSelector(android.R.color.transparent);
        adapter = new GameAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> play(adapter.getItem(position)));
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            gameOptions(adapter.getItem(position));
            return true;
        });
        gallery.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        empty = Ui.text(this, "", 16, Ui.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(20), dp(20), dp(20), dp(20));
        LinearLayout nothing = Ui.column(this);
        nothing.setGravity(Gravity.CENTER);
        nothing.addView(empty);
        restoreButton = Ui.button(this, "Restore a backup", false);
        restoreButton.setOnClickListener(v -> openDocument(RESTORE, "*/*", false));
        LinearLayout.LayoutParams restoreLayout = new LinearLayout.LayoutParams(-2, -2);
        restoreLayout.gravity = Gravity.CENTER_HORIZONTAL;
        nothing.addView(restoreButton, restoreLayout);
        gallery.addView(nothing, new FrameLayout.LayoutParams(-1, -1));
        grid.setEmptyView(nothing);
        content.addView(gallery, new LinearLayout.LayoutParams(-1, 0, 1));
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        Ui.attach(this, content, 18, 10);
    }

    private void renderFilters() {
        filters.removeAllViews();
        addFilter("All games", null);
        for (Console console : Console.values()) addFilter(console.label, console);
    }

    private void addFilter(String label, Console console) {
        Button button = Ui.button(this, label, filter == console);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-2, -2);
        layout.rightMargin = dp(8);
        filters.addView(button, layout);
        button.setOnClickListener(v -> {
            filter = console;
            renderFilters();
            applyFilter();
        });
    }

    private void refresh() {
        games = store.games();
        applyFilter();
        updateShortcuts();
        preparePacks();
    }

    /** Works out each new game's data from its files now, rather than when it is first played. */
    private void preparePacks() {
        for (GameStore.Game game : games) {
            if (!PREPARED.add(game.id())) continue;
            File rom = store.rom(game), pack = store.pack(game), threeDs = store.threeDsDirectory();
            PACKS.execute(() -> {
                try {
                    GamePacks.prepare(game.console(), rom, pack, threeDs);
                } catch (RuntimeException | OutOfMemoryError error) {
                    Logs.w("Could not prepare a game's data", error);
                }
            });
        }
    }

    private void updateShortcuts() {
        ShortcutManager manager = getSystemService(ShortcutManager.class);
        if (manager == null) return;
        int limit = Math.min(4, manager.getMaxShortcutCountPerActivity());
        List<ShortcutInfo> shortcuts = new ArrayList<>();
        for (GameStore.Game game : games) {
            if (game.played() == 0 || shortcuts.size() == limit) break;
            Intent launch = new Intent(this, LibraryActivity.class).setAction(PLAY_GAME)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra("game", game.id());
            shortcuts.add(new ShortcutInfo.Builder(this, game.id()).setShortLabel(game.title()).setIntent(launch)
                    .setRank(shortcuts.size()).setIcon(Icon.createWithResource(this, R.drawable.eos_launcher)).build());
        }
        List<ShortcutInfo> previous = manager.getDynamicShortcuts();
        if (previous.size() == shortcuts.size()) {
            boolean same = true;
            for (ShortcutInfo shortcut : shortcuts) {
                boolean found = false;
                for (ShortcutInfo old : previous) {
                    if (old.getId().equals(shortcut.getId()) && old.getRank() == shortcut.getRank()
                            && old.getShortLabel().toString().contentEquals(shortcut.getShortLabel())) {
                        found = true;
                        break;
                    }
                }
                same &= found;
            }
            if (same) return;
        }
        manager.setDynamicShortcuts(shortcuts);
    }
    private void applyFilter() {
        if (adapter == null) return;
        adapter.visible.clear();
        String term = query.trim().toLowerCase(Locale.ROOT);
        for (GameStore.Game game : games) {
            if (filter != null && game.console() != filter) continue;
            if (game.title().toLowerCase(Locale.ROOT).contains(term)) adapter.visible.add(game);
        }
        heading.setText(filter == null ? "Library" : filter.title);
        restoreButton.setVisibility(games.isEmpty() ? View.VISIBLE : View.GONE);
        empty.setText(games.isEmpty() ? "Import a game ROM or ZIP to start playing.\n\nComing from another install? Bring your games and saves with you."
                : "No games match this view.");
        adapter.notifyDataSetChanged();
    }

    private void play(GameStore.Game game) {
        if (busy || transferring || launching) return;
        boolean threeDs = game.console() == Console.N3DS;
        if (threeDs && !ThreeDs.supported()) {
            toast("3DS games need a phone with a 64-bit ARM processor.");
            return;
        }
        launching = true;
        var prefs = getSharedPreferences("settings", MODE_PRIVATE);
        Intent intent = new Intent(this, threeDs ? ThreeDsActivity.class : PlayerActivity.class).putExtra("game", game.id())
                .putExtra("mute", prefs.getBoolean("mute", false))
                .putExtra("smooth", prefs.getBoolean("smooth", false))
                .putExtra("haptics", prefs.getBoolean("haptics", true))
                .putExtra("motion", prefs.getBoolean("motion", false))
                .putExtra("mic", prefs.getBoolean("mic", false));
        if (threeDs) startAfterLast(intent, SystemClock.uptimeMillis() + 10_000);
        else startActivity(intent);
    }

    /** A 3DS game needs a new process, so wait for the last one to finish saving and end. */
    private void startAfterLast(Intent intent, long deadline) {
        if (isDestroyed()) return;
        var manager = getSystemService(android.app.ActivityManager.class);
        var running = manager == null ? null : manager.getRunningAppProcesses();
        if (running != null) for (var process : running) {
            if (!process.processName.equals(getPackageName() + ":threeds")) continue;
            boolean late = SystemClock.uptimeMillis() > deadline;
            if (late) android.os.Process.killProcess(process.pid);
            progress.postDelayed(() -> startAfterLast(intent, late ? Long.MAX_VALUE : deadline), 100);
            return;
        }
        startActivity(intent);
    }

    private void gameOptions(GameStore.Game game) {
        if (busy) return;
        // A 3DS save is a folder that the core keeps for itself, so there is no single file to move. A 3DS game can
        // have a mod instead: a fan-made game's changed files.
        boolean saves = game.console() != Console.N3DS;
        boolean modded = !saves && store.hasMod(game);
        String[] items = saves ? new String[]{"Play", "Rename", "Change cover", "Import in-game save",
                "Export in-game save", "Remove from library"}
                : modded ? new String[]{"Play", "Rename", "Change cover", "Replace mod", "Remove mod", "Remove from library"}
                : new String[]{"Play", "Rename", "Change cover", "Add a mod", "Remove from library"};
        new AlertDialog.Builder(this).setTitle(game.title())
                .setItems(items, (dialog, which) -> {
                    selectedId = game.id();
                    if (!saves && which >= 3) {
                        switch (items[which]) {
                            case "Add a mod", "Replace mod" -> new AlertDialog.Builder(this).setTitle(items[which])
                                    .setMessage("Choose the mod's ZIP: a fan-made version of this game, with a romfs or exefs folder"
                                            + " inside. It replaces any mod this game has. Your saves are kept.")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Choose ZIP", (d, w) -> openDocument(MOD, "*/*", false)).show();
                            case "Remove mod" -> new AlertDialog.Builder(this).setTitle("Remove mod?")
                                    .setMessage("The game goes back to how the cartridge has it. Your saves are kept.")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Remove", (d, w) -> removeMod(game)).show();
                            default -> which = 5;
                        }
                        if (which != 5) return;
                    }
                    switch (which) {
                        case 0 -> play(game);
                        case 1 -> rename(game);
                        case 2 -> openDocument(ART, "image/*", false);
                        case 3 -> {
                            if (store.battery(game).isFile()) {
                                new AlertDialog.Builder(this).setTitle("Replace in-game save?")
                                        .setMessage("Importing a save replaces the local save for this game.")
                                        .setNegativeButton("Cancel", null)
                                        .setPositiveButton("Choose save", (d, w) -> openDocument(SAVE_IN, "*/*", false)).show();
                            } else openDocument(SAVE_IN, "*/*", false);
                        }
                        case 4 -> {
                            if (store.battery(game).isFile()) {
                                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(Ui.FILE_TYPE)
                                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, game.title() + ".sav");
                                startActivityForResult(intent, SAVE_OUT);
                            } else toast("No in-game save is available.");
                        }
                        case 5 -> new AlertDialog.Builder(this).setTitle("Remove game?")
                                .setMessage("Your in-game saves and save states will be kept on this device.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Remove", (d, w) -> {
                                    store.remove(game);
                                    refresh();
                                }).show();
                    }
                }).show();
    }

    private void removeMod(GameStore.Game game) {
        setBusy(true);
        STORAGE.execute(() -> {
            String outcome = "Mod removed";
            try {
                store.removeMod(game);
            } catch (Exception error) {
                outcome = error.getMessage();
            }
            String message = outcome;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                setBusy(false);
                PREPARED.remove(game.id());
                refresh();
                toast(message);
            });
        });
    }

    private void rename(GameStore.Game game) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(game.title());
        input.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this).setTitle("Rename game").setView(input)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (dialog, which) -> {
                    String title = input.getText().toString().trim();
                    if (!title.isEmpty()) store.rename(game, title);
                    refresh();
                }).show();
    }

    private void settings() {
        if (busy) return;
        var prefs = getSharedPreferences("settings", MODE_PRIVATE);
        String[] names = {"Mute audio", "Smooth video", "Touch feedback", "GBA motion controls", "Use device microphone for DS"};
        boolean[] enabled = {prefs.getBoolean("mute", false), prefs.getBoolean("smooth", false),
                prefs.getBoolean("haptics", true), prefs.getBoolean("motion", false),
                prefs.getBoolean("mic", false) && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED};
        String[] keys = {"mute", "smooth", "haptics", "motion", "mic"};
        new AlertDialog.Builder(this).setTitle("Settings")
                .setMultiChoiceItems(names, enabled, (dialog, which, checked) -> {
                    if ("mic".equals(keys[which]) && checked
                            && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        dialog.dismiss();
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE);
                    } else prefs.edit().putBoolean(keys[which], checked).apply();
                })
                .setNeutralButton("Files & backup", (dialog, which) -> files())
                .setNegativeButton("Share logs", (dialog, which) -> Logs.share(this))
                .setPositiveButton("Done", null).show();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == MICROPHONE && results.length > 0) {
            getSharedPreferences("settings", MODE_PRIVATE).edit()
                    .putBoolean("mic", results[0] == PackageManager.PERMISSION_GRANTED).apply();
        }
    }

    private void files() {
        new AlertDialog.Builder(this).setTitle("Files & backup")
                .setItems(new String[]{"Install BIOS", "Import controller skin", "Remove controller skin",
                                "Back up games and saves", "Restore a backup"},
                        (d, which) -> {
                            if (which == 0) chooseBios();
                            if (which == 1) openDocument(SKIN, "*/*", false);
                            if (which == 2) removeSkin();
                            if (which == 3) chooseBackup();
                            if (which == 4) openDocument(RESTORE, "*/*", false);
                        }).setNegativeButton("Back", (d, w) -> settings()).show();
    }

    private void chooseBackup() {
        Backup backup = new Backup(this);
        new AlertDialog.Builder(this).setTitle("Back up")
                .setItems(new String[]{
                        "Everything, including games (" + Formatter.formatShortFileSize(this, backup.size(true)) + ")",
                        "Saves and settings only (" + Formatter.formatShortFileSize(this, backup.size(false)) + ")"}, (d, which) -> {
                    backupGames = which == 0;
                    String date = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip")
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .putExtra(Intent.EXTRA_TITLE, "EOS backup " + date + ".zip"), BACK_UP);
                }).setNegativeButton("Cancel", null).show();
    }

    private void backUp(Uri uri) {
        boolean withGames = backupGames;
        transfer(true, "Backing up… Keep EOS open.");
        STORAGE.execute(() -> {
            String outcome = "Backup saved. Keep it somewhere other than this phone if you plan to reset or change it.";
            try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new java.io.IOException("Could not open destination");
                new Backup(this).write(output, withGames);
            } catch (Exception error) {
                Logs.w("Backup failed", error);
                outcome = "The backup could not be saved. " + error.getMessage();
                try {
                    DocumentsContract.deleteDocument(getContentResolver(), uri);
                } catch (Exception kept) {
                    Logs.w("Could not remove the unfinished backup", kept);
                }
            }
            finishTransfer("Back up", outcome);
        });
    }

    private void restore(Uri uri) {
        transfer(true, "Checking the backup… Keep EOS open.");
        STORAGE.execute(() -> {
            Backup backup = new Backup(this);
            try (InputStream input = store.open(uri)) {
                Backup.Pending pending = backup.open(input);
                runOnUiThread(() -> {
                    if (isDestroyed()) {
                        STORAGE.execute(backup::discard);
                        finishTransfer("Restore", "Restoring stopped. Nothing was changed.");
                    } else if (pending.conflicts() == 0) apply(backup, pending, true);
                    else new AlertDialog.Builder(this).setTitle("Which progress should continue?")
                            .setMessage((pending.conflicts() == 1 ? "One game has" : pending.conflicts() + " games have")
                                    + " different progress here and in the backup.\n\nThe other automatic save will be kept under Load state.")
                            .setPositiveButton("Use backup", (d, w) -> apply(backup, pending, true))
                            .setNegativeButton("Keep current", (d, w) -> apply(backup, pending, false))
                            .setNeutralButton("Cancel", (d, w) -> d.cancel())
                            .setOnCancelListener(d -> {
                                STORAGE.execute(backup::discard);
                                finishTransfer("Restore", null);
                            }).show();
                });
            } catch (Exception error) {
                Logs.w("Could not open backup", error);
                finishTransfer("Restore", error.getMessage());
            }
        });
    }

    private void apply(Backup backup, Backup.Pending pending, boolean preferBackup) {
        STORAGE.execute(() -> {
            String title = "Restore finished", outcome;
            try {
                Backup.Result result = backup.apply(pending, preferBackup);
                outcome = "Games added: " + result.games() + "\nSave files added: " + result.saves();
                if (!result.missing().isEmpty()) {
                    outcome += "\n\nThese saves are waiting for their games. Import the same game files to use them:\n"
                            + String.join("\n", result.missing());
                }
            } catch (Exception error) {
                Logs.e("Restore failed", error);
                title = "Restore stopped";
                outcome = "Not everything could be restored. You can safely try again. " + error.getMessage();
            }
            finishTransfer(title, outcome);
        });
    }

    private void transfer(boolean active, String message) {
        transferring = active;
        setBusy(active, message);
        // Turning or sleeping would interrupt a long copy.
        setRequestedOrientation(active ? ActivityInfo.SCREEN_ORIENTATION_LOCKED : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        if (active) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void finishTransfer(String title, String message) {
        runOnUiThread(() -> {
            transferring = false;
            if (isDestroyed()) {
                if (message != null) Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
                return;
            }
            transfer(false, "");
            refresh();
            if (message != null) new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                    .setPositiveButton("OK", null).show();
        });
    }

    private void removeSkin() {
        List<Runnable> removals = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (Console console : Console.values()) {
            SkinStore skins = new SkinStore(this, console);
            for (SkinStore.Option skin : skins.imported()) {
                labels.add(console.label + " · " + skin.name());
                removals.add(() -> toast(skins.remove(skin.id()) ? "Skin removed" : "Could not remove this skin."));
            }
        }
        if (labels.isEmpty()) {
            toast("No custom controller skins are installed.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Remove controller skin")
                .setItems(labels.toArray(new String[0]), (d, index) ->
                        new AlertDialog.Builder(this).setTitle("Remove " + labels.get(index) + "?")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Remove", (confirm, w) -> removals.get(index).run()).show())
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseBios() {
        String[] files = {"bios7.bin", "bios9.bin", "firmware.bin", "gba_bios.bin", "disksys.rom"};
        String[] labels = {"Nintendo DS ARM7 BIOS", "Nintendo DS ARM9 BIOS", "Nintendo DS firmware",
                "Game Boy Advance BIOS", "Famicom Disk System BIOS"};
        new AlertDialog.Builder(this).setTitle("BIOS and firmware")
                .setItems(labels, (dialog, which) -> {
                    selectedBios = files[which];
                    openDocument(BIOS, "*/*", false);
                }).setNegativeButton("Cancel", null).show();
    }

    private void openDocument(int request, String type, boolean multiple) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType(type)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple);
        startActivityForResult(intent, request);
    }

    @Override protected void onActivityResult(int request, int result, Intent intent) {
        super.onActivityResult(request, result, intent);
        if (result != RESULT_OK || intent == null) return;
        if (request == IMPORT) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = intent.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri item = clip.getItemAt(i).getUri();
                    if (item != null) uris.add(item);
                }
            } else if (intent.getData() != null) {
                uris.add(intent.getData());
            }
            if (uris.isEmpty()) return;
            transfer(true, "Importing…");
            STORAGE.execute(() -> {
                GameStore.ImportResult report = store.importDocuments(uris, bytes -> runOnUiThread(() ->
                        progress.setText("Importing… " + Formatter.formatShortFileSize(this, bytes) + ". Keep EOS open.")));
                runOnUiThread(() -> {
                    transferring = false;
                    String summary = report.added() + " added · " + report.duplicates() + " already in library";
                    if (isDestroyed()) {
                        Toast.makeText(getApplicationContext(), report.errors().isEmpty() ? summary
                                : summary + "\n" + String.join("\n", report.errors()), Toast.LENGTH_LONG).show();
                        return;
                    }
                    transfer(false, "");
                    refresh();
                    if (report.errors().isEmpty()) toast(summary);
                    else new AlertDialog.Builder(this).setTitle(summary)
                            .setMessage(String.join("\n", report.errors()))
                            .setPositiveButton("OK", null).show();
                });
            });
            return;
        }
        Uri uri = intent.getData();
        if (request == BACK_UP || request == RESTORE) {
            if (uri == null || busy) return;
            if (request == BACK_UP) backUp(uri);
            else restore(uri);
            return;
        }
        GameStore.Game game = store.find(selectedId);
        String bios = selectedBios;
        if (uri == null || (request == BIOS ? bios == null : request != SKIN && game == null)) return;
        setBusy(true);
        STORAGE.execute(() -> {
            String outcome, note = null;
            try {
                switch (request) {
                    case SAVE_OUT -> {
                        try (InputStream input = Files.newInputStream(store.battery(game).toPath());
                             OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                            if (output == null) throw new java.io.IOException("Could not open destination");
                            GameStore.transfer(input, output, GameStore.MAX_STATE);
                        }
                    }
                    case ART -> installArtwork(game, uri);
                    case MOD -> note = store.installMod(game, uri);
                    case SKIN -> {
                        String name = installSkin(uri);
                        runOnUiThread(() -> {
                            if (isDestroyed()) return;
                            setBusy(false);
                            toast(name + " installed");
                        });
                        return;
                    }
                    case SAVE_IN, BIOS -> {
                        File file = request == BIOS ? new File(store.systemDirectory(), bios) : store.battery(game);
                        try (InputStream input = store.open(uri)) {
                            GameStore.writeAtomically(file, input, request == BIOS ? 8 * 1024 * 1024L : GameStore.MAX_STATE);
                        }
                        if (request == SAVE_IN) new android.util.AtomicFile(store.state(game, "auto")).delete();
                    }
                    default -> throw new IllegalArgumentException("Unknown file action");
                }
                outcome = note != null ? note : request == SAVE_OUT ? "Save exported" : "File imported";
            } catch (Exception error) {
                outcome = error.getMessage();
            }
            String message = outcome;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                setBusy(false);
                if (request == MOD) PREPARED.remove(game.id());
                refresh();
                toast(message);
            });
        });
    }

    private String installSkin(Uri uri) throws Exception {
        File temporary = File.createTempFile("skin-", ".part", getCacheDir());
        try {
            try (InputStream input = store.open(uri); OutputStream output = Files.newOutputStream(temporary.toPath())) {
                GameStore.transfer(input, output, ControllerSkin.MAX_SKIN);
            }
            var skin = ControllerSkin.describe(temporary);
            boolean usable = false;
            for (boolean wide : new boolean[]{false, true}) {
                for (boolean tablet : new boolean[]{false, true}) {
                    ControllerSkin.Layout layout = ControllerSkin.read(this, temporary, wide, tablet);
                    if (layout != null) {
                        layout.artwork().recycle();
                        usable = true;
                        break;
                    }
                }
                if (usable) break;
            }
            if (!usable) throw new java.io.IOException("The skin needs compatible artwork and controls.");
            new SkinStore(this, skin.console()).install(temporary);
            return skin.name();
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private void installArtwork(GameStore.Game game, Uri uri) throws java.io.IOException {
        File temporary = File.createTempFile("cover-", ".part", getCacheDir());
        try {
            try (InputStream input = store.open(uri); OutputStream output = Files.newOutputStream(temporary.toPath())) {
                GameStore.transfer(input, output, IMAGE_LIMIT);
            }
            if (!isImage(temporary)) throw new java.io.IOException("Unsupported cover image");
            try (InputStream input = Files.newInputStream(temporary.toPath())) {
                GameStore.writeAtomically(store.cover(game), input, IMAGE_LIMIT);
            }
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private void setBusy(boolean active) { setBusy(active, "Importing…"); }

    private void setBusy(boolean active, String message) {
        busy = active;
        progress.setText(message);
        restoreButton.setEnabled(!active);
        importButton.setEnabled(!active);
        progress.setVisibility(active ? View.VISIBLE : View.GONE);
    }

    private static boolean isImage(File source) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(source.getPath(), bounds);
        return bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth <= 8192 && bounds.outHeight <= 8192;
    }

    private Bitmap artwork(GameStore.Game game) {
        File own = store.cover(game);
        File image = own.isFile() ? own : new File(getCacheDir(), "cover-" + game.id());
        try {
            if (!image.isFile() && game.cover() != null) {
                Uri address = Uri.parse(game.cover());
                if ("img.gamefaqs.net".equals(address.getHost()) || "gamefaqs1.cbsistatic.com".equals(address.getHost())) {
                    address = address.buildUpon().scheme("https").authority("gamefaqs.gamespot.com")
                            .encodedPath("/a" + address.getEncodedPath()).build();
                }
                if (!"https".equals(address.getScheme())) return null;
                HttpURLConnection connection = (HttpURLConnection) new URL(address.toString()).openConnection();
                try {
                    connection.setConnectTimeout(3500);
                    connection.setReadTimeout(4500);
                    connection.setInstanceFollowRedirects(false);
                    try (InputStream input = connection.getInputStream()) {
                        GameStore.writeAtomically(image, input, IMAGE_LIMIT);
                    }
                } finally {
                    connection.disconnect();
                }
                if (!isImage(image)) {
                    Files.deleteIfExists(image.toPath());
                    return null;
                }
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(image.getPath(), options);
            if (options.outWidth < 1 || options.outHeight < 1) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 700) {
                options.inSampleSize *= 2;
            }
            return BitmapFactory.decodeFile(image.getPath(), options);
        } catch (Exception unavailable) {
            return null;
        }
    }

    private final class GameAdapter extends BaseAdapter {
        private final List<GameStore.Game> visible = new ArrayList<>();

        @Override public int getCount() { return visible.size(); }
        @Override public GameStore.Game getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            GameTile tile = recycled instanceof GameTile previous ? previous : new GameTile();
            tile.bind(getItem(position));
            return tile;
        }
    }

    private final class GameTile extends LinearLayout {
        private final ImageView image;
        private final TextView initials, title, console;
        private Object imageRequest;

        GameTile() {
            super(LibraryActivity.this);
            setOrientation(VERTICAL);
            setPadding(dp(10), dp(10), dp(10), dp(12));
            setBackground(Ui.clickable(LibraryActivity.this, Ui.PANEL, 16));
            FrameLayout art = new FrameLayout(LibraryActivity.this);
            art.setBackground(Ui.rounded(LibraryActivity.this, 0xff302b42, 12));
            art.setClipToOutline(true);
            initials = Ui.text(LibraryActivity.this, "", 34, Ui.INK, true);
            initials.setGravity(Gravity.CENTER);
            initials.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            art.addView(initials, new FrameLayout.LayoutParams(-1, -1));
            image = new ImageView(LibraryActivity.this);
            image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            art.addView(image, new FrameLayout.LayoutParams(-1, -1));
            addView(art, new LayoutParams(-1, dp(115)));
            title = Ui.text(LibraryActivity.this, "", 16, Ui.INK, true);
            title.setSingleLine();
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LayoutParams textLayout = new LayoutParams(-1, -2);
            textLayout.topMargin = dp(10);
            addView(title, textLayout);
            console = Ui.text(LibraryActivity.this, "", 13, Ui.MUTED, false);
            addView(console);
        }

        void bind(GameStore.Game game) {
            title.setText(game.title());
            console.setText(game.console().label);
            console.setTextColor(game.console().accent);
            initials.setText(game.console() == Console.N3DS ? "3DS" : game.console().name());
            initials.setTextColor(game.console().accent);
            initials.setVisibility(View.VISIBLE);
            image.setImageDrawable(null);
            Object request = new Object();
            imageRequest = request;
            if (game.cover() == null && !store.cover(game).isFile()) return;
            ARTWORK.execute(() -> {
                Bitmap bitmap = artwork(game);
                if (bitmap != null) runOnUiThread(() -> {
                    if (imageRequest != request || isDestroyed()) return;
                    initials.setVisibility(View.INVISIBLE);
                    image.setImageBitmap(bitmap);
                });
            });
        }
    }

    private LinearLayout.LayoutParams spaced(int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(bottom);
        return params;
    }

    private int dp(float size) { return Ui.dp(this, size); }
    private void toast(String message) { Toast.makeText(this, message == null ? "File operation failed" : message, Toast.LENGTH_LONG).show(); }
}
