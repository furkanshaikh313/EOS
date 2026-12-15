package org.eos.threedstest;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Runs one game in its own process, so a crash in the core only closes the game. */
public final class PlayActivity extends Activity {
    static { System.loadLibrary("threeds_bridge"); }

    static native void open(String core, String rom, String system, String save, String log, boolean compatible);
    static native void surface(Surface surface);
    static native void pause(boolean paused);
    static native void picture(int left, int top, int right, int bottom);
    static native void input(int buttons, int x, int y, boolean touching, int touchX, int touchY);
    static native void unlimited(boolean value);
    /** Speed in percent, milliseconds a frame, picture shape, ready, ended. */
    static native float[] stats();
    static native String failure();
    static native void close();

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
        video.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {}
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { surface(holder.getSurface()); }
            @Override public void surfaceDestroyed(SurfaceHolder holder) { surface(null); }
        });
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
        File system = new File(getFilesDir(), "system"), save = new File(getFilesDir(), "save"), log = MainActivity.log(this);
        system.mkdirs();
        save.mkdirs();
        log.delete();
        try {
            MainActivity.running(this).createNewFile();
        } catch (IOException ignored) { /* Only used to notice a crash. */ }
        File core = new File(getApplicationInfo().nativeLibraryDir, "libazahar_libretro.so");
        open(core.getPath(), getIntent().getStringExtra("game"), system.getPath(), save.getPath(), log.getPath(),
                getIntent().getBooleanExtra("compatible", false));
        handler.post(this::update);
    }

    private void update() {
        float[] now = stats();
        controls.shape(now[2]);
        if (now[3] == 0) controls.status("Opening…");
        else if (now[0] > 0) {
            controls.status(String.format(Locale.US, "Speed %.0f%%   %.1f ms", now[0], now[1]));
        }
        if (now[4] == 1 && !told && !isFinishing()) {
            told = true;
            String reason = failure();
            if (reason == null) finish();
            else new AlertDialog.Builder(this).setTitle("The game could not run").setMessage(reason)
                    .setPositiveButton("Close", (dialog, which) -> finish()).setOnCancelListener(dialog -> finish()).show();
        }
        handler.postDelayed(this::update, 500);
    }

    @Override protected void onResume() {
        super.onResume();
        pause(false);
    }

    @Override protected void onPause() {
        controls.release();
        pause(true);
        if (isFinishing()) MainActivity.running(this).delete(); // Before the start screen looks for it.
        super.onPause();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
        close();
        System.exit(0); // The core cannot be opened twice in one process.
    }
}
