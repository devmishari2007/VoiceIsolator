package com.defha.voiceisolator;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Reads any audio (or the audio track of a video) the device supports:
 * probe (duration / codec / has-video), decode to a temporary raw
 * float32 stereo 44.1 kHz file with optional trimming, and remux
 * (copy the original compressed track without re-encoding) when the
 * container allows it. Everything streams, so long files never sit in
 * memory, and files never leave the phone.
 */
public final class AudioDecoder {
    public interface Progress {
        void onProgress(float fraction);
        boolean isCancelled();
    }

    public static final class Result {
        public File rawFile;
        public long frames;
        public long durationMs;
    }

    public static final class Probe {
        public long durationMs;
        public boolean hasVideo;
        public String audioMime;
        public int sampleRate;
        public int channels;
        public int bitRate;
        public int videoWidth;
        public int videoHeight;
        public int videoRotation;
    }

    private static final long MAX_DURATION_MS = 20 * 60 * 1000L;

    private AudioDecoder() {}

    private static IOException unsupported(String detail) {
        return new IOException(Strings.t("هذه الصيغة غير مدعومة على جهازك")
                + (detail != null ? " (" + detail + ")" : "")
                + Strings.t(". الصيغ المدعومة عادة: MP3 وM4A وAAC وWAV وFLAC وOGG وOpus وAMR")
                + Strings.t(" وفيديوهات MP4 وMKV وMOV وWebM و3GP."));
    }

