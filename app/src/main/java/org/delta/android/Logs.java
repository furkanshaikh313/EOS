package org.delta.android;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Keeps problems in a file, so they can be shared after the system log has moved on. */
final class Logs {
    private static final String TAG = "Delta";
    private static final long MAX_FILE = 256 * 1024;
    private static File file;

    /** Each process writes its own file, because appends from two processes could interleave. */
    static void start(Context context) {
        String process = Build.VERSION.SDK_INT >= 28 ? android.app.Application.getProcessName() : "";
        File directory = directory(context);
        if (!directory.isDirectory() && !directory.mkdirs()) return;
        synchronized (Logs.class) {
            file = new File(directory, process.endsWith(":emulation") ? "emulation.txt"
                    : process.endsWith(":threeds") ? "threeds.txt"
                    : process.isEmpty() ? "process-" + android.os.Process.myPid() + ".txt" : "library.txt");
        }
        Thread.UncaughtExceptionHandler system = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            append("CRASH", "on thread " + thread.getName(), error);
            if (system != null) system.uncaughtException(thread, error);
        });
    }

    static void i(String message) {
        Log.i(TAG, message);
        append("INFO", message, null);
    }

    static void w(String message) { w(message, null); }

    static void w(String message, Throwable error) {
        Log.w(TAG, message, error);
        append("WARNING", message, error);
    }

    static void e(String message, Throwable error) {
        Log.e(TAG, message, error);
        append("ERROR", message, error);
    }

    private static synchronized void append(String level, String message, Throwable error) {
        if (file == null) return;
        try {
            if (file.length() > MAX_FILE) {
                Files.move(file.toPath(), new File(file.getPath() + ".old").toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            String line = time(System.currentTimeMillis()) + " " + level + " " + message + "\n"
                    + (error == null ? "" : Log.getStackTraceString(error) + "\n");
            try (FileOutputStream output = new FileOutputStream(file, true)) {
                output.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException unwritable) {
            Log.w(TAG, "Could not write log", unwritable);
        }
    }

    /** Gathers one report and opens the share sheet. */
    static void share(Activity activity) {
        Context context = activity.getApplicationContext();
        Toast.makeText(context, "Preparing logs…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                Files.write(report(context).toPath(), build(context).getBytes(StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "Could not prepare logs", error);
                activity.runOnUiThread(() ->
                        Toast.makeText(context, "Could not prepare the logs.", Toast.LENGTH_SHORT).show());
                return;
            }
            Uri uri = Uri.parse("content://" + context.getPackageName() + ".logs/" + LogProvider.NAME);
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "EOS logs").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri("EOS logs", uri));
            activity.runOnUiThread(() -> {
                if (!activity.isDestroyed()) activity.startActivity(Intent.createChooser(send, "Share EOS logs"));
            });
        }, "eos-logs").start();
    }

    static File report(Context context) { return new File(context.getCacheDir(), LogProvider.NAME); }

    /** Where the 3DS core writes its own messages for the current game. */
    static File threeDs(Context context) { return new File(directory(context), "threeds-core.txt"); }

    private static File directory(Context context) { return new File(context.getFilesDir(), "logs"); }

    private static String build(Context context) {
        StringBuilder text = new StringBuilder("EOS logs, ").append(time(System.currentTimeMillis())).append('\n');
        try {
            PackageInfo app = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            text.append("App ").append(app.versionName).append(", installed ").append(time(app.lastUpdateTime)).append('\n');
        } catch (android.content.pm.PackageManager.NameNotFoundException impossible) {
            text.append("App version unknown\n");
        }
        text.append("Phone ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ")
                .append(Build.VERSION.RELEASE).append(", ").append(String.join("/", Build.SUPPORTED_ABIS)).append('\n');
        android.util.DisplayMetrics screen = context.getResources().getDisplayMetrics();
        text.append("Screen ").append(screen.widthPixels).append('x').append(screen.heightPixels).append(", density ")
                .append(screen.density).append('\n');
        appendExits(context, text);
        File[] files = directory(context).listFiles();
        if (files != null) {
            java.util.Arrays.sort(files);
            for (File saved : files) {
                text.append("\n== ").append(saved.getName()).append('\n');
                try {
                    text.append(new String(Files.readAllBytes(saved.toPath()), StandardCharsets.UTF_8));
                } catch (IOException error) {
                    text.append("Unreadable: ").append(error).append('\n');
                }
            }
        }
        // Without special permission this returns only this app's own lines.
        text.append("\n== Recent system log for EOS\n");
        try {
            Process logcat = new ProcessBuilder("logcat", "-d", "-t", "1500", "-v", "time").redirectErrorStream(true).start();
            try (InputStream input = logcat.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) > 0; ) bytes.write(buffer, 0, count);
                text.append(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            } finally {
                logcat.destroy();
            }
        } catch (IOException error) {
            text.append("Unavailable: ").append(error).append('\n');
        }
        return text.toString();
    }

    /** Android's own record of why the app last stopped, which covers crashes inside an emulator core. */
    private static void appendExits(Context context, StringBuilder text) {
        if (Build.VERSION.SDK_INT < 30) return;
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) return;
        text.append("\n== Last times the app stopped\n");
        for (ApplicationExitInfo exit : manager.getHistoricalProcessExitReasons(context.getPackageName(), 0, 8)) {
            String reason = switch (exit.getReason()) {
                case ApplicationExitInfo.REASON_CRASH -> "crash";
                case ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in emulator core";
                case ApplicationExitInfo.REASON_ANR -> "froze";
                case ApplicationExitInfo.REASON_LOW_MEMORY -> "out of memory";
                case ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by user";
                default -> "reason " + exit.getReason();
            };
            text.append(time(exit.getTimestamp())).append(' ').append(exit.getProcessName()).append(": ").append(reason)
                    .append(exit.getDescription() == null ? "" : ", " + exit.getDescription()).append('\n');
        }
    }

    private static String time(long when) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(when));
    }
}
