package org.delta.android;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;

@SuppressLint("ViewConstructor") // Created programmatically with the active console and input handlers.
final class PlayerView extends View {
    static final int B = 0, Y = 1, SELECT = 2, START = 3, UP = 4, DOWN = 5,
            LEFT = 6, RIGHT = 7, A = 8, X = 9, L = 10, R = 11, L2 = 12, R2 = 13;
    private static final int DIRECTION = -1, ANALOG = -2, CLEFT = -3, CRIGHT = -4, CUP = -5, CDOWN = -6;
    /** The "EOS" button: opens the team in games EOS can read. Not a game button, so it presses nothing. */
    private static final int TEAM = -7;
    /** Fast forward, on and off; not a game button either. */
    private static final int FAST = -8;

    private final Console console;
    private final boolean smooth, haptics;
    private final Runnable inputChanged;
    private final Runnable menuRequested;
    private final Object frameLock = new Object();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint videoPaint = new Paint();
    private final RectF display = new RectF(), picture = new RectF();
    private final RectF skinArea = new RectF();
    /** The bottom DS screen when it stands in the right panel in place of the round buttons; empty otherwise. */
    private final RectF touchArea = new RectF();
    private final Rect skinSource = new Rect();
    private final ArrayList<Control> controls = new ArrayList<>();
    private final SparseArray<Finger> fingers = new SparseArray<>();
    private final SparseArray<SkinFinger> skinFingers = new SparseArray<>();
    private ControllerSkin.Layout skin;
    private BuiltInSkin style = BuiltInSkin.CLASSIC;
    private BuiltInSkin.Theme theme;
    private float opacity = .6f;
    private final Paint artPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private Bitmap frame, spare;
    private float aspect = 4f / 3f;
    private boolean showControls = true, collapsed, topOnly, touchPanel;
    private ScreenPlacement screenPlacement;
    private float panelTop, panelSide, rightSide, screensY;
    private int held;
    private SurfaceHolder video;
    private boolean videoReady;
    private int frameWidth, frameHeight;
    private float frameAspect;
    private final Path shape = new Path();
    private MenuPlacement menuPlacement;
    private Runnable teamRequested;
    private Runnable fastRequested;
    /** Told where the FF key is when it is held down; null when holding it does nothing special. */
    private java.util.function.Consumer<RectF> fastHeld;
    /** The finger that held FF long enough, so that lifting it does not also switch fast forward; -1 for none. */
    private int fastFinger = -1;
    private final Runnable fastHold = this::holdFast;
    private boolean fastOn;
    private boolean docked;
    private final RectF dock = new RectF();
    private java.util.function.Consumer<RectF> dockPlacement;

    /** Told where the picture belongs when something else draws it; null when this view does. */
    private java.util.function.Consumer<RectF> picturePlacement;

    /** Where the pause button and the panel's collapse tab belong (their centres). */
    interface MenuPlacement {
        void place(float x, float y, boolean skinHasMenu, float tabX, float tabY, boolean tab);
    }

    /** Where the DS buttons belong (their centres): the one that hides the bottom screen, and the one for the touch panel. */
    interface ScreenPlacement { void place(float x, float y, float touchX, boolean touch); }

    void screenPlacement(ScreenPlacement placement) { screenPlacement = placement; }

    void menuPlacement(MenuPlacement placement) { menuPlacement = placement; }

    /** For the 3DS core, which draws its own picture: called with the place for it after each layout. */
    void picturePlacement(java.util.function.Consumer<RectF> placement) {
        picturePlacement = placement;
        relayout();
    }

    /** The shape of a picture that something else draws. */
    void pictureShape(float ratio) {
        if (ratio == aspect || !(ratio > 0)) return;
        synchronized (frameLock) { aspect = ratio; }
        relayout();
    }

    /** Where the docked companion goes, empty when there is no room for it; called after each layout. */
    void dockPlacement(java.util.function.Consumer<RectF> placement) { dockPlacement = placement; }

    /**
     * Docks the companion between the picture and the buttons, in portrait with the built-in controller,
     * with the picture at the top. On DS and 3DS it takes the bottom screen's place until it is closed again.
     */
    void docked(boolean on) {
        if (docked == on) return;
        synchronized (frameLock) { docked = on; }
        clearTouches();
        relayout();
    }

    /** Whether the companion can dock in the current layout. */
    boolean canDock() { return showControls && !usingSkin() && !collapsed && !wide(); }

    /** Shows an FF key in portrait, which runs [requested]; it lights up while [fast] says fast forward is on. */
    void fastButton(Runnable requested) {
        fastRequested = requested;
        relayout();
    }

    /** Runs [held] with the FF key's place when a finger rests on it. */
    void fastHeld(java.util.function.Consumer<RectF> held) { fastHeld = held; }

