package io.github.banks4004.ctsdic;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Reads lines off a {@link UsbSerial} on its own thread. Bulk reads block, so this must never run
 * on the main thread.
 *
 * The lines are kept in a small ring buffer that the UI reads directly: single process, and the
 * buffer is the only shared state, so one lock around it is enough.
 */
public class SerialReader implements Runnable {

    public interface Listener {
        void onLine(String line);
    }

    private static final int KEEP_LINES = 14;
    private static final Deque<String> recent = new ArrayDeque<>();
    private static volatile int total = 0;

    private final UsbSerial port;
    private final Listener listener;
    private volatile boolean stopping = false;
    private Thread thread;

    public SerialReader(UsbSerial port, Listener listener) {
        this.port = port;
        this.listener = listener;
    }

    /** Writes a line to the board (its TX commands). */
    public boolean send(String line) {
        try {
            return port.write(line);
        } catch (RuntimeException e) {
            return false;
        }
    }

    public void start() {
        thread = new Thread(this, "serial-reader");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        stopping = true;
        if (thread != null) {
            thread.interrupt();
        }
        port.close();
    }

    @Override
    public void run() {
        StringBuilder pending = new StringBuilder();
        String lastLine = null;
        long lastAt = 0;
        while (!stopping) {
            String chunk;
            try {
                chunk = port.read();
            } catch (RuntimeException e) {
                add("[read failed: " + e + "]");
                return;
            }
            if (chunk.isEmpty()) {
                continue;         // the read already waited out its timeout
            }
            pending.append(chunk);
            int nl;
            while ((nl = pending.indexOf("\n")) >= 0) {
                String line = pending.substring(0, nl).replace("\r", "").trim();
                pending.delete(0, nl + 1);
                if (line.isEmpty()) {
                    continue;
                }
                // Every genuine line is unique: the firmware puts its millisecond count before every
                // frame, so even a frame the car repeats arrives as a new line. An exact repeat close behind can only be a
                // replay, so it is dropped.
                long now = android.os.SystemClock.uptimeMillis();
                if (line.startsWith("@")) {
                    // The board's own readings (the wideband AFR, ten a second): a steady reading repeats
                    // exactly, so no replay check, and kept out of the recent lines so frames stay visible.
                    listener.onLine(line);
                    continue;
                }
                if (line.equals(lastLine) && now - lastAt < 1000) {
                    lastAt = now;          // a continuous replay stays suppressed throughout
                    continue;
                }
                lastLine = line;
                lastAt = now;
                add(line);
                listener.onLine(line);
            }
            // A sender that never sends a newline would grow this forever.
            if (pending.length() > 4096) {
                pending.setLength(0);
            }
        }
    }

    static void add(String line) {
        synchronized (recent) {
            total++;
            if (Class2.isPrivate(line)) {
                return;           // GPS position and VIN: counted, never shown
            }
            recent.addLast(line);
            while (recent.size() > KEEP_LINES) {
                recent.removeFirst();
            }
        }
    }

    /** The recent lines, newest last, for the UI. */
    public static String recentText() {
        synchronized (recent) {
            if (recent.isEmpty()) {
                return "(nothing received yet)";
            }
            StringBuilder s = new StringBuilder();
            for (String line : recent) {
                if (s.length() > 0) {
                    s.append('\n');
                }
                s.append(line);
            }
            return s.toString();
        }
    }

    public static int totalLines() {
        return total;
    }
}
