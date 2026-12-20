package com.ashi.parhelion.daemon;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.LinkedHashMap;

/** 虚拟键盘按键 / 动作序列 / 乐器弹奏 */
public class Keys {

    /** 所有硬件按键序列共用同一把锁，避免多线程把按下/抬起交错在一起。 */
    static final Object HARDWARE_LOCK = new Object();

    static volatile boolean KB_ENABLED = true;

    /** 乐器键位：A1-A7 低音 / B1-B7 中音 / C1 高音 / 0 休止 */
    static final LinkedHashMap<String, String> MUSIC = new LinkedHashMap<String, String>();

    static final String DEFAULTS_FILE =
            "/sdcard/Android/data/com.ashi.sky.parhelion/files/music_defaults.txt";
    static final String KEY_TIMING_FILE =
            "/sdcard/Android/data/com.ashi.sky.parhelion/files/key_timing.txt";
    static volatile int DEFAULT_SPEED = 120;
    static volatile int DEFAULT_REST = 120;
    static volatile int KEY_HOLD_MS = 90;
    static volatile int KEY_GAP_MS = 300;

    static {
        String[] low = {"y", "u", "i", "o", "p", "h", "j"};
        String[] mid = {"k", "l", ";", "n", "m", ",", "."};
        for (int i = 0; i < 7; i++) MUSIC.put("A" + (i + 1), low[i]);
        for (int i = 0; i < 7; i++) MUSIC.put("B" + (i + 1), mid[i]);
        MUSIC.put("C1", "/");
    }

    static boolean ensureKb() {
        synchronized (HARDWARE_LOCK) {
            if (!KB_ENABLED) return false;
            if (Daemon.KB.isOpen()) return true;
            Daemon.KB.create();
            Daemon.sleep(350);
            boolean ok = Daemon.KB.isOpen();
            Log.i("kb mount -> " + ok);
            return ok;
        }
    }

    static boolean setKbEnabled(boolean enabled) {
        synchronized (HARDWARE_LOCK) {
            KB_ENABLED = enabled;
            if (!enabled) {
                Daemon.KB.destroy();
                return false;
            }
            return ensureKb();
        }
    }

    static boolean isKbEnabled() {
        return KB_ENABLED;
    }

    /** 底层单键发送统一入口；调用方若已持有 HARDWARE_LOCK，锁可重入。 */
    static boolean tapRaw(int usage, int holdMs) {
        synchronized (HARDWARE_LOCK) {
            return Daemon.KB.tap(usage, 0, holdMs);
        }
    }

    static boolean tapEnter(int holdMs) {
        return tapRaw(0x28, holdMs);
    }

