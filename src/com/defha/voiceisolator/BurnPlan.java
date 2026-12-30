package com.defha.voiceisolator;

import java.util.List;
import java.util.Locale;

/**
 * Pure decisions for burning the current lyrics line into an
 * exported video (no Android imports, JVM-testable): which line
 * is active at a source time, how large the burned text is, how
 * far it sits from the bottom edge, what size the re-encoded
 * video comes out at, and the user-chosen text style. The actual
 * decode / draw / encode work lives in BurnedVideoExporter.
 */
public final class BurnPlan {
    private BurnPlan() {}

    /** Longest output side; larger sources are scaled down. */
    static final int MAX_OUTPUT_SIDE = 1920;

    // ------------------------------------------------------------ style

    /**
     * How the burned line looks: a size scale relative to the
     * automatic text size, a text color, and whether the line
     * sits in the middle of the picture instead of near the
     * bottom. Immutable; encode()/decode() give a simple text
     * form for preferences, e.g. "1.0,FFFFFFFF,0".
     */
    public static final class Style {
        public static final float SCALE_SMALL = 0.8f;
        public static final float SCALE_MEDIUM = 1.0f;
        public static final float SCALE_LARGE = 1.3f;
        public static final int COLOR_WHITE = 0xFFFFFFFF;

        /** Medium white text near the bottom. */
        public static final Style DEFAULT =
                new Style(SCALE_MEDIUM, COLOR_WHITE, false);

        public final float sizeScale;
        public final int colorArgb;
        /** True: middle of the picture. False: near the bottom. */
        public final boolean middle;

        public Style(float sizeScale, int colorArgb, boolean middle) {
            this.sizeScale = clampScale(sizeScale);
            this.colorArgb = colorArgb;
            this.middle = middle;
        }

        /** "scale,ARGB-hex,middle-flag", e.g. "1.3,FFFFFF00,1". */
        public String encode() {
            return String.format(Locale.US, "%s,%08X,%d",
                    Float.toString(sizeScale), colorArgb,
                    middle ? 1 : 0);
        }

