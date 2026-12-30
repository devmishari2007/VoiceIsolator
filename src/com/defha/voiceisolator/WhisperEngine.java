package com.defha.voiceisolator;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Offline lyrics recognition on the ONNX Runtime already inside
 * the app (no extra native library): log-mel front end, encoder,
 * then greedy decoding with a KV cache and timestamp tokens, in
 * 30-second windows. Arabic, English, or automatic language
 * detection from the first window. Nothing leaves the phone.
 *
 * Verified on the build host with the same model files and the
 * same decoding rules: a known English clip transcribed exactly
 * with both model sizes; a generated Arabic sentence with one
 * word error (accurate) and a few (small). Singing is harder
 * than speech, so lines and times are approximate and editable.
 */
public final class WhisperEngine {
    public interface Progress {
        void onProgress(float fraction, String detail);
        boolean isCancelled();
        /** A window finished; caller persists its lines at once. */
        void onWindowDone(int window, int totalWindows,
                          java.util.List<Lyrics.Line> segments);
    }

    /** Failure pinned to one window and stage, for resume/report. */
    public static final class Failure extends IOException {
        public final int window;
        public final int totalWindows;
        public final String stage;
        public final LyricsRecovery.Cause cause;

        Failure(int window, int totalWindows, String stage,
                Throwable error) {
            super(error == null ? stage : String.valueOf(
                    error.getMessage()), error);
            this.window = window;
            this.totalWindows = totalWindows;
            this.stage = stage;
            this.cause = LyricsRecovery.classify(error);
        }
    }

    /** Non-speech tokens suppressed during decoding (model config). */
    private static final int[] SUPPRESS = {
            1, 2, 7, 8, 9, 10, 14, 25, 26, 27, 28, 29, 31, 58, 59,
            60, 61, 62, 63, 90, 91, 92, 93, 359, 503, 522, 542, 873,
            893, 902, 918, 922, 931, 1350, 1853, 1982, 2460, 2627,
            3246, 3253, 3268, 3536, 3846, 3961, 4183, 4667, 6585,
            6647, 7273, 9061, 9383, 10428, 10929, 11938, 12033,
            12331, 12562, 13793, 14157, 14635, 15265, 15618, 16553,
            16604, 18362, 18956, 20075, 21675, 22520, 26130, 26161,
            26435, 28279, 29464, 31650, 32302, 32470, 36865, 42863,
            47425, 49870, 50254, 50258, 50358, 50359, 50360, 50361,
            50362};

    private final LyricsModelInfo.Variant variant;
    private final File encoderFile;
    private final File decoderFile;
    private final WhisperTokenizer tokenizer;
    private final LyricsRecovery.SessionProfile profile;
    private volatile boolean cancelled;
    private volatile String detectedLanguage = "";
    private volatile OrtSession.RunOptions runOptions;

    public WhisperEngine(LyricsModelInfo.Variant variant,
                         LyricsModelManager manager) throws IOException {
        this(variant, manager,
                LyricsRecovery.SessionProfile.XNNPACK);
    }

    /**
     * @param profile session settings in the fallback chain
     *                (XNNPACK, lighter CPU, pure CPU). Same
     *                30-second windows in every profile, so
     *                resume points stay aligned.
     */
    public WhisperEngine(LyricsModelInfo.Variant variant,
                         LyricsModelManager manager,
                         LyricsRecovery.SessionProfile profile)
            throws IOException {
        this.variant = variant;
        this.profile = profile == null
                ? LyricsRecovery.SessionProfile.XNNPACK : profile;
        this.encoderFile = manager.fileFor(variant, variant.encoder);
        this.decoderFile = manager.fileFor(variant, variant.decoder);
        this.tokenizer = WhisperTokenizer.fromVocabFile(
                manager.fileFor(variant, variant.vocab));
    }

    /** Language actually used: "ar", "en", or another code. */
    public String detectedLanguage() { return detectedLanguage; }

    public void cancel() {
        cancelled = true;
        OrtSession.RunOptions ro = runOptions;
        if (ro != null) {
            try { ro.setTerminate(true); } catch (OrtException ignored) {}
        }
    }

    /**
     * Transcribes raw float32 stereo 44.1 kHz audio (the decoder's
     * output format) into timed segments.
     *
     * @param languageChoice "ar", "en", or "auto"
     */
    public List<Lyrics.Line> transcribe(File rawFile, long totalFrames,
                                        String languageChoice,
                                        Progress progress)
            throws IOException {
        return transcribe(rawFile, totalFrames, languageChoice, 0,
                progress);
    }

