package com.defha.voiceisolator;

/**
 * Light vocal echo + reverb (pure DSP, unit-testable, v1.9).
 *
 * Echo is a damped feedback delay; reverb is a small Schroeder
 * network (four parallel feedback combs into two series allpasses
 * per channel). Both are wet-only additions over the dry voice, so
 * amount zero is a bit-exact pass-through, feedback is capped well
 * below instability, and a soft clipper guarantees the output can
 * never explode or hard-clip however loud the input is.
 */
public final class Fx {
    private Fx() {}

    static int clampAmount(int amount) {
        return Math.max(0, Math.min(100, amount));
    }

    /** Wet gain for an echo amount 0..100. */
    public static float echoWet(int amount) {
        return clampAmount(amount) / 100f * 0.5f;
    }

    /** Wet gain for a reverb amount 0..100. */
    public static float reverbWet(int amount) {
        return clampAmount(amount) / 100f * 0.45f;
    }

    /** Soft clip: identity near zero, asymptote at +/-1. */
    public static float softClip(float x) {
        if (x > 1f) return 1f;
        if (x < -1f) return -1f;
        // Cubic soft knee above 0.8, exact identity below it.
        float a = Math.abs(x);
        if (a <= 0.8f) return x;
        float t = (a - 0.8f) / 0.2f; // 0..1
        float y = 0.8f + 0.2f * (t - t * t * t / 3f) * 1.5f;
        return x < 0 ? -Math.min(1f, y) : Math.min(1f, y);
    }

    /**
     * Streaming processor with state. Feed interleaved stereo
     * blocks; samples are modified in place. Amounts can change
     * live; reset() clears the tails (used on seek).
     */
    public static final class Processor {
        private final int sampleRate;
        private volatile int echoAmount;
        private volatile int reverbAmount;

        // Echo: one damped feedback delay line per channel.
        private final float[][] echoLine = new float[2][];
        private final int echoLength;
        private int echoPos;
        private final float[] echoDamp = new float[2];

        // Reverb: Schroeder combs + allpasses per channel.
        private static final int[] COMB_MS =
                {29, 31, 37, 41};
        private static final int[] ALLPASS_MS = {5, 1};
        private final float[][][] combs = new float[2][4][];
        private final int[][] combPos = new int[2][4];
        private final float[][] combDamp = new float[2][4];
        private final float[][][] allpasses = new float[2][2][];
        private final int[][] allpassPos = new int[2][2];

        public Processor(int echoAmount, int reverbAmount,
                         int sampleRate) {
            this.echoAmount = clampAmount(echoAmount);
            this.reverbAmount = clampAmount(reverbAmount);
            this.sampleRate = sampleRate > 0 ? sampleRate : 44100;
            echoLength = Math.max(1,
                    (int) Math.round(this.sampleRate * 0.28));
            for (int ch = 0; ch < 2; ch++) {
                echoLine[ch] = new float[echoLength];
                for (int i = 0; i < 4; i++) {
                    int len = Math.max(1, (int) Math.round(
                            this.sampleRate * COMB_MS[i] / 1000.0));
                    // Slight per-channel detune widens the image.
                    if (ch == 1) len += 23;
                    combs[ch][i] = new float[len];
                }
                for (int i = 0; i < 2; i++) {
                    int len = Math.max(1, (int) Math.round(
                            this.sampleRate * ALLPASS_MS[i] / 1000.0));
                    if (ch == 1) len += 7;
                    allpasses[ch][i] = new float[len];
                }
            }
        }

        public void setAmounts(int echo, int reverb) {
            echoAmount = clampAmount(echo);
            reverbAmount = clampAmount(reverb);
        }

        public boolean isActive() {
            return echoAmount > 0 || reverbAmount > 0;
        }

        /** Clears delay tails so a seek does not smear old audio. */
        public void reset() {
            for (int ch = 0; ch < 2; ch++) {
                java.util.Arrays.fill(echoLine[ch], 0f);
                echoDamp[ch] = 0f;
                for (int i = 0; i < 4; i++) {
                    java.util.Arrays.fill(combs[ch][i], 0f);
                    combDamp[ch][i] = 0f;
                }
                for (int i = 0; i < 2; i++) {
                    java.util.Arrays.fill(allpasses[ch][i], 0f);
                }
            }
            echoPos = 0;
        }

        /** Processes interleaved stereo in place. */
        public void process(float[] interleaved, int frames) {
            float eWet = echoWet(echoAmount);
            float rWet = reverbWet(reverbAmount);
            if (eWet <= 0f && rWet <= 0f) return;
            for (int i = 0; i < frames; i++) {
                for (int ch = 0; ch < 2; ch++) {
                    float dry = interleaved[i * 2 + ch];
                    float wet = 0f;
                    if (eWet > 0f) {
                        float delayed = echoLine[ch][echoPos];
                        // Damped feedback: repeats darken and decay.
                        echoDamp[ch] += 0.35f
                                * (delayed - echoDamp[ch]);
                        echoLine[ch][echoPos] = dry
                                + echoDamp[ch] * 0.38f;
                        wet += delayed * eWet;
                    }
                    if (rWet > 0f) {
                        float sum = 0f;
                        for (int c = 0; c < 4; c++) {
                            float[] line = combs[ch][c];
                            int pos = combPos[ch][c];
                            float out = line[pos];
                            combDamp[ch][c] += 0.3f
                                    * (out - combDamp[ch][c]);
                            line[pos] = dry * 0.25f
                                    + combDamp[ch][c] * 0.72f;
                            combPos[ch][c] = pos + 1 >= line.length
                                    ? 0 : pos + 1;
                            sum += out;
                        }
                        float v = sum * 0.25f;
                        for (int a = 0; a < 2; a++) {
                            float[] line = allpasses[ch][a];
                            int pos = allpassPos[ch][a];
                            float buffered = line[pos];
                            float out = buffered - v * 0.5f;
                            line[pos] = v + buffered * 0.5f;
                            allpassPos[ch][a] =
                                    pos + 1 >= line.length
                                            ? 0 : pos + 1;
                            v = out;
                        }
                        wet += v * rWet;
                    }
                    interleaved[i * 2 + ch] = softClip(dry + wet);
                }
                echoPos++;
                if (echoPos >= echoLength) echoPos = 0;
            }
        }
    }
}
