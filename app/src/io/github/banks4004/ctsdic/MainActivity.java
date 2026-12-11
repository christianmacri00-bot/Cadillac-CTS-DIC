package io.github.banks4004.ctsdic;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * The home screen: the car in 3D, turned by dragging, with a row
 * of readouts across the top. Settings is behind the small gear in the corner.
 *
 * Readouts: trip A and B (the ECM's distance counter, see Trips; press and hold to reset a trip and its
 * average), fuel economy (tap to go instant, trip A's average, trip B's), fuel level, oil
 * life, battery voltage and outside air.
 * A value the car has not sent since the app started is shown dimmed, as last known.
 */
public class MainActivity extends Activity {

    private Palette pal;                      // Settings → Appearance → Theme; the page is rebuilt on a change

    private CarView car;
    private TextView tripA, tripB, mpg, mpgLabel, fuel, oil, volt, outside;
    // The row under the car: only the readouts switched on in Settings (null when off).
    private LinearLayout extraRow;
    /** Settings → Features → Metric units: km, km/h, L/100 km, °C, kPa, L/h. */
    private boolean metric;
    private TextView speed, rpm, coolant, oilPressure, flow, pedal;
    private TextView gear, intake, transTemp;
    private GMeterView gMeter;                // beside the car, when switched on
    private LinearLayout timers;              // the AFR box and launch timers, left of the car
    private AfrBox afr;                       // the wideband AFR, above the timers
    private AfrBox.Scale afrScale;            // its Settings, read again on each return to this screen
    private TimerButton zeroSixty, quarterMile;
    // The amp volume, bottom center: - and + send the factory amp's own level (Amp), as the radio did.
    private TextView ampValue, ampCaption, ampMinus, ampPlus;
    private boolean crashShown;               // showing the last crash's report instead of the app
    private View ampBar;                      // hidden by Settings → Readouts → Amp volume
    private String ampNote;                   // a short note in place of the caption, until ampNoteUntil
    private long ampNoteUntil;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 100);         // readouts within 0.1 s of the car sending them
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashReport.install(this);
        if (CrashReport.showIfAny(this)) {          // the last run crashed: show why, start nothing else
            crashShown = true;
            return;
        }
        pal = Palette.of(this);
        pal.applyTo(this);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(pal.bg);

        car = new CarView(this);
        root.addView(car, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        root.addView(buildRow(), new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        extraRow = new LinearLayout(this);              // one line, however many are on
        extraRow.setOrientation(LinearLayout.HORIZONTAL);
        extraRow.setGravity(Gravity.CENTER_HORIZONTAL);
        int side = AlertOverlay.dp(this, 24);
        extraRow.setPadding(side, 0, side, 0);
        FrameLayout.LayoutParams under = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        under.bottomMargin = AlertOverlay.dp(this, 100);    // above the amp volume; clear of the corner icons
        root.addView(extraRow, under);

        gMeter = new GMeterView(this, pal);
        FrameLayout.LayoutParams gLp = new FrameLayout.LayoutParams(
            AlertOverlay.dp(this, 170), AlertOverlay.dp(this, 204), Gravity.END | Gravity.CENTER_VERTICAL);
        gLp.rightMargin = AlertOverlay.dp(this, 56);
        gMeter.setOnLongClickListener(new View.OnLongClickListener() {    // hold: clear the peak diamond
            @Override
            public boolean onLongClick(View v) {
                gMeter.resetPeaks();
                return true;
            }
        });
        root.addView(gMeter, gLp);

        timers = new LinearLayout(this);              // opposite the g-meter
        timers.setOrientation(LinearLayout.VERTICAL);
        afr = new AfrBox(this, pal);
        afr.setOnClickListener(new View.OnClickListener() {           // tap: AFR or lambda
            @Override
            public void onClick(View v) {
                AppSettings.setAfrLambda(MainActivity.this, !AppSettings.afrLambda(MainActivity.this));
                afrScale = AfrBox.Scale.of(MainActivity.this);
                refresh();
            }
        });
        afr.setOnLongClickListener(new View.OnLongClickListener() {   // hold: clear the peaks
            @Override
            public boolean onLongClick(View v) {
                CarStatus s = Class2LinkService.carStatus();
                if (s != null) {
                    s.resetAfrPeaks();
                }
                refresh();
                return true;
            }
        });
        timers.addView(afr, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        zeroSixty = timerButton(new Runnable() {
            @Override
            public void run() {
                CarStatus s = Class2LinkService.carStatus();
                if (s != null) {
                    s.zeroSixty.arm(s.busMph, metric ? 100 / 1.609344 : 60);
                }
            }
        }, true);
        quarterMile = timerButton(new Runnable() {
            @Override
            public void run() {
                CarStatus s = Class2LinkService.carStatus();
                if (s != null) {
                    s.quarterMile.arm(s.busMph, 0);
                }
            }
        }, false);
        FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(
            AlertOverlay.dp(this, 170), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        tLp.leftMargin = AlertOverlay.dp(this, 56);
        root.addView(timers, tLp);

        FrameLayout.LayoutParams aLp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        aLp.bottomMargin = AlertOverlay.dp(this, 8);
        ampBar = buildAmpBar();
        root.addView(ampBar, aLp);

        // The corner icons, warnings top left and the gear top right: each fitted to the same ICON square,
        // EDGE in from the screen's sides and centered on the top row's band (its captions' tops to its
        // values' feet). Padding makes them bigger to hit than they look.
        int icon = AlertOverlay.dp(this, ICON), edge = AlertOverlay.dp(this, ICON_EDGE);
        int top = AlertOverlay.dp(this, ICON_TOP) - (icon - AlertOverlay.dp(this, ICON_BAND)) / 2;
        View gear = new GearButton(this, pal);
        gear.setPadding(edge, top, edge, edge);
        gear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        });
        root.addView(gear, new FrameLayout.LayoutParams(icon + 2 * edge, top + icon + edge,
            Gravity.TOP | Gravity.END));

        // Opposite the gear: the warnings page.
        View warnings = new WarningsButton(this, pal);
        warnings.setPadding(edge, top, edge, edge);
        warnings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, WarningsActivity.class));
            }
        });
        root.addView(warnings, new FrameLayout.LayoutParams(icon + 2 * edge, top + icon + edge,
            Gravity.TOP | Gravity.START));

        setContentView(root);
        startForegroundService(new Intent(this, Class2LinkService.class));
    }

    /** The amp volume: - , the level under its caption, + . */
    private View buildAmpBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        ampMinus = ampButton("−", -1);
        bar.addView(ampMinus);
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        ampCaption = new TextView(this);
        ampCaption.setText("AMP VOLUME");
        ampCaption.setTextColor(pal.label);
        ampCaption.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        ampCaption.setLetterSpacing(0.12f);
        ampCaption.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.addView(ampCaption);
        ampValue = new TextView(this);
        ampValue.setTextColor(pal.text);
        ampValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        ampValue.setGravity(Gravity.CENTER_HORIZONTAL);
        ampValue.setText("--");
        cell.addView(ampValue);
        bar.addView(cell, new LinearLayout.LayoutParams(AlertOverlay.dp(this, 150), LinearLayout.LayoutParams.WRAP_CONTENT));
        ampPlus = ampButton("+", 1);
        bar.addView(ampPlus);
        return bar;
    }

    private TextView ampButton(String label, final int dir) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(pal.text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        b.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setStroke(Math.max(1, AlertOverlay.dp(this, 1)), pal.ink(0x40));
        bg.setCornerRadius(AlertOverlay.dp(this, 12));
        b.setBackground(bg);
        b.setLayoutParams(new LinearLayout.LayoutParams(AlertOverlay.dp(this, 112), AlertOverlay.dp(this, 72)));
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (CarCheck.blocks(MainActivity.this, "volume_buttons")) {
                    ampNote(CarCheck.shortReason(MainActivity.this, "volume_buttons"));     // see This Car
                    refresh();
                    return;
                }
                if (!Amp.stepVolume(MainActivity.this, dir)) {
                    ampNote("NO CLASS 2 BOARD");
                }
                refresh();
            }
        });
        return b;
    }

    private void ampNote(String note) {
        ampNote = note;
        ampNoteUntil = SystemClock.uptimeMillis() + 3000;
    }

    /** The amp's level as the bus last showed it; else the one last chosen, dimmed. */
    private void refreshAmp(CarStatus s, long now) {
        float usable = CarCheck.blocks(this, "volume_buttons") ? 0.35f : 1f;   // grayed: no amp, or a read-only board
        ampMinus.setAlpha(usable);
        ampPlus.setAlpha(usable);
        int level = Amp.volume(s);
        boolean fresh = level >= 0;
        if (!fresh) {
            level = AppSettings.ampVolume(this);
        }
        ampValue.setText(level >= 0 ? String.valueOf(level) : "--");
        ampValue.setTextColor(fresh ? pal.text : pal.dim);
        if (s != null && Amp.lastSentAt > 0 && s.txRefusedAt >= Amp.lastSentAt && now - s.txRefusedAt < 3000) {
            ampNote(Class2LinkService.txCheck != Class2LinkService.CHECK_FAILED ? "TX NOT CHECKED"
                : Class2LinkService.boardCannotTransmit() ? "BOARD CAN'T TRANSMIT" : "TX CHECK FAILED");
        }
        boolean note = ampNote != null && now < ampNoteUntil;
        ampCaption.setText(note ? ampNote : "AMP VOLUME");
        ampCaption.setTextColor(note ? pal.warn : pal.label);
    }

    /** A launch timer button: tap runs arm, a hold resets that timer. */
    private TimerButton timerButton(final Runnable arm, final boolean first) {
        TimerButton b = new TimerButton(this, pal);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                arm.run();
                refresh();
            }
        });
        b.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                CarStatus s = Class2LinkService.carStatus();
                if (s != null) {
                    (first ? s.zeroSixty : s.quarterMile).reset();
                }
                refresh();
                return true;
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        timers.addView(b, lp);              // the gaps above each are set in buildExtraRow, by what shows
        return b;
    }

    private View buildRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int side = AlertOverlay.dp(this, 64);                // clear of the warnings and gear icons
        row.setPadding(side, AlertOverlay.dp(this, 18), side, 0);

        tripA = cell(row, "TRIP A");
        tripB = cell(row, "TRIP B");
        mpg = cell(row, "MPG");
        mpgLabel = (TextView) ((LinearLayout) mpg.getParent()).getChildAt(0);
        fuel = cell(row, "FUEL");
        oil = cell(row, "OIL LIFE");
        volt = cell(row, "BATTERY");
        outside = cell(row, "OUTSIDE");

        hold(tripA, new Runnable() {
            @Override
            public void run() {
                Trips t = Class2LinkService.trips();
                if (t != null) {
                    t.resetA();
                }
            }
        });
        hold(tripB, new Runnable() {
            @Override
            public void run() {
                Trips t = Class2LinkService.trips();
                if (t != null) {
                    t.resetB();
                }
            }
        });
        View mpgCell = (View) mpg.getParent();
        mpgCell.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // instant, then trip A's average, then trip B's (each reset with its trip)
                DashPrefs.setMpgMode(MainActivity.this, (DashPrefs.mpgMode(MainActivity.this) + 1) % 3);
                refresh();
            }
        });
        mpgCell.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                return true;                    // a hold does nothing (and is not taken as a tap)
            }
        });
        return row;
    }

    /** A readout: small caption over a large value. Returns the value's TextView. */
    private TextView cell(LinearLayout row, String caption) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        int v = AlertOverlay.dp(this, 6);
        cell.setPadding(0, v, 0, v);
        TextView cap = new TextView(this);
        cap.setText(caption);
        cap.setTextColor(pal.label);
        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cap.setLetterSpacing(0.12f);
        cap.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.addView(cap);
        TextView val = new TextView(this);
        val.setTextColor(pal.text);
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        val.setGravity(Gravity.CENTER_HORIZONTAL);
        val.setText("--");
        cell.addView(val);
        row.addView(cell, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return val;
    }

    private void hold(TextView value, final Runnable action) {
        ((View) value.getParent()).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                action.run();
                refresh();
                return true;
            }
        });
    }

    private void refresh() {
        if (Palette.of(this) != pal) {
            recreate();                          // the theme changed (Auto, with the headlights)
            return;
        }
        car.pokeIfDriving();
        CarStatus s = Class2LinkService.carStatus();
        Trips t = Class2LinkService.trips();
        long now = SystemClock.uptimeMillis();
        refreshExtras(s, now);
        refreshAmp(s, now);

        double perMile = metric ? 1.609344 : 1;
        String dist = metric ? "km" : "mi";
        show(tripA, t != null ? fmt1(Trips.miles(t.tripA) * perMile) : null, dist, true);
        show(tripB, t != null ? fmt1(Trips.miles(t.tripB) * perMile) : null, dist, true);

        int mode = DashPrefs.mpgMode(this);
        boolean avg = mode != 0;
        String trip = mode == 1 ? " A" : " B";
        mpgLabel.setText(metric ? (avg ? "AVG L/100 KM" + trip : "L/100 KM") : (avg ? "AVG MPG" + trip : "MPG"));
        if (avg) {
            double a = t != null ? t.averageMpg(mode == 1) : Double.NaN;
            if (metric) {
                a = a > 0 ? 235.215 / a : Double.NaN;
            }
            show(mpg, Double.isNaN(a) ? null : fmt1(a), null, true);
        } else if (metric) {
            // fuel per distance: none to show while stopped (fuel_economy "stopped")
            boolean fresh = s != null && s.ifeRaw > 0
                && s.ifeRaw != Class2.code("fuel_economy", "l_per_100km", "stopped")
                && SystemClock.uptimeMillis() - s.ifeAt < 5000;
            show(mpg, fresh ? fmt1(Math.min(99.9, Class2.convert("fuel_economy", "l_per_100km", s.ifeRaw))) : null,
                null, true);
        } else {
            boolean fresh = s != null && s.ifeRaw >= 0 && now - s.ifeAt < 5000;
            String text = null;
            if (fresh && s.ifeRaw == Class2.code("fuel_economy", "l_per_100km", "stopped")) {
                text = fmt1(0);            // stopped
            } else if (fresh && s.ifeRaw > 0) {
                text = fmt1(Math.min(99.9, 235.215 / Class2.convert("fuel_economy", "l_per_100km", s.ifeRaw)));
            }
            show(mpg, text, null, true);   // "--" only with no data
        }

        int fr = s != null ? s.fuelEcm : -1;              // the ECM's fuel level, 0-255
        boolean fuelFresh = fr >= 0;
        if (!fuelFresh) {
            fr = DashPrefs.fuelEcm(this);
        }
        show(fuel, fr >= 0 && fr != DashPrefs.NONE
            ? String.valueOf((int) Class2.convert("fuel_level", "percent", fr)) : null, "%", fuelFresh);

        int o = s != null ? s.oilRaw : -1;
        boolean oilFresh = o >= 0;
        if (!oilFresh) {
            o = DashPrefs.oil(this);
        }
        show(oil, o >= 0 && o != DashPrefs.NONE
            ? String.valueOf((int) Class2.convert("oil_life", "percent", o)) : null, "%", oilFresh);

        int vr = s != null ? s.voltRaw : -1;
        boolean voltFresh = vr >= 0;
        if (!voltFresh) {
            vr = DashPrefs.volt(this);
        }
        show(volt, vr >= 0 && vr != DashPrefs.NONE
            ? fmt1(Class2.convert("battery_voltage", "volts", vr)) : null, "V", voltFresh);

        int c = s != null ? s.outsideShownC : Integer.MIN_VALUE;
        boolean outFresh = c != Integer.MIN_VALUE;
        if (!outFresh) {
            c = DashPrefs.outside(this);
        }
        show(outside, c != DashPrefs.NONE ? String.valueOf(temp(c)) : null, metric ? "°C" : "°F", outFresh);
    }

    /** A Celsius reading in the chosen units. */
    private long temp(int c) {
        return metric ? c : Math.round(c * 9 / 5.0 + 32);
    }

    /** Sets a value with a smaller unit after it; "--" when there is none; dim when only last known. */
    private void show(TextView v, String value, String unit, boolean fresh) {
        if (value == null) {
            v.setText("--");
            v.setTextColor(pal.dim);
            return;
        }
        String u = unit == null ? "" : (unit.startsWith("°") || unit.equals("%") ? unit : " " + unit);
        SpannableString text = new SpannableString(value + u);
        if (!u.isEmpty()) {
            text.setSpan(new RelativeSizeSpan(0.55f), value.length(), text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        v.setText(text);
        v.setTextColor(fresh ? pal.text : pal.dim);
    }

    private static String fmt1(double x) {
        return String.format(Locale.US, "%.1f", x);
    }

    /** One readout's place under the car, if its switch (or All extra info) is on. */
    private TextView extra(boolean all, String key, String caption) {
        if (!all && !AppSettings.on(this, key)) {
            return null;
        }
        return cell(extraRow, caption);
    }

    /** Rebuilds the row under the car from the Settings switches; hidden when none is on. */
    private void buildExtraRow() {
        extraRow.removeAllViews();
        boolean all = AppSettings.on(this, AppSettings.SHOW_ALL);
        speed = extra(all, AppSettings.SHOW_SPEED, "SPEED");
        gear = extra(all, AppSettings.SHOW_GEAR, "GEAR");
        rpm = extra(all, AppSettings.SHOW_RPM, "RPM");
        coolant = extra(all, AppSettings.SHOW_COOLANT, "COOLANT");
        transTemp = extra(all, AppSettings.SHOW_TRANS_TEMP, "TRANS TEMP");
        oilPressure = extra(all, AppSettings.SHOW_OIL_PRESSURE, "OIL PRESS");
        intake = extra(all, AppSettings.SHOW_INTAKE, "INTAKE AIR");
        flow = extra(all, AppSettings.SHOW_FLOW, "FUEL FLOW");
        pedal = extra(all, AppSettings.SHOW_PEDAL, "ACCELERATOR");
        // 160 dp each, or narrower so they all fit across the screen
        int n = extraRow.getChildCount();
        int room = getResources().getDisplayMetrics().widthPixels - 2 * AlertOverlay.dp(this, 24);
        for (int i = 0; i < n; i++) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) extraRow.getChildAt(i).getLayoutParams();
            lp.width = Math.min(AlertOverlay.dp(this, 160), room / n);
            lp.weight = 0;
        }
        gMeter.setVisibility(all || AppSettings.on(this, AppSettings.SHOW_GMETER) ? View.VISIBLE : View.GONE);
        afr.setVisibility(all || AppSettings.on(this, AppSettings.SHOW_AFR) ? View.VISIBLE : View.GONE);
        zeroSixty.setVisibility(all || AppSettings.on(this, AppSettings.SHOW_ZERO_SIXTY) ? View.VISIBLE : View.GONE);
        quarterMile.setVisibility(all || AppSettings.on(this, AppSettings.SHOW_QUARTER) ? View.VISIBLE : View.GONE);
        afrScale = AfrBox.Scale.of(this);
        // A 16 dp gap above each box that has a shown box above it. The column is centered vertically
        // beside the car, so it stays centered whichever of the three are on.
        boolean above = false;
        for (View box : new View[] {afr, zeroSixty, quarterMile}) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) box.getLayoutParams();
            lp.topMargin = above ? AlertOverlay.dp(this, 16) : 0;
            box.setLayoutParams(lp);
            above |= box.getVisibility() == View.VISIBLE;
        }
        timers.setVisibility(above ? View.VISIBLE : View.GONE);
        extraRow.setVisibility(extraRow.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        boolean amp = AppSettings.on(this, AppSettings.AMP_BAR);
        ampBar.setVisibility(amp ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams uLp = (FrameLayout.LayoutParams) extraRow.getLayoutParams();
        uLp.bottomMargin = AlertOverlay.dp(this, amp ? 100 : 24);   // down into the amp's place when it's hidden
        extraRow.setLayoutParams(uLp);
    }

    /** The row under the car; values from this session bright, remembered ones dim, "--" if none. */
    private void refreshExtras(CarStatus s, long now) {
        if (gMeter.getVisibility() == View.VISIBLE) {
            // Stopped: centered. Sideways g is sent only on change, so its last value (often a little
            // from the turn just before stopping) would otherwise hold while standing.
            boolean stopped = s == null || s.busMph <= 0;
            gMeter.setForces(!stopped && s.latAt > 0 ? s.latG : 0f, !stopped ? s.lonG(now) : 0f);
        }
        if (afr.getVisibility() == View.VISIBLE) {
            afr.show(s, afrScale != null ? afrScale : AfrBox.Scale.of(this), now);
        }
        if (timers.getVisibility() == View.VISIBLE) {
            double mph = s != null ? s.busMph : -1;
            if (zeroSixty.getVisibility() == View.VISIBLE) {
                zeroSixty.show(metric ? "0-100 KM/H" : "0-60", s != null ? s.zeroSixty : null, mph, metric, now);
            }
            if (quarterMile.getVisibility() == View.VISIBLE) {
                quarterMile.show("1/4 MILE", s != null ? s.quarterMile : null, mph, metric, now);
            }
        }
        if (speed != null) {
            boolean fresh = s != null && s.speedAt > 0 && now - s.speedAt < 6000;
            show(speed, fresh ? String.valueOf(Math.round(s.speedMph * (metric ? 1.609344 : 1))) : null,
                metric ? "km/h" : "mph", true);
        }
        if (rpm != null) {
            boolean fresh = s != null && s.rpm >= 0;   // sent only on change: held until the bus sleeps
            show(rpm, fresh ? String.valueOf(Math.round(s.rpm / 10f) * 10) : null, null, true);
        }
        if (coolant != null) {
            int c = s != null ? s.coolantC : Integer.MIN_VALUE;
            boolean fresh = c != Integer.MIN_VALUE;
            if (!fresh) {
                c = DashPrefs.coolant(this);
            }
            show(coolant, c != DashPrefs.NONE ? String.valueOf(temp(c)) : null, metric ? "°C" : "°F", fresh);
        }
        if (oilPressure != null) {         // sent on change, so no timeout; 1 psi = 6.895 kPa
            show(oilPressure, s != null && s.oilKpa >= 0
                ? String.valueOf(metric ? s.oilKpa : Math.round(s.oilKpa / 6.895)) : null, metric ? "kPa" : "psi", true);
        }
        if (flow != null) {
            boolean fresh = s != null && s.fuelGph >= 0 && now - s.fuelGphAt < 3000;
            show(flow, fresh ? fmt1(s.fuelGph * (metric ? 3.78541 : 1)) : null, metric ? "L/h" : "gal/h", true);
        }
        if (pedal != null) {
            show(pedal, s != null && s.pedalPct >= 0 ? String.valueOf(s.pedalPct) : null, "%", true);
        }
        if (gear != null) {
            int g = s != null ? s.gear : -1;
            show(gear, g < 0 ? null : g == 0 ? "C/N" : String.valueOf(g), null, true);   // 80: no gear matches (clutch in or neutral)
        }
        if (intake != null) {
            int c = s != null ? s.intakeC : Integer.MIN_VALUE;
            show(intake, c != Integer.MIN_VALUE ? String.valueOf(temp(c)) : null, metric ? "°C" : "°F", true);
        }
        if (transTemp != null) {
            int c = s != null ? s.transTempC : Integer.MIN_VALUE;
            boolean fresh = c != Integer.MIN_VALUE;
            if (!fresh) {
                c = DashPrefs.transTemp(this);
            }
            show(transTemp, c != DashPrefs.NONE ? String.valueOf(temp(c)) : null, metric ? "°C" : "°F", fresh);
        }
    }

    /** The corner icons' band (dp): the top row from its captions' tops (ICON_TOP) to its values' feet. */
    private static final int ICON_TOP = 29, ICON_BAND = 40;
    /** The corner icons' square and their distance from the screen's sides (dp). */
    private static final int ICON = 42, ICON_EDGE = 18;

    /** The settings button: an outlined eight-tooth gear with a hole, in the warning triangle's stroke. */
    private static final class GearButton extends View {
        private final android.graphics.Paint ink = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path gear = new android.graphics.Path();
        private final android.graphics.RectF oval = new android.graphics.RectF();

        GearButton(android.content.Context context, Palette pal) {
            super(context);
            ink.setColor(pal.icon);
            ink.setStyle(android.graphics.Paint.Style.STROKE);
            ink.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }

        /** Fills the space inside the padding: the teeth's outer edges touch it. */
        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth() - getPaddingLeft() - getPaddingRight();
            float h = getHeight() - getPaddingTop() - getPaddingBottom();
            float s = Math.min(w, h);
            float cx = getPaddingLeft() + w / 2, cy = getPaddingTop() + h / 2;
            float sw = WarningsButton.STROKE * s / WarningsButton.TALL;   // the triangle's stroke at the same height
            float ro = s / 2 - sw / 2, rr = ro * 0.74f;      // tooth tips, roots
            ink.setStrokeWidth(sw);
            ink.setPathEffect(new android.graphics.CornerPathEffect(sw * 0.6f));
            gear.reset();
            for (int i = 0; i < 8; i++) {
                float a = i * 45 - 90;                       // each tooth's center, from the top
                if (i == 0) {
                    gear.moveTo(cx + rr * cos(a - 15), cy + rr * sin(a - 15));
                } else {
                    oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
                    gear.arcTo(oval, a - 30, 15, false);    // along the root from the last tooth
                }
                gear.lineTo(cx + ro * cos(a - 10), cy + ro * sin(a - 10));
                oval.set(cx - ro, cy - ro, cx + ro, cy + ro);
                gear.arcTo(oval, a - 10, 20, false);
                gear.lineTo(cx + rr * cos(a + 15), cy + rr * sin(a + 15));
            }
            oval.set(cx - rr, cy - rr, cx + rr, cy + rr);
            gear.arcTo(oval, 7 * 45 - 90 + 15, 15, false);
            gear.close();
            c.drawPath(gear, ink);
            ink.setPathEffect(null);
            c.drawCircle(cx, cy, ro * 0.34f, ink);
        }

        private static float cos(float deg) {
            return (float) Math.cos(Math.toRadians(deg));
        }

        private static float sin(float deg) {
            return (float) Math.sin(Math.toRadians(deg));
        }
    }

    /** The warnings button: an outlined triangle and "!", gray like the gear. */
    private static final class WarningsButton extends View {
        /** The stroke, in grid units. */
        static final float STROKE = 1.6f;
        // What shows, in grid units, with the rounded corners: the outline spans x 3.1-26.9, y 5.1-26.9,
        // and the stroke adds half its width all round.
        static final float LEFT = 3.1f - STROKE / 2, TOP = 5.1f - STROKE / 2;
        static final float WIDE = 23.8f + STROKE, TALL = 21.8f + STROKE;
        /** Width over height of what is drawn. */
        static final float ASPECT = WIDE / TALL;
        private final android.graphics.Paint ink = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path triangle = new android.graphics.Path();

        WarningsButton(android.content.Context context, Palette pal) {
            super(context);
            ink.setColor(pal.icon);
            ink.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            ink.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }

        /**
         * An outlined triangle with rounded corners and a "!" in the same stroke, on a 30-unit grid, scaled
         * so what shows (LEFT, TOP, WIDE x TALL) fits the space inside the padding, centered in it.
         */
        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float h = getHeight() - getPaddingTop() - getPaddingBottom();
            float cw = getWidth() - getPaddingLeft() - getPaddingRight();
            float u = Math.min(h / TALL, cw / WIDE);
            float x = getPaddingLeft() + (cw - WIDE * u) / 2 - LEFT * u;
            float y = getPaddingTop() + (h - TALL * u) / 2 - TOP * u;
            float w = STROKE * u;
            ink.setStrokeWidth(w);
            ink.setStyle(android.graphics.Paint.Style.STROKE);
            ink.setPathEffect(new android.graphics.CornerPathEffect(4f * u));
            triangle.reset();
            triangle.moveTo(x + 15 * u, y + 3 * u);
            triangle.lineTo(x + 28.5f * u, y + 27 * u);
            triangle.lineTo(x + 1.5f * u, y + 27 * u);
            triangle.close();
            c.drawPath(triangle, ink);
            ink.setPathEffect(null);
            c.drawLine(x + 15 * u, y + 11.5f * u, x + 15 * u, y + 18.5f * u, ink);
            ink.setStyle(android.graphics.Paint.Style.FILL);
            c.drawCircle(x + 15 * u, y + 22.6f * u, 0.62f * w, ink);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (crashShown) {
            return;
        }
        if (Palette.of(this) != pal) {
            recreate();                          // the theme changed
            return;
        }
        buildExtraRow();                     // Settings may have switched readouts on or off
        metric = AppSettings.on(this, AppSettings.METRIC);
        car.onResume();
        CarView.poke();                      // settings may have changed what the car shows
        ui.post(refresher);
    }

    @Override
    protected void onPause() {
        if (crashShown) {
            super.onPause();
            return;
        }
        ui.removeCallbacks(refresher);
        car.onPause();
        super.onPause();
    }
}
