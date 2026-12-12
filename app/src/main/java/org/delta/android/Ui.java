package org.delta.android;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BACKGROUND = 0xff13121a;
    static final int PANEL = 0xff211f2d;
    static final int INK = 0xfff5f0ff;
    static final int MUTED = 0xffbcb4cc;
    static final int ACCENT = 0xffb7a3ff;
    static final String FILE_TYPE = "application/octet-stream";

    private Ui() {}

    static int dp(Context context, float size) {
        return Math.round(size * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(Context context, int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(context, radius));
        return shape;
    }

    static RippleDrawable clickable(Context context, int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x33ffffff), rounded(context, color, radius),
                rounded(context, Color.WHITE, radius));
    }

    static TextView text(Context context, String content, int size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(content);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    static Button button(Context context, String label, boolean prominent) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(context, 48));
        button.setPadding(dp(context, 14), 0, dp(context, 14), 0);
        button.setTextColor(prominent ? BACKGROUND : INK);
        button.setText(label);
        button.setGravity(Gravity.CENTER);
        button.setBackground(clickable(context, prominent ? ACCENT : PANEL, 14));
        return button;
    }

    static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    static void attach(Activity activity, View root, int horizontal, int vertical) {
        final int x = dp(activity, horizontal), y = dp(activity, vertical);
        root.setPadding(x, y, x, y);
        root.setOnApplyWindowInsetsListener((view, window) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = window.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(x + bars.left, y + bars.top, x + bars.right, y + bars.bottom);
            } else {
                view.setPadding(x, y, x, y);
            }
            return window;
        });
        activity.setContentView(root);
        root.requestApplyInsets();
    }
}
