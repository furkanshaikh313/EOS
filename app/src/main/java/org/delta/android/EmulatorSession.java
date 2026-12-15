package org.delta.android;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Build;
import android.os.Looper;
import android.util.AtomicFile;
import android.view.Choreographer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

final class EmulatorSession {
    static { System.loadLibrary("delta_bridge"); }

    record Input(int buttons, int x, int y, int cx, int cy, int touchX, int touchY, boolean touching) {
        static final Input NONE = new Input(0, 0, 0, 0, 0, 0, 0, false);
    }

    interface Client {
        void frame(int[] pixels, int width, int height, float aspect);
        void ready();
        void failure(String message);
        void message(String message);
        /** A small picture of the current frame, or null. Called on the emulator worker. */
        Bitmap thumbnail();
    }

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
                task.run();
            }, "delta-emulation"));
    private static EmulatorSession active;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final GameStore store;
    private final GameStore.Game game;
    private final File core;
    private final Client client;
    private String[] cheats;
    private final Context context;
    private final boolean deviceMicrophone;
    private volatile Input input = Input.NONE;
    private volatile boolean foreground, paused, muted, fast, closed, stopped;
    private boolean opened, hasPlayed, dirty, autoRotated;
    // Frames owed to the display. The main thread adds on each vsync; the worker consumes.
    private final AtomicInteger due = new AtomicInteger();
    private final FramePacer pacer = new FramePacer();
    private volatile boolean playing;
    private volatile double fps = 60;
    private volatile float speed = 3;
    private double owedSteps;
    private long lastBattery;
    private int sampleRate;
    private long audioWritten, audioReceived, audioLogged;
    private double audioLevel;
    private int audioPeak, audioReports, audioFailures;
    private AudioTrack audio;
    private AudioRecord microphone;
    private int microphoneRate;
    private byte[] previousBattery, previousClock;

    EmulatorSession(Context context, GameStore store, GameStore.Game game, Client client, boolean muted,
                    boolean deviceMicrophone, String[] initialCheats) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.game = game;
        this.client = client;
        this.muted = muted;
        cheats = initialCheats;
        this.deviceMicrophone = deviceMicrophone
                && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        core = new File(context.getApplicationInfo().nativeLibraryDir, game.console().libraryName());
    }

    void start(boolean resume) {
        WORKER.execute(() -> {
            if (closed) return;
            try {
                if (!core.isFile()) throw new IOException("This Android build is missing the " + game.console().label + " core.");
                if (!store.rom(game).isFile()) throw new IOException("The game file is missing. Import it again.");
                if (active != null && active != this) {
                    active.closed = true;
                    active.release();
                }
                boot();
                if (resume) {
                    byte[] automatic = readFile(store.state(game, "auto"));
                    if (automatic != null && !writeSave(automatic, true)) tell("The automatic state could not be restored.");
                }
                setCheats(cheats);
                updateFrameRate();
                store.markPlayed(game);
                main.post(() -> { if (!closed) client.ready(); });
                wake();
            } catch (IOException | RuntimeException error) {
                fail(error);
            }
        });
    }

    /** Loads the core, the game and its in-game save. Runs on the worker. */
    private void boot() throws IOException {
        openCore(core.getPath(), store.rom(game).getPath(), store.systemDirectory().getPath(),
                store.saveDirectory(game).getPath(), deviceMicrophone,
                Build.SUPPORTED_ABIS.length > 0 && "x86_64".equals(Build.SUPPORTED_ABIS[0]));
        opened = true;
        active = this;
        batteryRejected = false;
        previousBattery = readFile(store.battery(game));
        boolean batteryLoaded = previousBattery == null || writeSave(previousBattery, false);
        // Some cores finalize save RAM and graphics only after their first frame.
        if (!step(0, 0, 0, 0, 0, 0, 0, false, false, true)) {
            throw new IOException("The emulation core stopped during launch.");
        }
        if (!batteryLoaded && !writeSave(previousBattery, false)) {
            // Retain the user's imported data until they explicitly replace it.
            batteryRejected = true;
            tell("The core could not read this in-game save.");
        }
        // Without this, a Game Boy Color clock restarts each launch and the game reports it as reset.
        previousClock = readFile(store.clock(game));
        if (previousClock != null && !writeClock(previousClock)) {
            Logs.w("The core did not accept the saved clock (" + previousClock.length + " bytes)");
        }
    }

    private boolean batteryRejected;

    void input(Input input) { this.input = input; }
    void fast(boolean enabled) { fast = enabled; }
    void speed(float multiple) { speed = multiple; }

    void foreground(boolean visible) {
        foreground = visible;
        if (!visible) input = Input.NONE;
        WORKER.execute(() -> {
            if (closed || !opened) return;
            if (visible) wake();
            else {
                stopAudio();
                stopMicrophone();
                persistProgress();
            }
        });
    }

    void paused(boolean pause) {
        paused = pause;
        WORKER.execute(() -> {
            if (!opened || closed) return;
            if (pause) {
                stopAudio();
                stopMicrophone();
                flushBattery(false);
            } else wake();
        });
    }

    void save(String slot, Consumer<Boolean> done) {
        WORKER.execute(() -> {
            if (!opened || closed) return;
            boolean success = saveState(slot);
            main.post(() -> { if (!closed) done.accept(success); });
        });
    }

    /** Reads live game details on the worker, between frames, and hands them to the main thread. */
    void team(GameInfo info, Consumer<GameInfo.Team> done) { team(info, java.util.EnumSet.noneOf(GameInfo.Part.class), done); }

    /** As above, with the battle in progress and the [parts] asked for, each left null if it fails. */
    void team(GameInfo info, java.util.Set<GameInfo.Part> parts, Consumer<GameInfo.Team> done) {
        WORKER.execute(() -> {
            if (!opened || closed) return;
            GameInfo.Memory memory = this::readMemory;
            GameInfo.Team read = info.team(memory);
            try {
                read = read.with(info.trainer(memory));
            } catch (RuntimeException error) {
                Logs.w("Could not read the player's details", error);
            }
            try {
                read = read.withBattle(info.battle(memory));
            } catch (RuntimeException error) {
                Logs.w("Could not read the battle", error);
            }
            try {
                if (parts.contains(GameInfo.Part.BAG)) read = read.withBag(info.bag(memory));
            } catch (RuntimeException error) {
                Logs.w("Could not read the bag", error);
            }
            try {
                if (parts.contains(GameInfo.Part.DEX)) read = read.withDex(info.dex(memory));
            } catch (RuntimeException error) {
                Logs.w("Could not read the dex", error);
            }
            try {
                if (parts.contains(GameInfo.Part.BOXES)) read = read.withBoxes(info.boxes(memory));
            } catch (RuntimeException error) {
                Logs.w("Could not read the boxes", error);
            }
            try {
                if (parts.contains(GameInfo.Part.GUIDE)) read = read.withGuide(info.guide(memory));
            } catch (RuntimeException error) {
                Logs.w("Could not read the guide", error);
            }
            GameInfo.Team team = read;
            main.post(() -> { if (!closed) done.accept(team); });
        });
    }

    void load(String slot, Consumer<Boolean> done) {
        WORKER.execute(() -> {
            if (!opened || closed) return;
            boolean success = false;
            try {
                byte[] bytes = readFile(store.state(game, slot));
                if (bytes != null) {
                    // Keep where the player was, so loading the wrong state can be undone.
                    byte[] current = readSave(true);
                    Bitmap picture = current == null ? null : client.thumbnail();
                    success = writeSave(bytes, true);
                    if (success) {
                        dirty = true;
                        if (current != null) storeState(GameStore.UNDO, current, picture);
                    }
                }
            } catch (IOException error) {
                Logs.w("State read failed", error);
            }
            boolean loaded = success;
            main.post(() -> { if (!closed) done.accept(loaded); });
        });
    }

    void reset() {
        WORKER.execute(() -> {
            if (!opened || closed) return;
            dirty = true;
            if (game.console() != Console.N64) {
                resetCore();
                return;
            }
            // Mupen only offers a soft reset, which some games never recover from. Power-cycle instead.
            if (!flushBattery(true)) return;
            try {
                stopAudio();
                closeCore();
                opened = false;
                boot();
                setCheats(cheats);
                updateFrameRate();
                wake();
            } catch (IOException | RuntimeException error) {
                fail(error);
            }
        });
    }

    void cheats(String[] codes) {
        WORKER.execute(() -> {
            cheats = codes;
            if (opened && !closed) setCheats(codes);
        });
    }

    void close() {
        if (closed) return;
        closed = true;
        WORKER.execute(() -> {
            try {
                release();
            } finally {
                stopped = true;
            }
        });
    }

    boolean stopped() { return stopped; }

    private void release() {
        playing = false;
        stopAudio();
        stopMicrophone();
        if (!opened) return;
        try {
            persistProgress();
        } finally {
            closeCore();
            opened = false;
            if (active == this) active = null;
        }
    }

    private void wake() {
        if (!foreground || paused || closed || !opened) return;
        playing = true;
        due.set(0);
        main.post(() -> {
            Choreographer choreographer = Choreographer.getInstance();
            choreographer.removeFrameCallback(vsync);
            pacer.reset();
            choreographer.postFrameCallback(vsync);
        });
    }

    private final Choreographer.FrameCallback vsync = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!playing || !foreground || paused || closed) return;
            Choreographer.getInstance().postFrameCallback(this);
            int frames = pacer.due(frameTimeNanos, fps);
            // Only queue work when the worker is idle, so a slow device skips video instead of lagging.
            if (frames > 0 && due.getAndAccumulate(frames, (a, b) -> Math.min(a + b, 3)) == 0) {
                WORKER.execute(EmulatorSession.this::runFrame);
            }
        }
    };

    private void runFrame() {
        int frames = due.getAndSet(0);
        if (frames == 0 || !foreground || paused || closed || !opened) return;
        try {
            Input controls = input;
            if ((controls.buttons() & (1 << PlayerView.L2)) == 0) stopMicrophone();
            boolean accelerated = fast;
            if (accelerated || muted) stopAudio();
            int steps = frames;
            if (accelerated) {
                owedSteps += frames * (double) speed;
                steps = (int) owedSteps;
                owedSteps -= steps;
            }
            // When the device cannot reach the chosen speed, still show a picture and read input regularly.
            long deadline = System.nanoTime() + (accelerated ? TimeUnit.MILLISECONDS.toNanos(25) : Long.MAX_VALUE / 2);
            for (int i = 0; i < steps; ++i) {
                boolean last = i == steps - 1 || System.nanoTime() >= deadline;
                if (!step(controls.buttons(), controls.x(), controls.y(), controls.cx(), controls.cy(),
                        controls.touchX(), controls.touchY(), controls.touching(),
                        !accelerated && !muted, last)) {
                    throw new IOException("The emulation core stopped.");
                }
                if (last) break;
            }
            hasPlayed = true;
            dirty = true;
            long now = System.nanoTime();
            if (now - lastBattery > TimeUnit.SECONDS.toNanos(30)) {
                flushBattery(false);
                lastBattery = now;
            }
            updateFrameRate();
        } catch (IOException | RuntimeException error) {
            fail(error);
        }
    }

    private void updateFrameRate() {
        double rate = frameRate();
        fps = rate >= 20 && rate <= 240 ? rate : 60;
    }

    private void persistProgress() {
        if (!hasPlayed || !dirty) return;
        boolean saved = saveState("auto");
        boolean battery = flushBattery(false);
        if (saved && battery) dirty = false;
    }

    private boolean saveState(String slot) {
        byte[] bytes = readSave(true);
        return bytes != null && storeState(slot, bytes, client.thumbnail());
    }

    private boolean storeState(String slot, byte[] bytes, Bitmap picture) {
        boolean auto = slot.equals(GameStore.AUTO);
        try {
            // Copy what is about to be replaced. Auto saves rotate once per session, since they repeat often.
            String backup = auto ? autoRotated ? null : GameStore.AUTO_OLD
                    : slot.equals(GameStore.UNDO) ? null : GameStore.BACKUP + slot;
            if (backup != null && store.state(game, slot).isFile()) {
                try {
                    store.copyState(game, slot, backup);
                } catch (IOException error) {
                    if (!auto) throw error;
                    Logs.w("Auto save backup failed", error);
                }
            }
            writeFile(store.state(game, slot), bytes);
            if (auto) autoRotated = true;
            storeThumbnail(slot, picture);
            return true;
        } catch (IOException error) {
            Logs.w("State write failed", error);
            return false;
        }
    }

    private void storeThumbnail(String slot, Bitmap picture) {
        File file = store.thumbnail(game, slot);
        if (picture != null) {
            var png = new ByteArrayOutputStream();
            picture.compress(Bitmap.CompressFormat.PNG, 100, png);
            picture.recycle();
            try {
                writeFile(file, png.toByteArray());
                return;
            } catch (IOException error) {
                Logs.w("Thumbnail write failed", error);
            }
        }
        // Never leave an old picture on a new state.
        new AtomicFile(file).delete();
    }

    private boolean flushBattery(boolean notify) {
        if (!hasPlayed || batteryRejected) return true;
        flushClock();
        byte[] bytes = readSave(false);
        if (bytes == null || Arrays.equals(previousBattery, bytes)) return true;
        try {
            writeFile(store.battery(game), bytes);
            previousBattery = bytes;
            return true;
        } catch (IOException error) {
            if (notify) tell("Could not write the in-game save.");
            Logs.w("Save write failed", error);
            return false;
        }
    }

    /** Stores the cartridge clock beside the in-game save. Only Game Boy Color clock games have one. */
    private void flushClock() {
        byte[] bytes = readClock();
        if (bytes == null || Arrays.equals(previousClock, bytes)) return;
        try {
            writeFile(store.clock(game), bytes);
            previousClock = bytes;
        } catch (IOException error) {
            Logs.w("Clock write failed", error);
        }
    }

    private static byte[] readFile(File file) throws IOException {
        AtomicFile atomic = new AtomicFile(file);
        if (!atomic.getBaseFile().isFile() && !new File(file.getPath() + ".bak").isFile()) return null;
        if (file.length() > GameStore.MAX_STATE) throw new IOException("Save exceeds the size limit.");
        byte[] bytes = atomic.readFully();
        if (bytes.length > GameStore.MAX_STATE) throw new IOException("Save exceeds the size limit.");
        return bytes;
    }

    private static void writeFile(File file, byte[] bytes) throws IOException {
        try (var input = new ByteArrayInputStream(bytes)) {
            GameStore.writeAtomically(file, input, GameStore.MAX_STATE);
        }
    }

    @SuppressWarnings("unused") // Called on the emulator worker by JNI.
    private void acceptVideo(int[] pixels, int width, int height, float aspect) {
        if (!closed) client.frame(pixels, width, height, aspect);
    }

    @SuppressWarnings("unused") // Called on the emulator worker by JNI.
    private void acceptAudio(short[] samples, int length, int rate) {
        if (rate < 8000 || rate > 192000 || closed || !foreground || paused) return;
        try {
            if (audio == null || sampleRate != rate) startAudio(rate);
            int target = audioTarget(rate);
            long queued = audioWritten - (audio.getPlaybackHeadPosition() & 0xffffffffL);
            audioLevel += (queued - audioLevel) * .08;
            // Nudge playback speed by at most 0.8% to keep the buffer level steady against the display clock.
            double error = Math.max(-1, Math.min(1, (audioLevel - target) / target));
            double pace = 1 + .008 * error;
            // A game running below full speed cannot fill the buffer. Slow the sound with it instead of cutting out.
            if (error < -.5) pace += (error + .5) * .8;
            audio.setPlaybackRate((int) Math.round(rate * pace));
            int written = audio.write(samples, 0, length, AudioTrack.WRITE_NON_BLOCKING);
            if (written < 0) throw new IllegalStateException("Audio write failed: " + written);
            audioWritten += written / 2;
            logAudio(samples, length, rate);
        } catch (RuntimeException unsupported) { // Play on without sound rather than stopping the game.
            Logs.w("Audio output failed", unsupported);
            stopAudio();
            // Outputs can vanish briefly, for example when headphones disconnect, so try again a few times.
            if (++audioFailures < 5) return;
            muted = true;
            tell("Audio output is unavailable.");
        }
    }

    private void startAudio(int rate) {
        stopAudio();
        int minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minimum < 0) throw new IllegalStateException("No audio output at " + rate + " Hz: " + minimum);
        audio = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                // Whole 4-byte stereo frames only: Android rejects any other size.
                .setBufferSizeInBytes((Math.max(minimum * 2, rate * 4 / 6) + 3) / 4 * 4).build();
        sampleRate = rate;
        int target = audioTarget(rate);
        // By default Android stays silent until the whole buffer is full, at the start and after every dropout.
        if (Build.VERSION.SDK_INT >= 31) {
            audio.setStartThresholdInFrames(Math.min(target, audio.getBufferSizeInFrames()));
        }
        Logs.i("Audio started at " + rate + " Hz, buffer " + audio.getBufferSizeInFrames() + " frames");
        // Start with a cushion of silence so one late frame does not cause a dropout.
        short[] cushion = new short[target * 2];
        audioWritten = Math.max(0, audio.write(cushion, 0, cushion.length, AudioTrack.WRITE_NON_BLOCKING)) / 2;
        audioLevel = audioWritten;
        audioPeak = 0;
        audioReceived = 0;
        audioLogged = System.nanoTime();
        audio.play();
    }

    /** Records whether the game makes sound and whether the phone plays it, so a shared log can explain silence. */
    private void logAudio(short[] samples, int length, int rate) {
        for (int i = 0; i < length; i += 8) audioPeak = Math.max(audioPeak, Math.abs((int) samples[i]));
        audioReceived += length / 2;
        long now = System.nanoTime();
        double seconds = (now - audioLogged) / 1e9;
        if (seconds < (audioReports < 3 ? 5 : 60)) return;
        ++audioReports;
        audioFailures = 0;
        var manager = context.getSystemService(AudioManager.class);
        var route = audio.getRoutedDevice();
        Logs.i("Audio: game peak " + audioPeak + ", speed " + Math.round(100 * audioReceived / (rate * seconds))
                + "%, dropouts " + audio.getUnderrunCount() + ", played " + audio.getPlaybackHeadPosition()
                + ", media volume " + (manager == null ? "unknown" : manager.getStreamVolume(AudioManager.STREAM_MUSIC)
                + "/" + manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
                + ", output type " + (route == null ? "none" : route.getType()));
        audioPeak = 0;
        audioReceived = 0;
        audioLogged = now;
    }

    private static int audioTarget(int rate) { return rate / 14; }

    private void stopAudio() {
        if (audio == null) return;
        audio.release();
        audio = null;
    }

    @SuppressWarnings("unused") // Called by Libretro on the emulator worker.
    private int readMicrophone(ByteBuffer samples, int count, int rate) {
        if (!deviceMicrophone || closed || paused || !foreground
                || (input.buttons() & (1 << PlayerView.L2)) == 0 || rate < 8000 || rate > 48000) return 0;
        try {
            if (microphone == null || microphoneRate != rate) {
                stopMicrophone();
                int minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (minimum < 0 || context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) return 0;
                microphone = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                        .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                        .setBufferSizeInBytes((Math.max(minimum, rate / 5) + 1) / 2 * 2).build();
                microphoneRate = rate;
                microphone.startRecording();
            }
            return Math.max(0, microphone.read(samples, count * 2, AudioRecord.READ_NON_BLOCKING)) / 2;
        } catch (RuntimeException unavailable) {
            stopMicrophone();
            return 0;
        }
    }

    private void stopMicrophone() {
        if (microphone == null) return;
        microphone.release();
        microphone = null;
    }

    private void tell(String message) {
        main.post(() -> { if (!closed) client.message(message); });
    }

    private void fail(Exception error) {
        Logs.e("Emulation failed", error);
        playing = false;
        stopAudio();
        stopMicrophone();
        if (opened) {
            closeCore();
            opened = false;
            if (active == this) active = null;
        }
        main.post(() -> { if (!closed) client.failure(error.getMessage()); });
    }

    private native void openCore(String core, String rom, String system, String saves, boolean microphone,
                                 boolean preferInterpreter) throws IOException;
    private native void closeCore();
    private native double frameRate();
    private native boolean step(int buttons, int x, int y, int cx, int cy, int touchX, int touchY,
                                boolean touching, boolean audio, boolean video);
    private native byte[] readSave(boolean state);
    private native boolean writeSave(byte[] data, boolean state);
    private native byte[] readClock();
    private native boolean writeClock(byte[] data);
    private native byte[] readMemory(long address, int size);
    private native void resetCore();
    private native void setCheats(String[] cheats);
}
