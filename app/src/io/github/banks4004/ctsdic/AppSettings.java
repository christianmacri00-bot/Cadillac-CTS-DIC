package io.github.banks4004.ctsdic;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The user's switches from the Settings screen. All default to on except metric units, sending to the
 * car and the extra readouts under the car, which start off. Safe to read from any thread.
 */
final class AppSettings {

    static final String BANNERS = "banners";       // warning pop-ups over other apps
    static final String WARNING_CHIME = "warning_chime";   // a chime as each warning pop-up appears (WarningChime)
    static final String TRACTION = "traction";     // the traction button's pop-ups
    static final String CORNERS = "corners";       // warning dots and the door icon
    static final String CAR_NOTICE = "car_notice"; // a pop-up when this car or board differs from the tested car (CarCheck)
    // The app may transmit on the bus at all (Class2LinkService, CarCheck); off until switched on in
    // Settings, This Car: until then it only listens.
    static final String SEND = "send_to_car";
    static final String AMP_BAR = "amp_bar";       // the amp volume - / + at the bottom of the home screen; on
    static final String KEEP_AMP_VOLUME = "keep_amp_volume";   // put each driver's sound back (DriverSound); on
    static final String METRIC = "metric";         // metric units, here and (sent) in the cluster; off
    // The theme (Palette): auto (the default: light, dark while the headlights are on), dark or light.
    static final String THEME_DARK = "dark", THEME_LIGHT = "light", THEME_AUTO = "auto";
    // The row of extra readouts under the car, in the order they appear (off until switched on).
    static final String SHOW_ALL = "show_all";       // every readout below, whatever its own switch
    static final String SHOW_SPEED = "show_speed";
    static final String SHOW_RPM = "show_rpm";
    static final String SHOW_COOLANT = "show_coolant";
    static final String SHOW_OIL_PRESSURE = "show_oil_pressure";
    static final String SHOW_FLOW = "show_fuel_flow";
    static final String SHOW_PEDAL = "show_pedal";
    static final String SHOW_GMETER = "show_gmeter";   // the g-meter beside the car
    static final String SHOW_GEAR = "show_gear";
    static final String SHOW_INTAKE = "show_intake";
    static final String SHOW_TRANS_TEMP = "show_trans_temp";
    static final String SHOW_ZERO_SIXTY = "show_zero_sixty";     // the launch timers left of the car
    static final String SHOW_QUARTER = "show_quarter_mile";
    static final String SHOW_AFR = "show_afr";                   // the wideband AFR box, above the timers

    // The wideband AFR (AfrBox), all AFR x 100: the Zt-3's output scale (as set in its own software), a
    // two-point calibration, and where the digits are fully blue (rich) and fully red (lean).
    // The calibration is a correction at a rich check point and at a lean one (what to add to the box's
    // reading there to match the Zt-3's display), drawn as a straight line through both, so it fixes a
    // scale error as well as an offset. AFR_OFFSET is the one-number calibration it replaced: kept only
    // so a value already set carries over as the starting correction at both points.
    static final String AFR_AT_0V = "afr_at_0v", AFR_AT_5V = "afr_at_5v", AFR_OFFSET = "afr_offset";
    static final String AFR_CAL_RICH_AT = "afr_cal_rich_at", AFR_CAL_RICH_FIX = "afr_cal_rich_fix";
    static final String AFR_CAL_LEAN_AT = "afr_cal_lean_at", AFR_CAL_LEAN_FIX = "afr_cal_lean_fix";
    static final String AFR_RICH_END = "afr_rich_end", AFR_LEAN_END = "afr_lean_end";

    private AppSettings() {
    }

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    /** The warning chime's volume, 0-100 (Settings → Pop-ups). */
    static int chimeVolume(Context c) {
        return p(c).getInt("warning_chime_volume", 70);
    }

    static void setChimeVolume(Context c, int percent) {
        p(c).edit().putInt("warning_chime_volume", percent).apply();
    }

    static boolean on(Context c, String key) {
        return p(c).getBoolean(key, !key.startsWith("show_") && !key.equals(METRIC) && !key.equals(SEND));
    }

    static void set(Context c, String key, boolean value) {
        p(c).edit().putBoolean(key, value).apply();
    }

    /** One of the AFR numbers above (AFR x 100), its default until set. */
    static int afr(Context c, String key) {
        if (AFR_CAL_RICH_FIX.equals(key) || AFR_CAL_LEAN_FIX.equals(key)) {
            return p(c).getInt(key, p(c).getInt(AFR_OFFSET, 0));     // the old offset, until one is set
        }
        return p(c).getInt(key, afrDefault(key));
    }

    static void setAfr(Context c, String key, int value) {
        p(c).edit().putInt(key, value).apply();
    }

    static int afrDefault(String key) {
        switch (key) {
            case AFR_AT_0V: return 960;       // Zt-3: 0 V = 9.6
            case AFR_AT_5V: return 2100;      //       5 V = 21.0
            case AFR_RICH_END: return 1250;
            case AFR_LEAN_END: return 1600;
            case AFR_CAL_RICH_AT: return 1150;
            case AFR_CAL_LEAN_AT: return 1500;
            default: return 0;                // the corrections
        }
    }

    /** The AFR box shows lambda instead of AFR (tap the box to switch). */
    static boolean afrLambda(Context c) {
        return p(c).getBoolean("afr_lambda", false);
    }

    static void setAfrLambda(Context c, boolean lambda) {
        p(c).edit().putBoolean("afr_lambda", lambda).apply();
    }

    /** The amp volume last chosen for the driver in the seat (0-28), or -1 (DriverSound). */
    static int ampVolume(Context c) {
        return DriverSound.of(c, DriverSound.active(c)).volume;
    }

    static String theme(Context c) {
        return p(c).getString("theme", THEME_AUTO);
    }

    static void setTheme(Context c, String theme) {
        p(c).edit().putString("theme", theme).apply();
    }

    /** The 3D car's paint (CarPaint), Infrared until chosen. */
    static String carColor(Context c) {
        return p(c).getString("car_color", CarPaint.INFRARED);
    }

    static void setCarColor(Context c, String id) {
        p(c).edit().putString("car_color", id).apply();
    }

    /** Auto's last choice, so the app opens the way it was (dark, at night) before the car speaks. */
    static boolean autoWasDark(Context c) {
        return p(c).getBoolean("theme_auto_dark", false);
    }

    static void setAutoWasDark(Context c, boolean dark) {
        p(c).edit().putBoolean("theme_auto_dark", dark).apply();
    }
}
