package io.github.banks4004.ctsdic;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The last known fuel level, oil life, voltage, outside temperature, coolant and transmission
 * temperature, so the home screen has something to show (dimmed) before the car answers again, and which MPG to show (instant, or trip A or B average).
 */
final class DashPrefs {

    private static final String PREFS = "dash";
    static final int NONE = Integer.MIN_VALUE;

    private DashPrefs() {
    }

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void remember(Context c, CarStatus s) {
        SharedPreferences.Editor e = p(c).edit();
        if (s.oilRaw >= 0) {
            e.putInt("oil", s.oilRaw);
        }
        if (s.coolantC != Integer.MIN_VALUE) {
            e.putInt("coolant", s.coolantC);
        }
        if (s.fuelEcm >= 0) {
            e.putInt("fuelEcm", s.fuelEcm);
        }
        if (s.transTempC != Integer.MIN_VALUE) {
            e.putInt("transTemp", s.transTempC);
        }
        if (s.voltRaw >= 0) {
            e.putInt("volt", s.voltRaw);
        }
        if (s.outsideShownC != Integer.MIN_VALUE) {
            e.putInt("outside", s.outsideShownC);
        }
        e.apply();
    }

    static int oil(Context c) {
        return p(c).getInt("oil", NONE);
    }

    static int coolant(Context c) {
        return p(c).getInt("coolant", NONE);
    }

    static int fuelEcm(Context c) {
        return p(c).getInt("fuelEcm", NONE);
    }

    static int transTemp(Context c) {
        return p(c).getInt("transTemp", NONE);
    }

    static int volt(Context c) {
        return p(c).getInt("volt", NONE);
    }

    static int outside(Context c) {
        return p(c).getInt("outside", NONE);
    }

    /** What the MPG readout shows: 0 instant, 1 trip A's average, 2 trip B's. */
    static int mpgMode(Context c) {
        return p(c).getInt("mpgMode", 0);
    }

    static void setMpgMode(Context c, int mode) {
        p(c).edit().putInt("mpgMode", mode).apply();
    }

    /** The g-meter's peaks in g: right, left, down, up (GMeterView). */
    static float[] gPeaks(Context c) {
        SharedPreferences s = p(c);
        return new float[] {s.getFloat("gPeakR", 0f), s.getFloat("gPeakL", 0f), s.getFloat("gPeakD", 0f),
            s.getFloat("gPeakU", 0f)};
    }

    static void setGPeaks(Context c, float[] v) {
        p(c).edit().putFloat("gPeakR", v[0]).putFloat("gPeakL", v[1]).putFloat("gPeakD", v[2])
            .putFloat("gPeakU", v[3]).apply();
    }
}
