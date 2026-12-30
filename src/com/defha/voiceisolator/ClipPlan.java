package com.defha.voiceisolator;

/**
 * Pure decisions for the short clip cut from a result (v1.9):
 * range clamping, fade limits, and type-prefixed file names.
 */
public final class ClipPlan {
    private ClipPlan() {}

    /** Shortest clip the user can cut. */
    public static final long MIN_CLIP_MS = 500;
    /** Longest fade either side, seconds. */
    public static final int MAX_FADE_SECONDS = 5;

    /**
     * Clamps a clip range into [0, durationMs] keeping at least
     * MIN_CLIP_MS between start and end. Returns {start, end}.
     */
    public static long[] clampRange(long startMs, long endMs,
                                    long durationMs) {
        long duration = Math.max(0, durationMs);
        long start = Math.max(0, Math.min(startMs, duration));
        long end = Math.max(0, Math.min(endMs, duration));
        if (end - start < MIN_CLIP_MS) {
            end = Math.min(duration, start + MIN_CLIP_MS);
            if (end - start < MIN_CLIP_MS) {
                start = Math.max(0, end - MIN_CLIP_MS);
            }
        }
        return new long[]{start, end};
    }

    /** Fade seconds clamped to 0..MAX and half the clip length. */
    public static int clampFadeSeconds(int seconds, long clipMs) {
        int value = Math.max(0,
                Math.min(MAX_FADE_SECONDS, seconds));
        long halfSeconds = Math.max(0, clipMs / 2000);
        return (int) Math.min(value, halfSeconds);
    }

    /** File-name prefix so clips sort by kind in Downloads. */
    public static String prefix(boolean video) {
        return Strings.t(video ? "مقطع فيديو" : "مقطع صوت");
    }

    public static String fileName(String originalName, boolean video,
                                  String ext) {
        return Names.outputName(originalName, prefix(video), ext);
    }

    /** Fade envelope factor at a frame inside the clip. */
    public static float fadeFactor(long frame, long clipStart,
                                   long clipEnd, long fadeIn,
                                   long fadeOut) {
        if (clipStart < 0 || clipEnd <= clipStart) return 1f;
        float factor = 1f;
        if (fadeIn > 0 && frame < clipStart + fadeIn) {
            factor = Math.min(factor, Math.max(0f,
                    (frame - clipStart) / (float) fadeIn));
        }
        if (fadeOut > 0 && frame > clipEnd - fadeOut) {
            factor = Math.min(factor, Math.max(0f,
                    (clipEnd - frame) / (float) fadeOut));
        }
        return factor;
    }

    /** Burned-lyrics video file name. */
    public static String burnedFileName(String originalName) {
        return Names.outputName(originalName,
                Strings.t("فيديو بالكلمات"), "mp4");
    }
}
