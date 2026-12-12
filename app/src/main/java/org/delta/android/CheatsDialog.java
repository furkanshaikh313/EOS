package org.delta.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executor;

/** Full-screen list of a game's cheats, each with its own switch. */
final class CheatsDialog extends Dialog {
    private final Activity activity;
    private final GameStore store;
    private final GameStore.Game game;
    private final CheatList list;
    private final Executor background;
    private final Runnable changed;
    private final CheatAdapter adapter = new CheatAdapter();

    CheatsDialog(Activity activity, GameStore store, GameStore.Game game, CheatList list, Executor background,
                 Runnable changed) {
        super(activity, android.R.style.Theme_Material_NoActionBar);
        this.activity = activity;
        this.store = store;
        this.game = game;
        this.list = list;
        this.background = background;
        this.changed = changed;
        build();
    }

    private void build() {
        LinearLayout root = Ui.column(activity);
        root.setBackgroundColor(Ui.BACKGROUND);
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Ui.text(activity, "Cheats", 24, Ui.INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        addButton(header, "Search", false, v -> search());
        addButton(header, "Add", true, v -> edit(null));
        addButton(header, "Close", false, v -> cancel());
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        TextView hint = Ui.text(activity, "Tap a cheat to edit it. Search looks up this game in CheatBase.", 14, Ui.MUTED, false);
        hint.setPadding(0, dp(6), 0, dp(12));
        root.addView(hint);

        FrameLayout area = new FrameLayout(activity);
        ListView cheats = new ListView(activity);
        cheats.setDivider(null);
        cheats.setDividerHeight(dp(8));
        cheats.setItemsCanFocus(true);
        cheats.setAdapter(adapter);
        area.addView(cheats, new FrameLayout.LayoutParams(-1, -1));
        TextView empty = Ui.text(activity, "No cheats yet.", 16, Ui.MUTED, false);
        empty.setGravity(Gravity.CENTER);
        area.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        cheats.setEmptyView(empty);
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

    private void addButton(LinearLayout header, String label, boolean prominent, View.OnClickListener action) {
        Button button = Ui.button(activity, label, prominent);
        button.setOnClickListener(action);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-2, -2);
        layout.leftMargin = dp(8);
        header.addView(button, layout);
    }

    private void apply() {
        list.save();
        changed.run();
        adapter.notifyDataSetChanged();
    }

    private void edit(CheatList.Cheat cheat) {
        LinearLayout form = Ui.column(activity);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        EditText name = new EditText(activity);
        name.setHint("Name");
        name.setSingleLine();
        EditText code = new EditText(activity);
        code.setHint("Code");
        code.setMinLines(3);
        code.setMaxLines(8);
        code.setGravity(Gravity.TOP | Gravity.START);
        if (cheat != null) {
            name.setText(cheat.name);
            code.setText(cheat.code);
        }
        form.addView(name);
        form.addView(code);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle(cheat == null ? "New cheat" : "Edit cheat")
                .setView(form).setNegativeButton("Cancel", null).setPositiveButton("Save", null);
        if (cheat != null) builder.setNeutralButton("Delete", (d, w) -> {
            list.cheats.remove(cheat);
            apply();
        });
        AlertDialog editor = builder.create();
        editor.show();
        // Set here so an empty code can be rejected without closing the form.
        editor.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = code.getText().toString().trim();
            if (text.isEmpty()) {
                code.setError("Enter a code");
                return;
            }
            String title = name.getText().toString().trim();
            if (title.isEmpty()) title = "Cheat " + (list.cheats.size() + (cheat == null ? 1 : 0));
            if (cheat == null) list.cheats.add(new CheatList.Cheat(title, text, true));
            else {
                cheat.name = title;
                cheat.code = text;
            }
            apply();
            editor.dismiss();
        });
    }

    private void search() {
        AlertDialog loading = new AlertDialog.Builder(activity).setTitle("CheatBase")
                .setMessage("Searching for this game…").setNegativeButton("Cancel", null).show();
        background.execute(() -> {
            List<GameStore.Cheat> found = null;
            try {
                found = store.cheats(game);
            } catch (Exception error) {
                Logs.w("Cheat database lookup failed", error);
            }
            List<GameStore.Cheat> result = found;
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed() || !loading.isShowing()) return;
                loading.dismiss();
                if (isShowing()) results(result);
            });
        });
    }

    private void results(List<GameStore.Cheat> found) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("CheatBase").setPositiveButton("Done", null);
        if (found == null || found.isEmpty()) {
            builder.setMessage(found == null ? "The cheat database could not be loaded."
                    : "CheatBase has no codes for this ROM.").show();
            return;
        }
        List<GameStore.Cheat> visible = new ArrayList<>(found);
        ArrayAdapter<String> names = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1);
        for (GameStore.Cheat cheat : found) names.add(cheat.name());
        LinearLayout body = Ui.column(activity);
        EditText filter = new EditText(activity);
        filter.setHint("Filter " + found.size() + " cheats");
        filter.setSingleLine();
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.setMargins(dp(20), 0, dp(20), 0);
        body.addView(filter, layout);
        ListView items = new ListView(activity);
        items.setAdapter(names);
        body.addView(items, new LinearLayout.LayoutParams(-1, dp(340)));
        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String term = s.toString().trim().toLowerCase(Locale.ROOT);
                visible.clear();
                names.clear();
                for (GameStore.Cheat cheat : found) {
                    if (!cheat.name().toLowerCase(Locale.ROOT).contains(term)) continue;
                    visible.add(cheat);
                    names.add(cheat.name());
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        items.setOnItemClickListener((parent, view, position, id) -> {
            GameStore.Cheat chosen = visible.get(position);
            for (CheatList.Cheat cheat : list.cheats) {
                if (cheat.code.equals(chosen.code())) {
                    toast("Already in your list");
                    return;
                }
            }
            list.cheats.add(new CheatList.Cheat(chosen.name(), chosen.code(), true));
            apply();
            toast("Added and turned on");
        });
        builder.setView(body).show();
    }

    private void toast(String text) { Toast.makeText(activity, text, Toast.LENGTH_SHORT).show(); }
    private int dp(float size) { return Ui.dp(activity, size); }

    private final class CheatAdapter extends BaseAdapter {
        @Override public int getCount() { return list.cheats.size(); }
        @Override public CheatList.Cheat getItem(int position) { return list.cheats.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            CheatRow row = recycled instanceof CheatRow previous ? previous : new CheatRow();
            row.bind(getItem(position));
            return row;
        }
    }

    private final class CheatRow extends LinearLayout {
        private final TextView name, code;
        private final Switch toggle;

        CheatRow() {
            super(activity);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(14), dp(10), dp(14), dp(10));
            setBackground(Ui.clickable(activity, Ui.PANEL, 14));
            LinearLayout text = Ui.column(activity);
            name = Ui.text(activity, "", 16, Ui.INK, true);
            code = Ui.text(activity, "", 12, Ui.MUTED, false);
            for (TextView line : new TextView[]{name, code}) {
                line.setSingleLine();
                line.setEllipsize(android.text.TextUtils.TruncateAt.END);
                text.addView(line);
            }
            addView(text, new LayoutParams(0, -2, 1));
            toggle = new Switch(activity);
            toggle.setMinHeight(dp(48));
            addView(toggle);
        }

        void bind(CheatList.Cheat cheat) {
            name.setText(cheat.name);
            code.setText(cheat.code.replace('\n', ' '));
            toggle.setOnCheckedChangeListener(null);
            toggle.setChecked(cheat.on);
            toggle.setContentDescription(cheat.name);
            toggle.setOnCheckedChangeListener((view, on) -> {
                cheat.on = on;
                list.save();
                changed.run();
            });
            setOnClickListener(v -> edit(cheat));
        }
    }
}
