package com.defha.voiceisolator;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Vocal enhancement DSP (pure, unit-testable): a conservative
 * downward expander that lowers low-level residue and echo tails
 * between phrases without eating the voice itself, optional
 * silence trim at both ends, safe peak normalization (never
 * clipping), and a simple warmth/clarity tone control (shelf EQ).
 *
 * Honest limits: this is level-based cleanup, not magic echo
 * removal. Residue at the same level as the voice stays; what
 * drops is the quiet bleed underneath and between phrases.
 */
public final class Enhance {
    private Enhance() {}

    public static final class Settings {
        public boolean enabled;
        /** 0..100 residue reduction strength. */
        public int clean = 50;
        /** -100 warmth .. +100 clarity. */
        public int tone = 0;
        public boolean trimSilence = true;
        public boolean normalize = true;
        /** Echo / reverb amounts 0..100 (v1.9), zero = off. */
        public int echo;
        public int reverb;

        public boolean hasFx() { return echo > 0 || reverb > 0; }

        /** Enhancement or effects need a processed vocal file. */
        public boolean needsProcessing() {
            return enabled || hasFx();
        }

        public Settings copy() {
            Settings s = new Settings();
            s.enabled = enabled;
            s.clean = clean;
            s.tone = tone;
            s.trimSilence = trimSilence;
            s.normalize = normalize;
            s.echo = echo;
            s.reverb = reverb;
            return s;
        }

        public String encode() {
            return (enabled ? 1 : 0) + "," + clean + "," + tone + ","
                    + (trimSilence ? 1 : 0) + "," + (normalize ? 1 : 0)
                    + "," + echo + "," + reverb;
        }

        public static Settings decode(String text) {
            Settings s = new Settings();
            if (text == null) return s;
            String[] p = text.split(",");
            try {
                if (p.length > 0) s.enabled = "1".equals(p[0].trim());
                if (p.length > 1) s.clean = clampInt(
                        Integer.parseInt(p[1].trim()), 0, 100);
                if (p.length > 2) s.tone = clampInt(
                        Integer.parseInt(p[2].trim()), -100, 100);
                if (p.length > 3) s.trimSilence = "1".equals(p[3].trim());
                if (p.length > 4) s.normalize = "1".equals(p[4].trim());
                if (p.length > 5) s.echo = clampInt(
                        Integer.parseInt(p[5].trim()), 0, 100);
                if (p.length > 6) s.reverb = clampInt(
                        Integer.parseInt(p[6].trim()), 0, 100);
            } catch (NumberFormatException ignored) {
            }
            return s;
        }
    }

    static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** Peak target for normalization: about -1 dBFS. */
    public static final float TARGET_PEAK = 0.89f;
    /** Silence threshold for trimming: about -50 dBFS. */
    public static final float SILENCE_THRESHOLD = 0.0032f;

    /**
     * Gain that brings {@code peak} to the target, capped at +12 dB
     * of boost so a nearly silent file is not blown up, and always
     * pulling down anything above the target (no clipping).
     */
    public static float normalizeGain(float peak) {
        if (peak <= 0f) return 1f;
        float gain = TARGET_PEAK / peak;
        if (gain > 4f) gain = 4f;
        return gain;
    }

    /**
     * Gain that raises a quiet mix to the safe target peak on
     * save (v1.9): never lowers an already-loud mix, boost capped
     * at +12 dB, result peak never above the target (no clipping).
     */
    public static float mixNormalizeGain(float peak) {
        if (peak <= 0f || peak >= TARGET_PEAK) return 1f;
        return Math.min(4f, TARGET_PEAK / peak);
    }

    /**
     * Streaming processor with state (gate envelope + shelf EQ).
     * Feed interleaved stereo blocks; samples are modified in place.
     */
    public static final class Processor {
        private final int sampleRate;
        private final float cleanAmount; // 0..1
        private final float threshold;
        private final float floorGain;
        private final float attackCoef;
        private final float releaseCoef;
        private float envelope;
        private float gateGain = 1f;
        // Shelf EQ state per channel (one biquad, low or high shelf).
        private final double b0, b1, b2, a1, a2;
        private final double[] x1 = new double[2];
        private final double[] x2 = new double[2];
        private final double[] y1 = new double[2];
        private final double[] y2 = new double[2];
        private final boolean eqActive;
        private final Fx.Processor fx;

