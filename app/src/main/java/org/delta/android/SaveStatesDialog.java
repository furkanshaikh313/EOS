package org.delta.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Full-screen grid of a game's save states, for saving or loading. */
final class SaveStatesDialog extends Dialog {
    interface Listener {
        void save(String slot);
        void load(String slot);
    }

    private final Activity activity;
    private final GameStore store;
    private final GameStore.Game game;
    private final SharedPreferences settings;
    private final boolean saving;
    private final Listener listener;
    private final List<String> slots = new ArrayList<>();
    private final StateAdapter adapter = new StateAdapter();
    private TextView title, empty;
    private Button toggle;
    private boolean backups;

    SaveStatesDialog(Activity activity, GameStore store, GameStore.Game game, SharedPreferences settings,
                     boolean saving, Listener listener) {
        super(activity, android.R.style.Theme_Material_NoActionBar);
        this.activity = activity;
        this.store = store;
        this.game = game;
        this.settings = settings;
        this.saving = saving;
        this.listener = listener;
        build();
        refresh();
    }

    static boolean locked(SharedPreferences settings, String slot) {
        return settings.getBoolean("lock-" + slot, false);
    }

    private static boolean isBackup(String slot) {
        return slot.equals(GameStore.UNDO) || slot.equals(GameStore.AUTO_OLD) || slot.startsWith(GameStore.BACKUP);
    }

    private String label(String slot) {
        String name = settings.getString("name-" + slot, null);
        if (name != null) return name;
        if (slot.startsWith(GameStore.BACKUP)) return "Backup of " + label(slot.substring(GameStore.BACKUP.length()));
        return switch (slot) {
            case GameStore.AUTO -> "Auto save";
            case GameStore.AUTO_OLD -> "Previous auto save";
            case GameStore.UNDO -> "Before last load";
            case "quick" -> "Quick save";
            case "1", "2", "3" -> "Slot " + slot;
            default -> "Save state";
        };
    }

