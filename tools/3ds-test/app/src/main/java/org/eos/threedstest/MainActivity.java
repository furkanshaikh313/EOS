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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/** Picks one 3DS game and opens it. The phone keeps a single copy, replaced by the next game. */
public final class MainActivity extends Activity {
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
        text(column, "Use a decrypted copy of a game you own (.3ds, .cci, .cxi or .3dsx).\n\n"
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
        name = name.replaceAll("[/\\\\\\p{Cntrl}]", "_");
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".cia")) {
            status.setText("This is a .cia file, which has to be installed first. Use a .3ds or .cci copy.");
            return;
        }
        if (!lower.matches(".*\\.(3ds|3dsx|app|axf|cci|cxi|elf|zcci|zcxi|z3dsx)")) {
            status.setText("That is not a 3DS game file. If it is a .zip or .7z, extract it first.");
            return;
        }
        copy(uri, name, size);
    }

    private void copy(Uri uri, String name, long size) {
        File old = game(), part = new File(folder(), "new.part"), target = new File(folder(), name);
        long room = folder().getUsableSpace() - 300_000_000L;
        boolean swap = size > room; // Remove the previous copy first only when both cannot fit.
        if (swap && size > room + (old == null ? 0 : old.length())) {
            status.setText(String.format(Locale.US, "Not enough space. This game needs %.1f GB free.", size / 1e9 + .3));
            return;
        }
        copying = true;
        refresh();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String outcome;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("The file could not be opened.");
                if (swap && old != null) Files.delete(old.toPath());
                try (FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buffer = new byte[1 << 20];
                    long done = 0, told = 0;
                    for (int count; (count = in.read(buffer)) > 0; ) {
                        out.write(buffer, 0, count);
                        done += count;
                        if (done - told > 20_000_000) {
                            told = done;
                            String progress = size > 0 ? "Copying… " + done * 100 / size + "%" : "Copying… " + done / 1_000_000 + " MB";
                            runOnUiThread(() -> status.setText(progress));
                        }
                    }
                }
                if (old != null && old.exists()) Files.delete(old.toPath());
                Files.move(part.toPath(), target.toPath());
                outcome = encrypted(target) ? "Ready, but this copy looks encrypted, so it may not open. A decrypted copy is needed."
                        : "Ready. Tap Play.";
            } catch (IOException | RuntimeException error) {
                part.delete();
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

    /** Reads the flag in the game's header that says its contents are not encrypted. */
    private static boolean encrypted(File file) {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long start = 0;
            if ("NCSD".equals(magic(in, 0x100))) {
                in.seek(0x120);
                start = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt())) * 0x200;
            }
            if (!"NCCH".equals(magic(in, start + 0x100))) return false;
            in.seek(start + 0x18f);
            return (in.readByte() & 4) == 0;
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static String magic(RandomAccessFile in, long at) throws IOException {
        byte[] bytes = new byte[4];
        in.seek(at);
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private void shareLog() {
        try {
            String text = new String(Files.readAllBytes(log(this).toPath()), StandardCharsets.UTF_8);
            if (text.length() > 60000) text = text.substring(0, 20000) + "\n…\n" + text.substring(text.length() - 40000);
            text = "EOS 3DS Test 0.1, " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE + "\n" + text;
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
