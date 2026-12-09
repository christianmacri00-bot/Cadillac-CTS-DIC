package io.github.banks4004.ctsdic;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Keeps the last crash: an uncaught exception's stack trace goes to files/crash.txt before the app
 * dies, and the next launch shows it (MainActivity) instead of starting, with a button to clear it.
 */
final class CrashReport {

    private static boolean installed;

    private CrashReport() {
    }

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "crash.txt");
    }

    static synchronized void install(Context c) {
        if (installed) {
            return;
        }
        installed = true;
        final File f = file(c);
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter sw = new StringWriter();
                    PrintWriter pw = new PrintWriter(sw);
                    pw.println("Thread: " + t.getName());
                    e.printStackTrace(pw);
                    pw.flush();
                    FileOutputStream out = new FileOutputStream(f);
                    out.write(sw.toString().getBytes("UTF-8"));
                    out.close();
                } catch (Throwable ignored) {
                    // nothing more to do: still let the app die as it would have
                }
                if (prev != null) {
                    prev.uncaughtException(t, e);
                }
            }
        });
    }

    /** If the last run crashed, shows its stack trace on a plain page and returns true. */
    static boolean showIfAny(final Activity a) {
        final File f = file(a);
        if (!f.exists()) {
            return false;
        }
        String text;
        try {
            byte[] buf = new byte[(int) Math.min(f.length(), 200000)];
            FileInputStream in = new FileInputStream(f);
            int n = 0, r;
            while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) {
                n += r;
            }
            in.close();
            text = new String(buf, 0, n, "UTF-8");
        } catch (Throwable e) {
            text = "Couldn't read the crash report: " + e;
        }
        float d = a.getResources().getDisplayMetrics().density;
        int pad = (int) (16 * d);
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(pad, pad, pad, pad);
        col.setBackgroundColor(0xFF000000);
        TextView title = new TextView(a);
        title.setText("The app crashed last time. Send a photo of this to fix it:");
        title.setTextColor(0xFFFFB020);
        title.setTextSize(18);
        col.addView(title);
        Button clear = new Button(a);
        clear.setText("Clear and start the app");
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                f.delete();
                a.recreate();
            }
        });
        col.addView(clear);
        TextView trace = new TextView(a);
        trace.setText(text);
        trace.setTextColor(0xFFF2F2F2);
        trace.setTextSize(12);
        trace.setTypeface(Typeface.MONOSPACE);
        trace.setTextIsSelectable(true);
        col.addView(trace);
        ScrollView sv = new ScrollView(a);
        sv.addView(col);
        a.setContentView(sv);
        return true;
    }
}