        public Processor(Settings settings, int sampleRate) {
            this.sampleRate = sampleRate > 0 ? sampleRate : 44100;
            this.cleanAmount = clampInt(settings.clean, 0, 100) / 100f;
            // Stronger cleaning raises the threshold a little and
            // lowers the floor, but both stay conservative.
            this.threshold = 0.012f + 0.05f * cleanAmount; // -38..-24 dB
            this.floorGain = 0.35f - 0.27f * cleanAmount;  // 0.35..0.08
            this.attackCoef = coef(0.004);   // 4 ms: voice opens fast
            this.releaseCoef = coef(0.180);  // 180 ms: tails fade gently
            int tone = clampInt(settings.tone, -100, 100);
            eqActive = tone != 0;
            double gainDb;
            double freq;
            boolean highShelf;
            if (tone > 0) {          // clarity: gentle high shelf up
                gainDb = 4.5 * tone / 100.0;
                freq = 6000;
                highShelf = true;
            } else {                 // warmth: low shelf up
                gainDb = 3.5 * (-tone) / 100.0;
                freq = 220;
                highShelf = false;
            }
            double[] c = shelfCoefficients(highShelf, freq, gainDb,
                    this.sampleRate);
            b0 = c[0]; b1 = c[1]; b2 = c[2]; a1 = c[3]; a2 = c[4];
            fx = new Fx.Processor(settings.echo, settings.reverb,
                    this.sampleRate);
        }

        public void setFxAmounts(int echo, int reverb) {
            fx.setAmounts(echo, reverb);
        }

        public void resetFx() { fx.reset(); }


        private float coef(double seconds) {
            return (float) (1.0 - Math.exp(-1.0 / (seconds * sampleRate)));
        }

        /** RBJ shelf biquad coefficients, normalized by a0. */
        static double[] shelfCoefficients(boolean highShelf, double freq,
                                          double gainDb, int sampleRate) {
            double a = Math.pow(10, gainDb / 40.0);
            double w = 2 * Math.PI * freq / sampleRate;
            double cos = Math.cos(w);
            double sin = Math.sin(w);
            double shelfSlope = 1.0;
            double alpha = sin / 2 * Math.sqrt((a + 1 / a)
                    * (1 / shelfSlope - 1) + 2);
            double twoSqrtAAlpha = 2 * Math.sqrt(a) * alpha;
            double b0, b1, b2, a0, a1, a2;
            if (highShelf) {
                b0 = a * ((a + 1) + (a - 1) * cos + twoSqrtAAlpha);
                b1 = -2 * a * ((a - 1) + (a + 1) * cos);
                b2 = a * ((a + 1) + (a - 1) * cos - twoSqrtAAlpha);
                a0 = (a + 1) - (a - 1) * cos + twoSqrtAAlpha;
                a1 = 2 * ((a - 1) - (a + 1) * cos);
                a2 = (a + 1) - (a - 1) * cos - twoSqrtAAlpha;
            } else {
                b0 = a * ((a + 1) - (a - 1) * cos + twoSqrtAAlpha);
                b1 = 2 * a * ((a - 1) - (a + 1) * cos);
                b2 = a * ((a + 1) - (a - 1) * cos - twoSqrtAAlpha);
                a0 = (a + 1) + (a - 1) * cos + twoSqrtAAlpha;
                a1 = -2 * ((a - 1) + (a + 1) * cos);
                a2 = (a + 1) + (a - 1) * cos - twoSqrtAAlpha;
            }
            return new double[]{b0 / a0, b1 / a0, b2 / a0,
                    a1 / a0, a2 / a0};
        }

        /**
         * Target gate gain for an envelope level: unity at and above
         * the threshold (the voice is untouched), easing down to the
         * floor for quiet residue. Pure and testable.
         */
        public float targetGain(float level) {
            if (cleanAmount <= 0f) return 1f;
            if (level >= threshold) return 1f;
            float ratio = Math.max(0f, level / threshold);
            float g = floorGain + (1f - floorGain) * ratio * ratio;
            return Math.min(1f, g);
        }

        /** Processes interleaved stereo in place. */
        public void process(float[] interleaved, int frames) {
            for (int i = 0; i < frames; i++) {
                float l = interleaved[i * 2];
                float r = interleaved[i * 2 + 1];
                float level = Math.max(Math.abs(l), Math.abs(r));
                float c = level > envelope ? attackCoef : releaseCoef;
                envelope += c * (level - envelope);
                float target = targetGain(envelope);
                float gc = target > gateGain ? attackCoef : releaseCoef;
                gateGain += gc * (target - gateGain);
                l *= gateGain;
                r *= gateGain;
                if (eqActive) {
                    l = (float) eq(0, l);
                    r = (float) eq(1, r);
                }
                interleaved[i * 2] = l;
                interleaved[i * 2 + 1] = r;
            }
            // Echo/reverb last, over the cleaned voice (v1.9).
            fx.process(interleaved, frames);
        }

        private double eq(int ch, double x) {
            double y = b0 * x + b1 * x1[ch] + b2 * x2[ch]
                    - a1 * y1[ch] - a2 * y2[ch];
            x2[ch] = x1[ch];
            x1[ch] = x;
            y2[ch] = y1[ch];
            y1[ch] = y;
            return y;
        }
    }

