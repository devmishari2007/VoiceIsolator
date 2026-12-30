package com.defha.voiceisolator;

import java.util.Set;

/**
 * Smart, safe output file names (pure, unit-testable). The track
 * type comes first so files sort by kind in Downloads:
 * "song.mp4" -> "صوت - song.m4a" / "موسيقى - song.m4a" /
 * "صوت مستخرج - song.m4a" (Vocals / Instrumental / Extracted audio
 * in English), with forbidden characters removed. A " (2)", " (3)"…
 * suffix is added only when the user explicitly chooses to save with
 * a new name instead of replacing an existing file.
 */
public final class Names {
    private Names() {}

    private static final int MAX_BASE = 80;

    /** File name without its extension. */
    public static String baseName(String name) {
        if (name == null) return Strings.t("ملف صوت");
        String n = name.trim();
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0) n = n.substring(slash + 1);
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        return n.isEmpty() ? Strings.t("ملف صوت") : n;
    }

    /**
     * Removes characters that are illegal or troublesome in file names on
     * Android/Windows (path separators, wildcards, control chars), trims
     * trailing dots/spaces, and caps the length.
     */
    public static String sanitize(String s) {
        if (s == null) return Strings.t("ملف صوت");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) continue;
            if ("\\/:*?\"<>|".indexOf(c) >= 0) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String out = sb.toString().replaceAll("\\s+", " ").trim();
        while (out.endsWith(".") || out.endsWith(" ")) {
            out = out.substring(0, out.length() - 1).trim();
        }
        if (out.length() > MAX_BASE) {
            out = out.substring(0, MAX_BASE).trim();
        }
        return out.isEmpty() ? Strings.t("ملف صوت") : out;
    }

    /**
     * "original.mp4" + prefix + "m4a" -> "<prefix> - original.m4a".
     * Re-processing an already-prefixed file does not stack prefixes.
     */
    public static String outputName(String originalName, String prefix, String ext) {
        String base = sanitize(baseName(originalName));
        String cleanPrefix = prefix == null ? "" : prefix.trim();
        if (!cleanPrefix.isEmpty()
                && base.toLowerCase().startsWith(
                        (cleanPrefix + " - ").toLowerCase())) {
            base = base.substring(cleanPrefix.length() + 3).trim();
            if (base.isEmpty()) base = sanitize(baseName(originalName));
        }
        String cleanExt = ext == null ? "" : ext.replace(".", "").trim();
        String name = cleanPrefix.isEmpty() ? base : cleanPrefix + " - " + base;
        return cleanExt.isEmpty() ? name : name + "." + cleanExt;
    }

    /** Same file name with a different extension (encoder fallback). */
    public static String replaceExtension(String name, String ext) {
        String cleanExt = ext == null ? "" : ext.replace(".", "").trim();
        String stem = name == null ? "" : name.trim();
        int dot = stem.lastIndexOf('.');
        if (dot > 0 && stem.length() - dot <= 6) {
            stem = stem.substring(0, dot);
        }
        stem = sanitize(stem);
        return cleanExt.isEmpty() ? stem : stem + "." + cleanExt;
    }

    /**
     * Normalizes a user-edited save name: path and forbidden characters
     * are removed and the real format extension is forced, so renaming
     * in the save dialog can never create a mismatched extension.
     */
    public static String editableName(String edited, String ext) {
        String stem = edited == null ? "" : edited.trim();
        int slash = Math.max(stem.lastIndexOf('/'), stem.lastIndexOf('\\'));
        if (slash >= 0) stem = stem.substring(slash + 1);
        return replaceExtension(stem, ext);
    }

    /** Extension without the dot, lower-cased; "" when there is none. */
    public static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase();
    }

    /**
     * Returns {@code desired} if free, otherwise inserts " (2)", " (3)"…
     * before the extension until the name is not in {@code existing}
     * (compared case-insensitively by the caller-provided set contents;
     * pass lower-cased names).
     */
    public static String uniqueName(String desired, Set<String> existingLower) {
        if (existingLower == null || !existingLower.contains(desired.toLowerCase())) {
            return desired;
        }
        int dot = desired.lastIndexOf('.');
        String stem = dot > 0 ? desired.substring(0, dot) : desired;
        String ext = dot > 0 ? desired.substring(dot) : "";
        for (int i = 2; i < 10000; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (!existingLower.contains(candidate.toLowerCase())) return candidate;
        }
        return stem + " (" + System.currentTimeMillis() + ")" + ext;
    }
}
