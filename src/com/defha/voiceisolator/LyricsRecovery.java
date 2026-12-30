package com.defha.voiceisolator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure recovery logic for lyrics extraction (v1.6.1): window
 * planning, failure classification, the one automatic lighter
 * retry, partial-line merging, and the small diagnostic text the
 * user can copy and send. No Android, unit-testable on the JVM.
 *
 * Why: on a real phone the accurate model can run long and heavy;
 * a mid-way failure (most plausibly memory) must never throw away
 * finished windows or vanish without a readable reason.
 */
public final class LyricsRecovery {
    private LyricsRecovery() {}

    public enum Cause {
        MEMORY, MODEL, FILE, CANCELLED, UNKNOWN,
        /** The runtime cannot execute an operator in the model. */
        UNSUPPORTED
    }

    /**
     * Session settings tried in order when creation or the first
     * run fails: XNNPACK, then lighter CPU, then pure CPU with
     * graph optimization off. A failure never retries the exact
     * settings that just failed.
     */
    public enum SessionProfile { XNNPACK, LIGHT, CPU_PURE }

    public static SessionProfile nextProfile(SessionProfile profile) {
        if (profile == null) return SessionProfile.XNNPACK;
        switch (profile) {
            case XNNPACK: return SessionProfile.LIGHT;
            case LIGHT: return SessionProfile.CPU_PURE;
            default: return null;
        }
    }

    /** Whether another, lighter profile is worth trying. */
    public static boolean shouldRetryProfile(Cause cause,
                                             SessionProfile profile) {
        return profile != null && nextProfile(profile) != null
                && (cause == Cause.MEMORY || cause == Cause.UNKNOWN
                        || cause == Cause.MODEL
                        || cause == Cause.UNSUPPORTED);
    }

    /** Windows needed for {@code totalFrames} at 44.1 kHz. */
    public static int windowCount(long totalFrames, int windowSeconds) {
        long windowFrames = (long) Dsp.SAMPLE_RATE
                * Math.max(1, windowSeconds);
        if (totalFrames <= 0) return 1;
        return (int) Math.max(1,
                (totalFrames + windowFrames - 1) / windowFrames);
    }

    /** Resume point clamped into [0, totalWindows]. */
    public static int resumeWindow(int nextWindow, int totalWindows) {
        if (totalWindows <= 0) return 0;
        return Math.max(0, Math.min(nextWindow, totalWindows));
    }

    public static int percent(int window, int totalWindows) {
        if (totalWindows <= 0) return 0;
        return Math.round(100f * resumeWindow(window, totalWindows)
                / totalWindows);
    }

