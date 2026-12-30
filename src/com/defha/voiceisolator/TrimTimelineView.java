package com.defha.voiceisolator;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.List;

/**
 * CapCut-style trim timeline: a filmstrip of video thumbnails (or a
 * waveform for audio) with two draggable selection handles and a
 * playhead. Time runs left-to-right like every editor, even though
 * the rest of the app is RTL. All range math lives in
 * {@link TrimSelection}; this view only draws and reports gestures.
 */
public final class TrimTimelineView extends View {
    public interface Listener {
        /** A handle or the playhead moved; preview should follow. */
        void onScrub(long positionMs);
        /** Gesture finished. */
        void onScrubEnd(long positionMs);
    }

    private static final int DRAG_NONE = 0;
    private static final int DRAG_START = 1;
    private static final int DRAG_END = 2;
    private static final int DRAG_PLAYHEAD = 3;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Rect srcRect = new Rect();

    private TrimSelection selection;
    private List<Bitmap> thumbnails;
    private float[] peaks;
    private Listener listener;
    private int dragMode = DRAG_NONE;

    private int cAccent = Color.parseColor("#007AFF");
    private int cTrack = Color.parseColor("#3A3A3C");
    private int cWave = Color.parseColor("#8E8E93");

    public TrimTimelineView(Context context) {
        super(context);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
    }

    public void setColors(int accent, int track, int wave) {
        cAccent = accent;
        cTrack = track;
        cWave = wave;
        invalidate();
    }

    public void setSelection(TrimSelection selection) {
        this.selection = selection;
        invalidate();
    }

    public void setThumbnails(List<Bitmap> thumbnails) {
        this.thumbnails = thumbnails;
        invalidate();
    }

    public void setPeaks(float[] peaks) {
        this.peaks = peaks;
        invalidate();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void refresh() {
        invalidate();
    }

    private float handleWidth() {
        return dp(16);
    }

    private float trackLeft() {
        return handleWidth();
    }

    private float trackRight() {
        return getWidth() - handleWidth();
    }

    private float xOf(long ms) {
        if (selection == null) return trackLeft();
        return trackLeft() + selection.fractionOf(ms)
                * (trackRight() - trackLeft());
    }

    private long msAtX(float x) {
        float span = Math.max(1f, trackRight() - trackLeft());
        return selection.msAtFraction((x - trackLeft()) / span);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float left = trackLeft();
        float right = trackRight();
        float top = dp(4);
        float bottom = h - dp(4);

        // Track background + filmstrip / waveform.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(cTrack);
        rect.set(left, top, right, bottom);
        canvas.drawRoundRect(rect, dp(8), dp(8), paint);

        if (thumbnails != null && !thumbnails.isEmpty()) {
            int n = thumbnails.size();
            float cell = (right - left) / n;
            for (int i = 0; i < n; i++) {
                Bitmap bmp = thumbnails.get(i);
                if (bmp == null || bmp.isRecycled()) continue;
                // Center-crop the frame into its cell.
                float cellRatio = cell / (bottom - top);
                float bmpRatio = (float) bmp.getWidth() / bmp.getHeight();
                int sw = bmp.getWidth();
                int sh = bmp.getHeight();
                if (bmpRatio > cellRatio) {
                    sw = Math.round(sh * cellRatio);
                } else {
                    sh = Math.round(sw / cellRatio);
                }
                srcRect.set((bmp.getWidth() - sw) / 2, (bmp.getHeight() - sh) / 2,
                        (bmp.getWidth() + sw) / 2, (bmp.getHeight() + sh) / 2);
                rect.set(left + i * cell, top, left + (i + 1) * cell, bottom);
                canvas.drawBitmap(bmp, srcRect, rect, paint);
            }
        } else if (peaks != null && peaks.length > 0) {
            paint.setColor(cWave);
            float mid = (top + bottom) / 2f;
            float maxHalf = (bottom - top) / 2f - dp(4);
            float cell = (right - left) / peaks.length;
            float barW = Math.max(1.5f, cell * 0.55f);
            for (int i = 0; i < peaks.length; i++) {
                float half = Math.max(dp(1.5f), peaks[i] * maxHalf);
                float cx = left + (i + 0.5f) * cell;
                rect.set(cx - barW / 2f, mid - half, cx + barW / 2f, mid + half);
                canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint);
            }
        }

        if (selection == null || selection.durationMs() <= 0) return;
        float selLeft = xOf(selection.startMs());
        float selRight = xOf(selection.endMs());

        // Dim everything outside the selection.
        paint.setColor(Color.argb(165, 0, 0, 0));
        rect.set(left, top, selLeft, bottom);
        canvas.drawRect(rect, paint);
        rect.set(selRight, top, right, bottom);
        canvas.drawRect(rect, paint);

        // Selection border + handles.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2.5f));
        paint.setColor(cAccent);
        rect.set(selLeft, top, selRight, bottom);
        canvas.drawRoundRect(rect, dp(8), dp(8), paint);
        paint.setStyle(Paint.Style.FILL);
        drawHandle(canvas, selLeft, top, bottom, true);
        drawHandle(canvas, selRight, top, bottom, false);

        // Playhead.
        float px = xOf(selection.playheadMs());
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(dp(2.5f));
        canvas.drawLine(px, top - dp(2), px, bottom + dp(2), paint);
        canvas.drawCircle(px, top - dp(2), dp(4), paint);
    }

    private void drawHandle(Canvas canvas, float edgeX, float top,
                            float bottom, boolean isStart) {
        float hw = handleWidth();
        float x0 = isStart ? edgeX - hw : edgeX;
        paint.setColor(cAccent);
        rect.set(x0, top, x0 + hw, bottom);
        canvas.drawRoundRect(rect, dp(6), dp(6), paint);
        // Grip lines.
        paint.setColor(Color.WHITE);
        float cx = x0 + hw / 2f;
        float mid = (top + bottom) / 2f;
        paint.setStrokeWidth(dp(2));
        canvas.drawLine(cx - dp(2.5f), mid - dp(9), cx - dp(2.5f), mid + dp(9), paint);
        canvas.drawLine(cx + dp(2.5f), mid - dp(9), cx + dp(2.5f), mid + dp(9), paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (selection == null || selection.durationMs() <= 0) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                float x = event.getX();
                float startX = xOf(selection.startMs());
                float endX = xOf(selection.endMs());
                float grab = dp(28);
                if (Math.abs(x - startX) <= grab
                        && Math.abs(x - startX) <= Math.abs(x - endX)) {
                    dragMode = DRAG_START;
                } else if (Math.abs(x - endX) <= grab) {
                    dragMode = DRAG_END;
                } else {
                    dragMode = DRAG_PLAYHEAD;
                }
                applyDrag(x);
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (dragMode != DRAG_NONE) applyDrag(event.getX());
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragMode != DRAG_NONE && listener != null) {
                    listener.onScrubEnd(selection.playheadMs());
                }
                dragMode = DRAG_NONE;
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                }
                performClick();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void applyDrag(float x) {
        long ms = msAtX(x);
        long applied;
        if (dragMode == DRAG_START) {
            applied = selection.moveStart(ms);
        } else if (dragMode == DRAG_END) {
            applied = selection.moveEnd(ms);
        } else {
            applied = selection.movePlayhead(ms);
        }
        invalidate();
        if (listener != null) listener.onScrub(applied);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
