package org.eos.threedstest;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.SurfaceView;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

import org.eos.threeds.ThreeDs;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Runs one game in its own process, so a crash in the core only closes the game. */
public final class PlayActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Controls controls;
    private boolean told;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER;
        }
        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        SurfaceView video = new SurfaceView(this);
        ThreeDs.attach(video);
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1));
        controls = new Controls(this, this::finish);
        stage.addView(controls, new FrameLayout.LayoutParams(-1, -1));
        setContentView(stage);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) {
                bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                bars.hide(WindowInsets.Type.systemBars());
            }
        }
        File log = MainActivity.log(this);
        log.delete();
        try {
            MainActivity.running(this).createNewFile(); // Left behind by a crash.
            ThreeDs.open(new File(getIntent().getStringExtra("game")), getFilesDir(), log,
                    getIntent().getBooleanExtra("compatible", false));
        } catch (IOException error) {
            stopped(error.getMessage());
            return;
        }
        handler.post(this::update);
    }

    private void update() {
        ThreeDs.Stats now = ThreeDs.stats();
        controls.shape(now.aspect);
        if (!now.ready) controls.status("Opening…");
        else if (now.speedPercent > 0) {
            controls.status(String.format(Locale.US, "Speed %.0f%%   %.1f ms", now.speedPercent, now.frameMillis));
        }
        if (now.ended && !told && !isFinishing()) {
            told = true;
            if (ThreeDs.failure() == null) finish();
            else stopped(ThreeDs.failure());
        }
        handler.postDelayed(this::update, 500);
    }

    private void stopped(String reason) {
        new AlertDialog.Builder(this).setTitle("The game could not run").setMessage(reason)
                .setPositiveButton("Close", (dialog, which) -> finish()).setOnCancelListener(dialog -> finish()).show();
    }

    @Override protected void onResume() {
        super.onResume();
        ThreeDs.pause(false);
    }

    @Override protected void onPause() {
        controls.release();
        ThreeDs.pause(true);
        if (isFinishing()) MainActivity.running(this).delete(); // Before the start screen looks for it.
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
        ThreeDs.close();
        System.exit(0); // The core cannot be opened twice in one process.
    }
}
