package com.defha.voiceisolator;

/**
 * Pure state machine for one long background job (model download,
 * separation, extraction, encoding). The foreground service owns the
 * Android side (notifications, wake lock); this class owns the rules
 * that must never break: progress only moves forward within 0..1,
 * notification updates are throttled, a terminal state is reached
 * exactly once, and cancelling is idempotent. Unit-testable on the JVM.
 *
 * v1.4 adds a heartbeat so a long single chunk never looks stuck:
 * the service ticks every second and refreshes the notification and
 * the in-app screen with elapsed / estimated-remaining time and a
 * detail line (for example the current segment), even when the
 * fraction itself has not moved.
 */
public final class WorkState {
    public enum Kind { DOWNLOAD, SEPARATE, EXTRACT, ENCODE, MODEL_FILE,
            BATCH, LYRICS, VIDEO }
    public enum Status { RUNNING, DONE, ERROR, CANCELLED }

    /** Minimum gap between progress-notification updates. */
    public static final long NOTIFY_MIN_GAP_MS = 500;
    /** Percent change that justifies an immediate notification update. */
    public static final int NOTIFY_PERCENT_STEP = 1;
    /** Heartbeat refresh cadence while a job runs. */
    public static final long HEARTBEAT_MS = 2000;

    private final Kind kind;
    private Status status = Status.RUNNING;
    private float fraction;
    private String stage = "";
    private String detail = "";
    private boolean cancelRequested;
    private int lastNotifiedPercent = -1;
    private long lastNotifiedAtMs = Long.MIN_VALUE;
    private long startedAtMs = -1;
    private long firstProgressAtMs = -1;
    private float firstProgressFraction;

    public WorkState(Kind kind) {
        this.kind = kind;
    }

    public Kind kind() { return kind; }

    public synchronized Status status() { return status; }

    public synchronized boolean isRunning() { return status == Status.RUNNING; }

    public synchronized boolean isTerminal() { return status != Status.RUNNING; }

    public synchronized float fraction() { return fraction; }

    public synchronized String stage() { return stage; }

    /** Extra line such as "segment 3 of 12" (may be empty). */
    public synchronized String detail() { return detail; }

    public synchronized void setDetail(String newDetail) {
        detail = newDetail != null ? newDetail : "";
    }

    public synchronized int percent() {
        return Math.round(fraction * 100f);
    }

    /** Marks the job start (first call wins). */
    public synchronized void markStarted(long nowMs) {
        if (startedAtMs < 0) startedAtMs = nowMs;
    }

    public synchronized long elapsedMs(long nowMs) {
        if (startedAtMs < 0) return 0;
        return Math.max(0, nowMs - startedAtMs);
    }

    /**
     * Estimated remaining milliseconds from the observed rate, or -1
     * while there is too little progress to estimate honestly.
     */
    public synchronized long etaMs(long nowMs) {
        if (status != Status.RUNNING) return 0;
        if (firstProgressAtMs < 0 || fraction <= firstProgressFraction
                || fraction >= 1f) {
            return -1;
        }
        float done = fraction - firstProgressFraction;
        if (done < 0.01f) return -1;
        long spent = nowMs - firstProgressAtMs;
        if (spent <= 0) return -1;
        double rate = done / (double) spent; // fraction per ms
        return Math.max(0, Math.round((1.0 - fraction) / rate));
    }

    /**
     * Heartbeat tick from the service: returns true when the progress
     * notification / in-app screen should refresh now even though the
     * fraction may not have moved (elapsed and ETA keep changing).
     */
    public synchronized boolean heartbeat(long nowMs) {
        if (status != Status.RUNNING) return false;
        markStarted(nowMs);
        if (nowMs - lastNotifiedAtMs >= HEARTBEAT_MS) {
            lastNotifiedAtMs = nowMs;
            lastNotifiedPercent = percent();
            return true;
        }
        return false;
    }

    /**
     * Records progress. Fraction is clamped to 0..1 and never moves
     * backwards; updates after a terminal state are ignored.
     * Returns true when the progress notification should be refreshed
     * now (first update, percent changed, stage changed, or the
     * throttle gap elapsed).
     */
    public synchronized boolean report(float newFraction, String newStage,
                                       long nowMs) {
        if (status != Status.RUNNING) return false;
        markStarted(nowMs);
        float clamped = Math.max(0f, Math.min(1f, newFraction));
        boolean stageChanged = newStage != null && !newStage.equals(stage);
        if (clamped > fraction) fraction = clamped;
        if (newStage != null) stage = newStage;
        if (firstProgressAtMs < 0 && fraction > 0f && fraction < 1f) {
            firstProgressAtMs = nowMs;
            firstProgressFraction = fraction;
        }
        int pct = percent();
        boolean due = lastNotifiedPercent < 0
                || stageChanged
                || Math.abs(pct - lastNotifiedPercent) >= NOTIFY_PERCENT_STEP
                || nowMs - lastNotifiedAtMs >= NOTIFY_MIN_GAP_MS;
        if (due) {
            lastNotifiedPercent = pct;
            lastNotifiedAtMs = nowMs;
        }
        return due;
    }

    /** Requests cancellation. Idempotent; no-op once terminal. */
    public synchronized boolean requestCancel() {
        if (status != Status.RUNNING || cancelRequested) return false;
        cancelRequested = true;
        return true;
    }

    public synchronized boolean isCancelRequested() { return cancelRequested; }

    /**
     * Moves to a terminal state exactly once. Returns true only for the
     * call that actually transitioned, so completion notifications and
     * cleanup can never fire twice.
     */
    public synchronized boolean finish(Status terminal) {
        if (status != Status.RUNNING || terminal == Status.RUNNING) {
            return false;
        }
        status = terminal;
        if (terminal == Status.DONE) fraction = 1f;
        return true;
    }

    /** Foreground-service type family for this kind of work. */
    public boolean isDataSync() {
        return kind == Kind.DOWNLOAD;
    }
}
