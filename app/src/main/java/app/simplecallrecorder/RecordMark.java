package app.simplecallrecorder;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * The app's mark, a ring with a dot in the middle, as on the launcher icon. The dot is grey
 * until calls can be recorded and red after that.
 */
public class RecordMark extends View {

    private static final long ARM_MS = 1100;

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pulse = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ArgbEvaluator argb = new ArgbEvaluator();
    private final int offColor;
    private final int onColor;

    private float armed;            // 0 = grey dot, 1 = red dot
    private float dotScale = 1f;
    private float pulseProgress = -1f;   // 0..1 while a pulse spreads out from the dot
    private ValueAnimator animator;

    public RecordMark(Context context, AttributeSet attrs) {
        super(context, attrs);
        offColor = context.getColor(R.color.c_outline_variant);
        onColor = context.getColor(R.color.c_record);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(context.getColor(R.color.c_on_surface));
        pulse.setStyle(Paint.Style.STROKE);
        pulse.setColor(onColor);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    boolean isArmed() {
        return armed == 1f;
    }

    /** Grey or red dot. Turning red can animate: the dot swells and a pulse spreads out once. */
    void setArmed(boolean on, boolean animate) {
        if (animator != null) animator.cancel();
        animator = null;
        if (!on || !animate || !ValueAnimator.areAnimatorsEnabled()) {
            armed = on ? 1f : 0f;
            dotScale = 1f;
            pulseProgress = -1f;
            invalidate();
            return;
        }
        float startArmed = armed;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(ARM_MS);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            // 0–30%: the colour fills in while the dot swells; 30–55%: it settles back.
            float fill = Math.min(1f, t / 0.3f);
            armed = startArmed + (1f - startArmed) * easeOut(fill);
            if (t < 0.3f) dotScale = 1f + 0.18f * easeOut(t / 0.3f);
            else if (t < 0.55f) dotScale = 1.18f - 0.18f * easeInOut((t - 0.3f) / 0.25f);
            else dotScale = 1f;
            // 20–100%: one pulse spreads from the dot to the ring and fades.
            pulseProgress = t < 0.2f ? -1f : easeOut((t - 0.2f) / 0.8f);
            if (t >= 1f) pulseProgress = -1f;
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) animator.end();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float size = Math.min(getWidth() - getPaddingLeft() - getPaddingRight(),
                getHeight() - getPaddingTop() - getPaddingBottom());
        float cx = getPaddingLeft() + (getWidth() - getPaddingLeft() - getPaddingRight()) / 2f;
        float cy = getPaddingTop() + (getHeight() - getPaddingTop() - getPaddingBottom()) / 2f;

        // Proportions of the launcher icon: ring 48 wide with a 5 stroke, dot 26 wide.
        float stroke = size * 5f / 53f;
        float ringRadius = (size - stroke) / 2f;
        float dotRadius = size * 13f / 53f;

        if (pulseProgress >= 0f) {
            float inner = ringRadius - stroke / 2f;
            float r = dotRadius + (inner - dotRadius) * pulseProgress;
            pulse.setStrokeWidth(stroke * 0.6f * (1f - pulseProgress) + 1f);
            pulse.setAlpha(Math.round(200 * (1f - pulseProgress)));
            canvas.drawCircle(cx, cy, r, pulse);
        }

        ring.setStrokeWidth(stroke);
        canvas.drawCircle(cx, cy, ringRadius, ring);

        dot.setColor((int) argb.evaluate(armed, offColor, onColor));
        canvas.drawCircle(cx, cy, dotRadius * dotScale, dot);
    }

    private static float easeOut(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private static float easeInOut(float t) {
        return t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3) / 2f;
    }
}
