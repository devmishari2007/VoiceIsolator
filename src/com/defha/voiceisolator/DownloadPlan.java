package com.defha.voiceisolator;

/**
 * Pure decision logic for the resumable model download: when to send a
 * Range header, how to interpret the server's answer, and when a failed
 * attempt is worth retrying. The network code in ModelManager follows
 * these decisions; keeping them pure makes resume behaviour testable
 * without a server.
 */
public final class DownloadPlan {
    private DownloadPlan() {}

    public enum Action {
        /** Append the response body to the existing partial file. */
        APPEND,
        /** Server ignored the range (or there is nothing to resume): start over. */
        RESTART,
        /** The response cannot be used; fail this attempt. */
        FAIL
    }

    public static final int MAX_ATTEMPTS = 4;

    /** Range header value for resuming at {@code existingBytes}, or null. */
    public static String rangeHeader(long existingBytes) {
        if (existingBytes <= 0) return null;
        return "bytes=" + existingBytes + "-";
    }

    /**
     * Parses the start offset from a Content-Range header such as
     * "bytes 12345-66762489/66762490". Returns -1 when absent/invalid.
     */
    public static long contentRangeStart(String header) {
        if (header == null) return -1;
        String h = header.trim();
        if (!h.startsWith("bytes ")) return -1;
        int dash = h.indexOf('-', 6);
        if (dash <= 6) return -1;
        try {
            return Long.parseLong(h.substring(6, dash).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Decides what to do with a response given the bytes already on disk.
     * A 206 whose range starts exactly where the partial file ends is
     * appended; a 200 means the server sent the whole file, so the
     * partial is discarded and writing restarts; anything else fails.
     */
    public static Action decide(long existingBytes, int httpCode,
                                String contentRange) {
        if (httpCode == 206) {
            if (existingBytes > 0
                    && contentRangeStart(contentRange) == existingBytes) {
                return Action.APPEND;
            }
            return Action.FAIL;
        }
        if (httpCode == 200) return Action.RESTART;
        return Action.FAIL;
    }

    /**
     * Whether another attempt is worthwhile after a failure. Network
     * errors and transient server codes retry (the partial file is kept,
     * so each retry resumes); client errors other than 408/429 do not.
     * {@code httpCode} is 0 for a plain I/O failure.
     */
    public static boolean shouldRetry(int attempt, int httpCode,
                                      boolean cancelled) {
        if (cancelled) return false;
        if (attempt >= MAX_ATTEMPTS) return false;
        if (httpCode == 0) return true;
        if (httpCode == 408 || httpCode == 429) return true;
        return httpCode >= 500 && httpCode < 600;
    }

    /** Backoff before retry number {@code attempt} (1-based). */
    public static long backoffMs(int attempt) {
        if (attempt <= 1) return 1000;
        if (attempt == 2) return 2000;
        return 4000;
    }

    /**
     * A partial file is only resumable when it is smaller than the full
     * model; a full-size partial goes straight to hash verification and
     * an oversized one is discarded.
     */
    public static boolean isResumable(long existingBytes, long totalBytes) {
        return existingBytes > 0 && existingBytes < totalBytes;
    }
}
