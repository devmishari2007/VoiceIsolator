package com.defha.voiceisolator;

/**
 * Visual trim selection state (pure, unit-testable): start/end handles
 * and a playhead over a known duration. All times in milliseconds.
 * The selection always keeps a minimum length and the handles can
 * never cross each other or leave the file.
 */
public final class TrimSelection {
    public static final long MIN_LENGTH_MS = 1000;

    private long durationMs;
    private long startMs;
    private long endMs;
    private long playheadMs;

    public TrimSelection(long durationMs) {
        setDuration(durationMs);
    }

    /** (Re)initializes to the full file. */
    public final void setDuration(long durationMs) {
        this.durationMs = Math.max(0, durationMs);
        this.startMs = 0;
        this.endMs = this.durationMs;
        this.playheadMs = 0;
    }

    public long durationMs() { return durationMs; }
    public long startMs() { return startMs; }
    public long endMs() { return endMs; }
    public long playheadMs() { return playheadMs; }
    public long lengthMs() { return Math.max(0, endMs - startMs); }

    public boolean isFull() {
        return startMs <= 0 && endMs >= durationMs;
    }

    /** Minimum selectable length; shorter files select whole. */
    public long minLengthMs() {
        return Math.min(MIN_LENGTH_MS, durationMs);
    }

    /** Restores a saved selection, clamped into the valid range. */
    public void restore(long start, long end, long playhead) {
        if (durationMs <= 0) {
            startMs = 0;
            endMs = 0;
            playheadMs = 0;
            return;
        }
        endMs = clamp(end, minLengthMs(), durationMs);
        startMs = clamp(start, 0, endMs - minLengthMs());
        playheadMs = clamp(playhead, 0, durationMs);
    }

    public void resetToFull() {
        startMs = 0;
        endMs = durationMs;
        playheadMs = 0;
    }

    /** Moves the start handle; returns the applied start. */
    public long moveStart(long ms) {
        if (durationMs <= 0) return startMs;
        startMs = clamp(ms, 0, endMs - minLengthMs());
        playheadMs = startMs;
        return startMs;
    }

    /** Moves the end handle; returns the applied end. */
    public long moveEnd(long ms) {
        if (durationMs <= 0) return endMs;
        endMs = clamp(ms, startMs + minLengthMs(), durationMs);
        playheadMs = endMs;
        return endMs;
    }

    public long movePlayhead(long ms) {
        playheadMs = clamp(ms, 0, durationMs);
        return playheadMs;
    }

    /** 0..1 position of a time on the timeline. */
    public float fractionOf(long ms) {
        if (durationMs <= 0) return 0f;
        float f = (float) ms / (float) durationMs;
        return f < 0f ? 0f : (f > 1f ? 1f : f);
    }

    /** Time at a 0..1 timeline position. */
    public long msAtFraction(float fraction) {
        float f = fraction < 0f ? 0f : (fraction > 1f ? 1f : fraction);
        return Math.round(f * durationMs);
    }

    public Trim.Range toRange() {
        Trim.Range r = new Trim.Range();
        r.startMs = startMs;
        r.endMs = endMs;
        r.trimmed = durationMs > 0 && !isFull();
        return r;
    }

    /**
     * Center times (ms) of {@code count} evenly spaced filmstrip
     * thumbnails covering the whole file.
     */
    public static long[] thumbTimesMs(long durationMs, int count) {
        if (count <= 0) return new long[0];
        long[] times = new long[count];
        if (durationMs <= 0) return times;
        for (int i = 0; i < count; i++) {
            times[i] = Math.round((i + 0.5) * durationMs / count);
            if (times[i] >= durationMs) times[i] = durationMs - 1;
        }
        return times;
    }

    private static long clamp(long v, long lo, long hi) {
        if (hi < lo) hi = lo;
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