    private static int findAudioTrack(MediaExtractor extractor,
                                      MediaFormat[] formatOut) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat f = extractor.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                formatOut[0] = f;
                return i;
            }
        }
        return -1;
    }

    /** Reads file info without decoding. Call off the UI thread. */
    public static Probe probe(Context context, Uri uri) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            try {
                extractor.setDataSource(context, uri, null);
            } catch (IOException | RuntimeException e) {
                throw unsupported(null);
            }
            Probe probe = new Probe();
            MediaFormat[] formatHolder = new MediaFormat[1];
            int track = findAudioTrack(extractor, formatHolder);
            if (track < 0) {
                throw new IOException(Strings.t("لم يتم العثور على مسار صوتي في هذا الملف."));
            }
            MediaFormat format = formatHolder[0];
            probe.audioMime = format.getString(MediaFormat.KEY_MIME);
            probe.sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
            probe.channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
            probe.bitRate = format.containsKey(MediaFormat.KEY_BIT_RATE)
                    ? format.getInteger(MediaFormat.KEY_BIT_RATE) : 0;
            long durationUs = 0;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    probe.hasVideo = true;
                    if (f.containsKey(MediaFormat.KEY_WIDTH)) {
                        probe.videoWidth = f.getInteger(MediaFormat.KEY_WIDTH);
                    }
                    if (f.containsKey(MediaFormat.KEY_HEIGHT)) {
                        probe.videoHeight = f.getInteger(MediaFormat.KEY_HEIGHT);
                    }
                    if (f.containsKey("rotation-degrees")) {
                        probe.videoRotation = f.getInteger("rotation-degrees");
                    }
                }
                if (f.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = Math.max(durationUs,
                            f.getLong(MediaFormat.KEY_DURATION));
                }
            }
            probe.durationMs = durationUs / 1000;
            if (probe.durationMs <= 0
                    || (probe.hasVideo && probe.videoWidth <= 0)) {
                // Some containers hide duration/size from the extractor;
                // the retriever usually knows them.
                MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(context, uri);
                    if (probe.durationMs <= 0) {
                        String d = retriever.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_DURATION);
                        if (d != null) probe.durationMs = Long.parseLong(d);
                    }
                    if (probe.hasVideo && probe.videoWidth <= 0) {
                        String w = retriever.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
                        String h = retriever.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
                        String r = retriever.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                        if (w != null) probe.videoWidth = Integer.parseInt(w);
                        if (h != null) probe.videoHeight = Integer.parseInt(h);
                        if (r != null) probe.videoRotation = Integer.parseInt(r);
                    }
                } catch (RuntimeException ignored) {
                } finally {
                    try { retriever.release(); } catch (Exception ignored) {}
                }
            }
            return probe;
        } finally {
            extractor.release();
        }
    }

    /**
     * Whether the original compressed track can be copied as-is into the
     * chosen output format (no re-encode, no quality loss).
     */
    public static boolean canRemux(String audioMime, String formatId) {
        if (audioMime == null) return false;
        if (OutFormats.M4A.equals(formatId)) {
            return OutFormats.MIME_AAC.equals(audioMime);
        }
        if (OutFormats.OGG_OPUS.equals(formatId)) {
            return Build.VERSION.SDK_INT >= 29
                    && OutFormats.MIME_OPUS.equals(audioMime);
        }
        if (OutFormats.FLAC.equals(formatId)) {
            return Build.VERSION.SDK_INT >= 29
                    && OutFormats.MIME_FLAC.equals(audioMime);
        }
        return false;
    }

    /**
     * Copies the compressed audio track into a new container without
     * re-encoding. Only for the full file (trimming goes through decode).
     */
    public static void remux(Context context, Uri uri, String formatId,
                             File out, Progress progress) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            try {
                extractor.setDataSource(context, uri, null);
            } catch (IOException | RuntimeException e) {
                throw unsupported(null);
            }
            MediaFormat[] formatHolder = new MediaFormat[1];
            int track = findAudioTrack(extractor, formatHolder);
            if (track < 0) throw new IOException(Strings.t("لم يتم العثور على مسار صوتي في هذا الملف."));
            MediaFormat format = formatHolder[0];
            if (!canRemux(format.getString(MediaFormat.KEY_MIME), formatId)) {
                throw new IOException(Strings.t("النسخ المباشر غير متاح لهذه الصيغة"));
            }
            extractor.selectTrack(track);
            long durationUs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? format.getLong(MediaFormat.KEY_DURATION) : 0;
            int muxerFormat = OutFormats.M4A.equals(formatId)
                    ? MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                    : MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG;
            muxer = new MediaMuxer(out.getAbsolutePath(), muxerFormat);
            int muxerTrack = muxer.addTrack(format);
            muxer.start();
            muxerStarted = true;

            ByteBuffer buffer = ByteBuffer.allocate(256 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long firstPts = -1;
            while (true) {
                if (progress.isCancelled()) throw new IOException("cancelled");
                int size = extractor.readSampleData(buffer, 0);
                if (size < 0) break;
                long pts = extractor.getSampleTime();
                if (firstPts < 0) firstPts = pts;
                info.offset = 0;
                info.size = size;
                info.presentationTimeUs = Math.max(0, pts - firstPts);
                info.flags = (extractor.getSampleFlags()
                        & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(muxerTrack, buffer, info);
                if (durationUs > 0) {
                    progress.onProgress(Math.min(1f, (float) pts / durationUs));
                }
                extractor.advance();
            }
            progress.onProgress(1f);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw e;
        } catch (RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw new IOException(Strings.t("تعذّر نسخ الصوت الأصلي: ") + e.getMessage());
        } finally {
            extractor.release();
            if (muxer != null) {
                try { if (muxerStarted) muxer.stop(); } catch (Exception ignored) {}
                muxer.release();
            }
        }
    }

    public static Result decode(Context context, Uri uri, File rawOut,
                                Progress progress) throws IOException {
        return decode(context, uri, rawOut, 0, Long.MAX_VALUE, progress);
    }

    /**
     * Decodes [startMs, endMs) to raw float32 stereo 44.1 kHz.
     * endMs may be Long.MAX_VALUE for "to the end".
     */
    public static Result decode(Context context, Uri uri, File rawOut,
                                long startMs, long endMs,
                                Progress progress) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        FileOutputStream fileOut = null;
        try {
            try {
                extractor.setDataSource(context, uri, null);
            } catch (IOException | RuntimeException e) {
                throw unsupported(null);
            }
            MediaFormat[] formatHolder = new MediaFormat[1];
            int track = findAudioTrack(extractor, formatHolder);
            if (track < 0) {
                throw new IOException(Strings.t("لم يتم العثور على مسار صوتي في هذا الملف."));
            }
            MediaFormat format = formatHolder[0];
            extractor.selectTrack(track);
            long durationUs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? format.getLong(MediaFormat.KEY_DURATION) : 0;
            long startUs = Math.max(0, startMs) * 1000L;
            long endUs = endMs == Long.MAX_VALUE ? Long.MAX_VALUE : endMs * 1000L;
            long wantedUs = (endUs == Long.MAX_VALUE
                    ? durationUs : Math.min(endUs, durationUs)) - startUs;
            if (durationUs > 0 && wantedUs > MAX_DURATION_MS * 1000L) {
                throw new IOException(Strings.t("المقطع أطول من 20 دقيقة. قصّه من شاشة التجهيز وحاول من جديد."));
            }
            if (startUs > 0) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            }
            String mime = format.getString(MediaFormat.KEY_MIME);
            try {
                codec = MediaCodec.createDecoderByType(mime);
            } catch (IOException | RuntimeException e) {
                throw unsupported(mime);
            }
            try {
                codec.configure(format, null, null, 0);
                codec.start();
            } catch (RuntimeException e) {
                throw unsupported(mime);
            }

            fileOut = new FileOutputStream(rawOut);
            final FileOutputStream sink = fileOut;
            final long[] framesWritten = {0};
            final ByteBuffer writeBuf = ByteBuffer.allocate(8192 * 2 * 4)
                    .order(ByteOrder.LITTLE_ENDIAN);
            Resampler.Sink resampleSink = new Resampler.Sink() {
                @Override
                public void accept(float[] interleaved, int frames) {
                    try {
                        int i = 0;
                        while (i < frames) {
                            int chunk = Math.min(frames - i, 8192);
                            writeBuf.clear();
                            for (int j = 0; j < chunk * 2; j++) {
                                writeBuf.putFloat(interleaved[i * 2 + j]);
                            }
                            sink.write(writeBuf.array(), 0, chunk * 2 * 4);
                            i += chunk;
                        }
                        framesWritten[0] += frames;
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            };

            Resampler resampler = null;
            int curRate = -1, curChannels = -1, curEncoding = 2;
            float[] stereo = new float[16384 * 2];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            while (!outputDone) {
                if (progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        long sampleTime = extractor.getSampleTime();
                        int size = sampleTime < 0 ? -1
                                : extractor.readSampleData(inBuf, 0);
                        if (size < 0 || sampleTime >= endUs) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size,
                                    sampleTime, 0);
                            extractor.advance();
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    curRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    curChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    curEncoding = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
                    if (resampler != null) resampler.flush();
                    resampler = new Resampler(curRate, Dsp.SAMPLE_RATE, resampleSink);
                } else if (outIndex >= 0) {
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                    if (info.size > 0 && info.presentationTimeUs < endUs) {
                        if (resampler == null) {
                            curRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            curChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                            resampler = new Resampler(curRate, Dsp.SAMPLE_RATE, resampleSink);
                        }
                        ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        int frames = convertToStereo(outBuf, curChannels,
                                curEncoding, stereo);
                        // Drop audio before the requested start (seek lands
                        // on the closest sync sample, which may be early).
                        if (startUs > 0 && info.presentationTimeUs < startUs
                                && curRate > 0) {
                            long skipUs = startUs - info.presentationTimeUs;
                            int skipFrames = (int) Math.min(frames,
                                    skipUs * curRate / 1000000L);
                            if (skipFrames > 0) {
                                System.arraycopy(stereo, skipFrames * 2, stereo, 0,
                                        (frames - skipFrames) * 2);
                                frames -= skipFrames;
                            }
                        }
                        if (frames > 0) resampler.feed(stereo, frames);
                        if (durationUs > 0) {
                            float span = Math.max(1f,
                                    (float) (Math.min(endUs, durationUs) - startUs));
                            progress.onProgress(Math.min(1f, Math.max(0f,
                                    (info.presentationTimeUs - startUs) / span)));
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                }
            }
            if (resampler != null) resampler.flush();
            fileOut.flush();

            Result result = new Result();
            result.rawFile = rawOut;
            result.frames = framesWritten[0];
            result.durationMs = result.frames * 1000L / Dsp.SAMPLE_RATE;
            if (result.frames < Dsp.SAMPLE_RATE / 2) {
                throw new IOException(Strings.t("الصوت قصير جدًا أو تعذّرت قراءته."));
            }
            return result;
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IOException) throw (IOException) e.getCause();
            throw new IOException(Strings.t("تعذّر فك ترميز الملف: ") + e.getMessage());
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                codec.release();
            }
            extractor.release();
            if (fileOut != null) {
                try { fileOut.close(); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Streams the whole audio track through the decoder and folds it
     * into waveform peaks for the trim timeline. Memory stays bounded
     * (one block at a time); returns null when cancelled. Call off the
     * UI thread. Duration must be known (from {@link #probe}).
     */
    public static float[] computePeaks(Context context, Uri uri, int buckets,
                                       long durationMs, Progress progress)
            throws IOException {
        if (durationMs <= 0) return null;
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            try {
                extractor.setDataSource(context, uri, null);
            } catch (IOException | RuntimeException e) {
                throw unsupported(null);
            }
            MediaFormat[] formatHolder = new MediaFormat[1];
            int track = findAudioTrack(extractor, formatHolder);
            if (track < 0) throw new IOException(Strings.t("لم يتم العثور على مسار صوتي في هذا الملف."));
            MediaFormat format = formatHolder[0];
            extractor.selectTrack(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            try {
                codec = MediaCodec.createDecoderByType(mime);
                codec.configure(format, null, null, 0);
                codec.start();
            } catch (IOException | RuntimeException e) {
                throw unsupported(mime);
            }
            WavePeaks peaks = new WavePeaks(buckets, durationMs);
            int curRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int curChannels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            int curEncoding = 2;
            float[] stereo = new float[16384 * 2];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            while (!outputDone) {
                if (progress != null && progress.isCancelled()) return null;
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10000);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        long sampleTime = extractor.getSampleTime();
                        int size = sampleTime < 0 ? -1
                                : extractor.readSampleData(inBuf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, sampleTime, 0);
                            extractor.advance();
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    curRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    curChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    curEncoding = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : 2;
                } else if (outIndex >= 0) {
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                    if (info.size > 0) {
                        ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        int frames = convertToStereo(outBuf, curChannels,
                                curEncoding, stereo);
                        peaks.addBlock(info.presentationTimeUs / 1000, stereo,
                                frames, curRate);
                        if (progress != null) {
                            progress.onProgress(Math.min(1f,
                                    info.presentationTimeUs / 1000f / durationMs));
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                }
            }
            return peaks.normalized();
        } catch (RuntimeException e) {
            throw new IOException(Strings.t("تعذّر قراءة الموجة الصوتية: ") + e.getMessage());
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                codec.release();
            }
            extractor.release();
        }
    }

    /** Converts one decoded PCM block to interleaved stereo float. */
    static int convertToStereo(ByteBuffer buf, int channels,
                                       int encoding, float[] stereo)
            throws IOException {
        buf.order(ByteOrder.LITTLE_ENDIAN);
        int bytesPerSample;
        switch (encoding) {
            case 2: bytesPerSample = 2; break;  // PCM 16-bit
            case 3: bytesPerSample = 1; break;  // PCM 8-bit
            case 4: bytesPerSample = 4; break;  // PCM float
            case 21: bytesPerSample = 3; break; // PCM 24-bit packed
            case 22: bytesPerSample = 4; break; // PCM 32-bit
            default:
                throw new IOException(Strings.t("صيغة الصوت الداخلية غير مدعومة (") + encoding + ")");
        }
        int frames = buf.remaining() / (bytesPerSample * Math.max(1, channels));
        if (frames * 2 > stereo.length) {
            throw new IOException(Strings.t("كتلة صوت أكبر من المتوقع"));
        }
        for (int i = 0; i < frames; i++) {
            float l, r;
            if (channels == 1) {
                l = r = readSample(buf, encoding);
            } else {
                l = readSample(buf, encoding);
                r = readSample(buf, encoding);
                for (int ch = 2; ch < channels; ch++) {
                    float extra = readSample(buf, encoding);
                    if (ch == 2) { // center channel folds into both sides
                        l += extra * 0.5f;
                        r += extra * 0.5f;
                    }
                }
            }
            stereo[i * 2] = clamp(l);
            stereo[i * 2 + 1] = clamp(r);
        }
        return frames;
    }

    private static float readSample(ByteBuffer buf, int encoding) {
        switch (encoding) {
            case 2: return buf.getShort() / 32768f;
            case 3: return ((buf.get() & 0xFF) - 128) / 128f;
            case 4: return buf.getFloat();
            case 21: { // 24-bit little-endian packed
                int v = (buf.get() & 0xFF) | ((buf.get() & 0xFF) << 8)
                        | (buf.get() << 16);
                return v / 8388608f;
            }
            case 22: return buf.getInt() / 2147483648f;
            default: return 0f;
        }
    }

    private static float clamp(float v) {
        if (v > 1f) return 1f;
        if (v < -1f) return -1f;
        if (Float.isNaN(v)) return 0f;
        return v;
    }
}
