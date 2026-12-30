package com.defha.voiceisolator;

import java.util.Set;

/**
 * Save-conflict decisions (pure, unit-testable). When a file with the
 * same name already exists in Download/عزل الصوت/, the app asks the
 * user (replace / save with a new name / cancel) unless the user set
 * a standing preference in Settings. Numbered copies are created only
 * on an explicit "save with a new name" choice, never silently.
 */
public final class SavePlan {
    private SavePlan() {}

    // Standing preference (Settings): what to do on a name conflict.
    public static final int POLICY_ASK = 0;
    public static final int POLICY_REPLACE = 1;
    public static final int POLICY_NEW_NAME = 2;

    /** What one save should do about a possible existing file. */
    public enum Action {
        /** No conflict: save under the chosen name. */
        SAVE,
        /** Replace the existing file with the same name. */
        REPLACE,
        /** Keep the existing file; save under a numbered new name. */
        NEW_NAME,
        /** A conflict exists and the user must be asked first. */
        ASK
    }

    public static int validPolicy(int policy) {
        return policy == POLICY_REPLACE || policy == POLICY_NEW_NAME
                ? policy : POLICY_ASK;
    }

    /** Decision for one file given the standing preference. */
    public static Action decide(int policy, boolean exists) {
        if (!exists) return Action.SAVE;
        switch (validPolicy(policy)) {
            case POLICY_REPLACE: return Action.REPLACE;
            case POLICY_NEW_NAME: return Action.NEW_NAME;
            default: return Action.ASK;
        }
    }

    /** True when any of the files conflicts and the user must be asked. */
    public static boolean needsQuestion(int policy, boolean[] exists) {
        if (validPolicy(policy) != POLICY_ASK || exists == null) {
            return false;
        }
        for (boolean e : exists) if (e) return true;
        return false;
    }

    /**
     * Rough size shown in the save dialog before encoding: exact for
     * WAV (the internal file), bitrate-based for compressed formats,
     * about 55% of WAV for FLAC.
     */
    public static long estimatedBytes(String formatId, long durationMs,
                                      int quality, long wavBytes) {
        if (OutFormats.WAV.equals(formatId)) {
            return Math.max(0, wavBytes);
        }
        if (OutFormats.FLAC.equals(formatId)) {
            return Math.max(0, wavBytes * 55 / 100);
        }
        int bitRate = OutFormats.bitRate(formatId, quality);
        if (bitRate > 0 && durationMs > 0) {
            return bitRate * durationMs / 8000 + 4096;
        }
        return Math.max(0, wavBytes);
    }

    /**
     * Whether a track is present in Downloads, by its recorded saved
     * path or by any candidate name stem (current prefixed names in
     * either language, or legacy suffixed names from older versions).
     * {@code existingLower} holds lower-cased display names.
     */
    public static boolean isSaved(Set<String> existingLower,
                                  String savedPath, String... stems) {
        if (existingLower == null || existingLower.isEmpty()) return false;
        if (savedPath != null && !savedPath.isEmpty()) {
            String base = savedPath;
            int slash = base.lastIndexOf('/');
            if (slash >= 0) base = base.substring(slash + 1);
            if (existingLower.contains(base.toLowerCase())) return true;
        }
        if (stems != null) {
            for (String stem : stems) {
                if (stem == null || stem.isEmpty()) continue;
                String prefix = (stem + ".").toLowerCase();
                for (String name : existingLower) {
                    if (name.startsWith(prefix)) return true;
                }
            }
        }
        return false;
    }
}
