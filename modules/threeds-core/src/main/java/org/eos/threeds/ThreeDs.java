package org.eos.threeds;

import android.os.Build;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Runs one 3DS game with the Azahar core.
 *
 * <p><b>Use it in a process of its own.</b> Put {@code android:process=":threeds"} on the activity, and after
 * {@link #close()} end that process with {@code System.exit(0)}. The core can be opened only once in a process, and
 * this way a crash in it closes the game and not the app.
 *
 * <p>Call everything from the main thread: {@link #attach}, {@link #open}, then {@link #pause} and {@link #input}.
 */
public final class ThreeDs {
    /** Button numbers. Combine them for {@link #input} as {@code 1 << BUTTON_A | 1 << BUTTON_LEFT}. */
    public static final int BUTTON_B = 0, BUTTON_Y = 1, BUTTON_SELECT = 2, BUTTON_START = 3, BUTTON_UP = 4,
            BUTTON_DOWN = 5, BUTTON_LEFT = 6, BUTTON_RIGHT = 7, BUTTON_A = 8, BUTTON_X = 9, BUTTON_L = 10,
            BUTTON_R = 11, BUTTON_ZL = 12, BUTTON_ZR = 13;

    /** File types the core can open. A .cia has to be installed on a 3DS first, so it is not one of them. */
    public static String[] extensions() {
        return new String[]{"3ds", "3dsx", "cci", "cxi", "app", "axf", "elf", "zcci", "zcxi", "z3dsx"};
    }

    private static final boolean LOADED = load();
    private static volatile boolean opened;

    private ThreeDs() {}

    /** Whether this device's processor can run the core. It also needs OpenGL ES 3.2, reported by {@link #failure()}. */
    public static boolean supported() {
        for (String abi : Build.SUPPORTED_64_BIT_ABIS) if (abi.equals("arm64-v8a")) return true;
        return false;
    }

    /**
     * Starts a game. Watch {@link #stats()} for {@code ready}, or {@code ended} with a {@link #failure()}.
     *
     * @param data       a private folder for the core's files and the player's saves. Keep it between games.
     * @param log        a file to add the core's messages to
     * @param compatible slower graphics that avoid geometry shaders, for devices that show a black picture
     */
    public static void open(File game, File data, File log, boolean compatible) throws IOException {
        if (opened) throw new IllegalStateException("The core can be opened only once in a process");
        if (!supported()) throw new IOException("3DS games need a 64-bit ARM processor");
        if (!LOADED) throw new IOException("The 3DS core is missing from this build");
        File system = new File(data, "system"), save = new File(data, "save");
        if (!system.isDirectory() && !system.mkdirs() || !save.isDirectory() && !save.mkdirs()) {
            throw new IOException("The 3DS folder could not be made");
        }
        opened = true;
        nativeOpen(game.getPath(), system.getPath(), save.getPath(), log.getPath(), compatible);
    }

    /** Draws the game on this view, now and whenever Android makes its surface again. */
    public static void attach(SurfaceView view) {
        if (!LOADED) return;
        view.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {}
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                nativeSurface(holder.getSurface());
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) { nativeSurface(null); }
        });
    }

    /**
     * Where the picture goes on the view, in pixels. Nothing shows until this is set. Both 3DS screens are one
     * picture, {@link Stats#aspect} wide for its height, with the touch screen in the middle of the lower half.
     */
    public static void picture(int left, int top, int right, int bottom) {
        if (LOADED) nativePicture(left, top, right, bottom);
    }

    /**
     * What the player is holding now.
     *
     * @param x      circle pad, -32767 (left) to 32767 (right)
     * @param y      circle pad, -32767 (up) to 32767 (down)
     * @param touchX across the whole picture, -32767 (left edge) to 32767 (right edge)
     * @param touchY down the whole picture, -32767 (top edge) to 32767 (bottom edge)
     */
    public static void input(int buttons, int x, int y, boolean touching, int touchX, int touchY) {
        if (LOADED) nativeInput(buttons, x, y, touching, touchX, touchY);
    }

    /** Call from onPause and onResume. */
    public static void pause(boolean paused) {
        if (LOADED) nativePause(paused);
    }

    /** Runs as fast as the device can, without sound. */
    public static void unlimited(boolean value) {
        if (LOADED) nativeUnlimited(value);
    }

    /** Keeps the game silent. */
    public static void mute(boolean value) {
        if (LOADED) nativeMute(value);
    }

    public static Stats stats() { return new Stats(LOADED ? nativeStats() : new float[]{0, 0, 400 / 480f, 0, 0}); }

    /** Why the game stopped by itself, or null. */
    public static String failure() { return LOADED ? nativeFailure() : null; }

    /**
     * Looks for byte strings in the running console's memory. This reads all of it, so call it away from the main
     * thread and not often.
     *
     * @param wanted each at least 4 bytes long and not starting with 4 zeros; in memory they must start on a multiple of 4
     * @param most   how many places to report for each
     * @return pairs of a number in {@code wanted} and an address for {@link #read}
     */
    public static long[] find(byte[][] wanted, int most) {
        return LOADED && opened ? nativeFind(wanted, most) : new long[0];
    }

    /** Copies from the running console's memory, or null when there is nothing at that address any more. Any thread. */
    public static byte[] read(long address, int size) {
        return LOADED && opened ? nativeRead(address, size) : null;
    }

    /** Saves and closes the game, waiting until it has. End the process after this. */
    public static void close() {
        if (LOADED) nativeClose();
    }

    public static final class Stats {
        /** 100 is the speed of a real 3DS. */
        public final float speedPercent;
        /** Time spent on each frame. Full speed needs less than 16.7. */
        public final float frameMillis;
        /** Width divided by height of the picture. */
        public final float aspect;
        public final boolean ready, ended;

        private Stats(float[] values) {
            speedPercent = values[0];
            frameMillis = values[1];
            aspect = values[2];
            ready = values[3] != 0;
            ended = values[4] != 0;
        }
    }

    /** Whether a game's header says its contents are encrypted. The core needs a decrypted copy. */
    public static boolean encrypted(File game) {
        try (RandomAccessFile in = new RandomAccessFile(game, "r")) {
            long start = 0;
            if ("NCSD".equals(magic(in, 0x100))) {
                in.seek(0x120);
                start = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt())) * 0x200;
            }
            if (!"NCCH".equals(magic(in, start + 0x100))) return false;
            in.seek(start + 0x18f);
            return (in.readByte() & 4) == 0;
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static String magic(RandomAccessFile in, long at) throws IOException {
        byte[] bytes = new byte[4];
        in.seek(at);
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static boolean load() {
        if (!supported()) return false;
        try {
            System.loadLibrary("threeds_bridge");
            return true;
        } catch (UnsatisfiedLinkError missing) { // Installed for another processor, as on most virtual phones.
            return false;
        }
    }

    private static native void nativeOpen(String game, String system, String save, String log, boolean compatible);
    private static native void nativeSurface(Surface surface);
    private static native void nativePicture(int left, int top, int right, int bottom);
    private static native void nativeInput(int buttons, int x, int y, boolean touching, int touchX, int touchY);
    private static native void nativePause(boolean paused);
    private static native void nativeUnlimited(boolean value);
    private static native void nativeMute(boolean value);
    private static native float[] nativeStats();
    private static native String nativeFailure();
    private static native long[] nativeFind(byte[][] wanted, int most);
    private static native byte[] nativeRead(long address, int size);
    private static native void nativeClose();
}