    /**
     * Transcribes from {@code startWindow} (resume point). Each
     * finished window is reported through
     * {@link Progress#onWindowDone} before the next starts, so a
     * failure never loses completed work. Detail progress is
     * reported at every stage, not only after a window, so a long
     * window never looks stuck.
     */
    public List<Lyrics.Line> transcribe(File rawFile, long totalFrames,
                                        String languageChoice,
                                        int startWindow,
                                        Progress progress)
            throws IOException {
        cancelled = false;
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession encoder = null;
        OrtSession decoder = null;
        RandomAccessFile raw = new RandomAccessFile(rawFile, "r");
        long windowFrames = (long) Dsp.SAMPLE_RATE * 30;
        int windows = LyricsRecovery.windowCount(totalFrames, 30);
        int first = LyricsRecovery.resumeWindow(startWindow, windows);
        String stage = "model";
        int current = first;
        try {
            runOptions = new OrtSession.RunOptions();
            stage = "encoder-session";
            encoder = createSession(env, encoderFile);
            stage = "decoder-session";
            decoder = createSession(env, decoderFile);
            MelSpectrogram mel = new MelSpectrogram();
            int langToken = WhisperTokenizer.languageToken(languageChoice);
            if (langToken >= 0) {
                detectedLanguage = languageChoice;
            }
            List<Lyrics.Line> segments = new ArrayList<Lyrics.Line>();
            for (int w = first; w < windows; w++) {
                current = w;
                if (cancelled || progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                String detail = windowDetail(w, windows);
                stage = "read";
                progress.onProgress(w / (float) windows, detail);
                long startFrame = w * windowFrames;
                long frames = Math.min(windowFrames,
                        totalFrames - startFrame);
                float[] mono = readWindowMono16k(raw, startFrame, frames);
                stage = "mel";
                progress.onProgress((w + 0.05f) / windows, detail);
                float[] features = mel.compute(mono);
                mono = null;
                stage = "encoder";
                progress.onProgress((w + 0.1f) / windows, detail);
                OnnxTensor hidden = runEncoder(env, encoder, features);
                features = null;
                try {
                    if (langToken < 0) {
                        stage = "language";
                        progress.onProgress((w + 0.15f) / windows,
                                detail);
                        langToken = detectLanguage(env, decoder, hidden);
                        detectedLanguage = WhisperTokenizer
                                .languageCode(langToken);
                    }
                    stage = "decoder";
                    progress.onProgress((w + 0.2f) / windows, detail);
                    List<Integer> ids = decodeWindow(env, decoder,
                            hidden, langToken, progress, w, windows);
                    long offsetMs = startFrame * 1000L
                            / Dsp.SAMPLE_RATE;
                    List<Lyrics.Line> windowSegments =
                            segmentsFromIds(ids, offsetMs,
                                    frames * 1000L
                                            / Dsp.SAMPLE_RATE);
                    segments.addAll(windowSegments);
                    progress.onWindowDone(w, windows, windowSegments);
                } finally {
                    try { hidden.close(); } catch (Exception ignored) {}
                }
                progress.onProgress((w + 1f) / windows,
                        windowDetail(Math.min(w + 1, windows - 1),
                                windows));
            }
            return segments;
        } catch (IOException e) {
            if ("cancelled".equals(e.getMessage())
                    || cancelled || progress.isCancelled()) {
                throw new IOException("cancelled");
            }
            throw e;
        } catch (Throwable e) {
            // Includes OutOfMemoryError: pin it to the window so the
            // caller can keep partial lines, retry lighter, and
            // show a readable reason instead of vanishing.
            if (cancelled || progress.isCancelled()) {
                throw new IOException("cancelled");
            }
            throw new Failure(current, windows, stage, e);
        } finally {
            try { raw.close(); } catch (IOException ignored) {}
            if (encoder != null) {
                try { encoder.close(); } catch (Exception ignored) {}
            }
            if (decoder != null) {
                try { decoder.close(); } catch (Exception ignored) {}
            }
            runOptions = null;
        }
    }

    /**
     * Re-recognizes one range (gap recovery): a window of at
     * most 30 seconds starting at {@code startMs}, with segment
     * times offset back onto the full file. Used after the main
     * pass for long stretches between lines that still contain
     * singing the fixed windows skipped.
     */
    public List<Lyrics.Line> transcribeRange(File rawFile,
            long totalFrames, long startMs, long endMs,
            String languageChoice, Progress progress)
            throws IOException {
        cancelled = false;
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession encoder = null;
        OrtSession decoder = null;
        RandomAccessFile raw = new RandomAccessFile(rawFile, "r");
        try {
            runOptions = new OrtSession.RunOptions();
            encoder = createSession(env, encoderFile);
            decoder = createSession(env, decoderFile);
            long startFrame = Math.max(0,
                    startMs * Dsp.SAMPLE_RATE / 1000L);
            long frames = Math.min(
                    (long) Dsp.SAMPLE_RATE * 30,
                    Math.min(totalFrames - startFrame,
                            Math.max(1, (endMs - startMs)
                                    * Dsp.SAMPLE_RATE / 1000L)));
            if (frames <= 0) return new ArrayList<Lyrics.Line>();
            float[] mono = readWindowMono16k(raw, startFrame, frames);
            float[] features = new MelSpectrogram().compute(mono);
            OnnxTensor hidden = runEncoder(env, encoder, features);
            try {
                int langToken = WhisperTokenizer
                        .languageToken(languageChoice);
                if (langToken < 0) {
                    langToken = detectLanguage(env, decoder, hidden);
                    detectedLanguage = WhisperTokenizer
                            .languageCode(langToken);
                } else {
                    detectedLanguage = languageChoice;
                }
                List<Integer> ids = decodeWindow(env, decoder, hidden,
                        langToken, progress, 0, 1);
                return segmentsFromIds(ids,
                        startFrame * 1000L / Dsp.SAMPLE_RATE,
                        frames * 1000L / Dsp.SAMPLE_RATE);
            } finally {
                try { hidden.close(); } catch (Exception ignored) {}
            }
        } catch (IOException e) {
            if ("cancelled".equals(e.getMessage()) || cancelled
                    || progress.isCancelled()) {
                throw new IOException("cancelled");
            }
            throw e;
        } catch (Throwable e) {
            if (cancelled || progress.isCancelled()) {
                throw new IOException("cancelled");
            }
            throw new Failure(0, 1, "gap", e);
        } finally {
            try { raw.close(); } catch (IOException ignored) {}
            if (encoder != null) {
                try { encoder.close(); } catch (Exception ignored) {}
            }
            if (decoder != null) {
                try { decoder.close(); } catch (Exception ignored) {}
            }
            runOptions = null;
        }
    }

    static String windowDetail(int window, int windows) {
        return Strings.t("المقطع ") + (window + 1)
                + Strings.t(" من ") + windows;
    }

    /**
     * Session creation per fallback profile (v1.6.2). The chain
     * is walked by the caller when creation or the first run
     * fails, so a provider/operator problem on one profile is
     * retried with genuinely different settings, never the same
     * ones. CPU_PURE also disables graph optimization, the last
     * resort when a fused node is what the runtime rejects.
     */
    private OrtSession createSession(OrtEnvironment env, File model)
            throws OrtException {
        OrtSession.SessionOptions options =
                new OrtSession.SessionOptions();
        // At most two threads: more threads multiplied activation
        // memory on the phone for little gain (v1.6.1).
        boolean xnnpack = profile
                == LyricsRecovery.SessionProfile.XNNPACK;
        int threads = xnnpack ? Math.max(1, Math.min(2,
                Runtime.getRuntime().availableProcessors() / 2)) : 1;
        options.setIntraOpNumThreads(threads);
        options.setInterOpNumThreads(1);
        try {
            options.setMemoryPatternOptimization(false);
            if (!xnnpack) options.setCPUArenaAllocator(false);
            if (profile
                    == LyricsRecovery.SessionProfile.CPU_PURE) {
                options.setOptimizationLevel(
                        OrtSession.SessionOptions.OptLevel.NO_OPT);
            }
        } catch (Exception ignored) {
        }
        if (xnnpack) {
            try {
                options.addXnnpack(new HashMap<String, String>());
            } catch (Exception ignored) {
                // Plain CPU is the safe fallback.
            }
        }
        return env.createSession(model.getAbsolutePath(), options);
    }

    /** Reads one window and resamples it to 16 kHz mono. */
    private float[] readWindowMono16k(RandomAccessFile raw,
                                      long startFrame, long frames)
            throws IOException {
        final float[] mono = new float[MelSpectrogram.WINDOW_SAMPLES];
        final int[] written = new int[1];
        Resampler resampler = new Resampler(Dsp.SAMPLE_RATE,
                MelSpectrogram.SAMPLE_RATE, new Resampler.Sink() {
            @Override public void accept(float[] interleaved, int n) {
                for (int i = 0; i < n && written[0] < mono.length; i++) {
                    mono[written[0]++] = (interleaved[i * 2]
                            + interleaved[i * 2 + 1]) * 0.5f;
                }
            }
        });
        raw.seek(startFrame * 8L); // float32 stereo = 8 bytes/frame
        ByteBuffer buf = ByteBuffer.allocate(8192 * 8)
                .order(ByteOrder.LITTLE_ENDIAN);
        float[] block = new float[8192 * 2];
        long remaining = frames;
        while (remaining > 0) {
            int want = (int) Math.min(8192, remaining);
            buf.clear();
            buf.limit(want * 8);
            int read = 0;
            while (read < want * 8) {
                int n = raw.read(buf.array(), read, want * 8 - read);
                if (n < 0) break;
                read += n;
            }
            int got = read / 8;
            if (got <= 0) break;
            buf.position(0);
            buf.asFloatBuffer().get(block, 0, got * 2);
            resampler.feed(block, got);
            remaining -= got;
            if (got < want) break;
        }
        resampler.flush();
        return mono;
    }

    /** Encoder output kept as a native tensor (no float copy). */
    private OnnxTensor runEncoder(OrtEnvironment env,
                                  OrtSession encoder,
                                  float[] features)
            throws OrtException {
        OnnxTensor input = OnnxTensor.createTensor(env,
                FloatBuffer.wrap(features),
                new long[]{1, MelSpectrogram.N_MELS,
                        MelSpectrogram.FRAMES});
        try {
            OrtSession.Result result = encoder.run(
                    single("input_features", input), runOptions);
            // Caller owns and closes the returned tensor; the
            // Result wrapper itself is left to GC so it cannot
            // close the tensor early.
            return (OnnxTensor) result.get(0);
        } finally {
            input.close();
        }
    }

    /**
     * KV cache held as native tensors. v1.6 copied every cache
     * tensor into a Java float array and back on every generated
     * token (tens of MB per token with the accurate model), which
     * churned memory hard enough to plausibly kill extraction
     * mid-window on a phone. Tensors now stay native; a replaced
     * tensor is closed immediately.
     */
    private final class Cache {
        final Map<String, OnnxTensor> tensors =
                new HashMap<String, OnnxTensor>();
        private OnnxTensor empty;

        OnnxTensor empty(OrtEnvironment env) throws OrtException {
            if (empty == null) {
                empty = OnnxTensor.createTensor(env,
                        FloatBuffer.wrap(new float[0]),
                        new long[]{1, variant.decoderHeads, 0,
                                variant.headDim()});
            }
            return empty;
        }

        void put(String key, OnnxTensor tensor) {
            OnnxTensor old = tensors.put(key, tensor);
            if (old != null && old != tensor) {
                try { old.close(); } catch (Exception ignored) {}
            }
        }

        void close() {
            for (OnnxTensor t : tensors.values()) {
                try { t.close(); } catch (Exception ignored) {}
            }
            tensors.clear();
            if (empty != null) {
                try { empty.close(); } catch (Exception ignored) {}
                empty = null;
            }
        }
    }

    /** One decoder step; returns logits and updates the KV cache. */
    private float[] decoderStep(OrtEnvironment env, OrtSession decoder,
                                OnnxTensor hidden, long[] inputIds,
                                Cache cache, boolean useCache)
            throws OrtException {
        Map<String, OnnxTensor> inputs =
                new HashMap<String, OnnxTensor>();
        List<OnnxTensor> toClose = new ArrayList<OnnxTensor>();
        try {
            OnnxTensor ids = OnnxTensor.createTensor(env,
                    LongBuffer.wrap(inputIds),
                    new long[]{1, inputIds.length});
            inputs.put("input_ids", ids);
            toClose.add(ids);
            inputs.put("encoder_hidden_states", hidden);
            ByteBuffer useCacheBuf = ByteBuffer.allocate(1);
            useCacheBuf.put((byte) (useCache ? 1 : 0));
            useCacheBuf.rewind();
            OnnxTensor useCacheTensor = OnnxTensor.createTensor(env,
                    useCacheBuf, new long[]{1},
                    ai.onnxruntime.OnnxJavaType.BOOL);
            inputs.put("use_cache_branch", useCacheTensor);
            toClose.add(useCacheTensor);
            for (int layer = 0; layer < variant.decoderLayers; layer++) {
                for (String kind : new String[]{"decoder", "encoder"}) {
                    for (String kv : new String[]{"key", "value"}) {
                        String name = "past_key_values." + layer + "."
                                + kind + "." + kv;
                        OnnxTensor past = cache.tensors.get(name);
                        inputs.put(name, past != null ? past
                                : cache.empty(env));
                    }
                }
            }
            OrtSession.Result result = decoder.run(inputs, runOptions);
            float[] logits = null;
            for (Map.Entry<String, ai.onnxruntime.OnnxValue> e
                    : result) {
                String name = e.getKey();
                OnnxTensor tensor = (OnnxTensor) e.getValue();
                if ("logits".equals(name)) {
                    FloatBuffer fb = tensor.getFloatBuffer();
                    int vocab = (int) tensor.getInfo().getShape()[2];
                    logits = new float[vocab];
                    fb.position(fb.remaining() - vocab);
                    fb.get(logits);
                    try { tensor.close(); } catch (Exception ignored) {}
                } else if (name.startsWith("present.")) {
                    String key = "past_key_values."
                            + name.substring("present.".length());
                    // With the cache branch on, encoder KV comes
                    // back empty; the first step's copy is kept.
                    if (useCache && key.contains(".encoder.")) {
                        try {
                            tensor.close();
                        } catch (Exception ignored) {}
                        continue;
                    }
                    cache.put(key, tensor);
                }
            }
            // Result wrapper intentionally not closed: closing it
            // would close the cache tensors it produced. Unwanted
            // tensors were closed above; kept ones close when
            // replaced or when the cache closes.
            return logits;
        } finally {
            for (OnnxTensor t : toClose) {
                try { t.close(); } catch (Exception ignored) {}
            }
        }
    }

    private int detectLanguage(OrtEnvironment env, OrtSession decoder,
                               OnnxTensor hidden) throws OrtException {
        Cache cache = new Cache();
        try {
            float[] logits = decoderStep(env, decoder, hidden,
                    new long[]{WhisperTokenizer.START_OF_TRANSCRIPT},
                    cache, false);
            int best = WhisperTokenizer.LANG_ENGLISH;
            float bestScore = Float.NEGATIVE_INFINITY;
            for (int id = WhisperTokenizer.LANG_ENGLISH; id <= 50358;
                 id++) {
                if (id < logits.length && logits[id] > bestScore) {
                    bestScore = logits[id];
                    best = id;
                }
            }
            return best;
        } finally {
            cache.close();
        }
    }

    private List<Integer> decodeWindow(OrtEnvironment env,
                                       OrtSession decoder,
                                       OnnxTensor hidden, int langToken,
                                       Progress progress,
                                       int window, int windows)
            throws OrtException, IOException {
        Set<Integer> suppress = new HashSet<Integer>();
        for (int s : SUPPRESS) suppress.add(s);
        List<Integer> generated = new ArrayList<Integer>();
        Cache cache = new Cache();
        try {
            long[] prompt = new long[]{
                    WhisperTokenizer.START_OF_TRANSCRIPT,
                    langToken,
                    WhisperTokenizer.TRANSCRIBE};
            float[] logits = decoderStep(env, decoder, hidden, prompt,
                    cache, false);
            int lastToken = -1;
            for (int step = 0; step < 224; step++) {
                if (cancelled || progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                int next = pickNext(logits, suppress, generated);
                if (next == WhisperTokenizer.END_OF_TEXT) break;
                generated.add(next);
                lastToken = next;
                if (step % 8 == 0) {
                    // Frequent detail so the heartbeat screen and
                    // notification visibly stay alive in-window.
                    progress.onProgress(
                            (window + 0.2f + Math.min(0.75f,
                                    step / 200f)) / windows,
                            windowDetail(window, windows));
                }
                logits = decoderStep(env, decoder, hidden,
                        new long[]{next}, cache, true);
            }
            return generated;
        } finally {
            cache.close();
        }
    }

    /**
     * Greedy pick with the model's suppression rules: non-speech
     * tokens banned, special tokens banned except end-of-text and
     * timestamps, the first token must be an early timestamp, and
     * timestamps must come in pairs (a timestamp after text is
     * followed by another timestamp or the end).
     */
    static int pickNext(float[] logits, Set<Integer> suppress,
                        int step, int lastToken) {
        java.util.List<Integer> history =
                new ArrayList<Integer>();
        if (lastToken >= 0) history.add(lastToken);
        return pickNext(logits, suppress, history);
    }

    /**
     * History-aware pick: timestamp tokens come in pairs around
     * text. After a closing timestamp (previous token was text)
     * only another timestamp or end-of-text may follow; after an
     * opening timestamp text must follow. Without this, dense
     * singing could emit stray timestamps that split or swallow
     * phrases between lines.
     */
    static int pickNext(float[] logits, Set<Integer> suppress,
                        java.util.List<Integer> generated) {
        int step = generated.size();
        int last = step > 0 ? generated.get(step - 1) : -1;
        int prev = step > 1 ? generated.get(step - 2) : -1;
        java.util.Set<Integer> banned = LyricsRecovery
                .noRepeatBanned(generated);
        boolean lastTs = last >= 0
                && WhisperTokenizer.isTimestamp(last);
        boolean prevTs = prev >= 0
                && WhisperTokenizer.isTimestamp(prev);
        int best = WhisperTokenizer.END_OF_TEXT;
        float bestScore = Float.NEGATIVE_INFINITY;
        for (int id = 0; id < logits.length; id++) {
            if (suppress.contains(id)) continue;
            if (banned.contains(id)
                    && !WhisperTokenizer.isTimestamp(id)
                    && id != WhisperTokenizer.END_OF_TEXT) {
                continue;
            }
            boolean ts = WhisperTokenizer.isTimestamp(id);
            if (step == 0) {
                if (id < WhisperTokenizer.TIMESTAMP_BEGIN
                        || id > WhisperTokenizer.TIMESTAMP_BEGIN + 50) {
                    continue;
                }
            } else if (id >= WhisperTokenizer.END_OF_TEXT
                    && id < WhisperTokenizer.TIMESTAMP_BEGIN
                    && id != WhisperTokenizer.END_OF_TEXT) {
                continue;
            }
            if (lastTs && !prevTs && step > 1) {
                // Closing timestamp: next segment start or end.
                if (!ts && id != WhisperTokenizer.END_OF_TEXT) {
                    continue;
                }
                if (ts && last >= 0 && id < last) continue;
            }
            if (lastTs && (prevTs || step == 1)) {
                // Opening timestamp: text (or end) must follow.
                if (ts) continue;
            }
            float score = logits[id];
            if (score > bestScore) {
                bestScore = score;
                best = id;
            }
        }
        return best;
    }

    /** Timestamp-token stream to timed text segments. */
    List<Lyrics.Line> segmentsFromIds(List<Integer> ids,
                                      long offsetMs) {
        return segmentsFromIds(ids, offsetMs, 30000);
    }

    List<Lyrics.Line> segmentsFromIds(List<Integer> ids,
                                      long offsetMs,
                                      long windowMs) {
        List<Lyrics.Line> out = new ArrayList<Lyrics.Line>();
        Long start = null;
        List<Integer> textIds = new ArrayList<Integer>();
        for (Integer idBox : ids) {
            int id = idBox;
            if (WhisperTokenizer.isTimestamp(id)) {
                long t = offsetMs + WhisperTokenizer.timestampMs(id);
                if (start == null) {
                    start = t;
                } else {
                    String text = tokenizer.decode(textIds).trim();
                    if (!text.isEmpty()) {
                        out.add(new Lyrics.Line(start, t, text));
                    }
                    textIds.clear();
                    start = t;
                }
            } else {
                textIds.add(id);
            }
        }
        if (start != null && !textIds.isEmpty()) {
            String text = tokenizer.decode(textIds).trim();
            if (!text.isEmpty()) {
                // No closing timestamp: the text runs to the end
                // of the window. The old start+2 s fallback
                // crammed a whole window of singing (82 words on
                // the user's video) into two seconds, so a dozen
                // short lines raced ahead of the singer at the
                // start before later windows balanced out.
                long end = offsetMs + Math.max(windowMs, 1000);
                out.add(new Lyrics.Line(start,
                        Math.max(end, start + 1000), text));
            }
        }
        return out;
    }

    private static Map<String, OnnxTensor> single(String name,
                                                  OnnxTensor tensor) {
        Map<String, OnnxTensor> map = new HashMap<String, OnnxTensor>();
        map.put(name, tensor);
        return map;
    }
}
