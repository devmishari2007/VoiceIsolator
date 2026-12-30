package com.defha.voiceisolator;

/**
 * Pure decisions for the live video preview inside a separation
 * result (unit-testable): how the trimmed result timeline maps
 * onto the source video, when picture and mix need re-syncing,
 * what the current sliders mean as an export choice, whether a
 * re-picked source plausibly is the same video, and the preview
 * height for a given aspect. The Android playback itself lives
 * in MainActivity; the mix audio is always the separated tracks,
 * never the source video's own audio.
 */
public final class ResultVideoPlan {
    private ResultVideoPlan() {}

    /** Drift beyond this (ms) triggers a corrective video seek. */
    public static final long RESYNC_THRESHOLD_MS = 300;

    /** Start of the previewed range inside the source video. */
    public static long rangeStartMs(long trimStartMs) {
        return Math.max(0, trimStartMs);
    }

    /**
     * End of the previewed range inside the source video: the
     * chosen trim end when set, otherwise start + result length,
     * capped by the source duration when known. Always after start.
     */
    public static long rangeEndMs(long trimStartMs, long trimEndMs,
                                  long resultDurationMs,
                                  long sourceDurationMs) {
        long start = rangeStartMs(trimStartMs);
        long end;
        if (trimEndMs > start) {
            end = trimEndMs;
        } else if (resultDurationMs > 0) {
            end = start + resultDurationMs;
        } else if (sourceDurationMs > start) {
            end = sourceDurationMs;
        } else {
            end = start + 1;
        }
        if (sourceDurationMs > start) {
            end = Math.min(end, sourceDurationMs);
        }
        return Math.max(end, start + 1);
    }

    /** Length of the previewed range. */
    public static long rangeLengthMs(long trimStartMs, long trimEndMs,
                                     long resultDurationMs,
                                     long sourceDurationMs) {
        return rangeEndMs(trimStartMs, trimEndMs, resultDurationMs,
                sourceDurationMs) - rangeStartMs(trimStartMs);
    }

    /** Source-video position for a result-timeline position. */
    public static long resultToSourceMs(long resultPosMs,
                                        long trimStartMs, long trimEndMs,
                                        long resultDurationMs,
                                        long sourceDurationMs) {
        long start = rangeStartMs(trimStartMs);
        long end = rangeEndMs(trimStartMs, trimEndMs,
                resultDurationMs, sourceDurationMs);
        return Math.max(start, Math.min(end, start
                + Math.max(0, resultPosMs)));
    }

    /** Result-timeline position for a source-video position. */
    public static long sourceToResultMs(long sourcePosMs,
                                        long trimStartMs, long trimEndMs,
                                        long resultDurationMs,
                                        long sourceDurationMs) {
        long start = rangeStartMs(trimStartMs);
        long length = rangeLengthMs(trimStartMs, trimEndMs,
                resultDurationMs, sourceDurationMs);
        return Math.max(0, Math.min(length, sourcePosMs - start));
    }

    /** True when picture drifted far enough to need a seek. */
    public static boolean needsResync(long videoPosMs,
                                      long expectedSourceMs) {
        return Math.abs(videoPosMs - expectedSourceMs)
                > RESYNC_THRESHOLD_MS;
    }

    /**
     * Export choice matching the sliders exactly: full vocals with
     * no music is vocals-only, the reverse is music-only, anything
     * else (including both silent) is the current mix.
     */
    public static VideoExportPlan.AudioChoice choiceForSliders(
            int vocalPercent, int instrPercent) {
        int v = clampPercent(vocalPercent);
        int i = clampPercent(instrPercent);
        if (v > 0 && i == 0) return VideoExportPlan.AudioChoice.VOCALS;
        if (i > 0 && v == 0) return VideoExportPlan.AudioChoice.MUSIC;
        return VideoExportPlan.AudioChoice.MIX;
    }

    public static int clampPercent(int percent) {
        return Math.max(0, Math.min(100, percent));
    }

    /**
     * Whether a re-picked file plausibly is the original source:
     * it must contain video and its duration must cover the trim
     * range and sit within tolerance of the expected source length
     * (max of 3 s or 5%) when that length is known.
     */
    public static boolean relinkMatches(long trimStartMs, long trimEndMs,
                                        long resultDurationMs,
                                        boolean pickedHasVideo,
                                        long pickedDurationMs) {
        if (!pickedHasVideo || pickedDurationMs <= 0) return false;
        long start = rangeStartMs(trimStartMs);
        long rangeEnd = rangeEndMs(trimStartMs, trimEndMs,
                resultDurationMs, 0);
        if (pickedDurationMs + 1000 < rangeEnd) return false;
        long expected = trimEndMs > start ? 0
                : start + Math.max(0, resultDurationMs);
        if (expected <= 0) return true;
        long tolerance = Math.max(3000, expected / 20);
        return Math.abs(pickedDurationMs - expected) <= tolerance;
    }

    /** Poster frame position (microseconds) at the trim start. */
    public static long posterTimeUs(long trimStartMs) {
        return Math.max(0, trimStartMs) * 1000L;
    }

    /**
     * Whether the first-frame watchdog should re-attach the surface
     * and seek again: only while the mix is playing, no real frame
     * has rendered yet, and fewer than two retries were spent.
     */
    public static boolean shouldRetryFirstFrame(boolean firstFrameShown,
                                                boolean mixPlaying,
                                                int retriesSpent) {
        return !firstFrameShown && mixPlaying && retriesSpent < 2;
    }

    /**
     * Fit-center scale factors {x, y} for a TextureView of the given
     * size showing video of the given size/rotation, so the picture
     * is letterboxed instead of stretched when the box aspect was
     * clamped or fullscreen. Unknown sizes mean no scaling.
     */
    public static float[] textureFitScale(int viewWidth, int viewHeight,
                                          int videoWidth, int videoHeight,
                                          int rotation) {
        if (viewWidth <= 0 || viewHeight <= 0
                || videoWidth <= 0 || videoHeight <= 0) {
            return new float[]{1f, 1f};
        }
        int vw = videoWidth;
        int vh = videoHeight;
        if (rotation == 90 || rotation == 270) {
            int t = vw; vw = vh; vh = t;
        }
        double viewAspect = (double) viewWidth / viewHeight;
        double videoAspect = (double) vw / vh;
        if (viewAspect > videoAspect) {
            return new float[]{(float) (videoAspect / viewAspect), 1f};
        }
        return new float[]{1f, (float) (viewAspect / videoAspect)};
    }

    /**
     * Preview height for a container width, respecting rotation
     * (90/270 swap the sides) and clamped to [minHeight, maxHeight]
     * so portrait video stays watchable without eating the screen.
     */
    public static int previewHeight(int containerWidth, int videoWidth,
                                    int videoHeight, int rotation,
                                    int minHeight, int maxHeight) {
        if (containerWidth <= 0) return minHeight;
        int vw = videoWidth;
        int vh = videoHeight;
        if (rotation == 90 || rotation == 270) {
            int t = vw; vw = vh; vh = t;
        }
        if (vw <= 0 || vh <= 0) {
            return Math.max(minHeight,
                    Math.min(maxHeight, containerWidth * 9 / 16));
        }
        long height = (long) containerWidth * vh / vw;
        return (int) Math.max(minHeight, Math.min(maxHeight, height));
    }
}
