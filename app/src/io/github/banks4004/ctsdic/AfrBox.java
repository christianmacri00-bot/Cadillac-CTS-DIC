package io.github.banks4004.ctsdic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The wideband AFR beside the car, above the launch timers and in the same kind of box: a caption,
 * the reading on a four-digit seven-segment display (unlit segments faintly visible, as on a real LED
 * display), and the richest and leanest readings under it.
 *
 * The board sends the Zt-3's output in millivolts ("@AFR <afr x 100> <mV>", see CarStatus.onAfr); the
 * scale, calibration and colors are the app's own (Settings → Readouts → Wideband AFR), so a change on
 * the Zt-3 needs no new firmware. Tap switches AFR and lambda; a hold clears the peaks (MainActivity).
 *
 * The digits blend blue (rich) through green (stoichiometric, 14.7) to red (lean), fully blue at the
 * rich end and fully red at the lean end set in Settings.
 */
final class AfrBox extends LinearLayout {

    static final double STOICH = 14.7;      // gasoline
    static final long FRESH_MS = 1000;      // no reading for this long: "--.--"

    private final TextView caption, sub;
    private final Segments digits;
    private final GradientDrawable frame = new GradientDrawable();
    private final Palette pal;

    AfrBox(Context c, Palette pal) {
        super(c);
        this.pal = pal;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = AlertOverlay.dp(c, 10);
        setPadding(pad, pad, pad, pad);
        frame.setCornerRadius(AlertOverlay.dp(c, 14));
        frame.setColor(pal.light ? pal.card : 0x0DFFFFFF);
        frame.setStroke(Math.max(1, AlertOverlay.dp(c, 1)), pal.ink(0x40));
        setBackground(frame);
        caption = text(c, 12, pal.label);
        caption.setLetterSpacing(0.12f);
        digits = new Segments(c);
        LayoutParams dLp = new LayoutParams(LayoutParams.MATCH_PARENT, AlertOverlay.dp(c, 44));
        dLp.topMargin = AlertOverlay.dp(c, 4);
        dLp.bottomMargin = AlertOverlay.dp(c, 4);
        addView(digits, dLp);
        sub = text(c, 12, pal.label);
        sub.setLetterSpacing(0.06f);
    }

