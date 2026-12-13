package com.ashi.parhelion.daemon;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.LinkedHashMap;

/** 虚拟键盘按键 / 动作序列 / 乐器弹奏 */
public class Keys {

    /** 乐器键位：A1-A7 低音 / B1-B7 中音 / C1 高音 / 0 休止 */
    static final LinkedHashMap<String, String> MUSIC = new LinkedHashMap<String, String>();

    static {
        String[] low = {"y", "u", "i", "o", "p", "h", "j"};
        String[] mid = {"k", "l", ";", "n", "m", ",", "."};
        for (int i = 0; i < 7; i++) MUSIC.put("A" + (i + 1), low[i]);
        for (int i = 0; i < 7; i++) MUSIC.put("B" + (i + 1), mid[i]);
        MUSIC.put("C1", "/");
    }

    static void ensureKb() {
        if (Daemon.KB.isOpen()) return;
        Daemon.KB.create();
        Daemon.sleep(350);
        Log.i("kb mount -> " + Daemon.KB.isOpen());
    }

    static void tapKey(int usage) {
        ensureKb();
        Daemon.KB.tap(usage, 0, 55);
    }

    static void asyncKeys(final String spec) {
        new Thread(new Runnable() {
            public void run() {
                runKeys(spec);
            }
        }).start();
    }

    static void asyncMusic(final String spec) {
        new Thread(new Runnable() {
            public void run() {
                ensureKb();
                playMusic(spec);
            }
        }).start();
    }

    /** 序列：逗号/空格分隔；up*9 连按；wait:300 等待 */
    static void runKeys(String spec) {
        if (spec == null) return;
        String s = spec.trim();
        if (s.isEmpty()) return;
        ensureKb();
        String[] toks = s.split("[,，\\s]+");
        for (String raw : toks) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            if (t.toLowerCase().startsWith("wait")) {
                String v = t.substring(4);
                if (v.startsWith(":") || v.startsWith("=")) v = v.substring(1);
                Daemon.sleep(Daemon.intv(v, 200));
                continue;
            }
            int rep = 1;
            int star = t.indexOf('*');
            if (star > 0) {
                rep = Daemon.intv(t.substring(star + 1), 1);
                t = t.substring(0, star).trim();
                if (rep < 1) rep = 1;
                if (rep > 60) rep = 60;
            }
            for (int i = 0; i < rep; i++) {
                if (!pressOne(t)) {
                    Log.i("key unknown: " + t);
                    break;
                }
            }
        }
        Log.i("KEYS done: " + spec);
    }

    static boolean pressOne(String token) {
        String t = token.toLowerCase().trim();
        if (t.isEmpty()) return false;
        int u = UhidKeyboard.usageOf(t);
        if (u > 0) {
            ensureKb();
            Daemon.KB.tap(u, 0, 55);
            Daemon.sleep(70);
            return true;
        }
        int kc = keycodeOf(t);
        if (kc > 0) {
            shell("/system/bin/input keyevent " + kc);
            Daemon.sleep(80);
            return true;
        }
        return false;
    }

    static int keycodeOf(String k) {
        if (k == null) return -1;
        String s = k.toLowerCase();
        if (s.equals("home")) return 3;
        if (s.equals("back")) return 4;
        if (s.equals("recent") || s.equals("appswitch")) return 187;
        if (s.equals("power")) return 26;
        if (s.equals("volup")) return 24;
        if (s.equals("voldown")) return 25;
        return -1;
    }

    // ================= 乐器 =================
    static void playMusic(String spec) {
        if (spec == null) return;
        String s = spec.trim();
        if (s.isEmpty()) return;
        int speed = 120, rest = 120;
        String head = "", notes = s;
        int bar = s.indexOf('|');
        if (bar >= 0) {
            head = s.substring(0, bar);
            notes = s.substring(bar + 1);
        }
        for (String kv : head.split("[,;\\s]+")) {
            String x = kv.trim().toLowerCase();
            if (x.isEmpty()) continue;
            int e = x.indexOf('=');
            if (e <= 0) continue;
            String k = x.substring(0, e).trim();
            int v = Daemon.intv(x.substring(e + 1), -1);
            if (v < 0) continue;
            if (k.startsWith("spee") || k.equals("s")) speed = v;
            else if (k.startsWith("rest") || k.equals("r")) rest = v;
        }
        speed = Math.max(30, Math.min(1500, speed));
        rest = Math.max(0, Math.min(1500, rest));
        notes = notes.replaceFirst("(?i)^\\s*(key|keys)\\s*[:：]", "");
        String[] ns = notes.split("/");
        Log.i("MUSIC speed=" + speed + " rest=" + rest + " n=" + ns.length);
        ensureKb();
        for (String n0 : ns) {
            String n = n0.trim();
            if (n.isEmpty()) continue;
            int delta = 0;
            int sign = -1;
            for (int i = 1; i < n.length(); i++) {
                char c = n.charAt(i);
                if (c == '+' || c == '-') {
                    sign = i;
                    break;
                }
            }
            if (sign > 0) {
                delta = Daemon.intv(n.substring(sign), 0);
                n = n.substring(0, sign).trim();
            }
            int hold = Math.max(30, Math.min(2000, speed + delta));
            if (n.equals("0") || n.equals("_")) {
                Daemon.sleep(hold);
                continue;
            }
            String key = MUSIC.get(n.toUpperCase());
            if (key == null) {
                Log.i("MUSIC unknown note: " + n);
                continue;
            }
            int u = UhidKeyboard.usageOf(key);
            if (u <= 0) continue;
            Daemon.KB.tap(u, 0, hold);
            if (rest > 0) Daemon.sleep(rest);
        }
        Log.i("MUSIC done");
    }

    // ================= shell =================
    static String shell(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder b = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) b.append(l).append('\n');
            br.close();
            p.waitFor();
            return b.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}