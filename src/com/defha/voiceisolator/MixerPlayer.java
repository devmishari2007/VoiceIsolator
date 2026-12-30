package com.defha.voiceisolator;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * One synchronized player mixing the vocal and instrumental WAV files
 * live, with independent gains. Only one audio stream exists at any
 * moment; release() stops it immediately when leaving the screen.
 */
public final class MixerPlayer {
    public interface Listener {
        void onPosition(long frame, long totalFrames);
        void onCompleted();
    }

    private static final int BLOCK_FRAMES = 4096;

    private final File vocalFile;
    private final File instrFile;
    private final Listener listener;
    private long totalFrames;
    private long dataOffset;

    private volatile boolean playing;
    private volatile boolean released;
    private volatile float vocalGain = 1f;
    private volatile float instrGain = 1f;
    // v1.9: live echo/reverb on the voice, hold-to-compare the
    // original, preview speed, and short-clip fade envelope.
    private volatile int fxEcho;
    private volatile int fxReverb;
    private volatile boolean compareOriginal;
    private volatile float speed = 1f;
    private volatile long clipStartFrame = -1;
    private volatile long clipEndFrame = -1;
    private volatile long fadeInFrames;
    private volatile long fadeOutFrames;
    private volatile long seekRequest = -1;
    private volatile long positionFrame;
    private Thread thread;
    private AudioTrack track;

    public MixerPlayer(File vocalFile, File instrFile, Listener listener)
            throws IOException {
        this.vocalFile = vocalFile;
        this.instrFile = instrFile;
        this.listener = listener;
        WavIo.Info info = WavIo.readInfo(vocalFile);
        this.totalFrames = info.frames();
        this.dataOffset = info.dataOffset;
    }

    public long totalFrames() { return totalFrames; }
    public long positionFrame() { return positionFrame; }
    public boolean isPlaying() { return playing; }

    public void setGains(float vocal, float instr) {
        vocalGain = vocal;
        instrGain = instr;
    }

    public void setFx(int echo, int reverb) {
        fxEcho = echo;
        fxReverb = reverb;
    }

    /** While true the untouched original (voice+music) is heard. */
    public void setCompareOriginal(boolean compare) {
        compareOriginal = compare;
    }

    /** Preview speed 0.75 / 1 / 1.25; never affects saving. */
    public void setSpeed(float value) {
        speed = Math.max(0.5f, Math.min(1.5f, value));
    }

    public float speed() { return speed; }

    /**
     * Short-clip range with fade in/out (frames). Playback stops
     * at the clip end; the envelope is heard live and matches the
     * saved clip.
     */
    public void setClipRange(long startFrame, long endFrame,
                             long fadeIn, long fadeOut) {
        clipStartFrame = startFrame;
        clipEndFrame = endFrame;
        fadeInFrames = Math.max(0, fadeIn);
        fadeOutFrames = Math.max(0, fadeOut);
    }

    public void clearClipRange() {
        clipStartFrame = -1;
        clipEndFrame = -1;
        fadeInFrames = 0;
        fadeOutFrames = 0;
    }

    /** Fade envelope factor at a source frame (see ClipPlan). */
    public static float fadeFactor(long frame, long clipStart,
                                   long clipEnd, long fadeIn,
                                   long fadeOut) {
        return ClipPlan.fadeFactor(frame, clipStart, clipEnd,
                fadeIn, fadeOut);
    }

    public void play() {
        if (released || playing) return;
        if (positionFrame >= totalFrames) positionFrame = 0;
        playing = true;
        thread = new Thread(new Runnable() {
            @Override public void run() { playLoop(); }
        }, "mixer-player");
        thread.start();
    }

    public void pause() {
        playing = false;
        AudioTrack t = track;
        if (t != null) {
            try { t.pause(); t.flush(); } catch (Exception ignored) {}
        }
    }

    public void seekTo(long frame) {
        long clamped = Math.max(0, Math.min(totalFrames, frame));
        if (playing) {
            seekRequest = clamped;
        } else {
            positionFrame = clamped;
            listener.onPosition(positionFrame, totalFrames);
        }
    }

    public void release() {
        released = true;
        playing = false;
        AudioTrack t = track;
        if (t != null) {
            try { t.pause(); t.flush(); t.stop(); } catch (Exception ignored) {}
            t.release();
            track = null;
        }
        Thread th = thread;
        if (th != null) {
            try { th.join(500); } catch (InterruptedException ignored) {}
            thread = null;
        }
    }

