package com.ashi.parhelion.daemon;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.LinkedHashMap;
import java.util.Map;

/** 动作库：/sdcard/parhelion/actions.txt，一行 name=keys */
public class Acts {

    static final Object LOCK = new Object();
    static final LinkedHashMap<String, String> map = new LinkedHashMap<String, String>();

    static final String[][] DEFAULT_ACTS = {
            {"hug", "shift,f,up,up,up,right,space,esc"},
            {"lead-by-hand", "shift,f,space,esc"},
            {"follow-by-hand", "shift,f,f,f,esc"},
            {"follow", "shift,f,f,esc"},
            {"high-five", "shift,f,right,space,esc"},
            {"fist-bump", "shift,f,up,right,space,esc"},
            {"bear-hug", "shift,f,up*9,space,esc"},
            {"bridal-carry", "shift,f,up*10,space,esc"},
            {"piggyback", "shift,f,up*7,right,space,esc"},
            {"head-pat", "shift,f,up*6,right,space,esc"},
            {"play-swatting", "shift,f,up*8,right,space,esc"}
    };

    static final String[][] CN_ALIAS = {
            {"拥抱", "hug"}, {"抱一下", "hug"}, {"抱", "hug"},
            {"牵手", "lead-by-hand"}, {"牵手带领", "lead-by-hand"},
            {"牵手·带领", "lead-by-hand"}, {"牵手跟随", "follow-by-hand"},
            {"牵手·跟随", "follow-by-hand"}, {"跟随", "follow"},
            {"击掌", "high-five"}, {"碰拳", "fist-bump"},
            {"熊抱", "bear-hug"}, {"公主抱", "bridal-carry"},
            {"背背", "piggyback"}, {"摸头", "head-pat"},
            {"打闹", "play-swatting"}
    };

    static void load() {
        synchronized (LOCK) {
            map.clear();
            File f = new File(Daemon.ACT_FILE);
            if (!f.exists()) {
                for (String[] r : DEFAULT_ACTS) map.put(r[0], r[1]);
                saveLocked();
                Log.i("acts: 首次生成默认 " + map.size() + " 条");
                return;
            }
            try {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String ln;
                while ((ln = br.readLine()) != null) {
                    ln = ln.trim();
                    if (ln.isEmpty() || ln.startsWith("#")) continue;
                    int e = ln.indexOf('=');
                    if (e <= 0) continue;
                    String n = ln.substring(0, e).trim();
                    String v = ln.substring(e + 1).trim();
                    if (n.isEmpty() || v.isEmpty()) continue;
                    map.put(n, v);
                }
                br.close();
            } catch (Throwable t) {
                Log.e("acts load", t);
            }
            for (String[] r : DEFAULT_ACTS) {
                if (!map.containsKey(r[0])) map.put(r[0], r[1]);
            }
            Log.i("acts loaded " + map.size());
        }
    }

    static boolean validName(String name) {
        if (name == null) return false;
        String n = name.trim();
        return !n.isEmpty() && !n.startsWith("#")
                && n.indexOf('=') < 0
                && n.indexOf('\n') < 0
                && n.indexOf('\r') < 0;
    }

