package io.github.banks4004.ctsdic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the app knows about the car from the board's lines: the DIC messages that are on, the doors
 * and the trunk, the lamps and the dashboard values. What each frame is and what its bytes mean comes
 * from Class2 (app/class2.json); this class keeps the state and decides what the app does with it.
 * Each line reports what it changed: a banner to pop up, and whether the corner indicators need
 * redrawing. Main thread only.
 */
final class CarStatus {

    static final int C_WARN = 0xFFFFB020;     // the warning colors
    static final int C_ALERT = 0xFFFF5252;
    static final int C_INFO = 0xFF8A9099;

    private final int[] dic = new int[256];           // -1 not seen yet, 0 off, 1 on
    private final boolean[] doors = new boolean[4];   // door modules A0-A3
    private boolean trunk;
    // When each warning was last heard as on (uptime ms), for the Warnings page: a warning swiped
    // away there stays away until the car sends it again.
    private final long[] dicOnAt = new long[256];
    private final long[] doorOpenAt = new long[4];
    private long trunkOpenAt;
    /** Warnings page: when each was swiped away (key -> uptime ms). Main thread only. */
    final java.util.Map<String, Long> dismissed = new java.util.HashMap<>();

    // Dashboard values, decoded from the frames in app/class2.json.
    // -1 = not heard yet. The *At times are uptime ms, so "fresh since" checks are easy.
    int ifeRaw = -1;                   // IPC A8 83 60 07 hh ll: 1/256 L per 100 km; FFFF = stopped
    long ifeAt;
    int voltRaw = -1;                  // DIM C8 73 40 08 hh ll: 0.01 V (answer to C9 72 F1 08)
    long voltAt;
    long fuelAt;                       // IPC A8 83 60 20 hh ll: fuel level (answer to C9 82 F1 20)
    int oilRaw = -1;                   // ECM C8 4B 10 14 xx: oil life, xx * 100 / 255 % (answer to E9 4A F1 14)
    long oilAt;
    int outsideDicRaw = -1;            // HVAC 68 F3 99 10 xx at key-on: the DIC's value, C = xx / 2 - 40
    int outsideSensorC = Integer.MIN_VALUE;   // HVAC 88 B3 99 20 xx: the raw sensor, C = xx - 40
    int outsideShownC = Integer.MIN_VALUE;    // what to show (see outside())
    private long outsideRiseAt;
    private int powerMode = -1;        // DIM 28 FF 40 06 pm: 07 = run
    // Replies to the Settings screen's commands.
    long txRefusedAt;                  // a transmit was held back (Class2LinkService.txBlockedReason) or TX was off
    long unitsQueryAt;                 // the cluster's A9 EA 60 48, its answer to a units change

    // The engine and the driver.
    int rpm = -1;                      // ECM 88 1B 10 10 hh ll: rpm x 4, sent on change (~30 rpm), up to ~3/s
    int coolantC = Integer.MIN_VALUE;  // ECM 68 49 10 10 xx: C = xx - 40, on change
    int pedalPct = -1;                 // ECM 68 13 10 11 xx: accelerator, 00-FE, on change
    // The wideband AFR, from the board's own "@AFR" lines (not Class 2: see onAfr). Millivolts from the
    // Zt-3; AfrBox applies the scale. The richest and leanest readings are kept while the accelerator is
    // pressed, so a closed-throttle overrun (fuel cut reads full lean) doesn't take the lean peak.
    int afrMv = -1;
    long afrAt;
    int afrRichMv = -1, afrLeanMv = -1;
    static final int AFR_PEAK_PEDAL = 10;      // percent pressed before the peaks count
    int oilKpa = -1;                   // ECM 88 4B 10 11 xx: oil pressure x 4 kPa
    int driver = -1;                   // driver door 88 CF A4 07 dd: the current driver, 1 or 2
    double fuelGph = -1;               // from ECM 88 83 10 0A hh ll, a fuel-used counter; see onFuelCount
    long fuelGphAt;
    // The counter's last few readings (uptime ms, running total) for the flow over FLOW_SPAN_MS.
    private final long[] flowT = new long[16];
    private final long[] flowC = new long[16];
    private int flowN, flowHead;
    private int fuelLast = -1;
    private long fuelTotal;
    /** Counts per US gallon: fitted to instant economy x speed on the test car. */
    static final double FUEL_COUNTS_PER_GAL = Class2.constant("fuel_used", "counts_per_gallon");
    private static final long FLOW_SPAN_MS = 4000;

