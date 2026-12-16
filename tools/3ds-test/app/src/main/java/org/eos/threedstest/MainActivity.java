package org.eos.threedstest;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.eos.threeds.ThreeDs;
import org.eos.zipimport.GameImport;
import org.eos.zipimport.ImportException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/** Picks one 3DS game and opens it. The phone keeps a single copy, replaced by the next game. */
public final class MainActivity extends Activity {
    private static final String CIA = "A .cia game has to be installed first. Use a .3ds or .cci copy.";

    private TextView status;
    private Button choose, play, share;
    private CheckBox compatible;
    private boolean copying;

    static File log(Activity activity) { return new File(activity.getFilesDir(), "log.txt"); }
    static File running(Activity activity) { return new File(activity.getFilesDir(), "running"); }

    private File folder() {
        File folder = new File(getFilesDir(), "game");
        folder.mkdirs();
        return folder;
    }

    private File game() {
        File[] files = folder().listFiles((parent, name) -> !name.endsWith(".part"));
        return files == null || files.length == 0 ? null : files[0];
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        column.setPadding(pad, pad * 2, pad, pad * 2);
        text(column, "EOS 3DS Test", 28);
        text(column, "Checks how fast 3DS games run on this phone. It is separate from EOS and does not touch your games or saves.", 15);
        choose = button(column, "Choose a 3DS game", () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(intent, 1);
        });
        play = button(column, "", () -> {
            File game = game();
            status.setText("");
            if (game != null) startActivity(new Intent(this, PlayActivity.class).putExtra("game", game.getPath())
                    .putExtra("compatible", compatible.isChecked()));
        });
        compatible = new CheckBox(this);
        compatible.setText("Compatibility graphics (slower). Try this if the picture is black.");
        compatible.setChecked(getPreferences(MODE_PRIVATE).getBoolean("compatible", false));
        compatible.setOnCheckedChangeListener((box, on) -> getPreferences(MODE_PRIVATE).edit().putBoolean("compatible", on).apply());
        column.addView(compatible, new LinearLayout.LayoutParams(-1, -2));
        status = text(column, "", 15);
        share = button(column, "Share log", this::shareLog);
        text(column, "Use a decrypted copy of a game you own (.3ds, .cci, .cxi or .3dsx), or a .zip with one inside.\n\n"
                + "Emulation by Azahar 2127.1.1 (GPLv3), azahar-emu.org", 12);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(column);
        setContentView(scroll);
        File[] partial = folder().listFiles((parent, name) -> name.endsWith(".part"));
        if (partial != null) for (File file : partial) file.delete();
    }

    @Override protected void onResume() {
        super.onResume();
        if (copying) return;
        if (running(this).exists()) {
            running(this).delete();
            status.setText("The last game did not close normally. If it crashed, tap Share log.");
        }
        refresh();
    }

    private void refresh() {
        File game = game();
        play.setVisibility(game == null ? Button.GONE : Button.VISIBLE);
        if (game != null) play.setText("Play " + game.getName());
        choose.setEnabled(!copying);
        play.setEnabled(!copying);
        share.setVisibility(log(this).exists() ? Button.VISIBLE : Button.GONE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 1 || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        String name = "game.3ds";
        long size = -1;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME), bytes = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (column >= 0 && cursor.getString(column) != null) name = cursor.getString(column);
                if (bytes >= 0 && !cursor.isNull(bytes)) size = cursor.getLong(bytes);
            }
        } catch (RuntimeException ignored) { /* Some file apps give no details. */ }
        String lower = name.toLowerCase(Locale.ROOT);
        boolean zip = lower.endsWith(".zip");
        if (lower.endsWith(".cia")) status.setText(CIA);
        else if (lower.matches(".*\\.(7z|rar)")) {
            status.setText("Only .zip files can be opened directly. Extract this one first, then choose the game inside.");
        } else if (!zip && !new GameImport(folder(), ThreeDs.extensions()).accepts(name)) {
            status.setText("That is not a 3DS game file.");
        } else copy(uri, name, size, zip);
    }

    private void copy(Uri uri, String name, long size, boolean zip) {
        copying = true;
        status.setText("Copying…");
        refresh();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String outcome;
            File old = game();
            GameImport importer = new GameImport(folder(), ThreeDs.extensions())
                    // The previous game goes early only when the phone cannot hold both.
                    .makeRoom(old == null ? 0 : old.length(), () -> old != null && old.delete())
                    .progress((percent, bytes) -> runOnUiThread(() -> status.setText(
                            percent < 0 ? "Copying… " + bytes / 1_000_000 + " MB" : "Copying… " + percent + "%")));
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("The file could not be opened.");
                File game = zip ? importer.fromZip(in, size) : importer.fromFile(in, name, size);
                if (old != null && !old.equals(game)) old.delete();
                outcome = ThreeDs.encrypted(game)
                        ? "Ready, but this copy looks encrypted, so it may not open. A decrypted copy is needed." : "Ready. Tap Play.";
            } catch (ImportException error) {
                outcome = explain(error);
            } catch (IOException | RuntimeException error) {
                outcome = "The game could not be copied: " + error.getMessage();
            }
            String message = outcome;
            runOnUiThread(() -> {
                copying = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                status.setText(message);
                refresh();
            });
        }).start();
    }

    private static String explain(ImportException error) {
        switch (error.reason) {
            case PASSWORD: return "This .zip has a password. Extract it first, then choose the game inside.";
            case DAMAGED: return "This .zip could not be read. It may be damaged. Try extracting it first.";
            case NESTED_ARCHIVE: return "This .zip holds another archive. Extract it first.";
            case NO_SPACE: return error.neededBytes < 0 ? "There is not enough space on this phone."
                    : String.format(Locale.US, "Not enough space. This game needs %.1f GB free.", error.neededBytes / 1e9);
            default:
                for (String name : error.names) if (name.toLowerCase(Locale.ROOT).endsWith(".cia")) return CIA;
                return "There is no 3DS game inside this .zip.";
        }
    }

    private void shareLog() {
        try {
            String text = new String(Files.readAllBytes(log(this).toPath()), StandardCharsets.UTF_8);
            if (text.length() > 60000) text = text.substring(0, 20000) + "\n…\n" + text.substring(text.length() - 40000);
            text = "EOS 3DS Test 0.3, " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + "\n" + text;
            startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text), "Share log"));
        } catch (IOException | RuntimeException error) {
            status.setText("The log could not be shared.");
        }
    }

    private TextView text(LinearLayout parent, String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setGravity(Gravity.CENTER);
        int gap = Math.round(8 * getResources().getDisplayMetrics().density);
        view.setPadding(0, gap, 0, gap);
        parent.addView(view);
        return view;
    }

    private Button button(LinearLayout parent, String value, Runnable action) {
        Button view = new Button(this);
        view.setText(value);
        view.setAllCaps(false);
        view.setOnClickListener(clicked -> action.run());
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2));
        return view;
    }
}
