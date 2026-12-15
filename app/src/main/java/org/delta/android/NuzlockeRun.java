package org.delta.android;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A Nuzlocke challenge kept for one game: the first wild encounter in each area, and the members that
 * fainted (which the rules count as lost). Filled in from the live reads while the run is on; the player
 * can correct any entry by tapping it. Stored in the game's own settings, so each game has its own run.
 */
final class NuzlockeRun {
    enum Outcome { MET, CAUGHT, MISSED }

    /** The first encounter in [area]: what it was and how it went; [nickname] once caught. */
    record Encounter(String area, String species, Outcome outcome, String nickname) {}

    /** A member that fainted: its name, species, level, and where. */
    record Fallen(String nickname, String species, int level, String area) {}

    private static final String ON = "nuzlocke-on", DATA = "nuzlocke-run";

    private final SharedPreferences store;
    private boolean on;
    private final LinkedHashMap<String, Encounter> encounters = new LinkedHashMap<>();
    private final LinkedHashMap<String, Fallen> fallen = new LinkedHashMap<>();
    // The battle being watched: its area and the party's species count when it started.
    private String battleArea;
    private Map<String, Integer> before;

    NuzlockeRun(SharedPreferences store) {
        this.store = store;
        reload();
    }

    /** Reads the run again, after another page may have changed it. */
    void reload() {
        on = store != null && store.getBoolean(ON, false);
        encounters.clear();
        fallen.clear();
        load();
    }

    boolean on() { return on; }

    List<Encounter> encounters() { return new ArrayList<>(encounters.values()); }

    List<Fallen> fallen() { return new ArrayList<>(fallen.values()); }

    void start() {
        on = true;
        encounters.clear();
        fallen.clear();
        save();
    }

    void end() {
        on = false;
        encounters.clear();
        fallen.clear();
        battleArea = null;
        save();
    }

    /** Whether [member] is counted as lost in this run. */
    boolean lost(GameInfo.Member member) { return fallen.containsKey(key(member.nickname(), member.species())); }

    /** Cycles an encounter's outcome when the player corrects it: met, caught, missed. */
    void cycle(String area) {
        Encounter at = encounters.get(area);
        if (at == null) return;
        Outcome next = Outcome.values()[(at.outcome().ordinal() + 1) % Outcome.values().length];
        encounters.put(area, new Encounter(area, at.species(), next, at.nickname()));
        save();
    }

    void forgetEncounter(String area) {
        if (encounters.remove(area) != null) save();
    }

    /** Takes a member off the lost list, for a faint the player does not count (a mistake, a revived run). */
    void revive(String nickname, String species) {
        if (fallen.remove(key(nickname, species)) != null) save();
    }

    /** Notes what a fresh read shows: a first wild encounter in a new area, a catch, a faint. */
    void see(GameInfo.Team team) {
        if (!on) return;
        boolean changed = false;
        String area = team.trainer() == null ? null : team.trainer().location();
        GameInfo.Battle battle = team.battle();
        if (battle != null && battle.wild() && area != null && battleArea == null && !battle.foes().isEmpty()) {
            battleArea = area;
            before = counts(team.members());
            if (!encounters.containsKey(area)) {
                encounters.put(area, new Encounter(area, battle.foes().get(0).species(), Outcome.MET, null));
                changed = true;
            }
        } else if (battle == null && battleArea != null) {
            // The battle is over: a new member of the foe's species means it was caught.
            Encounter met = encounters.get(battleArea);
            if (met != null && met.outcome() == Outcome.MET && !team.members().isEmpty()) {
                GameInfo.Member caught = newcomer(team.members(), met.species());
                encounters.put(battleArea, new Encounter(battleArea, met.species(),
                        caught != null ? Outcome.CAUGHT : Outcome.MISSED, caught == null ? null : caught.nickname()));
                changed = true;
            }
            battleArea = null;
            before = null;
        }
        for (GameInfo.Member member : team.members()) {
            if (member.egg() || member.maxHp() <= 0 || member.hp() > 0) continue;
            String key = key(member.nickname(), member.species());
            if (fallen.containsKey(key)) continue;
            fallen.put(key, new Fallen(member.nickname(), member.species(), member.level(), area));
            changed = true;
        }
        if (changed) save();
    }

    private GameInfo.Member newcomer(List<GameInfo.Member> members, String species) {
        Map<String, Integer> now = counts(members);
        int had = before == null ? 0 : before.getOrDefault(species, 0);
        if (now.getOrDefault(species, 0) <= had) return null;
        for (int i = members.size() - 1; i >= 0; --i) {
            if (members.get(i).species().equals(species)) return members.get(i);
        }
        return null;
    }

    private static Map<String, Integer> counts(List<GameInfo.Member> members) {
        Map<String, Integer> out = new HashMap<>();
        for (GameInfo.Member member : members) out.merge(member.species(), 1, Integer::sum);
        return out;
    }

    private static String key(String nickname, String species) { return nickname + "\u0000" + species; }

    private void load() {
        if (store == null) return;
        try {
            JSONObject root = new JSONObject(store.getString(DATA, "{}"));
            JSONArray met = root.optJSONArray("encounters");
            for (int i = 0; met != null && i < met.length(); ++i) {
                JSONObject e = met.getJSONObject(i);
                Outcome outcome;
                try {
                    outcome = Outcome.valueOf(e.optString("outcome", "MET"));
                } catch (IllegalArgumentException unknown) {
                    outcome = Outcome.MET;
                }
                String area = e.getString("area");
                encounters.put(area, new Encounter(area, e.getString("species"), outcome,
                        e.has("nickname") ? e.getString("nickname") : null));
            }
            JSONArray lost = root.optJSONArray("fallen");
            for (int i = 0; lost != null && i < lost.length(); ++i) {
                JSONObject f = lost.getJSONObject(i);
                Fallen one = new Fallen(f.getString("nickname"), f.getString("species"), f.optInt("level", 0),
                        f.has("area") ? f.getString("area") : null);
                fallen.put(key(one.nickname(), one.species()), one);
            }
        } catch (JSONException broken) {
            Logs.w("Could not read the challenge run", broken);
            encounters.clear();
            fallen.clear();
        }
    }

    private void save() {
        if (store == null) return;
        try {
            JSONArray met = new JSONArray();
            for (Encounter e : encounters.values()) {
                JSONObject one = new JSONObject().put("area", e.area()).put("species", e.species())
                        .put("outcome", e.outcome().name());
                if (e.nickname() != null) one.put("nickname", e.nickname());
                met.put(one);
            }
            JSONArray lost = new JSONArray();
            for (Fallen f : fallen.values()) {
                JSONObject one = new JSONObject().put("nickname", f.nickname()).put("species", f.species())
                        .put("level", f.level());
                if (f.area() != null) one.put("area", f.area());
                lost.put(one);
            }
            store.edit().putBoolean(ON, on).putString(DATA, new JSONObject().put("encounters", met)
                    .put("fallen", lost).toString()).apply();
        } catch (JSONException impossible) {
            Logs.w("Could not store the challenge run", impossible);
        }
    }
}