    static final int PM_RUN = Class2.code("power_mode", "mode", "run");
    /** A scan tool's address, which the app's own reads are sent as: not a module of the car. */
    private static final int TESTER = Class2.moduleAddress("Tester");

    /**
     * The ECM's fuel-used counter (16 bits, wraps), every 0.5 s: the flow is how fast it climbs,
     * taken over the last few seconds so one late message does not make it jump. Returns the fuel
     * used since the last reading, in counts (0 for the first reading or after a gap).
     */
    private int onFuelCount(int raw, long now) {
        int used = 0;
        if (fuelLast >= 0) {
            int d = raw - fuelLast;
            if (d < 0) {
                d += 65536;
            }
            if (d > 4000) {                // a gap (e.g. the board was reset): start over
                flowN = 0;
            } else {
                used = d;
            }
            fuelTotal += d;
        }
        fuelLast = raw;
        flowHead = (flowHead + 1) % flowT.length;
        flowT[flowHead] = now;
        flowC[flowHead] = fuelTotal;
        flowN = Math.min(flowN + 1, flowT.length);
        // the oldest reading still inside the span
        int oldest = flowHead;
        for (int i = 1; i < flowN; i++) {
            int k = (flowHead - i + flowT.length) % flowT.length;
            if (now - flowT[k] > FLOW_SPAN_MS) {
                break;
            }
            oldest = k;
        }
        long dt = now - flowT[oldest];
        if (dt >= 1500) {
            fuelGph = (fuelTotal - flowC[oldest]) * 3_600_000.0 / dt / FUEL_COUNTS_PER_GAL;
            fuelGphAt = now;
        }
        return used;
    }

    /** What one line changed. */
    static final class Change {
        AlertOverlay.Msg banner;
        boolean indicators;
        boolean keyOn;                 // the power mode just became RUN (or was first seen in RUN)
        int distCounts;                // the ECM's distance counter since its last message (4000 a mile)
        boolean visual;                // a door, the trunk or a lamp changed: the 3D car should show it
        int fuelCounts;                // fuel used since the last counter reading (FUEL_COUNTS_PER_GAL)
    }

    // The lamps, in the 3D car's order (CarModel.Chunk.lampBy): low beam, high beam, parking, brake,
    // turn L, turn R, reverse, fog. Turn signals are not on Class 2, so those two stay off.
    static final int LOW = 0, HIGH = 1, PARK = 2, BRAKE = 3, REVERSE = 6, FOG = 7;
    private final boolean[] lamps = new boolean[8];

    boolean door(int i) {
        return doors[i];
    }

    boolean trunk() {
        return trunk;
    }

    boolean lamp(int i) {
        return lamps[i];
    }

    // Speed: the ECM's Class 2 message (88 29 10 02, km/h x 128). Sent only on change, so its last value
    // stands while the bus is awake.
    double speedMph;                   // 0 when stopped
    long speedAt;                      // uptime ms it was last current, 0 = never
    double busMph = -1;                // -1 until the ECM has sent it
    // The launch timers beside the car, fed every ECM speed (here, so a run carries on behind other pages).
    final LaunchTimer zeroSixty = new LaunchTimer(false);
    final LaunchTimer quarterMile = new LaunchTimer(true);
    private int distLast = -1;         // ECM distance counter 88 7B 10 06 (4000 a mile), last reading

    // More from the engine, the transmission and the ABS module.
    int gear = -1;                     // ECM 88 3B 10 03: 1-6, 0 neutral / clutch in, -1 unknown
    int intakeC = Integer.MIN_VALUE;   // ECM A8 0B 10 20: xx - 40, intake air
    int transTempC = Integer.MIN_VALUE; // ECM C8 3B 10 10: xx - 40, transmission temperature (rare)
    int fuelEcm = -1;                  // ECM A8 83 10 12: fuel level, xx / 255 (the FUEL readout)
    /**
     * Sideways g, EBCM 68 85 28 03 xx: signed, ~0.01 g a step (scale estimated from the wheel speeds;
     * the cluster's g reading is the check), + turning right. Sent on change: held until the bus sleeps.
     */
    float latG;
    long latAt;
    // Recent speeds from each source, for fore-aft g (lonG).
    private final SpeedTrace busTrace = new SpeedTrace();
    /**
     * The ABS module's four wheel speeds, EBCM 88 25 28 09 a b c d: LF RF LR RR (the driven rear pair
     * runs ahead under wheelspin), ABS_MPH_PER_COUNT each, ~1.7 a second.
     */
    final int[] wheelRaw = {-1, -1, -1, -1};
    long wheelAt;
    static final float ABS_MPH_PER_COUNT = (float) Class2.constant("wheel_speeds", "mph_per_count");

