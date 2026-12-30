package com.defha.voiceisolator;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.EGLExt;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.text.Bidi;
import java.util.List;

/**
 * Re-encodes a video with the currently sung lyrics line burned
 * into the picture. The source is decoded with MediaCodec into
 * a SurfaceTexture, each frame is drawn with OpenGL ES 2.0 onto
 * the input surface of an H.264 encoder with the active line's
 * text texture blended over the bottom (or middle) of the
 * frame, and the encoded video is written to an MP4 with
 * MediaMuxer. The output is video-only on purpose: the caller
 * muxes the chosen audio in afterwards, so picture and audio
 * stay independently trimmed and mixed.
 *
 * Lines are timed in the original source (before trimming);
 * the trim range only decides which frames are rendered, and
 * output timestamps are rebased to the trim start so the first
 * frame sits at (or within one frame interval after) zero and
 * stays in sync with audio trimmed to the same start. Source
 * rotation metadata is applied while drawing and the output
 * carries no orientation hint, so every player shows the same
 * upright picture with the text the right way up.
 *
 * No new permissions are needed: the source is read through the
 * Uri the user already granted, and the output is a plain file.
 * On any failure (including cancellation) the partial output
 * file is deleted and every codec / EGL / surface resource is
 * released.
 */
public final class BurnedVideoExporter {
    public interface Progress {
        void onProgress(float fraction);
        boolean isCancelled();
    }

    private static final Progress NO_PROGRESS = new Progress() {
        @Override public void onProgress(float fraction) {}
        @Override public boolean isCancelled() { return false; }
    };

    private BurnedVideoExporter() {}

    /** Default style: medium white text near the bottom. */
    public static void export(Context context, Uri sourceUri,
                              long trimStartMs, long trimEndMs,
                              List<Lyrics.Line> lines,
                              long syncOffsetMs, File outMp4,
                              Progress progress) throws IOException {
        export(context, sourceUri, trimStartMs, trimEndMs, lines,
                syncOffsetMs, outMp4, BurnPlan.Style.DEFAULT, progress);
    }

    /**
     * @param sourceUri    original video
     * @param trimStartMs  trim start in the source
     * @param trimEndMs    trim end in the source (0 = to the end)
     * @param lines        lyrics lines timed in the original source
     * @param syncOffsetMs manual sync offset added to line times
     * @param outMp4       destination file (video only)
     * @param style        text size / color / position, or null
     *                     for the default style
     */
    /** Same as the styled export, style before the output file. */
    public static void export(Context context, Uri sourceUri,
                              long trimStartMs, long trimEndMs,
                              List<Lyrics.Line> lines,
                              long syncOffsetMs,
                              BurnPlan.Style style, File outMp4,
                              Progress progress) throws IOException {
        export(context, sourceUri, trimStartMs, trimEndMs, lines,
                syncOffsetMs, outMp4, style, progress);
    }

