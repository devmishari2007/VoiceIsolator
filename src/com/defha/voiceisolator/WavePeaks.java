package com.defha.voiceisolator;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Streaming waveform peaks (pure, unit-testable): decoded stereo
 * blocks are folded into a fixed number of buckets by their time
 * position, so a whole song becomes a small float array without ever
 * holding the audio in memory.
 */
public final class WavePeaks {
    private final float[] peaks;
    private final long durationMs;
    private float max;

    public WavePeaks(int buckets, long durationMs) {
        this.peaks = new float[Math.max(1, buckets)];
        this.durationMs = Math.max(1, durationMs);
    }

    public int buckets() { return peaks.length; }

    /** Bucket index for a time position, clamped into range. */
    public int bucketAt(long timeMs) {
        long idx = timeMs * peaks.length / durationMs;
        if (idx < 0) idx = 0;
        if (idx >= peaks.length) idx = peaks.length - 1;
        return (int) idx;
    }

    /** Folds one decoded stereo block starting at {@code startMs}. */
    public void addBlock(long startMs, float[] interleavedStereo,
                         int frames, int sampleRate) {
        if (interleavedStereo == null || frames <= 0 || sampleRate <= 0) return;
        for (int i = 0; i < frames; i++) {
            float l = Math.abs(interleavedStereo[i * 2]);
            float r = Math.abs(interleavedStereo[i * 2 + 1]);
            float peak = l > r ? l : r;
            if (peak > 1f) peak = 1f;
            long t = startMs + i * 1000L / sampleRate;
            int b = bucketAt(t);
            if (peak > peaks[b]) peaks[b] = peak;
            if (peak > max) max = peak;
        }
    }

    /** Folds one block of interleaved stereo PCM16 starting at a frame. */
    public void addPcm16Block(long startFrame, byte[] pcm, int frames,
                              int sampleRate) {
        if (pcm == null || frames <= 0 || sampleRate <= 0) return;
        int available = Math.min(frames, pcm.length / 4);
        for (int i = 0; i < available; i++) {
            int l = (pcm[i * 4] & 0xFF) | (pcm[i * 4 + 1] << 8);
            int r = (pcm[i * 4 + 2] & 0xFF) | (pcm[i * 4 + 3] << 8);
            float peak = Math.max(Math.abs(l), Math.abs(r)) / 32768f;
            if (peak > 1f) peak = 1f;
            long t = (startFrame + i) * 1000L / sampleRate;
            int b = bucketAt(t);
            if (peak > peaks[b]) peaks[b] = peak;
            if (peak > max) max = peak;
        }
    }

    /**
     * Peaks of a whole WAV file, streamed in blocks so a long result
     * never loads into memory. Used for the two result waveforms.
     */
    public static float[] fromWav(File file, int buckets) throws IOException {
        WavIo.Info info = WavIo.readInfo(file);
        long frames = info.frames();
        int sampleRate = info.sampleRate > 0 ? info.sampleRate : 44100;
        long durationMs = frames * 1000L / sampleRate;
        WavePeaks peaks = new WavePeaks(buckets, Math.max(1, durationMs));
        RandomAccessFile raf = new RandomAccessFile(file, "r");
        try {
            raf.seek(info.dataOffset);
            byte[] buf = new byte[8192 * 4];
            long frame = 0;
            long remaining = frames;
            while (remaining > 0) {
                int want = (int) Math.min(buf.length, remaining * 4);
                int read = 0;
                while (read < want) {
                    int n = raf.read(buf, read, want - read);
                    if (n < 0) break;
                    read += n;
                }
                if (read <= 0) break;
                int blockFrames = read / 4;
                peaks.addPcm16Block(frame, buf, blockFrames, sampleRate);
                frame += blockFrames;
                remaining -= blockFrames;
                if (read < want) break;
            }
        } finally {
            raf.close();
        }
        return peaks.normalized();
    }

    /** Peaks scaled so the loudest bucket is 1 (silence stays 0). */
    public float[] normalized() {
        float[] out = new float[peaks.length];
        if (max <= 0f) return out;
        for (int i = 0; i < peaks.length; i++) {
            out[i] = peaks[i] / max;
        }
        return out;
    }

    public float max() { return max; }
}