    /** 写临时文件后再替换，避免并发/中断把动作库截成半个文件。 */
    static boolean saveLocked() {
        File f = new File(Daemon.ACT_FILE);
        File tmp = new File(Daemon.ACT_FILE + ".tmp");
        try {
            File d = f.getParentFile();
            if (d != null && !d.exists()) d.mkdirs();
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, String> e : map.entrySet()) {
                b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
            }
            FileOutputStream fo = new FileOutputStream(tmp);
            try {
                fo.write(b.toString().getBytes("UTF-8"));
                fo.flush();
            } finally {
                fo.close();
            }
            if (!tmp.renameTo(f)) {
                if (f.exists() && !f.delete()) {
                    Log.i("acts save: rename failed");
                    tmp.delete();
                    return false;
                }
                if (!tmp.renameTo(f)) {
                    Log.i("acts save: replace failed");
                    tmp.delete();
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            Log.e("acts save", t);
            try { tmp.delete(); } catch (Throwable ignore) { }
            return false;
        }
    }

    /** 支持中文名与英文识别名。数字快捷键由游戏侧映射，不在这里展开。 */
    static String actOf(String name) {
        if (name == null) return "";
        String n = name.trim();
        if (n.isEmpty()) return "";
        synchronized (LOCK) {
            String v = map.get(n);
            if (v != null) return v;
            for (String[] a : CN_ALIAS) {
                if (a[0].equals(n)) {
                    String x = map.get(a[1]);
                    if (x != null) return x;
                }
            }
            String low = n.toLowerCase();
            v = map.get(low);
            if (v != null) return v;
            return "";
        }
    }

    static String run(String name) {
        if (name == null || name.trim().isEmpty()) return "{\"ok\":false,\"err\":\"need name\"}";
        String keys = actOf(name);
        if (keys.isEmpty()) return "{\"ok\":false,\"err\":\"no such act\",\"name\":" + Daemon.j(name) + "}";
        if (!Keys.isKbEnabled()) return "{\"ok\":false,\"err\":\"keyboard disabled\"}";
        if (!Keys.validateKeySpec(keys)) return "{\"ok\":false,\"err\":\"invalid keys\"}";
        if (!Keys.ensureKb()) return "{\"ok\":false,\"err\":\"keyboard not mounted\"}";
        Keys.asyncKeys(keys);
        Log.i("ACT " + name + " -> " + keys);
        return "{\"ok\":true,\"name\":" + Daemon.j(name) + ",\"keys\":" + Daemon.j(keys) + "}";
    }

    static String get(String name) {
        String keys = actOf(name);
        return "{\"ok\":" + (!keys.isEmpty()) + ",\"keys\":" + Daemon.j(keys) + "}";
    }

    static String list() {
        synchronized (LOCK) {
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, String> e : map.entrySet()) {
                b.append(e.getKey()).append('=').append(e.getValue()).append('\n');
            }
            return b.toString();
        }
    }

    static String save(String name, String keys) {
        return save(name, keys, null);
    }

    static String save(String name, String keys, String oldName) {
        if (!validName(name) || keys == null || keys.trim().isEmpty())
            return "{\"ok\":false,\"err\":\"need valid name/keys\"}";
        String cleanName = name.trim();
        String cleanKeys = keys.trim().replace("，", ",").replaceAll("\\s+", "");
        if (!Keys.validateKeySpec(cleanKeys)) return "{\"ok\":false,\"err\":\"invalid keys\"}";
        synchronized (LOCK) {
            if (oldName != null && !oldName.trim().isEmpty()
                    && !oldName.trim().equals(cleanName)) {
                map.remove(oldName.trim());
            }
            map.put(cleanName, cleanKeys);
            if (!saveLocked()) {
                return "{\"ok\":false,\"err\":\"save failed\"}";
            }
            Log.i("ACT save " + cleanName + " = " + cleanKeys);
            return "{\"ok\":true,\"name\":" + Daemon.j(cleanName) + "}";
        }
    }

    static String del(String name) {
        if (name == null || name.trim().isEmpty())
            return "{\"ok\":false,\"err\":\"need name\"}";
        synchronized (LOCK) {
            String old = map.remove(name.trim());
            if (old == null) return "{\"ok\":false,\"err\":\"no such act\"}";
            if (!saveLocked()) return "{\"ok\":false,\"err\":\"save failed\"}";
            return "{\"ok\":true}";
        }
    }

    /** 恢复内置动作；不删除 music 等其他自定义动作。 */
    static String reset() {
        synchronized (LOCK) {
            for (String[] r : DEFAULT_ACTS) map.put(r[0], r[1]);
            if (!saveLocked()) return "{\"ok\":false,\"err\":\"save failed\"}";
            Log.i("ACT reset presets=" + DEFAULT_ACTS.length);
            return "{\"ok\":true,\"n\":" + DEFAULT_ACTS.length + "}";
        }
    }
}