    public static void export(Context context, Uri sourceUri,
                              long trimStartMs, long trimEndMs,
                              List<Lyrics.Line> lines,
                              long syncOffsetMs, File outMp4,
                              BurnPlan.Style style,
                              Progress progress) throws IOException {
        Progress safeProgress = progress != null ? progress : NO_PROGRESS;
        BurnPlan.Style safeStyle = style != null
                ? style : BurnPlan.Style.DEFAULT;
        try {
            if (context == null || sourceUri == null || outMp4 == null) {
                throw fail("missing argument");
            }
            new Worker(context, sourceUri, trimStartMs, trimEndMs,
                    lines, syncOffsetMs, outMp4, safeStyle,
                    safeProgress).run();
        } catch (IOException e) {
            deleteQuietly(outMp4);
            throw e;
        } catch (RuntimeException e) {
            deleteQuietly(outMp4);
            throw fail(detail(e));
        } catch (Error e) {
            deleteQuietly(outMp4);
            throw e;
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    /** Formal-Arabic failure with a short technical reason. */
    private static IOException fail(String technical) {
        return new IOException(Strings.t("تعذّر تصدير الفيديو: ")
                + technical);
    }

    private static String detail(Throwable e) {
        String message = e.getMessage();
        String text = e.getClass().getSimpleName()
                + (message != null && !message.isEmpty()
                        ? ": " + message : "");
        text = text.replace('\n', ' ').replace('\r', ' ');
        return text.length() > 140 ? text.substring(0, 140) : text;
    }

    // ------------------------------------------------------------ worker

    private static final class Worker {
        private final Context context;
        private final Uri sourceUri;
        private final long trimStartMs;
        private final long trimEndMs;
        private final List<Lyrics.Line> lines;
        private final long syncOffsetMs;
        private final File outMp4;
        private final BurnPlan.Style style;
        private final Progress progress;

        private MediaExtractor extractor;
        private MediaCodec decoder;
        private MediaCodec encoder;
        private MediaMuxer muxer;
        private EglCore egl;
        private Renderer renderer;
        private SurfaceTexture surfaceTexture;
        private Surface decoderSurface;
        private Surface encoderSurface;
        private FrameSync frameSync;
        private HandlerThread frameThread;

        private int outWidth;
        private int outHeight;
        private int rotation;
        private long durationUs;
        private boolean muxerStarted;
        private boolean muxerStopped;
        private int muxTrack = -1;
        private long renderedFrames;
        private long muxSamples;
        private long lastOutputPtsUs = -1;
        private long lastMuxPtsUs = -1;
        private int currentLineIndex = Integer.MIN_VALUE;
        private float lastProgress = -1f;

        Worker(Context context, Uri sourceUri, long trimStartMs,
               long trimEndMs, List<Lyrics.Line> lines,
               long syncOffsetMs, File outMp4, BurnPlan.Style style,
               Progress progress) {
            this.context = context;
            this.sourceUri = sourceUri;
            this.trimStartMs = Math.max(0, trimStartMs);
            this.trimEndMs = trimEndMs;
            this.lines = lines;
            this.syncOffsetMs = syncOffsetMs;
            this.outMp4 = outMp4;
            this.style = style;
            this.progress = progress;
        }

        void run() throws IOException {
            try {
                prepareAndTranscode();
            } finally {
                releaseAll();
            }
        }

        private void prepareAndTranscode() throws IOException {
            if (trimEndMs > 0 && trimEndMs <= trimStartMs) {
                throw fail("empty trim range");
            }
            File parent = outMp4.getParentFile();
            if (parent != null && !parent.exists()
                    && !parent.mkdirs()) {
                throw fail("cannot create output folder");
            }
            checkCancelled();

            extractor = new MediaExtractor();
            try {
                extractor.setDataSource(context, sourceUri, null);
            } catch (IOException | RuntimeException e) {
                throw new IOException(Strings.t(
                        "تعذّرت قراءة ملف الفيديو الأصلي. ربما نُقل أو حُذف؛ اختره من جديد لتصدير الفيديو.")
                        + " (" + detail(e) + ")");
            }
            int videoTrack = -1;
            MediaFormat videoFormat = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    videoTrack = i;
                    videoFormat = f;
                    break;
                }
            }
            if (videoTrack < 0 || videoFormat == null) {
                throw new IOException(Strings.t(
                        "لا يحتوي الملف الأصلي على مسار فيديو، فلا يمكن تصدير فيديو منه."));
            }
            String mime = videoFormat.getString(MediaFormat.KEY_MIME);
            int srcWidth = intKey(videoFormat, MediaFormat.KEY_WIDTH, 0);
            int srcHeight = intKey(videoFormat, MediaFormat.KEY_HEIGHT, 0);
            if (srcWidth <= 0 || srcHeight <= 0) {
                throw fail("missing video size");
            }
            // Display size honors a crop rectangle when present
            // (coded size can carry padding rows/columns).
            int displayWidth = srcWidth;
            int displayHeight = srcHeight;
            if (videoFormat.containsKey("crop-left")
                    && videoFormat.containsKey("crop-right")
                    && videoFormat.containsKey("crop-top")
                    && videoFormat.containsKey("crop-bottom")) {
                int cw = intKey(videoFormat, "crop-right", 0)
                        - intKey(videoFormat, "crop-left", 0) + 1;
                int ch = intKey(videoFormat, "crop-bottom", 0)
                        - intKey(videoFormat, "crop-top", 0) + 1;
                if (cw > 0 && ch > 0) {
                    displayWidth = cw;
                    displayHeight = ch;
                }
            }
            rotation = BurnPlan.normalizeRotation(
                    intKey(videoFormat, MediaFormat.KEY_ROTATION, 0));
            durationUs = videoFormat.containsKey(MediaFormat.KEY_DURATION)
                    ? Math.max(0, videoFormat.getLong(
                            MediaFormat.KEY_DURATION))
                    : 0;
            int frameRate = frameRateOf(videoFormat);

            extractor.selectTrack(videoTrack);
            long trimStartUs = trimStartMs * 1000L;
            long trimEndUs = trimEndMs > 0
                    ? trimEndMs * 1000L : Long.MAX_VALUE;
            if (trimStartUs > 0) {
                // Land on the keyframe at or before the trim start
                // so decoding can begin; frames before the start
                // are decoded for reference and then dropped.
                extractor.seekTo(trimStartUs,
                        MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            }

            int[] size = BurnPlan.outputSize(displayWidth, displayHeight,
                    rotation);
            createEncoderWithFallback(size[0], size[1], frameRate);
            checkCancelled();

            egl = new EglCore(encoderSurface);
            egl.makeCurrent();
            renderer = new Renderer(outWidth, outHeight, rotation);

            frameSync = new FrameSync();
            frameThread = new HandlerThread("burn-frame");
            frameThread.start();
            surfaceTexture = new SurfaceTexture(
                    renderer.videoTextureId());
            surfaceTexture.setDefaultBufferSize(srcWidth, srcHeight);
            surfaceTexture.setOnFrameAvailableListener(frameSync,
                    new Handler(frameThread.getLooper()));
            decoderSurface = new Surface(surfaceTexture);

            // The decoder must not apply rotation itself: drawing
            // applies it once, in the same step as the text.
            videoFormat.setInteger(MediaFormat.KEY_ROTATION, 0);
            int maxInput = intKey(videoFormat,
                    MediaFormat.KEY_MAX_INPUT_SIZE, 0);
            int wantedInput = (int) Math.min(
                    (long) srcWidth * srcHeight, 8L * 1024 * 1024);
            videoFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,
                    Math.max(maxInput, wantedInput));
            try {
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(videoFormat, decoderSurface, null, 0);
                decoder.start();
            } catch (IOException | RuntimeException e) {
                throw fail("decoder " + mime + " " + detail(e));
            }

            try {
                muxer = new MediaMuxer(outMp4.getAbsolutePath(),
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            } catch (IOException | RuntimeException e) {
                throw fail("muxer " + detail(e));
            }
            // No orientation hint: rotation is baked into pixels.

            transcode(trimStartUs, trimEndUs);

            if (renderedFrames == 0 || muxSamples == 0) {
                throw fail("no frames in trim range");
            }
            muxer.stop();
            muxerStopped = true;
            progress.onProgress(1f);
        }

        /**
         * Some encoders reject tall portrait sizes (1080x1920)
         * even though the pixel count equals 1920x1080. Fall
         * back to smaller output sizes instead of failing the
         * whole export; text size and margins follow the size
         * that actually started.
         */
        private void createEncoderWithFallback(int width, int height,
                                               int frameRate)
                throws IOException {
            int[][] attempts = new int[][]{
                    {width, height},
                    scaledEven(width, height, 1280),
                    scaledEven(width, height, 960),
            };
            IOException lastFailure = null;
            for (int[] attempt : attempts) {
                if (attempt[0] <= 0 || attempt[1] <= 0) continue;
                if (encoder != null) continue;
                MediaCodec candidate = null;
                Surface surface = null;
                try {
                    MediaFormat format = MediaFormat.createVideoFormat(
                            MediaFormat.MIMETYPE_VIDEO_AVC,
                            attempt[0], attempt[1]);
                    format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                            MediaCodecInfo.CodecCapabilities
                                    .COLOR_FormatSurface);
                    format.setInteger(MediaFormat.KEY_BIT_RATE,
                            bitRateFor(attempt[0], attempt[1],
                                    frameRate));
                    format.setInteger(MediaFormat.KEY_FRAME_RATE,
                            frameRate);
                    format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
                    format.setInteger(MediaFormat.KEY_BITRATE_MODE,
                            MediaCodecInfo.EncoderCapabilities
                                    .BITRATE_MODE_VBR);
                    candidate = MediaCodec.createEncoderByType(
                            MediaFormat.MIMETYPE_VIDEO_AVC);
                    candidate.configure(format, null, null,
                            MediaCodec.CONFIGURE_FLAG_ENCODE);
                    surface = candidate.createInputSurface();
                    candidate.start();
                    encoder = candidate;
                    encoderSurface = surface;
                    outWidth = attempt[0];
                    outHeight = attempt[1];
                    return;
                } catch (IOException | RuntimeException e) {
                    lastFailure = fail("encoder " + attempt[0] + "x"
                            + attempt[1] + " " + detail(e));
                    if (surface != null) surface.release();
                    if (candidate != null) {
                        try { candidate.release(); }
                        catch (RuntimeException ignored) {}
                    }
                }
            }
            throw lastFailure != null ? lastFailure
                    : fail("encoder unavailable");
        }

        /** About 0.12 bits per pixel per frame, sanely bounded. */
        private static int bitRateFor(int width, int height,
                                      int frameRate) {
            long rate = Math.round((double) width * height
                    * frameRate * 0.12);
            return (int) Math.max(400_000L,
                    Math.min(20_000_000L, rate));
        }

        private static int[] scaledEven(int width, int height,
                                        int maxSide) {
            int longest = Math.max(width, height);
            if (longest <= maxSide) return new int[]{0, 0};
            double scale = (double) maxSide / longest;
            return new int[]{
                    Math.max(2, (int) Math.round(width * scale / 2.0) * 2),
                    Math.max(2, (int) Math.round(height * scale / 2.0) * 2)};
        }

        private static int intKey(MediaFormat format, String key,
                                  int fallback) {
            try {
                return format.containsKey(key)
                        ? format.getInteger(key) : fallback;
            } catch (RuntimeException e) {
                return fallback;
            }
        }

        private static int frameRateOf(MediaFormat format) {
            int fps = 30;
            if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                try {
                    fps = format.getInteger(MediaFormat.KEY_FRAME_RATE);
                } catch (RuntimeException e) {
                    try {
                        fps = Math.round(format.getFloat(
                                MediaFormat.KEY_FRAME_RATE));
                    } catch (RuntimeException ignored) {
                        fps = 30;
                    }
                }
            }
            return Math.max(1, Math.min(60, fps));
        }