    CarStatus() {
        clear();
    }

    /**
     * Forget the warnings, doors and trunk, e.g. when the bus goes quiet at key-off; the car
     * re-announces them at wake-up. The dashboard values stay as last known.
     */
    void clear() {
        lowKnown = false;
        backlight = -1;
        Arrays.fill(dic, -1);
        Arrays.fill(doors, false);
        Arrays.fill(lamps, false);
        trunk = false;
        powerMode = -1;                // so the next RUN counts as a key-on
        coolantC = Integer.MIN_VALUE;  // these are only sent on change: shown as last known from here
        pedalPct = -1;
        oilKpa = -1;
        rpm = -1;
        busMph = -1;
        distLast = -1;
        zeroSixty.busQuiet();
        quarterMile.busQuiet();
        gear = -1;
        intakeC = Integer.MIN_VALUE;   // sent at key-on and on change: "--" until the ECM speaks again
        wheelAt = 0;
        latG = 0;
        latAt = 0;
        driver = -1;
        heard.clear();                 // the VIN is kept: the car doesn't change
        vinParts = 0;
        runSince = 0;
        flowN = 0;                     // the counter carries on, but not across the gap
        fuelLast = -1;
    }

    private volatile long frameAt;        // uptime ms of the last frame from the bus

    // Which car this is, from what it broadcasts anyway (nothing is asked): the VIN (message vin, after
    // key-on) and the modules heard since the bus woke, by the sender byte of every frame the table
    // knows (each module's heartbeat comes every couple of seconds). The board only powers up with the
    // key, so the key-on moment itself can be missed: the clock for "every module has had its say" starts
    // when the app first knows the car is running (its power mode, or the ECM's heartbeat standing in).
    /** The VIN as the bus gives it, characters 2-17, or null until all four parts have come. */
    String vin;
    private final char[] vinChars = new char[16];
    private int vinParts;                 // bit n: part n (02-05) heard
    private final java.util.TreeMap<Integer, Long> heard = new java.util.TreeMap<>();
    private long runSince;                // uptime ms the car was first known to be running, 0 = not
    /** How long after the car is known to be running every module has had time to send its heartbeat. */
    static final long CENSUS_MS = 10_000;

    /** The modules heard since the bus woke (addresses, ascending). */
    java.util.Set<Integer> modulesHeard() {
        return new java.util.TreeSet<>(heard.keySet());
    }

    /** Whether the car has been running long enough that a module not heard is most likely not there. */
    boolean censusSettled(long now) {
        return runSince > 0 && now - runSince >= CENSUS_MS;
    }

    /** The dash backlight: 1 night, 0 day (DIM 48 DF 40 91 / 11), -1 until seen. Follows the park lamps. */
    volatile int backlight = -1;
    /** The lamp module has said whether the headlamps are on (DIM item 1) since the bus woke. */
    volatile boolean lowKnown;

    /** A DIC message is on (as the car last said). */
    boolean dicOn(int id) {
        return id >= 0 && id < 256 && dic[id] == 1;
    }

    /**
     * The settings the car's modules keep, as they answer the radio's reads and echo its writes:
     * driver door A4 (CF), amp 81 / DIM 40 (97), DIM 40 (DB), memory seat A6 (C9), RIM 42 (C5), door A4 (CB),
     * door A1 (C3). By function, module and item (bit 7 off); the item byte and the data after it.
     */
    private final java.util.HashMap<Integer, int[]> moduleSettings = new java.util.HashMap<>();
    private final java.util.HashMap<Integer, Long> moduleSettingTimes = new java.util.HashMap<>();
    /** The last driver the door module named, kept through a bus-quiet gap (driver goes back to -1). */
    private int namedDriver = -1;

    synchronized int[] moduleSetting(int function, int module, int item) {
        return moduleSettings.get(function << 16 | module << 8 | (item & 0x7F));
    }

