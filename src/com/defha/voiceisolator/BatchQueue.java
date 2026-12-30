package com.defha.voiceisolator;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure queue logic for batch separation (unit-testable): files run
 * one at a time, a failure is recorded with its reason and skipped
 * without stopping the rest, pending files can be cancelled
 * individually, and the whole queue can be cancelled at once.
 * The Android side (picking, decoding, separating) lives in
 * MainActivity; this class owns only the state rules.
 */
public final class BatchQueue {
    public enum Status { PENDING, RUNNING, DONE, FAILED, CANCELLED }

    public static final class Item {
        public final String name;
        public Status status = Status.PENDING;
        public String error;
        public String resultId;
        public float fraction;

        Item(String name) {
            this.name = name;
        }
    }

    private final List<Item> items = new ArrayList<Item>();
    private boolean cancelAllRequested;

    public synchronized Item add(String name) {
        Item item = new Item(name != null ? name : "");
        items.add(item);
        return item;
    }

    public synchronized List<Item> items() {
        return new ArrayList<Item>(items);
    }

    public synchronized int size() {
        return items.size();
    }

    /**
     * Marks the next pending item running and returns it, or null
     * when nothing is left (or the whole queue was cancelled, in
     * which case remaining pending items become cancelled).
     */
    public synchronized Item next() {
        if (cancelAllRequested) {
            for (Item item : items) {
                if (item.status == Status.PENDING) {
                    item.status = Status.CANCELLED;
                }
            }
            return null;
        }
        for (Item item : items) {
            if (item.status == Status.PENDING) {
                item.status = Status.RUNNING;
                item.fraction = 0f;
                return item;
            }
        }
        return null;
    }

    public synchronized void report(Item item, float fraction) {
        if (item == null || item.status != Status.RUNNING) return;
        item.fraction = Math.max(0f, Math.min(1f, fraction));
    }

    public synchronized void done(Item item, String resultId) {
        if (item == null) return;
        item.status = Status.DONE;
        item.fraction = 1f;
        item.resultId = resultId;
    }

    /** Records a failure; the queue continues with the next file. */
    public synchronized void failed(Item item, String error) {
        if (item == null) return;
        item.status = Status.FAILED;
        item.error = error;
    }

    public synchronized void cancelled(Item item) {
        if (item == null) return;
        item.status = Status.CANCELLED;
    }

    /**
     * Cancels one pending file. Returns true when it was pending
     * (the running file is cancelled through the work service).
     */
    public synchronized boolean cancelPending(Item item) {
        if (item == null || item.status != Status.PENDING) return false;
        item.status = Status.CANCELLED;
        return true;
    }

    /** Cancels everything not finished; running work stops via flag. */
    public synchronized void cancelAll() {
        cancelAllRequested = true;
        for (Item item : items) {
            if (item.status == Status.PENDING) {
                item.status = Status.CANCELLED;
            }
        }
    }

    public synchronized boolean isCancelAllRequested() {
        return cancelAllRequested;
    }

    public synchronized int count(Status status) {
        int n = 0;
        for (Item item : items) if (item.status == status) n++;
        return n;
    }

    /** 1-based index of the running (or next) file, for display. */
    public synchronized int currentIndex() {
        int idx = 0;
        for (Item item : items) {
            idx++;
            if (item.status == Status.RUNNING) return idx;
        }
        return Math.min(items.size(), count(Status.DONE)
                + count(Status.FAILED) + count(Status.CANCELLED) + 1);
    }

    /** Overall 0..1 progress across the whole queue. */
    public synchronized float overallFraction() {
        if (items.isEmpty()) return 1f;
        float sum = 0f;
        for (Item item : items) {
            switch (item.status) {
                case DONE:
                case FAILED:
                case CANCELLED:
                    sum += 1f;
                    break;
                case RUNNING:
                    sum += item.fraction;
                    break;
                default:
                    break;
            }
        }
        return Math.max(0f, Math.min(1f, sum / items.size()));
    }

    public synchronized boolean isFinished() {
        for (Item item : items) {
            if (item.status == Status.PENDING
                    || item.status == Status.RUNNING) {
                return false;
            }
        }
        return true;
    }
}
