package com.defha.voiceisolator;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Output audio formats the app can write (pure selection logic,
 * unit-testable). WAV is always available. Compressed formats depend on
 * the encoders actually present on the device (probed via MediaCodecList
 * by the Android layer) and on MediaMuxer container support per SDK.
 *
 * Honest note: Android has no built-in MP3 encoder, so MP3 output is
 * deliberately not offered (no heavy / dubiously-licensed MP3 library).
 */
public final class OutFormats {
    private OutFormats() {}

    public static final String WAV = "wav";
    public static final String M4A = "m4a";
    public static final String OGG_OPUS = "ogg_opus";
    public static final String FLAC = "flac";

    // MediaCodec mime types
    public static final String MIME_AAC = "audio/mp4a-latm";
    public static final String MIME_OPUS = "audio/opus";
    public static final String MIME_FLAC = "audio/flac";

    // bitrate quality levels (settings)
    public static final int QUALITY_ECONOMY = 0;
    public static final int QUALITY_BALANCED = 1;
    public static final int QUALITY_HIGH = 2;

    public static final class Format {
        public final String id;
        public final String label;      // Arabic key; translate at display time
        public final String ext;
        public final String mimeType;   // container mime for MediaStore/share
        public final String codecMime;  // null for WAV
        public final boolean lossless;

        Format(String id, String label, String ext, String mimeType,
               String codecMime, boolean lossless) {
            this.id = id;
            this.label = label;
            this.ext = ext;
            this.mimeType = mimeType;
            this.codecMime = codecMime;
            this.lossless = lossless;
        }
    }

    public static final Format FORMAT_WAV =
            new Format(WAV, "WAV — جودة كاملة، حجم كبير", "wav", "audio/wav", null, true);
    public static final Format FORMAT_M4A =
            new Format(M4A, "M4A — حجم صغير وتشغيل واسع", "m4a", "audio/mp4", MIME_AAC, false);
    public static final Format FORMAT_OGG_OPUS =
            new Format(OGG_OPUS, "OGG/Opus — أصغر حجم", "ogg", "audio/ogg", MIME_OPUS, false);
    public static final Format FORMAT_FLAC =
            new Format(FLAC, "FLAC — دون فقدان، وأصغر من WAV", "ogg", "audio/ogg", MIME_FLAC, true);

    public static Format byId(String id) {
        if (M4A.equals(id)) return FORMAT_M4A;
        if (OGG_OPUS.equals(id)) return FORMAT_OGG_OPUS;
        if (FLAC.equals(id)) return FORMAT_FLAC;
        return FORMAT_WAV;
    }

    /**
     * Formats writable on a device with the given SDK level and the set of
     * encoder mime types MediaCodecList reports. WAV always; M4A needs an
     * AAC encoder; OGG/Opus and FLAC need the OGG muxer (Android 10+) plus
     * their encoder.
     */
    public static List<Format> available(int sdkInt, Set<String> encoderMimes) {
        List<Format> out = new ArrayList<Format>();
        out.add(FORMAT_WAV);
        if (encoderMimes != null && encoderMimes.contains(MIME_AAC)) {
            out.add(FORMAT_M4A);
        }
        if (sdkInt >= 29 && encoderMimes != null
                && encoderMimes.contains(MIME_OPUS)) {
            out.add(FORMAT_OGG_OPUS);
        }
        if (sdkInt >= 29 && encoderMimes != null
                && encoderMimes.contains(MIME_FLAC)) {
            out.add(FORMAT_FLAC);
        }
        return out;
    }

    public static boolean isAvailable(String id, int sdkInt, Set<String> encoderMimes) {
        for (Format f : available(sdkInt, encoderMimes)) {
            if (f.id.equals(id)) return true;
        }
        return false;
    }

    /** Encoder bitrate for a format at a quality level; 0 = not applicable. */
    public static int bitRate(String formatId, int quality) {
        if (M4A.equals(formatId)) {
            switch (quality) {
                case QUALITY_ECONOMY: return 96000;
                case QUALITY_HIGH: return 256000;
                default: return 160000;
            }
        }
        if (OGG_OPUS.equals(formatId)) {
            switch (quality) {
                case QUALITY_ECONOMY: return 64000;
                case QUALITY_HIGH: return 192000;
                default: return 128000;
            }
        }
        return 0; // WAV / FLAC are lossless
    }

    /** Sample rate to feed the encoder; Opus only accepts its native rates. */
    public static int encoderSampleRate(String formatId) {
        return OGG_OPUS.equals(formatId) ? 48000 : 44100;
    }

    public static String qualityLabel(int quality) {
        switch (quality) {
            case QUALITY_ECONOMY: return Strings.t("اقتصادية");
            case QUALITY_HIGH: return Strings.t("عالية");
            default: return Strings.t("متوازنة");
        }
    }
}
