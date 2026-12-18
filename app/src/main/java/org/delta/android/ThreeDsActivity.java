package org.delta.android;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import org.eos.threeds.ThreeDs;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Plays one 3DS game. The core draws its own picture and opens only once in a process, so this is apart from
 * {@link PlayerActivity} and its process ends with the game. The controller is the same {@link PlayerView}.
 */
public final class ThreeDsActivity extends Activity {
    private static final float STICK_FULL = 32767;
    /** How long a game may take to close before its process is stopped anyway. */
    private static final long CLOSE_LIMIT = 8000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private GameStore store;
    private GameStore.Game game;
    private SkinStore skins;
    /** Only this process uses these two, as preferences are not safe to share between processes. */
    private SharedPreferences settings, gameSettings;
    private PlayerView screen;
    private TextView status;
    private Button menu, tab;
    private Dialog dialog;
    /** Live details EOS can read for this game; null for most games. */
    private GameInfo info;
    /** The companion over the bottom screen when the phone is upright; null in games EOS cannot read. */
    private CompanionView companion;
    private boolean docked, reading;
    /** Whether the companion gave the bottom screen back for a battle, and whether one is on. */
    private boolean steppedAside, inBattle;
    /** Reads the game's memory, as going through all of it takes a moment. */
    private final ExecutorService reader = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "EOS 3DS companion");
        thread.setDaemon(true);
        return thread;
    });
    private boolean ready, inMenu, visible, fast, fastHeld, stopped, collapsed, tabAllowed, showControls = true;
    private int keys, dpad, x, y;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = GameStore.get(this);
        game = store.find(getIntent().getStringExtra("game"));
        if (game == null) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        settings = getSharedPreferences("playback-3ds", MODE_PRIVATE);
        gameSettings = getSharedPreferences("game-" + game.id(), MODE_PRIVATE);
        skins = new SkinStore(this, game.console());
        info = ThreeDsReader.detect(store.rom(game), store.threeDsDirectory(), store.pack(game));
        if (info == null) Logs.i("3DS companion: not for this game");
        Logs.i("Opening a 3DS game" + (compatible() ? " with compatibility graphics" : ""));
        build();
        configure(getResources().getConfiguration());
        try {
            File rom = store.rom(game), log = Logs.threeDs(this);
            if (!rom.isFile()) throw new IOException("The game file is missing. Import it again.");
            if (log.exists() && !log.delete()) Logs.w("Could not clear the 3DS log");
            ThreeDs.mute(getIntent().getBooleanExtra("mute", false));
            ThreeDs.open(rom, store.threeDsDirectory(), log, compatible());
        } catch (IOException error) {
            stop(error.getMessage());
            return;
        }
        handler.post(this::watch);
    }

    private boolean compatible() { return gameSettings.getBoolean("compatible", false); }

    private void build() {
        FrameLayout area = new FrameLayout(this), stage = new FrameLayout(this);
        area.setBackgroundColor(Color.BLACK);
        SurfaceView video = new SurfaceView(this);
        ThreeDs.attach(video);
        screen = new PlayerView(this, game.console(), true, getIntent().getBooleanExtra("haptics", true),
                this::sendInput, this::pauseMenu);
        screen.fastButton(() -> fast(!fast));
        if (info != null) screen.teamButton(this::teamButton);
        screen.style(skin());
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        if (info != null) dockCompanion(stage);
        status = Ui.text(this, "Launching 3DS…", 18, Ui.INK, true);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Ui.dp(this, 24), 0, Ui.dp(this, 24), 0);
        status.setBackgroundColor(Color.argb(235, 19, 18, 26));
        stage.addView(status, new FrameLayout.LayoutParams(-1, -1));
        int width = Ui.dp(this, 76), tabWidth = Ui.dp(this, 44), height = Ui.dp(this, 36);
        menu = overlay("Cancel", 12, height, () -> {
            if (ready) pauseMenu();
            else finish();
        });
        tab = overlay("", 14, height, () -> {
            collapsed = !collapsed;
            settings.edit().putBoolean(collapseKey(), collapsed).apply();
            applyCollapsed();
        });
        tab.setVisibility(View.INVISIBLE);
        stage.addView(menu, new FrameLayout.LayoutParams(width, height));
        stage.addView(tab, new FrameLayout.LayoutParams(tabWidth, height));
        screen.menuPlacement((menuX, menuY, skinHasMenu, tabX, tabY, showTab) -> {
            menu.setTranslationX(menuX - width / 2f);
            menu.setTranslationY(menuY - height / 2f);
            tab.setTranslationX(tabX - tabWidth / 2f);
            tab.setTranslationY(tabY - height / 2f);
            tabAllowed = showTab;
            tab.setVisibility(ready && showTab ? View.VISIBLE : View.INVISIBLE);
            BuiltInSkin body = screen.body();
            int[] colors = body == null ? null : body.overlay();
            for (Button button : new Button[]{menu, tab}) {
                button.setBackground(Ui.clickable(this, colors == null ? 0x99383444 : colors[0], body == BuiltInSkin.RETRO ? 8 : 18));
                button.setTextColor(colors == null ? Ui.INK : colors[1]);
            }
        });
        screen.pictureShape(ThreeDs.stats().aspect);
        screen.picturePlacement(place -> ThreeDs.picture(Math.round(place.left), Math.round(place.top),
                Math.round(place.right), Math.round(place.bottom)));
        area.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        Ui.attach(this, area, 0, 0);
    }

    // ---- The companion

    private void dockCompanion(FrameLayout stage) {
        companion = new CompanionView(this, info, gameSettings, null);
        companion.setVisibility(View.GONE);
        companion.onNeed(parts -> refreshCompanion());
        stage.addView(companion, new FrameLayout.LayoutParams(0, 0));
        docked = settings.getBoolean("companion-docked", false);
        screen.dockPlacement(area -> {
            boolean show = docked && ready && !area.isEmpty();
            companion.setVisibility(show ? View.VISIBLE : View.GONE);
            if (!show) return;
            FrameLayout.LayoutParams at = (FrameLayout.LayoutParams) companion.getLayoutParams();
            int width = Math.round(area.width()), height = Math.round(area.height());
            int left = Math.round(area.left), top = Math.round(area.top);
            if (at.width == width && at.height == height && at.leftMargin == left && at.topMargin == top) return;
            at.width = width;
            at.height = height;
            at.leftMargin = left;
            at.topMargin = top;
            companion.setLayoutParams(at);
        });
        screen.docked(docked);
    }

    /** Reads the game away from the main thread, then hands the result over on it. */
    private void read(Set<GameInfo.Part> parts, Consumer<GameInfo.Team> done) {
        reader.execute(() -> {
            GameInfo.Team found;
            try {
                found = info.read((address, size) -> null, parts); // It asks the 3DS core for memory itself.
            } catch (RuntimeException error) {
                Logs.w("Could not read the 3DS game", error);
                found = GameInfo.unreadable();
            }
            GameInfo.Team team = found;
            handler.post(() -> { if (!isDestroyed()) done.accept(team); });
        });
    }

    private void refreshCompanion() {
        if (!ready || inMenu || reading) return;
        reading = true;
        // While it is hidden, only the team: the reader has to find the game's data soon after the save is loaded,
        // before the player walks away from where the save says they are.
        boolean hidden = companion.getVisibility() != View.VISIBLE;
        Set<GameInfo.Part> parts = hidden ? Set.of() : companion.parts();
        read(parts, team -> {
            reading = false;
            followBattle(team);
            if (hidden) {
                if (companion.tracking()) companion.note(team);
                return;
            }
            if (parts.equals(companion.parts())) companion.update(team);
            else refreshCompanion(); // Another tab was opened meanwhile, which needs other things.
        });
    }

    /**
     * The battle's own buttons are on the bottom screen, so the companion steps aside when one starts and comes back
     * when it ends. Opening it during the battle keeps it open.
     */
    private void followBattle(GameInfo.Team team) {
        boolean battle = team.battle() != null;
        if (battle && !inBattle && docked) {
            docked = false;
            steppedAside = true;
            screen.docked(false);
        } else if (!battle && steppedAside) {
            steppedAside = false;
            docked = true;
            screen.docked(true);
        }
        inBattle = battle;
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            refreshCompanion();
            handler.postDelayed(this, 1000);
        }
    };

    /** Upright, the companion takes the bottom screen's place and gives it back; sideways it opens over the paused game. */
    private void teamButton() {
        if (!ready || inMenu || stopped) return;
        if (screen.canDock()) {
            docked = !docked;
            steppedAside = false;
            settings.edit().putBoolean("companion-docked", docked).apply();
            screen.docked(docked);
            refreshCompanion();
            return;
        }
        inMenu = true;
        release();
        applyPause();
        gameInfo(this::resumeGame);
    }

    private void gameInfo(Runnable closed) {
        read(EnumSet.of(GameInfo.Part.DEX), team -> {
            if (!inMenu || stopped || isFinishing()) return;
            dialog = CompanionView.window(this, info, gameSettings, team, this::read, () -> {
                if (companion != null) companion.reloadRun();
                closed.run();
            });
            dialog.show();
        });
    }

    private Button overlay(String label, int size, int height, Runnable action) {
        Button button = Ui.button(this, label, false);
        button.setTextSize(size);
        button.setPadding(0, 0, 0, 0);
        button.setMinHeight(height);
        button.setMinimumHeight(height);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    // ---- Opening and closing

    /** The core runs on its own thread, so this looks at how it is doing. */
    private void watch() {
        ThreeDs.Stats now = ThreeDs.stats();
        screen.pictureShape(now.aspect);
        if (now.ready && !ready) {
            ready = true;
            store.markPlayed(game);
            status.setVisibility(View.GONE);
            menu.setText("Pause");
            if (companion != null) {
                screen.relayout(); // The companion waited for the game.
                handler.post(poll);
            }
            tab.setVisibility(tabAllowed ? View.VISIBLE : View.INVISIBLE);
            explainSilence();
        }
        if (now.ended) {
            if (ThreeDs.failure() == null) finish();
            else stop(ThreeDs.failure());
            return;
        }
        handler.postDelayed(this::watch, 250);
    }

    private void explainSilence() {
        var audio = getSystemService(android.media.AudioManager.class);
        if (getIntent().getBooleanExtra("mute", false)) message("Sound is off. Turn off “Mute audio” in Settings.");
        else if (audio != null && audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0) {
            message("Your phone’s media volume is at zero.");
        }
    }

    private void stop(String reason) {
        if (stopped || isFinishing()) return;
        stopped = true;
        ready = false;
        Logs.w("3DS game stopped: " + reason);
        if (dialog != null) dialog.dismiss();
        status.setText(reason);
        status.setVisibility(View.VISIBLE);
        show(new AlertDialog.Builder(this).setTitle("Emulation stopped").setMessage(reason)
                .setPositiveButton("Back to library", (d, w) -> finish())
                .setNeutralButton("Share logs", (d, w) -> Logs.share(this)).setOnCancelListener(d -> finish()));
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        applyPause();
    }

    @Override protected void onPause() {
        visible = false;
        if (screen != null) release();
        applyPause();
        super.onPause();
    }

    private void applyPause() { ThreeDs.pause(!visible || inMenu); }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (dialog != null) dialog.dismiss();
        super.onDestroy();
        Thread limit = new Thread(() -> {
            SystemClock.sleep(CLOSE_LIMIT);
            Process.killProcess(Process.myPid());
        });
        limit.setDaemon(true);
        limit.start();
        ThreeDs.close();
        System.exit(0); // The core cannot be opened twice in one process.
    }

    // ---- Menu

    private void pauseMenu() {
        if (!ready || inMenu || stopped) return;
        inMenu = true;
        release();
        applyPause();
        showPauseItems();
    }

    private void showPauseItems() {
        Map<String, Runnable> choices = new LinkedHashMap<>();
        choices.put(fast ? "Disable fast forward" : "Fast forward", () -> {
            fast(!fast);
            resumeGame();
        });
        if (info != null) choices.put("Game info", () -> gameInfo(this::showPauseItems));
        choices.put("Controller skin", this::skinPicker);
        choices.put(showControls ? "Hide touch controls" : "Show touch controls", () -> {
            showControls = !showControls;
            screen.controlsVisible(showControls);
            resumeGame();
        });
        choices.put(compatible() ? "Use normal graphics" : "Use compatibility graphics", () ->
                confirm(compatible() ? "Use normal graphics?" : "Use compatibility graphics?",
                        compatible() ? "Faster. The game has to restart."
                                : "Slower, but can fix a black or broken picture. The game has to restart.",
                        "Restart", () -> {
                            // Written at once, because this process is about to end.
                            if (!gameSettings.edit().putBoolean("compatible", !compatible()).commit()) {
                                Logs.w("Could not save the graphics choice");
                            }
                            restart();
                        }));
        choices.put("Restart game", () -> confirm("Restart game?", null, "Restart", this::restart));
        choices.put("Share logs", () -> {
            Logs.share(this);
            showPauseItems(); // Still there when the player comes back.
        });
        choices.put("Back to library", () -> confirm("Leave the game?", null, "Leave", this::finish));
        show(new AlertDialog.Builder(this).setTitle("Game paused")
                .setOnCancelListener(d -> resumeGame()).setNegativeButton("Resume", (d, w) -> resumeGame())
                .setItems(choices.keySet().toArray(new String[0]), (d, which) -> new ArrayList<>(choices.values()).get(which).run()));
    }

    /** There are no save states here, so everything that closes the game says what is at stake. */
    private void confirm(String title, String detail, String action, Runnable confirmed) {
        show(new AlertDialog.Builder(this).setTitle(title)
                .setMessage((detail == null ? "" : detail + "\n\n")
                        + "EOS does not save 3DS games for you. Anything since your last save inside the game is lost.")
                .setOnCancelListener(d -> resumeGame()).setNegativeButton("Cancel", (d, w) -> showPauseItems())
                .setPositiveButton(action, (d, w) -> confirmed.run()));
    }

    /** The library opens the game again once this process has ended. */
    private void restart() {
        startActivity(new Intent(this, LibraryActivity.class).setAction(LibraryActivity.PLAY_GAME)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("game", game.id()));
        finish();
    }

    private void resumeGame() {
        inMenu = false;
        applyPause();
        sendInput();
    }

    private BuiltInSkin skin() {
        BuiltInSkin chosen = BuiltInSkin.find(skins.choice());
        return chosen == null ? BuiltInSkin.CLASSIC : chosen;
    }

    private void skinPicker() {
        BuiltInSkin[] all = BuiltInSkin.values();
        List<String> names = new ArrayList<>();
        for (BuiltInSkin each : all) names.add(each.title);
        show(new AlertDialog.Builder(this).setTitle("Controller skin for 3DS games")
                .setOnCancelListener(d -> resumeGame()).setNegativeButton("Back", (d, w) -> showPauseItems())
                .setSingleChoiceItems(names.toArray(new String[0]), skin().ordinal(), (d, which) -> {
                    try {
                        skins.choose(all[which].id());
                        screen.style(all[which]);
                    } catch (IOException error) {
                        message("Could not save this choice.");
                    }
                    d.dismiss();
                    resumeGame();
                }));
    }

    private void show(AlertDialog.Builder builder) {
        dialog = builder.create();
        dialog.show();
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    @SuppressLint("GestureBackNavigation") // API 32 and below use this fallback.
    @Override public void onBackPressed() { handleBack(); }

    private void handleBack() {
        if (ready) pauseMenu();
        else finish();
    }

    // ---- Layout

    @Override public void onConfigurationChanged(Configuration current) {
        super.onConfigurationChanged(current);
        if (screen == null) return;
        release();
        configure(current);
    }

    private void configure(Configuration current) {
        PlayerActivity.hideBars(this, current);
        collapsed = settings.getBoolean(collapseKey(), false);
        applyCollapsed();
    }

    private boolean wide() { return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE; }

    private String collapseKey() { return "collapsed-" + game.console().name() + (wide() ? "-sideways" : "-upright"); }

    private void applyCollapsed() {
        screen.collapsed(collapsed);
        tab.setText(wide() ? collapsed ? "▶︎" : "◀︎" : collapsed ? "▲︎" : "▼︎");
        tab.setContentDescription(collapsed ? "Show control panel" : "Hide control panel");
    }

    // ---- Input

    private void fast(boolean on) {
        if (!ready) return;
        fast = on;
        screen.fast(on);
        ThreeDs.unlimited(fast || fastHeld);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && screen != null) release();
    }

    private void release() {
        screen.clearTouches();
        keys = dpad = x = y = 0;
        fastHeld = false;
        ThreeDs.unlimited(fast);
        ThreeDs.input(0, 0, 0, false, 0, 0);
    }

    /** {@link PlayerView} and the core use the same button numbers. */
    private void sendInput() {
        if (screen == null || inMenu) return;
        EmulatorSession.Input touch = screen.touchInput();
        boolean physical = touch.x() == 0 && touch.y() == 0;
        float across = physical ? x : touch.x(), down = physical ? y : touch.y();
        float beyond = Math.max(1, (float) Math.hypot(across, down) / STICK_FULL); // The circle pad moves in a circle.
        ThreeDs.input(touch.buttons() | keys | dpad, Math.round(across / beyond), Math.round(down / beyond),
                touch.touching(), touch.touchX(), touch.touchY());
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int button = PlayerActivity.defaultButton(event.getKeyCode());
        if (!ready || inMenu || button < 0) return super.dispatchKeyEvent(event);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (button < PlayerActivity.QUICK_SAVE) {
            keys = down ? keys | 1 << button : keys & ~(1 << button);
            sendInput();
        } else if (button == PlayerActivity.FAST_FORWARD) {
            fastHeld = down;
            ThreeDs.unlimited(fast || fastHeld);
        } else if (button == PlayerActivity.PAUSE && down && event.getRepeatCount() == 0) pauseMenu();
        return true;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (!ready || inMenu || !event.isFromSource(InputDevice.SOURCE_JOYSTICK)
                || event.getActionMasked() != MotionEvent.ACTION_MOVE) return super.dispatchGenericMotionEvent(event);
        x = PlayerActivity.axis(event, MotionEvent.AXIS_X);
        y = PlayerActivity.axis(event, MotionEvent.AXIS_Y);
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X), hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        dpad = (hatX < -.45f ? 1 << PlayerView.LEFT : 0) | (hatX > .45f ? 1 << PlayerView.RIGHT : 0)
                | (hatY < -.45f ? 1 << PlayerView.UP : 0) | (hatY > .45f ? 1 << PlayerView.DOWN : 0);
        sendInput();
        return true;
    }
}
