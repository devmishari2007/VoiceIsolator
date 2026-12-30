package com.defha.voiceisolator;

/**
 * Optional start/end trimming before separation or extraction (pure,
 * unit-testable). Times are typed simply: seconds ("90"), "1:30" or
 * "1:02:30"; Arabic-Indic digits are accepted too. Empty end = file end.
 */
public final class Trim {
    private Trim() {}

    public static final long MIN_LENGTH_MS = 1000;

    /** Converts Arabic-Indic / Eastern Arabic digits to ASCII digits. */
    public static String normalizeDigits(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '٠' && c <= '٩') sb.append((char) ('0' + (c - '٠')));
            else if (c >= '۰' && c <= '۹') sb.append((char) ('0' + (c - '۰')));
            else sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Parses "90", "1:30", "1:02:30" (optionally with a fractional part
     * like "1:30.5") to milliseconds. Returns -1 when unparsable or empty.
     */
    public static long parseToMs(String text) {
        if (text == null) return -1;
        String s = normalizeDigits(text).trim().replace('،', '.').replace(',', '.');
        if (s.isEmpty()) return -1;
        String[] parts = s.split(":");
        if (parts.length > 3) return -1;
        try {
            double seconds = 0;
            for (int i = 0; i < parts.length; i++) {
                String p = parts[i].trim();
                if (p.isEmpty()) return -1;
                double v = Double.parseDouble(p);
                if (v < 0 || Double.isNaN(v) || Double.isInfinite(v)) return -1;
                if (i < parts.length - 1 && v != Math.floor(v)) return -1;
                seconds = seconds * 60 + v;
            }
            return Math.round(seconds * 1000.0);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** "0:00", "1:30", "1:02:30" for display and pre-filled fields. */
    public static String formatMs(long ms) {
        if (ms < 0) ms = 0;
        long totalSec = Math.round(ms / 1000.0);
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        if (h > 0) return h + ":" + pad(m) + ":" + pad(s);
        return m + ":" + pad(s);
    }

    private static String pad(long v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    public static final class Range {
        public long startMs;
        public long endMs; // exclusive; == duration when untrimmed
        public boolean trimmed;
        public long lengthMs() { return endMs > startMs ? endMs - startMs : 0; }
    }

    /**
     * Validates typed start/end against the file duration.
     * Empty start = 0, empty end = duration.
     *
     * @throws IllegalArgumentException with an Arabic message when invalid
     */
    public static Range resolve(String startText, String endText, long durationMs) {
        Range r = new Range();
        long start = 0;
        long end = durationMs;
        if (startText != null && !startText.trim().isEmpty()) {
            start = parseToMs(startText);
            if (start < 0) {
                throw new IllegalArgumentException(
                        Strings.t("وقت البداية غير مفهوم. اكتبه مثل 0:30 أو 90."));
            }
        }
        if (endText != null && !endText.trim().isEmpty()) {
            end = parseToMs(endText);
            if (end < 0) {
                throw new IllegalArgumentException(
                        Strings.t("وقت النهاية غير مفهوم. اكتبه مثل 1:30 أو 90."));
            }
        }
        boolean endTyped = endText != null && !endText.trim().isEmpty();
        if (durationMs > 0) {
            if (start >= durationMs) {
                throw new IllegalArgumentException(Strings.t("وقت البداية بعد نهاية الملف."));
            }
            if (end > durationMs) end = durationMs;
        } else if (!endTyped) {
            end = 0; // duration unknown and no end typed: to the file end
        }
        if (end > 0 && end - start < MIN_LENGTH_MS) {
            throw new IllegalArgumentException(
                    Strings.t("المقطع المحدد قصير جدًا. اترك ثانية واحدة على الأقل بين البداية والنهاية."));
        }
        r.startMs = start;
        r.endMs = end;
        r.trimmed = start > 0 || (durationMs > 0 && end < durationMs);
        return r;
    }
}