        /**
         * Parses encode() output. Null, empty, or malformed input
         * yields DEFAULT rather than throwing, so a damaged
         * preference can never break an export. A 6-digit color
         * is read as opaque RRGGBB.
         */
        public static Style decode(String text) {
            if (text == null) return DEFAULT;
            String[] parts = text.trim().split(",");
            if (parts.length != 3) return DEFAULT;
            try {
                float scale = Float.parseFloat(parts[0].trim());
                String hex = parts[1].trim();
                if (hex.startsWith("#")) hex = hex.substring(1);
                long color = Long.parseLong(hex, 16);
                if (hex.length() <= 6) color |= 0xFF000000L;
                String flag = parts[2].trim();
                boolean middle = "1".equals(flag)
                        || "true".equalsIgnoreCase(flag)
                        || "middle".equalsIgnoreCase(flag);
                if (!middle && !"0".equals(flag)
                        && !"false".equalsIgnoreCase(flag)
                        && !"bottom".equalsIgnoreCase(flag)) {
                    return DEFAULT;
                }
                return new Style(scale, (int) color, middle);
            } catch (NumberFormatException e) {
                return DEFAULT;
            }
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Style)) return false;
            Style o = (Style) other;
            return Float.compare(sizeScale, o.sizeScale) == 0
                    && colorArgb == o.colorArgb
                    && middle == o.middle;
        }

        @Override public int hashCode() {
            int h = Float.floatToIntBits(sizeScale);
            h = h * 31 + colorArgb;
            h = h * 31 + (middle ? 1 : 0);
            return h;
        }

        @Override public String toString() {
            return encode();
        }
    }

    /** Sane scale range; NaN / infinite / non-positive means 1.0. */
    static float clampScale(float scale) {
        if (Float.isNaN(scale) || Float.isInfinite(scale)
                || scale <= 0f) {
            return 1.0f;
        }
        return Math.max(0.5f, Math.min(2.0f, scale));
    }

    // ------------------------------------------------------- active line

    /**
     * Index of the line active at {@code sourceTimeMs} in the
     * original (untrimmed) source, or -1 when no line covers
     * that moment (before the first line, in a gap, or after the
     * last line ends). A line covers
     * [startMs + syncOffsetMs, endMs + syncOffsetMs): the start
     * is inclusive, the end exclusive, matching how the shifted
     * lines are displayed. Lines are expected sorted by start
     * (Lyrics keeps them ordered and non-overlapping); if lines
     * do overlap, the latest-started line that still covers the
     * moment wins. Null / empty lists and null entries are safe.
     */
    public static int activeLineIndex(List<Lyrics.Line> lines,
                                      long sourceTimeMs,
                                      long syncOffsetMs) {
        if (lines == null || lines.isEmpty()) return -1;
        // Binary search: last line whose shifted start has passed.
        int lo = 0;
        int hi = lines.size() - 1;
        int candidate = -1;
        while (lo <= hi) {
            int mid = (lo + hi) / 2;
            Lyrics.Line line = lines.get(mid);
            if (line == null) {
                // Null entries are not expected; fall back to a
                // plain scan so ordering assumptions cannot bite.
                return activeLineIndexLinear(lines, sourceTimeMs,
                        syncOffsetMs);
            }
            if (line.startMs + syncOffsetMs <= sourceTimeMs) {
                candidate = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        // The candidate is the usual answer; walk back only so an
        // earlier, longer line still counts when a later short
        // line has already ended (overlapping input).
        for (int i = candidate; i >= 0; i--) {
            Lyrics.Line line = lines.get(i);
            if (line == null) continue;
            if (sourceTimeMs < line.endMs + syncOffsetMs) return i;
            // With ordered non-overlapping lines no earlier line
            // can still be active once this one has ended and the
            // next line has started; the walk is over lyric lines
            // (hundreds at most), so it stays cheap either way.
        }
        return -1;
    }

    private static int activeLineIndexLinear(List<Lyrics.Line> lines,
                                             long sourceTimeMs,
                                             long syncOffsetMs) {
        int found = -1;
        for (int i = 0; i < lines.size(); i++) {
            Lyrics.Line line = lines.get(i);
            if (line == null) continue;
            if (line.startMs + syncOffsetMs <= sourceTimeMs
                    && sourceTimeMs < line.endMs + syncOffsetMs) {
                found = i;
            }
        }
        return found;
    }

    // ------------------------------------------------------------ sizing

    /**
     * Readable burned-text size in pixels for an output frame of
     * the given size: about 4.5% of the height, but also capped
     * at about 6% of the width so a long line still fits across
     * a vertical (portrait) video instead of overflowing, and
     * clamped to [16, 96] px. Examples: 1920x1080 -&gt; 48.6,
     * 1080x1920 -&gt; 64.8 (width cap), 1280x720 -&gt; 32.4.
     * A non-positive dimension is ignored in favor of the other;
     * both non-positive yields a plain 28 px fallback.
     */
    public static float textSizePx(int videoWidth, int videoHeight) {
        if (videoWidth <= 0 && videoHeight <= 0) return 28f;
        float size = Float.MAX_VALUE;
        if (videoHeight > 0) size = Math.min(size, videoHeight * 0.045f);
        if (videoWidth > 0) size = Math.min(size, videoWidth * 0.06f);
        return Math.max(16f, Math.min(96f, size));
    }

    /** textSizePx scaled by a Style size scale (0.8 / 1.0 / 1.3). */
    public static float styledTextSizePx(int videoWidth, int videoHeight,
                                         float sizeScale) {
        return textSizePx(videoWidth, videoHeight)
                * clampScale(sizeScale);
    }

    /** Same as styledTextSizePx, for callers holding a Style. */
    public static float textSizePx(int videoWidth, int videoHeight,
                                   float sizeScale) {
        return styledTextSizePx(videoWidth, videoHeight, sizeScale);
    }

    /**
     * Safe distance in pixels from the bottom edge of the frame
     * to the bottom of the burned text block: about 6% of the
     * height, at least 24 px, so the line clears player controls
     * and rounded corners without floating too high.
     */
    public static int bottomMarginPx(int videoHeight) {
        if (videoHeight <= 0) return 24;
        return Math.max(24, Math.round(videoHeight * 0.06f));
    }

    /**
     * Output frame size {width, height} for re-encoding a source
     * of the given size with the given clockwise rotation
     * metadata: 90/270 degrees swap the sides, the longest side
     * is scaled down to at most 1920 keeping the aspect ratio,
     * and both sides are even (H.264 requirement), at least 2.
     * Rotation is normalized first, so -90 and 270 agree, and a
     * non-right-angle value snaps to the nearest right angle
     * (video rotation metadata is always a right angle in
     * practice). Invalid source sizes yield {2, 2}.
     */
    public static int[] outputSize(int width, int height,
                                   int rotationDegrees) {
        if (width <= 0 || height <= 0) return new int[]{2, 2};
        int rotation = normalizeRotation(rotationDegrees);
        int w = (rotation == 90 || rotation == 270) ? height : width;
        int h = (rotation == 90 || rotation == 270) ? width : height;
        int longest = Math.max(w, h);
        if (longest > MAX_OUTPUT_SIDE) {
            double scale = (double) MAX_OUTPUT_SIDE / longest;
            w = (int) Math.round(w * scale);
            h = (int) Math.round(h * scale);
        }
        return new int[]{evenClamped(w), evenClamped(h)};
    }

    /** Nearest right angle in [0, 360): 0, 90, 180, or 270. */
    static int normalizeRotation(int rotationDegrees) {
        int r = ((rotationDegrees % 360) + 360) % 360;
        return ((r + 45) / 90 * 90) % 360;
    }

    private static int evenClamped(int value) {
        int even = (int) Math.round(value / 2.0) * 2;
        return Math.max(2, Math.min(MAX_OUTPUT_SIDE, even));
    }
}
