package org.delta.android;

/** Turns display refresh timestamps into the number of emulated frames that are due. */
final class FramePacer {
    private static final int MAX_DUE = 3;
    private static final double SNAP = .006;
    private long last;
    private double owed;

    void reset() {
        last = 0;
        owed = 0;
    }

    int due(long frameTimeNanos, double fps) {
        if (last == 0) {
            last = frameTimeNanos;
            return 1;
        }
        double elapsed = (frameTimeNanos - last) * fps / 1_000_000_000d;
        last = frameTimeNanos;
        // Run a 59.7 or 60.1 fps console in lockstep with a 60 or 120 Hz display, which avoids a
        // periodic doubled or skipped frame. SNAP must stay below EmulatorSession's audio correction.
        double snapped = elapsed >= .75 ? Math.round(elapsed) : 1d / Math.max(1, Math.round(1 / Math.max(elapsed, .01)));
        if (Math.abs(elapsed - snapped) < SNAP * snapped) elapsed = snapped;
        owed += elapsed;
        int frames = (int) (owed + .001);
        owed -= frames;
        // After a stall, drop the backlog instead of racing to catch up.
        return Math.min(frames, MAX_DUE);
    }
}
