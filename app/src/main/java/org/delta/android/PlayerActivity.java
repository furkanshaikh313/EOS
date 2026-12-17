package org.delta.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PlayerActivity extends Activity implements EmulatorSession.Client, InputManager.InputDeviceListener,
        SensorEventListener {
    private static final int CREATE_SCREENSHOT = 10;
    private static final float[] SPEEDS = {1.5f, 2, 3, 4, 5, 6, 7, 8, 9};
    /** Offered when FF is held down. */
    private static final float[] QUICK_SPEEDS = {3, 5, 6, 7, 8, 9};
    static final int QUICK_SAVE = 16, QUICK_LOAD = 17, FAST_FORWARD = 18, PAUSE = 19;
    private static final ExecutorService SKIN_LOADER = Executors.newSingleThreadExecutor();
    private static final ExecutorService CHEAT_LOOKUP = Executors.newSingleThreadExecutor();
    private static final int[] MAPPING_IDS = {PlayerView.UP, PlayerView.DOWN, PlayerView.LEFT, PlayerView.RIGHT,
            PlayerView.A, PlayerView.B, PlayerView.X, PlayerView.Y, PlayerView.L, PlayerView.R,
            PlayerView.L2, PlayerView.R2, PlayerView.START, PlayerView.SELECT, QUICK_SAVE, QUICK_LOAD, FAST_FORWARD, PAUSE};
    private static final String[] MAPPING_NAMES = {"Up", "Down", "Left", "Right", "A", "B", "X", "Y",
            "L", "R", "L2 / Z", "R2", "Start", "Select", "Quick save", "Quick load", "Fast forward", "Pause"};
    private GameStore store;
    private GameStore.Game game;
    private PlayerView screen;
    private TextView status;
    private Button menu, tab, screens, touch;
    private EmulatorSession session;
    // Link play with friends' phones: whether this game can, and what the link is doing.
    private boolean linkable, linkOn;
    private String linkNews;
    private Thread linkFinder;
    /** Live details EOS can read for this game; null for most games. */
    private GameInfo info;
    private SharedPreferences controllerSettings, gameSettings, playback;
    private CheatList cheats;
    private SkinStore skins;
    private float speed = 3;
    private PopupWindow speedPicker;
    private InputManager inputManager;
    private SensorManager motionSensors;
    private Dialog dialog;
    private BuiltInSkin overlay;
    private boolean ready, inMenu, fast, showControls = true, collapsed, tabAllowed, touchAllowed, touchPanel;
    private int physicalButtons, dpad, x, y, cx, cy;
    private int gyro, tiltX, tiltY;
    private int controllerId = -1, remapping = -1;
    private int skinRequest;
    private Bitmap pendingScreenshot;
    /** The companion docked under the game in portrait, for games EOS can read; null otherwise. */
    private CompanionView companion;
    private boolean docked;
    private boolean steppedAside, inBattle;
    /** Refreshes the docked companion about once a second while the game runs. */
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            refreshCompanion();
            if (companion != null && !isDestroyed()) companion.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        store = GameStore.get(this);
        game = store.find(getIntent().getStringExtra("game"));
        if (game == null) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        controllerSettings = getSharedPreferences("controller-mappings", MODE_PRIVATE);
        gameSettings = getSharedPreferences("game-" + game.id(), MODE_PRIVATE);
        Logs.i("Opening a " + game.console().label + " game");
        cheats = new CheatList(gameSettings);
        skins = new SkinStore(this, game.console());
        playback = getSharedPreferences("playback", MODE_PRIVATE);
        speed = playback.getFloat("speed-" + game.console().name(), 3);
        inputManager = getSystemService(InputManager.class);
        if (inputManager != null) inputManager.registerInputDeviceListener(this, null);
        info = GameInfo.detect(game.console(), store.rom(game), store.pack(game));
        build();
        hideBars(this, getResources().getConfiguration());
        loadCollapsed(getResources().getConfiguration());
        screen.opacity(playback.getFloat("skin-opacity", .6f));
        loadSkin(getResources().getConfiguration());
        try {
            session = new EmulatorSession(this, store, game, this, getIntent().getBooleanExtra("mute", false),
                    game.console() == Console.DS && getIntent().getBooleanExtra("mic", false),
                    cheats.active(game.console()));
            linkable = EmulatorSession.canLink(game, store.rom(game));
            session.speed(speed);
            session.start(true);
        } catch (LinkageError unavailable) {
            failure("The Android emulator bridge could not be loaded.");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (session != null) {
            startMotionSensors();
            sendInput();
            session.foreground(true);
        }
    }

    @Override protected void onPause() {
        if (motionSensors != null) motionSensors.unregisterListener(this);
        gyro = tiltX = tiltY = 0;
        if (session != null) {
            clearInput();
            session.foreground(false);
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (companion != null) companion.removeCallbacks(poll);
        if (dialog != null) dialog.dismiss();
        closeSpeedPicker();
        if (pendingScreenshot != null) pendingScreenshot.recycle();
        if (session != null) session.close();
        if (inputManager != null) inputManager.unregisterInputDeviceListener(this);
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration current) {
        super.onConfigurationChanged(current);
        clearInput();
        hideBars(this, current);
        loadCollapsed(current);
        loadSkin(current);
    }

    /** Remembered separately for each console, upright and sideways. */
    private String collapseKey(Configuration configuration) {
        boolean wide = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE;
        return "collapsed-" + game.console().name() + (wide ? "-sideways" : "-upright");
    }

    private void loadCollapsed(Configuration configuration) {
        collapsed = playback.getBoolean(collapseKey(configuration), false);
        applyCollapsed();
    }

    private void applyScreens(boolean topOnly) {
        screen.topOnly(topOnly);
        screens.setText(topOnly ? "2 screens" : "1 screen");
        screens.setContentDescription(topOnly ? "Show bottom screen" : "Hide bottom screen");
    }

    /** Not remembered: it belongs to a moment in a game, such as a battle menu. */
    private void applyTouch(boolean shown) {
        touchPanel = shown;
        screen.touchPanel(shown);
        touch.setText(shown ? "Buttons" : "Touch");
        touch.setContentDescription(shown ? "Show buttons" : "Show touch screen in place of the buttons");
    }

    private void applyCollapsed() {
        screen.collapsed(collapsed);
        boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        // \uFE0E asks for a plain arrow instead of an emoji.
        tab.setText(wide ? collapsed ? "▶\uFE0E" : "◀\uFE0E" : collapsed ? "▲\uFE0E" : "▼\uFE0E");
        tab.setContentDescription(collapsed ? "Show control panel" : "Hide control panel");
    }

    static void hideBars(Activity activity, Configuration configuration) {
        if (Build.VERSION.SDK_INT < 30) return;
        var bars = activity.getWindow().getInsetsController();
        if (bars == null) return;
        int type = android.view.WindowInsets.Type.systemBars();
        if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            bars.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            bars.hide(type);
        } else bars.show(type);
    }

    /** This game's own skin if it has one, otherwise the one chosen for its console. */
    private String skinId() {
        String own = gameSettings.getString("skin", null);
        return skins.exists(own) ? own : skins.choice();
    }

    private void skinPicker() {
        List<SkinStore.Option> options = skins.all();
        String[] names = new String[options.size()];
        int current = -1;
        String active = skinId();
        for (int i = 0; i < names.length; ++i) {
            names[i] = options.get(i).name();
            if (options.get(i).id().equals(active)) current = i;
        }
        show(new AlertDialog.Builder(this).setTitle("Controller skin")
                .setOnCancelListener(d -> resumeGame()).setNegativeButton("Back", (d, w) -> showPauseItems())
                .setNeutralButton("Opacity", (d, w) -> opacityPicker())
                .setSingleChoiceItems(names, current, (d, which) -> {
                    d.dismiss();
                    skinScope(options.get(which));
                }));
    }

    private void skinScope(SkinStore.Option option) {
        String[] scopes = {"This game only", "All " + game.console().label + " games"};
        show(new AlertDialog.Builder(this).setTitle("Use " + option.name() + " for")
                .setOnCancelListener(d -> resumeGame()).setNegativeButton("Back", (d, w) -> skinPicker())
                .setItems(scopes, (d, which) -> {
                    if (which == 0) gameSettings.edit().putString("skin", option.id()).apply();
                    else {
                        try {
                            skins.choose(option.id());
                            gameSettings.edit().remove("skin").apply();
                        } catch (IOException error) {
                            message("Could not save this choice.");
                        }
                    }
                    loadSkin(getResources().getConfiguration());
                    resumeGame();
                }));
    }

    private void opacityPicker() {
        SeekBar bar = new SeekBar(this);
        bar.setMax(90);
        float saved = playback.getFloat("skin-opacity", .6f);
        bar.setProgress(Math.round(saved * 100) - 10);
        bar.setContentDescription("Opacity");
        int pad = Ui.dp(this, 20);
        bar.setPadding(pad, pad, pad, pad);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar view, int value, boolean user) {
                screen.opacity((value + 10) / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar view) {}
            @Override public void onStopTrackingTouch(SeekBar view) {}
        });
        show(new AlertDialog.Builder(this).setTitle("Opacity")
                .setMessage("For Clear and other see-through skins.").setView(bar)
                .setOnCancelListener(d -> {
                    screen.opacity(saved);
                    resumeGame();
                })
                .setPositiveButton("Done", (d, w) -> {
                    playback.edit().putFloat("skin-opacity", (bar.getProgress() + 10) / 100f).apply();
                    resumeGame();
                }));
    }

    private void loadSkin(Configuration configuration) {
        if (game == null || screen == null) return;
        String id = skinId();
        BuiltInSkin builtIn = BuiltInSkin.find(id);
        int request = ++skinRequest;
        screen.style(builtIn == null ? BuiltInSkin.CLASSIC : builtIn);
        File file = skins.file(id);
        if (file == null) {
            screen.skin(null);
            return;
        }
        boolean wide = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE;
        boolean tablet = configuration.smallestScreenWidthDp >= 600;
        screen.skin(null);
        SKIN_LOADER.execute(() -> {
            ControllerSkin.Layout result = null;
            try {
                result = ControllerSkin.read(this, file, wide, tablet);
            } catch (Exception invalid) {
                Logs.w("Could not read controller skin", invalid);
            }
            ControllerSkin.Layout layout = result;
            runOnUiThread(() -> {
                if (!isDestroyed() && skinRequest == request) screen.skin(layout);
            });
        });
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) clearInput();
    }

    private void build() {
        FrameLayout area = new FrameLayout(this);
        area.setBackgroundColor(Color.BLACK);
        // Both children share these bounds, so surface and controller coordinates match.
        FrameLayout stage = new FrameLayout(this);
        SurfaceView video = new SurfaceView(this);
        screen = new PlayerView(this, game.console(), getIntent().getBooleanExtra("smooth", false),
                getIntent().getBooleanExtra("haptics", true), this::sendInput, this::pauseMenu);
        screen.videoSurface(video);
        if (info != null) screen.teamButton(this::teamButton);
        screen.fastButton(this::fastButton);
        screen.fastHeld(this::pickSpeed);
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        if (info != null) dockCompanion(stage);
        status = Ui.text(this, "Launching " + game.console().label + "…", 18, Ui.INK, true);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(Color.argb(235, 19, 18, 26));
        stage.addView(status, new FrameLayout.LayoutParams(-1, -1));

        menu = Ui.button(this, "Cancel", false);
        menu.setTextSize(12);
        menu.setMinHeight(Ui.dp(this, 36));
        menu.setMinimumHeight(Ui.dp(this, 36));
        menu.setBackground(Ui.clickable(this, 0x99383444, 18));
        menu.setOnClickListener(v -> {
            if (ready) pauseMenu();
            else exitGame();
        });
        int width = Ui.dp(this, 76), height = Ui.dp(this, 36);
        stage.addView(menu, new FrameLayout.LayoutParams(width, height));
        tab = Ui.button(this, "", false);
        tab.setTextSize(14);
        tab.setPadding(0, 0, 0, 0);
        tab.setMinHeight(height);
        tab.setMinimumHeight(height);
        tab.setBackground(Ui.clickable(this, 0x99383444, 18));
        tab.setVisibility(View.INVISIBLE);
        tab.setOnClickListener(v -> {
            collapsed = !collapsed;
            playback.edit().putBoolean(collapseKey(getResources().getConfiguration()), collapsed).apply();
            applyCollapsed();
        });
        int tabWidth = Ui.dp(this, 44);
        stage.addView(tab, new FrameLayout.LayoutParams(tabWidth, height));
        screen.menuPlacement((x, y, skinHasMenu, tabX, tabY, showTab) -> {
            tab.setTranslationX(tabX - tabWidth / 2f);
            tab.setTranslationY(tabY - height / 2f);
            tabAllowed = showTab;
            tab.setVisibility(ready && showTab ? View.VISIBLE : View.INVISIBLE);
            menu.setTranslationX(x - width / 2f);
            menu.setTranslationY(y - height / 2f);
            // INVISIBLE rather than GONE: this can run mid-layout, when a GONE view would stay unmeasured.
            // Hide it when the skin draws its own, so it cannot steal touches from the game.
            menu.setVisibility(skinHasMenu ? View.INVISIBLE : View.VISIBLE);
            matchOverlay(screen.body());
        });
        if (game.console() == Console.DS) {
            int low = Ui.dp(this, 32);
            screens = smallButton(low);
            touch = smallButton(low);
            touch.setOnClickListener(v -> applyTouch(!touchPanel));
            stage.addView(touch, new FrameLayout.LayoutParams(width, low));
            applyTouch(false);
            screens.setOnClickListener(v -> {
                boolean only = !gameSettings.getBoolean("top-screen-only", false);
                gameSettings.edit().putBoolean("top-screen-only", only).apply();
                applyTouch(false);
                applyScreens(only);
            });
            stage.addView(screens, new FrameLayout.LayoutParams(width, low));
            screen.screenPlacement((x, y, touchX, canTouch) -> {
                screens.setTranslationX(x - width / 2f);
                screens.setTranslationY(y - low / 2f);
                touch.setTranslationX(touchX - width / 2f);
                touch.setTranslationY(y - low / 2f);
                touchAllowed = canTouch;
                touch.setVisibility(ready && canTouch ? View.VISIBLE : View.INVISIBLE);
            });
            applyScreens(gameSettings.getBoolean("top-screen-only", false));
        }
        area.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        Ui.attach(this, area, 0, 0);
    }

    /** Puts the companion in the room the player view leaves for it between the picture and the buttons. */
    private void dockCompanion(FrameLayout stage) {
        companion = new CompanionView(this, info, gameSettings, null);
        companion.setVisibility(View.GONE);
        companion.onNeed(parts -> refreshCompanion());
        stage.addView(companion, new FrameLayout.LayoutParams(0, 0));
        docked = playback.getBoolean(dockKey(), game.console() != Console.DS);
        screen.dockPlacement(area -> {
            boolean show = docked && !area.isEmpty();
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
        companion.postDelayed(poll, 1000);
    }

    /** DS keeps its own choice, as there the companion covers the touch screen; it starts closed. */
    private String dockKey() { return game.console() == Console.DS ? "companion-docked-ds" : "companion-docked"; }

    private void refreshCompanion() {
        if (companion == null || session == null || !ready || inMenu) return;
        if (steppedAside) {
            session.team(info, team -> {
                companion.note(team);
                followBattle(team);
            });
            return;
        }
        if (!docked || companion.getVisibility() != View.VISIBLE) {
            if (companion.tracking()) session.team(info, companion::note);
            return;
        }
        session.team(info, companion.parts(), team -> {
            companion.update(team);
            followBattle(team);
        });
    }

    /**
     * On DS the battle's own buttons are on the bottom screen, so the companion steps aside when one starts and
     * comes back when it ends. Opening it during the battle keeps it open.
     */
    private void followBattle(GameInfo.Team team) {
        if (game.console() != Console.DS || isDestroyed()) return;
        boolean battle = team.battle() != null;
        if (battle && !inBattle && docked) {
            steppedAside = true;
            docked = false;
            screen.docked(false);
        } else if (!battle && steppedAside) {
            steppedAside = false;
            docked = true;
            screen.docked(true);
        }
        inBattle = battle;
    }

    private Button smallButton(int height) {
        Button button = Ui.button(this, "", false);
        button.setTextSize(12);
        button.setPadding(0, 0, 0, 0);
        button.setMinHeight(height);
        button.setMinimumHeight(height);
        button.setBackground(Ui.clickable(this, 0x99383444, 16));
        button.setVisibility(View.INVISIBLE);
        return button;
    }

    /** Gives the app's own buttons the skin's colors while its body is behind them. */
    private void matchOverlay(BuiltInSkin body) {
        if (overlay == body) return;
        overlay = body;
        int[] colors = body == null ? null : body.overlay();
        int back = colors == null ? 0x99383444 : colors[0], ink = colors == null ? Ui.INK : colors[1];
        for (Button button : new Button[]{menu, tab, screens, touch}) {
            if (button == null) continue;
            button.setBackground(Ui.clickable(this, back, body == BuiltInSkin.RETRO ? 8 : 18));
            button.setTextColor(ink);
        }
    }

    @Override public void frame(int[] pixels, int width, int height, float aspect) {
        screen.accept(pixels, width, height, aspect);
    }

    @Override public void ready() {
        status.setVisibility(View.GONE);
        ready = true;
        refreshCompanion();
        menu.setText("Pause");
        tab.setVisibility(tabAllowed ? View.VISIBLE : View.INVISIBLE);
        if (screens != null) screens.setVisibility(View.VISIBLE);
        if (touch != null && touchAllowed) touch.setVisibility(View.VISIBLE);
        explainSilence();
    }

    private void explainSilence() {
        var audio = getSystemService(android.media.AudioManager.class);
        if (getIntent().getBooleanExtra("mute", false)) {
            Logs.i("Audio is muted in Settings");
            message("Sound is off. Turn off \u201cMute audio\u201d in Settings.");
        } else if (audio != null && audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0) {
            Logs.i("Media volume is zero");
            message("Your phone\u2019s media volume is at zero.");
        }
    }

    @Override public void failure(String message) {
        ready = false;
        menu.setEnabled(false);
        tab.setVisibility(View.INVISIBLE);
        if (screens != null) screens.setVisibility(View.INVISIBLE);
        status.setText(message == null ? "Could not start the game." : message);
        status.setVisibility(View.VISIBLE);
        new AlertDialog.Builder(this).setTitle("Emulation stopped").setMessage(message)
                .setPositiveButton("Back to library", (d, w) -> finish())
                .setNeutralButton("Share logs", (d, w) -> Logs.share(this)).setOnCancelListener(d -> finish()).show();
    }

    @Override public Bitmap thumbnail() { return screen.thumbnail(); }

    @Override public void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    @SuppressLint("GestureBackNavigation") // API 32 and below use this fallback.
    @Override public void onBackPressed() { handleBack(); }

    private void handleBack() {
        if (ready && !inMenu) pauseMenu();
        else exitGame();
    }

    private void exitGame() {
        if (session != null) {
            EmulatorSession closing = session;
            closing.close();
            if (!ready) new Handler(Looper.getMainLooper()).postDelayed(() -> {
                // An unresponsive core can block its worker. The library runs in a separate process.
                if (!closing.stopped()) Process.killProcess(Process.myPid());
            }, 2500);
        }
        finish();
    }

    private void show(AlertDialog.Builder builder) {
        AlertDialog next = builder.create();
        dialog = next;
        next.setOnDismissListener(d -> { if (dialog == next) dialog = null; });
        next.show();
    }

    private AlertDialog.Builder resumeOnCancel(AlertDialog.Builder builder) {
        return builder.setOnCancelListener(d -> resumeGame()).setNegativeButton("Resume", (d, w) -> resumeGame());
    }

    private void pauseMenu() {
        if (!ready || inMenu) return;
        inMenu = true;
        clearInput();
        session.paused(true);
        showPauseItems();
    }

    private void showPauseItems() {
        String[] base = {"Save state", "Load state", "Undo last load", "Cheats",
                fast ? "Disable fast forward" : "Fast forward " + speedName(speed), "Fast-forward speed", "Hold buttons",
                showControls ? "Hide touch controls" : "Show touch controls", "Controller skin", "Map controller / keyboard",
                "Restart game", "Save screenshot", "Share logs", "Back to library"};
        // "Link with friends" comes first for games that can link; the cases below keep their numbers.
        String[] choices = base;
        if (linkable) {
            choices = new String[base.length + 1];
            choices[0] = linkOn ? "Linked with friends" : "Link with friends";
            System.arraycopy(base, 0, choices, 1, base.length);
        }
        final int first = linkable ? 1 : 0;
        // "Game info" appears after Cheats only for games EOS can read; the cases below keep their numbers.
        final int infoAt = 4 + first;
        if (info != null) {
            String[] longer = new String[choices.length + 1];
            System.arraycopy(choices, 0, longer, 0, infoAt);
            longer[infoAt] = "Game info";
            System.arraycopy(choices, infoAt, longer, infoAt + 1, choices.length - infoAt);
            choices = longer;
        }
        show(resumeOnCancel(new AlertDialog.Builder(this).setTitle("Game paused")
                .setItems(choices, (d, picked) -> {
                    if (linkable && picked == 0) {
                        linkMenu();
                        return;
                    }
                    if (info != null && picked == infoAt) {
                        gameInfo(false);
                        return;
                    }
                    int which = (info != null && picked > infoAt ? picked - 1 : picked) - first;
                    switch (which) {
                        case 0 -> slots(true);
                        case 1 -> slots(false);
                        case 2 -> {
                            if (store.state(game, GameStore.UNDO).isFile()) load(GameStore.UNDO);
                            else {
                                message("There is no load to undo.");
                                showPauseItems();
                            }
                        }
                        case 3 -> cheats();
                        case 4 -> {
                            fast = !fast;
                            session.fast(fast);
                            screen.fast(fast);
                            resumeGame();
                        }
                        case 5 -> speeds();
                        case 6 -> holdButtons();
                        case 7 -> {
                            showControls = !showControls;
                            screen.controlsVisible(showControls);
                            resumeGame();
                        }
                        case 8 -> skinPicker();
                        case 9 -> mappings();
                        case 10 -> show(new AlertDialog.Builder(this).setTitle("Restart game?")
                                .setMessage("Progress since your last save may be lost.")
                                .setOnCancelListener(cancel -> resumeGame())
                                .setNegativeButton("Cancel", (cancel, w) -> showPauseItems())
                                .setPositiveButton("Restart", (confirm, w) -> {
                                    session.reset();
                                    resumeGame();
                                }));
                        case 11 -> screenshot();
                        case 12 -> {
                            Logs.share(this);
                            showPauseItems(); // Still there when the player comes back.
                        }
                        case 13 -> exitGame();
                    }
                })));
    }

    // Link play. Everyone needs EOS and a third-generation Pokemon game, on the same Wi-Fi or hotspot.

    private void linkMenu() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setOnCancelListener(d -> showPauseItems());
        if (linkOn) {
            show(builder.setTitle("Linked with friends")
                    .setMessage((linkNews == null ? "" : linkNews + "\n\n")
                            + "Battle or trade upstairs in a Pok\u00e9mon Center. Do not pause for long while linked: "
                            + "after a few seconds the other games give up.\n\nStopping restarts the game from its in-game save.")
                    .setNegativeButton("Back", (d, w) -> showPauseItems())
                    .setPositiveButton("Stop linking", (d, w) -> stopLink()));
            return;
        }
        builder.setTitle("Link with friends")
                .setMessage("Battle and trade with friends on the same Wi-Fi or hotspot. Everyone needs their own "
                        + "Ruby, Sapphire, Emerald, FireRed or LeafGreen, and EOS or RetroArch with the gpSP core, "
                        + "on iPhone, Android or a computer.\n\n"
                        + (session.onLinkCore() ? "" : "Save in the game first: linking restarts the game from its in-game save. ")
                        + "Save states are off while linked, and fast forward goes up to 2x.\n\n"
                        + "One phone hosts and the others join it. To join RetroArch, your friend starts the game "
                        + "with gpSP and picks Netplay, Host.")
                .setNegativeButton("Back", (d, w) -> showPauseItems())
                .setNeutralButton("Join", (d, w) -> findHosts())
                .setPositiveButton("Host", (d, w) -> startLink(null, 0));
        show(builder);
    }

    private void startLink(String host, int port) {
        linkOn = true;
        linkNews = host == null ? "Waiting for friends to join." : "Joining your friend.";
        session.startLink(host, port, game.title(), (news, ended) -> {
            linkNews = news;
            if (ended) linkOn = false;
            message(news);
        });
        if (host == null) {
            List<String> addresses = LinkSession.addresses();
            show(new AlertDialog.Builder(this).setTitle("Hosting")
                    .setMessage("Ask your friends to open the pause menu, tap Link with friends, then Join. "
                            + "In RetroArch, they start the game with the gpSP core, then go to Netplay, Connect "
                            + "to Netplay Host, and Refresh Netplay LAN List."
                            + (addresses.isEmpty() ? "\n\nThis phone is not on a Wi-Fi network or hotspot."
                            : "\n\nIf they do not see this phone, they can type " + String.join(" or ", addresses) + "."))
                    .setOnCancelListener(d -> resumeGame())
                    .setPositiveButton("Play", (d, w) -> resumeGame()));
        } else resumeGame();
    }

    private void stopLink() {
        linkOn = false;
        linkNews = null;
        session.stopLink(() -> message("Back to normal play, from the in-game save."));
        resumeGame();
    }

    /** Lists hosts on the network as they are found, for six seconds. */
    private void findHosts() {
        ArrayAdapter<LinkSession.Host> hosts = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        android.net.wifi.WifiManager wifi = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
        // Many phones drop broadcasts to save power unless an app asks for them.
        android.net.wifi.WifiManager.MulticastLock lock = wifi == null ? null : wifi.createMulticastLock("eos-link");
        if (lock != null) {
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        AlertDialog list = new AlertDialog.Builder(this).setTitle("Looking for friends\u2026")
                .setAdapter(hosts, (d, which) -> {
                    LinkSession.Host host = hosts.getItem(which);
                    if (host == null) return;
                    if (!host.linkable()) {
                        message("That RetroArch runs another core. Your friend needs to start the game with gpSP.");
                        linkMenu();
                        return;
                    }
                    startLink(host.address().getAddress().getHostAddress(), host.address().getPort());
                })
                .setNegativeButton("Back", (d, w) -> linkMenu())
                .setNeutralButton("Type address", (d, w) -> typeAddress())
                .setOnCancelListener(d -> linkMenu()).create();
        list.setOnDismissListener(d -> {
            if (linkFinder != null) linkFinder.interrupt();
            linkFinder = null;
            if (lock != null) lock.release();
            if (dialog == list) dialog = null;
        });
        dialog = list;
        list.show();
        Handler ui = new Handler(Looper.getMainLooper());
        linkFinder = LinkSession.find(6000, host -> ui.post(() -> {
            if (list.isShowing()) hosts.add(host);
        }), () -> ui.post(() -> {
            if (!list.isShowing()) return;
            list.setTitle(hosts.isEmpty() ? "No one found. Is your friend hosting on this Wi-Fi?" : "Pick your friend");
            if (hosts.isEmpty()) Logs.i("Link: no hosts answered");
        }));
    }

    private void typeAddress() {
        EditText field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_PHONE);
        field.setHint("192.168.1.5");
        int pad = Ui.dp(this, 20);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(pad, Ui.dp(this, 8), pad, 0);
        box.addView(field);
        show(new AlertDialog.Builder(this).setTitle("Friend\u2019s address")
                .setMessage("Your friend\u2019s phone shows it after they tap Host. For RetroArch, it is the "
                        + "device\u2019s Wi-Fi address; add :port if they changed RetroArch\u2019s netplay port.")
                .setView(box)
                .setOnCancelListener(d -> linkMenu())
                .setNegativeButton("Back", (d, w) -> linkMenu())
                .setPositiveButton("Join", (d, w) -> {
                    String text = field.getText().toString().trim();
                    int port = LinkSession.PORT;
                    int colon = text.lastIndexOf(':');
                    if (colon > 0) {
                        try {
                            port = Integer.parseInt(text.substring(colon + 1));
                        } catch (NumberFormatException bad) {
                            port = -1;
                        }
                        text = text.substring(0, colon);
                    }
                    if (!text.matches("\\d{1,3}(\\.\\d{1,3}){3}") || port <= 0 || port > 65535) {
                        message("Type the numbers your friend\u2019s phone shows, such as 192.168.1.5.");
                        typeAddress();
                        return;
                    }
                    startLink(text, port);
                }));
    }

    /** The FF key: fast forward on or off, as in the pause menu. */
    private void fastButton() {
        if (!ready || inMenu || session == null) return;
        fast = !fast;
        session.fast(fast);
        screen.fast(fast);
    }

    /** Holding FF: the speeds in a small box beside the key, while the game goes on. */
    private void pickSpeed(RectF key) {
        if (!ready || inMenu || session == null) return;
        closeSpeedPicker();
        int gap = Ui.dp(this, 6), width = Ui.dp(this, 64), height = Ui.dp(this, 48);
        LinearLayout box = Ui.column(this);
        box.setPadding(gap, gap, gap, gap);
        box.setBackground(Ui.rounded(this, 0xff0f0e15, 16));
        LinearLayout row = null;
        for (int i = 0; i < QUICK_SPEEDS.length; ++i) {
            if (i % 3 == 0) box.addView(row = new LinearLayout(this));
            float each = QUICK_SPEEDS[i];
            Button choice = Ui.button(this, speedName(each), each == speed);
            choice.setPadding(0, 0, 0, 0);
            choice.setOnClickListener(v -> {
                closeSpeedPicker();
                useSpeed(each);
            });
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(width, height);
            place.setMargins(gap / 2, gap / 2, gap / 2, gap / 2);
            row.addView(choice, place);
        }
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int boxWidth = box.getMeasuredWidth(), boxHeight = box.getMeasuredHeight();
        int[] origin = new int[2];
        screen.getLocationInWindow(origin);
        int x = Math.round(Math.max(gap, Math.min(key.centerX() - boxWidth / 2f, screen.getWidth() - boxWidth - gap)));
        int y = Math.round(key.top) - boxHeight - gap;
        if (y < gap) y = Math.round(Math.min(key.bottom + gap, screen.getHeight() - boxHeight - gap));
        // It takes no focus, as losing focus lets go of every button.
        speedPicker = new PopupWindow(box, boxWidth, boxHeight, false);
        speedPicker.setOutsideTouchable(true);
        speedPicker.showAtLocation(screen, Gravity.NO_GRAVITY, origin[0] + x, origin[1] + y);
    }

    private void closeSpeedPicker() {
        if (speedPicker != null) speedPicker.dismiss();
        speedPicker = null;
    }

    /** Remembers the speed for this console and turns fast forward on. */
    private void useSpeed(float chosen) {
        speed = chosen;
        playback.edit().putFloat("speed-" + game.console().name(), speed).apply();
        session.speed(speed);
        fast = true;
        session.fast(true);
        screen.fast(true);
    }

    /** The "EOS" button on the controller: pauses and shows the team, then Resume goes straight back. */
    private void teamButton() {
        if (!ready || inMenu || info == null) return;
        if (companion != null && screen.canDock()) {
            // In portrait the companion docks under the game, live, and this shows or hides it.
            docked = !docked;
            steppedAside = false;
            playback.edit().putBoolean(dockKey(), docked).apply();
            screen.docked(docked);
            refreshCompanion();
            return;
        }
        inMenu = true;
        clearInput();
        session.paused(true);
        gameInfo(true);
    }

    /**
     * The companion screen in a recognised game: the team and the player's whereabouts, read live from its
     * memory while paused. Closing it goes back to the game when it was opened with the "EOS" button, and
     * to the pause menu when it was opened from there.
     */
    private void gameInfo(boolean fromButton) {
        session.team(info, java.util.EnumSet.of(GameInfo.Part.DEX), team -> {
            if (!inMenu) return;
            Runnable close = fromButton ? this::resumeGame : this::showPauseItems;
            Dialog next = CompanionView.window(this, info, gameSettings, team, (parts, done) -> session.team(info, parts, done), close);
            dialog = next;
            next.setOnDismissListener(d -> {
                if (dialog == next) dialog = null;
                if (companion != null) companion.reloadRun();
            });
            next.show();
        });
    }

    private void screenshot() {
        pendingScreenshot = screen.screenshot();
        if (pendingScreenshot == null) {
            message("The game has no frame to capture.");
            showPauseItems();
            return;
        }
        Intent target = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/png").putExtra(Intent.EXTRA_TITLE, game.title() + ".png");
        startActivityForResult(target, CREATE_SCREENSHOT);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CREATE_SCREENSHOT) return;
        Bitmap screenshot = pendingScreenshot;
        pendingScreenshot = null;
        if (screenshot == null) return;
        if (result == RESULT_OK && data != null && data.getData() != null) {
            var uri = data.getData();
            CHEAT_LOOKUP.execute(() -> {
                String outcome = "Screenshot saved";
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null || !screenshot.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw new IOException("Could not write screenshot");
                    }
                } catch (IOException | RuntimeException failure) {
                    outcome = "Could not write screenshot";
                } finally {
                    screenshot.recycle();
                }
                final String text = outcome;
                runOnUiThread(() -> { if (!isDestroyed()) message(text); });
            });
        } else screenshot.recycle();
        if (session != null) resumeGame();
    }

    private void resumeGame() {
        inMenu = false;
        remapping = -1;
        session.paused(false);
        sendInput();
    }

    private void slots(boolean saving) {
        SaveStatesDialog states = new SaveStatesDialog(this, store, game, gameSettings, saving,
                new SaveStatesDialog.Listener() {
                    @Override public void save(String slot) { PlayerActivity.this.save(slot); }
                    @Override public void load(String slot) { PlayerActivity.this.load(slot); }
                });
        dialog = states;
        states.setOnCancelListener(d -> showPauseItems());
        states.setOnDismissListener(d -> { if (dialog == states) dialog = null; });
        states.show();
    }

    private void save(String slot) {
        if (SaveStatesDialog.locked(gameSettings, slot)) {
            message("This save slot is locked.");
            if (inMenu) resumeGame();
            return;
        }
        session.save(slot, success -> {
            message(success ? "State saved" : "The core could not save a state.");
            if (inMenu) resumeGame();
        });
    }

    private void load(String slot) {
        session.load(slot, success -> {
            message(success ? "State loaded" : "The state is missing or incompatible.");
            if (inMenu) resumeGame();
        });
    }

    private void cheats() {
        CheatsDialog editor = new CheatsDialog(this, store, game, cheats, CHEAT_LOOKUP,
                () -> session.cheats(cheats.active(game.console())));
        dialog = editor;
        editor.setOnCancelListener(d -> showPauseItems());
        editor.setOnDismissListener(d -> { if (dialog == editor) dialog = null; });
        editor.show();
    }

    private static String speedName(float speed) {
        return (speed == Math.rint(speed) ? Integer.toString((int) speed) : Float.toString(speed)) + "×";
    }

    private void speeds() {
        String[] names = new String[SPEEDS.length];
        int current = -1;
        for (int i = 0; i < SPEEDS.length; ++i) {
            names[i] = speedName(SPEEDS[i]);
            if (SPEEDS[i] == speed) current = i;
        }
        show(new AlertDialog.Builder(this).setTitle("Fast-forward speed for " + game.console().label)
                .setOnCancelListener(d -> resumeGame()).setNegativeButton("Back", (d, w) -> showPauseItems())
                .setSingleChoiceItems(names, current, (d, which) -> {
                    useSpeed(SPEEDS[which]);
                    d.dismiss();
                    resumeGame();
                }));
    }

    private void holdButtons() {
        int[] buttons;
        String[] labels;
        switch (game.console()) {
            case GENESIS -> {
                buttons = new int[]{PlayerView.Y, PlayerView.B, PlayerView.A};
                labels = new String[]{"A", "B", "C"};
            }
            case SNES, DS -> {
                buttons = new int[]{PlayerView.A, PlayerView.B, PlayerView.X, PlayerView.Y, PlayerView.L, PlayerView.R};
                labels = new String[]{"A", "B", "X", "Y", "L", "R"};
            }
            case GBA, N64 -> {
                buttons = new int[]{PlayerView.A, PlayerView.B, PlayerView.L, PlayerView.R};
                labels = new String[]{"A", "B", "L", "R"};
            }
            default -> {
                buttons = new int[]{PlayerView.A, PlayerView.B};
                labels = new String[]{"A", "B"};
            }
        }
        boolean[] selected = new boolean[buttons.length];
        for (int i = 0; i < buttons.length; ++i) selected[i] = (screen.held() & (1 << buttons[i])) != 0;
        show(new AlertDialog.Builder(this).setTitle("Hold buttons")
                .setMultiChoiceItems(labels, selected, (d, index, enabled) -> {
                    int mask = 1 << buttons[index];
                    screen.held(enabled ? screen.held() | mask : screen.held() & ~mask);
                }).setOnCancelListener(d -> resumeGame())
                .setNeutralButton("Release all", (d, w) -> {
                    screen.held(0);
                    resumeGame();
                }).setPositiveButton("Done", (d, w) -> resumeGame()));
    }

    private String keyMappingPrefix(InputDevice device) {
        String descriptor = device == null ? "keyboard" : device.getDescriptor();
        return "input-" + game.console().name() + "-" + descriptor + "-";
    }

    private void mappings() {
        show(new AlertDialog.Builder(this).setTitle("Map controller / keyboard")
                .setOnCancelListener(d -> resumeGame())
                .setNegativeButton("Back", (d, w) -> showPauseItems())
                .setItems(MAPPING_NAMES, (d, which) -> {
                    remapping = MAPPING_IDS[which];
                    AlertDialog capture = new AlertDialog.Builder(this).setTitle(MAPPING_NAMES[which])
                            .setMessage("Press a key or button on the connected controller.")
                            .setNegativeButton("Cancel", (cancel, w) -> {
                                remapping = -1;
                                mappings();
                            }).setOnCancelListener(cancel -> resumeGame()).create();
                    capture.setOnKeyListener((target, code, event) -> {
                        if (code == KeyEvent.KEYCODE_ESCAPE) return false;
                        if (!KeyEvent.isGamepadButton(code) && !event.isFromSource(InputDevice.SOURCE_KEYBOARD)) return false;
                        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0) return true;
                        String prefix = keyMappingPrefix(event.getDevice());
                        SharedPreferences.Editor editor = controllerSettings.edit();
                        for (var entry : controllerSettings.getAll().entrySet()) {
                            if (entry.getKey().startsWith(prefix) && entry.getValue() instanceof Integer value
                                    && value == remapping) editor.remove(entry.getKey());
                        }
                        editor.putInt(prefix + code, remapping).apply();
                        remapping = -1;
                        capture.dismiss();
                        mappings();
                        return true;
                    });
                    dialog = capture;
                    capture.show();
                }));
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (!ready || inMenu) return super.dispatchKeyEvent(event);
        int code = event.getKeyCode(), fallback = defaultButton(code);
        int mapped = controllerSettings.getInt(keyMappingPrefix(event.getDevice()) + code, fallback);
        if (mapped < 0) return super.dispatchKeyEvent(event);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (mapped >= QUICK_SAVE) {
            if (down && event.getRepeatCount() == 0) {
                if (mapped == QUICK_SAVE) save("quick");
                else if (mapped == QUICK_LOAD) load("quick");
                else if (mapped == PAUSE) pauseMenu();
            }
            if (mapped == FAST_FORWARD) session.fast(down || fast);
        } else {
            setController(event.getDeviceId());
            int bit = 1 << mapped;
            physicalButtons = down ? physicalButtons | bit : physicalButtons & ~bit;
            sendInput();
        }
        return true;
    }

    /** What a key or controller button does until the player maps it, or -1. */
    static int defaultButton(int code) {
        return switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_Z -> PlayerView.A;
            case KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_X -> PlayerView.B;
            case KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_A -> PlayerView.X;
            case KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_S -> PlayerView.Y;
            case KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_Q -> PlayerView.L;
            case KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_W -> PlayerView.R;
            case KeyEvent.KEYCODE_BUTTON_L2 -> PlayerView.L2;
            case KeyEvent.KEYCODE_BUTTON_R2 -> PlayerView.R2;
            case KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER -> PlayerView.START;
            case KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_SHIFT_RIGHT -> PlayerView.SELECT;
            case KeyEvent.KEYCODE_DPAD_UP -> PlayerView.UP;
            case KeyEvent.KEYCODE_DPAD_DOWN -> PlayerView.DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT -> PlayerView.LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT -> PlayerView.RIGHT;
            case KeyEvent.KEYCODE_F5 -> QUICK_SAVE;
            case KeyEvent.KEYCODE_F8 -> QUICK_LOAD;
            case KeyEvent.KEYCODE_TAB -> FAST_FORWARD;
            case KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_ESCAPE -> PAUSE;
            default -> -1;
        };
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (!ready || inMenu || !event.isFromSource(InputDevice.SOURCE_JOYSTICK)
                || event.getActionMasked() != MotionEvent.ACTION_MOVE) return super.dispatchGenericMotionEvent(event);
        setController(event.getDeviceId());
        x = axis(event, MotionEvent.AXIS_X);
        y = axis(event, MotionEvent.AXIS_Y);
        cx = axis(event, MotionEvent.AXIS_Z);
        cy = axis(event, MotionEvent.AXIS_RZ);
        float dx = event.getAxisValue(MotionEvent.AXIS_HAT_X), dy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        if (game.console() != Console.N64) {
            if (dx == 0) dx = x / 32767f;
            if (dy == 0) dy = y / 32767f;
        }
        dpad = (dx < -.45f ? 1 << PlayerView.LEFT : 0) | (dx > .45f ? 1 << PlayerView.RIGHT : 0)
                | (dy < -.45f ? 1 << PlayerView.UP : 0) | (dy > .45f ? 1 << PlayerView.DOWN : 0);
        sendInput();
        return true;
    }

    static int axis(MotionEvent event, int axis) {
        float value = event.getAxisValue(axis);
        if (event.getDevice() == null) return 0;
        InputDevice.MotionRange range = event.getDevice().getMotionRange(axis, event.getSource());
        return range == null || Math.abs(value) <= Math.max(range.getFlat(), .13f) ? 0 : PlayerView.axis(value);
    }

    private void setController(int id) {
        if (controllerId != id) {
            physicalButtons = dpad = x = y = cx = cy = 0;
            controllerId = id;
        }
    }

    @Override public void onInputDeviceAdded(int id) {}
    @Override public void onInputDeviceChanged(int id) { onInputDeviceRemoved(id); }
    @Override public void onInputDeviceRemoved(int id) {
        if (controllerId == id) clearInput();
    }

    private void startMotionSensors() {
        if (game.console() != Console.GBA || !getIntent().getBooleanExtra("motion", false)) return;
        motionSensors = getSystemService(SensorManager.class);
        if (motionSensors == null) return;
        Sensor tilt = motionSensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        Sensor rotation = motionSensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if (tilt != null) motionSensors.registerListener(this, tilt, SensorManager.SENSOR_DELAY_GAME);
        if (rotation != null) motionSensors.registerListener(this, rotation, SensorManager.SENSOR_DELAY_GAME);
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            gyro = PlayerView.axis(-event.values[2] / 4f);
        } else {
            float ax = event.values[0] / SensorManager.GRAVITY_EARTH;
            float ay = event.values[1] / SensorManager.GRAVITY_EARTH;
            int rotation = getWindowManager().getDefaultDisplay().getRotation();
            switch (rotation) {
                case Surface.ROTATION_0 -> { tiltX = PlayerView.axis(ax); tiltY = PlayerView.axis(-ay); }
                case Surface.ROTATION_90 -> { tiltX = PlayerView.axis(-ay); tiltY = PlayerView.axis(-ax); }
                case Surface.ROTATION_180 -> { tiltX = PlayerView.axis(-ax); tiltY = PlayerView.axis(ay); }
                case Surface.ROTATION_270 -> { tiltX = PlayerView.axis(ay); tiltY = PlayerView.axis(ax); }
                default -> { tiltX = 0; tiltY = 0; }
            }
        }
        sendInput();
    }

    private void clearInput() {
        if (screen == null) return;
        closeSpeedPicker();
        screen.clearTouches();
        physicalButtons = dpad = x = y = cx = cy = 0;
        controllerId = -1;
        if (session != null) {
            session.fast(fast);
            session.input(EmulatorSession.Input.NONE);
        }
    }

    private void sendInput() {
        if (session == null || inMenu) return;
        var touch = screen.touchInput();
        int buttons = touch.buttons() | physicalButtons | dpad;
        if (game.console() == Console.N64) {
            int a = 1 << PlayerView.A, b = 1 << PlayerView.B, y = 1 << PlayerView.Y;
            int n64FaceButtons = ((buttons & a) != 0 ? b : 0) | ((buttons & b) != 0 ? y : 0);
            buttons = (buttons & ~(a | b | y)) | n64FaceButtons;
        }
        session.input(new EmulatorSession.Input(buttons,
                touch.x() == 0 ? x == 0 ? gyro : x : touch.x(), touch.y() == 0 ? y : touch.y(),
                touch.cx() == 0 ? cx == 0 ? tiltX : cx : touch.cx(),
                touch.cy() == 0 ? cy == 0 ? tiltY : cy : touch.cy(),
                touch.touchX(), touch.touchY(), touch.touching()));
    }
}
