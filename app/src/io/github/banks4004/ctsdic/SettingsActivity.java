package io.github.banks4004.ctsdic;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Settings, from the gear on the home screen: a rail of sections on the left, the chosen one on the
 * right, in three groups.
 *
 * Display is the app's own: theme, pop-ups, the 3D car, the readouts.
 *
 * Car is the car's own settings, as the factory radio offered them. The modules keep theirs
 * (CarFeatures) for each driver but only ever change the seated driver's, so the other driver's are
 * shown as last read, read-only. Sound (DriverSound) is kept here for each driver, so either or both
 * can be set; the amp gets a driver's when they are in the seat. Units are the car's, for both.
 * Opening a Car page reads the modules, as the radio's Feature Programming did; a change is sent when
 * touched (not while moving), through the Class 2 board once its transmit check has passed, and each
 * waits for the car's own answer before saying it worked.
 *
 * Debug is DebugPanel. About credits the 3D car (its CREDITS.txt, packed with it).
 */
public class SettingsActivity extends Activity {

    private static final int READOUTS = 0, APPEARANCE = 1, POPUPS = 2, AUDIO = 3, DRIVERS = 4,
        FEATURES = 5, THIS_CAR = 6, DEBUG = 7, ABOUT = 8;
    private static final String[] TITLES = {"Readouts", "Appearance", "Pop-ups", "Audio", "Drivers",
        "Features", "This Car", "Debug", "About"};
    /** An Intent extra: the page to open, e.g. PAGE_THIS_CAR from the car notice's Details. */
    static final String EXTRA_PAGE = "page";
    static final int PAGE_THIS_CAR = THIS_CAR;
    private static final String[] GROUPS = {"DISPLAY", "CAR", "APP"};
    private static final int[] GROUP_AT = {READOUTS, AUDIO, DEBUG};
    private static final int BOTH = 3;

    private Palette pal;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private int page;
    private final List<TextView> nav = new ArrayList<>();
    private TextView seatStatus, boardStatus;
    private ScrollView paneScroll;
    private LinearLayout pane;
    private int ticks;

    // the Car pages: whose settings are shown (1 or 2), and Sound's target (1, 2 or BOTH)
    private int carDriver, soundTarget;
    private final List<CarRow> carRows = new ArrayList<>();
    private TextView carBanner;
    private TextView[] driverSegments;
    private long readsAt;
    private boolean readsSent;
    private EditText nameField;
    private int nameDriver;                // whose name nameField holds

    // Sound
    private final List<Stepper> steppers = new ArrayList<>();
    private final List<Chip> chips = new ArrayList<>();
    private Switch avcSwitch;
    private TextView soundBanner, soundNote;
    private long soundSentAt;

    // Readouts: the individual switches, dimmed while All extra info overrides them
    private final List<View> readoutRows = new ArrayList<>();

