package com.ashi.parhelion.daemon;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;

public class Log {
    static final long MAX_BYTES = 1024 * 1024;
    static PrintWriter w;
    static long bytes = 0;

    static synchronized void init() {
        try {
            File d = new File(Daemon.LOG_DIR);
            d.mkdirs();
            File f = new File(d, "daemon.log");
            if (f.length() > MAX_BYTES) {
                File old = new File(d, "daemon.log.1");
                try { old.delete(); } catch (Throwable ignore) { }
                f.renameTo(old);
            }
            reopen(f);
        } catch (Throwable ignore) { }
    }

    static void reopen(File f) throws Exception {
        if (w != null) {
            try { w.close(); } catch (Throwable ignore) { }
        }
        w = new PrintWriter(new FileWriter(f, true), true);
        bytes = f.length();
    }

    static synchronized String ts() {
        return new SimpleDateFormat("MM-dd HH:mm:ss.SSS").format(new Date());
    }

    public static void i(String s) { line("I " + s); }

    public static void e(String s, Throwable t) {
        line("E " + s + " : " + t);
        if (t != null) t.printStackTrace();
    }

    static synchronized void line(String s) {
        String m = ts() + " " + s;
        System.out.println(m);
        if (w != null) {
            w.println(m);
            bytes += m.getBytes().length + 2L;
            if (bytes > MAX_BYTES) {
                try {
                    File f = new File(Daemon.LOG_DIR, "daemon.log");
                    File old = new File(Daemon.LOG_DIR, "daemon.log.1");
                    try { old.delete(); } catch (Throwable ignore) { }
                    w.close();
                    w = null;
                    f.renameTo(old);
                    reopen(f);
                } catch (Throwable ignore) {
                }
            }
        }
    }
}