    private void playLoop() {
        RandomAccessFile vocalRaf = null;
        RandomAccessFile instrRaf = null;
        try {
            int minBuf = AudioTrack.getMinBufferSize(Dsp.SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(Dsp.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build())
                    .setBufferSizeInBytes(Math.max(minBuf, BLOCK_FRAMES * 4 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            vocalRaf = new RandomAccessFile(vocalFile, "r");
            instrRaf = new RandomAccessFile(instrFile, "r");
            track.play();

            int maxSrc = BLOCK_FRAMES * 2;
            float[] vocalSrc = new float[maxSrc * 2];
            float[] instrSrc = new float[maxSrc * 2];
            float[] vocalBuf = new float[BLOCK_FRAMES * 2];
            float[] instrBuf = new float[BLOCK_FRAMES * 2];
            byte[] raw = new byte[maxSrc * 4];
            byte[] pcm = new byte[BLOCK_FRAMES * 4];
            float prevVocalGain = vocalGain;
            float prevInstrGain = instrGain;
            long pos = positionFrame;
            seekFiles(vocalRaf, instrRaf, pos);
            Fx.Processor fx = new Fx.Processor(fxEcho, fxReverb,
                    Dsp.SAMPLE_RATE);

            while (playing && !released) {
                long seek = seekRequest;
                if (seek >= 0) {
                    seekRequest = -1;
                    pos = seek;
                    seekFiles(vocalRaf, instrRaf, pos);
                    fx.reset();
                    try { track.pause(); track.flush(); track.play(); }
                    catch (Exception ignored) {}
                }
                long limit = totalFrames;
                if (clipEndFrame > 0) {
                    limit = Math.min(limit, clipEndFrame);
                }
                if (pos >= limit) break;
                float sp = speed;
                int srcWant = (int) Math.ceil(BLOCK_FRAMES * sp) + 2;
                int srcFrames = (int) Math.min(srcWant, limit - pos);
                readFrames(vocalRaf, raw, vocalSrc, srcFrames);
                readFrames(instrRaf, raw, instrSrc, srcFrames);
                int outFrames = sp == 1f
                        ? Math.min(BLOCK_FRAMES, srcFrames)
                        : Math.min(BLOCK_FRAMES,
                                (int) (srcFrames / sp));
                if (outFrames <= 0) break;
                resample(vocalSrc, srcFrames, vocalBuf, outFrames, sp);
                resample(instrSrc, srcFrames, instrBuf, outFrames, sp);
                boolean compare = compareOriginal;
                if (!compare && (fxEcho > 0 || fxReverb > 0)) {
                    fx.setAmounts(fxEcho, fxReverb);
                    fx.process(vocalBuf, outFrames);
                }
                if (clipStartFrame >= 0) {
                    for (int i = 0; i < outFrames; i++) {
                        long frame = pos + (long) (i * sp);
                        float f = fadeFactor(frame, clipStartFrame,
                                clipEndFrame, fadeInFrames,
                                fadeOutFrames);
                        if (f < 1f) {
                            vocalBuf[i * 2] *= f;
                            vocalBuf[i * 2 + 1] *= f;
                            instrBuf[i * 2] *= f;
                            instrBuf[i * 2 + 1] *= f;
                        }
                    }
                }
                float gv = compare ? 1f : vocalGain;
                float gi = compare ? 1f : instrGain;
                MixMath.mixToPcm16(vocalBuf, instrBuf, outFrames,
                        prevVocalGain, gv, prevInstrGain, gi, pcm);
                prevVocalGain = gv;
                prevInstrGain = gi;
                int written = track.write(pcm, 0, outFrames * 4);
                if (written < 0) break;
                // The files already advanced srcFrames; when speed
                // is not 1 the consumed source span is outFrames*sp,
                // so re-seek to the exact consumed position.
                long consumed = Math.round(outFrames * sp);
                if (consumed != srcFrames) {
                    pos += consumed;
                    if (pos < limit) seekFiles(vocalRaf, instrRaf, pos);
                } else {
                    pos += srcFrames;
                }
                positionFrame = pos;
                listener.onPosition(pos, totalFrames);
            }
            boolean completed = playing && !released && (pos >= totalFrames
                    || (clipEndFrame > 0 && pos >= clipEndFrame));
            playing = false;
            if (completed) {
                positionFrame = clipEndFrame > 0
                        && pos < totalFrames ? pos : totalFrames;
                listener.onCompleted();
            }
        } catch (Exception ignored) {
            playing = false;
        } finally {
            if (vocalRaf != null) try { vocalRaf.close(); } catch (IOException ignored) {}
            if (instrRaf != null) try { instrRaf.close(); } catch (IOException ignored) {}
            AudioTrack t = track;
            if (t != null && !released) {
                try { t.stop(); } catch (Exception ignored) {}
                t.release();
                if (track == t) track = null;
            }
        }
    }

    /** Linear-interpolation resample for preview speed. */
    static void resample(float[] src, int srcFrames, float[] out,
                         int outFrames, float speed) {
        if (speed == 1f) {
            System.arraycopy(src, 0, out, 0,
                    Math.min(srcFrames, outFrames) * 2);
            return;
        }
        for (int i = 0; i < outFrames; i++) {
            double at = i * speed;
            int idx = (int) at;
            float frac = (float) (at - idx);
            int next = Math.min(idx + 1, srcFrames - 1);
            idx = Math.min(idx, srcFrames - 1);
            for (int ch = 0; ch < 2; ch++) {
                float a = src[idx * 2 + ch];
                float b = src[next * 2 + ch];
                out[i * 2 + ch] = a + (b - a) * frac;
            }
        }
    }

    private void seekFiles(RandomAccessFile a, RandomAccessFile b, long frame)
            throws IOException {
        long offset = dataOffset + frame * 4L;
        a.seek(offset);
        b.seek(offset);
    }

    private void readFrames(RandomAccessFile raf, byte[] raw, float[] out,
                            int frames) throws IOException {
        int bytes = frames * 4;
        int read = 0;
        while (read < bytes) {
            int n = raf.read(raw, read, bytes - read);
            if (n < 0) break;
            read += n;
        }
        for (int i = 0; i < frames * 2; i++) {
            int v = (raw[i * 2] & 0xFF) | (raw[i * 2 + 1] << 8);
            out[i] = v / 32768f;
        }
        for (int i = read / 2; i < frames * 2; i++) out[i] = 0f;
    }
}
