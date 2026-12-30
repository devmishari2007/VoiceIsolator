package com.defha.voiceisolator;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Encodes separated/extracted audio to the user's chosen format with
 * MediaCodec + MediaMuxer, using only encoders actually present on the
 * device. WAV is a straight copy. There is no MP3: Android ships no
 * MP3 encoder and we do not bundle a dubious one.
 */
public final class AudioEncoder {
    private AudioEncoder() {}

    public interface Progress {
        void onProgress(float fraction);
        boolean isCancelled();
    }

    /** Mime types of audio encoders present on this device. */
    public static Set<String> encoderMimes() {
        Set<String> mimes = new HashSet<String>();
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    mimes.add(type.toLowerCase(Locale.US));
                }
            }
        } catch (Exception ignored) {
        }
        return mimes;
    }

    /** Encodes a 16-bit stereo WAV file to {@code format}. */
    public static void encodeWav(File wavIn, OutFormats.Format format, int quality,
                                 File out, Progress progress) throws IOException {
        if (OutFormats.WAV.equals(format.id)) {
            copyFile(wavIn, out, progress);
            return;
        }
        WavIo.Info info = WavIo.readInfo(wavIn);
        encode(new WavSource(wavIn, info), info.frames(), format, quality, out, progress);
    }

    /** Encodes raw float32 LE interleaved stereo 44.1 kHz (decoder output). */
    public static void encodeRaw(File rawIn, long frames, OutFormats.Format format,
                                 int quality, File out, Progress progress)
            throws IOException {
        if (OutFormats.WAV.equals(format.id)) {
            RawSource source = new RawSource(rawIn);
            WavIo.Writer writer = new WavIo.Writer(out, Dsp.SAMPLE_RATE, 2);
            try {
                float[] block = new float[8192 * 2];
                long done = 0;
                int n;
                while ((n = source.read(block, 8192)) > 0) {
                    if (progress != null && progress.isCancelled()) {
                        throw new IOException("cancelled");
                    }
                    writer.writeInterleaved(block, n * 2);
                    done += n;
                    if (progress != null && frames > 0) {
                        progress.onProgress(Math.min(1f, (float) done / frames));
                    }
                }
            } finally {
                writer.close();
                source.close();
            }
            return;
        }
        encode(new RawSource(rawIn), frames, format, quality, out, progress);
    }

    // ------------------------------------------------------------- sources
    private interface FloatSource {
        /** Reads up to maxFrames interleaved stereo frames; 0 at end. */
        int read(float[] interleaved, int maxFrames) throws IOException;
        void close();
    }

    private static final class WavSource implements FloatSource {
        private final RandomAccessFile raf;
        private long remaining;

        WavSource(File file, WavIo.Info info) throws IOException {
            raf = new RandomAccessFile(file, "r");
            raf.seek(info.dataOffset);
            remaining = info.frames();
        }

        @Override
        public int read(float[] interleaved, int maxFrames) throws IOException {
            int frames = (int) Math.min(maxFrames, remaining);
            if (frames <= 0) return 0;
            byte[] raw = new byte[frames * 4];
            raf.readFully(raw);
            for (int i = 0; i < frames * 2; i++) {
                int v = (raw[i * 2] & 0xFF) | (raw[i * 2 + 1] << 8);
                interleaved[i] = v / 32768f;
            }
            remaining -= frames;
            return frames;
        }

        @Override public void close() {
            try { raf.close(); } catch (IOException ignored) {}
        }
    }

    private static final class RawSource implements FloatSource {
        private final InputStream in;
        private final ByteBuffer buf = ByteBuffer.allocate(8192 * 2 * 4)
                .order(ByteOrder.LITTLE_ENDIAN);

        RawSource(File file) throws IOException {
            in = new FileInputStream(file);
        }

        @Override
        public int read(float[] interleaved, int maxFrames) throws IOException {
            int want = Math.min(maxFrames, 8192) * 8;
            int got = 0;
            while (got < want) {
                int n = in.read(buf.array(), got, want - got);
                if (n < 0) break;
                got += n;
            }
            int frames = got / 8;
            for (int i = 0; i < frames * 2; i++) {
                interleaved[i] = buf.getFloat(i * 4);
            }
            return frames;
        }

        @Override public void close() {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    // ------------------------------------------------------------- encoding
    private static void encode(FloatSource source, long totalFrames,
                               OutFormats.Format format, int quality,
                               File out, Progress progress) throws IOException {
        int targetRate = OutFormats.encoderSampleRate(format.id);
        MediaCodec codec = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            MediaFormat mf = MediaFormat.createAudioFormat(
                    format.codecMime, targetRate, 2);
            int bitRate = OutFormats.bitRate(format.id, quality);
            if (bitRate > 0) mf.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
            if (OutFormats.MIME_AAC.equals(format.codecMime)) {
                mf.setInteger(MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            }
            mf.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024);
            codec = MediaCodec.createEncoderByType(format.codecMime);
            codec.configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();

            int muxerFormat = OutFormats.M4A.equals(format.id)
                    ? MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                    : MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG;
            muxer = new MediaMuxer(out.getAbsolutePath(), muxerFormat);

            // PCM pipeline: source (44.1k) -> optional resample -> queue
            final ArrayDeque<float[]> queue = new ArrayDeque<float[]>();
            Resampler resampler = null;
            if (targetRate != Dsp.SAMPLE_RATE) {
                resampler = new Resampler(Dsp.SAMPLE_RATE, targetRate,
                        new Resampler.Sink() {
                            @Override
                            public void accept(float[] interleaved, int frames) {
                                float[] copy = new float[frames * 2];
                                System.arraycopy(interleaved, 0, copy, 0, frames * 2);
                                queue.add(copy);
                            }
                        });
            }

            float[] block = new float[8192 * 2];
            float[] pending = null;
            int pendingPos = 0; // frames consumed from pending
            boolean sourceDone = false;
            boolean inputDone = false;
            boolean outputDone = false;
            long framesFed = 0;
            long framesRead = 0;
            int trackIndex = -1;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            while (!outputDone) {
                if (progress != null && progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                // refill queue
                while (!sourceDone && queue.size() < 4 && pending == null) {
                    int n = source.read(block, 8192);
                    if (n <= 0) {
                        sourceDone = true;
                        if (resampler != null) resampler.flush();
                    } else {
                        framesRead += n;
                        if (resampler != null) {
                            resampler.feed(block, n);
                        } else {
                            float[] copy = new float[n * 2];
                            System.arraycopy(block, 0, copy, 0, n * 2);
                            queue.add(copy);
                        }
                    }
                }
                if (pending == null && !queue.isEmpty()) {
                    pending = queue.poll();
                    pendingPos = 0;
                }

                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        inBuf.clear();
                        if (pending == null) {
                            if (sourceDone && queue.isEmpty()) {
                                codec.queueInputBuffer(inIndex, 0, 0,
                                        framesFed * 1000000L / targetRate,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIndex, 0, 0,
                                        framesFed * 1000000L / targetRate, 0);
                            }
                        } else {
                            int capacityFrames = inBuf.capacity() / 4;
                            int avail = pending.length / 2 - pendingPos;
                            int frames = Math.min(capacityFrames, avail);
                            for (int i = 0; i < frames * 2; i++) {
                                float s = pending[pendingPos * 2 + i];
                                int v = Math.round(s * 32767f);
                                if (v > 32767) v = 32767;
                                else if (v < -32768) v = -32768;
                                inBuf.put((byte) (v & 0xFF));
                                inBuf.put((byte) ((v >> 8) & 0xFF));
                            }
                            long pts = framesFed * 1000000L / targetRate;
                            codec.queueInputBuffer(inIndex, 0, frames * 4, pts, 0);
                            framesFed += frames;
                            pendingPos += frames;
                            if (pendingPos >= pending.length / 2) pending = null;
                        }
                    }
                }

                int outIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (muxerStarted) {
                        throw new IOException(Strings.t("تغيّرت صيغة الترميز أثناء العمل."));
                    }
                    trackIndex = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (outIndex >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (info.size > 0 && muxerStarted) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        muxer.writeSampleData(trackIndex, outBuf, info);
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                }
                if (progress != null && totalFrames > 0) {
                    progress.onProgress(Math.min(0.99f,
                            (float) framesRead / totalFrames));
                }
            }
            if (progress != null) progress.onProgress(1f);
        } catch (IOException e) {
            deleteQuietly(out);
            throw e;
        } catch (Exception e) {
            deleteQuietly(out);
            throw new IOException(Strings.t("تعذّر الترميز لصيغة ") + format.ext.toUpperCase(Locale.US)
                    + Strings.t(" على هذا الجهاز: ") + e.getMessage());
        } finally {
            source.close();
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                codec.release();
            }
            if (muxer != null) {
                try { if (muxerStarted) muxer.stop(); } catch (Exception ignored) {}
                muxer.release();
            }
        }
    }

    private static void copyFile(File in, File out, Progress progress)
            throws IOException {
        InputStream src = new FileInputStream(in);
        OutputStream dst = new FileOutputStream(out);
        try {
            byte[] buf = new byte[1 << 16];
            long total = Math.max(1, in.length());
            long done = 0;
            int n;
            while ((n = src.read(buf)) > 0) {
                if (progress != null && progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                dst.write(buf, 0, n);
                done += n;
                if (progress != null) {
                    progress.onProgress(Math.min(1f, (float) done / total));
                }
            }
        } catch (IOException e) {
            deleteQuietly(out);
            throw e;
        } finally {
            src.close();
            dst.close();
        }
    }

    private static void deleteQuietly(File f) {
        //noinspection ResultOfMethodCallIgnored
        if (f != null) f.delete();
    }
}