    static boolean tapEscape(int holdMs) {
        return tapRaw(0x29, holdMs);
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
                playMusic(spec);
            }
        }).start();
    }

    static String[] tokens(String spec) {
        if (spec == null) return new String[0];
        String s = spec.trim();
        if (s.isEmpty()) return new String[0];
        return s.split("[,，\\s]+");
    }

    /** 只做参数校验，不碰硬件。 */
    static boolean validateKeySpec(String spec) {
        String[] toks = tokens(spec);
        if (toks.length == 0) return false;
        for (String raw : toks) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            if (t.toLowerCase().startsWith("wait")) continue;
            int star = t.indexOf('*');
            if (star > 0) t = t.substring(0, star).trim();
            if (t.isEmpty()) return false;
            String low = t.toLowerCase();
            if (UhidKeyboard.usageOf(low) <= 0 && keycodeOf(low) <= 0) return false;
        }
        return true;
    }

    /** 序列：逗号/空格分隔；up*9 连按；wait:300 等待。返回是否全部成功。 */
    static boolean runKeys(String spec) {
        return runKeys(spec, 0);
    }

    private static boolean runKeys(String spec, int depth) {
        loadDefaults();
        if (!validateKeySpec(spec)) {
            Log.i("keys invalid spec: " + spec);
            return false;
        }
        synchronized (HARDWARE_LOCK) {
            if (!ensureKb()) {
                Log.i("keys failed: keyboard not mounted or disabled");
                return false;
            }
            String[] toks = tokens(spec);
            boolean ok = true;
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
                        Log.i("key failed: " + t);
                        ok = false;
                        break;
                    }
                }
                if (!ok) break;
            }
            if (ok) Log.i("KEYS done: " + spec);
            return ok;
        }
    }

    static boolean pressOne(String token) {
        String t = token.toLowerCase().trim();
        if (t.isEmpty()) return false;
        int u = UhidKeyboard.usageOf(t);
        if (u > 0) {
            if (!ensureKb() || !Daemon.KB.tap(u, 0, KEY_HOLD_MS)) return false;
            Daemon.sleep(KEY_GAP_MS);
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

    static void loadDefaults() {
        int sp = DEFAULT_SPEED, rs = DEFAULT_REST;
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(DEFAULTS_FILE), "UTF-8"));
            String ln;
            while ((ln = br.readLine()) != null) {
                ln = ln.trim();
                int e = ln.indexOf('=');
                if (e <= 0) continue;
                String k = ln.substring(0, e).trim();
                String v = ln.substring(e + 1).trim();
                if ("speed".equals(k)) sp = Daemon.intv(v, sp);
                else if ("rest".equals(k)) rs = Daemon.intv(v, rs);
            }
            br.close();
            DEFAULT_SPEED = Math.max(30, Math.min(1500, sp));
            DEFAULT_REST = Math.max(0, Math.min(1500, rs));
        } catch (Throwable ignore) {
            // 文件不存在或尚未保存过时继续使用内置默认值
        }
        int hold = KEY_HOLD_MS, gap = KEY_GAP_MS;
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(KEY_TIMING_FILE), "UTF-8"));
            String ln;
            while ((ln = br.readLine()) != null) {
                ln = ln.trim();
                int e = ln.indexOf('=');
                if (e <= 0) continue;
                String k = ln.substring(0, e).trim();
                int v = Daemon.intv(ln.substring(e + 1), -1);
                if (v < 0) continue;
                if ("hold".equals(k)) hold = v;
                else if ("gap".equals(k)) gap = v;
            }
            br.close();
        } catch (Throwable ignore) {
        }
        KEY_HOLD_MS = Math.max(20, Math.min(1500, hold));
        KEY_GAP_MS = Math.max(0, Math.min(3000, gap));
    }

    static boolean validateMusicSpec(String spec) {
        if (spec == null) return false;
        String s = spec.trim();
        if (s.isEmpty()) return false;
        int bar = s.indexOf('|');
        String notes = bar >= 0 ? s.substring(bar + 1) : s;
        notes = notes.replaceFirst("(?i)^\\s*(key|keys)\\s*[:：]", "");
        boolean any = false;
        for (String n0 : notes.split("/")) {
            String n = n0.trim();
            if (n.isEmpty()) continue;
            int sign = -1;
            for (int i = 1; i < n.length(); i++) {
                char c = n.charAt(i);
                if (c == '+' || c == '-') {
                    sign = i;
                    break;
                }
            }
            if (sign > 0) n = n.substring(0, sign).trim();
            if (n.isEmpty()) return false;
            if (n.equals("0") || n.equals("_")) {
                any = true;
                continue;
            }
            String key = MUSIC.get(n.toUpperCase());
            if (key == null || UhidKeyboard.usageOf(key) <= 0) {
                Log.i("MUSIC unknown note: " + n);
                return false;
            }
            any = true;
        }
        return any;
    }

    static boolean playMusic(String spec) {
        if (!validateMusicSpec(spec)) {
            Log.i("MUSIC invalid spec: " + spec);
            return false;
        }
        loadDefaults();
        synchronized (HARDWARE_LOCK) {
            String s = spec.trim();
            int speed = DEFAULT_SPEED, rest = DEFAULT_REST;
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
            if (!ensureKb()) return false;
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
                if (key == null) continue;
                int u = UhidKeyboard.usageOf(key);
                if (u <= 0) continue;
                if (!Daemon.KB.tap(u, 0, hold)) return false;
                if (rest > 0) Daemon.sleep(rest);
            }
            Log.i("MUSIC done");
            return true;
        }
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