    private DebugPanel debug;
    private TextView oilNote, unitsNote;
    private Switch unitsSwitch;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            tick();
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pal = Palette.of(this);
        pal.applyTo(this);
        page = savedInstanceState != null ? savedInstanceState.getInt("page", READOUTS)
            : getIntent().getIntExtra(EXTRA_PAGE, READOUTS);
        carDriver = DriverSound.active(this);
        soundTarget = carDriver;
        if (savedInstanceState != null) {
            carDriver = savedInstanceState.getInt("carDriver", carDriver);
            soundTarget = savedInstanceState.getInt("soundTarget", soundTarget);
        }

        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.HORIZONTAL);
        screen.setBackgroundColor(pal.bg);

        // the rail
        LinearLayout rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(dp(28), dp(18), dp(14), dp(16));
        rail.addView(PageHeader.make(this, "Settings"));
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        items.setPadding(0, dp(6), 0, dp(6));
        for (int i = 0; i < TITLES.length; i++) {
            for (int g = 0; g < GROUPS.length; g++) {
                if (GROUP_AT[g] == i) {
                    TextView h = text(GROUPS[g], 12, pal.subtle);
                    h.setLetterSpacing(0.14f);
                    h.setPadding(dp(18), dp(g == 0 ? 4 : 8), 0, dp(4));
                    items.addView(h);
                }
            }
            final int p = i;
            TextView item = text(TITLES[i], 21, pal.text);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(18), 0, dp(10), 0);
            item.setSingleLine(true);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (p != page) {
                        show(p);
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(56));      // big enough to hit in the car
            lp.topMargin = dp(1);
            items.addView(item, lp);
            nav.add(item);
        }
        ScrollView railScroll = new ScrollView(this);
        railScroll.setVerticalScrollBarEnabled(false);
        railScroll.addView(items);
        rail.addView(railScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // who is in the seat and the board, at the foot of the rail
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.setPadding(dp(14), dp(12), dp(12), dp(12));
        foot.setBackground(rounded(pal.card, 14));
        seatStatus = text("", 14, pal.text);
        boardStatus = text("", 12, pal.subtle);
        boardStatus.setPadding(0, dp(2), 0, 0);
        foot.addView(seatStatus);
        foot.addView(boardStatus);
        rail.addView(foot);
        screen.addView(rail, new LinearLayout.LayoutParams(dp(300), LinearLayout.LayoutParams.MATCH_PARENT));

        View line = new View(this);
        line.setBackgroundColor(pal.ink(0x22));
        screen.addView(line, new LinearLayout.LayoutParams(Math.max(1, dp(1)), LinearLayout.LayoutParams.MATCH_PARENT));

        // the page
        paneScroll = new ScrollView(this);
        pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setPadding(dp(40), dp(26), dp(40), dp(16));
        paneScroll.addView(pane);
        screen.addView(paneScroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        setContentView(screen);
        show(page);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", page);
        out.putInt("carDriver", carDriver);
        out.putInt("soundTarget", soundTarget);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(ticker);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(ticker);
        saveName();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ---------- pages ----------

    private void show(int p) {
        saveName();
        page = p;
        for (int i = 0; i < nav.size(); i++) {
            TextView t = nav.get(i);
            boolean on = i == p;
            t.setBackground(on ? rounded(pal.ink(0x1C), 12) : null);
            t.setTypeface(on ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            t.setTextColor(on ? pal.text : pal.ink(0xB0));
        }
        pane.removeAllViews();
        carRows.clear();
        steppers.clear();
        chips.clear();
        readoutRows.clear();
        carBanner = soundBanner = soundNote = null;
        driverSegments = null;
        nameField = null;
        avcSwitch = null;
        audioNote = null;
        audioBody.clear();
        carSummary = null;
        featureStatus.clear();
        featureNames.clear();
        debug = null;
        paneScroll.scrollTo(0, 0);

        switch (p) {
            case READOUTS: readouts(); break;
            case APPEARANCE: appearance(); break;
            case POPUPS: popups(); break;
            case AUDIO: sound(); break;
            case DRIVERS: drivers(); break;
            case FEATURES: features(); break;
            case THIS_CAR: thisCar(); break;
            case DEBUG: debugPage(); break;
            default: about(); break;
        }
        tick();
    }

    private void title(String title, String blurb) {
        TextView t = text(title, 28, pal.text);
        pane.addView(t);
        if (blurb != null) {
            TextView b = text(blurb, 14, pal.subtle);
            b.setPadding(0, dp(4), 0, 0);
            pane.addView(b);
        }
    }

    private void appearance() {
        title("Appearance", "How the app looks.");
        LinearLayout b = block("THEME");
        LinearLayout r = row(b);
        r.addView(words("Theme", "Light: dark text on a pale background, the car in a white studio. "
            + "Auto: light, and dark while the headlights are on"), weight());
        String[] labels = {"Dark", "Light", "Auto"};
        final String[] values = {AppSettings.THEME_DARK, AppSettings.THEME_LIGHT, AppSettings.THEME_AUTO};
        r.addView(segments(labels, indexOf(values, AppSettings.theme(this)), new Pick() {
            @Override
            public void pick(int i) {
                if (!values[i].equals(AppSettings.theme(SettingsActivity.this))) {
                    AppSettings.setTheme(SettingsActivity.this, values[i]);
                    recreate();                         // this page in the new colors too
                }
            }
        }));
        paintDropdown(block("3D CAR"));
    }

    /** The 3D car's paint (CarPaint): the chosen color, and a list of the 2006 CTS's to pick from. */
    private void paintDropdown(LinearLayout b) {
        LinearLayout r = row(b);
        r.addView(words("Paint", "The 3D car's color, from the 2006 CTS's factory colors"), weight());
        final LinearLayout pick = new LinearLayout(this);
        pick.setOrientation(LinearLayout.HORIZONTAL);
        pick.setGravity(Gravity.CENTER_VERTICAL);
        pick.setBackground(outline(10));
        pick.setPadding(dp(12), dp(8), dp(14), dp(8));
        final View dot = paintDot(paintNow().rgb);
        final TextView name = text(paintNow().name + "  \u25BE", 16, pal.text);
        pick.addView(dot);
        pick.addView(name);
        r.addView(pick, new LinearLayout.LayoutParams(dp(250), LinearLayout.LayoutParams.WRAP_CONTENT));
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final ListPopupWindow menu = new ListPopupWindow(SettingsActivity.this);
                menu.setAnchorView(pick);
                menu.setWidth(dp(320));
                menu.setModal(true);
                GradientDrawable bg = rounded(pal.card, 12);
                bg.setStroke(Math.max(1, dp(1)), pal.ink(0x30));
                menu.setBackgroundDrawable(bg);
                menu.setAdapter(new BaseAdapter() {
                    @Override
                    public int getCount() {
                        return CarPaint.ALL.length;
                    }

                    @Override
                    public Object getItem(int i) {
                        return CarPaint.ALL[i];
                    }

                    @Override
                    public long getItemId(int i) {
                        return i;
                    }

                    @Override
                    public View getView(int i, View old, ViewGroup parent) {
                        CarPaint.Color c = CarPaint.ALL[i];
                        LinearLayout item = new LinearLayout(SettingsActivity.this);
                        item.setOrientation(LinearLayout.HORIZONTAL);
                        item.setGravity(Gravity.CENTER_VERTICAL);
                        item.setPadding(dp(14), dp(10), dp(14), dp(10));
                        item.addView(paintDot(c.rgb));
                        item.addView(words(c.name, c.code), weight());
                        TextView tick = text("\u2713", 20, pal.ok);
                        tick.setVisibility(c.id.equals(CarPaint.chosen(SettingsActivity.this)) ? View.VISIBLE : View.INVISIBLE);
                        item.addView(tick);
                        return item;
                    }
                });
                menu.setOnItemClickListener(new AdapterView.OnItemClickListener() {
                    @Override
                    public void onItemClick(AdapterView<?> parent, View view, int i, long id) {
                        CarPaint.Color c = CarPaint.ALL[i];
                        CarPaint.choose(SettingsActivity.this, c.id);
                        ((GradientDrawable) dot.getBackground()).setColor(0xFF000000 | c.rgb);
                        name.setText(c.name + "  \u25BE");
                        menu.dismiss();
                    }
                });
                menu.show();
            }
        });
    }

    private CarPaint.Color paintNow() {
        String id = CarPaint.chosen(this);
        for (CarPaint.Color c : CarPaint.ALL) {
            if (c.id.equals(id)) {
                return c;
            }
        }
        return CarPaint.ALL[0];                              // Infrared, the default
    }

    /** A round swatch, outlined so black and white both show. */
    private View paintDot(int rgb) {
        View v = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0xFF000000 | rgb);
        g.setStroke(Math.max(1, dp(1)), pal.ink(0x40));
        v.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(24), dp(24));
        lp.rightMargin = dp(12);
        v.setLayoutParams(lp);
        return v;
    }

    private void popups() {
        title("Pop-ups", "What appears over other apps and in the corners.");
        LinearLayout b = block(null);
        appToggle(b, AppSettings.BANNERS, "Warning pop-ups", "A banner when a warning comes on, over any app", null);
        final View[] volume = new View[1];
        appToggle(b, AppSettings.WARNING_CHIME, "Chime with warnings",
            "Two soft, low notes as a warning pop-up appears, through the head unit's speakers", new Runnable() {
                @Override
                public void run() {
                    volume[0].setAlpha(AppSettings.on(SettingsActivity.this, AppSettings.WARNING_CHIME) ? 1f : 0.4f);
                }
            });
        volume[0] = chimeVolume(b);
        appToggle(b, AppSettings.TRACTION, "Traction button feedback",
            "TRACTION CONTROL OFF, COMPETITIVE DRIVING MODE and back on, as you press it", null);
        appToggle(b, AppSettings.CAR_NOTICE, "Differences from the tested car",
            "A notice when this car or its board differs from the one the app was tested on: another year or "
            + "engine, no Bose amp, a read-only board", null);
        appToggle(b, AppSettings.CORNERS, "Warning dots and door icon",
            "Small reminders in the bottom corners while a warning is on or a door is open", new Runnable() {
                @Override
                public void run() {
                    CarStatus s = Class2LinkService.carStatus();
                    if (s != null) {
                        StatusOverlay.update(SettingsActivity.this, s);
                    } else {
                        StatusOverlay.hide(SettingsActivity.this);
                    }
                }
            });
    }

    private void readouts() {
        title("Readouts", "Each one switched on shows on the home screen. With none on, the screen stays as it is.");
        LinearLayout all = block(null);
        appToggle(all, AppSettings.SHOW_ALL, "All extra info",
            "Every readout below at once. Off: back to just the ones switched on below", new Runnable() {
                @Override
                public void run() {
                    dimReadouts();
                }
            });
        LinearLayout amp = block(null);
        appToggle(amp, AppSettings.AMP_BAR, "Amp volume",
            "The factory amp's - and + at the bottom of the home screen. Off for an aftermarket sound system", null);
        LinearLayout b = block(null);
        readout(b, AppSettings.SHOW_SPEED, "Speed", "From the engine computer on Class 2");
        readout(b, AppSettings.SHOW_GEAR, "Gear",
            "1-6, or C/N with the clutch in or in neutral (the engine computer works it out from rpm and speed)");
        readout(b, AppSettings.SHOW_RPM, "Engine RPM", "From the engine computer");
        readout(b, AppSettings.SHOW_COOLANT, "Coolant temperature", "From the engine computer");
        readout(b, AppSettings.SHOW_TRANS_TEMP, "Transmission temperature",
            "From the engine computer, as on the cluster; sent only now and then");
        readout(b, AppSettings.SHOW_INTAKE, "Intake air temperature",
            "From the sensor in the intake; reads warm near a hot engine until air flows");
        readout(b, AppSettings.SHOW_OIL_PRESSURE, "Oil pressure", "From the engine computer, as on the gauge");
        readout(b, AppSettings.SHOW_FLOW, "Fuel flow", "Gallons per hour the engine is using right now (under 1 at idle)");
        readout(b, AppSettings.SHOW_PEDAL, "Accelerator", "How far the pedal is pressed, in percent");
        readout(b, AppSettings.SHOW_GMETER, "G-meter",
            "A dot beside the car for cornering, braking and acceleration forces; a red diamond keeps the peaks. Hold to reset");
        readout(b, AppSettings.SHOW_AFR, "Wideband AFR",
            "The wideband AF sensor's reading above the timers, blue when rich, green at 14.7, red when lean. Tap for lambda; "
            + "hold to reset the richest and leanest (kept while the accelerator is pressed)");
        readout(b, AppSettings.SHOW_ZERO_SIXTY, "0-60 timer",
            "Tap to arm, then it times from launch to 60 mph (0-100 km/h in metric). Hold to reset");
        readout(b, AppSettings.SHOW_QUARTER, "Quarter-mile timer",
            "Tap to arm, then it times from launch to a quarter mile, with the speed at the line. Hold to reset");
        dimReadouts();

        LinearLayout w = block("WIDEBAND AFR");
        afrNumber(w, AppSettings.AFR_AT_0V, "AFR at 0 V", "The wideband AF sensor's output scale, as set on its controller",
            500, 1500, 10, false);
        afrNumber(w, AppSettings.AFR_AT_5V, "AFR at 5 V", "The other end of the wideband AF sensor's output scale", 1500, 2500, 10, false);
        afrNumber(w, AppSettings.AFR_CAL_RICH_AT, "Rich check point",
            "An AFR where you compare the box with the wideband's own display, usually the rich one. Must be below "
            + "the lean check point", 960, 2100, 10, false);
        afrNumber(w, AppSettings.AFR_CAL_RICH_FIX, "Correction there",
            "Added to the box's reading at the rich point. Box reads 0.50 lean of the wideband: set -0.50", -150, 150, 1, true);
        afrNumber(w, AppSettings.AFR_CAL_LEAN_AT, "Lean check point",
            "A second AFR where you compare again, usually the lean one. Must be above the rich check point", 960, 2100, 10, false);
        afrNumber(w, AppSettings.AFR_CAL_LEAN_FIX, "Correction there",
            "Added at the lean point. Box reads 0.10 rich of the wideband: set +0.10. Between and beyond "
            + "the points the correction follows a straight line. If it's still off, add what's left "
            + "to the correction for that side", -150, 150, 1, true);
        afrNumber(w, AppSettings.AFR_RICH_END, "Fully blue at",
            "Rich: the digits blend from this blue to green at 14.7", 1000, 1460, 10, false);
        afrNumber(w, AppSettings.AFR_LEAN_END, "Fully red at",
            "Lean: the digits blend from green at 14.7 to this red", 1480, 1900, 10, false);
    }

    /**
     * One of the AFR numbers (AppSettings, AFR x 100): - and + step it by `step` within min..max (a hold
     * steps ten times as far), shown with two decimals. The home screen reads them again when it comes back.
     */
    private void afrNumber(LinearLayout b, final String key, String title, String detail,
                           final int min, final int max, final int step, final boolean signed) {
        LinearLayout r = row(b);
        r.addView(words(title, detail), weight());
        final TextView value = text("", 18, pal.text);
        value.setGravity(Gravity.CENTER);
        final Runnable showValue = new Runnable() {
            @Override
            public void run() {
                int v = AppSettings.afr(SettingsActivity.this, key);
                value.setText(String.format(Locale.US, signed ? "%+.2f" : "%.2f", v / 100.0));
            }
        };
        for (final int dir : new int[] {-1, 1}) {
            TextView btn = text(dir < 0 ? "−" : "+", 22, pal.text);
            btn.setGravity(Gravity.CENTER);
            btn.setBackground(outline(10));
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int now = AppSettings.afr(SettingsActivity.this, key);
                    int next = Math.max(min, Math.min(max, now + dir * step));
                    AppSettings.setAfr(SettingsActivity.this, key, next);
                    showValue.run();
                }
            });
            btn.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    int now = AppSettings.afr(SettingsActivity.this, key);
                    int next = Math.max(min, Math.min(max, now + dir * step * 10));
                    AppSettings.setAfr(SettingsActivity.this, key, next);
                    showValue.run();
                    return true;
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(64), dp(52));
            if (dir > 0) {
                r.addView(value, new LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            r.addView(btn, lp);
        }
        showValue.run();
    }

    private void readout(LinearLayout b, String key, String title, String detail) {
        readoutRows.add(appToggle(b, key, title, detail, null));
    }

    private void dimReadouts() {
        float alpha = AppSettings.on(this, AppSettings.SHOW_ALL) ? 0.4f : 1f;
        for (View v : readoutRows) {
            v.setAlpha(alpha);
        }
    }

    // ---------- Car: the modules' settings ----------

    private void drivers() {
        title("Drivers", "The car knows its driver by the key fob (1 or 2) or the memory buttons by the door. "
            + "Most car settings are kept for each driver.");
        driverPicker();
        LinearLayout b = block(null);
        LinearLayout r = row(b);
        r.addView(words("Name", "Shown with this driver's settings"), weight());
        nameField = new EditText(this);
        nameField.setText(Prefs.driverName(this, carDriver));
        nameDriver = carDriver;
        nameField.setTextColor(pal.text);
        nameField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        nameField.setSingleLine(true);
        nameField.setImeOptions(EditorInfo.IME_ACTION_DONE);
        nameField.setFilters(new InputFilter[] {new InputFilter.LengthFilter(16)});
        nameField.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        nameField.setBackground(rounded(pal.ink(0x14), 10));
        nameField.setPadding(dp(14), dp(8), dp(14), dp(8));
        nameField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                ui.removeCallbacks(nameSaver);
                ui.postDelayed(nameSaver, 600);
            }
        });
        r.addView(nameField, new LinearLayout.LayoutParams(dp(260), LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout car = block("KEPT BY THE CAR");
        carToggle(car, CarFeatures.PERSONALIZATION, "Personalization",
            "Off: the car uses its standard settings for this driver, whatever is set here");
        carBannerIn();
        readModules();
    }

    private final Runnable nameSaver = new Runnable() {
        @Override
        public void run() {
            saveName();
        }
    };

    private void saveName() {
        ui.removeCallbacks(nameSaver);
        if (nameField == null) {
            return;
        }
        String n = nameField.getText().toString().trim();
        if (n.isEmpty()) {
            n = "Driver " + nameDriver;
        }
        if (!n.equals(Prefs.driverName(this, nameDriver))) {
            Prefs.setDriverName(this, nameDriver, n);
            refreshSegments();
        }
    }

    /** Lighting, locks and remote, seat, mirrors and windows (each driver's), then units and service. */
    private void features() {
        title("Features", "The car keeps these for each driver, except units and service.");
        driverPicker();
        carBannerIn();
        lighting();
        locks();
        seat();
        readModules();
        units();
    }

    private void lighting() {
        LinearLayout b = block("LIGHTING");
        carChoice(b, CarFeatures.TWILIGHT, "Twilight delay",
            "How long the headlamps stay on after you leave the car in the dark");
        carToggle(b, CarFeatures.FLASH_UNLOCK, "Lights flash at unlock", "With the remote");
        carToggle(b, CarFeatures.LIGHTS_UNLOCK, "Exterior lights at unlock", "With the remote, in the dark");
    }

    private void locks() {
        LinearLayout b = block("DOOR LOCKS");
        carToggle(b, CarFeatures.DELAYED_LOCKING, "Delayed locking",
            "Locking with a door open waits until the last door is closed");
        carToggle(b, CarFeatures.DOORS_UNLOCK, "Doors unlock at key off",
            "All doors unlock when the key is turned off");
        LinearLayout r = block("REMOTE");
        carToggle(r, CarFeatures.HORN, "Horn sounds at lock", "A chirp when you lock with the remote");
        carToggle(r, CarFeatures.RECALL_POSITIONS, "Recall driving positions",
            "Unlocking with this driver's remote moves the seat and mirrors to their memory");
    }

    private void seat() {
        LinearLayout b = block("SEAT, MIRRORS & WINDOWS");
        carToggle(b, CarFeatures.AUTO_EXIT_SEAT, "Auto exit seat",
            "The seat slides back when the key is taken out, and returns at the next start");
        carToggle(b, CarFeatures.MIRROR, "Mirror tilts to curb in reverse",
            "The passenger mirror tips down to show the curb while reversing");
        carToggle(b, CarFeatures.WINDOW, "Lock passenger window", "The factory radio's Lock Passenger Window setting");
    }

    /** Driver 1 / Driver 2, the seated one marked: whose settings the page shows. */
    private void driverPicker() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(18), 0, 0);
        TextView l = text("Showing", 14, pal.subtle);
        l.setPadding(0, 0, dp(14), 0);
        r.addView(l);
        String[] labels = {"", ""};
        LinearLayout seg = segments(labels, carDriver - 1, new Pick() {
            @Override
            public void pick(int i) {
                if (carDriver != i + 1) {
                    saveName();
                    carDriver = i + 1;
                    show(page);
                }
            }
        });
        driverSegments = new TextView[] {(TextView) seg.getChildAt(0), (TextView) seg.getChildAt(1)};
        for (TextView t : driverSegments) {
            t.setLayoutParams(new LinearLayout.LayoutParams(dp(190), LinearLayout.LayoutParams.WRAP_CONTENT));
            t.setLines(2);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        }
        r.addView(seg);
        pane.addView(r);
        refreshSegments();
    }

    private void refreshSegments() {
        if (driverSegments == null) {
            return;
        }
        int seated = seated();
        for (int i = 0; i < 2; i++) {
            // "Driver 1", or a name over "Driver 1"; then whether they're in the seat
            String number = "Driver " + (i + 1);
            String name = Prefs.driverName(this, i + 1);
            boolean named = !name.equals(number);
            String seat = seated == i + 1 ? "● in the seat" : "";
            String second = named ? (seat.isEmpty() ? number : number + "  ·  " + seat) : seat;
            driverSegments[i].setText(name + "\n" + (second.isEmpty() ? " " : second));
        }
    }

    /** The banner under the rows: whose values these are, and whether they can be changed now. */
    private void carBannerIn() {
        carBanner = text("", 14, pal.subtle);
        carBanner.setPadding(dp(18), dp(10), dp(18), dp(10));
        carBanner.setBackground(rounded(pal.ink(0x10), 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        pane.addView(carBanner, lp);
    }

    /** The driver in the seat as the car last said, or -1. */
    private static int seated() {
        CarStatus s = Class2LinkService.carStatus();
        return s != null && (s.driver == 1 || s.driver == 2) ? s.driver : -1;
    }

    /** As the radio did on opening Feature Programming: ask every module for the seated driver's. */
    private void readModules() {
        long now = SystemClock.uptimeMillis();
        if (seated() == pageDriver() && now - readsAt > 10000) {
            readsAt = now;
            readsSent = Amp.sendRaw(CarFeatures.READS);
        }
    }

    /** Whose module settings the page shows: the chosen driver; on Sound with Both, the seated one. */
    private int pageDriver() {
        if (page == AUDIO) {
            return soundTarget == BOTH ? (seated() > 0 ? seated() : DriverSound.active(this)) : soundTarget;
        }
        return carDriver;
    }

    /** One module setting: a switch, or (Twilight Delay) a row of choices. */
    private final class CarRow {
        final String key;
        final View row;
        final Switch sw;
        final List<TextView> choices;
        final TextView note;
        boolean pending, result;           // result: the note says how a change went
        boolean blocked;                   // not on this car or board (CarCheck): grayed, nothing sent
        int want;
        long sentAt;

        CarRow(String key, View row, Switch sw, List<TextView> choices, TextView note) {
            this.key = key;
            this.row = row;
            this.sw = sw;
            this.choices = choices;
            this.note = note;
        }

        void showValue(int v) {
            if (sw != null) {
                sw.setChecked(v != 0);
            } else {
                for (int i = 0; i < choices.size(); i++) {
                    boolean on = CarFeatures.TWILIGHT_SECONDS[i] == v;
                    choices.get(i).setBackground(on ? rounded(pal.text, 9) : null);
                    choices.get(i).setTextColor(on ? pal.bg : pal.text);
                }
            }
        }
    }

    private void carToggle(LinearLayout b, final String key, String title, String detail) {
        LinearLayout r = row(b);
        LinearLayout w = words(title, detail);
        r.addView(w, weight());
        Switch sw = makeSwitch();
        r.addView(sw);
        TextView note = rowNote(w);
        final CarRow c = new CarRow(key, r, sw, null, note);
        openThisCarFrom(note, c);
        carRows.add(c);
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                change(c, c.sw.isChecked() ? 0 : 1);
            }
        });
    }

    private void carChoice(LinearLayout b, final String key, String title, String detail) {
        LinearLayout r = row(b);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setGravity(Gravity.NO_GRAVITY);
        LinearLayout w = words(title, detail);
        r.addView(w);
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setBackground(outline(10));
        group.setPadding(dp(2), dp(2), dp(2), dp(2));
        final List<TextView> choices = new ArrayList<>();
        final CarRow[] self = new CarRow[1];
        for (int i = 0; i < CarFeatures.TWILIGHT_SECONDS.length; i++) {
            final int secs = CarFeatures.TWILIGHT_SECONDS[i];
            TextView t = text(secs == 0 ? "Off" : secs < 60 ? secs + " s" : (secs % 60 == 0 ? secs / 60 + " min"
                : String.format(Locale.US, "%.1f min", secs / 60f)), 15, pal.text);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(9), 0, dp(9));
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    change(self[0], secs);
                }
            });
            group.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            choices.add(t);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        r.addView(group, lp);
        TextView note = rowNote(w);
        self[0] = new CarRow(key, group, null, choices, note);
        openThisCarFrom(note, self[0]);
        carRows.add(self[0]);
    }

    /** The car's values for the page's driver, and what may be done with them; for tick and change. */
    private CarFeatures pageValues() {
        int d = pageDriver();
        CarStatus s = Class2LinkService.carStatus();
        if (d == seated()) {
            return CarFeatures.keep(this, d, s);
        }
        CarFeatures f = CarFeatures.cached(this, d);
        return f != null ? f : new CarFeatures();
    }

    private boolean moving() {
        return CarRenderer.carSpeedMph(SystemClock.uptimeMillis()) > 0.5f;
    }

    /** A touch on a module setting: sent at once if it may be, and watched for the module's answer. */
    private void change(CarRow c, int v) {
        if (c.blocked) {
            return;                                // the note says why; it opens This Car
        }
        CarStatus s = Class2LinkService.carStatus();
        if (!writable(c, s, pageValues())) {
            if (moving()) {
                rowNote(c, "Park to change this", pal.warn);
            }
            return;
        }
        CarFeatures f = pageValues();
        f.setValue(c.key, v);
        c.sentAt = SystemClock.uptimeMillis();
        if (!f.write(c.key)) {
            rowNote(c, "No Class 2 board connected: not sent", pal.warn);
            return;
        }
        c.pending = true;
        c.want = v;
        c.showValue(v);
        rowNote(c, "Sending…", pal.subtle);
    }

    /** Whether this row can be changed now: the seated driver's, read since they got in, parked. */
    private boolean writable(CarRow c, CarStatus s, CarFeatures f) {
        int d = pageDriver();
        return d == seated() && CarFeatures.answeredAt(s, c.key) > 0 && !moving() && !c.pending
            && (CarFeatures.PERSONALIZATION.equals(c.key) || f.personalization);
    }

    private void refreshCar(long now) {
        if (carRows.isEmpty()) {
            return;
        }
        CarCheck.Verdict verdict = CarCheck.now(this);
        CarStatus s = Class2LinkService.carStatus();
        CarFeatures f = pageValues();
        int d = pageDriver();
        int seated = seated();
        boolean mine = d == seated;
        boolean anyAnswer = false;
        for (CarRow c : carRows) {
            long at = CarFeatures.answeredAt(s, c.key);
            anyAnswer |= mine && at > 0;
            if (c.pending) {
                if (s != null && s.txRefusedAt >= c.sentAt) {
                    c.pending = false;
                    rowNote(c, Class2LinkService.txBlockedReason() + ": not sent", pal.warn);
                } else if (at >= c.sentAt && f.value(c.key) == c.want) {
                    c.pending = false;
                    rowNote(c, "Saved by the car", pal.ok);
                } else if (at >= c.sentAt && now - c.sentAt > 1500) {
                    c.pending = false;
                    rowNote(c, "The car kept it as it was", pal.warn);
                } else if (now - c.sentAt > 3000) {
                    c.pending = false;
                    rowNote(c, "No answer from the car: not confirmed", pal.warn);
                }
            }
            boolean known = (mine && at > 0) || f.knows(c.key);
            c.showValue(c.pending ? c.want : known ? f.value(c.key) : -1);    // never read: no value shown
            if (c.sw != null) {
                c.sw.setVisibility(known || c.pending ? View.VISIBLE : View.INVISIBLE);
            }
            if (!c.result) {
                c.note.setText("Not read from the car yet");
                c.note.setTextColor(pal.subtle);
                c.note.setVisibility(!c.pending && (!known || (mine && at == 0 && seated > 0))
                    ? View.VISIBLE : View.GONE);
            }
            boolean ok = writable(c, s, f) || c.pending;
            float alpha = ok ? 1f : known ? 0.55f : 0.3f;
            if (c.sw != null) {
                c.sw.setAlpha(alpha);
            } else {
                c.row.setAlpha(alpha);
            }
            String blocked = verdict.settingBlocked(CarFeatures.settingOf(c.key));
            c.blocked = blocked != null;
            if (blocked != null) {                // not on this car or board: say why, gray it, send nothing
                c.note.setText(blocked);
                c.note.setTextColor(pal.warn);
                c.note.setVisibility(View.VISIBLE);
                (c.sw != null ? c.sw : c.row).setAlpha(0.3f);
            }
        }
        if (carBanner == null) {
            return;
        }
        String who = Prefs.driverName(this, d);
        CarFeatures kept = CarFeatures.cached(this, d);
        String when = kept != null && kept.readAt > 0
            ? DateFormat.format("d MMM, HH:mm", kept.readAt).toString() : null;
        String text;
        int color = pal.subtle;
        if (seated < 0) {
            text = "The car hasn't said who is driving (the key is off, or no Class 2 board). "
                + (when != null ? who + "'s settings as last read, " + when + "." : who + "'s settings haven't been read yet.")
                + " They can be changed with " + who + " in the seat.";
        } else if (!mine) {
            text = (when != null ? who + "'s settings as last read, " + when + "." : who + "'s settings haven't been read yet.")
                + " The car changes only the settings of the driver in the seat (now "
                + Prefs.driverName(this, seated) + "). To change these, unlock with " + who + "'s key fob or press memory "
                + "button " + d + ", then come back here.";
        } else if (!anyAnswer) {
            if (!readsSent) {
                text = "No Class 2 board connected: these can't be read or changed. Showing " + who + "'s as last read.";
                color = pal.warn;
            } else if (s != null && s.txRefusedAt >= readsAt) {
                text = Class2LinkService.txBlockedReason() + ": these can't be read or changed.";
                color = pal.warn;
            } else if (now - readsAt < 3000) {
                text = "Reading " + who + "'s settings from the car…";
            } else {
                text = "No answer from the car's modules. Tap here to ask again.";
                color = pal.warn;
            }
        } else if (moving()) {
            text = "Park to change these. They are " + who + "'s, as the car has them now.";
            color = pal.warn;
        } else if (!f.personalization && page != DRIVERS) {
            text = "Personalization is off for " + who + ", so the car uses its standard settings. Turn it on "
                + "under Drivers.";
            color = pal.warn;
        } else {
            text = who + " is in the seat: a change goes to the car at once.";
            color = pal.ok;
        }
        carBanner.setText(text);
        carBanner.setTextColor(color);
        carBanner.setOnClickListener(mine && !anyAnswer ? new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                readsAt = 0;
                readModules();
            }
        } : null);
    }

    private TextView rowNote(LinearLayout words) {
        TextView n = text("", 13, pal.subtle);
        n.setPadding(0, dp(4), 0, 0);
        n.setVisibility(View.GONE);
        words.addView(n);
        return n;
    }

    private void rowNote(final CarRow c, String text, int color) {
        c.result = true;
        c.note.setText(text);
        c.note.setTextColor(color);
        c.note.setVisibility(View.VISIBLE);
        if (color == pal.ok) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!c.pending) {
                        c.result = false;
                        c.note.setVisibility(View.GONE);
                    }
                }
            }, 4000);
        }
    }

    // ---------- Car: sound, kept here for each driver ----------

    /** A sound setting stepped with - and + buttons, its value between them (L3, F2, +4). */
    private final class Stepper {
        final int index, min, max;         // DriverSound index (0 balance, 1 fade, 2-4 bass mid treble)
        final String command, part;        // its amp command and value in app/class2.json: byte <-> step
        final TextView value;
        int step;
        long touchedAt;

        Stepper(int index, TextView value) {
            this.index = index;
            this.command = STEP_COMMANDS[index];
            this.part = STEP_PARTS[index];
            double[] range = Class2.steps(index == 0 ? "balance" : index == 1 ? "fade" : "tone");
            this.min = (int) range[0];
            this.max = (int) range[1];
            this.value = value;
        }

        int stepOf(DriverSound s) {
            return Class2.decodeInt(command, part, s.get(index));
        }

        void show(int step) {
            this.step = step;
            String text;
            if (step == 0) {
                text = "0";
            } else if (index == 0) {
                text = (step < 0 ? "L" : "R") + Math.abs(step);      // balance: left or right
            } else if (index == 1) {
                text = (step < 0 ? "F" : "R") + Math.abs(step);      // fade: front or rear
            } else {
                text = String.format(Locale.US, "%+d", step);
            }
            value.setText(text);
        }
    }

    /** A choice in a row of them: a tone preset or a sound field. */
    private static final class Chip {
        final TextView view;
        final int kind, code;              // kind 0 a tone preset (code its index), 1 a sound field (code)

        Chip(TextView view, int kind, int code) {
            this.view = view;
            this.kind = kind;
            this.code = code;
        }
    }

    // the amp command and value behind each Stepper index (balance, fade, bass, mid, treble)
    private static final String[] STEP_COMMANDS = {"amp_balance", "amp_fade", "amp_tone", "amp_tone", "amp_tone"};
    private static final String[] STEP_PARTS = {"step", "step", "bass", "mid", "treble"};
    // the radio's tone presets (bass, mid, treble bytes), from app/class2.json
    private static final String[] PRESETS = Class2.presets().keySet().toArray(new String[0]);
    private static final int[][] PRESET_BANDS = Class2.presets().values().toArray(new int[0][]);

    private void sound() {
        title("Audio", "The factory Bose amplifier, as the factory radio's Audio page set it. Kept for each driver: "
            + "the amp gets a driver's sound when they are in the seat.");
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(18), 0, 0);
        TextView l = text("Setting", 14, pal.subtle);
        l.setPadding(0, 0, dp(14), 0);
        r.addView(l);
        String[] labels = {Prefs.driverName(this, 1), Prefs.driverName(this, 2), "Both"};
        LinearLayout seg = segments(labels, soundTarget - 1, new Pick() {
            @Override
            public void pick(int i) {
                if (soundTarget != i + 1) {
                    soundTarget = i + 1;
                    show(page);
                }
            }
        });
        for (int i = 0; i < 3; i++) {
            seg.getChildAt(i).setLayoutParams(new LinearLayout.LayoutParams(dp(150), LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        r.addView(seg);
        pane.addView(r);
        soundBanner = text("", 14, pal.subtle);
        soundBanner.setPadding(0, dp(10), 0, 0);
        pane.addView(soundBanner);

        // balance and fade as two cards side by side
        audioNote = text("", 14, pal.warn);
        audioNote.setPadding(dp(4), dp(10), 0, 0);
        audioNote.setVisibility(View.GONE);
        audioNote.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                show(THIS_CAR);
            }
        });
        pane.addView(audioNote);
        LinearLayout bf = new LinearLayout(this);
        audioBody.add(bf);
        bf.setOrientation(LinearLayout.HORIZONTAL);
        bf.setBaselineAligned(false);
        pane.addView(bf, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        String[][] sides = {{"BALANCE", "Balance", "Left  ·  Right"}, {"FADE", "Fade", "Front  ·  Rear"}};
        for (int i = 0; i < 2; i++) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lp = weight();
            lp.leftMargin = i == 0 ? 0 : dp(16);
            bf.addView(col, lp);
            LinearLayout side = row(blockIn(col, sides[i][0], 16));
            side.addView(words(sides[i][1], sides[i][2]), weight());
            side.addView(stepper(i, false));
        }
        // two cards side by side: Tone (bass, mid and treble as upright steppers, like an equalizer, and
        // the presets under them) and Sound (sound field, auto volume, restoring and chime volume), as
        // tall as each other
        LinearLayout pair = new LinearLayout(this);
        audioBody.add(pair);
        pair.setOrientation(LinearLayout.HORIZONTAL);
        pair.setBaselineAligned(false);
        pane.addView(pair, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        pair.addView(left, new LinearLayout.LayoutParams(dp(18 + 3 * 116 + 16),       // the three bands
            LinearLayout.LayoutParams.MATCH_PARENT));
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        rl.leftMargin = dp(16);
        pair.addView(right, rl);

        LinearLayout tone = blockIn(left, "TONE", 16);
        ((LinearLayout.LayoutParams) tone.getLayoutParams()).height = 0;
        ((LinearLayout.LayoutParams) tone.getLayoutParams()).weight = 1f;           // as tall as Sound
        LinearLayout bands = row(tone);
        String[] bandNames = {"Bass", "Mid", "Treble"};
        for (int i = 0; i < 3; i++) {
            LinearLayout band = new LinearLayout(this);
            band.setOrientation(LinearLayout.VERTICAL);
            band.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView name = text(bandNames[i], 18, pal.text);
            name.setGravity(Gravity.CENTER_HORIZONTAL);
            name.setPadding(0, 0, 0, dp(8));
            band.addView(name);
            band.addView(stepper(2 + i, true));
            bands.addView(band, new LinearLayout.LayoutParams(dp(116), LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout pr = row(tone);
        pr.setOrientation(LinearLayout.VERTICAL);
        pr.setGravity(Gravity.START);
        pr.addView(words("Presets", "The radio's EQ1-3; Flat = 0 0 0"));
        LinearLayout presets = chipRow(PRESETS, 0, null);
        for (int k = 0; k < presets.getChildCount(); k++) {
            presets.getChildAt(k).setLayoutParams(weight());          // shared out across the card
        }
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        pl.topMargin = dp(10);
        pr.addView(presets, pl);

        LinearLayout sound = blockIn(right, "SOUND", 16);
        ((LinearLayout.LayoutParams) sound.getLayoutParams()).height = 0;
        ((LinearLayout.LayoutParams) sound.getLayoutParams()).weight = 1f;          // as tall as Tone
        sound.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout fr = row(sound);
        fr.addView(words("Sound field", "The amp's DSP setting"), weight());
        fr.addView(chipRow(DriverSound.DSP_NAMES, 1, DriverSound.DSP_CODES));
        LinearLayout ar = row(sound);
        ar.addView(words("Auto volume", "Raises the volume with road noise, in the amp"), weight());
        avcSwitch = makeSwitch();
        ar.addView(avcSwitch);
        ar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                final boolean on = !avcSwitch.isChecked();
                avcSwitch.setChecked(on);
                setSound(new Edit() {
                    @Override
                    public void apply(DriverSound s) {
                        s.avc = on;
                    }
                }, "avc");
            }
        });
        appToggle(sound, AppSettings.KEEP_AMP_VOLUME, "Restore each driver's sound",
            "Sent to the amp at each start and driver change", null);
        // kept by the car, for the driver in the seat
        carToggle(sound, CarFeatures.CHIME, "Enhanced chime volume", "Louder warning chimes, from the amp");
        soundNote = text("", 13, pal.subtle);
        soundNote.setPadding(dp(4), dp(10), 0, 0);
        soundNote.setVisibility(View.GONE);
        pane.addView(soundNote);
        carBannerIn();
        readModules();
    }

    /**
     * A sound setting's - and + buttons with its value between them, side by side or (vertical) + over
     * the value over -. Kept current by refreshSound.
     */
    private LinearLayout stepper(int index, boolean vertical) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER);
        TextView value = text("", 20, pal.text);
        value.setGravity(Gravity.CENTER);
        final Stepper st = new Stepper(index, value);
        steppers.add(st);
        final Runnable send = new Runnable() {
            @Override
            public void run() {
                sendStep(st);
            }
        };
        int[] dirs = vertical ? new int[] {1, -1} : new int[] {-1, 1};
        for (int k = 0; k < 2; k++) {
            final int dir = dirs[k];
            TextView button = text(dir < 0 ? "\u2212" : "+", 24, pal.text);
            button.setGravity(Gravity.CENTER);
            button.setBackground(outline(12));
            button.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int next = Math.max(st.min, Math.min(st.max, st.step + dir));
                    if (next != st.step) {
                        st.touchedAt = SystemClock.uptimeMillis();
                        st.show(next);
                        ui.removeCallbacks(send);
                        ui.postDelayed(send, 150);       // quick taps go as one step to the amp
                    }
                }
            });
            c.addView(button, new LinearLayout.LayoutParams(dp(112), dp(48)));
            if (k == 0) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(vertical ? 112 : 72),
                    LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = lp.bottomMargin = vertical ? dp(10) : 0;
                c.addView(value, lp);
            }
        }
        return c;
    }

    private void sendStep(final Stepper st) {
        final int step = st.step;
        setSound(new Edit() {
            @Override
            public void apply(DriverSound s) {
                s.put(st.index, Class2.encode(st.command, st.part, step));
            }
        }, st.index < 2 ? (st.index == 0 ? "balance" : "fade") : "tone");
    }

    private LinearLayout chipRow(String[] labels, final int kind, int[] codes) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setBackground(outline(10));
        group.setPadding(dp(2), dp(2), dp(2), dp(2));
        for (int i = 0; i < labels.length; i++) {
            final int code = codes != null ? codes[i] : i;
            TextView t = text(labels[i], 15, pal.text);
            t.setGravity(Gravity.CENTER);
            t.setPadding(dp(11), dp(9), dp(11), dp(9));
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (kind == 0) {
                        final int[] bands = PRESET_BANDS[code];
                        setSound(new Edit() {
                            @Override
                            public void apply(DriverSound s) {
                                s.bass = bands[0];
                                s.mid = bands[1];
                                s.treble = bands[2];
                            }
                        }, "tone");
                    } else {
                        setSound(new Edit() {
                            @Override
                            public void apply(DriverSound s) {
                                s.dsp = code;
                            }
                        }, "dsp");
                    }
                    refreshSound(true);
                }
            });
            group.addView(t);
            chips.add(new Chip(t, kind, code));
        }
        return group;
    }

    private interface Edit {
        void apply(DriverSound s);
    }

    /**
     * A sound change for the chosen driver(s): kept for each, and sent to the amp now for the one in the
     * seat. what: the part changed ("volume", "balance", "fade", "tone", "dsp", "avc").
     */
    private void setSound(Edit e, String what) {
        if (CarCheck.blocks(this, "audio")) {
            soundNote(CarCheck.note(this, "audio"), pal.warn);
            return;                                // grayed: nothing kept, nothing sent
        }
        int active = DriverSound.active(this);
        int[] targets = soundTarget == BOTH ? new int[] {1, 2} : new int[] {soundTarget};
        DriverSound now = null;
        int volumeWas = -1;
        for (int d : targets) {
            DriverSound s = DriverSound.of(this, d);
            if (d == active) {
                volumeWas = s.volume;
            }
            e.apply(s);
            s.save(this, d);
            if (d == active) {
                now = s;
            }
        }
        if (now == null) {
            String who = Prefs.driverName(this, soundTarget);
            soundNote(AppSettings.on(this, AppSettings.KEEP_AMP_VOLUME)
                ? "Kept for " + who + ": the amp gets it when " + who + " is in the seat"
                : "Kept for " + who + ". Restore each driver's sound is off, so the amp won't get it by itself",
                pal.subtle);
            return;
        }
        int[] frame;
        int[][] frames;
        switch (what) {
            case "volume":
                int from = Amp.volume(Class2LinkService.carStatus());
                frames = Amp.volumeFrames(from >= 0 ? from : Math.max(0, volumeWas), now.volume);
                break;
            case "balance":
                frames = new int[][] {Class2.ampItemRaw("amp_balance", "step", now.balance)};
                break;
            case "fade":
                frames = new int[][] {Class2.ampItemRaw("amp_fade", "step", now.fade)};
                break;
            case "tone":
                frames = new int[][] {Class2.ampItemRaw("amp_tone", "kind", Class2.commandCode("amp_tone", "kind",
                    "a new setting"), "bass", now.bass, "mid", now.mid, "treble", now.treble)};
                break;
            case "dsp":
                frames = new int[][] {now.dsp == 0 ? Class2.ampItem("amp_sound_field_normal")
                    : Class2.ampItemRaw("amp_sound_field", "field", now.dsp)};
                break;
            default:
                frames = new int[][] {Class2.ampItem(now.avc ? "amp_avc_on" : "amp_avc_off")};
                break;
        }
        frame = frames[frames.length - 1];
        final long sentAt = SystemClock.uptimeMillis();
        if (!Amp.sendUnrecorded(frames)) {
            soundNote("No Class 2 board connected: kept, but not sent to the amp", pal.warn);
            return;
        }
        soundSentAt = sentAt;
        final int echoKey = Amp.keyOf(frame[0], java.util.Arrays.copyOfRange(frame, 1, frame.length));
        soundNote("Sending…", pal.subtle);
        ui.postDelayed(new Runnable() {
            int tries;

            @Override
            public void run() {
                if (soundSentAt != sentAt || soundNote == null) {
                    return;                                  // a newer change reports instead
                }
                CarStatus st = Class2LinkService.carStatus();
                CarStatus.AmpItem it = st != null ? st.ampItems().get(echoKey) : null;
                if (it != null && it.ampAt >= sentAt) {
                    soundNote("The amplifier has it", pal.ok);
                } else if (st != null && st.txRefusedAt >= sentAt) {
                    soundNote(Class2LinkService.txBlockedReason() + ": kept, but not sent to the amp", pal.warn);
                } else if (++tries < 10) {
                    ui.postDelayed(this, 200);
                } else {
                    soundNote("No answer from the amplifier (is the car on?)", pal.warn);
                }
            }
        }, 200);
    }

    private void soundNote(String text, int color) {
        if (soundNote != null) {
            soundNote.setText(text);
            soundNote.setTextColor(color);
            soundNote.setVisibility(View.VISIBLE);
        }
    }

    private void refreshSound(boolean force) {
        if (soundBanner == null) {
            return;
        }
        if (audioNote != null) {                   // the whole page: one note at the top, its rows grayed
            String note = CarCheck.note(this, "audio");
            audioNote.setText(note != null ? note : "");
            audioNote.setVisibility(note != null ? View.VISIBLE : View.GONE);
            float a = CarCheck.blocks(this, "audio") ? 0.35f : 1f;
            for (View v : audioBody) {
                v.setAlpha(a);
            }
        }
        int active = DriverSound.active(this);
        int shown = soundTarget == BOTH ? active : soundTarget;
        DriverSound s = DriverSound.of(this, shown);
        long now = SystemClock.uptimeMillis();
        for (Stepper st : steppers) {
            if (force || now - st.touchedAt > 1500) {
                st.show(Math.max(st.min, Math.min(st.max, st.stepOf(s))));
            }
        }
        for (Chip c : chips) {
            boolean on = c.kind == 0
                ? s.bass == PRESET_BANDS[c.code][0] && s.mid == PRESET_BANDS[c.code][1] && s.treble == PRESET_BANDS[c.code][2]
                : s.dsp == c.code;
            c.view.setBackground(on ? rounded(pal.text, 9) : null);
            c.view.setTextColor(on ? pal.bg : pal.text);
        }
        if (avcSwitch != null) {
            avcSwitch.setChecked(s.avc);
        }
        String inSeat = Prefs.driverName(this, active);
        if (soundTarget == BOTH) {
            soundBanner.setText("A change goes to both drivers, and to the amp now for " + inSeat
                + (seated() > 0 ? ", in the seat." : ", the last driver the car named.") + " Showing " + inSeat + "'s.");
        } else if (soundTarget == active) {
            soundBanner.setText(inSeat + (seated() > 0 ? " is in the seat" : " was the last driver the car named")
                + ": a change plays now.");
        } else {
            soundBanner.setText(Prefs.driverName(this, soundTarget) + " isn't in the seat: a change is kept for them.");
        }
    }

    // ---------- This Car (CarCheck) ----------

    private TextView audioNote;
    private final List<View> audioBody = new ArrayList<>();
    private TextView carSummary, carIdentity, carBoard, carModules;
    private final List<TextView> featureStatus = new ArrayList<>();
    private final List<String> featureNames = new ArrayList<>();
    private TriangleDrawable railTriangle;

    /** A blocked row's note opens This Car. */
    private void openThisCarFrom(TextView note, final CarRow c) {
        note.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (c.blocked) {
                    show(THIS_CAR);
                }
            }
        });
    }

    /** The rail's This Car item: amber with a triangle when the car differs, "Checking..." until it's known. */
    private void refreshRail() {
        if (nav.size() <= THIS_CAR) {
            return;
        }
        TextView t = nav.get(THIS_CAR);
        CarCheck.Verdict v = CarCheck.now(this);
        String name = TITLES[THIS_CAR];
        if (v.state == CarCheck.DIFFERS) {
            if (railTriangle == null) {
                railTriangle = new TriangleDrawable(pal.warn, dp(20));
            }
            t.setText(name);
            t.setTextColor(pal.warn);
            t.setCompoundDrawablesRelative(null, null, railTriangle, null);
            t.setCompoundDrawablePadding(dp(10));
            return;
        }
        t.setCompoundDrawablesRelative(null, null, null, null);
        t.setTextColor(page == THIS_CAR ? pal.text : pal.ink(0xB0));
        if (v.state == CarCheck.CHECKING) {
            android.text.SpannableString sp = new android.text.SpannableString(name + "  Checking…");
            sp.setSpan(new android.text.style.RelativeSizeSpan(0.7f), name.length(), sp.length(), 0);
            sp.setSpan(new android.text.style.ForegroundColorSpan(pal.subtle), name.length(), sp.length(), 0);
            t.setText(sp);
        } else {
            t.setText(name);
        }
    }

    private void thisCar() {
        title("This Car", "How this car and its board compare with the car the app was tested on, and what that "
            + "means for each feature. Worked out from what the car broadcasts anyway: nothing is sent to find out.");
        appToggle(block(null), AppSettings.SEND, "Send to the car",
            "Off, the app only listens. On, it checks the board can transmit, asks for the car's state at start "
            + "and sends what you change here: car settings, sound, units, the oil reset. Tested on a 2006 CTS-V; "
            + "the features below say what is untested on this car", new Runnable() {
                @Override
                public void run() {
                    Class2LinkService.sendingSwitched();
                }
            });
        LinearLayout top = row(block(null));
        top.setOrientation(LinearLayout.VERTICAL);
        top.setGravity(Gravity.NO_GRAVITY);
        carSummary = text("", 20, pal.text);
        top.addView(carSummary);
        carIdentity = text("", 14, pal.subtle);
        carIdentity.setPadding(0, dp(8), 0, 0);
        top.addView(carIdentity);
        LinearLayout board = row(block("THE CLASS 2 BOARD"));
        carBoard = text("", 15, pal.text);
        board.addView(carBoard, weight());
        LinearLayout modules = row(block("MODULES"));
        carModules = text("", 15, pal.text);
        modules.addView(carModules, weight());
        LinearLayout features = block("FEATURES");
        for (Class2.Feature f : Class2.features()) {
            LinearLayout r = row(features);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setGravity(Gravity.NO_GRAVITY);
            r.addView(text(f.label, 17, pal.text));
            TextView st = text("", 14, pal.subtle);
            st.setPadding(0, dp(4), 0, 0);
            r.addView(st);
            featureStatus.add(st);
            featureNames.add(f.name);
        }
        refreshThisCar();
    }

    private void refreshThisCar() {
        if (carSummary == null) {
            return;
        }
        CarCheck.Verdict v = CarCheck.now(this);
        if (v.state == CarCheck.CHECKING) {
            carSummary.setText("Checking…");
            carSummary.setTextColor(pal.subtle);
        } else if (v.state == CarCheck.MATCHES) {
            carSummary.setText("Matches the car this app was tested on");
            carSummary.setTextColor(pal.ok);
        } else {
            carSummary.setText("Differs from the car this app was tested on. " + String.join(" ", v.differences));
            carSummary.setTextColor(pal.warn);
        }
        StringBuilder id = new StringBuilder(CarIdentity.summary(v.vin));
        if (v.vin != null) {
            id.append("\nVIN from the bus (its first character isn't sent): ").append(v.vin);
        }
        id.append("\nTested on a ").append(Class2.referenceTested()).append(". ").append(Class2.cannotTell())
            .append(" So those can't be checked for sure: only the year, engine and modules can.");
        if (v.state == CarCheck.CHECKING) {
            id.append("\nDecided once the car has run for ").append(CarStatus.CENSUS_MS / 1000)
                .append(" s, or from the last drive.");
        }
        carIdentity.setText(id);

        switch (v.board) {
            case CarCheck.BOARD_OK:
                carBoard.setText("Sends and listens: the transmit check passed.");
                carBoard.setTextColor(pal.text);
                break;
            case CarCheck.BOARD_READ_ONLY:
                carBoard.setText("Read only: it listens, but can't send (no transmit stage, or no power to it). Everything "
                    + "that sends to the car is off; every readout the car broadcasts works.");
                carBoard.setTextColor(pal.warn);
                break;
            case CarCheck.BOARD_FAILED:
                carBoard.setText("The transmit check failed (" + Class2LinkService.txCheckText() + "). Sending is off until "
                    + "the next key-on, when it is checked again.");
                carBoard.setTextColor(pal.warn);
                break;
            default:
                carBoard.setText(v.sendingOff
                    ? "Not checked: sending to the car is off, so the app only listens. Switch it on above to check it."
                    : "Not checked yet: the transmit check runs once the car is awake.");
                carBoard.setTextColor(pal.subtle);
                break;
        }

        if (v.modules == null) {
            carModules.setText("Not known yet: listening for each module's heartbeat.");
        } else {
            java.util.Set<Integer> other = new java.util.TreeSet<>(Class2.modules().keySet());
            other.removeAll(v.modules);
            other.removeAll(v.missingNeeded);
            other.remove(Class2.moduleAddress("Tester"));
            StringBuilder m = new StringBuilder(v.modulesFromLastDrive ? "Found on the last drive: " : "Found: ");
            m.append(moduleNames(v.modules));
            if (!v.missingNeeded.isEmpty()) {
                m.append("\nMissing, and a feature needs it: ").append(moduleNames(v.missingNeeded));
            }
            if (!other.isEmpty()) {
                m.append("\nNot heard, and nothing needs it: ").append(moduleNames(other));
            }
            carModules.setText(m);
        }

        for (int i = 0; i < featureStatus.size(); i++) {
            TextView st = featureStatus.get(i);
            String name = featureNames.get(i);
            if (v.state == CarCheck.CHECKING) {
                st.setText("Checking…");
                st.setTextColor(pal.subtle);
                continue;
            }
            switch (v.status(name)) {
                case CarCheck.NOT_AVAILABLE:
                    st.setText("Not available: " + v.reason(name));
                    st.setTextColor(pal.alert);
                    break;
                case CarCheck.LIMITED:
                    st.setText("Limited: " + v.reason(name));
                    st.setTextColor(pal.warn);
                    break;
                case CarCheck.UNTESTED:
                    st.setText("Untested on this car: it may not work");
                    st.setTextColor(pal.warn);
                    break;
                default:
                    st.setText("Works");
                    st.setTextColor(pal.ok);
                    break;
            }
            if ("car_settings".equals(name)) {             // the settings whose own module is missing
                StringBuilder off = new StringBuilder();
                for (Class2.Setting set : Class2.settings()) {
                    if (!v.modules.contains(set.module)) {
                        off.append(off.length() > 0 ? ", " : "").append(set.label);
                    }
                }
                if (off.length() > 0) {
                    st.append("\nNot on this car: " + off);
                }
            }
        }
    }

    private static String moduleNames(java.util.Set<Integer> modules) {
        StringBuilder b = new StringBuilder();
        for (int m : modules) {
            b.append(b.length() > 0 ? ", " : "").append(Class2.moduleName(m))
                .append(String.format(Locale.US, " (%02X)", m));
        }
        return b.toString();
    }

    // ---------- Car: units and service ----------

    /** The car's own, the same for both drivers. */
    private void units() {
        LinearLayout b = block("UNITS, FOR BOTH DRIVERS");
        LinearLayout r = row(b);
        LinearLayout w = words("Metric units",
            "km, km/h, L/100 km and °C, here and in the cluster, as the factory radio's units setting did");
        r.addView(w, weight());
        unitsSwitch = makeSwitch();
        unitsSwitch.setChecked(AppSettings.on(this, AppSettings.METRIC));
        r.addView(unitsSwitch);
        unitsNote = rowNote(w);
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                unitsSwitch.setChecked(!unitsSwitch.isChecked());
                AppSettings.set(SettingsActivity.this, AppSettings.METRIC, unitsSwitch.isChecked());
                sendUnits(unitsSwitch.isChecked());
            }
        });

        LinearLayout svc = block("SERVICE, FOR BOTH DRIVERS");
        LinearLayout o = row(svc);
        LinearLayout ow = words("Reset oil life", "After an oil change. Press and hold");
        o.addView(ow, weight());
        TextView hold = text("Hold", 15, pal.text);
        hold.setPadding(dp(18), dp(8), dp(18), dp(8));
        hold.setBackground(outline(10));
        o.addView(hold);
        oilNote = rowNote(ow);
        if (CarCheck.blocks(this, "oil_life_reset")) {
            o.setAlpha(0.4f);
            note(oilNote, CarCheck.note(this, "oil_life_reset"), pal.warn);
        }
        o.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                resetOil();
                return true;
            }
        });
    }

    /**
     * The radio's units setting (units in app/class2.json). The cluster answers at
     * once with units_query, which the radio answered with the language (English); with the radio gone,
     * that answer is sent too. The app's own units change either way.
     */
    private void sendUnits(final boolean metric) {
        if (CarCheck.blocks(this, "units")) {
            note(unitsNote, CarCheck.note(this, "units") + " The app's own units still change.", pal.warn);
            return;
        }
        final long sentAt = SystemClock.uptimeMillis();
        if (!Class2LinkService.sendToBoard("TX ON", "TX " + Class2.commandText("units", "metric", metric ? 1 : 0),
                "TX " + Class2.commandText("language", "language", "english"))) {
            note(unitsNote, "No Class 2 board connected: the cluster was not told", pal.warn);
            return;
        }
        note(unitsNote, "Sending…", pal.subtle);
        ui.postDelayed(new Runnable() {
            int tries;

            @Override
            public void run() {
                CarStatus s = Class2LinkService.carStatus();
                if (s != null && s.unitsQueryAt >= sentAt) {
                    note(unitsNote, "The cluster answered (" + (metric ? "metric" : "English") + ")", pal.ok);
                    Class2LinkService.sendToBoard("TX OFF");
                } else if (s != null && s.txRefusedAt >= sentAt) {
                    note(unitsNote, Class2LinkService.txBlockedReason() + ": the cluster was not told", pal.warn);
                } else if (++tries < 15) {
                    ui.postDelayed(this, 200);
                } else {
                    note(unitsNote, "No answer from the cluster: not confirmed", pal.warn);
                    Class2LinkService.sendToBoard("TX OFF");
                }
            }
        }, 200);
    }

    /** Oil life reset (oil_life_reset in app/class2.json); the ECM then reports oil_life FF, 100 %. */
    private void resetOil() {
        if (CarCheck.blocks(this, "oil_life_reset")) {
            note(oilNote, CarCheck.note(this, "oil_life_reset"), pal.warn);
            return;
        }
        final long sentAt = SystemClock.uptimeMillis();
        if (!Class2LinkService.sendToBoard("TX ON", "TX " + Class2.commandText("oil_life_reset"))) {
            note(oilNote, "No Class 2 board connected: not sent", pal.warn);
            return;
        }
        note(oilNote, "Resetting…", pal.subtle);
        ui.postDelayed(new Runnable() {
            int tries;

            @Override
            public void run() {
                CarStatus s = Class2LinkService.carStatus();
                if (s != null && s.oilAt >= sentAt && s.oilRaw == 0xFF) {
                    note(oilNote, "Oil life reset to 100 %", pal.ok);
                    Class2LinkService.sendToBoard("TX OFF");
                } else if (s != null && s.txRefusedAt >= sentAt) {
                    note(oilNote, Class2LinkService.txBlockedReason() + ": not sent", pal.warn);
                } else if (++tries < 15) {
                    ui.postDelayed(this, 200);
                } else {
                    note(oilNote, "No reply from the car: not confirmed", pal.warn);
                    Class2LinkService.sendToBoard("TX OFF");
                }
            }
        }, 200);
    }

    private void debugPage() {
        title("Debug", null);
        debug = new DebugPanel(this, pal, pane);
    }

    /** The build, and the 3D car's credit: its license asks for it to be shown where people can find it. */
    private void about() {
        title("About", "CTSDIC, build " + BuildInfo.STAMP + ".");
        LinearLayout b = block("3D CAR");
        TextView credit = text(assetText("CREDITS.txt"), 15, pal.text);
        credit.setPadding(dp(18), dp(14), dp(16), dp(16));
        credit.setLineSpacing(0, 1.15f);
        credit.setAutoLinkMask(android.text.util.Linkify.WEB_URLS);
        credit.setLinkTextColor(pal.text);
        b.addView(credit);
    }

    /** A text file packed in the APK's assets (UTF-8), or a line saying it is missing. */
    private String assetText(String name) {
        try (java.io.InputStream in = getAssets().open(name)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (java.io.IOException e) {
            return name + " is missing from this build.";
        }
    }

    // ---------- every half second ----------

    private void tick() {
        long now = SystemClock.uptimeMillis();
        int seated = seated();
        seatStatus.setText(seated > 0 ? "● " + Prefs.driverName(this, seated) + " in the seat" : "Driver not known yet");
        seatStatus.setTextColor(seated > 0 ? pal.text : pal.subtle);
        String usb = Class2LinkService.usbStatus;
        boolean connected = usb.startsWith("Connected");
        boardStatus.setText(connected ? "Class 2 board connected" : "No Class 2 board");
        refreshSegments();
        refreshCar(now);
        refreshSound(false);
        refreshRail();
        refreshThisCar();
        if (debug != null && ticks++ % 2 == 0) {
            debug.refresh();
        }
    }

    // ---------- building blocks ----------

    private interface Pick {
        void pick(int i);
    }

    /** A heading (or none) and a rounded card that rows go in, with hairlines between them. */
    private LinearLayout block(String heading) {
        return blockIn(pane, heading, 24);
    }

    /** As block, in `parent` (a column) rather than the page, `gap` dp below what is above. */
    private LinearLayout blockIn(LinearLayout parent, String heading, int gap) {
        if (heading != null) {
            TextView h = text(heading, 12, pal.subtle);
            h.setLetterSpacing(0.1f);
            h.setPadding(dp(4), dp(gap), 0, dp(8));
            parent.addView(h);
        }
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(pal.card, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = heading != null ? 0 : dp(18);
        parent.addView(card, lp);
        return card;
    }

    private LinearLayout row(LinearLayout block) {
        if (block.getChildCount() > 0) {
            View hair = new View(this);
            hair.setBackgroundColor(pal.ink(0x18));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(1)));
            lp.leftMargin = dp(18);
            block.addView(hair, lp);
        }
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(18), dp(14), dp(16), dp(14));
        r.setMinimumHeight(dp(64));
        Drawable ripple = selectable();
        if (ripple != null) {
            r.setForeground(ripple);
        }
        block.addView(r, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        return r;
    }

    /**
     * The warning chime's volume: a slider (it plays the chime when let go, so you hear the new level)
     * and a Preview button. On top of the head unit's own media volume. Returns the row.
     */
    private View chimeVolume(LinearLayout b) {
        LinearLayout r = row(b);
        r.addView(words("Chime volume", "Let go of the slider, or tap Preview, to hear it"), weight());
        final SeekBar slider = new SeekBar(this);
        slider.setMax(100);
        slider.setProgress(AppSettings.chimeVolume(this));
        slider.setProgressTintList(ColorStateList.valueOf(pal.ok));
        slider.setThumbTintList(ColorStateList.valueOf(pal.ok));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(pal.ink(0x40)));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser) {
                    AppSettings.setChimeVolume(SettingsActivity.this, progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                WarningChime.play(s.getProgress() / 100f);
            }
        });
        r.addView(slider, new LinearLayout.LayoutParams(dp(300), dp(48)));
        TextView preview = text("Preview", 15, pal.text);
        preview.setPadding(dp(18), dp(8), dp(18), dp(8));
        // Its own press feedback (the row's ripple doesn't reach a button inside it): a soft fill that
        // fades in while pressed and out again after.
        GradientDrawable pressed = outline(10);
        pressed.setColor(pal.ink(0x22));
        StateListDrawable look = new StateListDrawable();
        look.addState(new int[] {android.R.attr.state_pressed}, pressed);
        look.addState(new int[0], outline(10));
        look.setEnterFadeDuration(60);
        look.setExitFadeDuration(220);
        preview.setBackground(look);
        preview.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                WarningChime.play(slider.getProgress() / 100f);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(12);
        r.addView(preview, lp);
        r.setAlpha(AppSettings.on(this, AppSettings.WARNING_CHIME) ? 1f : 0.4f);
        return r;
    }

    /** One of the app's own switches (AppSettings); the whole row toggles. Returns the row. */
    private View appToggle(LinearLayout b, final String key, String title, String detail, final Runnable onChange) {
        LinearLayout r = row(b);
        r.addView(words(title, detail), weight());
        final Switch sw = makeSwitch();
        sw.setChecked(AppSettings.on(this, key));
        r.addView(sw);
        r.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.setChecked(!sw.isChecked());
                AppSettings.set(SettingsActivity.this, key, sw.isChecked());
                if (onChange != null) {
                    onChange.run();
                }
            }
        });
        return r;
    }

    private Switch makeSwitch() {
        Switch sw = new Switch(this);
        // Green when on, gray when off, whatever the unit's own theme does with switches.
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[] {pal.ok, 0xFFB0B6BE}));
        sw.setTrackTintList(new ColorStateList(states, new int[] {0x993DDC84, 0x558A9099}));
        sw.setScaleX(1.2f);
        sw.setScaleY(1.2f);
        sw.setClickable(false);                              // the row takes the tap
        return sw;
    }

    /** Segments in one outlined group, the chosen one filled. */
    private LinearLayout segments(String[] labels, int chosen, final Pick pick) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setBackground(outline(10));
        group.setPadding(dp(2), dp(2), dp(2), dp(2));
        for (int i = 0; i < labels.length; i++) {
            final int k = i;
            boolean on = i == chosen;
            TextView seg = text(labels[i], 16, on ? pal.bg : pal.text);
            seg.setGravity(Gravity.CENTER);
            seg.setPadding(dp(16), dp(8), dp(16), dp(8));
            seg.setSingleLine(false);
            if (on) {
                seg.setBackground(rounded(pal.text, 9));
            }
            seg.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pick.pick(k);
                }
            });
            group.addView(seg, new LinearLayout.LayoutParams(dp(84), LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        return group;
    }

    private LinearLayout words(String title, String detail) {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.addView(text(title, 18, pal.text));
        if (detail != null && !detail.isEmpty()) {
            TextView d = text(detail, 13, pal.subtle);
            d.setPadding(0, dp(2), dp(14), 0);
            w.addView(d);
        }
        return w;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private static void note(TextView note, String text, int color) {
        note.setText(text);
        note.setTextColor(color);
        note.setVisibility(View.VISIBLE);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable outline(int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, dp(1)), pal.ink(0x40));
        return g;
    }

    private Drawable selectable() {
        TypedValue v = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, v, true) && v.resourceId != 0) {
            return getDrawable(v.resourceId);
        }
        return null;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private static int indexOf(String[] a, String v) {
        for (int i = 0; i < a.length; i++) {
            if (a[i].equals(v)) {
                return i;
            }
        }
        return 0;
    }

    private int dp(int v) {
        return AlertOverlay.dp(this, v);
    }
}