    /** Uptime ms the module last answered or echoed this setting, 0 = not since the driver came in. */
    synchronized long moduleSettingAt(int function, int module, int item) {
        Long t = moduleSettingTimes.get(function << 16 | module << 8 | (item & 0x7F));
        return t != null ? t : 0;
    }

    /** Another driver: the modules now hold that driver's settings, not yet read. */
    private synchronized void forgetModuleSettings() {
        moduleSettings.clear();
        moduleSettingTimes.clear();
    }

    private synchronized void noteModuleSetting(int[] f, int j) {
        Class2.Match a = Class2.match("setting_answer", f, j);
        if (a != null) {
            int k = a.raw("function") << 16 | a.raw("module") << 8 | a.intValue("item");
            moduleSettings.put(k, a.from("ii"));
            moduleSettingTimes.put(k, android.os.SystemClock.uptimeMillis());
        }
    }

    /**
     * The amplifier (81), for Settings → Audio: the radio's settings to it, 8A 94 80 cc .. (with an
     * aftermarket head unit, from its radio interface standing in for the factory radio, or from the app),
     * and the amp's echo, xA 95 81 cc ..; by item cc and its first byte (cc << 8 | b), bytes after cc
     * (no CRC).
     */
    static final class AmpItem {
        int[] car, ours, amp;           // last from the car's radio interface, from us, the amp's echo
        long carAt, oursAt, ampAt;
        long changedAt;                 // when the car's or the amp's value last changed

        AmpItem copy() {
            AmpItem a = new AmpItem();
            a.car = car;
            a.ours = ours;
            a.amp = amp;
            a.carAt = carAt;
            a.oursAt = oursAt;
            a.ampAt = ampAt;
            a.changedAt = changedAt;
            return a;
        }
    }

    private final java.util.TreeMap<Integer, AmpItem> amp = new java.util.TreeMap<>();
    // The app's amp frames of the last 2 s: item, then bytes; and when each was noted.
    private final java.util.ArrayList<int[]> sentFrames = new java.util.ArrayList<>();
    private final java.util.ArrayList<Long> sentTimes = new java.util.ArrayList<>();

    /** The app is about to send this: its frame coming back on the bus is ours, not the car's. */
    synchronized void noteAmpSent(int item, int[] bytes) {
        long now = android.os.SystemClock.uptimeMillis();
        int[] f = new int[bytes.length + 1];
        f[0] = item;
        System.arraycopy(bytes, 0, f, 1, bytes.length);
        sentFrames.add(f);
        sentTimes.add(now);
        while (!sentTimes.isEmpty() && (now - sentTimes.get(0) > 2000 || sentFrames.size() > 16)) {
            sentFrames.remove(0);
            sentTimes.remove(0);
        }
    }

    /** Whether the page sent this frame in the last 2 s (and forget it: each is only ours once). */
    private boolean oursJustSent(int item, int[] bytes, long now) {
        for (int i = 0; i < sentFrames.size(); i++) {
            int[] f = sentFrames.get(i);
            if (f[0] == item && now - sentTimes.get(i) < 2000
                && Arrays.equals(Arrays.copyOfRange(f, 1, f.length), bytes)) {
                sentFrames.remove(i);
                sentTimes.remove(i);
                return true;
            }
        }
        return false;
    }

    synchronized java.util.TreeMap<Integer, AmpItem> ampItems() {
        java.util.TreeMap<Integer, AmpItem> out = new java.util.TreeMap<>();
        for (java.util.Map.Entry<Integer, AmpItem> e : amp.entrySet()) {
            out.put(e.getKey(), e.getValue().copy());
        }
        return out;
    }