        // -------------------------------------------------- transcode

        private void transcode(long trimStartUs, long trimEndUs)
                throws IOException {
            reportProgress(trimStartUs, trimStartUs, trimEndUs, true);
            boolean inputDone = false;
            boolean decoderDone = false;
            boolean encoderEosSignaled = false;
            boolean encoderDone = false;
            MediaCodec.BufferInfo decoderInfo =
                    new MediaCodec.BufferInfo();
            while (!encoderDone) {
                checkCancelled();
                if (!inputDone) {
                    inputDone = feedDecoder(trimEndUs);
                }
                // Drain before rendering too, so the encoder's
                // output queue can never block swapBuffers.
                encoderDone = drainEncoder(false);
                if (encoderDone) break;
                if (!decoderDone) {
                    decoderDone = processDecoderOutput(decoderInfo,
                            trimStartUs, trimEndUs);
                }
                if (decoderDone && !encoderEosSignaled) {
                    encoder.signalEndOfInputStream();
                    encoderEosSignaled = true;
                }
                encoderDone = drainEncoder(decoderDone);
            }
        }

        /** Feeds one compressed sample; true once EOS is queued. */
        private boolean feedDecoder(long trimEndUs) throws IOException {
            int index = decoder.dequeueInputBuffer(10_000);
            if (index < 0) return false;
            ByteBuffer buffer = decoder.getInputBuffer(index);
            long sampleTimeUs = extractor.getSampleTime();
            if (buffer == null || sampleTimeUs < 0
                    || sampleTimeUs >= trimEndUs) {
                decoder.queueInputBuffer(index, 0, 0, 0,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                return true;
            }
            buffer.clear();
            int size = extractor.readSampleData(buffer, 0);
            if (size < 0) {
                decoder.queueInputBuffer(index, 0, 0, 0,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                return true;
            }
            if (size > buffer.capacity()) {
                throw fail("video sample too large");
            }
            int flags = (extractor.getSampleFlags()
                    & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
            // Queue with the original source time: the decoder
            // hands it back, and line lookup / trim / output
            // rebasing all work from that one clock.
            decoder.queueInputBuffer(index, 0, size, sampleTimeUs,
                    flags);
            extractor.advance();
            return false;
        }

        /**
         * Handles one decoded frame; true when the decoder is
         * finished (EOS, or presentation time passed the trim
         * end, after which nothing can be in range again).
         */
        private boolean processDecoderOutput(
                MediaCodec.BufferInfo info, long trimStartUs,
                long trimEndUs) throws IOException {
            int index = decoder.dequeueOutputBuffer(info, 10_000);
            if (index < 0) {
                // Try-again-later and format/buffers-changed: the
                // SurfaceTexture transform carries size/crop, so
                // there is nothing to react to here.
                return false;
            }
            boolean eos = (info.flags
                    & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            boolean codecConfig = (info.flags
                    & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
            long ptsUs = info.presentationTimeUs;
            boolean inRange = !codecConfig
                    && ptsUs >= trimStartUs && ptsUs < trimEndUs;
            // Non-EOS surface frames are rendered regardless of
            // info.size (it is not meaningful for surface output
            // on every codec); an EOS buffer is rendered only
            // when it actually carries a final frame.
            if (inRange && (!eos || info.size > 0)) {
                frameSync.clear();
                decoder.releaseOutputBuffer(index, true);
                renderFrame(ptsUs, trimStartUs, trimEndUs);
            } else {
                decoder.releaseOutputBuffer(index, false);
                if (!eos && !codecConfig && ptsUs >= trimEndUs) {
                    return true;
                }
            }
            return eos;
        }

        private void renderFrame(long sourcePtsUs, long trimStartUs,
                                 long trimEndUs) throws IOException {
            awaitFrame();
            surfaceTexture.updateTexImage();
            float[] texMatrix = new float[16];
            surfaceTexture.getTransformMatrix(texMatrix);
            // Line lookup uses original source time, before trim.
            updateTextTexture(sourcePtsUs / 1000L);
            long outputPtsUs = Math.max(0, sourcePtsUs - trimStartUs);
            if (outputPtsUs <= lastOutputPtsUs) {
                outputPtsUs = lastOutputPtsUs + 1000;
            }
            lastOutputPtsUs = outputPtsUs;
            renderer.draw(texMatrix, style.middle);
            EGLExt.eglPresentationTimeANDROID(egl.display(),
                    egl.surface(), outputPtsUs * 1000L);
            if (!egl.swapBuffers()) {
                throw fail("eglSwapBuffers 0x" + Integer.toHexString(
                        EGL14.eglGetError()));
            }
            renderedFrames++;
            reportProgress(sourcePtsUs, trimStartUs, trimEndUs, false);
        }

        /** Waits for the decoder frame, with a hard deadline. */
        private void awaitFrame() throws IOException {
            long deadline = System.currentTimeMillis() + 10_000;
            while (!frameSync.awaitNewImage(500)) {
                checkCancelled();
                if (System.currentTimeMillis() >= deadline) {
                    throw fail("decoder frame timeout");
                }
            }
        }

        /** Drains encoded output; true once encoder EOS arrives. */
        private boolean drainEncoder(boolean waitForEos)
                throws IOException {
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean first = true;
            while (true) {
                int index = encoder.dequeueOutputBuffer(info,
                        first && waitForEos ? 10_000 : 0);
                first = false;
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    return false;
                }
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (muxerStarted) {
                        throw fail("encoder format changed twice");
                    }
                    muxTrack = muxer.addTrack(
                            encoder.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                    continue;
                }
                if (index < 0) continue;
                ByteBuffer buffer = encoder.getOutputBuffer(index);
                boolean eos = (info.flags
                        & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if ((info.flags
                        & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                    // Codec config travels in the muxer track
                    // format; writing it as a sample breaks MP4.
                    info.size = 0;
                }
                if (info.size > 0 && buffer != null) {
                    if (!muxerStarted) {
                        encoder.releaseOutputBuffer(index, false);
                        throw fail("encoder data before format");
                    }
                    buffer.position(info.offset);
                    buffer.limit(info.offset + info.size);
                    if (info.presentationTimeUs <= lastMuxPtsUs) {
                        info.presentationTimeUs = lastMuxPtsUs + 1000;
                    }
                    lastMuxPtsUs = info.presentationTimeUs;
                    muxer.writeSampleData(muxTrack, buffer, info);
                    muxSamples++;
                }
                encoder.releaseOutputBuffer(index, false);
                if (eos) return true;
            }
        }

        private void reportProgress(long sourcePtsUs, long trimStartUs,
                                    long trimEndUs, boolean force) {
            long endUs = trimEndUs != Long.MAX_VALUE
                    ? trimEndUs : durationUs;
            long spanUs = endUs - trimStartUs;
            if (spanUs <= 0) return;
            float fraction = (float) (sourcePtsUs - trimStartUs)
                    / (float) spanUs;
            fraction = Math.max(0f, Math.min(1f, fraction));
            if (force || fraction - lastProgress >= 0.002f) {
                lastProgress = fraction;
                progress.onProgress(fraction);
            }
        }

        private void checkCancelled() throws IOException {
            if (progress.isCancelled()) {
                throw new IOException("cancelled");
            }
        }

        // ------------------------------------------------------- text

        /** Regenerates the text texture only when the line changes. */
        private void updateTextTexture(long sourceTimeMs) {
            int index = BurnPlan.activeLineIndex(lines, sourceTimeMs,
                    syncOffsetMs);
            if (index == currentLineIndex) return;
            currentLineIndex = index;
            String text = null;
            if (index >= 0 && lines != null && index < lines.size()
                    && lines.get(index) != null) {
                text = lines.get(index).text;
            }
            if (text == null || text.trim().isEmpty()) {
                renderer.clearText();
                return;
            }
            Bitmap bitmap = makeTextBitmap(text.trim());
            try {
                renderer.setTextBitmap(bitmap);
            } finally {
                bitmap.recycle();
            }
        }

        /**
         * Transparent full-width bitmap holding the wrapped,
         * centered line: bold text in the style color over a
         * dark stroke and shadow, so it stays readable on any
         * picture and with any chosen color. Direction follows
         * the first strong character (Arabic lines lay out RTL,
         * English LTR) while the block itself stays centered.
         */
        private Bitmap makeTextBitmap(String text) {
            float textSize = BurnPlan.styledTextSizePx(
                    outWidth, outHeight, style.sizeScale);
            int sidePad = Math.max(16, Math.round(outWidth * 0.04f));
            int availableWidth = Math.max(32, outWidth - 2 * sidePad);
            boolean rtl = !new Bidi(text,
                    Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
                    .baseIsLeftToRight();

            TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT,
                    Typeface.BOLD));
            StaticLayout layout = null;
            // A very long line wraps; shrink rather than let the
            // block cover most of the picture.
            for (int attempt = 0; attempt < 6; attempt++) {
                paint.setTextSize(textSize);
                layout = StaticLayout.Builder
                        .obtain(text, 0, text.length(), paint,
                                availableWidth)
                        .setAlignment(Layout.Alignment.ALIGN_CENTER)
                        .setTextDirection(rtl
                                ? TextDirectionHeuristics
                                        .FIRSTSTRONG_RTL
                                : TextDirectionHeuristics
                                        .FIRSTSTRONG_LTR)
                        .setLineSpacing(0f, 1.15f)
                        .setIncludePad(true)
                        .build();
                if (layout.getHeight() <= outHeight * 0.55f
                        || textSize <= 14f) {
                    break;
                }
                textSize *= 0.85f;
            }
            int padY = (int) Math.ceil(textSize * 0.35f);
            Bitmap bitmap = Bitmap.createBitmap(outWidth,
                    layout.getHeight() + 2 * padY,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.translate(sidePad, padY);
            // Dark outline + shadow first, style color on top.
            // StaticLayout keeps its line breaks; mutating the
            // paint between draws only changes how glyphs paint.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, textSize * 0.16f));
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(0xE6000000);
            paint.setShadowLayer(textSize * 0.12f, 0f,
                    textSize * 0.05f, 0xAA000000);
            layout.draw(canvas);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(style.colorArgb | 0xFF000000);
            paint.setShadowLayer(0f, 0f, 0f, 0);
            layout.draw(canvas);
            return bitmap;
        }

        // ---------------------------------------------------- cleanup

        private void releaseAll() {
            if (muxer != null) {
                if (muxerStarted && !muxerStopped) {
                    try { muxer.stop(); } catch (Exception ignored) {}
                }
                try { muxer.release(); } catch (Exception ignored) {}
                muxer = null;
            }
            if (encoder != null) {
                try { encoder.stop(); } catch (Exception ignored) {}
                try { encoder.release(); } catch (Exception ignored) {}
                encoder = null;
            }
            if (decoder != null) {
                try { decoder.stop(); } catch (Exception ignored) {}
                try { decoder.release(); } catch (Exception ignored) {}
                decoder = null;
            }
            if (extractor != null) {
                try { extractor.release(); } catch (Exception ignored) {}
                extractor = null;
            }
            if (decoderSurface != null) {
                try { decoderSurface.release(); }
                catch (Exception ignored) {}
                decoderSurface = null;
            }
            if (encoderSurface != null) {
                try { encoderSurface.release(); }
                catch (Exception ignored) {}
                encoderSurface = null;
            }
            if (surfaceTexture != null) {
                try { surfaceTexture.release(); }
                catch (Exception ignored) {}
                surfaceTexture = null;
            }
            if (frameThread != null) {
                try { frameThread.quitSafely(); }
                catch (Exception ignored) {}
                frameThread = null;
            }
            if (renderer != null && egl != null) {
                try {
                    egl.makeCurrent();
                    renderer.release();
                } catch (Exception ignored) {}
                renderer = null;
            }
            if (egl != null) {
                try { egl.release(); } catch (Exception ignored) {}
                egl = null;
            }
        }
    }

    // ------------------------------------------------------- frame sync

    /**
     * SurfaceTexture frame-available signaling. The listener runs
     * on a dedicated handler thread (the export thread has no
     * Looper); it only flags and notifies, while updateTexImage
     * stays on the GL thread that waits here.
     */
    private static final class FrameSync
            implements SurfaceTexture.OnFrameAvailableListener {
        private boolean frameAvailable;

        @Override public synchronized void onFrameAvailable(
                SurfaceTexture surfaceTexture) {
            frameAvailable = true;
            notifyAll();
        }

        synchronized void clear() {
            frameAvailable = false;
        }

        /** True when a frame arrived within the timeout. */
        synchronized boolean awaitNewImage(long timeoutMs) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (!frameAvailable) {
                long remaining = deadline
                        - System.currentTimeMillis();
                if (remaining <= 0) return false;
                try {
                    wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            frameAvailable = false;
            return true;
        }
    }

    // ------------------------------------------------------------ EGL

    /** Minimal EGL14 setup targeting the encoder input surface. */
    private static final class EglCore {
        private static final int EGL_RECORDABLE_ANDROID = 0x3142;

        private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
        private EGLContext context = EGL14.EGL_NO_CONTEXT;
        private EGLSurface surface = EGL14.EGL_NO_SURFACE;

        EglCore(Surface encoderSurface)
                throws IOException {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (display == EGL14.EGL_NO_DISPLAY) {
                throw fail("eglGetDisplay");
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                throw fail("eglInitialize 0x" + Integer.toHexString(
                        EGL14.eglGetError()));
            }
            EGLConfig config = chooseConfig(true);
            if (config == null) config = chooseConfig(false);
            if (config == null) {
                throw fail("eglChooseConfig 0x" + Integer.toHexString(
                        EGL14.eglGetError()));
            }
            int[] contextAttribs = {
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    EGL14.EGL_NONE};
            context = EGL14.eglCreateContext(display, config,
                    EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
            if (context == EGL14.EGL_NO_CONTEXT) {
                throw fail("eglCreateContext 0x" + Integer.toHexString(
                        EGL14.eglGetError()));
            }
            int[] surfaceAttribs = {EGL14.EGL_NONE};
            surface = EGL14.eglCreateWindowSurface(display, config,
                    encoderSurface, surfaceAttribs, 0);
            if (surface == EGL14.EGL_NO_SURFACE) {
                throw fail("eglCreateWindowSurface 0x"
                        + Integer.toHexString(EGL14.eglGetError()));
            }
        }

        private EGLConfig chooseConfig(boolean recordable) {
            int[] attribs = recordable
                    ? new int[]{
                            EGL14.EGL_RED_SIZE, 8,
                            EGL14.EGL_GREEN_SIZE, 8,
                            EGL14.EGL_BLUE_SIZE, 8,
                            EGL14.EGL_ALPHA_SIZE, 8,
                            EGL14.EGL_RENDERABLE_TYPE,
                            EGL14.EGL_OPENGL_ES2_BIT,
                            EGL_RECORDABLE_ANDROID, 1,
                            EGL14.EGL_NONE}
                    : new int[]{
                            EGL14.EGL_RED_SIZE, 8,
                            EGL14.EGL_GREEN_SIZE, 8,
                            EGL14.EGL_BLUE_SIZE, 8,
                            EGL14.EGL_ALPHA_SIZE, 8,
                            EGL14.EGL_RENDERABLE_TYPE,
                            EGL14.EGL_OPENGL_ES2_BIT,
                            EGL14.EGL_NONE};
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0,
                    1, count, 0) || count[0] <= 0) {
                return null;
            }
            return configs[0];
        }

        void makeCurrent() throws IOException {
            if (!EGL14.eglMakeCurrent(display, surface, surface,
                    context)) {
                throw fail("eglMakeCurrent 0x" + Integer.toHexString(
                        EGL14.eglGetError()));
            }
        }

        boolean swapBuffers() {
            return EGL14.eglSwapBuffers(display, surface);
        }

        EGLDisplay display() { return display; }
        EGLSurface surface() { return surface; }

        void release() {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(display, surface);
                }
                if (context != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(display, context);
                }
                EGL14.eglTerminate(display);
            }
            display = EGL14.EGL_NO_DISPLAY;
            context = EGL14.EGL_NO_CONTEXT;
            surface = EGL14.EGL_NO_SURFACE;
        }
    }

    // --------------------------------------------------------- renderer

    /**
     * Draws the decoded OES texture full-frame (applying source
     * rotation) and blends the current line's text texture over
     * it. The text quad spans the full width; its height and
     * vertical position follow the bitmap and the style.
     */
    private static final class Renderer {
        private static final String VIDEO_VERTEX =
                "attribute vec4 aPosition;\n"
                + "attribute vec2 aTexCoord;\n"
                + "uniform mat4 uMvpMatrix;\n"
                + "uniform mat4 uTexMatrix;\n"
                + "varying vec2 vTexCoord;\n"
                + "void main() {\n"
                + "  gl_Position = uMvpMatrix * aPosition;\n"
                + "  vTexCoord = (uTexMatrix"
                + " * vec4(aTexCoord, 0.0, 1.0)).xy;\n"
                + "}\n";
        private static final String VIDEO_FRAGMENT =
                "#extension GL_OES_EGL_image_external : require\n"
                + "precision mediump float;\n"
                + "varying vec2 vTexCoord;\n"
                + "uniform samplerExternalOES uTexture;\n"
                + "void main() {\n"
                + "  gl_FragColor = texture2D(uTexture, vTexCoord);\n"
                + "}\n";
        private static final String TEXT_VERTEX =
                "attribute vec4 aPosition;\n"
                + "attribute vec2 aTexCoord;\n"
                + "varying vec2 vTexCoord;\n"
                + "void main() {\n"
                + "  gl_Position = aPosition;\n"
                + "  vTexCoord = aTexCoord;\n"
                + "}\n";
        private static final String TEXT_FRAGMENT =
                "precision mediump float;\n"
                + "varying vec2 vTexCoord;\n"
                + "uniform sampler2D uTexture;\n"
                + "void main() {\n"
                + "  gl_FragColor = texture2D(uTexture, vTexCoord);\n"
                + "}\n";

        private final int outWidth;
        private final int outHeight;
        private final float[] mvpMatrix = new float[16];
        private final FloatBuffer positionBuffer;
        private final FloatBuffer videoTexBuffer;
        private final FloatBuffer textTexBuffer;
        private final FloatBuffer textPositionBuffer;
        private final int videoProgram;
        private final int textProgram;
        private final int videoTextureId;
        private int textTextureId;
        private int textHeightPx;
        private boolean hasText;

        Renderer(int outWidth, int outHeight, int rotationDegrees)
                throws IOException {
            this.outWidth = outWidth;
            this.outHeight = outHeight;
            // Rotation metadata is clockwise for display; in GL
            // coordinates (y up) a clockwise turn is a negative
            // angle around +z.
            Matrix.setIdentityM(mvpMatrix, 0);
            if (rotationDegrees != 0) {
                Matrix.rotateM(mvpMatrix, 0, -rotationDegrees,
                        0f, 0f, 1f);
            }
            positionBuffer = floatBuffer(new float[]{
                    -1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f});
            videoTexBuffer = floatBuffer(new float[]{
                    0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f});
            // Bitmap row 0 is the top and uploads at v=0, so the
            // bottom vertices sample v=1 to keep text upright.
            textTexBuffer = floatBuffer(new float[]{
                    0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f});
            textPositionBuffer = floatBuffer(new float[8]);
            videoProgram = createProgram(VIDEO_VERTEX, VIDEO_FRAGMENT);
            textProgram = createProgram(TEXT_VERTEX, TEXT_FRAGMENT);
            int[] textures = new int[1];
            GLES20.glGenTextures(1, textures, 0);
            videoTextureId = textures[0];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    videoTextureId);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE);
            checkGlError("renderer setup");
        }

        int videoTextureId() { return videoTextureId; }

        void setTextBitmap(Bitmap bitmap) {
            clearText();
            int[] textures = new int[1];
            GLES20.glGenTextures(1, textures, 0);
            textTextureId = textures[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textTextureId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_S,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_T,
                    GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
            textHeightPx = bitmap.getHeight();
            hasText = true;
        }

        void clearText() {
            if (textTextureId != 0) {
                GLES20.glDeleteTextures(1,
                        new int[]{textTextureId}, 0);
                textTextureId = 0;
            }
            textHeightPx = 0;
            hasText = false;
        }

        void draw(float[] texMatrix, boolean middle)
                throws IOException {
            GLES20.glViewport(0, 0, outWidth, outHeight);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glDisable(GLES20.GL_BLEND);

            GLES20.glUseProgram(videoProgram);
            int position = GLES20.glGetAttribLocation(videoProgram,
                    "aPosition");
            int texCoord = GLES20.glGetAttribLocation(videoProgram,
                    "aTexCoord");
            GLES20.glEnableVertexAttribArray(position);
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT,
                    false, 0, positionBuffer);
            GLES20.glEnableVertexAttribArray(texCoord);
            GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT,
                    false, 0, videoTexBuffer);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(
                    videoProgram, "uMvpMatrix"), 1, false,
                    mvpMatrix, 0);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(
                    videoProgram, "uTexMatrix"), 1, false,
                    texMatrix, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    videoTextureId);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(
                    videoProgram, "uTexture"), 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(position);
            GLES20.glDisableVertexAttribArray(texCoord);

