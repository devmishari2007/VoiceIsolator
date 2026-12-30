package com.defha.voiceisolator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Synced lyrics lines (pure, unit-testable): a line is text with a
 * start/end time. Built from recognizer timestamp segments, shown
 * music-app style under the video, editable line by line, and
 * exported as TXT / SRT / LRC. Times are approximate by nature
 * (singing is harder than speech) and the user can fix them.
 */
public final class Lyrics {
    private Lyrics() {}

    public static final class Line {
        public long startMs;
        public long endMs;
        public String text;

        public Line(long startMs, long endMs, String text) {
            this.startMs = Math.max(0, startMs);
            this.endMs = Math.max(this.startMs, endMs);
            this.text = text != null ? text.trim() : "";
        }
    }

    /** Short display lines the user can absorb at a glance. */
    static final int MAX_LINE_CHARS = 44;
    static final int MAX_LINE_WORDS = 7;

    /** One word with approximate timing inside its line. */
    public static final class Word {
        public final String text;
        public final long startMs;
        public final long endMs;
        public final int charStart;
        public final int charEnd;
        Word(String text, long startMs, long endMs,
             int charStart, int charEnd) {
            this.text = text; this.startMs = startMs;
            this.endMs = Math.max(startMs, endMs);
            this.charStart = charStart; this.charEnd = charEnd;
        }
    }

    /**
     * Approximate per-word timing inside a line. The recognizer
     * gives segment timestamp tokens, not word times, so words
     * share the line span in proportion to their spoken length
     * (letters/digits, with a pause after punctuation). Works for
     * old saved lines at display time and for Arabic (RTL text is
     * kept in logical order; the view handles direction) and
     * English alike. Timing is approximate by nature.
     */
    public static List<Word> words(Line line) {
        List<Word> out = new ArrayList<Word>();
        if (line == null || line.text == null) return out;
        String text = line.text;
        List<int[]> spans = new ArrayList<int[]>();
        int i = 0;
        while (i < text.length()) {
            while (i < text.length()
                    && Character.isWhitespace(text.charAt(i))) i++;
            if (i >= text.length()) break;
            int start = i;
            while (i < text.length()
                    && !Character.isWhitespace(text.charAt(i))) i++;
            spans.add(new int[]{start, i});
        }
        if (spans.isEmpty()) return out;
        long span = Math.max(1, line.endMs - line.startMs);
        double total = 0;
        double[] weights = new double[spans.size()];
        for (int k = 0; k < spans.size(); k++) {
            String w = text.substring(spans.get(k)[0], spans.get(k)[1]);
            int spoken = 0;
            for (int c = 0; c < w.length(); c++) {
                char ch = w.charAt(c);
                if (Character.isLetterOrDigit(ch)) spoken++;
            }
            double weight = 2.0 + Math.max(1, spoken);
            char last = w.charAt(w.length() - 1);
            if (last == '.' || last == '!' || last == '?'
                    || last == '\u061f' || last == '\u2026') {
                weight += 2.0;
            } else if (last == ',' || last == '\u060c'
                    || last == ';' || last == '\u061b') {
                weight += 1.0;
            }
            weights[k] = weight;
            total += weight;
        }
        double cursor = 0;
        for (int k = 0; k < spans.size(); k++) {
            long wStart = line.startMs
                    + Math.round(span * cursor / total);
            cursor += weights[k];
            long wEnd = k == spans.size() - 1 ? line.endMs
                    : line.startMs + Math.round(span * cursor / total);
            if (wEnd <= wStart) wEnd = wStart + 1;
            out.add(new Word(
                    text.substring(spans.get(k)[0], spans.get(k)[1]),
                    wStart, wEnd, spans.get(k)[0], spans.get(k)[1]));
        }
        return out;
    }

    /** Index of the word being sung at {@code positionMs}. */
    public static int activeWordIndex(Line line, long positionMs) {
        List<Word> ws = words(line);
        int found = -1;
        for (int i = 0; i < ws.size(); i++) {
            if (ws.get(i).startMs <= positionMs) found = i;
            else break;
        }
        return found;
    }

    /** Splits saved (possibly long) lines for display/editing. */
    public static List<Line> displayLines(List<Line> lines,
                                          long durationMs) {
        return fromSegments(lines, durationMs);
    }