    /** The radio's command to the amp, or the amp's echo. True if the frame was one. */
    private synchronized boolean ampFrame(Class2.Match m, long now) {
        // amp_command is 8A only: 8B 94 80 .. are the radio's polls. The amp's echo is AA or 8A 95 81;
        // its CB 95 81 .. at wake (capability reports, probably) are left out.
        boolean echo = m.is("amp_echo");
        if (!echo && !m.is("amp_command")) {
            return false;
        }
        int item = m.raw("item");
        int[] bytes = m.rest();                                        // without the CRC
        int key = item << 8 | (bytes.length > 0 ? bytes[0] : 0);   // the sub-item: 80, or A0 / A1 at wake
        AmpItem a = amp.get(key);
        if (a == null) {
            a = new AmpItem();
            amp.put(key, a);
        }
        if (echo) {
            if (a.amp != null && !Arrays.equals(a.amp, bytes)) {
                a.changedAt = now;
            }
            a.amp = bytes;
            a.ampAt = now;
        } else if (oursJustSent(item, bytes, now)) {
            a.ours = bytes;
            a.oursAt = now;
        } else {
            if (a.car != null && !Arrays.equals(a.car, bytes)) {
                a.changedAt = now;
            }
            a.car = bytes;
            a.carAt = now;
            if (item == Amp.VOLUME && bytes.length >= 2 && bytes[0] == 0x80) {
                carVolumeAt = now;
                carVolumeLevel = Amp.volumeLevel(bytes[1]);
            }
        }
        return true;
    }

    /** The car's radio interface setting the amp volume (16 80 xx), not us: when, and the level. */
    volatile long carVolumeAt;
    volatile int carVolumeLevel = -1;

    /** Frames arriving: the car is awake (the heartbeats come every couple of seconds). */
    boolean busAwake(long now) {
        return frameAt > 0 && now - frameAt < 5000;
    }

    Change apply(String line) {
        Change ch = new Change();
        if (line.startsWith("# bus quiet")) {
            clear();
            ch.indicators = true;
            ch.visual = true;
            return ch;
        }
        if (line.startsWith("# TX is off")) {
            txRefusedAt = android.os.SystemClock.uptimeMillis();
            return ch;
        }
        if (line.startsWith("@AFR")) {
            onAfr(line);
            return ch;
        }
        int[] f = frame(line);
        if (f == null) {
            return ch;
        }
        frameAt = android.os.SystemClock.uptimeMillis();
        // The first byte-looking token can be the sketch's millisecond count (under 100 ms after a
        // reset it is two digits), so try the frame from the first and the second token.
        long now = android.os.SystemClock.uptimeMillis();
        if (busMph >= 0) {
            speedAt = now;                 // held: the ECM sends speed only when it changes
        }
        for (int j = 0; j <= 1 && j + 4 <= f.length; j++) {
            noteModuleSetting(f, j);
            Class2.Match m = Class2.match(f, j);
            if (m != null && f[j + 2] != TESTER) {
                heard.put(f[j + 2], now);              // the sender: every message here has it third
            }
            if (m != null && (lampFrame(m, ch) || dashboard(m, now, ch) || ampFrame(m, now) || body(m, now, ch))) {
                return ch;
            }
        }
        return ch;
    }

    /** The DIC warnings, the doors and the trunk. True if the frame was one of them. */
    private boolean body(Class2.Match m, long now, Change ch) {
        switch (m.name()) {
            case "dic_message":
                dicMessage(m.raw("state"), m.raw("id"), ch);
                return true;
            case "door": {
                int d = m.intValue("door");
                boolean open = m.flag("ajar");
                if (open) {
                    doorOpenAt[d] = now;
                }
                if (doors[d] != open) {
                    doors[d] = open;
                    ch.visual = true;
                    ch.indicators = true;
                }
                return true;
            }
            case "vin": {
                int part = m.raw("part") - 2;                 // 0-3: characters 2-5, 6-9, 10-13, 14-17
                int[] chars = m.from("aa");
                for (int i = 0; i < 4 && i < chars.length; i++) {
                    vinChars[part * 4 + i] = (char) chars[i];
                }
                vinParts |= 1 << part;
                if (vinParts == 0x0F) {
                    vin = new String(vinChars);
                }
                return true;
            }
            case "trunk": {
                boolean open = m.flag("open");
                if (open) {
                    trunkOpenAt = now;
                }
                if (trunk != open) {
                    trunk = open;
                    ch.visual = true;
                    ch.indicators = true;
                    if (open) {
                        ch.banner = new AlertOverlay.Msg("TRUNK OPEN");
                    }
                }
                return true;
            }
            default:
                return false;
        }
    }

