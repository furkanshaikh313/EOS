package org.delta.android;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** One game's cheats, stored in that game's preferences. */
final class CheatList {
    static final class Cheat {
        String name, code;
        boolean on;

        Cheat(String name, String code, boolean on) {
            this.name = name;
            this.code = code;
            this.on = on;
        }
    }

    private static final int MAX_ACTIVE = 256;
    private final SharedPreferences settings;
    final List<Cheat> cheats = new ArrayList<>();

    CheatList(SharedPreferences settings) {
        this.settings = settings;
        String saved = settings.getString("cheat-list", null);
        if (saved == null) {
            // Earlier versions kept one code per line in a single text box, all of them active.
            for (String line : settings.getString("cheats", "").split("\\r?\\n")) {
                if (!line.trim().isEmpty()) cheats.add(new Cheat("Cheat " + (cheats.size() + 1), line.trim(), true));
            }
            return;
        }
        try {
            JSONArray items = new JSONArray(saved);
            for (int i = 0; i < items.length(); ++i) {
                JSONObject item = items.getJSONObject(i);
                cheats.add(new Cheat(item.getString("name"), item.getString("code"), item.getBoolean("on")));
            }
        } catch (JSONException invalid) {
            Logs.w("Could not read cheats", invalid);
        }
    }

    void save() {
        JSONArray items = new JSONArray();
        try {
            for (Cheat cheat : cheats) {
                items.put(new JSONObject().put("name", cheat.name).put("code", cheat.code).put("on", cheat.on));
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        settings.edit().putString("cheat-list", items.toString()).apply();
    }

    /** Codes that are switched on, in the form this console's core expects. */
    String[] active(Console console) {
        // Several cores copy a code into a fixed buffer of 256 characters and crash beyond it.
        int limit = switch (console) {
            case DS, GBA -> Integer.MAX_VALUE;
            case N64 -> 1400;
            default -> 200;
        };
        List<String> codes = new ArrayList<>();
        for (Cheat cheat : cheats) {
            // Cores expect the parts of a multi-line cheat joined with "+".
            if (cheat.on) addWithin(codes, cheat.code.trim().replaceAll("\\s*\\r?\\n\\s*", "+"), limit);
        }
        return codes.subList(0, Math.min(codes.size(), MAX_ACTIVE)).toArray(new String[0]);
    }

    private static void addWithin(List<String> codes, String code, int limit) {
        if (code.length() <= limit) {
            codes.add(code);
            return;
        }
        // N64 codes contain a space between address and value, so only split those at "+".
        StringBuilder piece = new StringBuilder();
        for (String part : code.split(limit == 200 ? "[+\\s]+" : "\\+")) {
            if (part.isEmpty() || part.length() > limit) continue;
            if (piece.length() > 0 && piece.length() + 1 + part.length() > limit) {
                codes.add(piece.toString());
                piece.setLength(0);
            }
            if (piece.length() > 0) piece.append('+');
            piece.append(part);
        }
        if (piece.length() > 0) codes.add(piece.toString());
    }
}