    private void build() {
        LinearLayout root = Ui.column(activity);
        root.setBackgroundColor(Ui.BACKGROUND);
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        title = Ui.text(activity, "", 24, Ui.INK, true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (saving) {
            Button create = Ui.button(activity, "New save", true);
            create.setOnClickListener(v -> {
                dismiss();
                listener.save("m" + System.currentTimeMillis());
            });
            header.addView(create);
        } else {
            toggle = Ui.button(activity, "", false);
            toggle.setOnClickListener(v -> {
                backups = !backups;
                refresh();
            });
            header.addView(toggle);
        }
        Button close = Ui.button(activity, "Close", false);
        close.setOnClickListener(v -> cancel());
        LinearLayout.LayoutParams closeLayout = new LinearLayout.LayoutParams(-2, -2);
        closeLayout.leftMargin = dp(8);
        header.addView(close, closeLayout);
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        TextView hint = Ui.text(activity, saving ? "Tap a save to replace it. Hold for more options."
                : "Tap a save to load it. Hold for more options.", 14, Ui.MUTED, false);
        hint.setPadding(0, dp(6), 0, dp(12));
        root.addView(hint);

        FrameLayout area = new FrameLayout(activity);
        GridView grid = new GridView(activity);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(dp(146));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalSpacing(dp(12));
        grid.setHorizontalSpacing(dp(12));
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> choose(slots.get(position)));
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            options(slots.get(position));
            return true;
        });
        area.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        empty = Ui.text(activity, "", 16, Ui.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        area.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        grid.setEmptyView(empty);
        root.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));

        int pad = dp(18);
        root.setPadding(pad, pad, pad, pad);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(pad + bars.left, dp(10) + bars.top, pad + bars.right, bars.bottom);
            }
            return insets;
        });
        setContentView(root);
    }

    private void refresh() {
        slots.clear();
        for (String slot : store.slots(game)) {
            if (isBackup(slot) != backups || saving && slot.equals(GameStore.AUTO)) continue;
            slots.add(slot);
        }
        title.setText(saving ? "Save state" : backups ? "Backups" : "Load state");
        if (toggle != null) toggle.setText(backups ? "Saves" : "Backups");
        empty.setText(saving ? "No saves yet. Tap New save to make one." : backups ? "No backups yet." : "No saves yet.");
        adapter.notifyDataSetChanged();
    }

    private void choose(String slot) {
        if (!saving) {
            dismiss();
            listener.load(slot);
        } else if (locked(settings, slot)) {
            toast("This save is locked. Hold it to unlock.");
        } else {
            new AlertDialog.Builder(activity).setTitle("Replace " + label(slot) + "?")
                    .setMessage("The current version will be kept under Load state → Backups.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Replace", (d, w) -> {
                        dismiss();
                        listener.save(slot);
                    }).show();
        }
    }

    private void options(String slot) {
        boolean automatic = isBackup(slot) || slot.equals(GameStore.AUTO);
        boolean locked = locked(settings, slot);
        String[] choices = automatic ? new String[]{"Keep as a save", "Delete"}
                : new String[]{"Rename", locked ? "Unlock" : "Lock", "Delete"};
        new AlertDialog.Builder(activity).setTitle(label(slot)).setItems(choices, (d, which) -> {
            if (automatic && which == 0) keep(slot);
            else if (!automatic && which == 0) rename(slot);
            else if (!automatic && which == 1) {
                settings.edit().putBoolean("lock-" + slot, !locked).apply();
                refresh();
            } else if (locked) toast("Unlock this save before deleting it.");
            else delete(slot);
        }).show();
    }

    private void keep(String slot) {
        String copy = "m" + System.currentTimeMillis();
        try {
            store.copyState(game, slot, copy);
            settings.edit().putString("name-" + copy, label(slot)).apply();
            toast("Kept as a save");
        } catch (IOException error) {
            toast("Could not copy this save.");
        }
        refresh();
    }

    private void rename(String slot) {
        EditText field = new EditText(activity);
        field.setSingleLine();
        field.setText(label(slot));
        field.setSelectAllOnFocus(true);
        new AlertDialog.Builder(activity).setTitle("Rename save").setView(field)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) -> {
                    String name = field.getText().toString().trim();
                    if (name.isEmpty()) settings.edit().remove("name-" + slot).apply();
                    else settings.edit().putString("name-" + slot, name).apply();
                    refresh();
                }).show();
    }

    private void delete(String slot) {
        new AlertDialog.Builder(activity).setTitle("Delete " + label(slot) + "?")
                .setMessage("This cannot be undone.").setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (d, w) -> {
                    if (store.deleteState(game, slot)) {
                        settings.edit().remove("name-" + slot).remove("lock-" + slot).apply();
                    } else toast("Could not delete this save.");
                    refresh();
                }).show();
    }

    private void toast(String text) { Toast.makeText(activity, text, Toast.LENGTH_SHORT).show(); }
    private int dp(float size) { return Ui.dp(activity, size); }

    private final class StateAdapter extends BaseAdapter {
        @Override public int getCount() { return slots.size(); }
        @Override public String getItem(int position) { return slots.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            StateTile tile = recycled instanceof StateTile previous ? previous : new StateTile();
            tile.bind(getItem(position));
            return tile;
        }
    }

    private final class StateTile extends LinearLayout {
        private final ImageView picture;
        private final TextView none, name, date;

        StateTile() {
            super(activity);
            setOrientation(VERTICAL);
            setPadding(dp(10), dp(10), dp(10), dp(12));
            setBackground(Ui.clickable(activity, Ui.PANEL, 16));
            FrameLayout art = new FrameLayout(activity);
            art.setBackground(Ui.rounded(activity, 0xff000000, 10));
            art.setClipToOutline(true);
            none = Ui.text(activity, "No preview", 13, Ui.MUTED, false);
            none.setGravity(Gravity.CENTER);
            art.addView(none, new FrameLayout.LayoutParams(-1, -1));
            picture = new ImageView(activity);
            picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
            art.addView(picture, new FrameLayout.LayoutParams(-1, -1));
            addView(art, new LayoutParams(-1, dp(110)));
            name = Ui.text(activity, "", 15, Ui.INK, true);
            name.setSingleLine();
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setPadding(0, dp(8), 0, 0);
            addView(name);
            date = Ui.text(activity, "", 12, Ui.MUTED, false);
            date.setSingleLine();
            addView(date);
        }

        void bind(String slot) {
            File image = store.thumbnail(game, slot);
            var bitmap = image.isFile() ? BitmapFactory.decodeFile(image.getPath()) : null;
            picture.setImageBitmap(bitmap);
            none.setVisibility(bitmap == null ? VISIBLE : INVISIBLE);
            name.setText((locked(settings, slot) ? "🔒 " : "") + label(slot));
            date.setText(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    .format(new Date(store.state(game, slot).lastModified())));
        }
    }
}