    /** The lamps (app/class2.json: brake_pedal, reverse, the DIM's items, backlight). True if the frame was one. */
    private boolean lampFrame(Class2.Match m, Change ch) {
        switch (m.name()) {
            case "brake_pedal":
                setLamp(BRAKE, m.flag("pressed"), ch);
                return true;
            case "reverse":
                setLamp(REVERSE, m.flag("on"), ch);
                return true;
            case "headlamps":
                setLamp(LOW, m.flag("on"), ch);     // the answer to the app's start-up read counts too
                lowKnown = true;
                return true;
            case "high_beams":
                setLamp(HIGH, m.flag("on"), ch);
                return true;
            case "fog_lamps":
                setLamp(FOG, m.flag("on"), ch);
                return true;
            case "park_lamps":
                setLamp(PARK, m.flag("on"), ch);    // two messages carry the parking lamps; the last wins
                return true;
            case "backlight": {
                boolean night = m.flag("night");
                setLamp(PARK, night, ch);
                backlight = night ? 1 : 0;
                return true;
            }
            default:
                return false;
        }
    }

    private void setLamp(int which, boolean on, Change ch) {
        if (lamps[which] != on) {
            lamps[which] = on;
            ch.visual = true;
        }
    }

    /** The dashboard's messages. True if the frame was one of them. */
    private boolean dashboard(Class2.Match m, long now, Change ch) {
        switch (m.name()) {
            case "fuel_economy":
                ifeRaw = m.raw("l_per_100km");
                ifeAt = now;
                return true;
            case "battery_voltage":
                voltRaw = m.raw("volts");
                voltAt = now;
                return true;
            case "fuel_level_ipc":
                fuelAt = now;
                return true;
            case "oil_life":
                oilRaw = m.raw("percent");
                oilAt = now;
                return true;
            case "outside_temp_display":                // the module's own filtered value: take it as is
                outsideDicRaw = m.raw("celsius");
                outsideShownC = m.intValue("celsius");
                outsideRiseAt = now;
                return true;
            case "outside_temp_sensor":
                outsideSensorC = m.intValue("celsius");
                outside(now);
                return true;
            case "power_mode": {
                int pm = m.raw("mode");
                ch.keyOn = pm == PM_RUN && powerMode != PM_RUN;
                powerMode = pm;
                runSince = pm != PM_RUN ? 0 : runSince > 0 ? runSince : now;
                return true;
            }
            case "lateral_g":
                latG = m.floatValue("g");
                latAt = now;
                return true;
            case "wheel_speeds":
                wheelRaw[0] = m.raw("left_front");
                wheelRaw[1] = m.raw("right_front");
                wheelRaw[2] = m.raw("left_rear");
                wheelRaw[3] = m.raw("right_rear");
                wheelAt = now;
                return true;
            case "speed":
                busMph = m.doubleValue("kmh") / 1.609344;
                busTrace.add(now, busMph);
                speedMph = busMph;
                speedAt = now;
                zeroSixty.onSpeed(now, busMph);
                quarterMile.onSpeed(now, busMph);
                return true;
            case "distance": {
                int raw = m.raw("counts");
                if (distLast >= 0) {
                    int d = (raw - distLast + 65536) % 65536;
                    if (d < 4000) {            // more than a mile between messages is a gap, not driving
                        ch.distCounts = d;
                    }
                }
                distLast = raw;
                return true;
            }
            case "gear":
                gear = m.intValue("gear");
                return true;
            case "intake_air":
                intakeC = m.intValue("celsius");
                return true;
            case "trans_temp":
                transTempC = m.intValue("celsius");
                return true;
            case "fuel_level":
                fuelEcm = m.raw("percent");
                return true;
            case "rpm":
                rpm = m.intValue("rpm");
                return true;
            case "coolant":
                coolantC = m.intValue("celsius");
                return true;
            case "units_query":
                unitsQueryAt = now;
                return true;
            case "oil_pressure":
                oilKpa = m.intValue("kpa");
                return true;
            case "accelerator":
                pedalPct = m.intValue("percent");
                return true;
            case "driver": {
                int d = m.raw("driver");
                if (d == 1 || d == 2) {
                    if (namedDriver > 0 && d != namedDriver) {
                        forgetModuleSettings();
                    }
                    namedDriver = d;
                    driver = d;
                }
                return true;
            }
            case "fuel_used":
                ch.fuelCounts = onFuelCount(m.raw("counts"), now);
                return true;
            case "heartbeat":
                if (m.raw("module") != 0x10) {
                    return false;
                }
                // The ECM's heartbeat, every couple of seconds and only with the key on. The power mode is
                // sent only when it changes, so a head unit that boots after the key misses it: the
                // heartbeat stands in for RUN when the power mode is unknown.
                if (powerMode == -1) {
                    powerMode = PM_RUN;
                    ch.keyOn = true;
                    runSince = now;
                }
                return true;
            default:
                return false;
        }
    }