    /**
     * Silent-looking stretches between lines (and the edges)
     * longer than {@code minGapMs}: candidates for a second
     * recognition pass, since sung phrases can hide there.
     * Returns [startMs, endMs] pairs in order.
     */
    public static List<long[]> gaps(List<Line> lines,
                                    long durationMs, long minGapMs) {
        List<long[]> out = new ArrayList<long[]>();
        if (durationMs <= 0) return out;
        List<Line> sorted = new ArrayList<Line>();
        if (lines != null) sorted.addAll(lines);
        Collections.sort(sorted, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        long cursor = 0;
        for (Line line : sorted) {
            if (line.startMs - cursor >= minGapMs) {
                out.add(new long[]{cursor, line.startMs});
            }
            cursor = Math.max(cursor, line.endMs);
        }
        if (durationMs - cursor >= minGapMs) {
            out.add(new long[]{cursor, durationMs});
        }
        return out;
    }

    /**
     * Timeline-coverage candidates for re-recognition (v1.7):
     * gaps between lines over 2 seconds, plus sparse long lines
     * (over 8 seconds with under one word per 1.5 seconds) whose
     * span likely hides whole sung lines the recognizer skipped
     * inside one coarse segment. Adjacent/overlapping candidates
     * merge; the caller energy-checks each before spending time.
     */
    public static List<long[]> coverageCandidates(List<Line> lines,
                                                  long durationMs) {
        List<long[]> out = gaps(lines, durationMs, 2000);
        if (lines != null) {
            for (Line line : lines) {
                long span = line.endMs - line.startMs;
                int wordCount = words(line).size();
                if (span > 8000 && wordCount * 1500L < span) {
                    out.add(new long[]{line.startMs, line.endMs});
                }
            }
        }
        Collections.sort(out, new Comparator<long[]>() {
            @Override public int compare(long[] a, long[] b) {
                return Long.compare(a[0], b[0]);
            }
        });
        List<long[]> merged = new ArrayList<long[]>();
        for (long[] c : out) {
            if (!merged.isEmpty()
                    && c[0] <= merged.get(merged.size() - 1)[1] + 500) {
                long[] last = merged.get(merged.size() - 1);
                last[1] = Math.max(last[1], c[1]);
            } else {
                merged.add(new long[]{c[0], c[1]});
            }
        }
        return merged;
    }

    /** Total milliseconds covered by lines (union). */
    public static long coveredMs(List<Line> lines) {
        if (lines == null || lines.isEmpty()) return 0;
        List<Line> sorted = new ArrayList<Line>(lines);
        Collections.sort(sorted, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        long total = 0, cursor = -1, end = -1;
        for (Line line : sorted) {
            if (cursor < 0) { cursor = line.startMs; end = line.endMs; }
            else if (line.startMs <= end) {
                end = Math.max(end, line.endMs);
            } else {
                total += Math.max(0, end - cursor);
                cursor = line.startMs; end = line.endMs;
            }
        }
        if (cursor >= 0) total += Math.max(0, end - cursor);
        return total;
    }

    /**
     * Builds display lines from recognizer segments (timestamp pairs
     * with text). Empty segments drop out; very long segments split
     * into shorter lines with proportional times so the highlight
     * keeps moving like music apps.
     */
    public static List<Line> fromSegments(List<Line> segments,
                                          long durationMs) {
        List<Line> out = new ArrayList<Line>();
        if (segments == null) return out;
        List<Line> sorted = new ArrayList<Line>(segments);
        Collections.sort(sorted, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        for (Line seg : sorted) {
            String text = seg.text == null ? "" : seg.text.trim();
            if (text.isEmpty()) continue;
            long start = seg.startMs;
            long end = seg.endMs > start ? seg.endMs : start + 1000;
            if (durationMs > 0) end = Math.min(end, durationMs);
            if (end <= start) end = start + 500;
            List<String> parts = splitText(text);
            long span = end - start;
            int totalChars = 0;
            for (String p : parts) totalChars += Math.max(1, p.length());
            long cursor = start;
            for (int i = 0; i < parts.size(); i++) {
                long partEnd = i == parts.size() - 1 ? end
                        : cursor + span * Math.max(1, parts.get(i).length())
                                / totalChars;
                if (partEnd <= cursor) partEnd = cursor + 200;
                out.add(new Line(cursor, partEnd, parts.get(i)));
                cursor = partEnd;
            }
        }
        // Keep lines ordered and non-overlapping for the highlight.
        for (int i = 1; i < out.size(); i++) {
            Line prev = out.get(i - 1);
            Line cur = out.get(i);
            if (cur.startMs < prev.startMs) cur.startMs = prev.startMs;
            if (prev.endMs > cur.startMs && cur.startMs > prev.startMs) {
                prev.endMs = cur.startMs;
            }
            if (cur.endMs < cur.startMs) cur.endMs = cur.startMs + 200;
        }
        return out;
    }

    /** Splits long text at sentence/word boundaries. */
    static List<String> splitText(String text) {
        String trimmed = text.trim();
        if (trimmed.length() > MAX_LINE_CHARS) {
            // Long segment: one display line per sentence first, so
            // the highlight keeps moving with the singing.
            List<String> sentences = new ArrayList<String>();
            int start = 0;
            for (int i = 0; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if ((c == '.' || c == '!' || c == '?' || c == '؟')
                        && i + 1 < trimmed.length()
                        && trimmed.charAt(i + 1) == ' ') {
                    sentences.add(trimmed.substring(start, i + 1).trim());
                    start = i + 2;
                }
            }
            if (start > 0 && start < trimmed.length()) {
                sentences.add(trimmed.substring(start).trim());
            }
            if (sentences.size() > 1) {
                List<String> out = new ArrayList<String>();
                for (String sentence : sentences) {
                    out.addAll(splitLong(sentence));
                }
                return out;
            }
        }
        return splitLong(trimmed);
    }

    private static List<String> splitLong(String text) {
        // At most MAX_LINE_WORDS words (and about MAX_LINE_CHARS
        // chars) per display line, breaking earlier at sentence
        // punctuation so phrases stay natural.
        List<String> parts = new ArrayList<String>();
        String[] words = text.trim().split("\\s+");
        StringBuilder cur = new StringBuilder();
        int curWords = 0;
        for (String word : words) {
            if (word.isEmpty()) continue;
            boolean full = curWords >= MAX_LINE_WORDS
                    || (cur.length() > 0 && cur.length() + 1
                            + word.length() > MAX_LINE_CHARS);
            if (full && cur.length() > 0) {
                parts.add(cur.toString());
                cur.setLength(0);
                curWords = 0;
            }
            if (cur.length() > 0) cur.append(' ');
            cur.append(word);
            curWords++;
            char last = word.charAt(word.length() - 1);
            if ((last == '.' || last == '!' || last == '?'
                    || last == '\u061f') && curWords >= 3) {
                parts.add(cur.toString());
                cur.setLength(0);
                curWords = 0;
            }
        }
        if (cur.length() > 0) parts.add(cur.toString());
        if (parts.isEmpty()) parts.add(text.trim());
        return parts;
    }

    // ------------------------------------------------- sync calibration

    /** Plausible sung pace used to spot collapsed segments. */
    static final long MS_PER_WORD = 340;
    /** A line denser than this many ms per word is implausible. */
    static final long DENSE_MS_PER_WORD = 220;

    public static int wordCount(String text) {
        if (text == null || text.trim().isEmpty()) return 0;
        return text.trim().split("\\s+").length;
    }

    /**
     * First sustained-energy onset inside [fromMs, toMs] of an RMS
     * profile (one value per {@code frameMs}), or -1 when the whole
     * stretch is already loud or all quiet. The threshold is
     * relative to the local peak, so a quiet vocal intro over
     * isolated vocals snaps forward while a loud music intro in
     * the full mix (already above threshold at the start) does
     * not move.
     */
    public static long onsetMs(float[] energy, long frameMs,
                               long fromMs, long toMs) {
        if (energy == null || energy.length == 0 || frameMs <= 0) {
            return -1;
        }
        int from = (int) Math.max(0, fromMs / frameMs);
        int to = (int) Math.min(energy.length - 1,
                Math.max(from, toMs / frameMs));
        float peak = 0;
        for (int i = from; i <= to; i++) {
            peak = Math.max(peak, energy[i]);
        }
        if (peak <= 0.01f) return -1;
        float threshold = Math.max(0.015f, peak * 0.30f);
        for (int i = from; i <= to; i++) {
            if (energy[i] < threshold) continue;
            int sustained = 0;
            for (int j = i; j <= Math.min(to, i + 2); j++) {
                if (energy[j] >= threshold * 0.8f) sustained++;
            }
            if (sustained >= 2) return i * frameMs;
        }
        return -1;
    }

    /**
     * Repairs early-sync collapse (v1.7.1). Host diagnosis on the
     * user's video: the first window produced one segment with a
     * collapsed start timestamp and no closing timestamp, so the
     * old +2 s fallback crammed 82 words into 0-2 s and a dozen
     * short lines raced ahead of the singer before later windows
     * balanced out. Calibration therefore:
     * 1. redistributes consecutive implausibly dense lines over a
     *    plausible sung span (words x MS_PER_WORD), dropping
     *    later duplicate lines the gap pass planted inside that
     *    span;
     * 2. snaps a line start forward to the first sustained
     *    energy onset when its opening stretch is quiet (vocal
     *    intro), shifting the whole line;
     * 3. keeps lines ordered and non-overlapping so the later,
     *    already-balanced sync is not disturbed.
     * {@code energy} may be null (density repair only).
     */
    public static List<Line> calibrate(List<Line> lines,
                                       float[] energy, long frameMs,
                                       long durationMs) {
        List<Line> out = new ArrayList<Line>();
        if (lines == null) return out;
        for (Line l : lines) {
            if (l.text != null && !l.text.trim().isEmpty()) {
                out.add(new Line(l.startMs, l.endMs, l.text));
            }
        }
        Collections.sort(out, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        if (durationMs <= 0 && !out.isEmpty()) {
            durationMs = out.get(out.size() - 1).endMs;
        }
        // 1) Dense-group redistribution.
        int i = 0;
        while (i < out.size()) {
            if (!isDense(out.get(i))) { i++; continue; }
            int j = i;
            int words = 0;
            while (j < out.size() && isDense(out.get(j))
                    && (j == i || out.get(j).startMs
                            <= out.get(j - 1).endMs + 1000)) {
                words += wordCount(out.get(j).text);
                j++;
            }
            long groupStart = out.get(i).startMs;
            long groupEnd = Math.min(durationMs,
                    groupStart + words * MS_PER_WORD);
            if (groupEnd > out.get(j - 1).endMs + 500) {
                // Drop later duplicates inside the expanded span
                // (gap-recovery copies of the same phrases).
                for (int k = out.size() - 1; k >= j; k--) {
                    Line cand = out.get(k);
                    if (cand.startMs >= groupEnd) continue;
                    for (int g = i; g < j; g++) {
                        if (samePhrase(out.get(g).text, cand.text)) {
                            out.remove(k);
                            break;
                        }
                    }
                }
                long cursor = groupStart;
                int remainingWords = words;
                for (int g = i; g < j; g++) {
                    Line line = out.get(g);
                    int w = wordCount(line.text);
                    long end = g == j - 1 ? groupEnd
                            : cursor + (groupEnd - cursor) * w
                                    / Math.max(1, remainingWords);
                    line.startMs = cursor;
                    line.endMs = Math.max(cursor + 400, end);
                    cursor = line.endMs;
                    remainingWords -= w;
                }
            }
            i = j;
        }
        // 2) Onset snap for quiet openings.
        if (energy != null && energy.length > 0) {
            for (int k = 0; k < out.size(); k++) {
                Line line = out.get(k);
                long onset = onsetMs(energy, frameMs, line.startMs,
                        Math.min(line.endMs, line.startMs + 6000));
                if (onset > line.startMs + 700
                        && onset < line.endMs - 300) {
                    long delta = onset - 100 - line.startMs;
                    long nextStart = k + 1 < out.size()
                            ? out.get(k + 1).startMs : durationMs;
                    line.startMs += delta;
                    line.endMs = Math.min(
                            Math.max(line.endMs + delta,
                                    line.startMs + 400),
                            Math.max(line.startMs + 400,
                                    Math.min(durationMs,
                                            nextStart > line.startMs
                                                    ? nextStart
                                                    : durationMs)));
                }
            }
        }
        // 3) Ordered, non-overlapping, inside the file.
        for (int k = 0; k < out.size(); k++) {
            Line line = out.get(k);
            if (k > 0 && line.startMs < out.get(k - 1).startMs + 200) {
                line.startMs = out.get(k - 1).startMs + 200;
            }
            if (line.endMs < line.startMs + 400) {
                line.endMs = line.startMs + 400;
            }
            if (durationMs > 0) {
                line.startMs = Math.min(line.startMs,
                        Math.max(0, durationMs - 400));
                line.endMs = Math.min(line.endMs, durationMs);
                if (line.endMs < line.startMs + 200) {
                    line.endMs = Math.min(durationMs,
                            line.startMs + 200);
                }
            }
            if (k > 0 && out.get(k - 1).endMs > line.startMs) {
                out.get(k - 1).endMs = Math.max(
                        out.get(k - 1).startMs + 200, line.startMs);
            }
        }
        return out;
    }

    private static boolean isDense(Line line) {
        int words = wordCount(line.text);
        return words >= 3
                && line.endMs - line.startMs
                        < words * DENSE_MS_PER_WORD;
    }

    private static boolean samePhrase(String a, String b) {
        String na = LyricsRecovery.normalize(a);
        String nb = LyricsRecovery.normalize(b);
        if (na.isEmpty() || nb.isEmpty()) return false;
        return na.contains(nb) || nb.contains(na);
    }

    /** Manual sync offset clamped to a sane range, 0.5 s steps. */
    public static long clampOffsetMs(long offsetMs) {
        long stepped = Math.round(offsetMs / 500.0) * 500L;
        return Math.max(-10000, Math.min(10000, stepped));
    }

    /** Lines shifted by the manual offset (export/display). */
    public static List<Line> shifted(List<Line> lines,
                                     long offsetMs) {
        List<Line> out = new ArrayList<Line>();
        if (lines == null) return out;
        for (Line l : lines) {
            out.add(new Line(Math.max(0, l.startMs + offsetMs),
                    Math.max(0, l.endMs + offsetMs), l.text));
        }
        return out;
    }

    /** Index of the line active at {@code positionMs}, or -1. */
    public static int activeIndex(List<Line> lines, long positionMs) {
        if (lines == null || lines.isEmpty()) return -1;
        int lo = 0;
        int hi = lines.size() - 1;
        int found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) / 2;
            if (lines.get(mid).startMs <= positionMs) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    /** Applies a user edit to one line's text and times. */
    public static void editLine(List<Line> lines, int index,
                                String text, long startMs, long endMs) {
        if (lines == null || index < 0 || index >= lines.size()) return;
        Line line = lines.get(index);
        if (text != null) line.text = text.trim();
        line.startMs = Math.max(0, startMs);
        line.endMs = Math.max(line.startMs + 100, endMs);
        Collections.sort(lines, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
    }

    // ------------------------------------------------------------ export

    public static String toTxt(List<Line> lines) {
        StringBuilder sb = new StringBuilder();
        for (Line line : lines) {
            sb.append(line.text).append('\n');
        }
        return sb.toString();
    }

    public static String toSrt(List<Line> lines) {
        return toSrt(lines, 0);
    }

    public static String toSrt(List<Line> lines, long offsetMs) {
        StringBuilder sb = new StringBuilder();
        int n = 1;
        for (Line line : shifted(lines, offsetMs)) {
            if (line.text.isEmpty()) continue;
            sb.append(n++).append('\n');
            sb.append(srtTime(line.startMs)).append(" --> ")
                    .append(srtTime(Math.max(line.endMs,
                            line.startMs + 400))).append('\n');
            sb.append(line.text).append("\n\n");
        }
        return sb.toString();
    }

    public static String toLrc(List<Line> lines, String title) {
        return toLrc(lines, title, 0);
    }

    public static String toLrc(List<Line> lines, String title,
                               long offsetMs) {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.trim().isEmpty()) {
            sb.append("[ti:").append(title.trim()).append("]\n");
        }
        for (Line line : shifted(lines, offsetMs)) {
            if (line.text.isEmpty()) continue;
            // Whole-line timing only (v1.7.1): the user dropped
            // word-by-word coloring, so no word tags either.
            sb.append('[').append(lrcTime(line.startMs)).append(']')
                    .append(line.text).append('\n');
        }
        return sb.toString();
    }

    static String srtTime(long ms) {
        long total = Math.max(0, ms);
        long h = total / 3600000;
        long m = (total % 3600000) / 60000;
        long s = (total % 60000) / 1000;
        long milli = total % 1000;
        return pad2(h) + ":" + pad2(m) + ":" + pad2(s) + ","
                + (milli < 100 ? "0" : "") + (milli < 10 ? "0" : "")
                + milli;
    }

    static String lrcTime(long ms) {
        long total = Math.max(0, ms);
        long m = total / 60000;
        long s = (total % 60000) / 1000;
        long centi = (total % 1000) / 10;
        return pad2(m) + ":" + pad2(s) + "." + pad2(centi);
    }

    private static String pad2(long v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    // ------------------------------------------------------------ storage

    /** One line per row: startMs TAB endMs TAB escaped text. */
    public static String serialize(List<Line> lines) {
        StringBuilder sb = new StringBuilder();
        for (Line line : lines) {
            sb.append(line.startMs).append('\t')
                    .append(line.endMs).append('\t')
                    .append(escape(line.text)).append('\n');
        }
        return sb.toString();
    }

    public static List<Line> deserialize(String text) {
        List<Line> out = new ArrayList<Line>();
        if (text == null) return out;
        for (String row : text.split("\n")) {
            if (row.trim().isEmpty()) continue;
            String[] p = row.split("\t", 3);
            if (p.length < 3) continue;
            try {
                out.add(new Line(Long.parseLong(p[0].trim()),
                        Long.parseLong(p[1].trim()), unescape(p[2])));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 't') sb.append('\t');
                else if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else sb.append(n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
