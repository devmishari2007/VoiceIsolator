package com.defha.voiceisolator;

/**
 * Pure decisions for exporting a video with separated audio
 * (unit-testable): which audio goes in, the type-prefixed file
 * name, whether a video codec can be copied into MP4 without
 * re-encoding, and how sample timestamps map onto the trimmed
 * range. The Android muxing itself lives in VideoExporter.
 */
public final class VideoExportPlan {
    private VideoExportPlan() {}

    public enum AudioChoice { VOCALS, MUSIC, MIX }

    /** File-name prefix so exported videos sort by kind. */
    public static String prefix(AudioChoice choice) {
        switch (choice) {
            case VOCALS:
                return Strings.t("فيديو صوت");
            case MUSIC:
                return Strings.t("فيديو موسيقى");
            default:
                return Strings.t("فيديو مزيج");
        }
    }

    public static String fileName(String originalName,
                                  AudioChoice choice) {
        return Names.outputName(originalName, prefix(choice), "mp4");
    }

    /**
     * Video codecs Android's MP4 muxer accepts as a copied track.
     * Anything else cannot be remuxed honestly; the user gets a
     * clear message and keeps the audio result instead of a broken
     * or silently re-encoded file.
     */
    public static boolean canCopyIntoMp4(String videoMime) {
        if (videoMime == null) return false;
        return "video/avc".equals(videoMime)
                || "video/hevc".equals(videoMime)
                || "video/mp4v-es".equals(videoMime)
                || "video/3gpp".equals(videoMime)
                || "video/av01".equals(videoMime);
    }

    /** Whether a video sample belongs to the trimmed export. */
    public static boolean sampleInRange(long samplePtsUs,
                                        long trimStartMs,
                                        long trimEndMs) {
        long startUs = Math.max(0, trimStartMs) * 1000L;
        if (samplePtsUs < startUs) {
            // The keyframe just before the trim start is handled by
            // the exporter seek; samples before it are dropped.
            return false;
        }
        if (trimEndMs > 0 && samplePtsUs >= trimEndMs * 1000L) {
            return false;
        }
        return true;
    }

    /**
     * Output timestamp for a copied sample: relative to the trim
     * start, never negative (a keyframe slightly before the start
     * is clamped to zero so picture and audio begin together).
     */
    public static long outputPtsUs(long samplePtsUs, long trimStartMs) {
        long startUs = Math.max(0, trimStartMs) * 1000L;
        return Math.max(0, samplePtsUs - startUs);
    }

    /** Rough exported size estimate for the save dialog. */
    public static long estimatedBytes(long sourceBytes,
                                      long sourceDurationMs,
                                      long exportDurationMs,
                                      long audioBitRate) {
        long audio = audioBitRate > 0 && exportDurationMs > 0
                ? audioBitRate * exportDurationMs / 8000 : 0;
        if (sourceBytes <= 0 || sourceDurationMs <= 0
                || exportDurationMs <= 0) {
            return Math.max(audio, 0);
        }
        long video = sourceBytes * Math.min(exportDurationMs,
                sourceDurationMs) / sourceDurationMs;
        return video + audio;
    }
}