    /**
     * The outside temperature as the DIC would show it, filtered: the raw sensor heat-soaks when
     * parked after a drive, so a drop shows at once but a rise creeps in at 1 C per 10 minutes. The
     * HVAC's key-on value resets it.
     */
    private void outside(long now) {
        if (outsideShownC == Integer.MIN_VALUE || outsideSensorC < outsideShownC) {
            outsideShownC = outsideSensorC;
            outsideRiseAt = now;
        } else if (outsideSensorC > outsideShownC && now - outsideRiseAt >= 600_000L) {
            outsideShownC++;
            outsideRiseAt = now;
        }
    }

    private void dicMessage(int state, int id, Change ch) {
        int stateOn = Class2.code("dic_message", "state", "on");
        if (state != stateOn && state != Class2.code("dic_message", "state", "off")) {
            return;
        }
        boolean on = state == stateOn;
        int was = dic[id];
        dic[id] = on ? 1 : 0;
        if (on) {
            dicOnAt[id] = android.os.SystemClock.uptimeMillis();
        }
        if (on == (was == 1)) {
            return;                    // no change (messages repeat every 0.6-0.8 s while set)
        }
        Class2.Warning e = Class2.warning(id);
        int level = e != null ? e.level : Class2.NONE;
        if (level == Class2.INFO || level == Class2.WARN || level == Class2.ALERT) {
            ch.indicators = true;
        }
        if (!on) {
            // Only traction coming back on is news (banner_off). A clear seen first (was -1) is just the
            // key-on announcement, so it stays quiet.
            if (e != null && e.bannerOff != null && was == 1) {
                ch.banner = new AlertOverlay.Msg(e.bannerOff, true);
            }
            return;
        }
        // The traction button's banners (banner_on) interrupt whatever is showing, so each press answers at once.
        if (e != null && e.bannerOn != null) {
            ch.banner = new AlertOverlay.Msg(e.bannerOn, true);
            return;
        }
        if (level == Class2.WARN || level == Class2.ALERT) {
            ch.banner = AlertOverlay.Msg.warning(e.text);         // with the chime
        } else if (level == Class2.ACTIVE) {
            ch.banner = new AlertOverlay.Msg(e.text);              // a system at work: no chime
        }
    }

    /** The standing warnings as dot colors, in the screen's order: alerts, warnings, trunk, reminders. */
    int[] dots() {
        List<Integer> out = new ArrayList<>();
        for (Class2.Warning e : Class2.warnings()) {
            if (e.level == Class2.ALERT && dic[e.id] == 1) {
                out.add(C_ALERT);
                out.add(DotGlyphs.forDic(e));
            }
        }
        for (Class2.Warning e : Class2.warnings()) {
            if (e.level == Class2.WARN && dic[e.id] == 1) {
                out.add(C_WARN);
                out.add(DotGlyphs.forDic(e));
            }
        }
        if (trunk) {
            out.add(C_ALERT);
            out.add(DotGlyphs.TRUNK);
        }
        for (Class2.Warning e : Class2.warnings()) {
            if (e.level == Class2.INFO && dic[e.id] == 1) {
                out.add(C_INFO);
                out.add(DotGlyphs.forDic(e));
            }
        }
        int[] a = new int[out.size()];
        for (int i = 0; i < a.length; i++) {
            a[i] = out.get(i);
        }
        return a;
    }

    /**
     * Fore-aft g from how fast the ECM's speed is changing (+ = speeding up), ~10 readings a second
     * while it changes.
     */
    float lonG(long now) {
        return busTrace.accelG(now);
    }

    /** The last couple of seconds of one speed source. */
    private static final class SpeedTrace {
        private final long[] t = new long[32];
        private final double[] v = new double[32];
        private int head = -1, n;

        void add(long now, double mph) {
            head = (head + 1) % t.length;
            t[head] = now;
            v[head] = mph;
            n = Math.min(n + 1, t.length);
        }

        /** The change over the last ~0.8 s, in g; 0 once nothing new has come (a steady speed). */
        float accelG(long now) {
            if (n < 2 || now - t[head] > 1200) {
                return 0f;
            }
            for (int i = 1; i < n; i++) {
                int k = (head - i + t.length) % t.length;
                long dt = t[head] - t[k];
                if (dt >= 800 || i == n - 1) {
                    if (dt < 250 || dt > 3000) {
                        return 0f;
                    }
                    return (float) ((v[head] - v[k]) * 0.44704 / (dt / 1000.0) / 9.81);
                }
            }
            return 0f;
        }
    }

