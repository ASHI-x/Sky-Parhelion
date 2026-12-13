package com.ashi.parhelion.daemon;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
public class Log {
    static PrintWriter w;
    static void init() {
        try {
            new File("/sdcard/parhelion2/logs").mkdirs();
            w = new PrintWriter(new FileWriter("/sdcard/parhelion2/logs/daemon.log", true), true);
        } catch (Throwable e) { }
    }
    static String ts() { return new SimpleDateFormat("MM-dd HH:mm:ss.SSS").format(new Date()); }
    public static void i(String s) { line("I " + s); }
    public static void e(String s, Throwable t) {
        line("E " + s + " : " + t);
        if (t != null) t.printStackTrace();
    }
    static void line(String s) {
        String m = ts() + " " + s;
        System.out.println(m);
        if (w != null) w.println(m);
    }
}
