package org.delta.android;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The companion: the team, the bag, the dex, the PC boxes, the battle and the player's whereabouts, read
 * live from a recognised game. It sits docked under the game in portrait, refreshed as the game runs, or
 * fills the screen from the pause menu. Clean rounded cards in EOS's own colours; the only game art is
 * what it reads from the player's ROM (icons, badges, the region map).
 */
@SuppressLint("ViewConstructor") // Made in code only.
final class CompanionView extends LinearLayout {
    enum Tab { HOME, PARTY, DEX, MAP, BAG, MORE, BOXES, GUIDE, NUZLOCKE, BATTLE }

    // EOS's library colours, with lighter cards and a warm accent for the header.
    private static final int BACK = Ui.BACKGROUND, CARD = 0xff221f2e, CARD_HI = 0xff2d2940, LINE = 0xff3b3652;
    private static final int INK = Ui.INK, MUTED = Ui.MUTED, ACCENT = Ui.ACCENT, ON_ACCENT = 0xff1b1726;
    private static final int GREEN = 0xff5fd68a, YELLOW = 0xfff2c94c, RED = 0xffff6b5f, TRACK = 0xff3a3550;
    private static final int MALE = 0xff8fc8ff, FEMALE = 0xffff9cc2, GOLD = 0xfff2c14e, BATTLE_RED = 0xffe5534b;

    private static final Map<String, Integer> TYPE_COLOURS = Map.ofEntries(
            Map.entry("Normal", 0xff9fa19f), Map.entry("Fighting", 0xffff8000), Map.entry("Flying", 0xff81b9ef),
            Map.entry("Poison", 0xff9141cb), Map.entry("Ground", 0xff915121), Map.entry("Rock", 0xffafa981),
            Map.entry("Bug", 0xff91a119), Map.entry("Ghost", 0xff704170), Map.entry("Steel", 0xff60a1b8),
            Map.entry("Fire", 0xffe62829), Map.entry("Water", 0xff2980ef), Map.entry("Grass", 0xff3fa129),
            Map.entry("Electric", 0xfffac000), Map.entry("Psychic", 0xffef4179), Map.entry("Ice", 0xff3dcef3),
            Map.entry("Dragon", 0xff5060e1), Map.entry("Dark", 0xff624d4e), Map.entry("Fairy", 0xffef70ef));

