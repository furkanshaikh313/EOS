package org.eos.threedstest;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

import org.eos.threeds.ThreeDs;

import static org.eos.threeds.ThreeDs.*;

import java.util.ArrayList;

/** Plain buttons, the speed readout, and the 3DS touch screen. */
@SuppressLint("ViewConstructor")
final class Controls extends View {
    private static final int CIRCLE = -1, PAD = -2, SCREEN = -3, QUIT = -4, LIMIT = -5;

    private record Control(int id, String label, RectF area, boolean round) {}
    private record Finger(Control control, float x, float y) {}

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ArrayList<Control> list = new ArrayList<>();
    private final SparseArray<Finger> fingers = new SparseArray<>();
    private final RectF picture = new RectF();
    private final Control screen = new Control(SCREEN, "", picture, false);
    private final Runnable quit;
    private final float dp;
    private String status = "";
    private float shape = 400 / 480f;
    private boolean unlimited;

    Controls(Context context, Runnable quit) {
        super(context);
        this.quit = quit;
        dp = getResources().getDisplayMetrics().density;
        paint.setTextAlign(Paint.Align.CENTER);
    }

    void status(String text) {
        if (status.equals(text)) return;
        status = text;
        setContentDescription(text);
        invalidate();
    }

    void shape(float value) {
        if (value == shape || !(value > 0)) return;
        shape = value;
        arrange();
    }

    void release() {
        fingers.clear();
        send();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { arrange(); }

    private void arrange() {
        float w = getWidth(), h = getHeight(), bar = 40 * dp;
        if (w < 1 || h < 1) return;
        fingers.clear();
        list.clear();
        boolean wide = w > h;
        float tall = wide ? h : Math.min(h * .56f, w / shape), across = tall * shape;
        picture.set(Math.round((w - across) / 2), wide ? 0 : bar, Math.round((w + across) / 2), Math.round((wide ? 0 : bar) + tall));
        ThreeDs.picture((int) picture.left, (int) picture.top, (int) picture.right, (int) picture.bottom);
        float side = wide ? picture.left : w / 2, left = side / 2, right = w - side / 2;
        float top = wide ? bar : picture.bottom, height = h - top, size = Math.min(48 * dp, Math.min(side * .28f, height * .16f));
        add(QUIT, "Quit", 34 * dp, bar / 2, 60 * dp, 30 * dp, false);
        add(LIMIT, unlimited ? "Limit speed" : "Max speed", w - 54 * dp, bar / 2, 100 * dp, 30 * dp, false);
        float shoulder = top + size * .6f;
        add(BUTTON_ZL, "ZL", left - size * .75f, shoulder, size * 1.3f, size * .7f, false);
        add(BUTTON_L, "L", left + size * .75f, shoulder, size * 1.3f, size * .7f, false);
        add(BUTTON_R, "R", right - size * .75f, shoulder, size * 1.3f, size * .7f, false);
        add(BUTTON_ZR, "ZR", right + size * .75f, shoulder, size * 1.3f, size * .7f, false);
        add(CIRCLE, "", left, top + height * .38f, size * 2.2f, size * 2.2f, true);
        add(PAD, "", left, top + height * .78f, size * 2.1f, size * 2.1f, false);
        float y = top + height * .42f, gap = size * .86f;
        add(BUTTON_X, "X", right, y - gap, size, size, true);
        add(BUTTON_B, "B", right, y + gap, size, size, true);
        add(BUTTON_Y, "Y", right - gap, y, size, size, true);
        add(BUTTON_A, "A", right + gap, y, size, size, true);
        add(BUTTON_SELECT, "Select", right - size * .85f, top + height * .82f, size * 1.5f, size * .7f, false);
        add(BUTTON_START, "Start", right + size * .85f, top + height * .82f, size * 1.5f, size * .7f, false);
        send();
        invalidate();
    }

    private void add(int id, String label, float x, float y, float w, float h, boolean round) {
        list.add(new Control(id, label, new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2), round));
    }

