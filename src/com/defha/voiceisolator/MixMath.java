package com.defha.voiceisolator;

/** Pure mixing math for the result player (unit-testable). */
public final class MixMath {
    private MixMath() {}

    /**
     * Mix two interleaved-stereo float buffers into 16-bit PCM bytes.
     * Gains ramp linearly from (vocalFrom, instrFrom) to (vocalTo, instrTo)
     * across the block so slider moves never click.
     */
    public static void mixToPcm16(float[] vocal, float[] instr, int frames,
                                  float vocalFrom, float vocalTo,
                                  float instrFrom, float instrTo,
                                  byte[] out) {
        for (int i = 0; i < frames; i++) {
            float t = (frames <= 1) ? 1f : (float) i / (frames - 1);
            float gv = vocalFrom + (vocalTo - vocalFrom) * t;
            float gi = instrFrom + (instrTo - instrFrom) * t;
            for (int ch = 0; ch < 2; ch++) {
                float s = vocal[i * 2 + ch] * gv + instr[i * 2 + ch] * gi;
                int v = Math.round(s * 32767f);
                if (v > 32767) v = 32767;
                else if (v < -32768) v = -32768;
                int o = (i * 2 + ch) * 2;
                out[o] = (byte) (v & 0xFF);
                out[o + 1] = (byte) ((v >> 8) & 0xFF);
            }
        }
    }

    /** Slider position 0..100 to gain; slight curve for finer low end. */
    public static float sliderToGain(int slider) {
        float x = Math.max(0, Math.min(100, slider)) / 100f;
        return x * x * (3f - 2f * x); // smoothstep, 0->0, 50->0.5, 100->1
    }
}
