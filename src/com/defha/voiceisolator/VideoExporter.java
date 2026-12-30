package com.defha.voiceisolator;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Exports a video with separated audio: the picture track is
 * copied sample-for-sample without re-encoding (same dimensions,
 * frame rate and rotation), and the chosen audio (vocals, music,
 * or the current mix) is encoded as AAC and muxed in. The trim
 * range chosen before separation is honored: video starts at the
 * keyframe at or before the trim start and timestamps are
 * rebased so picture and audio begin together.
 *
 * If the video codec cannot live in an MP4 container, export
 * fails with a clear message and the audio result is untouched —
 * never a broken file and never a silent re-encode.
 */
public final class VideoExporter {
    public interface Progress {
        void onProgress(float fraction);
        boolean isCancelled();
    }

    private VideoExporter() {}

    /**
     * @param sourceUri   original video
     * @param audioWav    mixed/chosen audio as stereo WAV
     * @param trimStartMs trim start in the source
     * @param trimEndMs   trim end in the source (0 = to the end)
     * @param outMp4      destination file
     */
    public static void export(Context context, Uri sourceUri,
                              File audioWav, long trimStartMs,
                              long trimEndMs, File outMp4,
                              Progress progress) throws IOException {
        // 1) Encode the audio to AAC in a temporary MP4 container.
        File tempAudio = new File(outMp4.getParentFile(),
                outMp4.getName() + ".audio.tmp");
        try {
            AudioEncoder.encodeWav(audioWav, OutFormats.FORMAT_M4A,
                    OutFormats.QUALITY_HIGH, tempAudio,
                    new AudioEncoder.Progress() {
                        @Override public void onProgress(float f) {
                            progress.onProgress(f * 0.35f);
                        }
                        @Override public boolean isCancelled() {
                            return progress.isCancelled();
                        }
                    });
            if (progress.isCancelled()) {
                throw new IOException("cancelled");
            }
            mux(context, sourceUri, tempAudio, trimStartMs, trimEndMs,
                    outMp4, progress);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            outMp4.delete();
            throw e;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tempAudio.delete();
        }
    }