    private TextView text(Context c, int sp, int color) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setSingleLine();
        addView(t);
        return t;
    }

    /** The settings that turn millivolts into AFR and AFR into a color (all AFR x 100). */
    static final class Scale {
        int at0V, at5V, richEnd, leanEnd;
        int calRichAt, calRichFix, calLeanAt, calLeanFix;      // the two-point calibration
        boolean lambda;

        static Scale of(Context c) {
            Scale s = new Scale();
            s.at0V = AppSettings.afr(c, AppSettings.AFR_AT_0V);
            s.at5V = AppSettings.afr(c, AppSettings.AFR_AT_5V);
            s.calRichAt = AppSettings.afr(c, AppSettings.AFR_CAL_RICH_AT);
            s.calRichFix = AppSettings.afr(c, AppSettings.AFR_CAL_RICH_FIX);
            s.calLeanAt = AppSettings.afr(c, AppSettings.AFR_CAL_LEAN_AT);
            s.calLeanFix = AppSettings.afr(c, AppSettings.AFR_CAL_LEAN_FIX);
            s.richEnd = AppSettings.afr(c, AppSettings.AFR_RICH_END);
            s.leanEnd = AppSettings.afr(c, AppSettings.AFR_LEAN_END);
            s.lambda = AppSettings.afrLambda(c);
            return s;
        }

        /**
         * The calibrated AFR for a reading in millivolts: the Zt-3's scale, then the correction, which
         * is calRichFix at calRichAt and calLeanFix at calLeanAt, on a straight line through the two
         * (and carried on past them), so an error that grows across the range is taken out too.
         */
        double afr(int mv) {
            double raw = at0V + (at5V - at0V) * mv / 5000.0;
            double fix = calRichFix;
            if (calLeanAt > calRichAt) {
                fix += (calLeanFix - calRichFix) * (raw - calRichAt) / (double) (calLeanAt - calRichAt);
            }
            return (raw + fix) / 100.0;
        }
    }

    /** Shows the reading as it stands; s may be null (no service yet). */
    void show(CarStatus s, Scale sc, long now) {
        caption.setText(sc.lambda ? "LAMBDA" : "AFR");
        boolean fresh = s != null && s.afrMv >= 0 && now - s.afrAt < FRESH_MS;
        if (fresh) {
            double afr = sc.afr(s.afrMv);
            digits.set(value(afr, sc.lambda), color(afr, sc));
        } else {
            digits.set(null, pal.dim);
        }
        String rich = s != null && s.afrRichMv >= 0 ? value(sc.afr(s.afrRichMv), sc.lambda).trim() : "--";
        String lean = s != null && s.afrLeanMv >= 0 ? value(sc.afr(s.afrLeanMv), sc.lambda).trim() : "--";
        sub.setText("R " + rich + "   L " + lean);
    }

    /** Two decimals, as the display shows them: "14.70", " 9.85", " 1.00". */
    private static String value(double afr, boolean lambda) {
        double v = lambda ? afr / STOICH : afr;
        v = Math.max(0, Math.min(99.99, v));
        return String.format(Locale.US, "%5.2f", v);
    }

    /** Blue at or below the rich end, green at stoich, red at or above the lean end, blended between. */
    private int color(double afr, Scale sc) {
        double rich = Math.min(sc.richEnd / 100.0, STOICH - 0.1);
        double lean = Math.max(sc.leanEnd / 100.0, STOICH + 0.1);
        float hue;
        if (afr <= STOICH) {
            double f = clamp((afr - rich) / (STOICH - rich));
            hue = (float) (HUE_BLUE + (HUE_GREEN - HUE_BLUE) * f);
        } else {
            double f = clamp((afr - STOICH) / (lean - STOICH));
            hue = (float) (HUE_GREEN + (HUE_RED - HUE_GREEN) * f);
        }
        // Bright on the dark theme; deeper on the light one, so the digits read on a pale card.
        return Color.HSVToColor(new float[] {hue, pal.light ? 0.9f : 0.75f, pal.light ? 0.72f : 1f});
    }

    private static final float HUE_BLUE = 215f, HUE_GREEN = 140f, HUE_RED = 0f;

    private static double clamp(double f) {
        return f < 0 ? 0 : f > 1 ? 1 : f;
    }

    /**
     * Four seven-segment digits with the decimal point after the second, slanted a little like an LED
     * display. Unlit segments are drawn faintly; with no value, the display shows "--.--".
     */
    private final class Segments extends View {

        // a-g, the usual order: top, top right, bottom right, bottom, bottom left, top left, middle
        private final int[] glyphs = {
            0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F,   // 0-9
        };
        private static final int BLANK = 0, DASH = 0x40;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private String text;          // "dd.dd" with spaces for blanks, or null for dashes
        private int color;

        Segments(Context c) {
            super(c);
            paint.setStyle(Paint.Style.FILL);
        }

        void set(String text, int color) {
            boolean same = color == this.color && (text == null ? this.text == null : text.equals(this.text));
            this.text = text;
            this.color = color;
            if (!same) {
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight() - getPaddingTop() - getPaddingBottom();
            float w = getWidth() - getPaddingLeft() - getPaddingRight();
            // digit width from the height, shrunk if four of them (and their gaps) don't fit
            float dw = h * 0.52f;
            float gap = dw * 0.32f;
            float total = 4 * dw + 3 * gap;
            if (total > w * 0.96f) {
                float k = w * 0.96f / total;
                dw *= k;
                gap *= k;
                total *= k;
                h = dw / 0.52f;
            }
            float t = dw * 0.18f;                         // segment thickness
            float x0 = getPaddingLeft() + (w - total) / 2;
            float y0 = getPaddingTop() + (getHeight() - getPaddingTop() - getPaddingBottom() - h) / 2;
            int ghost = pal.ink(pal.light ? 0x12 : 0x16);
            int lit = text != null ? color : pal.dim;

            canvas.save();
            canvas.skew(-0.08f, 0);                       // the slant, kept about the display's middle
            canvas.translate(0.08f * (y0 + h / 2), 0);
            for (int i = 0; i < 4; i++) {
                int bits;
                if (text == null) {
                    bits = DASH;
                } else {
                    char ch = text.charAt(i < 2 ? i : i + 1);     // skip the '.'
                    bits = ch >= '0' && ch <= '9' ? glyphs[ch - '0'] : BLANK;
                }
                float x = x0 + i * (dw + gap);
                for (int seg = 0; seg < 7; seg++) {
                    boolean on = (bits & (1 << seg)) != 0;
                    paint.setColor(on ? lit : ghost);
                    segment(canvas, seg, x, y0, dw, h, t);
                }
                if (i == 1) {                              // the decimal point, after the second digit
                    paint.setColor(lit);
                    float r = t * 0.62f;
                    canvas.drawCircle(x + dw + gap / 2, y0 + h - r, r, paint);
                }
            }
            canvas.restore();
        }

        /** One segment as a six-sided bar, inset a little from its neighbours. */
        private void segment(Canvas c, int seg, float x, float y, float w, float h, float t) {
            float g = t * 0.12f;          // the hairline between segments
            float half = t / 2;
            float mid = y + h / 2;
            switch (seg) {
                case 0: bar(c, x + half + g, y + half, x + w - half - g, y + half, t, true); break;
                case 6: bar(c, x + half + g, mid, x + w - half - g, mid, t, true); break;
                case 3: bar(c, x + half + g, y + h - half, x + w - half - g, y + h - half, t, true); break;
                case 5: bar(c, x + half, y + half + g, x + half, mid - g, t, false); break;
                case 1: bar(c, x + w - half, y + half + g, x + w - half, mid - g, t, false); break;
                case 4: bar(c, x + half, mid + g, x + half, y + h - half - g, t, false); break;
                default: bar(c, x + w - half, mid + g, x + w - half, y + h - half - g, t, false); break;
            }
        }

        /** A bar from (x1, y1) to (x2, y2) along its centre line, t thick, with pointed ends. */
        private void bar(Canvas c, float x1, float y1, float x2, float y2, float t, boolean flat) {
            float half = t / 2;
            path.reset();
            if (flat) {
                path.moveTo(x1, y1);
                path.lineTo(x1 + half, y1 - half);
                path.lineTo(x2 - half, y2 - half);
                path.lineTo(x2, y2);
                path.lineTo(x2 - half, y2 + half);
                path.lineTo(x1 + half, y1 + half);
            } else {
                path.moveTo(x1, y1);
                path.lineTo(x1 + half, y1 + half);
                path.lineTo(x2 + half, y2 - half);
                path.lineTo(x2, y2);
                path.lineTo(x2 - half, y2 - half);
                path.lineTo(x1 - half, y1 + half);
            }
            path.close();
            c.drawPath(path, paint);
        }
    }
}