    /** Classifies a failure by walking the cause chain. */
    public static Cause classify(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof OutOfMemoryError) return Cause.MEMORY;
            String name = t.getClass().getName().toLowerCase(Locale.US);
            String msg = t.getMessage() == null ? ""
                    : t.getMessage().toLowerCase(Locale.US);
            if ("cancelled".equals(msg.trim())) return Cause.CANCELLED;
            if (name.contains("outofmemory")
                    || msg.contains("out of memory")
                    || msg.contains("bad_alloc")
                    || msg.contains("failed to allocate")
                    || msg.contains("cannot allocate")
                    || msg.contains("allocation failed")
                    || msg.contains("not enough memory")) {
                return Cause.MEMORY;
            }
            // v1.6.2: the real phone failure was ConvInteger in
            // the int8 encoder, which ONNX Runtime on Android
            // cannot execute. Its message ("Could not find an
            // implementation for ConvInteger...") matched no
            // keyword and was hidden under "unknown".
            if (msg.contains("conv" + "integer")
                    || msg.contains("could not find an implementation")
                    || msg.contains("not implemented")
                    || msg.contains("not_implemented")
                    || msg.contains("is not a registered")
                    || msg.contains("no implementation")
                    || msg.contains("unsupported op")
                    || msg.contains("unsupported operator")) {
                return Cause.UNSUPPORTED;
            }
            if (msg.contains("نموذج") || msg.contains("model")
                    || msg.contains("onnx") || msg.contains("checksum")
                    || msg.contains("بصمة") || msg.contains("vocab")
                    || name.contains("onnxruntime")
                    || name.contains("ortexception")) {
                return Cause.MODEL;
            }
            if (msg.contains("decode") || msg.contains("codec")
                    || msg.contains("extractor") || msg.contains("قراءة الملف")
                    || msg.contains("صيغة")) {
                return Cause.FILE;
            }
        }
        return Cause.UNKNOWN;
    }

    /** One automatic retry with lighter settings for heavy failures. */
    public static boolean shouldRetryLight(Cause cause,
                                           boolean alreadyRetried) {
        return !alreadyRetried
                && (cause == Cause.MEMORY || cause == Cause.UNKNOWN
                        || cause == Cause.MODEL
                        || cause == Cause.UNSUPPORTED);
    }

    /** Human, formal-Arabic reason (translated through Strings). */
    public static String causeText(Cause cause, boolean accurateModel) {
        switch (cause) {
            case MEMORY:
                return Strings.t("نفدت ذاكرة الهاتف أثناء المعالجة.")
                        + (accurateModel
                                ? " " + Strings.t("استخدم النموذج الصغير السريع من قسم الكلمات، أو أغلق التطبيقات الأخرى وحاول من جديد.")
                                : " " + Strings.t("أغلق التطبيقات الأخرى وحاول من جديد."));
            case MODEL:
                return Strings.t("حدثت مشكلة في تشغيل نموذج الكلمات. تحقق من النموذج في قسم الكلمات، وأعد تنزيله يدويًا إن لزم.");
            case UNSUPPORTED:
                return Strings.t("ملف نموذج الكلمات الموجود على الجهاز غير متوافق مع هذا الهاتف. نزّل الملف المتوافق يدويًا من الزر أدناه، ثم أعد المحاولة من حيث توقف.");
            case FILE:
                return Strings.t("تعذّرت قراءة هذا الملف. استخدم ملفًا آخر أو صيغة أخرى.");
            case CANCELLED:
                return Strings.t("أُلغي الاستخراج. الجزء المكتمل محفوظ ويمكنك الاستئناف.");
            default:
                return Strings.t("حدث خطأ غير معروف أثناء الاستخراج. الجزء المكتمل محفوظ، ويمكنك إعادة المحاولة من حيث توقف.");
        }
    }

    /**
     * Merges newly finished window lines into the saved partial
     * lines, dropping exact duplicates (same start and text) so a
     * retried window can never double its lines.
     */
    public static List<Lyrics.Line> mergeLines(List<Lyrics.Line> existing,
                                               List<Lyrics.Line> added) {
        List<Lyrics.Line> out = new ArrayList<Lyrics.Line>();
        if (existing != null) out.addAll(existing);
        if (added != null) {
            for (Lyrics.Line line : added) {
                boolean duplicate = false;
                for (Lyrics.Line kept : out) {
                    if (kept.startMs == line.startMs
                            && kept.text.equals(line.text)) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) out.add(line);
            }
        }
        java.util.Collections.sort(out,
                new java.util.Comparator<Lyrics.Line>() {
            @Override public int compare(Lyrics.Line a, Lyrics.Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return out;
    }

    /**
     * Tokens banned by no-repeat-4-gram decoding: any token that
     * would complete a 4-gram already generated. Host diagnosis
     * on the user's video showed chorus repetition loops eating
     * the whole token budget in two windows; this ban ended
     * every window cleanly, raised timeline coverage, and was
     * faster because fewer tokens are generated.
     */
    public static java.util.Set<Integer> noRepeatBanned(
            java.util.List<Integer> generated) {
        java.util.Set<Integer> banned =
                new java.util.HashSet<Integer>();
        if (generated == null || generated.size() < 3) return banned;
        int n = generated.size();
        int a = generated.get(n - 3);
        int b = generated.get(n - 2);
        int c = generated.get(n - 1);
        for (int i = 0; i + 3 < n; i++) {
            if (generated.get(i) == a && generated.get(i + 1) == b
                    && generated.get(i + 2) == c) {
                banned.add(generated.get(i + 3));
            }
        }
        return banned;
    }

    /**
     * Merges lines found by the gap-recovery pass: a candidate is
     * dropped when it mostly overlaps an existing line and its
     * normalized text is contained in (or contains) that line, so
     * overlapped re-recognition cannot duplicate sung phrases,
     * while genuinely missed phrases in the gap are kept.
     */
    public static List<Lyrics.Line> mergeGapLines(
            List<Lyrics.Line> existing, List<Lyrics.Line> found) {
        List<Lyrics.Line> out = new ArrayList<Lyrics.Line>();
        if (existing != null) out.addAll(existing);
        if (found != null) {
            for (Lyrics.Line cand : found) {
                if (cand.text == null || cand.text.trim().isEmpty()) {
                    continue;
                }
                boolean duplicate = false;
                for (Lyrics.Line kept : out) {
                    long overlap = Math.min(kept.endMs, cand.endMs)
                            - Math.max(kept.startMs, cand.startMs);
                    long span = Math.max(1,
                            Math.min(kept.endMs - kept.startMs,
                                    cand.endMs - cand.startMs));
                    if (overlap * 2 < span) continue;
                    String a = normalize(kept.text);
                    String b = normalize(cand.text);
                    if (!a.isEmpty() && !b.isEmpty()
                            && (a.contains(b) || b.contains(a)
                                    || wordOverlap(a, b) >= 0.7)) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) out.add(cand);
            }
        }
        java.util.Collections.sort(out,
                new java.util.Comparator<Lyrics.Line>() {
            @Override public int compare(Lyrics.Line a, Lyrics.Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return out;
    }

    static String normalize(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if (Character.isLetterOrDigit(c)) sb.append(c);
            else if (sb.length() > 0
                    && sb.charAt(sb.length() - 1) != ' ') {
                sb.append(' ');
            }
        }
        return sb.toString().trim();
    }

    private static double wordOverlap(String a, String b) {
        java.util.Set<String> wa = new java.util.HashSet<String>(
                java.util.Arrays.asList(a.split(" ")));
        String[] wb = b.split(" ");
        if (wb.length == 0) return 0;
        int hit = 0;
        for (String w : wb) if (wa.contains(w)) hit++;
        return (double) hit / wb.length;
    }

    /**
     * Recognition window for one gap: the gap padded with a few
     * seconds of context on each side, capped at 30 seconds and
     * clamped to the file, returned as [startMs, endMs].
     */
    public static long[] gapWindow(long gapStartMs, long gapEndMs,
                                   long durationMs) {
        long start = Math.max(0, gapStartMs - 3000);
        long end = Math.min(durationMs, gapEndMs + 3000);
        if (end - start > 30000) {
            long mid = (gapStartMs + gapEndMs) / 2;
            start = Math.max(0, Math.min(mid - 15000,
                    Math.max(0, durationMs - 30000)));
            end = Math.min(durationMs, start + 30000);
        }
        if (end <= start) end = Math.min(durationMs, start + 1000);
        return new long[]{start, end};
    }

    /**
     * Small diagnostic text for the copy button. Contains no file
     * name and no personal data unless the caller passes a name the
     * user chose to include.
     */
    public static String diagnostic(String appVersion, String variantId,
                                    String stage, int window,
                                    int totalWindows, Cause cause,
                                    Throwable error, String fileName) {
        StringBuilder sb = new StringBuilder();
        sb.append("VoiceIsolator ").append(appVersion)
                .append(" lyrics\n");
        sb.append("model=").append(variantId == null ? "?" : variantId)
                .append(" stage=").append(stage == null ? "?" : stage)
                .append(" window=").append(window + 1)
                .append('/').append(Math.max(1, totalWindows))
                .append(" percent=").append(percent(window, totalWindows))
                .append(" cause=").append(cause.name()).append('\n');
        if (error != null) {
            sb.append("error=").append(error.getClass().getSimpleName());
            String msg = error.getMessage();
            if (msg != null && !msg.isEmpty()) {
                if (msg.length() > 300) msg = msg.substring(0, 300);
                sb.append(": ").append(msg.replace('\n', ' '));
            }
            sb.append('\n');
        }
        if (fileName != null && !fileName.isEmpty()) {
            sb.append("file=").append(fileName).append('\n');
        }
        return sb.toString();
    }

    /**
     * Short technical reason shown on the error card itself, so a
     * screenshot alone is enough to diagnose: exception type plus
     * a trimmed message, one line, no file name or personal data.
     */
    public static String techSummary(Throwable error) {
        if (error == null) return "";
        Throwable deepest = error;
        while (deepest.getCause() != null
                && deepest.getCause() != deepest) {
            deepest = deepest.getCause();
        }
        StringBuilder sb = new StringBuilder(
                deepest.getClass().getSimpleName());
        String msg = deepest.getMessage();
        if (msg != null && !msg.trim().isEmpty()) {
            msg = msg.replace('\n', ' ').replace('\r', ' ').trim();
            if (msg.length() > 160) msg = msg.substring(0, 160) + "…";
            sb.append(": ").append(msg);
        }
        return sb.toString();
    }

    /** Technical reason recovered from a saved diagnostic text. */
    public static String techFromDiagnostic(String diagnostic) {
        if (diagnostic == null) return "";
        for (String line : diagnostic.split("\n")) {
            if (line.startsWith("error=")) {
                String tech = line.substring("error=".length()).trim();
                return tech.length() > 180
                        ? tech.substring(0, 180) + "…" : tech;
            }
        }
        return "";
    }

    // ------------------------------------------------- window runner

    /** Runs one window; returns its lines or throws. */
    public interface WindowRunner {
        List<Lyrics.Line> run(int window, SessionProfile profile)
                throws Exception;
    }

    public interface WindowListener {
        /** Called after each finished window with all lines so far. */
        void onWindowSaved(int nextWindow, List<Lyrics.Line> allLines);
    }

    public static final class Outcome {
        public boolean complete;
        public int nextWindow;
        public Cause cause = Cause.UNKNOWN;
        public Throwable error;
        public boolean retriedLight;
        public SessionProfile profile = SessionProfile.XNNPACK;
        public List<Lyrics.Line> lines = new ArrayList<Lyrics.Line>();
    }

    /**
     * Runs windows from {@code startWindow}, saving after each one.
     * A failing window walks the session-profile chain (XNNPACK,
     * lighter CPU, pure CPU) when the cause allows, never
     * repeating the settings that just failed; a final failure
     * keeps every finished line and reports the exact window to
     * resume from. This is the same contract the real engine path
     * follows, so JVM tests can simulate a failure without a phone.
     */
    public static Outcome runWindows(int startWindow, int totalWindows,
                                     List<Lyrics.Line> existing,
                                     WindowRunner runner,
                                     WindowListener listener) {
        Outcome out = new Outcome();
        out.lines = mergeLines(existing, null);
        int w = resumeWindow(startWindow, totalWindows);
        out.nextWindow = w;
        while (w < totalWindows) {
            try {
                List<Lyrics.Line> lines = runner.run(w, out.profile);
                out.lines = mergeLines(out.lines, lines);
                w++;
                out.nextWindow = w;
                if (listener != null) {
                    listener.onWindowSaved(w, out.lines);
                }
            } catch (Throwable e) {
                Cause cause = classify(e);
                if (cause != Cause.CANCELLED
                        && shouldRetryProfile(cause, out.profile)) {
                    out.profile = nextProfile(out.profile);
                    out.retriedLight = true;
                    continue;
                }
                out.complete = false;
                out.nextWindow = w;
                out.cause = cause;
                out.error = e;
                return out;
            }
        }
        out.complete = true;
        out.nextWindow = totalWindows;
        return out;
    }
}
