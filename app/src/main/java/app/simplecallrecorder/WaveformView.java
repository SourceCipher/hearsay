package app.simplecallrecorder;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.SeekBar;

/**
 * The recording drawn as an LCD level meter: columns of little segments, loud parts taller.
 * Every segment is faintly there, unlit; the part already played is lit darkest.
 * Tap or drag to move through the recording.
 */
public class WaveformView extends View {

    interface Listener {
        /** The finger is on the waveform at this point, from 0 to 1. */
        void onScrub(float fraction);

        /** The finger was lifted: jump here. */
        void onSeek(float fraction);
    }

    private static final float ACCESSIBILITY_STEP = 0.05f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF segment = new RectF();
    private final float columnWidth;
    private final float columnGap;
    private final float segmentHeight;
    private final float segmentGap;
    private final int playedColor;
    private final int unplayedColor;
    private final int unlitColor;

    private float[] levels;          // 0..1, or null while unknown
    private float grow = 1f;         // 0..1 while the bars grow in
    private float progress;          // 0..1
    private boolean dragging;
    private float dragPosition;
    private Listener listener;
    private ValueAnimator growAnimator;

    public WaveformView(Context context, AttributeSet attrs) {
        super(context, attrs);
        float dp = getResources().getDisplayMetrics().density;
        columnWidth = 5 * dp;
        columnGap = 2.5f * dp;
        segmentHeight = 3 * dp;
        segmentGap = 1.5f * dp;
        playedColor = context.getColor(R.color.c_lcd_ink);
        unplayedColor = context.getColor(R.color.c_wave_unplayed);
        unlitColor = context.getColor(R.color.c_lcd_unlit);
        setFocusable(true);
        setClickable(true);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    /**
     * Moves each bar from its current height to the new one, so a change to the sound shows
     * where it happened. Grows the bars in if none are shown yet.
     */
    void morphTo(float[] newLevels) {
        if (levels == null || newLevels == null || levels.length != newLevels.length || grow < 1f) {
            setLevels(newLevels, newLevels != null && levels == null);
            return;
        }
        if (growAnimator != null) growAnimator.cancel();
        float[] from = levels.clone();
        float[] shown = new float[from.length];
        levels = shown;
        growAnimator = ValueAnimator.ofFloat(0f, 1f);
        growAnimator.setDuration(450);
        growAnimator.setInterpolator(new DecelerateInterpolator());
        growAnimator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            for (int i = 0; i < shown.length; i++) shown[i] = from[i] + (newLevels[i] - from[i]) * t;
            invalidate();
        });
        growAnimator.start();
    }

    void setLevels(float[] newLevels, boolean animate) {
        if (growAnimator != null) growAnimator.cancel();
        levels = newLevels;
        if (animate && newLevels != null) {
            growAnimator = ValueAnimator.ofFloat(0f, 1f);
            growAnimator.setDuration(350);
            growAnimator.setInterpolator(new DecelerateInterpolator());
            growAnimator.addUpdateListener(a -> {
                grow = (float) a.getAnimatedValue();
                invalidate();
            });
            growAnimator.start();
        } else {
            grow = 1f;
        }
        invalidate();
    }

    void setProgress(float fraction) {
        if (dragging) return;
        progress = clamp(fraction);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float left = getPaddingLeft();
        float width = getWidth() - left - getPaddingRight();
        float height = getHeight() - getPaddingTop() - getPaddingBottom();
        if (width <= 0 || height <= 0) return;

        int count = Math.max(1, (int) ((width + columnGap) / (columnWidth + columnGap)));
        float step = (width - columnWidth) / Math.max(1, count - 1);
        int rows = Math.max(1, (int) ((height + segmentGap) / (segmentHeight + segmentGap)));
        float bottom = getPaddingTop() + height;
        float playedUpTo = left + (dragging ? dragPosition : progress) * width;

        for (int i = 0; i < count; i++) {
            float x = left + i * step;
            // At least one segment lit, so quiet parts still show where the recording is.
            int lit = Math.max(1, Math.round(levelFor(i, count) * grow * rows));
            int litColor = x + columnWidth / 2f <= playedUpTo ? playedColor : unplayedColor;
            for (int r = 0; r < rows; r++) {
                float y = bottom - (r + 1) * segmentHeight - r * segmentGap;
                segment.set(x, y, x + columnWidth, y + segmentHeight);
                paint.setColor(r < lit ? litColor : unlitColor);
                canvas.drawRect(segment, paint);
            }
        }
    }

    /** The loudest level among the points that fall under bar {@code i}. */
    private float levelFor(int i, int count) {
        if (levels == null || levels.length == 0) return 0f;
        int n = levels.length;
        int from = (int) ((long) i * n / count);
        int to = Math.max(from + 1, (int) ((long) (i + 1) * n / count));
        float max = 0f;
        for (int j = from; j < to && j < n; j++) max = Math.max(max, levels[j]);
        return max;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        float width = getWidth() - getPaddingLeft() - getPaddingRight();
        float fraction = clamp((event.getX() - getPaddingLeft()) / Math.max(1f, width));
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                dragPosition = fraction;
                if (listener != null) listener.onScrub(fraction);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging) return false;
                dragPosition = fraction;
                if (listener != null) listener.onScrub(fraction);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging) return false;
                dragging = false;
                progress = fraction;
                if (listener != null) listener.onSeek(fraction);
                performClick();
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                if (listener != null) listener.onSeek(progress);
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    // Screen readers treat the waveform as a slider.

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(SeekBar.class.getName());
        info.setRangeInfo(new AccessibilityNodeInfo.RangeInfo(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, progress * 100f));
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle arguments) {
        float target;
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
            target = progress + ACCESSIBILITY_STEP;
        } else if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            target = progress - ACCESSIBILITY_STEP;
        } else if (action == android.R.id.accessibilityActionSetProgress && arguments != null) {
            target = arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) / 100f;
        } else {
            return super.performAccessibilityAction(action, arguments);
        }
        progress = clamp(target);
        if (listener != null) listener.onSeek(progress);
        invalidate();
        return true;
    }

    private static float clamp(float f) {
        return Math.max(0f, Math.min(1f, f));
    }
}
