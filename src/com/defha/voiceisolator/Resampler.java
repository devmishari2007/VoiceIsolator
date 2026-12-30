package com.defha.voiceisolator;

/**
 * Streaming stereo resampler: Blackman windowed-sinc, 32-tap kernel.
 * Feed interleaved stereo float input in arbitrary blocks; converted
 * interleaved stereo float comes out through the sink. If the rates
 * already match, samples pass through untouched.
 */
public final class Resampler {
    public interface Sink {
        void accept(float[] interleaved, int frames);
    }

    private static final int RADIUS = 16;

    private final double ratio; // input samples per output sample
    private final double cutoff; // <= 1, anti-alias when downsampling
    private final Sink sink;
    private final boolean passthrough;

    // Growing input history (interleaved stereo), compacted as we advance.
    private float[] hist = new float[1 << 16];
    private long histStartFrame; // absolute frame index of hist[0]
    private int histFrames;
    private long totalIn;
    private long nextOut;
    private final float[] outBuf = new float[8192 * 2];
    private int outFrames;

    public Resampler(int inRate, int outRate, Sink sink) {
        this.ratio = (double) inRate / outRate;
        this.cutoff = Math.min(1.0, (double) outRate / inRate);
        this.sink = sink;
        this.passthrough = (inRate == outRate);
    }

    public void feed(float[] interleaved, int frames) {
        if (passthrough) {
            sink.accept(interleaved, frames);
            totalIn += frames;
            nextOut += frames;
            return;
        }
        ensureCapacity(histFrames + frames);
        System.arraycopy(interleaved, 0, hist, histFrames * 2, frames * 2);
        histFrames += frames;
        totalIn += frames;
        produce(false);
    }

    public void flush() {
        if (passthrough) return;
        produce(true);
        flushOut();
    }

    private void produce(boolean end) {
        long maxOut = end
                ? (long) Math.floor(totalIn / ratio)
                : (long) Math.floor((totalIn - RADIUS - 1) / ratio);
        while (nextOut < maxOut) {
            double pos = nextOut * ratio;
            long center = (long) Math.floor(pos);
            double frac = pos - center;
            double sumL = 0, sumR = 0, wsum = 0;
            for (int k = -RADIUS + 1; k <= RADIUS; k++) {
                long idx = center + k;
                double x = frac - k; // distance from pos, in input samples
                double w = kernel(x);
                if (w == 0) continue;
                float l = 0f, r = 0f;
                long rel = idx - histStartFrame;
                if (rel >= 0 && rel < histFrames) {
                    l = hist[(int) rel * 2];
                    r = hist[(int) rel * 2 + 1];
                }
                sumL += l * w;
                sumR += r * w;
                wsum += w;
            }
            if (wsum != 0) {
                sumL /= wsum;
                sumR /= wsum;
            }
            outBuf[outFrames * 2] = (float) sumL;
            outBuf[outFrames * 2 + 1] = (float) sumR;
            outFrames++;
            if (outFrames == 8192) flushOut();
            nextOut++;
        }
        // Drop history we will never touch again.
        long keepFrom = (long) Math.floor(nextOut * ratio) - RADIUS - 1;
        if (keepFrom > histStartFrame) {
            int drop = (int) Math.min(histFrames, keepFrom - histStartFrame);
            if (drop > 0) {
                System.arraycopy(hist, drop * 2, hist, 0, (histFrames - drop) * 2);
                histFrames -= drop;
                histStartFrame += drop;
            }
        }
    }

    private double kernel(double x) {
        double ax = Math.abs(x);
        if (ax >= RADIUS) return 0;
        double t = x / RADIUS;
        // Blackman window
        double win = 0.42 - 0.5 * Math.cos(Math.PI * (t + 1))
                + 0.08 * Math.cos(2 * Math.PI * (t + 1));
        double s = Math.PI * cutoff * x;
        double sinc = (Math.abs(s) < 1e-9) ? 1.0 : Math.sin(s) / s;
        return sinc * win;
    }

    private void flushOut() {
        if (outFrames > 0) {
            sink.accept(outBuf, outFrames);
            outFrames = 0;
        }
    }

    private void ensureCapacity(int frames) {
        if (frames * 2 <= hist.length) return;
        int cap = hist.length;
        while (cap < frames * 2) cap *= 2;
        float[] bigger = new float[cap];
        System.arraycopy(hist, 0, bigger, 0, histFrames * 2);
        hist = bigger;
    }
}