    private void holdFast() {
        for (int i = 0; i < fingers.size(); ++i) {
            Control control = fingers.valueAt(i).control;
            if (control == null || control.id != FAST) continue;
            fastFinger = fingers.keyAt(i);
            if (haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            fastHeld.accept(new RectF(control.bounds));
            return;
        }
    }

    void fast(boolean on) {
        fastOn = on;
        invalidate();
    }

    /** Shows the "EOS" button, which runs [requested]; on DS it takes the Mic button's place. */
    void teamButton(Runnable requested) {
        teamRequested = requested;
        requestLayout();
        invalidate();
    }

    // The game picture lives on its own surface behind this view. This view only draws the
    // controller, with a hole where the picture shows through, so it repaints on input alone.
    void videoSurface(SurfaceView view) {
        video = view.getHolder();
        video.addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {}
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                synchronized (frameLock) {
                    videoReady = true;
                    present();
                }
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                synchronized (frameLock) { videoReady = false; }
            }
        });
    }

    private record Control(int id, String label, RectF bounds, boolean round) {}
    private record Finger(Control control, float x, float y, boolean screen) {}
    private record SkinFinger(float x, float y) {}

    PlayerView(Context context, Console console, boolean smooth, boolean haptics, Runnable inputChanged,
               Runnable menuRequested) {
        super(context);
        this.console = console;
        theme = style.theme(console);
        this.smooth = smooth;
        this.haptics = haptics;
        this.inputChanged = inputChanged;
        this.menuRequested = menuRequested;
        videoPaint.setFilterBitmap(smooth);
        setContentDescription("Game screen and touch controller");
        setFocusable(true);
    }

    void accept(int[] pixels, int width, int height, float ratio) {
        synchronized (frameLock) {
            if (spare == null || spare.getWidth() != width || spare.getHeight() != height) {
                spare = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }
            spare.setPixels(pixels, 0, width, 0, 0, width, height);
            Bitmap previous = frame;
            frame = spare;
            spare = previous;
            aspect = ratio;
            if (width != frameWidth || height != frameHeight || ratio != frameAspect) {
                frameWidth = width;
                frameHeight = height;
                frameAspect = ratio;
                post(() -> {
                    if (collapsed || topOnly || docked) relayout(); // The buttons make room for the picture's shape.
                    else {
                        synchronized (frameLock) {
                            fitPicture();
                            present();
                        }
                        invalidate();
                    }
                });
            }
            present();
        }
    }

    /** Draws the latest frame to the video surface. Callers hold frameLock. */
    private void present() {
        if (!videoReady || frame == null) return;
        Canvas canvas = video.getSurface().isValid() ? video.lockHardwareCanvas() : null;
        if (canvas == null) return;
        try {
            canvas.drawColor(Color.BLACK);
            if (usingSkin() && !skin.screens().isEmpty()) {
                for (ControllerSkin.Screen screen : skin.screens()) {
                    RectF target = skinRect(screen.target());
                    RectF origin = screen.source();
                    if (origin == null) canvas.drawBitmap(frame, null, target, videoPaint);
                    else {
                        skinSource.set(Math.max(0, Math.round(origin.left)),
                                Math.max(0, Math.round(origin.top)), Math.min(frame.getWidth(), Math.round(origin.right)),
                                Math.min(frame.getHeight(), Math.round(origin.bottom)));
                        if (!skinSource.isEmpty()) canvas.drawBitmap(frame, skinSource, target, videoPaint);
                    }
                }
            } else if (!picture.isEmpty()) {
                // The DS picture is its two screens stacked, top one first.
                if (upperOnly()) drawHalf(canvas, picture, 0);
                else canvas.drawBitmap(frame, null, picture, videoPaint);
                if (!touchArea.isEmpty()) drawHalf(canvas, touchArea, frame.getHeight() / 2);
            }
        } finally {
            video.unlockCanvasAndPost(canvas);
        }
    }

    /** Draws one DS screen, whose first row is {@code from}. */
    private void drawHalf(Canvas canvas, RectF target, int from) {
        int half = frame.getHeight() / 2;
        if (!smooth) {
            skinSource.set(0, from, frame.getWidth(), from + half);
            canvas.drawBitmap(frame, skinSource, target, videoPaint);
            return;
        }
        // Smoothing blends neighboring rows, so stop half a row short of the other screen or it shows as a line.
        float first = from == 0 ? 0 : from + .5f, scale = target.height() / (half - .5f);
        canvas.save();
        canvas.clipRect(target);
        canvas.translate(target.left, target.top - first * scale);
        canvas.scale(target.width() / frame.getWidth(), scale);
        canvas.drawBitmap(frame, 0, 0, videoPaint);
        canvas.restore();
    }

    private RectF skinRect(RectF target) {
        return new RectF(skinArea.left + target.left * skinArea.width(),
                skinArea.top + target.top * skinArea.height(),
                skinArea.left + target.right * skinArea.width(),
                skinArea.top + target.bottom * skinArea.height());
    }

    private void fitPicture() {
        if (usingSkin() && !skin.screens().isEmpty()) {
            picture.set(skinRect(skin.screens().get(skin.screens().size() - 1).target()));
            return;
        }
        if (frame == null && picturePlacement == null || display.width() <= 0 || display.height() <= 0) {
            picture.setEmpty();
            return;
        }
        float width = Math.min(display.width(), display.height() * shape());
        float height = width / shape();
        float top = display.centerY() - height / 2;
        picture.set(display.centerX() - width / 2, top, display.centerX() + width / 2, top + height);
    }

    Bitmap screenshot() {
        synchronized (frameLock) {
            return frame == null ? null : frame.copy(Bitmap.Config.ARGB_8888, false);
        }
    }

    Bitmap thumbnail() {
        synchronized (frameLock) {
            if (frame == null || !(aspect > 0)) return null;
            int width = aspect >= 1 ? 320 : Math.max(1, Math.round(320 * aspect));
            int height = aspect >= 1 ? Math.max(1, Math.round(320 / aspect)) : 320;
            Bitmap small = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            new Canvas(small).drawBitmap(frame, null, new Rect(0, 0, width, height), new Paint(Paint.FILTER_BITMAP_FLAG));
            return small;
        }
    }

    void controlsVisible(boolean visible) {
        showControls = visible;
        clearTouches();
        relayout();
    }

    /** Hides the controller panel, leaving see-through buttons and a bigger picture. */
    void collapsed(boolean hidden) {
        if (collapsed == hidden) return;
        synchronized (frameLock) { collapsed = hidden; }
        theme = look().theme(console);
        clearTouches();
        relayout();
        inputChanged.run();
    }

    /** Shows only the top DS screen, enlarged. */
    void topOnly(boolean only) {
        if (console != Console.DS || topOnly == only) return;
        synchronized (frameLock) { topOnly = only; }
        clearTouches();
        relayout();
        inputChanged.run();
    }

    /** Puts the bottom DS screen in the right panel, instead of the round buttons, while only the top one is enlarged. */
    void touchPanel(boolean shown) {
        if (touchPanel == shown) return;
        synchronized (frameLock) { touchPanel = shown; }
        clearTouches();
        relayout();
        inputChanged.run();
    }

    private boolean touchOpen() { return touchPanel && topOnly && showControls && wide(); }

    /** Width over height of the picture as shown. */
    private float shape() {
        float ratio = aspect > 0 ? aspect : 4f / 3f;
        return upperOnly() ? ratio * 2 : ratio;
    }

    private BuiltInSkin look() { return collapsed && !style.keepsButtons() ? BuiltInSkin.CLEAR : style; }

    private boolean retro() { return style == BuiltInSkin.RETRO; }

    /** Retro on two-button consoles: level buttons on square plates, as on early game pads. */
    private boolean squarePlates() {
        return retro() && (console == Console.NES || console == Console.GBC || console == Console.GBA);
    }

    /** Whether the Retro body is on screen, so the buttons placed over it can match. */
    boolean retroBody() { return showControls && !usingSkin() && retro() && !collapsed; }

    /** The skin whose body is on screen, or null when the app's buttons sit over the game. */
    BuiltInSkin body() { return showControls && !usingSkin() && !collapsed ? style : null; }

    private boolean wide() { return getWidth() > getHeight() * 1.15f; }

    void skin(ControllerSkin.Layout layout) {
        synchronized (frameLock) { skin = layout; }
        clearTouches();
        relayout();
        inputChanged.run();
    }

    void style(BuiltInSkin chosen) {
        style = chosen;
        theme = look().theme(console);
        relayout();
    }

    /** How solid see-through controls are, from 0 to 1. */
    void opacity(float value) {
        opacity = value;
        invalidate();
    }

    private boolean usingSkin() { return showControls && !collapsed && !topOnly && skin != null; }

    void clearTouches() {
        removeCallbacks(fastHold);
        fastFinger = -1;
        fingers.clear();
        skinFingers.clear();
        invalidate();
    }

    int held() { return held; }
    void held(int buttons) {
        held = buttons;
        invalidate();
    }

    EmulatorSession.Input touchInput() {
        if (usingSkin()) return skinInput();
        int buttons = held, x = 0, y = 0, cx = 0, cy = 0, touchX = 0, touchY = 0;
        boolean touching = false;
        for (int i = 0; i < fingers.size(); i++) {
            Finger finger = fingers.valueAt(i);
            if (finger.screen && !touchArea.isEmpty()) {
                // The game sees both screens as one tall picture, with this one as the lower half.
                touchX = axis((finger.x - touchArea.centerX()) / (touchArea.width() / 2));
                touchY = axis(Math.max(0, (finger.y - touchArea.top) / touchArea.height()));
                touching = true;
                continue;
            }
            if (finger.screen) {
                touchX = axis((finger.x - picture.centerX()) / Math.max(1, picture.width() / 2));
                touchY = axis((finger.y - picture.centerY()) / Math.max(1, picture.height() / 2));
                touching = true;
                continue;
            }
            Control control = finger.control;
            if (control == null) continue;
            int id = control.id;
            if (id >= 0) buttons |= 1 << id;
            else if (id == CLEFT) cx = -32767;
            else if (id == CRIGHT) cx = 32767;
            else if (id == CUP) cy = -32767;
            else if (id == CDOWN) cy = 32767;
            else {
                float dx = (finger.x - control.bounds.centerX()) / (control.bounds.width() / 2);
                float dy = (finger.y - control.bounds.centerY()) / (control.bounds.height() / 2);
                if (id == ANALOG) {
                    if (Math.abs(dx) > 0.13f || Math.abs(dy) > 0.13f) {
                        x = axis(dx);
                        y = axis(dy);
                    }
                } else {
                    if (dx < -0.24f) buttons |= 1 << LEFT;
                    if (dx > 0.24f) buttons |= 1 << RIGHT;
                    if (dy < -0.24f) buttons |= 1 << UP;
                    if (dy > 0.24f) buttons |= 1 << DOWN;
                }
            }
        }
        return new EmulatorSession.Input(buttons, x, y, cx, cy, touchX, touchY, touching);
    }

    private EmulatorSession.Input skinInput() {
        int mask = held, x = 0, y = 0, cx = 0, cy = 0, tx = 0, ty = 0;
        boolean touch = false;
        for (int i = 0; i < skinFingers.size(); i++) {
            SkinFinger finger = skinFingers.valueAt(i);
            for (ControllerSkin.Button button : skin.buttons()) {
                RectF box = button.frame();
                if (!box.contains(finger.x, finger.y)) continue;
                float dx = 2 * (finger.x - box.centerX()) / box.width();
                float dy = 2 * (finger.y - box.centerY()) / box.height();
                if (button.touch()) {
                    touch = true;
                    tx = axis(dx);
                    ty = axis((dy + 1) / 2);
                } else if (button.analog()) {
                    x = axis(dx);
                    y = axis(dy);
                } else if (button.directional()) {
                    if (dy < -.24f) mask |= skinButton(button.inputs()[0]);
                    if (dy > .24f) mask |= skinButton(button.inputs()[1]);
                    if (dx < -.24f) mask |= skinButton(button.inputs()[2]);
                    if (dx > .24f) mask |= skinButton(button.inputs()[3]);
                } else {
                    for (String input : button.inputs()) {
                        mask |= skinButton(input);
                        if ("cleft".equals(input)) cx = -32767;
                        if ("cright".equals(input)) cx = 32767;
                        if ("cup".equals(input)) cy = -32767;
                        if ("cdown".equals(input)) cy = 32767;
                    }
                }
            }
        }
        return new EmulatorSession.Input(mask, x, y, cx, cy, tx, ty, touch);
    }

    private int skinButton(String name) {
        int button = switch (name) {
            case "a" -> console == Console.GENESIS ? Y : A;
            case "b" -> B;
            case "c" -> console == Console.GENESIS ? A : -1;
            case "x" -> X;
            case "y" -> Y;
            case "l" -> L;
            case "r" -> R;
            case "z" -> L2;
            case "mic", "microphone" -> L2;
            case "select" -> SELECT;
            case "start" -> START;
            case "up" -> UP;
            case "down" -> DOWN;
            case "left" -> LEFT;
            case "right" -> RIGHT;
            default -> -1;
        };
        return button < 0 ? 0 : 1 << button;
    }

    static int axis(float value) { return (int) (32767 * Math.max(-1f, Math.min(1f, value))); }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        clearTouches();
        relayout();
        inputChanged.run();
    }

    /** Places everything again, and tells everyone who asked where it went. */
    void relayout() {
        synchronized (frameLock) {
            layoutControls();
            fitPicture();
            if (console == Console.N3DS && docked && canDock() && !picture.isEmpty()) {
                // Both screens are one picture there, so the companion covers its lower half, the touch screen.
                dock.set(0, picture.centerY(), getWidth(), panelTop);
            }
            present();
        }
        placeMenu();
        if (dockPlacement != null) dockPlacement.accept(new RectF(dock));
        if (picturePlacement != null) picturePlacement.accept(new RectF(picture));
        invalidate();
    }

    private void placeMenu() {
        float w = getWidth(), h = getHeight();
        if (menuPlacement == null || w < 1 || h < 1) return;
        float inset = Ui.dp(getContext(), 28);
        if (usingSkin()) {
            boolean hasMenu = false;
            for (ControllerSkin.Button button : skin.buttons()) {
                for (String input : button.inputs()) hasMenu |= "menu".equals(input);
            }
            float[] tab = skinTab(w, h, inset, hasMenu, null), other = skinTab(w, h, inset, hasMenu, tab);
            placeScreenButton(other[0], other[1]);
            menuPlacement.place(w - inset * 1.7f, inset, hasMenu, tab[0], tab[1], true);
        } else if (showControls && wide()) {
            // Keep clear of the Retro panel's edge.
            float edge = retroBody() ? Ui.dp(getContext(), 7) : 0, y = inset + edge;
            float x = inset * 1.7f + edge, beside = x + Ui.dp(getContext(), 70); // 10dp between Pause and the tab.
            // On the left panel's inner edge, or right beside Pause once the panels are gone.
            float tab = collapsed || style == BuiltInSkin.CLEAR ? beside
                    : Math.max(beside, panelSide - Ui.dp(getContext(), 32) - edge);
            menuPlacement.place(x, y, false, tab, y, true);
            // On the right panel's inner edge, at least 10dp from the screens button.
            float touch = w - x - Ui.dp(getContext(), 86);
            if (!collapsed && style != BuiltInSkin.CLEAR) touch = Math.min(touch, w - rightSide + Ui.dp(getContext(), 48) + edge);
            if (screenPlacement != null) screenPlacement.place(w - x, y, touch, topOnly);
        } else if (showControls) {
            float y = panelTop + inset + (retroBody() ? Ui.dp(getContext(), 4) : 0);
            float mic = y, micX = w / 2, select = h;
            for (Control control : controls) {
                if (control.id == L2 || control.id == TEAM) {
                    mic = control.bounds.bottom;
                    micX = control.bounds.centerX();
                }
                if (control.id == SELECT) select = control.bounds.top;
            }
            // Where the rows left room for it, or in the gap under Mic.
            placeScreenButton(micX, screensY != 0 ? screensY : (mic + select) / 2);
            // Pause (76dp) and the tab (44dp), 10dp apart, centered together between L and R.
            menuPlacement.place(w / 2 - Ui.dp(getContext(), 27), y, false, w / 2 + Ui.dp(getContext(), 43), y, true);
        } else {
            placeScreenButton(w - inset * 1.7f, inset);
            menuPlacement.place(inset * 1.7f, inset, false, 0, 0, false); // Corner, clear of the picture.
        }
    }

    private void placeScreenButton(float x, float y) {
        if (screenPlacement != null) screenPlacement.place(x, y, x, false);
    }

    /** A spot for the collapse tab where it cannot steal touches from an imported skin's buttons. */
    private float[] skinTab(float w, float h, float inset, boolean hasMenu, float[] taken) {
        float[][] spots = {{w - inset * (hasMenu ? 1.1f : 4.1f), inset}, {inset * 1.1f, inset}, {w / 3, inset},
                {w * 2 / 3, inset}, {w / 2, inset}, {w / 2, h - inset}, {w - inset * 1.1f, h - inset},
                {inset * 1.1f, h - inset}};
        for (float[] spot : spots) {
            RectF area = new RectF(spot[0] - inset, spot[1] - inset, spot[0] + inset, spot[1] + inset);
            boolean free = taken == null || taken[0] != spot[0] || taken[1] != spot[1];
            for (ControllerSkin.Button button : skin.buttons()) free &= !RectF.intersects(area, skinRect(button.frame()));
            if (free) return spot;
        }
        return spots[0];
    }

    /** Whether only the top DS screen shows: by choice, or because the companion takes the bottom one's place. */
    private boolean upperOnly() { return topOnly || console == Console.DS && !dock.isEmpty(); }

    private void layoutControls() {
        controls.clear();
        touchArea.setEmpty();
        dock.setEmpty();
        screensY = 0;
        float w = getWidth(), h = getHeight();
        if (w < 1 || h < 1) return;
        float margin = 0;
        display.set(0, 0, w, h);
        if (usingSkin()) {
            float artWidth = Math.min(w, h * skin.aspect()), artHeight = artWidth / skin.aspect();
            skinArea.set((w - artWidth) / 2, (h - artHeight) / 2, (w + artWidth) / 2, (h + artHeight) / 2);
            if (skin.screens().isEmpty() && !skin.translucent()) {
                artHeight = Math.min(h * .50f, w / skin.aspect());
                artWidth = artHeight * skin.aspect();
                skinArea.set((w - artWidth) / 2, h - artHeight, (w + artWidth) / 2, h);
                display.bottom = skinArea.top - margin;
            }
            return;
        }
        if (!showControls) return;
        float shape = shape();
        if (wide()) {
            panelSide = Math.min(w * 0.27f, h * 0.62f);
            if (collapsed) {
                // Keep to the black bars beside the picture where they are wide enough to play on.
                float bars = (w - Math.min(w, h * shape)) / 2;
                panelSide = Math.min(panelSide, Math.max(bars, h * .36f));
            } else if (style != BuiltInSkin.CLEAR) {
                // See-through controls float over a full-size picture.
                display.set(panelSide, margin, w - panelSide, h - margin);
            }
            rightSide = panelSide;
            if (touchOpen()) {
                layoutTouchPanel(w, h, shape);
                return;
            }
            if (console == Console.N3DS) placeSideways(panelSide, w, h);
            else placeControls(panelSide / 2, w - panelSide / 2, h * 0.14f, panelSide, h * 0.82f, true);
        } else {
            float area = Math.min(h * (console == Console.DS && !topOnly ? .31f : .41f), w * .65f);
            if (console == Console.N3DS) {
                // Two sticks' worth of controls need more height, so they get what the picture leaves.
                area = Math.min(w * .95f, Math.max(h * .36f, Math.min(h * .46f, h - w / shape)));
                if (collapsed) area = Math.min(area, Math.max(h * .34f, h - w / shape));
                display.bottom = h - area;
            } else if (docked && !collapsed) {
                // The picture keeps the top and the companion takes what is left above the buttons. On DS it
                // stands in for the bottom screen, as three pieces stacked would leave none of them enough room.
                if (console == Console.DS && !topOnly) shape *= 2;
                area = Math.min(h * .30f, w * .66f);
                float tall = Math.min(w / shape, h * .34f);
                display.bottom = tall;
                dock.set(0, tall, w, h - area);
            } else if (collapsed) {
                // Center the picture if the buttons fit beneath it; otherwise stack it above them.
                float tall = Math.min(h, w / shape);
                area = Math.min(area, Math.max(h * .24f, (h - tall) / 2));
                if ((h + tall) / 2 > h - area) display.bottom = h - area;
            } else display.bottom = h - area - margin;
            panelTop = h - area;
            boolean rows = !dock.isEmpty() || !collapsed && (console == Console.DS || console == Console.GBA);
            if (console == Console.N3DS) placeUpright(w, h - area, area);
            else if (!rows) placeControls(w * .23f, w * .77f, h - area, w * .42f, area, false);
            else placeRows(w * .23f, w * .77f, h - area, area);
        }
    }

    /** The D-pad side gives up its spare width, so the top screen keeps its size and the touch screen gets more room. */
    private void layoutTouchPanel(float w, float h, float shape) {
        float usual = Math.min(w * .27f, h * .62f), width = collapsed ? panelSide : usual;
        float edge = Ui.dp(getContext(), retro() && !collapsed ? 14 : 8);
        panelSide = Math.min(usual, Math.max(width * .74f + Ui.dp(getContext(), 30), Ui.dp(getContext(), 154)));
        rightSide = usual * 2 - panelSide;
        display.set(panelSide, 0, w - rightSide, h);
        placeControls(panelSide / 2, w - rightSide / 2, h * .14f, width, h * .82f, true);
        controls.removeIf(control -> control.id == A || control.id == B || control.id == X || control.id == Y);
        float top = 0, bottom = h;
        for (Control control : controls) {
            if (control.id == R) top = control.bounds.bottom + edge;
            if (control.id == START) bottom = control.bounds.top - edge * 1.5f;
        }
        float wide = Math.min(rightSide - edge * 2, (bottom - top) * shape), tall = wide / shape;
        float x = w - rightSide / 2, y = (top + bottom) / 2;
        touchArea.set(x - wide / 2, y - tall / 2, x + wide / 2, y + tall / 2);
    }

    private void placeControls(float left, float right, float top, float width, float height, boolean wide) {
        boolean shallow = collapsed && !wide, sideways = collapsed && wide;
        float size = Math.min(Math.min(width * .34f, height * (shallow ? .22f : .27f)), Ui.dp(getContext(), 56));
        float pad = Math.min(width * .74f, height * (shallow ? .52f : sideways ? .54f : .59f));
        float center = top + height * (sideways ? retro() ? .53f : .56f : .49f); // Thumbs rest lower when held sideways.
        boolean shoulders = console == Console.SNES || console == Console.N64 || console == Console.GBA || console == Console.DS;
        if (shoulders) {
            float r = console == Console.N64 && sideways ? right + size * .36f : right; // Leaves room for Z.
            float shoulder = size * 1.45f, l = left;
            if (!wide) {
                // Keep L and R a clear gap from Pause and the collapse tab, which sit between them.
                float edge = Ui.dp(getContext(), 10), inner = getWidth() / 2f - Ui.dp(getContext(), 65 + 12);
                shoulder = Math.min(shoulder, inner - edge);
                l = Math.min(left, inner - shoulder / 2);
                r = Math.max(r, getWidth() - (inner - shoulder / 2));
            }
            add(L, "L", l, top + size * .53f, shoulder, size * .64f, false);
            add(R, "R", r, top + size * .53f, shoulder, size * .64f, false);
        }
        if (console == Console.N64) {
            if (sideways) {
                // Stick above, D-pad below, and Z beside R, so no two overlap in the narrow side bars.
                add(ANALOG, "Stick", left, top + height * .40f, pad * .79f, pad * .79f, true);
                add(DIRECTION, "", left, top + height * .80f, pad * .56f, pad * .56f, false);
                add(L2, "Z", right - size * .78f, top + size * .53f, size * .72f, size * .64f, false);
            } else {
                add(ANALOG, "Stick", left - size * .27f, center - size * .1f, pad * .79f, pad * .79f, true);
                add(DIRECTION, "", left + size * .72f, center + size * .65f, pad * .47f, pad * .47f, false);
                add(L2, "Z", left - size * .55f, top + height * .83f, size * .72f, size * .58f, false);
            }
            add(B, "B", right - size * .82f, center + size * .17f, size, size, true);
            add(A, "A", right - size * .2f, center + size * .9f, size, size, true);
            float c = size * .61f, cx = right + size * .47f, cy = center - size * .30f;
            add(CLEFT, "◀", cx - c * .78f, cy, c, c, true);
            add(CRIGHT, "▶", cx + c * .78f, cy, c, c, true);
            add(CUP, "▲", cx, cy - c * .78f, c, c, true);
            add(CDOWN, "▼", cx, cy + c * .78f, c, c, true);
        } else {
            add(DIRECTION, "", left, center, pad, pad, false);
            if (console == Console.SNES || console == Console.DS) {
                // Slightly smaller and further apart, so neighbours have a visible gap but the group stays clear of L and R.
                float face = size * .92f, spread = size * .78f;
                add(Y, "Y", right - spread, center, face, face, true);
                add(A, "A", right + spread, center, face, face, true);
                add(X, "X", right, center - spread, face, face, true);
                add(B, "B", right, center + spread, face, face, true);
            } else if (console == Console.GENESIS) {
                add(Y, "A", right - size * .9f, center + size * .38f, size * .85f, size * .85f, true);
                add(B, "B", right, center, size * .85f, size * .85f, true);
                add(A, "C", right + size * .9f, center - size * .38f, size * .85f, size * .85f, true);
            } else if (squarePlates()) {
                add(B, "B", right - size * .66f, center - size * .1f, size, size, true);
                add(A, "A", right + size * .66f, center - size * .1f, size, size, true);
            } else {
                add(B, "B", right - size * .60f, center + size * .34f, size, size, true);
                add(A, "A", right + size * .60f, center - size * .15f, size, size, true);
            }
        }
        float bottom = top + height * (retro() && !wide ? .85f : .87f);
        float centerX = (left + right) / 2;
        boolean team = teamRequested != null && console != Console.N64 && console != Console.GENESIS;
        // Sideways, the bottom keys come in matching pairs: Select and EOS or Mic on the left, FF and Start on the right.
        boolean fastKey = fastRequested != null && console != Console.N64;
        float longKey = size * .66f, shortKey = size * .84f;
        if (console == Console.DS || team) {
            float micX = centerX, micWidth = size * 1.05f;
            if (!wide) {
                // Midway between the D-pad and the face buttons, narrowed so it touches neither.
                float faces = right - size * 1.24f;
                for (Control control : controls) {
                    if (control.round && control.id >= 0) faces = Math.min(faces, control.bounds.left);
                }
                float from = left + pad / 2, to = faces, gap = Ui.dp(getContext(), 12);
                micX = (from + to) / 2;
                micWidth = Math.max(size * .7f, Math.min(micWidth, to - from - gap * 2));
            }
            // In games EOS can read, the team is one tap away; other DS games keep their microphone.
            add(team ? TEAM : L2, team ? "EOS" : "Mic", wide ? left + shortKey : micX,
                    wide ? bottom : center + size * .04f, micWidth, size * .6f, false);
        }
        if (wide && fastKey) {
            add(FAST, "FF", right - shortKey, bottom, size * 1.05f, size * .6f, false);
        } else if (fastKey) {
            // Upright, between the D-pad and the face buttons, above EOS or Mic and clear of Pause.
            float faces = right - size * 1.24f;
            for (Control control : controls) {
                if (control.round && control.id >= 0) faces = Math.min(faces, control.bounds.left);
            }
            float from = left + pad / 2, gap = Ui.dp(getContext(), 12);
            float key = Math.max(size * .7f, Math.min(size * .95f, faces - from - gap * 2));
            add(FAST, "FF", (from + faces) / 2, center - size * .85f, key, size * .42f, false);
        }
        if (console == Console.N64 || console == Console.GENESIS) {
            add(START, "Start", wide ? right + (fastKey ? longKey : 0) : centerX, bottom, size * 1.32f, size * .64f, false);
        } else {
            add(SELECT, "Select", wide ? left - (console == Console.DS || team ? longKey : 0) : centerX - size * .82f, bottom, size * 1.42f, size * .64f, false);
            add(START, "Start", wide ? right + (fastKey ? longKey : 0) : centerX + size * .82f, bottom, size * 1.42f, size * .64f, false);
        }
    }

    /**
     * The buttons under the docked companion, and on DS without it, in three rows that never touch: L and R level with Pause, then the
     * D-pad and the round buttons with FF and EOS between them, then Select and Start.
     */
    private void placeRows(float left, float right, float top, float height) {
        float dp = Ui.dp(getContext(), 100) / 100f, middle = getWidth() / 2f, well = 9 * dp;
        float first = top + (retro() ? 32 : 28) * dp, last = top + height - (retro() ? 34 : 28) * dp, row = 34 * dp;
        if (console == Console.GBA || console == Console.DS) {
            float inner = middle - 77 * dp, wide = Math.min(92 * dp, inner - 12 * dp); // Clear of Pause and the tab.
            float l = Math.min(left, inner - wide / 2);
            add(L, "L", l, first, wide, row, false);
            add(R, "R", getWidth() - l, first, wide, row, false);
        }
        float from = first + row / 2 + 10 * dp, to = last - row / 2 - 10 * dp;
        float center = (from + to) / 2, room = to - from - well * 2, pad = Math.min(getWidth() * .34f, room);
        add(DIRECTION, "", left, center, pad, pad, false);
        if (console == Console.DS) {
            float size = Math.min(56 * dp, room / 2.48f), face = size * .92f, spread = size * .78f;
            add(Y, "Y", right - spread, center, face, face, true);
            add(A, "A", right + spread, center, face, face, true);
            add(X, "X", right, center - spread, face, face, true);
            add(B, "B", right, center + spread, face, face, true);
        } else {
            float size = Math.min(56 * dp, room / 1.5f), apart = size * .62f, tilt = squarePlates() ? 0 : size * .25f;
            add(B, "B", right - apart, center + tilt, size, size, true);
            add(A, "A", right + apart, center - tilt, size, size, true);
        }
        float faces = getWidth();
        for (Control control : controls) if (control.round) faces = Math.min(faces, control.bounds.left);
        float begin = left + pad / 2 + well, end = faces - well, x = (begin + end) / 2;
        float key = Math.min(64 * dp, end - begin - 16 * dp);
        // DS without the companion has a third key here, the app's own button for one screen or two.
        boolean three = dock.isEmpty(), flips = console == Console.DS && !three;
        float apart = fastRequested == null ? 0 : three ? 42 * dp : 23 * dp, second = three ? center : center + apart;
        if (fastRequested != null) add(FAST, "FF", x, center - apart, key, 32 * dp, false);
        if (teamRequested != null) add(TEAM, flips ? "Game" : "EOS", x, second, key, 32 * dp, false);
        else if (console == Console.DS) add(L2, "Mic", x, second, key, 32 * dp, false);
        screensY = three ? center + 42 * dp : -getHeight(); // Out of sight while the companion has that place.
        add(SELECT, "Select", middle - 44 * dp, last, 76 * dp, row, false);
        add(START, "Start", middle + 44 * dp, last, 76 * dp, row, false);
    }

    /** 3DS held upright: shoulders beside Pause, the circle pad over the D-pad, and the round buttons opposite. */
    private void placeUpright(float w, float top, float height) {
        float dp = Ui.dp(getContext(), 100) / 100f, edge = (retro() ? 18 : 12) * dp, gap = 8 * dp;
        float first = top + (retro() ? 32 : 28) * dp, row = 34 * dp, bottom = top + height - (retro() ? 20 : 12) * dp;
        float key = Math.min(64 * dp, (w / 2 - 75 * dp - edge - gap) / 2); // Clear of Pause and the tab.
        placeShoulders(edge + key / 2, w - edge - key / 2, key + gap, first, key, row);
        float from = first + row / 2 + 12 * dp, room = bottom - from, middle = w * .24f, right = w - w * .24f;
        float well = 9 * dp, sticks = room - gap - well * 2; // The D-pad sits in a well that is wider than it.
        float stick = Math.min(w * .30f, sticks * .53f), pad = Math.min(w * .27f, sticks * .47f);
        add(ANALOG, "", middle, from + stick / 2, stick, stick, true);
        add(DIRECTION, "", middle, bottom - well - pad / 2, pad, pad, false);
        float size = Math.min(54 * dp, (room - row - gap * 2) / 2.6f);
        float center = from + (room - row - gap) / 2;
        placeFaces(right, center, size);
        add(SELECT, "Select", right - 39 * dp, bottom - row / 2, 70 * dp, row, false);
        add(START, "Start", right + 39 * dp, bottom - row / 2, 70 * dp, row, false);
        float begin = middle + stick / 2, end = right - size * 1.24f - well, wide = Math.min(56 * dp, end - begin - gap * 2);
        float apart = fastRequested == null || teamRequested == null ? 0 : 23 * dp;
        if (fastRequested != null) add(FAST, "FF", (begin + end) / 2, center - apart, wide, 32 * dp, false);
        if (teamRequested != null) add(TEAM, docked && !collapsed ? "Game" : "EOS", (begin + end) / 2, center + apart, wide, 32 * dp, false);
    }

    /** 3DS held sideways, in the two side panels, below Pause and the tab. */
    private void placeSideways(float side, float w, float h) {
        float dp = Ui.dp(getContext(), 100) / 100f, left = side / 2, right = w - side / 2, gap = 8 * dp;
        float row = Math.min(34 * dp, h * .09f), key = Math.min(72 * dp, (side - gap * 3) / 2);
        float first = Math.max(h * .14f, (retro() ? 62 : 52) * dp) + row / 2, last = h - (retro() ? 20 : 12) * dp - row / 2;
        placeShoulders(left - (key + gap) / 2, right + (key + gap) / 2, key + gap, first, key, row);
        float from = first + row / 2 + gap, to = last - row / 2 - gap, room = to - from;
        float well = 9 * dp, sticks = room - gap - well * 2;
        float stick = Math.min(side * .55f, sticks * .53f), pad = Math.min(side * .52f, sticks * .47f);
        add(ANALOG, "", left, from + stick / 2, stick, stick, true);
        add(DIRECTION, "", left, to - well - pad / 2, pad, pad, false);
        placeFaces(right, (from + to) / 2, Math.min(56 * dp, Math.min(side / 2.6f, room / 2.6f)));
        add(SELECT, "Select", teamRequested == null ? left : left - (key + gap) / 2, last,
                teamRequested == null ? 76 * dp : Math.min(key, 70 * dp), row, false);
        if (teamRequested != null) add(TEAM, "EOS", left + (key + gap) / 2, last, Math.min(key, 60 * dp), row, false);
        if (fastRequested != null) add(FAST, "FF", right - (key + gap) / 2, last, Math.min(key, 60 * dp), row, false);
        add(START, "Start", fastRequested == null ? right : right + (key + gap) / 2, last, Math.min(key, 70 * dp), row, false);
    }

    /** L and ZL from the left edge inward, R and ZR from the right. */
    private void placeShoulders(float left, float right, float step, float y, float width, float height) {
        add(L, "L", left, y, width, height, false);
        add(L2, "ZL", left + step, y, width, height, false);
        add(R2, "ZR", right - step, y, width, height, false);
        add(R, "R", right, y, width, height, false);
    }

    private void placeFaces(float x, float y, float size) {
        float face = size * .92f, spread = size * .78f;
        add(Y, "Y", x - spread, y, face, face, true);
        add(A, "A", x + spread, y, face, face, true);
        add(X, "X", x, y - spread, face, face, true);
        add(B, "B", x, y + spread, face, face, true);
    }

    private void add(int id, String label, float x, float y, float width, float height, boolean round) {
        controls.add(new Control(id, label, new RectF(x - width / 2, y - height / 2, x + width / 2, y + height / 2), round));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        boolean skinScreens = usingSkin() && !skin.screens().isEmpty();
        canvas.save();
        if (skinScreens) {
            for (ControllerSkin.Screen screen : skin.screens()) canvas.clipOutRect(skinRect(screen.target()));
        } else if (!picture.isEmpty()) {
            canvas.clipOutRect(picture);
            if (!touchArea.isEmpty()) canvas.clipOutRect(touchArea);
        }
        canvas.drawColor(Color.BLACK);
        if (usingSkin()) {
            artPaint.setAlpha(skin.translucent() ? Math.round(255 * opacity) : 255);
            canvas.drawBitmap(skin.artwork(), null, skinArea, artPaint);
            canvas.restore();
            // Overlay skins sit on top of the picture.
            if (!skinScreens && !picture.isEmpty()) {
                canvas.save();
                canvas.clipRect(picture);
                canvas.drawBitmap(skin.artwork(), null, skinArea, artPaint);
                canvas.restore();
            }
            return;
        }
        drawDeck(canvas);
        canvas.restore();
        EmulatorSession.Input touched = touchInput();
        boolean layer = collapsed || look() == BuiltInSkin.CLEAR;
        if (layer) canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(255 * opacity));
        if (retro()) drawTrays(canvas);
        for (Control control : controls) drawControl(canvas, control, touched);
        if (layer) canvas.restore();
    }

    /** The controller body behind the built-in controls, with wells under the main button groups. */
    private void drawDeck(Canvas canvas) {
        if (!showControls || collapsed || theme.deckTop() == 0) return;
        float w = getWidth(), h = getHeight(), radius = Ui.dp(getContext(), 22);
        paint.setColor(Color.WHITE);
        if (w > h * 1.15f) {
            paint.setShader(new LinearGradient(0, 0, 0, h, style.deck(theme), null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(-radius, 0, display.left, h, radius, radius, paint);
            canvas.drawRoundRect(display.right, 0, w + radius, h, radius, radius, paint);
            paint.setShader(null);
            decorate(canvas, new RectF(-radius, 0, display.left, h), new RectF(0, 0, display.left, h), radius);
            decorate(canvas, new RectF(display.right, 0, w + radius, h), new RectF(display.right, 0, w, h), radius);
            if (retro()) {
                float inset = Ui.dp(getContext(), 8), round = radius * .6f;
                drawPanel(canvas, new RectF(inset, inset, display.left - inset, h - inset), round);
                drawPanel(canvas, new RectF(display.right + inset, inset, w - inset, h - inset), round);
            }
        } else {
            float top = dock.isEmpty() ? display.bottom : dock.bottom;
            paint.setShader(new LinearGradient(0, top, 0, h, style.deck(theme), null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(0, top, w, h + radius, radius, radius, paint);
            paint.setShader(null);
            decorate(canvas, new RectF(0, top, w, h + radius), new RectF(0, top, w, h), radius);
            if (theme.panel() != 0) {
                float inset = Ui.dp(getContext(), 10);
                if (retro()) {
                    drawPanel(canvas, new RectF(inset, top + inset, w - inset, h - inset), radius * .7f);
                    drawRidges(canvas, w, top, h);
                } else {
                    paint.setColor(theme.panel());
                    canvas.drawRoundRect(inset, top + inset, w - inset, h - inset, radius * .7f, radius * .7f, paint);
                }
            }
            if (style == BuiltInSkin.CLASSIC && console == Console.GBC) drawSpeaker(canvas, w, h);
        }
        if (theme.well() != 0) drawWells(canvas);
        if (!touchArea.isEmpty()) {
            float rim = Ui.dp(getContext(), 4);
            paint.setColor(0xff0b0a10);
            canvas.drawRoundRect(touchArea.left - rim, touchArea.top - rim, touchArea.right + rim, touchArea.bottom + rim, rim, rim, paint);
        }
    }

    /** Each body's own pattern, kept inside its rounded shape. {@code area} is the part that is on screen. */
    private void decorate(Canvas canvas, RectF body, RectF area, float radius) {
        float dp = getResources().getDisplayMetrics().density;
        canvas.save();
        Path outline = new Path();
        outline.addRoundRect(body, radius, radius, Path.Direction.CW);
        canvas.clipPath(outline);
        switch (style) {
            case DAWN -> {
                // A rising sun, with bands of haze across it.
                float sun = Math.min(area.width() * .42f, area.height() * .5f);
                for (int ring = 3; ring >= 0; --ring) {
                    paint.setColor(ring == 0 ? 0xb3ffdf8f : 0x1fffe0a0);
                    canvas.drawCircle(area.centerX(), area.bottom, sun * (1 + ring * .28f), paint);
                }
                paint.setColor(0x66e5643f);
                for (int band = 0; band < 5; ++band) {
                    float y = area.bottom - sun * (.12f + band * .17f), half = sun * (.035f - band * .005f);
                    canvas.drawRect(area.left, y - half, area.right, y + half, paint);
                }
            }
            case NEON -> {
                paint.setColor(0x1f5a6bff);
                float step = 22 * dp;
                for (float x = area.centerX() % step; x < area.right; x += step) {
                    if (x > area.left) canvas.drawRect(x, area.top, x + dp, area.bottom, paint);
                }
                for (float y = area.top + step; y < area.bottom; y += step) canvas.drawRect(area.left, y, area.right, y + dp, paint);
                glow(canvas, outline, 0xff8a4dff);
            }
            case ARCADE -> {
                int[] stripes = {0xffe5262b, 0xfff57f17, 0xfff5b800};
                float band = 11 * dp, lean = area.height() * .45f;
                for (int i = 0; i < stripes.length; ++i) {
                    float x = area.centerX() + (i - 1.5f) * band;
                    Path stripe = new Path();
                    stripe.moveTo(x + lean / 2, area.top);
                    stripe.lineTo(x + lean / 2 + band, area.top);
                    stripe.lineTo(x - lean / 2 + band, area.bottom);
                    stripe.lineTo(x - lean / 2, area.bottom);
                    stripe.close();
                    paint.setColor(stripes[i]);
                    canvas.drawPath(stripe, paint);
                }
            }
            case WALNUT -> {
                paint.setStyle(Paint.Style.STROKE);
                float gap = 5 * dp;
                int line = 0;
                for (float y = area.top - gap * 3; y < area.bottom + gap * 3; y += gap, ++line) {
                    Path grain = new Path();
                    for (float x = area.left; x <= area.right + 12 * dp; x += 12 * dp) {
                        float across = x / dp;
                        float wave = (float) (Math.sin(across * .013 + line * .09) * 9 + Math.sin(across * .031 + line * .05) * 4) * dp;
                        if (x == area.left) grain.moveTo(x, y + wave);
                        else grain.lineTo(x, y + wave);
                    }
                    paint.setStrokeWidth((1 + line * 7 % 5 * .6f) * dp);
                    paint.setColor(line % 4 == 1 ? 0x24ffd9a0 : 0x2e1c0b02);
                    canvas.drawPath(grain, paint);
                }
                // A brass line just inside the edge.
                paint.setStrokeWidth(1.5f * dp);
                paint.setColor(0xffc99b4f);
                float inset = 5 * dp;
                canvas.drawRoundRect(area.left + inset, area.top + inset, area.right - inset, area.bottom - inset,
                        radius - inset, radius - inset, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            case CANDY -> {
                paint.setColor(0x80ffffff);
                float step = 15 * dp;
                int row = 0;
                for (float y = area.top + step / 2; y < area.bottom; y += step, ++row) {
                    for (float x = area.left + (row % 2 == 0 ? step / 2 : step * 1.5f); x < area.right; x += step * 2) {
                        canvas.drawCircle(x, y, 2.6f * dp, paint);
                    }
                }
            }
            default -> {}
        }
        canvas.restore();
    }

    /** A bright line with a soft halo. */
    private void glow(Canvas canvas, Path line, int color) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        for (int width : new int[]{11, 7, 4}) {
            paint.setStrokeWidth(Ui.dp(getContext(), width));
            paint.setColor(color & 0xffffff | 0x26000000);
            canvas.drawPath(line, paint);
        }
        paint.setStrokeWidth(Ui.dp(getContext(), 2));
        paint.setColor(color);
        canvas.drawPath(line, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Neon's lit outline, which fills with light when pressed. */
    private void drawTube(Canvas canvas, Path line, int color, boolean pressed) {
        paint.setColor(pressed ? color & 0xffffff | 0x80000000 : 0xff0c0c16);
        canvas.drawPath(line, paint);
        glow(canvas, line, color);
    }

    /** Retro's recessed dark panel: a shaded upper lip and a light lower edge. */
    private void drawPanel(Canvas canvas, RectF rect, float radius) {
        float line = Ui.dp(getContext(), 2);
        paint.setColor(0x66000000);
        canvas.drawRoundRect(rect.left - line, rect.top - line, rect.right + line, rect.bottom, radius, radius, paint);
        paint.setColor(0x99ffffff);
        canvas.drawRoundRect(rect.left, rect.top + line, rect.right, rect.bottom + line, radius, radius, paint);
        paint.setColor(theme.panel());
        canvas.drawRoundRect(rect, radius, radius, paint);
    }

    /** Raised bars down the middle of the Retro panel, and the name where no shoulder button sits. */
    private void drawRidges(Canvas canvas, float w, float top, float h) {
        if (console == Console.DS || console == Console.N64 || console == Console.N3DS || !dock.isEmpty()) return; // Their buttons need the middle.
        float first = top + Ui.dp(getContext(), 54), last = h, gap = Ui.dp(getContext(), 7);
        float left = 0, right = w;
        for (Control control : controls) {
            if (control.id == DIRECTION) left = control.bounds.right + gap * 1.6f;
            else if (control.round) right = Math.min(right, control.bounds.left - gap * 1.8f);
            else if (control.id == START) last = control.bounds.top - gap * 2;
        }
        float bar = (last - first - gap * 3) / 4;
        if (bar > gap && right - left > gap * 3) {
            for (int i = 0; i < 4; ++i) {
                float y = first + i * (bar + gap);
                paint.setColor(0xff38363d);
                canvas.drawRoundRect(left, y, right, y + bar, gap * .6f, gap * .6f, paint);
            }
        }
        if (console == Console.NES || console == Console.GBC || console == Console.GENESIS) {
            paint.setLetterSpacing(.25f);
            label(canvas, "EOS", w * .23f, top + Ui.dp(getContext(), 31), Ui.dp(getContext(), 17), BuiltInSkin.PLATE);
            paint.setLetterSpacing(0);
        }
    }

    /** Light plates under Retro's buttons and a shared tray under Start and Select. */
    private void drawTrays(Canvas canvas) {
        RectF tray = new RectF();
        float edge = Ui.dp(getContext(), 5);
        for (Control control : controls) {
            RectF box = new RectF(control.bounds);
            if (control.id == START || control.id == SELECT) {
                box.inset(-edge, -edge);
                // Side by side they share one tray; held sideways they are on opposite panels.
                if (!wide()) tray.union(box);
                else drawPlate(canvas, box, edge * 1.6f);
            } else if (control.round && control.id >= 0) {
                boolean square = squarePlates();
                box.inset(-box.width() * (square ? .09f : .03f), -box.height() * (square ? .09f : .03f));
                drawPlate(canvas, box, square ? box.width() * .16f : box.width() / 2);
            }
        }
        if (!tray.isEmpty()) drawPlate(canvas, tray, edge * 1.6f);
    }

    private void drawPlate(Canvas canvas, RectF box, float radius) {
        float lift = Ui.dp(getContext(), 2);
        paint.setColor(0x80000000);
        canvas.drawRoundRect(box.left, box.top + lift, box.right, box.bottom + lift, radius, radius, paint);
        paint.setColor(Color.WHITE);
        paint.setShader(new LinearGradient(0, box.top, 0, box.bottom, 0xfff3f1ec, 0xffc6c2ba, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(box, radius, radius, paint);
        paint.setShader(null);
    }

    /** A dished button set in a dark ring. */
    private void drawDished(Canvas canvas, RectF box, int color, boolean pressed) {
        float x = box.centerX(), y = box.centerY(), radius = box.width() * .46f;
        paint.setColor(0xff141316);
        canvas.drawCircle(x, y, radius, paint);
        radius *= pressed ? .9f : .94f;
        paint.setColor(Color.WHITE);
        paint.setShader(new RadialGradient(x, y + radius * .45f, radius * 1.5f,
                shade(color, pressed ? .95f : 1.3f), shade(color, pressed ? .5f : .68f), Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, radius, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1));
        paint.setColor(pressed ? 0x22ffffff : 0x55ffffff);
        canvas.drawCircle(x, y, radius - Ui.dp(getContext(), 1), paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawWells(Canvas canvas) {
        RectF faces = new RectF(), pad = new RectF();
        for (Control control : controls) {
            if (control.id == DIRECTION && console != Console.N64) pad.union(control.bounds);
            else if (control.round && control.id != ANALOG) faces.union(control.bounds);
        }
        float edge = Ui.dp(getContext(), 9);
        for (RectF group : new RectF[]{pad, faces}) {
            if (group.isEmpty()) continue;
            group.inset(-edge, -edge);
            float radius = Math.min(group.width(), group.height()) / 2;
            paint.setColor(theme.well());
            canvas.drawRoundRect(group, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), theme.ring() != 0 && group == faces ? 2 : 1));
            paint.setColor(theme.ring() != 0 && group == faces ? theme.ring() : 0x30000000);
            canvas.drawRoundRect(group, radius, radius, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawSpeaker(Canvas canvas, float w, float h) {
        paint.setColor(0x38000000);
        float unit = w * .03f;
        for (int i = 0; i < 5; ++i) {
            canvas.save();
            canvas.translate(w * .80f + i * unit * 1.15f, h - unit * 2.4f);
            canvas.rotate(-25);
            canvas.drawRoundRect(-unit * .2f, -unit * 1.5f, unit * .2f, unit * 1.5f, unit, unit, paint);
            canvas.restore();
        }
    }

    private void drawControl(Canvas canvas, Control control, EmulatorSession.Input touched) {
        boolean pressed = control.id >= 0 ? (touched.buttons() & (1 << control.id)) != 0 : hasFinger(control);
        if (control.id == DIRECTION) {
            drawDirectionPad(canvas, control.bounds, touched.buttons());
            return;
        }
        if (control.id == ANALOG) {
            boolean themed = look().keepsButtons() && !retro() && look() != BuiltInSkin.CLEAR;
            drawKey(canvas, control.bounds, true, themed ? shade(theme.pad(), style == BuiltInSkin.NEON ? 1 : .8f) : 0xff24222d, false);
            float radius = control.bounds.width() * .27f;
            float x = control.bounds.centerX() + control.bounds.width() * .2f * touched.x() / 32767;
            float y = control.bounds.centerY() + control.bounds.height() * .2f * touched.y() / 32767;
            drawKey(canvas, new RectF(x - radius, y - radius, x + radius, y + radius), true,
                    themed ? look().face(console, A) : 0xff6a667c, pressed);
            return;
        }
        int color = control.round ? look().face(console, control.id) : theme.key();
        if (control.id == FAST && fastOn) color = Ui.ACCENT;
        if (retro() && control.round && control.id >= 0) {
            RectF box = control.bounds;
            drawDished(canvas, box, color, pressed);
            boolean below = squarePlates() && !collapsed;
            label(canvas, control.label, box.centerX(), below ? box.bottom + box.height() * .33f : box.centerY(),
                    box.height() * (below ? .34f : .4f), below ? BuiltInSkin.LETTER : Color.WHITE);
            return;
        }
        RectF rect = new RectF(control.bounds);
        if (pressed) rect.inset(rect.width() * .035f, rect.height() * .035f);
        drawKey(canvas, rect, control.round, color, pressed);
        boolean small = !control.round || control.id < 0;
        int ink = style == BuiltInSkin.NEON ? Color.WHITE : control.round ? look().faceInk(console, control.id)
                : retro() && collapsed ? Color.WHITE : theme.keyInk(); // Red is hard to read when see-through.
        label(canvas, control.label, rect.centerX(), rect.centerY(), rect.height() * (small ? .38f : .42f),
                ink);
    }

    /** A raised key: soft drop shadow, top-lit gradient and a thin highlight edge. */
    private void drawKey(Canvas canvas, RectF rect, boolean round, int color, boolean pressed) {
        float radius = round ? rect.width() / 2 : rect.height() / 2;
        if (look() == BuiltInSkin.NEON) {
            Path line = new Path();
            line.addRoundRect(rect, radius, radius, Path.Direction.CW);
            drawTube(canvas, line, color, pressed);
            return;
        }
        if (look() == BuiltInSkin.ARCADE && round) {
            drawDome(canvas, rect, color, pressed);
            return;
        }
        float lift = Ui.dp(getContext(), pressed ? 1 : 3);
        paint.setColor(0x66000000);
        canvas.drawRoundRect(rect.left, rect.top + lift, rect.right, rect.bottom + lift, radius, radius, paint);
        paint.setColor(Color.WHITE);
        paint.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                shade(color, pressed ? .8f : 1.22f), shade(color, pressed ? .65f : lowShade()), Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1));
        paint.setColor(0x33ffffff);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** How dark the lower edge of a raised part gets. Near-white plastic turns gray if shaded as much as the rest. */
    private float lowShade() { return look() == BuiltInSkin.CANDY ? .93f : .81f; }

    /** A glossy arcade button standing in a dark collar. */
    private void drawDome(Canvas canvas, RectF rect, int color, boolean pressed) {
        float x = rect.centerX(), y = rect.centerY(), radius = rect.width() / 2;
        paint.setColor(0x66000000);
        canvas.drawCircle(x, y + Ui.dp(getContext(), 3), radius, paint);
        paint.setColor(shade(color, .42f));
        canvas.drawCircle(x, y, radius, paint);
        radius *= pressed ? .8f : .84f;
        paint.setColor(Color.WHITE);
        paint.setShader(new RadialGradient(x, y - radius * .35f, radius * 1.5f,
                shade(color, pressed ? .95f : 1.2f), shade(color, pressed ? .55f : .7f), Shader.TileMode.CLAMP));
        canvas.drawCircle(x, y, radius, paint);
        paint.setShader(null);
        if (!pressed) {
            paint.setColor(0x4dffffff);
            canvas.drawOval(x - radius * .6f, y - radius * .9f, x + radius * .6f, y - radius * .3f, paint);
        }
    }

    private static int shade(int color, float factor) {
        return Color.rgb(Math.min(255, (int) (Color.red(color) * factor)),
                Math.min(255, (int) (Color.green(color) * factor)),
                Math.min(255, (int) (Color.blue(color) * factor)));
    }

    private void drawDirectionPad(Canvas canvas, RectF rect, int buttons) {
        float unit = rect.width() / 3, corner = unit * .22f;
        shape.rewind();
        shape.addRoundRect(rect.left + unit, rect.top, rect.right - unit, rect.bottom, corner, corner, Path.Direction.CW);
        Path across = new Path();
        across.addRoundRect(rect.left, rect.top + unit, rect.right, rect.bottom - unit, corner, corner, Path.Direction.CW);
        shape.op(across, Path.Op.UNION);
        if (look() == BuiltInSkin.NEON) drawTube(canvas, shape, theme.pad(), false);
        else drawRaisedPad(canvas, rect);
        // Arrow heads, in the order UP, DOWN, LEFT, RIGHT.
        for (int i = 0; i < 4; ++i) {
            canvas.save();
            canvas.rotate(new float[]{0, 180, 270, 90}[i], rect.centerX(), rect.centerY());
            float tip = rect.top + unit * .28f, base = tip + unit * .32f;
            shape.rewind();
            shape.moveTo(rect.centerX(), tip);
            shape.lineTo(rect.centerX() + unit * .22f, base);
            shape.lineTo(rect.centerX() - unit * .22f, base);
            shape.close();
            paint.setColor((buttons & (1 << (UP + i))) != 0 ? pressedArrow() : theme.arrow());
            canvas.drawPath(shape, paint);
            canvas.restore();
        }
        paint.setColor(style == BuiltInSkin.CANDY && !collapsed ? 0x1f8a3d78 : 0x40000000);
        canvas.drawCircle(rect.centerX(), rect.centerY(), unit * .3f, paint);
    }

    /** Must stand out from the arrow's resting color as well as from the pad. */
    private int pressedArrow() {
        return switch (look()) {
            case DAWN, WALNUT, ARCADE -> Color.WHITE;
            case NEON, CANDY -> 0xffff2e88;
            default -> console.accent;
        };
    }

    /** The body of the pad, from the outline in {@link #shape}. */
    private void drawRaisedPad(Canvas canvas, RectF rect) {
        float lift = Ui.dp(getContext(), 3);
        canvas.save();
        canvas.translate(0, lift);
        paint.setColor(0x66000000);
        canvas.drawPath(shape, paint);
        canvas.restore();
        if (retro()) { // A light rim around the pad.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(Ui.dp(getContext(), 8));
            paint.setColor(BuiltInSkin.PLATE);
            canvas.drawPath(shape, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        paint.setColor(Color.WHITE);
        paint.setShader(new LinearGradient(0, rect.top, 0, rect.bottom, shade(theme.pad(), 1.2f), shade(theme.pad(), lowShade()), Shader.TileMode.CLAMP));
        canvas.drawPath(shape, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Ui.dp(getContext(), 1));
        paint.setColor(0x33ffffff);
        canvas.drawPath(shape, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void label(Canvas canvas, String content, float x, float y, float size, int color) {
        paint.setColor(color);
        paint.setTextSize(size);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(content, x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }

    private boolean hasFinger(Control control) {
        for (int i = 0; i < fingers.size(); i++) if (fingers.valueAt(i).control == control) return true;
        return false;
    }

    private Control hit(float x, float y) {
        for (int i = controls.size() - 1; i >= 0; --i) {
            Control control = controls.get(i);
            if (control.bounds.contains(x, y)) return control;
        }
        return null;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (usingSkin()) return onSkinTouch(event);
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        int id = event.getPointerId(index);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            float x = event.getX(index), y = event.getY(index);
            Control control = hit(x, y);
            boolean screen = control == null && (console == Console.DS || console == Console.N3DS) && (touchArea.contains(x, y)
                    || !upperOnly() && picture.contains(x, y) && y >= picture.centerY());
            fingers.put(id, new Finger(control, x, y, screen));
            // The EOS button opens the companion, so it is felt firmly, as the companion's own buttons are.
            if (control != null && haptics) {
                performHapticFeedback(control.id == TEAM ? HapticFeedbackConstants.LONG_PRESS : HapticFeedbackConstants.CLOCK_TICK);
            }
            if (control != null && control.id == FAST && fastHeld != null) {
                removeCallbacks(fastHold);
                postDelayed(fastHold, ViewConfiguration.getLongPressTimeout());
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < event.getPointerCount(); ++i) {
                int pointer = event.getPointerId(i);
                Finger previous = fingers.get(pointer);
                if (previous == null) continue;
                float x = event.getX(i), y = event.getY(i);
                Control control = previous.control;
                if (!previous.screen && (control == null || (control.id != DIRECTION && control.id != ANALOG))) {
                    control = hit(x, y);
                    if (control != null && control != previous.control && haptics) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                }
                fingers.put(pointer, new Finger(control, x, y, previous.screen));
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            Finger finger = fingers.get(id);
            fingers.remove(id);
            if (finger != null && finger.control != null && finger.control.id == TEAM && teamRequested != null) {
                teamRequested.run();
            }
            if (finger != null && finger.control != null && finger.control.id == FAST && fastRequested != null) {
                removeCallbacks(fastHold);
                if (id != fastFinger) fastRequested.run();
            }
            if (id == fastFinger) fastFinger = -1;
            if (action == MotionEvent.ACTION_UP) performClick();
        } else if (action == MotionEvent.ACTION_CANCEL) clearTouches();
        inputChanged.run();
        invalidate();
        return true;
    }

    private boolean onSkinTouch(MotionEvent event) {
        int action = event.getActionMasked(), index = event.getActionIndex();
        if (action == MotionEvent.ACTION_CANCEL) skinFingers.clear();
        else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            SkinFinger finger = skinFingers.get(event.getPointerId(index));
            skinFingers.remove(event.getPointerId(index));
            if (finger != null) {
                for (ControllerSkin.Button button : skin.buttons()) {
                    if (!button.frame().contains(finger.x, finger.y)) continue;
                    for (String input : button.inputs()) {
                        if ("menu".equals(input)) {
                            menuRequested.run();
                            return true;
                        }
                    }
                }
            }
            if (action == MotionEvent.ACTION_UP) performClick();
        } else {
            for (int i = 0; i < event.getPointerCount(); i++) {
                skinFingers.put(event.getPointerId(i), new SkinFinger(
                        (event.getX(i) - skinArea.left) / Math.max(1, skinArea.width()),
                        (event.getY(i) - skinArea.top) / Math.max(1, skinArea.height())));
            }
            if (haptics && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN)) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        }
        inputChanged.run();
        return true;
    }

    @Override public boolean performClick() { return super.performClick(); }
}
