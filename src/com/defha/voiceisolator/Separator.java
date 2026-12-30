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
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Runs the separation model on the device with ONNX Runtime.
 *
 * The song is processed in overlapping chunks (trimmed edges, like the
 * reference inference) streamed from disk, so memory stays bounded
 * for long files. Vocal = model output (x1.021 compensation),
 * instrumental = original - vocal, so the two always sum back to the
 * original mix.
 *
 * Acceleration: XNNPACK is tried first with a safe fallback to plain
 * CPU. NNAPI is deliberately not used: it cannot be verified without
 * the user's exact device, its partitioning for this graph is
 * unpredictable across devices, and a bad partition can end up much
 * slower than CPU with no way to detect it from here. Host
 * measurement (v1.4): inference dominates (~6 s/chunk on the build
 * host) while the packed-stereo DSP around it costs ~0.24 s/chunk,
 * down from ~0.64 s before the packed FFT rewrite.
 */
public final class Separator {
    public interface Progress {
        void onProgress(float fraction);
        /** Segment counters so a long chunk never looks stuck. */
        void onChunk(int doneChunks, int totalChunks);
    }

    /** Exact number of overlapping chunks for a frame count. */
    public static int chunkCount(long totalFrames, boolean fastMode) {
        return Dsp.chunkCount(totalFrames, fastMode ? STEP_FAST : STEP_HIGH);
    }

    /** Samples trimmed from each chunk edge; overlap = 2*trim. */
    static final int TRIM_HIGH = 30720;  // quality mode (v1.0 behavior)
    static final int TRIM_FAST = 7680;   // fast mode: ~23% fewer chunks
    static final int STEP_HIGH = Dsp.CHUNK - 2 * TRIM_HIGH; // 199680
    static final int STEP_FAST = Dsp.CHUNK - 2 * TRIM_FAST; // 245760

    private volatile boolean cancelled;
    private volatile OrtSession.RunOptions runOptions;

    public void cancel() {
        cancelled = true;
        OrtSession.RunOptions ro = runOptions;
        if (ro != null) {
            try { ro.setTerminate(true); } catch (OrtException ignored) {}
        }
    }

    public boolean isCancelled() { return cancelled; }

    /**
     * @param rawFile   float32 LE interleaved stereo 44.1 kHz
     * @param totalFrames frames in rawFile
     * @param modelFile verified ONNX model
     * @param vocalOut  destination WAV (vocals only)
     * @param instrOut  destination WAV (music only)
     */
    public void separate(File rawFile, long totalFrames, File modelFile,
                         File vocalOut, File instrOut,
                         Progress progress) throws IOException {
        separate(rawFile, totalFrames, modelFile, vocalOut, instrOut,
                false, progress);
    }

    /**
     * @param fastMode less chunk overlap: noticeably quicker, slightly
     *                 rougher at chunk boundaries. High mode is the
     *                 exact v1.0 behavior the user approved.
     */
    public void separate(File rawFile, long totalFrames, File modelFile,
                         File vocalOut, File instrOut, boolean fastMode,
                         Progress progress) throws IOException {
        final int trim = fastMode ? TRIM_FAST : TRIM_HIGH;
        final int step = fastMode ? STEP_FAST : STEP_HIGH;
        cancelled = false;
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession session = createSession(env, modelFile);
        RandomAccessFile raw = new RandomAccessFile(rawFile, "r");
        WavIo.Writer vocalWriter = new WavIo.Writer(vocalOut, Dsp.SAMPLE_RATE, 2);
        WavIo.Writer instrWriter = new WavIo.Writer(instrOut, Dsp.SAMPLE_RATE, 2);
        OrtSession.RunOptions sharedRunOptions;
        try {
            sharedRunOptions = new OrtSession.RunOptions();
        } catch (OrtException e) {
            throw new IOException(Strings.t("تعذّر تشغيل نموذج العزل: ")
                    + e.getMessage());
        }
        runOptions = sharedRunOptions;
        try {
            String inputName = session.getInputNames().iterator().next();
            Dsp dsp = new Dsp();
            float[][] mix = new float[2][Dsp.CHUNK];
            float[][] vocal = new float[2][Dsp.CHUNK];
            float[] tensorIn = new float[Dsp.TENSOR_SIZE];
            float[] tensorOut = new float[Dsp.TENSOR_SIZE];
            float[] interleaved = new float[step * 2];
            float[] readScratch = new float[Dsp.CHUNK * 2];
            int totalChunks = chunkCount(totalFrames, fastMode);
            int doneChunks = 0;
            ByteBuffer readBuf = ByteBuffer.allocate(Dsp.CHUNK * 2 * 4)
                    .order(ByteOrder.LITTLE_ENDIAN);

            long written = 0;
            long chunkStart = -trim; // first chunk contributes from frame 0
            while (written < totalFrames) {
                if (cancelled) throw new IOException("cancelled");
                readChunk(raw, chunkStart, totalFrames, mix, readBuf, readScratch);
                dsp.stft(mix, tensorIn);

                FloatBuffer fb = FloatBuffer.wrap(tensorIn);
                OnnxTensor input = null;
                try {
                    input = OnnxTensor.createTensor(env, fb,
                            new long[]{1, 4, Dsp.DIM_F, Dsp.DIM_T});
                    OrtSession.Result result = session.run(
                            Collections.singletonMap(inputName, input),
                            sharedRunOptions);
                    try {
                        OnnxTensor output = (OnnxTensor) result.get(0);
                        FloatBuffer ob = output.getFloatBuffer();
                        ob.get(tensorOut);
                    } finally {
                        result.close();
                    }
                } catch (OrtException e) {
                    if (cancelled) throw new IOException("cancelled");
                    throw new IOException(Strings.t("تعذّر تشغيل نموذج العزل: ") + e.getMessage());
                } finally {
                    if (input != null) input.close();
                }
                if (cancelled) throw new IOException("cancelled");

                dsp.istft(tensorOut, vocal);

                long contribStart = Math.max(0, chunkStart + trim);
                long contribEnd = Math.min(totalFrames, chunkStart + trim + step);
                int count = (int) (contribEnd - contribStart);
                int offsetInChunk = (int) (contribStart - chunkStart);
                // vocals
                for (int i = 0; i < count; i++) {
                    interleaved[i * 2] = vocal[0][offsetInChunk + i];
                    interleaved[i * 2 + 1] = vocal[1][offsetInChunk + i];
                }
                vocalWriter.writeInterleaved(interleaved, count * 2);
                // instrumental = original - vocal
                for (int i = 0; i < count; i++) {
                    interleaved[i * 2] = mix[0][offsetInChunk + i]
                            - vocal[0][offsetInChunk + i];
                    interleaved[i * 2 + 1] = mix[1][offsetInChunk + i]
                            - vocal[1][offsetInChunk + i];
                }
                instrWriter.writeInterleaved(interleaved, count * 2);

                written = contribEnd;
                chunkStart += step;
                doneChunks++;
                progress.onChunk(doneChunks, totalChunks);
                progress.onProgress((float) written / totalFrames);
            }
        } finally {
            try { vocalWriter.close(); } catch (IOException ignored) {}
            try { instrWriter.close(); } catch (IOException ignored) {}
            raw.close();
            runOptions = null;
            sharedRunOptions.close();
            try { session.close(); } catch (OrtException ignored) {}
        }
    }

