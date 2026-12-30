package com.defha.voiceisolator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Waveform with the played part accented and a playhead line. On the
 * prepare screen it is display-only (the trim timeline owns the
 * gestures); on the result screen each track gets one under its
 * slider, tappable/draggable to seek, fading with the slider gain.
 */
public final class WavePreviewView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    public interface SeekListener {
        void onSeekFraction(float fraction);
    }

    private float[] peaks;
    private float progress;
    private float gainAlpha = 1f;
    private SeekListener seekListener;
    private int cAccent = Color.parseColor("#007AFF");
    private int cWave = Color.parseColor("#8E8E93");
    private int cBg = Color.parseColor("#1C1C1E");

    public WavePreviewView(Context context) {
        super(context);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
    }

    public void setColors(int accent, int wave, int bg) {
        cAccent = accent;
        cWave = wave;
        cBg = bg;
        invalidate();
    }

    public void setPeaks(float[] peaks) {
        this.peaks = peaks;
        invalidate();
    }

    /** 0..1 slider gain; the wave fades as its track is turned down. */
    public void setGainAlpha(float gain) {
        gainAlpha = gain < 0f ? 0f : (gain > 1f ? 1f : gain);
        invalidate();
    }

    public void setSeekListener(SeekListener listener) {
        seekListener = listener;
        setClickable(listener != null);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (seekListener == null) return super.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN
                || action == MotionEvent.ACTION_MOVE) {
            if (getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            float pad = dp(14);
            float span = Math.max(1f, getWidth() - pad * 2);
            float fraction = (event.getX() - pad) / span;
            if (fraction < 0f) fraction = 0f;
            if (fraction > 1f) fraction = 1f;
            setProgress(fraction);
            seekListener.onSeekFraction(fraction);
            return true;
        }
        return action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL
                || super.onTouchEvent(event);
    }

    public void setProgress(float fraction) {
        progress = fraction < 0f ? 0f : (fraction > 1f ? 1f : fraction);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(cBg);
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, dp(16), dp(16), paint);
        if (peaks == null || peaks.length == 0) return;
        float pad = dp(14);
        float mid = h / 2f;
        float maxHalf = h / 2f - dp(16);
        float cell = (w - pad * 2) / peaks.length;
        float barW = Math.max(2f, cell * 0.55f);
        float playX = pad + progress * (w - pad * 2);
        for (int i = 0; i < peaks.length; i++) {
            float cx = pad + (i + 0.5f) * cell;
            float half = Math.max(dp(2), peaks[i] * maxHalf);
            paint.setColor(cx <= playX ? cAccent : cWave);
            paint.setAlpha(Math.round(255 * (0.22f + 0.78f * gainAlpha)));
            rect.set(cx - barW / 2f, mid - half, cx + barW / 2f, mid + half);
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint);
        }
        paint.setAlpha(255);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(dp(2));
        canvas.drawLine(playX, dp(8), playX, h - dp(8), paint);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