            if (hasText) {
                drawText(middle);
            }
            checkGlError("draw frame");
        }

        private void drawText(boolean middle) {
            int margin = BurnPlan.bottomMarginPx(outHeight);
            int bottomPx;
            if (middle) {
                int centered = (outHeight - textHeightPx) / 2;
                int highest = Math.max(margin,
                        outHeight - textHeightPx - margin);
                bottomPx = Math.max(margin,
                        Math.min(highest, centered));
            } else {
                bottomPx = margin;
            }
            float yBottom = -1f + 2f * bottomPx / outHeight;
            float yTop = -1f + 2f * (bottomPx + textHeightPx)
                    / outHeight;
            textPositionBuffer.position(0);
            textPositionBuffer.put(new float[]{
                    -1f, yBottom, 1f, yBottom, -1f, yTop, 1f, yTop});
            textPositionBuffer.position(0);

            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,
                    GLES20.GL_ONE_MINUS_SRC_ALPHA);
            GLES20.glUseProgram(textProgram);
            int position = GLES20.glGetAttribLocation(textProgram,
                    "aPosition");
            int texCoord = GLES20.glGetAttribLocation(textProgram,
                    "aTexCoord");
            GLES20.glEnableVertexAttribArray(position);
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT,
                    false, 0, textPositionBuffer);
            GLES20.glEnableVertexAttribArray(texCoord);
            GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT,
                    false, 0, textTexBuffer);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textTextureId);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(
                    textProgram, "uTexture"), 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(position);
            GLES20.glDisableVertexAttribArray(texCoord);
            GLES20.glDisable(GLES20.GL_BLEND);
        }

        void release() {
            clearText();
            if (videoTextureId != 0) {
                GLES20.glDeleteTextures(1,
                        new int[]{videoTextureId}, 0);
            }
            GLES20.glDeleteProgram(videoProgram);
            GLES20.glDeleteProgram(textProgram);
        }

        private static FloatBuffer floatBuffer(float[] values) {
            ByteBuffer bytes = ByteBuffer.allocateDirect(
                    values.length * 4);
            bytes.order(ByteOrder.nativeOrder());
            FloatBuffer buffer = bytes.asFloatBuffer();
            buffer.put(values);
            buffer.position(0);
            return buffer;
        }

        private static int createProgram(String vertexSource,
                                         String fragmentSource)
                throws IOException {
            int vertex = compileShader(GLES20.GL_VERTEX_SHADER,
                    vertexSource);
            int fragment = compileShader(GLES20.GL_FRAGMENT_SHADER,
                    fragmentSource);
            int program = GLES20.glCreateProgram();
            if (program == 0) throw fail("glCreateProgram");
            GLES20.glAttachShader(program, vertex);
            GLES20.glAttachShader(program, fragment);
            GLES20.glLinkProgram(program);
            int[] status = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS,
                    status, 0);
            GLES20.glDeleteShader(vertex);
            GLES20.glDeleteShader(fragment);
            if (status[0] == 0) {
                String log = GLES20.glGetProgramInfoLog(program);
                GLES20.glDeleteProgram(program);
                throw fail("glLinkProgram " + log);
            }
            return program;
        }

        private static int compileShader(int type, String source)
                throws IOException {
            int shader = GLES20.glCreateShader(type);
            if (shader == 0) throw fail("glCreateShader");
            GLES20.glShaderSource(shader, source);
            GLES20.glCompileShader(shader);
            int[] status = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS,
                    status, 0);
            if (status[0] == 0) {
                String log = GLES20.glGetShaderInfoLog(shader);
                GLES20.glDeleteShader(shader);
                throw fail("glCompileShader " + log);
            }
            return shader;
        }

        private static void checkGlError(String where)
                throws IOException {
            int error = GLES20.glGetError();
            if (error != GLES20.GL_NO_ERROR) {
                throw fail(where + " glError 0x"
                        + Integer.toHexString(error));
            }
        }
    }
}
