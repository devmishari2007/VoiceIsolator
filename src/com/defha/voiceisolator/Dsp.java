package com.defha.voiceisolator;

/**
 * STFT / ISTFT matching the published model inference parameters:
 * 44.1 kHz stereo, FFT 7680 with periodic Hann window, hop 1024,
 * dim_f 3072 frequency bins kept, dim_t 256 frames per chunk,
 * vocal compensation factor 1.021. Center padding by reflection,
 * exactly like a centered STFT.
 *
 * Both directions pack the two real channels into ONE complex FFT
 * (left + i*right) and separate them with the Hermitian-symmetry
 * identities, halving the transform count versus transforming each
 * channel on its own. The math is exact (same values up to float
 * rounding), so separation quality is unchanged.
 */
public final class Dsp {
    public static final int SAMPLE_RATE = 44100;
    public static final int N_FFT = 7680;
    public static final int HOP = 1024;
    public static final int DIM_F = 3072;
    public static final int DIM_T = 256;
    public static final int CHUNK = HOP * (DIM_T - 1); // 261120 samples
    public static final float COMPENSATION = 1.021f;
    public static final int TENSOR_SIZE = 4 * DIM_F * DIM_T;

    /** Exact number of overlapping chunks for a frame count and step. */
    public static int chunkCount(long totalFrames, int step) {
        if (totalFrames <= 0 || step <= 0) return 0;
        return (int) ((totalFrames + step - 1) / step);
    }

    private final Fft fft = new Fft(N_FFT);
    private final float[] window = new float[N_FFT];
    private final float[] frameRe = new float[N_FFT];
    private final float[] frameIm = new float[N_FFT];
    private final float[] acc0 = new float[CHUNK];
    private final float[] acc1 = new float[CHUNK];
    private final float[] norm = new float[CHUNK];
    private final float[] invNorm = new float[CHUNK];

    public Dsp() {
        for (int i = 0; i < N_FFT; i++) {
            window[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / N_FFT));
        }
        // The overlap-add window norm is identical for every chunk,
        // so precompute its reciprocal once instead of per chunk.
        for (int t = 0; t < DIM_T; t++) {
            int start = t * HOP - N_FFT / 2;
            for (int i = 0; i < N_FFT; i++) {
                int pos = start + i;
                if (pos < 0 || pos >= CHUNK) continue;
                norm[pos] += window[i] * window[i];
            }
        }
        for (int i = 0; i < CHUNK; i++) {
            invNorm[i] = (norm[i] > 1e-10f) ? COMPENSATION / norm[i] : 0f;
        }
    }

    /**
     * mix: [2][CHUNK] stereo samples.
     * tensor: float[TENSOR_SIZE] laid out [1][4][DIM_F][DIM_T]
     *         channels = L.re, L.im, R.re, R.im
     */
    public void stft(float[][] mix, float[] tensor) {
        int pad = N_FFT / 2;
        float[] left = mix[0];
        float[] right = mix[1];
        for (int t = 0; t < DIM_T; t++) {
            int start = t * HOP - pad;
            for (int i = 0; i < N_FFT; i++) {
                int s = start + i;
                if (s < 0) s = -s;
                else if (s >= CHUNK) s = 2 * (CHUNK - 1) - s;
                float w = window[i];
                frameRe[i] = left[s] * w;
                frameIm[i] = right[s] * w;
            }
            fft.forward(frameRe, frameIm, 0);
            // Z = FFT(L + iR). With A = Z[f], B = Z[N-f]:
            //   L[f] = (A + conj(B)) / 2
            //   R[f] = (A - conj(B)) / (2i)
            int baseLre = t;
            int baseLim = DIM_F * DIM_T + t;
            int baseRre = 2 * DIM_F * DIM_T + t;
            int baseRim = 3 * DIM_F * DIM_T + t;
            for (int f = 0; f < DIM_F; f++) {
                float ar = frameRe[f], ai = frameIm[f];
                int mf = (f == 0) ? 0 : N_FFT - f;
                float br = frameRe[mf], bi = frameIm[mf];
                int o = f * DIM_T;
                tensor[baseLre + o] = 0.5f * (ar + br);
                tensor[baseLim + o] = 0.5f * (ai - bi);
                tensor[baseRre + o] = 0.5f * (ai + bi);
                tensor[baseRim + o] = 0.5f * (br - ar);
            }
        }
    }

    /**
     * Inverse of stft for the model output tensor.
     * vocal: [2][CHUNK] filled with the separated vocal waveform,
     * already scaled by the compensation factor.
     */
    public void istft(float[] tensor, float[][] vocal) {
        int pad = N_FFT / 2;
        java.util.Arrays.fill(acc0, 0f);
        java.util.Arrays.fill(acc1, 0f);
        for (int t = 0; t < DIM_T; t++) {
            java.util.Arrays.fill(frameRe, 0f);
            java.util.Arrays.fill(frameIm, 0f);
            int baseLre = t;
            int baseLim = DIM_F * DIM_T + t;
            int baseRre = 2 * DIM_F * DIM_T + t;
            int baseRim = 3 * DIM_F * DIM_T + t;
            // Packed spectrum Z = L + iR for the kept bins, and its
            // Hermitian mirror Z[N-f] = conj(L[f]) + i*conj(R[f]).
            // Bins DIM_F..N-DIM_F stay zero, exactly as before.
            for (int f = 0; f < DIM_F; f++) {
                int o = f * DIM_T;
                float lre = tensor[baseLre + o], lim = tensor[baseLim + o];
                float rre = tensor[baseRre + o], rim = tensor[baseRim + o];
                frameRe[f] = lre - rim;
                frameIm[f] = lim + rre;
                if (f > 0) {
                    int mf = N_FFT - f;
                    frameRe[mf] = lre + rim;
                    frameIm[mf] = rre - lim;
                }
            }
            fft.inverse(frameRe, frameIm, 0);
            int start = t * HOP - pad;
            int from = Math.max(0, -start);
            int to = Math.min(N_FFT, CHUNK - start);
            for (int i = from; i < to; i++) {
                int pos = start + i;
                float w = window[i];
                acc0[pos] += frameRe[i] * w;
                acc1[pos] += frameIm[i] * w;
            }
        }
        float[] v0 = vocal[0];
        float[] v1 = vocal[1];
        for (int i = 0; i < CHUNK; i++) {
            float inv = invNorm[i];
            v0[i] = acc0[i] * inv;
            v1[i] = acc1[i] * inv;
        }
    }
}