    /** Dex icons are cut from the ROM off the main thread, one at a time. */
    private static final ExecutorService ICONS = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "EOS companion icons");
        thread.setDaemon(true);
        return thread;
    });

    private final GameInfo info;
    private final Runnable close;
    private final NuzlockeRun run;
    /** The boss whose team is open in the guide, by index; -1 for the next one. */
    private int bossOpen = -1;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, Bitmap> dexIcons = new HashMap<>();
    private final TextView where, money, clock;
    private final FrameLayout page;
    private final LinearLayout tabs;
    private Consumer<Set<GameInfo.Part>> need = parts -> {};

    private GameInfo.Team team;
    private String shown = "";
    private Tab tab = Tab.HOME, beforeBattle = Tab.HOME;
    private GameInfo.Member detail;
    private Tab detailFrom;
    private int box, pocket;
    private String dexFilter = "All";
    /** The species whose wild places the dex shows (0 for the list), and where the list was, for Back. */
    private int wildOf, wildBackFirst, wildBackTop;
    private boolean regional;
    private ScrollView scroll;
    private ListView dexList;
    /** True from opening a tab until the next read arrives, which carries what that tab needs. */
    private boolean waiting;
    private boolean touching;
    private long touched;

    /**
     * [close] is null when docked under the game, and closes the full-screen companion otherwise. [store]
     * is the game's own settings, where a challenge run is kept.
     */
    /** Whether a press on the companion's buttons is felt: the "haptics" setting, as for the game's buttons. */
    private final boolean haptics;

    /** Whether a view that takes taps lies under [x], [y] within [view] (in its own coordinates). */
    private static boolean pressable(View view, float x, float y) {
        if (view.getVisibility() != VISIBLE || x < 0 || y < 0 || x >= view.getWidth() || y >= view.getHeight()) return false;
        if (view.isClickable() && view.isEnabled()) return true;
        if (!(view instanceof ViewGroup group)) return false;
        for (int i = group.getChildCount() - 1; i >= 0; --i) {
            View child = group.getChildAt(i);
            if (pressable(child, x + view.getScrollX() - child.getLeft() - child.getTranslationX(),
                    y + view.getScrollY() - child.getTop() - child.getTranslationY())) return true;
        }
        return false;
    }

    CompanionView(Context context, GameInfo info, android.content.SharedPreferences store, Runnable close) {
        super(context);
        haptics = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("haptics", true);
        this.info = info;
        this.close = close;
        run = new NuzlockeRun(store);
        setOrientation(VERTICAL);
        setBackgroundColor(BACK);
        setPadding(dp(12), dp(10), dp(12), dp(10));

        // The header: where the player is, their money and the play time.
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(Ui.rounded(context, ACCENT, 12));
        header.setPadding(dp(14), dp(8), dp(14), dp(8));
        where = text("EOS", 15, ON_ACCENT, true);
        where.setSingleLine(true);
        where.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(where, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        money = text("", 14, ON_ACCENT, true);
        header.addView(money);
        clock = text("", 14, ON_ACCENT, false);
        LayoutParams clockAt = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        clockAt.leftMargin = dp(12);
        header.addView(clock, clockAt);
        addView(header, new LayoutParams(-1, LayoutParams.WRAP_CONTENT));

        page = new FrameLayout(context);
        LayoutParams pageAt = new LayoutParams(-1, 0, 1);
        pageAt.topMargin = dp(10);
        pageAt.bottomMargin = dp(10);
        addView(page, pageAt);
        // Home, the boxes and the dex fit themselves to the room there is, so they are laid out again when it changes.
        page.addOnLayoutChangeListener((v, l, t, right, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot && detail == null && (tab == Tab.HOME || tab == Tab.BOXES || tab == Tab.DEX)) page.post(() -> render(true));
        });

        tabs = new LinearLayout(context);
        tabs.setOrientation(HORIZONTAL);
        addView(tabs, new LayoutParams(-1, dp(40)));
        update(GameInfo.noTeam());
    }

    /**
     * The companion over the whole screen, to show at once, starting with [team]. [read] fetches what a tab needs
     * and hands it over; [closed] runs when the player leaves it.
     */
    static android.app.Dialog window(Context context, GameInfo info, android.content.SharedPreferences store, GameInfo.Team team,
                                     java.util.function.BiConsumer<Set<GameInfo.Part>, Consumer<GameInfo.Team>> read, Runnable closed) {
        android.app.Dialog window = new android.app.Dialog(context, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        CompanionView view = new CompanionView(context, info, store, () -> {
            window.dismiss();
            closed.run();
        });
        view.onNeed(parts -> read.accept(parts, view::update));
        view.update(team);
        int base = Ui.dp(context, 8);
        // Clear of the status and navigation bars, which the full-screen window may draw over.
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = 0, bottom = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                top = bars.top;
                bottom = bars.bottom;
            }
            v.setPadding(base, base + top, base, base + bottom);
            return insets;
        });
        window.setContentView(view);
        window.setOnCancelListener(d -> closed.run());
        return window;
    }

    /** Called with the parts the open tab needs whenever it changes, so the host can read them now. */
    void onNeed(Consumer<Set<GameInfo.Part>> listener) { need = listener; }

    /** What the open tab needs read besides the team. */
    Set<GameInfo.Part> parts() {
        return switch (tab) {
            case HOME, DEX -> EnumSet.of(GameInfo.Part.DEX);
            case BAG -> EnumSet.of(GameInfo.Part.BAG);
            case BOXES -> EnumSet.of(GameInfo.Part.BOXES);
            case GUIDE, NUZLOCKE -> EnumSet.of(GameInfo.Part.GUIDE);
            default -> EnumSet.noneOf(GameInfo.Part.class);
        };
    }

    /** Whether a challenge run is on, which needs every battle seen even while this is hidden. */
    boolean tracking() { return run.on(); }

    /** Notes fresh details for the challenge run without drawing anything. */
    void note(GameInfo.Team fresh) { run.see(fresh); }

    /** Takes over changes made to the challenge run on another page. */
    void reloadRun() { run.reload(); }

    /** Shows fresh details; does nothing when nothing on screen would change. */
    void update(GameInfo.Team fresh) {
        run.see(fresh);
        String signature = signature(fresh) + "|" + run.encounters().size() + "," + run.fallen().size();
        boolean answered = waiting;
        waiting = false;
        if (signature.equals(shown) && team != null && !answered) {
            team = fresh;
            header(); // The clock and the money move on their own.
            return;
        }
        // Drawing the page again would cut a scroll short, so wait for the next read.
        if (!answered && (touching || android.os.SystemClock.uptimeMillis() - touched < 1500)) return;
        boolean wasBattle = team != null && team.battle() != null;
        team = fresh;
        shown = signature;
        if (fresh.battle() != null && !wasBattle) {
            beforeBattle = tab == Tab.BATTLE ? beforeBattle : tab;
            tab = Tab.BATTLE;
            detail = null;
        } else if (fresh.battle() == null && tab == Tab.BATTLE) tab = beforeBattle;
        header();
        tabBar();
        render(true);
    }

    /** Also a firm tap under the finger as it lands on any of the companion's buttons, tabs or cards. */
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (haptics && action == MotionEvent.ACTION_DOWN && pressable(this, event.getX(), event.getY())) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        }
        touching = action != android.view.MotionEvent.ACTION_UP && action != android.view.MotionEvent.ACTION_CANCEL;
        touched = android.os.SystemClock.uptimeMillis();
        return super.dispatchTouchEvent(event);
    }

    private void open(Tab next) {
        boolean same = tab == next && detail == null;
        tab = next;
        detail = null;
        if (!same) wildOf = 0;
        waiting = !parts().isEmpty();
        tabBar();
        render(same);
        need.accept(parts());
    }

    // --- frame ---

    private void header() {
        GameInfo.Trainer trainer = team.trainer();
        where.setText(trainer != null && trainer.location() != null ? plain(trainer.location()) : "EOS");
        money.setText(trainer != null && trainer.money() >= 0 ? "$" + String.format(Locale.US, "%,d", trainer.money()) : "");
        clock.setText(trainer != null && trainer.playTime() != null ? trainer.playTime() : "");
        clock.setVisibility(clock.length() == 0 ? GONE : VISIBLE);
    }

    private void tabBar() {
        tabs.removeAllViews();
        List<Tab> shownTabs = new ArrayList<>(List.of(Tab.HOME, Tab.PARTY, Tab.DEX, Tab.MAP, Tab.BAG, Tab.MORE));
        if (team.battle() != null) shownTabs.add(1, Tab.BATTLE);
        for (Tab each : shownTabs) {
            String label = switch (each) {
                case HOME -> "Home";
                case PARTY -> "Party";
                case DEX -> "Dex";
                case MAP -> "Map";
                case BAG -> "Bag";
                case MORE, BOXES, GUIDE, NUZLOCKE -> "More";
                case BATTLE -> "Battle";
            };
            boolean picked = each == tab || each == Tab.MORE && (tab == Tab.BOXES || tab == Tab.GUIDE || tab == Tab.NUZLOCKE);
            int fill = picked ? each == Tab.BATTLE ? BATTLE_RED : ACCENT : CARD;
            TextView button = tabButton(label, fill, picked ? each == Tab.BATTLE ? Color.WHITE : ON_ACCENT : MUTED);
            button.setOnClickListener(v -> open(each));
            tabs.addView(button, filling(tabs.getChildCount() == 0 ? 0 : dp(6), 1));
        }
        if (close != null) {
            TextView shut = tabButton("✕", CARD, INK);
            shut.setContentDescription("Close");
            shut.setOnClickListener(v -> close.run());
            tabs.addView(shut, filling(dp(6), 0.6f));
        }
    }

    private TextView tabButton(String label, int fill, int ink) {
        TextView button = text(label, 12, ink, true);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setBackground(Ui.clickable(getContext(), fill, 10));
        button.setClickable(true);
        button.setFocusable(true);
        return button;
    }

    /** Draws the open tab again; [keep] keeps the scroll position, for a refresh of the same page. */
    private void render(boolean keep) {
        int scrollY = keep && scroll != null ? scroll.getScrollY() : 0;
        int dexFirst = keep && dexList != null ? dexList.getFirstVisiblePosition() : 0;
        View first = keep && dexList != null ? dexList.getChildAt(0) : null;
        int dexTop = first == null ? 0 : first.getTop();
        page.removeAllViews();
        scroll = null;
        dexList = null;
        if (detail != null) {
            scrolling(details(detail));
        } else switch (tab) {
            case HOME -> scrolling(home());
            case PARTY -> scrolling(party());
            case MAP -> scrolling(map());
            case BAG -> page.addView(bag());
            case BOXES -> scrolling(boxes());
            case MORE -> scrolling(more());
            case GUIDE -> scrolling(guide());
            case NUZLOCKE -> scrolling(nuzlocke());
            case BATTLE -> scrolling(battle());
            case DEX -> {
                if (wildOf > 0) scrolling(wildPage(wildOf));
                else page.addView(dex());
            }
        }
        if (scroll != null && scrollY > 0) scroll.post(() -> { if (scroll != null) scroll.scrollTo(0, scrollY); });
        if (dexList != null && dexFirst > 0) dexList.setSelectionFromTop(dexFirst, dexTop);
    }

    private void scrolling(View content) {
        scroll = new ScrollView(getContext());
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        // A soft edge says there is more below, where a hard cut looks broken.
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(20));
        scroll.addView(content);
        page.addView(scroll);
    }

    /** The height a page has, or a guess before the first layout. */
    private int room() { return page.getHeight() > 0 ? page.getHeight() : dp(230); }

    /** Whether the page is too low for the usual layout, as it is when docked. */
    private boolean low() { return room() < dp(215); }

    // --- home: the party, the map and the trainer at a glance ---

    private View home() {
        boolean low = low();
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        LinearLayout left = column(), right = column();
        row.addView(left, weighted(0, low ? 1.7f : 1));
        row.addView(right, weighted(dp(10), 1));
        List<GameInfo.Member> members = team.members();
        if (members.isEmpty()) left.addView(message(team.problem() == null ? "No team yet." : team.problem()));
        // A low page shows the party two across, so all six still fit without scrolling.
        int across = low ? 2 : 1, rows = Math.max(3, (members.size() + across - 1) / across), gap = dp(6);
        int height = Math.max(dp(34), Math.min(dp(56), (room() - gap * (rows - 1)) / rows));
        for (int i = 0; i < members.size(); i += across) {
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            for (int j = i; j < i + across; ++j) {
                View cell = j < members.size() ? homeMember(members.get(j), height) : new android.widget.Space(getContext());
                line.addView(cell, sizedWeighted(j == i ? 0 : gap, height));
            }
            left.addView(line, spaced(i == 0 ? 0 : gap));
        }

        GameInfo.Trainer trainer = team.trainer();
        if (trainer != null && trainer.map() != null) {
            LinearLayout mapCard = card(CARD);
            mapCard.setPadding(dp(6), dp(6), dp(6), dp(6));
            mapCard.addView(new RegionMap(getContext(), trainer.map()));
            mapCard.setOnClickListener(v -> open(Tab.MAP));
            right.addView(mapCard);
        }
        if (trainer != null) {
            LinearLayout card = card(CARD);
            card.setPadding(dp(12), dp(8), dp(12), dp(8));
            LinearLayout top = new LinearLayout(getContext());
            top.setOrientation(HORIZONTAL);
            TextView name = text(trainer.name() == null ? "Trainer" : plain(trainer.name()), low ? 13 : 15, GOLD, true);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            top.addView(name, weighted(0, 1));
            GameInfo.Dex dex = team.dex();
            if (dex != null) top.addView(text("Dex " + dex.caught().cardinality(), low ? 12 : 13, MUTED, true));
            card.addView(top);
            if (trainer.badges() >= 0 && (!low || room() >= dp(180))) card.addView(new Badges(getContext(), trainer), spaced(dp(6)));
            right.addView(card, spaced(right.getChildCount() == 0 ? 0 : low ? gap : dp(10)));
        }
        return row;
    }

    /** One of the party on Home: the icon, name, level and HP in a row [height] high. */
    private View homeMember(GameInfo.Member member, int height) {
        LinearLayout line = card(CARD);
        line.setOrientation(HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(dp(6), 0, dp(10), 0);
        int icon = Math.min(dp(40), height - dp(4));
        line.addView(new Sprite(getContext(), member.icon(), member.hp() > 0 || member.egg(), 0), new LayoutParams(icon, icon));
        LinearLayout words = column();
        TextView name = text(member.egg() ? "Egg" : plain(member.nickname()), 12, INK, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setIncludeFontPadding(false);
        words.addView(name);
        if (!member.egg()) {
            LinearLayout under = new LinearLayout(getContext());
            under.setOrientation(HORIZONTAL);
            under.setGravity(Gravity.CENTER_VERTICAL);
            TextView level = text("Lv " + member.level(), 11, MUTED, false);
            level.setSingleLine(true);
            level.setIncludeFontPadding(false);
            under.addView(level);
            under.addView(new HpBar(getContext(), member.hp(), member.maxHp()), sizedWeighted(dp(6), dp(6)));
            words.addView(under, spaced(dp(3)));
        }
        line.addView(words, weighted(dp(6), 1));
        line.setOnClickListener(v -> showDetail(member, Tab.HOME));
        return line;
    }

    // --- the party ---

    private View party() {
        LinearLayout column = column();
        List<GameInfo.Member> members = team.members();
        if (members.isEmpty()) {
            column.addView(message(team.problem() == null ? "No team yet." : team.problem()));
            return column;
        }
        for (int row = 0; row * 2 < members.size(); ++row) {
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            for (int col = 0; col < 2; ++col) {
                int index = row * 2 + col;
                View cell = index < members.size() ? memberCard(members.get(index), index == 0)
                        : new android.widget.Space(getContext());
                line.addView(cell, weighted(col == 0 ? 0 : dp(10), 1));
            }
            column.addView(line, spaced(row == 0 ? 0 : dp(10)));
        }
        return column;
    }

    private View memberCard(GameInfo.Member member, boolean lead) {
        boolean fainted = !member.egg() && member.hp() == 0;
        LinearLayout card = card(fainted ? 0xff2a2830 : CARD);
        if (lead && !fainted) ((GradientDrawable) card.getBackground()).setStroke(dp(2), ACCENT);
        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(new Sprite(getContext(), member.icon(), !fainted, discColour(member)), new LayoutParams(dp(46), dp(46)));
        LinearLayout names = column();
        LinearLayout nameLine = new LinearLayout(getContext());
        nameLine.setOrientation(HORIZONTAL);
        TextView name = text(plain(member.nickname()), 15, fainted ? MUTED : INK, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        nameLine.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        if (member.gender() != null) nameLine.addView(text(member.gender(), 15, member.gender().equals("♀") ? FEMALE : MALE, true));
        names.addView(nameLine);
        LinearLayout tags = new LinearLayout(getContext());
        tags.setOrientation(HORIZONTAL);
        tags.addView(chip(member.egg() ? "Egg" : "Lv " + member.level(), CARD_HI, INK));
        String status = fainted ? "FNT" : shortStatus(member.status());
        if (status != null) tags.addView(chip(status, statusColour(status), Color.WHITE));
        if (run.on() && run.lost(member)) tags.addView(chip("Lost", 0xff55505f, Color.WHITE));
        names.addView(tags, spaced(dp(3)));
        top.addView(names, weighted(dp(8), 1));
        card.addView(top);
        if (!member.egg()) {
            card.addView(new HpBar(getContext(), member.hp(), member.maxHp()), sized(-1, dp(8), dp(8)));
            TextView numbers = text(member.hp() + " / " + member.maxHp(), 12, MUTED, false);
            numbers.setGravity(Gravity.END);
            card.addView(numbers, spaced(dp(2)));
        }
        card.setOnClickListener(v -> showDetail(member, Tab.PARTY));
        card.setContentDescription(member.nickname() + ", level " + member.level() + ", HP " + member.hp() + " of " + member.maxHp());
        return card;
    }

    private void showDetail(GameInfo.Member member, Tab from) {
        detail = member;
        detailFrom = from;
        render(false);
    }

    private View details(GameInfo.Member member) {
        LinearLayout column = column();
        LinearLayout card = card(CARD);
        LinearLayout head = new LinearLayout(getContext());
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(new Sprite(getContext(), member.icon(), member.hp() > 0 || member.egg(), discColour(member)),
                new LayoutParams(dp(84), dp(84)));
        LinearLayout names = column();
        names.addView(text(plain(member.nickname()) + (member.gender() == null ? "" : " " + member.gender()), 20, INK, true));
        String line = member.egg() ? "Egg" : member.level() > 0 ? "Lv " + member.level() : "";
        if (!member.nickname().equals(member.species())) line += (line.isEmpty() ? "" : "  ·  ") + plain(member.species());
        if (!line.isEmpty()) names.addView(text(line, 14, MUTED, false), spaced(dp(2)));
        LinearLayout chips = new LinearLayout(getContext());
        chips.setOrientation(HORIZONTAL);
        if (!member.egg()) for (String type : member.types()) chips.addView(chip(type, colour(type), Color.WHITE));
        String status = !member.egg() && member.hp() == 0 && member.maxHp() > 0 ? "FNT" : shortStatus(member.status());
        if (status != null) chips.addView(chip(status, statusColour(status), Color.WHITE));
        if (chips.getChildCount() > 0) names.addView(chips, spaced(dp(6)));
        head.addView(names, weighted(dp(12), 1));
        card.addView(head);
        if (!member.egg() && member.maxHp() > 0) {
            LinearLayout hp = new LinearLayout(getContext());
            hp.setOrientation(HORIZONTAL);
            hp.setGravity(Gravity.CENTER_VERTICAL);
            hp.addView(text("HP", 13, GOLD, true));
            hp.addView(new HpBar(getContext(), member.hp(), member.maxHp()), sizedWeighted(dp(8), dp(9)));
            LayoutParams numbersAt = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            numbersAt.leftMargin = dp(8);
            hp.addView(text(member.hp() + " / " + member.maxHp(), 13, INK, false), numbersAt);
            card.addView(hp, spaced(dp(12)));
        }
        column.addView(card);

        if (!member.egg() && !member.moves().isEmpty()) {
            LinearLayout moves = card(CARD);
            moves.addView(text("Moves", 13, MUTED, true));
            List<GameInfo.Move> known = member.moves();
            for (int i = 0; i < known.size(); i += 2) {
                LinearLayout pair = new LinearLayout(getContext());
                pair.setOrientation(HORIZONTAL);
                for (int j = i; j < i + 2; ++j) {
                    View cell = j < known.size() ? move(known.get(j)) : new android.widget.Space(getContext());
                    pair.addView(cell, weighted(j == i ? 0 : dp(8), 1));
                }
                moves.addView(pair, spaced(dp(8)));
            }
            column.addView(moves, spaced(dp(10)));
        }

        TextView back = tabButton("Back", CARD_HI, INK);
        back.setOnClickListener(v -> {
            detail = null;
            tab = detailFrom == null ? Tab.PARTY : detailFrom;
            render(false);
        });
        column.addView(back, sized(-1, dp(44), dp(8)));
        return column;
    }

    /** A move: its name, and the PP left, yellow at a quarter or less and red when spent. */
    private View move(GameInfo.Move known) {
        LinearLayout cell = card(CARD_HI);
        cell.setPadding(dp(10), dp(8), dp(10), dp(8));
        TextView name = text(plain(known.name()), 14, INK, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        cell.addView(name);
        int left = known.pp(), most = known.maxPp();
        if (left >= 0) {
            int ink = left == 0 ? RED : most > 0 && left * 4 <= most ? YELLOW : MUTED;
            TextView pp = text(most > 0 ? "PP " + left + " / " + most : "PP " + left, 12, ink, false);
            pp.setGravity(Gravity.END);
            cell.addView(pp, spaced(dp(2)));
        }
        return cell;
    }

    // --- the map and the trainer ---

    private View map() {
        LinearLayout column = column();
        GameInfo.Trainer trainer = team.trainer();
        if (trainer == null) {
            column.addView(message("Where you are is not read in this game yet."));
            return column;
        }
        LinearLayout card = card(CARD);
        card.setPadding(dp(8), dp(10), dp(8), dp(8));
        TextView title = text(trainer.location() == null ? "Somewhere" : plain(trainer.location()), 17, INK, true);
        title.setGravity(Gravity.CENTER);
        card.addView(title);
        if (trainer.map() != null) card.addView(new RegionMap(getContext(), trainer.map()), spaced(dp(8)));
        column.addView(card);
        View wild = wildHere(trainer.location());
        if (wild != null) column.addView(wild, spaced(dp(10)));
        column.addView(trainerCard(trainer), spaced(dp(10)));
        return column;
    }

    private View trainerCard(GameInfo.Trainer trainer) {
        LinearLayout card = card(CARD);
        card.addView(text(trainer.name() == null ? "Trainer" : plain(trainer.name()), 18, GOLD, true));
        if (trainer.badges() >= 0) {
            card.addView(text("Badges  " + trainer.badges() + " / " + trainer.badgeTotal(), 13, MUTED, true), spaced(dp(10)));
            card.addView(new Badges(getContext(), trainer), spaced(dp(6)));
        }
        if (trainer.money() >= 0) card.addView(pair("Money", "$" + String.format(Locale.US, "%,d", trainer.money())), spaced(dp(10)));
        if (trainer.playTime() != null) card.addView(pair("Time", trainer.playTime()), spaced(dp(6)));
        GameInfo.Dex dex = team.dex();
        if (dex != null) card.addView(pair("Dex", dex.caught().cardinality() + " caught, " + dex.seen().cardinality() + " seen"), spaced(dp(6)));
        return card;
    }

    // --- the bag ---

    private View bag() {
        List<GameInfo.Pocket> pockets = team.bag();
        if (pockets == null) return message(waiting ? "Reading the bag…" : "EOS can't read the bag in this game yet.");
        if (pockets.isEmpty()) return message("The bag is empty.");
        pocket = Math.max(0, Math.min(pocket, pockets.size() - 1));
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        LinearLayout names = column();
        ScrollView nameScroll = new ScrollView(getContext());
        nameScroll.setVerticalScrollBarEnabled(false);
        nameScroll.addView(names);
        row.addView(nameScroll, new LayoutParams(dp(112), -1));
        for (int i = 0; i < pockets.size(); ++i) {
            int index = i;
            boolean picked = i == pocket;
            GameInfo.Pocket each = pockets.get(i);
            TextView button = tabButton(each.name(), picked ? ACCENT : CARD, picked ? ON_ACCENT : INK);
            button.setGravity(Gravity.CENTER_VERTICAL);
            button.setSingleLine(false);
            button.setPadding(dp(10), dp(8), dp(8), dp(8));
            button.setOnClickListener(v -> {
                pocket = index;
                render(false);
            });
            names.addView(button, spaced(i == 0 ? 0 : dp(6)));
        }
        LinearLayout list = card(CARD);
        List<GameInfo.Item> items = pockets.get(pocket).items();
        if (items.isEmpty()) list.addView(text("Nothing here.", 14, MUTED, false));
        for (int i = 0; i < items.size(); ++i) {
            GameInfo.Item item = items.get(i);
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, dp(7), 0, dp(7));
            TextView name = text(plain(item.name()), 15, INK, false);
            line.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            line.addView(text("× " + item.count(), 15, GOLD, true));
            list.addView(line);
            if (i + 1 < items.size()) list.addView(rule());
        }
        scroll = new ScrollView(getContext());
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(list);
        row.addView(scroll, weighted(dp(8), 1));
        return row;
    }

    // --- the dex ---

    private View dex() {
        GameInfo.Dex dex = team.dex();
        if (dex == null) return message(waiting ? "Reading the dex…" : "EOS can't read the dex in this game yet.");
        // Filters down the left and the list down the right, so the list keeps the page's full height.
        LinearLayout split = new LinearLayout(getContext());
        split.setOrientation(HORIZONTAL);
        LinearLayout filters = column();
        int total = regional && dex.regional() != null ? dex.regional().length : dex.total(), caughtCount = 0, seenCount = 0;
        for (int i = 0; i < total; ++i) {
            int national = regional && dex.regional() != null ? dex.regional()[i] : i + 1;
            if (dex.caught().get(national)) ++caughtCount;
            else if (dex.seen().get(national)) ++seenCount;
        }
        int[] counts = {total, caughtCount, seenCount, total - caughtCount - seenCount};
        String[] names = {"All", "Caught", "Seen", "Missing"};
        int tall = Math.max(dp(26), Math.min(dp(44), (room() - dp(6) * 4) / 5));
        for (int i = 0; i < names.length; ++i) {
            String each = names[i];
            boolean picked = each.equals(dexFilter);
            LinearLayout button = new LinearLayout(getContext());
            button.setGravity(Gravity.CENTER_VERTICAL);
            button.setPadding(dp(12), 0, dp(12), 0);
            button.setBackground(Ui.clickable(getContext(), picked ? ACCENT : CARD, 10));
            button.setFocusable(true);
            button.addView(text(each, 13, picked ? ON_ACCENT : INK, true), weighted(0, 1));
            button.addView(text(String.valueOf(counts[i]), 13, picked ? ON_ACCENT : MUTED, false));
            button.setOnClickListener(v -> {
                dexFilter = each;
                render(false);
            });
            filters.addView(button, sized(-1, tall, i == 0 ? 0 : dp(6)));
        }
        if (dex.regional() != null) {
            TextView order = tabButton(regional ? "Regional" : "National", CARD_HI, GOLD);
            order.setOnClickListener(v -> {
                regional = !regional;
                render(false);
            });
            filters.addView(order, sized(-1, tall, dp(6)));
        }
        split.addView(filters, weighted(0, 1));

        List<int[]> rows = new ArrayList<>(); // {position number, national number}
        int[] order = regional && dex.regional() != null ? dex.regional() : null;
        int count = order != null ? order.length : dex.total();
        for (int i = 0; i < count; ++i) {
            int national = order != null ? order[i] : i + 1;
            boolean caught = dex.caught().get(national), seen = caught || dex.seen().get(national);
            boolean keep = switch (dexFilter) {
                case "Caught" -> caught;
                case "Seen" -> seen && !caught;
                case "Missing" -> !seen;
                default -> true;
            };
            if (keep) rows.add(new int[]{order != null ? i + 1 : national, national});
        }
        dexList = new ListView(getContext());
        dexList.setDivider(null);
        dexList.setVerticalScrollBarEnabled(false);
        dexList.setBackground(Ui.rounded(getContext(), CARD, 12));
        dexList.setAdapter(new DexRows(dex, rows));
        dexList.setOnItemClickListener((list, row, position, id) -> {
            wildBackFirst = dexList.getFirstVisiblePosition();
            View top = dexList.getChildAt(0);
            wildBackTop = top == null ? 0 : top.getTop();
            wildOf = (int) id;
            render(false);
        });
        split.addView(dexList, filling(dp(10), 2));
        return split;
    }

    // --- where the wild ones are ---

    /** Where one species is found in the wild, place by place, with a way back to the dex. */
    private View wildPage(int national) {
        LinearLayout column = column();
        TextView back = tabButton("◀  Dex", CARD, INK);
        back.setOnClickListener(v -> {
            wildOf = 0;
            render(false);
            if (dexList != null) dexList.setSelectionFromTop(wildBackFirst, wildBackTop);
        });
        column.addView(back, sized(-1, dp(40), 0));
        GameInfo.Dex dex = team.dex();
        LinearLayout head = card(CARD);
        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        DexIcon icon = new DexIcon(getContext());
        icon.show(national);
        top.addView(icon, new LayoutParams(dp(48), dp(48)));
        String name = plain(GameInfo.name(dex == null ? null : dex.names(), national, "#" + national));
        top.addView(text(name, 20, INK, true), weighted(dp(10), 1));
        head.addView(top);
        column.addView(head, spaced(dp(10)));
        java.util.Map<String, List<GameInfo.Wild>> places = new java.util.LinkedHashMap<>();
        for (GameInfo.Wild each : info.wild()) {
            if (each.national() == national) places.computeIfAbsent(plain(each.place()), k -> new ArrayList<>()).add(each);
        }
        if (places.isEmpty()) {
            column.addView(message(info.wild().isEmpty()
                    ? "EOS can't read where the wild ones are in this game yet."
                    : "Not found in the wild in this game: it may come from a gift, a trade, an evolution or an event."),
                    spaced(dp(10)));
            return column;
        }
        LinearLayout list = card(CARD);
        list.addView(text("Found in the wild", 13, MUTED, true));
        boolean first = true;
        for (java.util.Map.Entry<String, List<GameInfo.Wild>> place : places.entrySet()) {
            if (!first) list.addView(rule(), spaced(dp(8)));
            first = false;
            list.addView(text(place.getKey(), 16, GOLD, true), spaced(dp(8)));
            for (GameInfo.Wild each : merged(place.getValue())) {
                list.addView(wildLine(each.method() + (each.someTimes() ? " (some times of day)" : ""), each), spaced(dp(4)));
            }
        }
        column.addView(list, spaced(dp(10)));
        return column;
    }

    /** The wild ones at [place], for the map and the guide; null when none are known there. */
    private View wildHere(String place) {
        if (place == null) return null;
        List<GameInfo.Wild> here = new ArrayList<>();
        for (GameInfo.Wild each : info.wild()) if (each.place().equalsIgnoreCase(place)) here.add(each);
        if (here.isEmpty()) return null;
        LinearLayout card = card(CARD);
        card.addView(text("Wild Pokémon here", 13, MUTED, true));
        String method = null;
        for (GameInfo.Wild each : merged(here)) {
            String heading = each.method() + (each.someTimes() ? " · some times of day" : "");
            if (!heading.equals(method)) {
                method = heading;
                card.addView(text(heading, 13, GOLD, true), spaced(dp(8)));
            }
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            DexIcon icon = new DexIcon(getContext());
            if (each.national() > 0) icon.show(each.national());
            line.addView(icon, new LayoutParams(dp(30), dp(30)));
            TextView name = text(plain(each.species()), 15, INK, false);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(name, weighted(dp(8), 1));
            line.addView(text(levels(each) + "   " + each.chance() + "%", 13, MUTED, false));
            if (each.national() > 0 && team.dex() != null) {
                line.setBackground(Ui.clickable(getContext(), CARD, 8));
                line.setOnClickListener(v -> {
                    open(Tab.DEX);
                    wildBackFirst = 0;
                    wildBackTop = 0;
                    wildOf = each.national();
                    render(false);
                });
            }
            card.addView(line, spaced(dp(2)));
        }
        return card;
    }

    private View wildLine(String how, GameInfo.Wild each) {
        LinearLayout line = new LinearLayout(getContext());
        line.setOrientation(HORIZONTAL);
        line.addView(text(how, 14, INK, false), weighted(0, 1));
        line.addView(text(levels(each) + "   " + each.chance() + "%", 14, MUTED, false));
        return line;
    }

    private static String levels(GameInfo.Wild each) {
        return each.low() == each.high() ? "Lv " + each.low() : "Lv " + each.low() + "–" + each.high();
    }

    /**
     * The same species met the same way in more than one map of a place (a cave's floors, or two sections
     * with one name) as one line: the widest levels and the best chance. In the game's order, by method.
     */
    private static List<GameInfo.Wild> merged(List<GameInfo.Wild> all) {
        java.util.Map<String, GameInfo.Wild> out = new java.util.LinkedHashMap<>();
        for (GameInfo.Wild each : all) {
            String key = each.method() + "|" + each.someTimes() + "|" + each.species();
            GameInfo.Wild was = out.get(key);
            out.put(key, was == null ? each : new GameInfo.Wild(was.place(), was.method(), was.species(), was.national(),
                    Math.min(was.low(), each.low()), Math.max(was.high(), each.high()),
                    Math.max(was.chance(), each.chance()), was.someTimes()));
        }
        List<GameInfo.Wild> sorted = new ArrayList<>(out.values());
        java.util.List<String> methods = java.util.Arrays.asList(Gen3Data.WILD_METHODS);
        sorted.sort(java.util.Comparator.comparingInt((GameInfo.Wild w) -> methods.indexOf(w.method()) * 2 + (w.someTimes() ? 1 : 0))
                .thenComparing((a, b) -> b.chance() - a.chance()));
        return sorted;
    }

    private final class DexRows extends BaseAdapter {
        private final GameInfo.Dex dex;
        private final List<int[]> rows;

        DexRows(GameInfo.Dex dex, List<int[]> rows) {
            this.dex = dex;
            this.rows = rows;
        }

        @Override public int getCount() { return rows.size(); }

        @Override public Object getItem(int position) { return rows.get(position); }

        @Override public long getItemId(int position) { return rows.get(position)[1]; }

        @Override public View getView(int position, View reuse, ViewGroup parent) {
            int number = rows.get(position)[0], national = rows.get(position)[1];
            boolean caught = dex.caught().get(national), seen = caught || dex.seen().get(national);
            LinearLayout line = reuse instanceof LinearLayout given ? given : new LinearLayout(getContext());
            line.removeAllViews();
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(10), dp(2), dp(12), dp(2));
            line.setMinimumHeight(dp(38));
            View mark = new Dot(getContext(), caught ? ACCENT : seen ? MUTED : LINE);
            line.addView(mark, new LayoutParams(dp(10), dp(10)));
            DexIcon icon = new DexIcon(getContext());
            icon.show(national);
            icon.setAlpha(seen ? 1 : .3f);
            LayoutParams iconAt = new LayoutParams(dp(34), dp(34));
            iconAt.leftMargin = dp(8);
            line.addView(icon, iconAt);
            TextView no = text(String.format(Locale.US, "%03d", number), 13, MUTED, false);
            LayoutParams noAt = new LayoutParams(dp(40), LayoutParams.WRAP_CONTENT);
            noAt.leftMargin = dp(8);
            line.addView(no, noAt);
            String name = plain(GameInfo.name(dex.names(), national, "#" + national));
            TextView words = text(name, 15, seen ? INK : MUTED, caught);
            words.setSingleLine(true);
            words.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(words, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            line.addView(text(caught ? "Caught" : seen ? "Seen" : "", 12, caught ? GOLD : MUTED, false));
            return line;
        }
    }

    /** A species icon for the dex list, cut from the ROM in the background the first time it is shown. */
    private final class DexIcon extends View {
        private final Paint paint = new Paint();
        private final Rect place = new Rect();
        private int national;

        DexIcon(Context context) {
            super(context);
            paint.setFilterBitmap(false);
        }

        void show(int species) {
            national = species;
            if (dexIcons.containsKey(species)) return;
            dexIcons.put(species, null);
            ICONS.execute(() -> {
                Bitmap made = null;
                try {
                    GameInfo.Icon icon = info.speciesIcon(species);
                    if (icon != null) made = cropped(icon).get(0);
                } catch (RuntimeException error) {
                    Logs.w("Could not cut a dex icon", error);
                }
                Bitmap result = made;
                main.post(() -> {
                    dexIcons.put(species, result);
                    if (national == species) invalidate();
                    if (dexList != null) dexList.invalidateViews();
                });
            });
        }

        @Override protected void onDraw(Canvas canvas) {
            Bitmap bitmap = national > 0 ? dexIcons.get(national) : null;
            if (bitmap == null) return;
            place.set(0, 0, getWidth(), getHeight());
            canvas.drawBitmap(bitmap, null, place, paint);
        }
    }

    // --- the PC boxes ---

    private View boxes() {
        List<GameInfo.Box> all = team.boxes();
        if (all == null) return message(waiting ? "Reading the boxes…" : "EOS can't read the boxes in this game yet.");
        if (all.isEmpty()) return message("No boxes found.");
        box = Math.max(0, Math.min(box, all.size() - 1));
        GameInfo.Box open = all.get(box);
        LinearLayout column = column();
        LinearLayout pick = new LinearLayout(getContext());
        pick.setOrientation(HORIZONTAL);
        int bar = dp(low() ? 32 : 40);
        pick.setGravity(Gravity.CENTER_VERTICAL);
        TextView previous = tabButton("◀", CARD, INK), next = tabButton("▶", CARD, INK);
        previous.setOnClickListener(v -> {
            box = (box + all.size() - 1) % all.size();
            render(false);
        });
        next.setOnClickListener(v -> {
            box = (box + 1) % all.size();
            render(false);
        });
        pick.addView(previous, new LayoutParams(dp(52), bar));
        TextView title = text(plain(open.name()) + "  ·  " + open.members().size(), 16, INK, true);
        title.setGravity(Gravity.CENTER);
        pick.addView(title, weighted(0, 1));
        pick.addView(next, new LayoutParams(dp(52), bar));
        column.addView(pick);

        LinearLayout grid = card(CARD);
        grid.setPadding(dp(6), dp(6), dp(6), dp(6));
        List<GameInfo.Member> members = open.members();
        // A low page lays a box of 30 out ten across, so the whole box is in view.
        int across = low() ? 10 : 6;
        int rows = Math.max(30 / across, (members.size() + across - 1) / across);
        int free = room() - bar - dp(10) - dp(12) - dp(4) * (rows - 1);
        int cellHeight = Math.max(dp(low() ? 22 : 28), Math.min(dp(56), free / rows));
        for (int r = 0; r < rows; ++r) {
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            for (int c = 0; c < across; ++c) {
                int index = r * across + c;
                View cell;
                if (index < members.size()) {
                    GameInfo.Member member = members.get(index);
                    Sprite sprite = new Sprite(getContext(), member.icon(), false, 0);
                    sprite.setBackground(Ui.clickable(getContext(), CARD_HI, 8));
                    sprite.setContentDescription(plain(member.nickname()));
                    sprite.setOnClickListener(v -> showDetail(member, Tab.BOXES));
                    cell = sprite;
                } else {
                    cell = new View(getContext());
                    cell.setBackground(Ui.rounded(getContext(), 0xff1d1a28, 8));
                }
                LayoutParams at = new LayoutParams(0, cellHeight, 1);
                if (c > 0) at.leftMargin = dp(4);
                line.addView(cell, at);
            }
            grid.addView(line, spaced(r == 0 ? 0 : dp(4)));
        }
        column.addView(grid, spaced(dp(10)));
        return column;
    }

    // --- the battle ---

    private View battle() {
        GameInfo.Battle battle = team.battle();
        LinearLayout column = column();
        if (battle == null) {
            column.addView(message("Not in a battle."));
            return column;
        }
        TextView kind = text(battle.wild() ? "Wild battle" : "Trainer battle", 13, BATTLE_RED, true);
        column.addView(kind);
        for (GameInfo.Member foe : battle.foes()) {
            LinearLayout card = card(CARD);
            ((GradientDrawable) card.getBackground()).setStroke(dp(2), BATTLE_RED);
            LinearLayout head = new LinearLayout(getContext());
            head.setOrientation(HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(new Sprite(getContext(), foe.icon(), foe.hp() > 0, discColour(foe)), new LayoutParams(dp(64), dp(64)));
            LinearLayout words = column();
            words.addView(text(plain(foe.nickname()) + (foe.gender() == null ? "" : " " + foe.gender()), 18, INK, true));
            words.addView(text("Lv " + foe.level(), 13, MUTED, false), spaced(dp(2)));
            LinearLayout chips = new LinearLayout(getContext());
            chips.setOrientation(HORIZONTAL);
            for (String type : foe.types()) chips.addView(chip(type, colour(type), Color.WHITE));
            String status = shortStatus(foe.status());
            if (status != null) chips.addView(chip(status, statusColour(status), Color.WHITE));
            if (chips.getChildCount() > 0) words.addView(chips, spaced(dp(4)));
            head.addView(words, weighted(dp(10), 1));
            card.addView(head);
            if (foe.maxHp() > 0) {
                card.addView(new HpBar(getContext(), foe.hp(), foe.maxHp()), sized(-1, dp(9), dp(10)));
                int percent = Math.round(100f * foe.hp() / foe.maxHp());
                TextView numbers = text(foe.hp() + " / " + foe.maxHp() + "  (" + percent + "%)", 12, MUTED, false);
                numbers.setGravity(Gravity.END);
                card.addView(numbers, spaced(dp(2)));
            }
            if (!foe.moves().isEmpty()) {
                List<GameInfo.Move> known = foe.moves();
                for (int i = 0; i < known.size(); i += 2) {
                    LinearLayout pair = new LinearLayout(getContext());
                    pair.setOrientation(HORIZONTAL);
                    for (int j = i; j < i + 2; ++j) {
                        View cell = j < known.size() ? move(known.get(j)) : new android.widget.Space(getContext());
                        pair.addView(cell, weighted(j == i ? 0 : dp(8), 1));
                    }
                    card.addView(pair, spaced(dp(8)));
                }
            }
            column.addView(card, spaced(dp(10)));
        }
        if (!team.members().isEmpty()) {
            column.addView(text("Your team", 13, MUTED, true), spaced(dp(12)));
            column.addView(party(), spaced(dp(6)));
        }
        return column;
    }

    // --- more: the boxes, the guide and the challenge run ---

    private View more() {
        LinearLayout column = column();
        column.addView(moreCard("Boxes", "Every PC box, with each member's details", Tab.BOXES));
        column.addView(moreCard("Guide", "The gym leaders and the league ahead, and the wild ones where you are", Tab.GUIDE), spaced(dp(10)));
        column.addView(moreCard("Nuzlocke", run.on() ? "Run on: " + run.encounters().size() + " areas, "
                + run.fallen().size() + " lost" : "Track a challenge run: one catch per area, fainted is gone", Tab.NUZLOCKE), spaced(dp(8)));
        return column;
    }

    private View moreCard(String title, String line, Tab target) {
        LinearLayout card = card(CARD);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.addView(text(title, 17, INK, true));
        TextView words = text(line, 13, MUTED, false);
        card.addView(words, spaced(dp(4)));
        card.setBackground(Ui.clickable(getContext(), CARD, 12));
        card.setOnClickListener(v -> open(target));
        return card;
    }

    // --- the guide ---

    private View guide() {
        GameInfo.Guide guide = team.guide();
        LinearLayout column = column();
        GameInfo.Trainer trainer = team.trainer();
        View wild = wildHere(trainer == null ? null : trainer.location());
        if (guide == null || guide.bosses().isEmpty()) {
            if (wild != null) {
                TextView where = text(plain(trainer.location()), 17, INK, true);
                column.addView(where);
                column.addView(wild, spaced(dp(8)));
            }
            column.addView(message(waiting ? "Reading the guide…" : "EOS can't read the bosses in this game yet."),
                    spaced(wild == null ? 0 : dp(10)));
            return column;
        }
        int shown = bossOpen >= 0 && bossOpen < guide.bosses().size() ? bossOpen : guide.next();
        if (shown >= 0) {
            GameInfo.Boss boss = guide.bosses().get(shown);
            column.addView(bossCard(boss, shown == guide.next()));
        } else {
            column.addView(message("Every leader and the league are beaten. Well done!"));
        }
        LinearLayout list = card(CARD);
        list.addView(text("The road", 13, MUTED, true));
        for (int i = 0; i < guide.bosses().size(); ++i) {
            GameInfo.Boss boss = guide.bosses().get(i);
            int index = i;
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, dp(8), 0, dp(8));
            int ink = boss.beaten() ? MUTED : i == guide.next() ? GOLD : INK;
            line.addView(text(boss.beaten() ? "✓" : i == guide.next() ? "▶" : "·", 15, ink, true), new LayoutParams(dp(24), LayoutParams.WRAP_CONTENT));
            String who = boss.title() + (boss.name() == null ? "" : "  ·  " + plain(boss.name()));
            TextView name = text(who, 15, ink, i == guide.next());
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(name, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            int cap = levelCap(boss);
            if (cap > 0) line.addView(text("Lv " + cap, 13, MUTED, false));
            line.setOnClickListener(v -> {
                bossOpen = index == guide.next() ? -1 : index;
                render(false);
            });
            line.setBackground(Ui.clickable(getContext(), index == shown ? CARD_HI : CARD, 8));
            list.addView(line);
        }
        column.addView(list, spaced(dp(10)));
        if (wild != null) column.addView(wild, spaced(dp(10)));
        return column;
    }

    private View bossCard(GameInfo.Boss boss, boolean next) {
        LinearLayout card = card(CARD);
        ((GradientDrawable) card.getBackground()).setStroke(dp(2), next ? GOLD : LINE);
        card.addView(text(next ? "Next: " + boss.title() : boss.title(), 13, next ? GOLD : MUTED, true));
        card.addView(text(boss.name() == null ? boss.title() : plain(boss.name()), 20, INK, true), spaced(dp(4)));
        String where = boss.place() == null ? "" : plain(boss.place());
        int cap = levelCap(boss);
        if (cap > 0) where += (where.isEmpty() ? "" : "  ·  ") + "Level cap " + cap;
        if (boss.beaten()) where += (where.isEmpty() ? "" : "  ·  ") + "Beaten";
        if (!where.isEmpty()) card.addView(text(where, 13, MUTED, false), spaced(dp(2)));
        for (GameInfo.Member member : boss.team()) {
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(new Sprite(getContext(), member.icon(), true, discColour(member)), new LayoutParams(dp(44), dp(44)));
            LinearLayout words = column();
            LinearLayout top = new LinearLayout(getContext());
            top.setOrientation(HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.addView(text(plain(member.species()), 15, INK, true));
            LayoutParams levelAt = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            levelAt.leftMargin = dp(8);
            top.addView(text("Lv " + member.level(), 13, MUTED, false), levelAt);
            words.addView(top);
            LinearLayout chips = new LinearLayout(getContext());
            chips.setOrientation(HORIZONTAL);
            for (String type : member.types()) chips.addView(chip(type, colour(type), Color.WHITE));
            if (chips.getChildCount() > 0) words.addView(chips, spaced(dp(3)));
            if (!member.moves().isEmpty()) {
                List<String> names = new ArrayList<>();
                for (GameInfo.Move move : member.moves()) names.add(plain(move.name()));
                TextView moves = text(TextUtils.join(" · ", names), 12, MUTED, false);
                words.addView(moves, spaced(dp(3)));
            }
            line.addView(words, weighted(dp(10), 1));
            card.addView(line, spaced(dp(10)));
        }
        return card;
    }

    private static int levelCap(GameInfo.Boss boss) {
        int cap = 0;
        for (GameInfo.Member member : boss.team()) cap = Math.max(cap, member.level());
        return cap;
    }

    // --- the challenge run ---

    private View nuzlocke() {
        LinearLayout column = column();
        if (!run.on()) {
            LinearLayout card = card(CARD);
            card.addView(text("Nuzlocke", 20, INK, true));
            TextView rules = text("A challenge run, tracked for you as you play:\n\n"
                    + "•  Only the first wild encounter in each area counts.\n"
                    + "•  A member that faints is lost: box it for good.\n"
                    + "•  Stay at or under the next leader's level cap.\n\n"
                    + "EOS notes each area's first encounter, whether you caught it, and who fainted. "
                    + "Tap an entry to correct it.", 14, MUTED, false);
            rules.setLineSpacing(0, 1.15f);
            card.addView(rules, spaced(dp(8)));
            TextView start = tabButton("Start a run", ACCENT, ON_ACCENT);
            start.setOnClickListener(v -> {
                run.start();
                render(false);
            });
            card.addView(start, sized(-1, dp(44), dp(14)));
            column.addView(card);
            return column;
        }

        // The level cap and anyone over it.
        GameInfo.Guide guide = team.guide();
        int cap = guide != null && guide.next() >= 0 ? levelCap(guide.bosses().get(guide.next())) : 0;
        LinearLayout status = card(CARD);
        status.setOrientation(HORIZONTAL);
        status.addView(stat("Areas", run.encounters().size()), weighted(0, 1));
        int caught = 0;
        for (NuzlockeRun.Encounter e : run.encounters()) if (e.outcome() == NuzlockeRun.Outcome.CAUGHT) ++caught;
        status.addView(stat("Caught", caught), weighted(dp(8), 1));
        status.addView(stat("Lost", run.fallen().size()), weighted(dp(8), 1));
        if (cap > 0) status.addView(stat("Level cap", cap), weighted(dp(8), 1));
        column.addView(status);
        if (cap > 0) {
            List<String> over = new ArrayList<>();
            for (GameInfo.Member m : team.members()) if (!m.egg() && m.level() > cap && !run.lost(m)) over.add(plain(m.nickname()));
            if (!over.isEmpty()) {
                LinearLayout warn = card(0xff3a2a2a);
                warn.addView(text("Over the cap: " + TextUtils.join(", ", over), 14, YELLOW, true));
                column.addView(warn, spaced(dp(10)));
            }
        }

        LinearLayout areas = card(CARD);
        areas.addView(text("Encounters", 13, MUTED, true));
        if (run.encounters().isEmpty()) areas.addView(text("None yet. Your first wild battle in each area is noted here.", 14, MUTED, false), spaced(dp(8)));
        for (NuzlockeRun.Encounter e : run.encounters()) {
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(4), dp(8), dp(4), dp(8));
            LinearLayout words = column();
            words.addView(text(plain(e.area()), 14, INK, true));
            String what = plain(e.species()) + (e.nickname() != null && !e.nickname().equals(e.species()) ? " (" + plain(e.nickname()) + ")" : "");
            words.addView(text(what, 13, MUTED, false), spaced(dp(2)));
            line.addView(words, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            String outcome = switch (e.outcome()) {
                case MET -> "Met";
                case CAUGHT -> "Caught";
                case MISSED -> "Missed";
            };
            int fill = e.outcome() == NuzlockeRun.Outcome.CAUGHT ? 0xff2f6b46 : e.outcome() == NuzlockeRun.Outcome.MISSED ? 0xff55505f : CARD_HI;
            line.addView(chip(outcome, fill, Color.WHITE));
            line.setBackground(Ui.clickable(getContext(), CARD, 8));
            line.setOnClickListener(v -> {
                run.cycle(e.area());
                render(true);
            });
            line.setOnLongClickListener(v -> {
                run.forgetEncounter(e.area());
                render(true);
                return true;
            });
            areas.addView(line);
        }
        column.addView(areas, spaced(dp(10)));

        LinearLayout lost = card(CARD);
        lost.addView(text("Lost", 13, MUTED, true));
        if (run.fallen().isEmpty()) lost.addView(text("No one yet.", 14, MUTED, false), spaced(dp(8)));
        for (NuzlockeRun.Fallen f : run.fallen()) {
            LinearLayout line = new LinearLayout(getContext());
            line.setOrientation(HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(4), dp(8), dp(4), dp(8));
            String who = plain(f.nickname()) + (f.nickname().equals(f.species()) ? "" : " · " + plain(f.species()));
            line.addView(text(who, 14, INK, false), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            line.addView(text((f.level() > 0 ? "Lv " + f.level() : "") + (f.area() == null ? "" : "  " + plain(f.area())), 12, MUTED, false));
            line.setBackground(Ui.clickable(getContext(), CARD, 8));
            line.setOnLongClickListener(v -> {
                run.revive(f.nickname(), f.species());
                render(true);
                return true;
            });
            lost.addView(line);
        }
        column.addView(lost, spaced(dp(10)));
        TextView help = text("Tap an encounter to change how it went; hold one to remove it. Hold a lost member to take it off the list.", 12, MUTED, false);
        column.addView(help, spaced(dp(10)));
        TextView end = tabButton("End the run", CARD_HI, RED);
        end.setOnClickListener(v -> new android.app.AlertDialog.Builder(getContext())
                .setTitle("End this run?")
                .setMessage("Its encounters and losses are cleared.")
                .setNegativeButton("Keep it", null)
                .setPositiveButton("End", (d, w) -> {
                    run.end();
                    render(false);
                }).show());
        column.addView(end, sized(-1, dp(44), dp(10)));
        return column;
    }

    // --- pieces ---

    private TextView text(String content, int size, int colour, boolean bold) {
        TextView view = Ui.text(getContext(), content, size, colour, bold);
        view.setIncludeFontPadding(false);
        return view;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        return column;
    }

    private LinearLayout card(int colour) {
        LinearLayout card = column();
        GradientDrawable shape = Ui.rounded(getContext(), colour, 12);
        card.setBackground(shape);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        return card;
    }

    private View message(String words) {
        LinearLayout card = card(CARD);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(16), dp(24), dp(16), dp(24));
        TextView text = text(words, 15, INK, false);
        text.setGravity(Gravity.CENTER);
        text.setLineSpacing(0, 1.2f);
        card.addView(text);
        FrameLayout holder = new FrameLayout(getContext());
        holder.addView(card, new FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        return holder;
    }

    private View pair(String name, String value) {
        LinearLayout line = new LinearLayout(getContext());
        line.setOrientation(HORIZONTAL);
        line.addView(text(name, 14, MUTED, false), new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        line.addView(text(value, 14, INK, true));
        return line;
    }

    private View stat(String name, int value) {
        LinearLayout box = column();
        box.setGravity(Gravity.CENTER);
        TextView number = text(String.valueOf(value), 20, GOLD, true);
        number.setGravity(Gravity.CENTER);
        box.addView(number, new LayoutParams(-1, LayoutParams.WRAP_CONTENT));
        TextView label = text(name, 12, MUTED, false);
        label.setGravity(Gravity.CENTER);
        box.addView(label, sized(-1, LayoutParams.WRAP_CONTENT, dp(2)));
        return box;
    }

    private TextView chip(String words, int fill, int ink) {
        TextView chip = text(words, 11, ink, true);
        chip.setBackground(Ui.rounded(getContext(), fill, 8));
        chip.setPadding(dp(7), dp(3), dp(7), dp(3));
        LayoutParams at = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        at.rightMargin = dp(4);
        chip.setLayoutParams(at);
        return chip;
    }

    private View rule() {
        View line = new View(getContext());
        line.setBackgroundColor(LINE);
        line.setLayoutParams(new LayoutParams(-1, Math.max(1, dp(1) / 2)));
        return line;
    }

    private int dp(float size) { return Ui.dp(getContext(), size); }

    private static LayoutParams weighted(int left, float weight) {
        LayoutParams at = new LayoutParams(0, LayoutParams.WRAP_CONTENT, weight);
        at.leftMargin = left;
        return at;
    }

    private static LayoutParams filling(int left, float weight) {
        LayoutParams at = new LayoutParams(0, LayoutParams.MATCH_PARENT, weight);
        at.leftMargin = left;
        return at;
    }

    private static LayoutParams sizedWeighted(int left, int height) {
        LayoutParams at = new LayoutParams(0, height, 1);
        at.leftMargin = left;
        return at;
    }

    private static LayoutParams spaced(int top) {
        LayoutParams at = new LayoutParams(-1, LayoutParams.WRAP_CONTENT);
        at.topMargin = top;
        return at;
    }

    private static LayoutParams sized(int width, int height, int top) {
        LayoutParams at = new LayoutParams(width, height);
        at.topMargin = top;
        return at;
    }

    private static int discColour(GameInfo.Member member) {
        return shade(member.types().isEmpty() ? CARD_HI : colour(member.types().get(0)), 0.45f);
    }

    /** What is on screen, so a refresh that changes nothing visible is skipped. */
    private static String signature(GameInfo.Team team) {
        StringBuilder out = new StringBuilder();
        out.append(team.problem()).append('|');
        for (GameInfo.Member m : team.members()) member(out, m);
        GameInfo.Trainer t = team.trainer();
        if (t != null) {
            out.append(t.name()).append(t.location()).append(t.badges())
                    .append(t.badgeArt() != null);
            if (t.map() != null) out.append(t.map().spotX()).append(',').append(t.map().spotY()).append(t.map().areaX())
                    .append(t.map().areaY()).append(t.map().width());
        }
        out.append('|');
        if (team.battle() != null) {
            out.append(team.battle().wild());
            for (GameInfo.Member m : team.battle().foes()) member(out, m);
        }
        out.append('|');
        if (team.bag() != null) {
            for (GameInfo.Pocket p : team.bag()) {
                out.append(p.name());
                for (GameInfo.Item i : p.items()) out.append(i.name()).append(i.count());
            }
        }
        out.append('|');
        if (team.dex() != null) out.append(team.dex().seen().hashCode()).append(team.dex().caught().hashCode());
        out.append('|');
        if (team.guide() != null) {
            out.append(team.guide().next());
            for (GameInfo.Boss b : team.guide().bosses()) out.append(b.title()).append(b.name()).append(b.beaten());
        }
        out.append('|');
        if (team.boxes() != null) {
            for (GameInfo.Box b : team.boxes()) {
                out.append(b.name());
                for (GameInfo.Member m : b.members()) out.append(m.nickname()).append(m.level());
            }
        }
        return out.toString();
    }

    private static void member(StringBuilder out, GameInfo.Member m) {
        out.append(m.nickname()).append(m.species()).append(m.level()).append(m.hp()).append('/').append(m.maxHp())
                .append(m.status()).append(m.egg());
        for (GameInfo.Move move : m.moves()) out.append(move.name()).append(move.pp());
        out.append(';');
    }

    // --- drawn views ---

    /** A party icon on an optional disc, scaled without smoothing, bobbing like the game's party screen. */
    private static final class Sprite extends View {
        private final List<Bitmap> frames;
        private final boolean lively;
        private final int disc;
        private final Paint paint = new Paint();
        private final Rect place = new Rect();
        private int frame;
        private final Runnable bob = new Runnable() {
            @Override public void run() {
                frame = (frame + 1) % Math.max(1, frames.size());
                invalidate();
                postDelayed(this, 280);
            }
        };

        Sprite(Context context, GameInfo.Icon icon, boolean lively, int disc) {
            super(context);
            frames = icon == null ? List.of() : cropped(icon);
            this.lively = lively;
            this.disc = disc;
            paint.setFilterBitmap(false);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (frames.size() > 1 && lively) postDelayed(bob, 280);
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(bob);
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight(), side = Math.min(w, h);
            if (disc != 0) {
                paint.setAntiAlias(true);
                paint.setColor(disc);
                canvas.drawCircle(w / 2f, h / 2f, side / 2f, paint);
                paint.setAntiAlias(false);
            }
            if (frames.isEmpty()) return;
            int inner = Math.round(side * (disc != 0 ? 0.86f : 0.92f));
            place.set((w - inner) / 2, (h - inner) / 2, (w + inner) / 2, (h + inner) / 2);
            paint.setAlpha(lively || disc == 0 ? 255 : 140);
            canvas.drawBitmap(frames.get(Math.min(frame, frames.size() - 1)), null, place, paint);
            paint.setAlpha(255);
        }
    }

    /** A rounded HP bar: green above half, yellow above a fifth, red below, like the games. */
    private static final class HpBar extends View {
        private final float share;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        HpBar(Context context, int hp, int maxHp) {
            super(context);
            share = maxHp <= 0 ? 0 : Math.max(0, Math.min(1, hp / (float) maxHp));
            setContentDescription("HP " + hp + " of " + maxHp);
        }

        @Override protected void onDraw(Canvas canvas) {
            float h = getHeight(), radius = h / 2;
            box.set(0, 0, getWidth(), h);
            paint.setColor(TRACK);
            canvas.drawRoundRect(box, radius, radius, paint);
            if (share <= 0) return;
            box.right = Math.max(h, getWidth() * share);
            paint.setColor(share > 0.5f ? GREEN : share > 0.2f ? YELLOW : RED);
            canvas.drawRoundRect(box, radius, radius, paint);
        }
    }

    private static final class Dot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Dot(Context context, int colour) {
            super(context);
            paint.setColor(colour);
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f, paint);
        }
    }

    /** The badges: the game's own art when found (dimmed until earned), else simple gold coins. */
    private static final class Badges extends View {
        private final int earned, total;
        private final List<Bitmap> art = new ArrayList<>();
        private final Paint paint = new Paint();
        private final Rect place = new Rect();

        Badges(Context context, GameInfo.Trainer trainer) {
            super(context);
            earned = trainer.badges();
            total = Math.max(1, trainer.badgeTotal());
            if (trainer.badgeArt() != null) {
                for (GameInfo.Icon icon : trainer.badgeArt()) {
                    art.add(Bitmap.createBitmap(icon.frames().get(0), icon.width(), icon.height(), Bitmap.Config.ARGB_8888));
                }
            }
            paint.setFilterBitmap(false);
            setContentDescription(earned + " of " + total + " badges");
        }

        private int perRow() { return Math.min(total, 8); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int rows = (total + perRow() - 1) / perRow();
            setMeasuredDimension(width, tall(Math.min(width / perRow(), Ui.dp(getContext(), 34))) * rows);
        }

        /** A row's height for badges [size] wide: more for art taller than wide, as far as a full-size badge. */
        private int tall(int size) {
            if (art.isEmpty() || art.get(0).getHeight() <= art.get(0).getWidth()) return size;
            return Math.max(size, Math.min(size * art.get(0).getHeight() / art.get(0).getWidth(), Ui.dp(getContext(), 34)));
        }

        @Override protected void onDraw(Canvas canvas) {
            int across = perRow(), size = Math.min(getWidth() / across, Ui.dp(getContext(), 34)), tall = tall(size);
            float gap = across > 1 ? (getWidth() - size * across) / (float) (across - 1) : 0;
            for (int i = 0; i < total; ++i) {
                int x = Math.round((i % across) * (size + gap)), y = (i / across) * tall;
                boolean got = i < earned;
                int inset = Math.max(1, size / 10);
                place.set(x + inset, y + inset, x + size - inset, y + tall - inset);
                if (i < art.size()) {
                    // Kept in proportion in its space.
                    Bitmap badge = art.get(i);
                    float fit = Math.min(place.width() / (float) badge.getWidth(), place.height() / (float) badge.getHeight());
                    place.inset(Math.round((place.width() - badge.getWidth() * fit) / 2), Math.round((place.height() - badge.getHeight() * fit) / 2));
                    paint.setAlpha(got ? 255 : 60);
                    canvas.drawBitmap(badge, null, place, paint);
                    paint.setAlpha(255);
                } else {
                    paint.setAntiAlias(true);
                    paint.setColor(got ? GOLD : LINE);
                    canvas.drawCircle(place.exactCenterX(), place.exactCenterY(), place.width() / 2.6f, paint);
                    if (got) {
                        paint.setColor(0xfffff1c4);
                        canvas.drawCircle(place.exactCenterX() - place.width() / 9f, place.exactCenterY() - place.width() / 9f,
                                place.width() / 10f, paint);
                    }
                    paint.setAntiAlias(false);
                }
            }
        }
    }

    /**
     * The game's own region map, scaled up without smoothing, with the player's area outlined and their
     * icon on the spot, both blinking gently like the game's cursor.
     */
    private static final class RegionMap extends View {
        private final GameInfo.WorldMap map;
        private final Bitmap picture, marker;
        private final Paint paint = new Paint();
        private final Rect target = new Rect();
        private boolean lit = true;
        private final Runnable blink = new Runnable() {
            @Override public void run() {
                lit = !lit;
                invalidate();
                postDelayed(this, 500);
            }
        };

        RegionMap(Context context, GameInfo.WorldMap map) {
            super(context);
            this.map = map;
            picture = Bitmap.createBitmap(map.pixels(), map.width(), map.height(), Bitmap.Config.ARGB_8888);
            GameInfo.Icon icon = map.marker();
            marker = icon == null ? null : Bitmap.createBitmap(icon.frames().get(0), icon.width(), icon.height(), Bitmap.Config.ARGB_8888);
            paint.setFilterBitmap(false);
            setContentDescription("Region map");
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            setMeasuredDimension(width, width * map.height() / map.width());
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (map.spotX() >= 0) postDelayed(blink, 500);
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(blink);
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            float scale = getWidth() / (float) map.width();
            target.set(0, 0, getWidth(), getHeight());
            canvas.drawBitmap(picture, null, target, paint);
            if (map.spotX() < 0) return;
            int left = Math.round(map.areaX() * scale), top = Math.round(map.areaY() * scale);
            int right = Math.round((map.areaX() + map.areaWidth()) * scale), bottom = Math.round((map.areaY() + map.areaHeight()) * scale);
            if (lit) {
                int edge = Math.max(2, Math.round(scale / 2));
                paint.setColor(Color.WHITE);
                canvas.drawRect(left - edge, top - edge, right + edge, top, paint);
                canvas.drawRect(left - edge, bottom, right + edge, bottom + edge, paint);
                canvas.drawRect(left - edge, top, left, bottom, paint);
                canvas.drawRect(right, top, right + edge, bottom, paint);
            }
            if (marker == null) return;
            float cx = (map.spotX() + 4) * scale, cy = (map.spotY() + 4) * scale;
            float half = 8 * scale * 1.25f;
            target.set(Math.round(cx - half), Math.round(cy - half - (lit ? 0 : scale)), Math.round(cx + half),
                    Math.round(cy + half - (lit ? 0 : scale)));
            canvas.drawBitmap(marker, null, target, paint);
        }
    }

    // --- shared helpers ---

    private static final Set<String> KEPT = Set.of("PP", "HP", "TM", "HM", "EXP", "TV", "PC", "UFO");

    /** The older games' all-capitals names ("INDIGO PLATEAU", "ROUTE 1") in ordinary case. */
    static String plain(String text) {
        if (text == null || !text.equals(text.toUpperCase(Locale.ROOT)) || text.equals(text.toLowerCase(Locale.ROOT))) return text;
        StringBuilder out = new StringBuilder(text.length());
        for (String word : text.split(" ", -1)) {
            if (out.length() > 0) out.append(' ');
            // Short forms and machine numbers keep their capitals: PP, HP, TM01, S.S.
            if (KEPT.contains(word) || (word.chars().anyMatch(Character::isDigit) && word.chars().filter(Character::isLetter).count() <= 2)
                    || word.indexOf('.') != word.lastIndexOf('.')) {
                out.append(word);
                continue;
            }
            boolean start = true;
            for (int i = 0; i < word.length(); ++i) {
                char c = word.charAt(i);
                out.append(start ? c : Character.toLowerCase(c));
                start = !Character.isLetter(c) && c != '\'' && c != '’';
            }
        }
        return out.toString();
    }

    static int shade(int colour, float by) {
        int r = Math.min(255, Math.round((colour >> 16 & 0xff) * by));
        int g = Math.min(255, Math.round((colour >> 8 & 0xff) * by));
        int b = Math.min(255, Math.round((colour & 0xff) * by));
        return colour & 0xff000000 | r << 16 | g << 8 | b;
    }

    static int colour(String type) {
        Integer colour = TYPE_COLOURS.get(type);
        return colour == null ? 0xff68a090 : colour;
    }

    static String shortStatus(String status) {
        if (status == null) return null;
        return switch (status) {
            case "Asleep" -> "SLP";
            case "Poisoned" -> "PSN";
            case "Burned" -> "BRN";
            case "Frozen" -> "FRZ";
            case "Paralyzed" -> "PAR";
            default -> status.toUpperCase(Locale.ROOT);
        };
    }

    private static int statusColour(String status) {
        return switch (status) {
            case "PSN" -> 0xffa04fc8;
            case "BRN" -> 0xffe0663a;
            case "PAR" -> 0xffc9a227;
            case "FRZ" -> 0xff4fb3d9;
            case "SLP" -> 0xff8a8a9a;
            default -> 0xffd9534f;
        };
    }

    /**
     * The frames cut to the square around what any of them draws, so small creatures fill their space
     * too. One box for all frames keeps the game's bob.
     */
    static List<Bitmap> cropped(GameInfo.Icon icon) {
        int w = icon.width(), h = icon.height();
        int left = w, top = h, right = -1, bottom = -1;
        for (int[] pixels : icon.frames()) {
            for (int y = 0; y < h; ++y) {
                for (int x = 0; x < w; ++x) {
                    if ((pixels[y * w + x] >>> 24) == 0) continue;
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = Math.max(bottom, y);
                }
            }
        }
        List<Bitmap> out = new ArrayList<>();
        if (right < 0) {
            for (int[] pixels : icon.frames()) out.add(Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888));
            return out;
        }
        int side = Math.max(right - left, bottom - top) + 3;
        int offsetX = (side - (right - left + 1)) / 2, offsetY = (side - (bottom - top + 1)) / 2;
        for (int[] pixels : icon.frames()) {
            int[] square = new int[side * side];
            for (int y = top; y <= bottom; ++y) {
                for (int x = left; x <= right; ++x) {
                    square[(y - top + offsetY) * side + x - left + offsetX] = pixels[y * w + x];
                }
            }
            out.add(Bitmap.createBitmap(square, side, side, Bitmap.Config.ARGB_8888));
        }
        return out;
    }
}
