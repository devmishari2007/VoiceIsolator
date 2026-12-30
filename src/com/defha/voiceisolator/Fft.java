package com.defha.voiceisolator;

/**
 * Mixed-radix Cooley-Tukey FFT for a fixed size N, written from scratch.
 * Works for any N (prime factors of any size), fast for N = 7680 = 2^9*3*5
 * which is the MDX-Net STFT size. In-place, float arithmetic.
 *
 * Iterative decimation-in-time: the input is permuted once by a
 * precomputed mixed-radix digit reversal, then every butterfly stage
 * works on contiguous blocks, so the hot loops stay cache-friendly on
 * phone CPUs (the previous recursive strided version jumped around
 * memory). All tables (roots, permutation, stage plan) are computed
 * once in the constructor; a transform allocates nothing.
 */
public final class Fft {
    private final int n;
    private final float[] rootsRe; // exp(-2*pi*i*e/N)
    private final float[] rootsIm;
    private final int[] rev;       // digit-reversal permutation
    private final int[] radices;   // stage radices, product == n
    private final float[] tmpRe;
    private final float[] tmpIm;
    private final float[] valsRe;
    private final float[] valsIm;

    public Fft(int n) {
        if (n < 1) throw new IllegalArgumentException("n");
        this.n = n;
        rootsRe = new float[n];
        rootsIm = new float[n];
        for (int e = 0; e < n; e++) {
            double a = -2.0 * Math.PI * e / n;
            rootsRe[e] = (float) Math.cos(a);
            rootsIm[e] = (float) Math.sin(a);
        }
        // Factorize: small radices first (2s, then 3, 5, ...).
        int[] tmp = new int[32];
        int count = 0;
        int rest = n;
        while (rest > 1) {
            int p = smallestPrimeFactor(rest);
            tmp[count++] = p;
            rest /= p;
        }
        radices = new int[count];
        System.arraycopy(tmp, 0, radices, 0, count);
        // Mixed-radix digit reversal matching the stage order below:
        // index digits are taken least-significant first with radices
        // [p0, p1, ...] and written back most-significant first.
        rev = new int[n];
        for (int i = 0; i < n; i++) {
            int x = i;
            int r = 0;
            for (int s = 0; s < count; s++) {
                int p = radices[s];
                r = r * p + (x % p);
                x /= p;
            }
            rev[i] = r;
        }
        tmpRe = new float[n];
        tmpIm = new float[n];
        int maxP = Math.max(16, largestPrimeFactor(n));
        valsRe = new float[maxP];
        valsIm = new float[maxP];
    }

    public int size() { return n; }

    /** Forward transform, in place, arrays hold N samples starting at off. */
    public void forward(float[] re, float[] im, int off) {
        transform(re, im, off, false);
    }

    /** Inverse transform (includes 1/N scaling), in place. */
    public void inverse(float[] re, float[] im, int off) {
        transform(re, im, off, true);
        float s = 1.0f / n;
        for (int i = 0; i < n; i++) {
            re[off + i] *= s;
            im[off + i] *= s;
        }
    }

    private void transform(float[] re, float[] im, int off, boolean inverse) {
        if (n == 1) return;
        // Permute into the scratch buffers, then run stages in place
        // there and copy back. (Permuting via scratch avoids cycle
        // chasing and keeps every stage contiguous.)
        for (int i = 0; i < n; i++) {
            int src = off + rev[i];
            tmpRe[i] = re[src];
            tmpIm[i] = im[src];
        }
        int m = 1; // sub-transform size before this stage
        for (int s = 0; s < radices.length; s++) {
            int p = radices[s];
            int block = m * p;
            int step = n / block;      // W_block^e = W_N^(e*step)
            int pStep = n / p;         // W_p^e = W_N^(e*pStep)
            for (int base = 0; base < n; base += block) {
                if (p == 2) {
                    for (int j = 0; j < m; j++) {
                        int i0 = base + j;
                        int i1 = i0 + m;
                        float ar = tmpRe[i0], ai = tmpIm[i0];
                        float br = tmpRe[i1], bi = tmpIm[i1];
                        if (j != 0) {
                            int e = j * step;
                            float wr = rootsRe[e];
                            float wi = inverse ? -rootsIm[e] : rootsIm[e];
                            float tr = br * wr - bi * wi;
                            bi = br * wi + bi * wr;
                            br = tr;
                        }
                        tmpRe[i0] = ar + br;
                        tmpIm[i0] = ai + bi;
                        tmpRe[i1] = ar - br;
                        tmpIm[i1] = ai - bi;
                    }
                } else {
                    for (int j = 0; j < m; j++) {
                        for (int k = 0; k < p; k++) {
                            int idx = base + j + k * m;
                            float vr = tmpRe[idx], vi = tmpIm[idx];
                            if (k != 0 && j != 0) {
                                int e = k * j * step;
                                float wr = rootsRe[e];
                                float wi = inverse ? -rootsIm[e] : rootsIm[e];
                                float tr = vr * wr - vi * wi;
                                vi = vr * wi + vi * wr;
                                vr = tr;
                            }
                            valsRe[k] = vr;
                            valsIm[k] = vi;
                        }
                        for (int t = 0; t < p; t++) {
                            float sr = 0f, si = 0f;
                            int e = 0;
                            int eStep = t * pStep;
                            for (int k = 0; k < p; k++) {
                                float wr = rootsRe[e];
                                float wi = inverse ? -rootsIm[e] : rootsIm[e];
                                sr += valsRe[k] * wr - valsIm[k] * wi;
                                si += valsRe[k] * wi + valsIm[k] * wr;
                                e += eStep;
                                if (e >= n) e -= n;
                            }
                            int idx = base + j + t * m;
                            tmpRe[idx] = sr;
                            tmpIm[idx] = si;
                        }
                    }
                }
            }
            m = block;
        }
        System.arraycopy(tmpRe, 0, re, off, n);
        System.arraycopy(tmpIm, 0, im, off, n);
    }

    static int smallestPrimeFactor(int x) {
        if ((x & 1) == 0) return 2;
        for (int f = 3; (long) f * f <= x; f += 2) {
            if (x % f == 0) return f;
        }
        return x;
    }

    static int largestPrimeFactor(int x) {
        int best = 1;
        int v = x;
        while (v > 1) {
            int p = smallestPrimeFactor(v);
            best = Math.max(best, p);
            v /= p;
        }
        return best;
    }
}