    private static void mux(Context context, Uri sourceUri,
                            File audioFile, long trimStartMs,
                            long trimEndMs, File outMp4,
                            Progress progress) throws IOException {
        MediaExtractor videoExtractor = new MediaExtractor();
        MediaExtractor audioExtractor = new MediaExtractor();
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            try {
                videoExtractor.setDataSource(context, sourceUri, null);
            } catch (IOException | RuntimeException e) {
                throw new IOException(Strings.t(
                        "تعذّرت قراءة ملف الفيديو الأصلي. ربما نُقل أو حُذف؛ اختره من جديد لتصدير الفيديو."));
            }
            int videoTrack = -1;
            MediaFormat videoFormat = null;
            int rotation = 0;
            long videoDurationUs = 0;
            for (int i = 0; i < videoExtractor.getTrackCount(); i++) {
                MediaFormat f = videoExtractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")
                        && videoTrack < 0) {
                    videoTrack = i;
                    videoFormat = f;
                    if (f.containsKey("rotation-degrees")) {
                        rotation = f.getInteger("rotation-degrees");
                    }
                    if (f.containsKey(MediaFormat.KEY_DURATION)) {
                        videoDurationUs = f.getLong(
                                MediaFormat.KEY_DURATION);
                    }
                }
            }
            if (videoTrack < 0 || videoFormat == null) {
                throw new IOException(Strings.t(
                        "لا يحتوي الملف الأصلي على مسار فيديو، فلا يمكن تصدير فيديو منه."));
            }
            String videoMime = videoFormat.getString(MediaFormat.KEY_MIME);
            if (!VideoExportPlan.canCopyIntoMp4(videoMime)) {
                throw new IOException(Strings.t(
                        "صيغة الفيديو هذه لا يمكن نسخها إلى MP4 دون إعادة ترميز، فتوقف التصدير حفاظًا على الجودة. يمكنك حفظ الصوت وحده من شاشة النتيجة."));
            }
            audioExtractor.setDataSource(audioFile.getAbsolutePath());
            int audioTrack = -1;
            MediaFormat audioFormat = null;
            for (int i = 0; i < audioExtractor.getTrackCount(); i++) {
                MediaFormat f = audioExtractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i;
                    audioFormat = f;
                    break;
                }
            }
            if (audioTrack < 0 || audioFormat == null) {
                throw new IOException(Strings.t(
                        "تعذّر تجهيز صوت الفيديو المصدّر."));
            }

            videoExtractor.selectTrack(videoTrack);
            audioExtractor.selectTrack(audioTrack);
            long startUs = Math.max(0, trimStartMs) * 1000L;
            if (startUs > 0) {
                // Land on the keyframe at or before the trim start
                // so decoding can begin immediately.
                videoExtractor.seekTo(startUs,
                        MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            }

            muxer = new MediaMuxer(outMp4.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (rotation != 0) {
                muxer.setOrientationHint(rotation);
            }
            int outVideo = muxer.addTrack(videoFormat);
            int outAudio = muxer.addTrack(audioFormat);
            muxer.start();
            muxerStarted = true;

            ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long spanUs = videoDurationUs > 0
                    ? Math.max(1, (trimEndMs > 0
                            ? trimEndMs * 1000L : videoDurationUs)
                            - startUs)
                    : 0;

            // Interleave by presentation time so players stay in sync.
            long nextVideoPts = peekPts(videoExtractor);
            long nextAudioPts = peekPts(audioExtractor);
            while (nextVideoPts >= 0 || nextAudioPts >= 0) {
                if (progress.isCancelled()) {
                    throw new IOException("cancelled");
                }
                boolean writeVideo;
                if (nextVideoPts < 0) {
                    writeVideo = false;
                } else if (nextAudioPts < 0) {
                    writeVideo = true;
                } else {
                    long videoOut = VideoExportPlan.outputPtsUs(
                            nextVideoPts, trimStartMs);
                    writeVideo = videoOut <= nextAudioPts;
                }
                if (writeVideo) {
                    if (trimEndMs > 0
                            && nextVideoPts >= trimEndMs * 1000L) {
                        // Past the trim end: stop copying picture.
                        nextVideoPts = -1;
                        continue;
                    }
                    int size = readSample(videoExtractor, buffer);
                    if (size < 0) {
                        nextVideoPts = -1;
                        continue;
                    }
                    info.offset = 0;
                    info.size = size;
                    info.presentationTimeUs =
                            VideoExportPlan.outputPtsUs(
                                    nextVideoPts, trimStartMs);
                    info.flags = (videoExtractor.getSampleFlags()
                            & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(outVideo, buffer, info);
                    if (spanUs > 0) {
                        float f = (float) info.presentationTimeUs
                                / spanUs;
                        progress.onProgress(0.35f
                                + 0.65f * Math.min(1f, f));
                    }
                    videoExtractor.advance();
                    nextVideoPts = peekPts(videoExtractor);
                } else {
                    int size = readSample(audioExtractor, buffer);
                    if (size < 0) {
                        nextAudioPts = -1;
                        continue;
                    }
                    info.offset = 0;
                    info.size = size;
                    info.presentationTimeUs = Math.max(0, nextAudioPts);
                    info.flags = (audioExtractor.getSampleFlags()
                            & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(outAudio, buffer, info);
                    audioExtractor.advance();
                    nextAudioPts = peekPts(audioExtractor);
                }
            }
            progress.onProgress(1f);
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException(Strings.t(
                    "تعذّر تصدير الفيديو: ") + e.getMessage());
        } finally {
            videoExtractor.release();
            audioExtractor.release();
            if (muxer != null) {
                try {
                    if (muxerStarted) muxer.stop();
                } catch (Exception ignored) {}
                muxer.release();
            }
        }
    }

    private static long peekPts(MediaExtractor extractor) {
        return extractor.getSampleTime();
    }

    private static int readSample(MediaExtractor extractor,
                                  ByteBuffer buffer) throws IOException {
        buffer.clear();
        int size = extractor.readSampleData(buffer, 0);
        if (size > buffer.capacity()) {
            throw new IOException(Strings.t(
                    "إطار فيديو أكبر من المتوقع، فتوقف التصدير."));
        }
        return size;
    }

    /** Whether the source still opens and has a copyable video. */
    public static String checkSource(Context context, Uri uri) {
        if (uri == null) return null;
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(context, uri, null);
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    return VideoExportPlan.canCopyIntoMp4(mime)
                            ? "" : mime;
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        } finally {
            extractor.release();
        }
    }
}
