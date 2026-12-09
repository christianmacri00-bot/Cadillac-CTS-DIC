package io.github.banks4004.ctsdic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * The g-meter beside the car: a dot inside rings at 0.5 g and 1 g, placed where the force on the
 * driver points: braking moves it up, accelerating down, a right turn to the left. Sideways g is the
 * ABS module's (CarStatus.latG), fore-aft g comes from how fast the speed changes (CarStatus.lonG).
 * The dot glides to each new reading, and a faint trail shows the last second. The figure under the
 * rings is the total. A red diamond keeps the peaks: the furthest the dot has gone right, left, up and
 * down, joined corner to corner. The peaks are saved (DashPrefs) and a hold on the meter clears them.
 */
final class GMeterView extends View {

    private static final float FULL_G = 1.0f;        // the outer ring
    private static final float EASE_S = 0.12f;
    private static final int TRAIL = 24;

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cross = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trail = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint value = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint peak = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path diamond = new Path();
    // The peaks, in g, each >= 0: right, left, down (speeding up), up (braking) on screen.
    private float peakR, peakL, peakD, peakU;
    private boolean peaksDirty;
    private long lastSave;
    private final float[] tx = new float[TRAIL], ty = new float[TRAIL];
    private int trailHead, trailN;
    private float x, y;                                // shown, in g (x right, y down on screen)
    private float targetX, targetY;
    private long lastFrame, lastTrail;

    private final Palette pal;

    GMeterView(Context c, Palette pal) {
        super(c);
        this.pal = pal;
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(pal.ink(0x40));
        cross.setStyle(Paint.Style.STROKE);
        cross.setColor(pal.ink(0x1F));
        trail.setColor(pal.text);
        value.setColor(pal.text);
        value.setTextAlign(Paint.Align.CENTER);
        peak.setStyle(Paint.Style.STROKE);
        peak.setStrokeJoin(Paint.Join.ROUND);
        peak.setColor(pal.alert);
        float[] saved = DashPrefs.gPeaks(c);
        peakR = saved[0];
        peakL = saved[1];
        peakD = saved[2];
        peakU = saved[3];
    }

    /** Clears the peak diamond (a hold on the meter). */
    void resetPeaks() {
        peakR = peakL = peakD = peakU = 0f;
        DashPrefs.setGPeaks(getContext(), new float[] {0f, 0f, 0f, 0f});
        peaksDirty = false;
        invalidate();
    }

    /** Pushes each peak out to the shown dot (eased, so one stray reading can't set a peak). */
    private void notePeaks(long now) {
        float gx = Math.max(-FULL_G, Math.min(FULL_G, x)), gy = Math.max(-FULL_G, Math.min(FULL_G, y));
        if (gx > peakR) { peakR = gx; peaksDirty = true; }
        if (-gx > peakL) { peakL = -gx; peaksDirty = true; }
        if (gy > peakD) { peakD = gy; peaksDirty = true; }
        if (-gy > peakU) { peakU = -gy; peaksDirty = true; }
        if (peaksDirty && now - lastSave > 2000) {     // saved at most every 2 s
            lastSave = now;
            peaksDirty = false;
            DashPrefs.setGPeaks(getContext(), new float[] {peakR, peakL, peakD, peakU});
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (peaksDirty) {
            DashPrefs.setGPeaks(getContext(), new float[] {peakR, peakL, peakD, peakU});
            peaksDirty = false;
        }
        super.onDetachedFromWindow();
    }

    /** The latest forces, in g: sideways (+ = turning right) and fore-aft (+ = speeding up). */
    void setForces(float lateral, float longitudinal) {
        targetX = -lateral;                            // a right turn pushes you left
        targetY = longitudinal;                        // speeding up pushes you back (down here)
        postInvalidateOnAnimation();
    }

    @Override
    protected void onDraw(Canvas c) {
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.1f, (now - lastFrame) / 1000f);
        lastFrame = now;
        float k = 1f - (float) Math.exp(-dt / EASE_S);
        x += (targetX - x) * k;
        y += (targetY - y) * k;
        if (now - lastTrail > 40) {                    // ~1 s of trail at 25 points a second
            lastTrail = now;
            trailHead = (trailHead + 1) % TRAIL;
            tx[trailHead] = x;
            ty[trailHead] = y;
            trailN = Math.min(trailN + 1, TRAIL);
        }
        notePeaks(now);

        float d = getResources().getDisplayMetrics().density;
        float labelH = 34 * d;
        float size = Math.min(getWidth(), getHeight() - labelH);
        float r = size / 2f - 2 * d;
        float cx = getWidth() / 2f, cy = size / 2f;
        ring.setStrokeWidth(1.2f * d);
        cross.setStrokeWidth(1f * d);
        c.drawCircle(cx, cy, r, ring);
        c.drawCircle(cx, cy, r * 0.5f / FULL_G, ring);
        c.drawLine(cx - r, cy, cx + r, cy, cross);
        c.drawLine(cx, cy - r, cx, cy + r, cross);

        // The peak diamond: right, down, left, up, joined.
        if (peakR + peakL + peakD + peakU > 0.02f) {
            peak.setStrokeWidth(2f * d);
            diamond.rewind();
            diamond.moveTo(cx + peakR / FULL_G * r, cy);
            diamond.lineTo(cx, cy + peakD / FULL_G * r);
            diamond.lineTo(cx - peakL / FULL_G * r, cy);
            diamond.lineTo(cx, cy - peakU / FULL_G * r);
            diamond.close();
            c.drawPath(diamond, peak);
        }

        // The trail, fading out behind the dot.
        for (int i = trailN - 1; i >= 1; i--) {
            int idx = (trailHead - i + TRAIL) % TRAIL;
            float a = 1f - i / (float) TRAIL;
            trail.setAlpha((int) (70 * a * a));
            float[] p = place(tx[idx], ty[idx], cx, cy, r);
            c.drawCircle(p[0], p[1], 2.2f * d, trail);
        }

        float[] p = place(x, y, cx, cy, r);
        float dr = 7 * d;
        dot.setShader(new RadialGradient(p[0], p[1], dr * 2.4f,
            new int[] {pal.ink(0xFF), pal.ink(pal.light ? 0x30 : 0x66), pal.ink(0)}, new float[] {0f, 0.35f, 1f},
            Shader.TileMode.CLAMP));
        c.drawCircle(p[0], p[1], dr * 2.4f, dot);       // soft halo
        dot.setShader(null);
        dot.setColor(pal.light ? pal.text : 0xFFFFFFFF);
        c.drawCircle(p[0], p[1], dr * 0.7f, dot);

        float g = (float) Math.hypot(targetX, targetY);
        value.setTextSize(20 * d);
        c.drawText(String.format(java.util.Locale.US, "%.2f g", g), cx, size + 22 * d, value);

        if (Math.abs(targetX - x) > 0.002f || Math.abs(targetY - y) > 0.002f || trailN > 0
            && (Math.abs(tx[trailHead] - tx[(trailHead + 1) % TRAIL]) > 0.002f
            || Math.abs(ty[trailHead] - ty[(trailHead + 1) % TRAIL]) > 0.002f)) {
            postInvalidateOnAnimation();                // still gliding, or the trail still fading
        }
    }

    /** A reading in g to a point in the dial, held inside the outer ring. */
    private static float[] place(float gx, float gy, float cx, float cy, float r) {
        float m = (float) Math.hypot(gx, gy);
        float s = m > FULL_G ? FULL_G / m : 1f;
        return new float[] {cx + gx * s / FULL_G * r, cy + gy * s / FULL_G * r};
    }
}