    /** First/last frame above the silence threshold (with padding). */
    public static long[] silenceTrimRange(float[] monoOrStereoPeak,
                                          int sampleRate) {
        long first = -1;
        long last = -1;
        for (int i = 0; i < monoOrStereoPeak.length; i++) {
            if (Math.abs(monoOrStereoPeak[i]) > SILENCE_THRESHOLD) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (first < 0) return new long[]{0, monoOrStereoPeak.length};
        long pad = sampleRate * 150L / 1000;
        return new long[]{Math.max(0, first - pad),
                Math.min(monoOrStereoPeak.length, last + 1 + pad)};
    }

    /**
     * Enhances a stereo WAV file into a new WAV file, streaming in
     * blocks (two passes when normalization or trimming needs the
     * peak / silence bounds first). Returns the output duration ms.
     */
    public static long enhanceWav(File in, File out, Settings settings,
                                  Progress progress) throws IOException {
        // Effects alone (enhancement off) must not gate, trim or
        // normalize the voice; only echo/reverb apply (v1.9).
        if (!settings.enabled) {
            Settings fxOnly = settings.copy();
            fxOnly.clean = 0;
            fxOnly.tone = 0;
            fxOnly.trimSilence = false;
            fxOnly.normalize = false;
            settings = fxOnly;
        }
        WavIo.Info info = WavIo.readInfo(in);
        int sampleRate = info.sampleRate > 0 ? info.sampleRate : 44100;
        long totalFrames = info.frames();

        // Pass 1 (only when needed): peak + first/last loud frame.
        float peak = 0f;
        long firstLoud = -1;
        long lastLoud = -1;
        if (settings.normalize || settings.trimSilence) {
            RandomAccessFile raf = new RandomAccessFile(in, "r");
            try {
                raf.seek(info.dataOffset);
                byte[] buf = new byte[8192 * 4];
                long frame = 0;
                long remaining = totalFrames;
                while (remaining > 0) {
                    int want = (int) Math.min(buf.length, remaining * 4);
                    int read = readFully(raf, buf, want);
                    if (read <= 0) break;
                    int blockFrames = read / 4;
                    for (int i = 0; i < blockFrames; i++) {
                        float l = pcm16(buf, i * 4) / 32768f;
                        float r = pcm16(buf, i * 4 + 2) / 32768f;
                        float level = Math.max(Math.abs(l), Math.abs(r));
                        if (level > peak) peak = level;
                        if (level > SILENCE_THRESHOLD) {
                            if (firstLoud < 0) firstLoud = frame + i;
                            lastLoud = frame + i;
                        }
                    }
                    frame += blockFrames;
                    remaining -= blockFrames;
                    if (read < want) break;
                    if (progress != null && progress.isCancelled()) {
                        throw new IOException("cancelled");
                    }
                }
            } finally {
                raf.close();
            }
        }
        long startFrame = 0;
        long endFrame = totalFrames;
        if (settings.trimSilence && firstLoud >= 0) {
            long pad = sampleRate * 150L / 1000;
            startFrame = Math.max(0, firstLoud - pad);
            endFrame = Math.min(totalFrames, lastLoud + 1 + pad);
            if (endFrame - startFrame < sampleRate / 4) {
                startFrame = 0;
                endFrame = totalFrames;
            }
        }
        float gain = settings.normalize ? normalizeGain(peak) : 1f;

        // Pass 2: gate + EQ + gain, written as a fresh WAV.
        Processor processor = new Processor(settings, sampleRate);
        RandomAccessFile raf = new RandomAccessFile(in, "r");
        WavIo.Writer writer = new WavIo.Writer(out, sampleRate, 2);
        try {
            raf.seek(info.dataOffset + startFrame * 4L);
            byte[] buf = new byte[8192 * 4];
            float[] block = new float[8192 * 2];
            long remaining = endFrame - startFrame;
            long done = 0;
            while (remaining > 0) {
                int wantFrames = (int) Math.min(8192, remaining);
                int read = readFully(raf, buf, wantFrames * 4);
                if (read <= 0) break;
                int blockFrames = read / 4;
                for (int i = 0; i < blockFrames * 2; i++) {
                    block[i] = pcm16(buf, i * 2) / 32768f;
                }
                processor.process(block, blockFrames);
                if (gain != 1f) {
                    for (int i = 0; i < blockFrames * 2; i++) {
                        block[i] *= gain;
                    }
                }
                writer.writeInterleaved(block, blockFrames * 2);
                done += blockFrames;
                remaining -= blockFrames;
                if (progress != null) {
                    if (progress.isCancelled()) {
                        throw new IOException("cancelled");
                    }
                    long span = Math.max(1, endFrame - startFrame);
                    progress.onProgress(Math.min(1f, (float) done / span));
                }
                if (read < wantFrames * 4) break;
            }
        } catch (IOException e) {
            try { writer.close(); } catch (IOException ignored) {}
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw e;
        } finally {
            raf.close();
        }
        writer.close();
        return writer.frames() * 1000L / sampleRate;
    }

    public interface Progress {
        void onProgress(float fraction);
        boolean isCancelled();
    }

    private static int pcm16(byte[] buf, int off) {
        return (buf[off] & 0xFF) | (buf[off + 1] << 8);
    }

    private static int readFully(RandomAccessFile raf, byte[] buf,
                                 int want) throws IOException {
        int read = 0;
        while (read < want) {
            int n = raf.read(buf, read, want - read);
            if (n < 0) break;
            read += n;
        }
        return read;
    }
}