    @Override protected void onDraw(Canvas canvas) {
        for (Control control : list) {
            RectF area = control.area;
            boolean held = false;
            for (int i = 0; i < fingers.size(); i++) held |= fingers.valueAt(i).control == control;
            paint.setColor(held ? 0xff7a6bb0 : 0xff383444);
            if (control.id == PAD) {
                float third = area.width() / 3;
                canvas.drawRoundRect(area.left, area.top + third, area.right, area.bottom - third, dp * 6, dp * 6, paint);
                canvas.drawRoundRect(area.left + third, area.top, area.right - third, area.bottom, dp * 6, dp * 6, paint);
            } else {
                float corner = control.round ? area.width() / 2 : 12 * dp;
                canvas.drawRoundRect(area, corner, corner, paint);
            }
            paint.setColor(0xffa9a3c0);
            if (control.id == CIRCLE) {
                float x = area.centerX(), y = area.centerY();
                for (int i = 0; i < fingers.size(); i++) {
                    if (fingers.valueAt(i).control == control) {
                        x += axis(fingers.valueAt(i).x, area.centerX(), area.width()) * area.width() / 4;
                        y += axis(fingers.valueAt(i).y, area.centerY(), area.width()) * area.width() / 4;
                    }
                }
                canvas.drawCircle(x, y, area.width() * .26f, paint);
            }
            paint.setColor(Color.WHITE);
            paint.setTextSize(control.round ? 18 * dp : 13 * dp);
            canvas.drawText(control.label, area.centerX(), area.centerY() + paint.getTextSize() * .35f, paint);
        }
        boolean wide = getWidth() > getHeight();
        paint.setTextSize(15 * dp);
        paint.setColor(0xff88dfd7);
        canvas.drawText(status, wide ? picture.left / 2 + 34 * dp : getWidth() / 2f, 26 * dp, paint);
    }

    private static float axis(float at, float middle, float width) { return Math.max(-1, Math.min(1, (at - middle) / (width / 2))); }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked(), index = event.getActionIndex(), id = event.getPointerId(index);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            Control hit = find(event.getX(index), event.getY(index));
            if (hit != null) fingers.put(id, new Finger(hit, event.getX(index), event.getY(index)));
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < event.getPointerCount(); i++) {
                Finger finger = fingers.get(event.getPointerId(i));
                if (finger != null) fingers.put(event.getPointerId(i), new Finger(finger.control, event.getX(i), event.getY(i)));
            }
        } else if (action == MotionEvent.ACTION_CANCEL) fingers.clear();
        else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            Finger finger = fingers.get(id);
            fingers.remove(id);
            if (finger != null && finger.control == find(event.getX(index), event.getY(index))) {
                if (finger.control.id == QUIT) quit.run();
                if (finger.control.id == LIMIT) {
                    unlimited = !unlimited;
                    ThreeDs.unlimited(unlimited);
                    arrange();
                }
            }
        }
        send();
        invalidate();
        return true;
    }

    private Control find(float x, float y) {
        for (Control control : list) {
            RectF near = new RectF(control.area);
            near.inset(-5 * dp, -5 * dp);
            if (near.contains(x, y)) return control;
        }
        return picture.contains(x, y) && y >= picture.centerY() ? screen : null;
    }

    private void send() {
        int held = 0, x = 0, y = 0, touchX = 0, touchY = 0;
        boolean touching = false;
        for (int i = 0; i < fingers.size(); i++) {
            Finger finger = fingers.valueAt(i);
            RectF area = finger.control.area;
            float across = axis(finger.x, area.centerX(), area.width()), down = axis(finger.y, area.centerY(), area.height());
            switch (finger.control.id) {
                case CIRCLE -> {
                    float length = Math.max(1, (float) Math.hypot(across, down));
                    x = (int) (across / length * 32767);
                    y = (int) (down / length * 32767);
                }
                case PAD -> {
                    if (across < -.33f) held |= 1 << BUTTON_LEFT;
                    if (across > .33f) held |= 1 << BUTTON_RIGHT;
                    if (down < -.33f) held |= 1 << BUTTON_UP;
                    if (down > .33f) held |= 1 << BUTTON_DOWN;
                }
                case SCREEN -> {
                    touching = true;
                    touchX = (int) (across * 32767);
                    touchY = (int) (down * 32767);
                }
                default -> { if (finger.control.id >= 0) held |= 1 << finger.control.id; }
            }
        }
        ThreeDs.input(held, x, y, touching, touchX, touchY);
    }
}
