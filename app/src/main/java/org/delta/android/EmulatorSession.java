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
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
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
    private File core;
    private final File normalCore;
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
    private long fastSince;
    private int fastSteps;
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
        normalCore = core;
        linkCoreFile = new File(context.getApplicationInfo().nativeLibraryDir, "lib" + LINK_CORE + "_libretro_android.so");
    }

    // Link play, for the third-generation Pokemon games. gpSP runs them while linked, because it fakes
    // the link cable and the wireless adapter over the network and copes with its delay. VBA-M cannot
    // read gpSP's states nor gpSP VBA-M's, so linking, and going back, restart from the in-game save.
    private static final String LINK_CORE = "gpsp";
    private final File linkCoreFile;
    private LinkSession link;
    // Fast forward while linked stops at twice normal speed. The friends' games keep normal speed, and
    // gpSP holds only a short queue of their packets, so a much faster game would outrun it.
    private static final float LINK_MAX_SPEED = 2;
    private volatile boolean linkCore;
    private final LinkSession.Core linkBridge = new LinkSession.Core() {
        @Override public void start(int player) { linkStart(player); }
        @Override public boolean joined(int player) { return linkJoined(player); }
        @Override public void left(int player) { linkLeft(player); }
        @Override public void stop() { linkStop(); }
        @Override public void receive(byte[] data, int player) { linkReceive(data, player); }
        @Override public byte[] take() { return linkTake(); }
    };

    /** Ruby, Sapphire, Emerald, FireRed and LeafGreen, which gpSP can link, read from the cartridge's code. */
    static boolean canLink(GameStore.Game game, File rom) {
        if (game.console() != Console.GBA) return false;
        try (RandomAccessFile file = new RandomAccessFile(rom, "r")) {
            byte[] code = new byte[3];
            file.seek(0xAC);
            file.readFully(code);
            String family = new String(code, java.nio.charset.StandardCharsets.US_ASCII);
            return java.util.List.of("AXV", "AXP", "BPE", "BPR", "BPG").contains(family);
        } catch (IOException error) {
            return false;
        }
    }

    /** Whether the game runs on the link core, linked or not. */
    boolean onLinkCore() { return linkCore; }

    /**
     * Hosts ([host] null) or joins the phone at [host]:[port]. The first time, the game restarts from its
     * in-game save. [listener] hears what happens, on the main thread.
     */
    void startLink(String host, int port, String label, LinkSession.Listener listener) {
        LinkSession.Listener onMain = (message, ended) -> {
            Logs.i("Link: " + message);
            main.post(() -> { if (!closed) listener.event(message, ended); });
        };
        WORKER.execute(() -> {
            if (!opened || closed) return;
            try {
                if (link != null) link.close(linkBridge);
                link = null;
                if (!linkCore) {
                    if (!linkCoreFile.isFile()) throw new IOException("This build of EOS does not include the link core.");
                    switchCore(true);
                }
                String protocol = linkProtocol();
                String[] info = linkCoreInfo();
                if (!linkReady() || protocol == null || info == null) throw new IOException("This game cannot link here.");
                LinkSession.Game identity = new LinkSession.Game(info[0], info[1], protocol, romCrc(), label, "EOS player");
                link = host == null ? LinkSession.host(identity, onMain)
                        : LinkSession.join(new InetSocketAddress(host, port), identity, onMain);
                android.net.wifi.WifiManager wifi = context.getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
                if (wifi != null) {
                    // To save power, phones hold back small Wi-Fi packets, often by a tenth of a second or
                    // more, and a battle is made of many small exchanges.
                    android.net.wifi.WifiManager.WifiLock quick = wifi.createWifiLock(quickWifi(), "eos-link");
                    quick.setReferenceCounted(false);
                    quick.acquire();
                    link.onClose(quick::release);
                }
                if (host == null && wifi != null) {
                    // Friends ask the network who hosts; many phones drop such questions without this.
                    android.net.wifi.WifiManager.MulticastLock lock = wifi.createMulticastLock("eos-link-host");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                    link.onClose(lock::release);
                }
                Logs.i("Link: " + (host == null ? "hosting on port " + link.port() : "joining a friend") + " with "
                        + info[0] + " " + info[1] + ", " + protocol);
                wake();
            } catch (IOException | RuntimeException error) {
                Logs.w("Link failed", error);
                if (link != null) link.close(linkBridge);
                link = null;
                if (!opened) {
                    fail(error instanceof IOException ? (IOException) error : new IOException(error));
                    return;
                }
                onMain.event(error.getMessage() == null ? "Could not start linking." : error.getMessage(), true);
                wake();
            }
        });
    }

    /** The game file's CRC-32, which RetroArch shows when two games differ. 0 if it cannot be read. */
    private int romCrc() {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        try (java.io.InputStream in = new java.io.FileInputStream(store.rom(game))) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) > 0) crc.update(buffer, 0, count);
            return (int) crc.getValue();
        } catch (IOException error) {
            return 0;
        }
    }

    @SuppressWarnings("deprecation")
    private static int quickWifi() {
        return android.os.Build.VERSION.SDK_INT >= 29 ? android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                : android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF;
    }

    /** Leaves the link and goes back to the usual core, from the in-game save. */
    void stopLink(Runnable done) {
        WORKER.execute(() -> {
            if (!opened || closed) return;
            if (link != null) link.close(linkBridge);
            link = null;
            if (linkCore) {
                try {
                    switchCore(false);
                } catch (IOException | RuntimeException error) {
                    fail(error instanceof IOException ? (IOException) error : new IOException(error));
                    return;
                }
            }
            main.post(() -> { if (!closed) done.run(); });
            wake();
        });
    }

    /** Called by the core, inside a frame, while it waits for the other phones. */
    @SuppressWarnings("unused")
    private void linkPoll() {
        if (link != null) link.poll(linkBridge);
    }

    private void switchCore(boolean toLink) throws IOException {
        if (!flushBattery(true)) throw new IOException("Could not write the in-game save, so the game was not restarted.");
        stopAudio();
        stopMicrophone();
        closeCore();
        opened = false;
        if (toLink) {
            // A copy of the in-game save as it was before linking, in case the other core mishandles it.
            byte[] before = readFile(store.battery(game));
            if (before != null) writeFile(new File(store.saveDirectory(game), "battery-before-link.sav"), before);
            // The automatic resume point holds an older in-game save, which would undo trades made while linked.
            new AtomicFile(store.state(game, GameStore.AUTO)).delete();
        }
        core = toLink ? linkCoreFile : normalCore;
        linkCore = toLink;
        Logs.i("Link: running on " + core.getName());
        boot();
        setCheats(toLink ? new String[0] : cheats);
        updateFrameRate();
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
    void fast(boolean enabled) {
        fast = enabled;
        if (enabled && linkCore && speed > LINK_MAX_SPEED) tell("Fast forward goes up to 2x while linked.");
    }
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
            if (linkCore) tell("Save states are off while linked. Save in the game instead.");
            boolean success = !linkCore && saveState(slot);
            main.post(() -> { if (!closed) done.accept(success); });
        });
    }

    /** Reads live game details on the worker, between frames, and hands them to the main thread. */
    void team(GameInfo info, Consumer<GameInfo.Team> done) { team(info, java.util.EnumSet.noneOf(GameInfo.Part.class), done); }

    /** As above, with the battle in progress and the [parts] asked for, each left null if it fails. */
    void team(GameInfo info, java.util.Set<GameInfo.Part> parts, Consumer<GameInfo.Team> done) {
        WORKER.execute(() -> {
            if (!opened || closed) return;
            GameInfo.Team team = info.read(this::readMemory, parts);
            main.post(() -> { if (!closed) done.accept(team); });
        });
    }

    void load(String slot, Consumer<Boolean> done) {
        WORKER.execute(() -> {
            if (!opened || closed) return;
            boolean success = false;
            if (linkCore) tell("Save states are off while linked.");
            else try {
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
            if (opened && !closed && !linkCore) setCheats(codes);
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
        if (link != null) link.close(linkBridge);
        link = null;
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
            float rate = linkCore ? Math.min(speed, LINK_MAX_SPEED) : speed;
            if (linkCore) linkPace(!accelerated);
            if (link != null) link.pump(linkBridge);
            if (accelerated || muted) stopAudio();
            int steps = frames;
            if (accelerated) {
                owedSteps += frames * (double) rate;
                steps = (int) owedSteps;
                owedSteps -= steps;
            }
            // When the device cannot reach the chosen speed, still show a picture and read input regularly.
            long deadline = System.nanoTime() + (accelerated ? TimeUnit.MILLISECONDS.toNanos(25) : Long.MAX_VALUE / 2);
            int done = 0;
            for (int i = 0; i < steps; ++i) {
                boolean last = i == steps - 1 || System.nanoTime() >= deadline;
                if (!step(controls.buttons(), controls.x(), controls.y(), controls.cx(), controls.cy(),
                        controls.touchX(), controls.touchY(), controls.touching(),
                        !accelerated && !muted, last)) {
                    throw new IOException("The emulation core stopped.");
                }
                ++done;
                if (link != null) link.pump(linkBridge);
                if (last) break;
            }
            if (accelerated) logSpeed(done, rate);
            else fastSince = 0;
            if (link != null) logLinkWaits(System.nanoTime());
            else linkWaitsLogged = 0;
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

    /** Every five seconds, how fast the game really runs: a phone can be too slow for the chosen speed. */
    private long linkWaitsLogged;

    /** Every ten seconds while linked, how often the game waited for friends: a slow link shows here. */
    private void logLinkWaits(long now) {
        if (linkWaitsLogged == 0) {
            linkWaitsLogged = now;
            linkWaits();
            return;
        }
        if (now - linkWaitsLogged < TimeUnit.SECONDS.toNanos(10)) return;
        linkWaitsLogged = now;
        int[] counts = linkWaits();
        if (counts != null && counts[0] > 0) {
            Logs.i("Link: the game waited for friends in " + counts[1] + " of " + counts[0] + " frames");
        }
    }

    private void logSpeed(int steps, float rate) {
        long now = System.nanoTime();
        if (fastSince == 0) {
            fastSince = now;
            fastSteps = 0;
            return;
        }
        fastSteps += steps;
        double seconds = (now - fastSince) / 1e9;
        if (seconds < 5) return;
        Logs.i(String.format(java.util.Locale.ROOT, "Fast forward: chosen %.1fx, reached %.1fx", rate, fastSteps / seconds / fps));
        fastSince = now;
        fastSteps = 0;
    }

    private void updateFrameRate() {
        double rate = frameRate();
        fps = rate >= 20 && rate <= 240 ? rate : 60;
    }

    private void persistProgress() {
        if (!hasPlayed || !dirty) return;
        // gpSP's states would not open with the usual core next time; the in-game save is enough.
        boolean saved = linkCore || saveState("auto");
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
        if (link != null) link.close(linkBridge);
        link = null;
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
    private native boolean linkReady();
    private native String linkProtocol();
    /** The core's name and version, as it reports them. */
    private native String[] linkCoreInfo();
    private native void linkStart(int player);
    private native boolean linkJoined(int player);
    private native void linkLeft(int player);
    private native void linkStop();
    private native void linkPace(boolean on);
    private native int[] linkWaits();
    private native void linkReceive(byte[] data, int player);
    private native byte[] linkTake();
}