    private OrtSession createSession(OrtEnvironment env, File modelFile)
            throws IOException {
        int cores = Runtime.getRuntime().availableProcessors();
        int threads = Math.max(2, Math.min(4, cores));
        // First try XNNPACK (fast CPU kernels), fall back to plain CPU.
        try {
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setOptimizationLevel(
                    OrtSession.SessionOptions.OptLevel.ALL_OPT);
            Map<String, String> xnn = new HashMap<String, String>();
            xnn.put("intra_op_num_threads", String.valueOf(threads));
            opts.addXnnpack(xnn);
            opts.setIntraOpNumThreads(1);
            opts.setExecutionMode(
                    OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
            opts.setCPUArenaAllocator(true);
            opts.setMemoryPatternOptimization(true);
            OrtSession session = env.createSession(modelFile.getAbsolutePath(), opts);
            opts.close();
            return session;
        } catch (OrtException | RuntimeException e) {
            // fall through to CPU
        }
        try {
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setOptimizationLevel(
                    OrtSession.SessionOptions.OptLevel.ALL_OPT);
            opts.setIntraOpNumThreads(threads);
            opts.setInterOpNumThreads(1);
            opts.setExecutionMode(
                    OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
            opts.setCPUArenaAllocator(true);
            opts.setMemoryPatternOptimization(true);
            OrtSession session = env.createSession(modelFile.getAbsolutePath(), opts);
            opts.close();
            return session;
        } catch (OrtException e) {
            throw new IOException(Strings.t("تعذّر تحميل نموذج العزل: ") + e.getMessage());
        }
    }

    /** Fills mix[2][CHUNK] from raw file; zeros outside [0, totalFrames). */
    private void readChunk(RandomAccessFile raw, long chunkStart,
                           long totalFrames, float[][] mix,
                           ByteBuffer readBuf, float[] scratch)
            throws IOException {
        java.util.Arrays.fill(mix[0], 0f);
        java.util.Arrays.fill(mix[1], 0f);
        long from = Math.max(0, chunkStart);
        long to = Math.min(totalFrames, chunkStart + Dsp.CHUNK);
        if (to <= from) return;
        int frames = (int) (to - from);
        raw.seek(from * 2L * 4L);
        readBuf.clear();
        readBuf.limit(frames * 2 * 4);
        raw.readFully(readBuf.array(), 0, frames * 2 * 4);
        int offset = (int) (from - chunkStart);
        readBuf.asFloatBuffer().get(scratch, 0, frames * 2);
        float[] left = mix[0];
        float[] right = mix[1];
        for (int i = 0; i < frames; i++) {
            left[offset + i] = scratch[i * 2];
            right[offset + i] = scratch[i * 2 + 1];
        }
    }
}