    /** A warning for the Warnings page. */
    static final class Warning {
        final String key;              // stable across updates, for dismissing
        final String text;

        Warning(String key, String text) {
            this.key = key;
            this.text = text;
        }
    }

    private static final String[] DOOR_TEXT = {"DRIVER DOOR AJAR", "PASSENGER DOOR AJAR",
        "LEFT REAR DOOR AJAR", "RIGHT REAR DOOR AJAR"};

    /**
     * What is on now, most urgent first (alerts, then warnings, the trunk and doors, reminders),
     * leaving out any swiped away since the car last sent it.
     */
    List<Warning> warnings() {
        List<Warning> out = new ArrayList<>();
        for (int level : new int[] {Class2.ALERT, Class2.WARN}) {
            for (Class2.Warning e : Class2.warnings()) {
                if (e.level == level && dic[e.id] == 1) {
                    add(out, "dic" + e.id, e.text, dicOnAt[e.id]);
                }
            }
        }
        if (trunk) {
            add(out, "trunk", "TRUNK OPEN", trunkOpenAt);
        }
        for (int i = 0; i < 4; i++) {
            if (doors[i]) {
                add(out, "door" + i, DOOR_TEXT[i], doorOpenAt[i]);
            }
        }
        for (Class2.Warning e : Class2.warnings()) {
            if (e.level == Class2.INFO && dic[e.id] == 1) {
                add(out, "dic" + e.id, e.text, dicOnAt[e.id]);
            }
        }
        return out;
    }

    private void add(List<Warning> out, String key, String text, long lastOnAt) {
        Long gone = dismissed.get(key);
        if (gone == null || lastOnAt > gone) {
            out.add(new Warning(key, text));
        }
    }

    boolean anyDoorOpen() {
        for (boolean d : doors) {
            if (d) {
                return true;
            }
        }
        return false;
    }

    /**
     * The frame bytes of a sniffer line ("&lt;ms&gt;  8A EA 28 A0 9A 00 CC  ok"), or null for lines that
     * are not a clean frame (CRC or bus error, comments, keyword lines). Found by shape, not position,
     * so a logger's clock in front does no harm: the run of two-digit hex tokens just before "ok".
     */
    /**
     * The board's wideband line, "@AFR <afr x 100> <millivolts>" (firmware: serviceAfr). It isn't a Class 2
     * message, so it has no place in app/class2.json; only the millivolts are used, so the scale is the
     * app's (Settings) rather than the firmware's.
     */
    private void onAfr(String line) {
        String[] t = line.trim().split("\\s+");
        if (t.length < 3) {
            return;
        }
        int mv;
        try {
            mv = Integer.parseInt(t[2]);
        } catch (NumberFormatException e) {
            return;
        }
        if (mv < 0 || mv > 5500) {
            return;
        }
        afrMv = mv;
        afrAt = android.os.SystemClock.uptimeMillis();
        if (pedalPct < 0 || pedalPct >= AFR_PEAK_PEDAL) {      // pedal unknown: count everything
            if (afrRichMv < 0 || mv < afrRichMv) {
                afrRichMv = mv;
            }
            if (afrLeanMv < 0 || mv > afrLeanMv) {
                afrLeanMv = mv;
            }
        }
    }

    /** Clears the AFR peaks (a hold on the AFR box). */
    void resetAfrPeaks() {
        afrRichMv = -1;
        afrLeanMv = -1;
    }

    static int[] frame(String line) {
        String[] t = line.trim().split("\\s+");
        int ok = -1;
        for (int i = 0; i < t.length; i++) {
            if ("ok".equals(t[i])) {
                ok = i;
                break;
            }
        }
        if (ok < 0) {
            return null;
        }
        int first = ok;
        while (first > 0 && t[first - 1].matches("[0-9A-Fa-f]{2}")) {
            first--;
        }
        if (ok - first < 2) {
            return null;
        }
        int[] f = new int[ok - first];
        for (int i = 0; i < f.length; i++) {
            f[i] = Integer.parseInt(t[first + i], 16);
        }
        return f;
    }
}
