package com.ashi.parhelion.daemon;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 上屏 / 读字 / 发送队列。
 *
 * AI 端：开框 → 无界面输入法 commitText → 回车（失败会重开会话重试，失败就关框，不硬按两次回车）
 * 人类端：uiautomator 读输入框文字 → 回车 → 转发（不碰输入法，不会闪键盘）
 */
public class Speak {

    static final String IME_ID = "com.ashi.sky.parhelion/.PhIme";
    static final String KEEP_FILE = "/sdcard/parhelion2/ime_keep";
    static final String ORIG_FILE = "/sdcard/parhelion2/ime_orig";

    static volatile long IME_PING = 0;
    static volatile int IME_IC = 0;
    static volatile int IME_EDITOR = 0;
    static volatile String IME_CMD = null;
    static volatile long IME_CMD_AT = 0;
    static volatile Boolean IME_OK = null;
    static volatile String IME_TEXT = null;
    static volatile String IME_ORIG = null;
    static volatile String LAST_GRAB = null;
    /** AI 端常驻我们的输入法（不来回切，切换太慢会卡住队列） */
    static volatile boolean KEEP_IME = false;

    static final java.util.ArrayDeque<String[]> Q = new java.util.ArrayDeque<String[]>();
    static volatile boolean SPEAKING = false;
    static volatile String LAST_SPOKEN = "";

    static boolean imeFresh() {
        return IME_PING > 0 && Daemon.now() - IME_PING < 3000;
    }

    static int qsize() {
        synchronized (Q) {
            return Q.size();
        }
    }

    static String status() {
        return "{\"ok\":true,\"speaking\":" + SPEAKING + ",\"q\":" + qsize()
                + ",\"last\":" + Daemon.j(LAST_SPOKEN)
                + ",\"ime\":" + imeFresh() + ",\"ic\":" + IME_IC + ",\"editor\":" + IME_EDITOR
                + ",\"keep\":" + KEEP_IME
                + ",\"grab\":" + Daemon.j(LAST_GRAB == null ? "" : LAST_GRAB) + "}";
    }

    // ================= 输入法 =================
    static String currentIme() {
        String s = Keys.shell("/system/bin/settings get secure default_input_method");
        return s == null ? "" : s.trim();
    }

    static boolean isOurs(String id) {
        return id != null && id.contains("parhelion");
    }

    static final String ROLE_FILE = "/sdcard/Android/data/com.ashi.sky.parhelion/files/role.txt";

    /** 每次发之前按 role.txt 同步：ai 端常驻我们的输入法，human 端不碰 */
    static void syncRole() {
        try {
            String r = readFile(ROLE_FILE).trim();
            boolean ai = r.startsWith("ai");
            boolean forcedOff = "0".equals(readFile(KEEP_FILE).trim());
            boolean want = ai && !forcedOff;
            if (want != KEEP_IME) {
                KEEP_IME = want;
                Log.i("roleKEEP " + want + " (role=" + r + " forcedOff=" + forcedOff + ")");
            }
        } catch (Throwable ignore) {
        }
    }

    static void loadKeep() {
        try {
            File f = new File(KEEP_FILE);
            if (!f.exists()) return;
            String s = readFile(KEEP_FILE).trim();
            KEEP_IME = "1".equals(s);
            Log.i("keepIme=" + KEEP_IME);
        } catch (Throwable ignore) {
        }
    }

    static void setKeep(boolean on) {
        KEEP_IME = on;
        try {
            new File("/sdcard/parhelion2").mkdirs();
            FileOutputStream fo = new FileOutputStream(KEEP_FILE);
            fo.write((on ? "1" : "0").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
        Log.i("setKeep " + on);
        if (on) {
            ensureOurs();
        } else if (isOurs(currentIme())) {
            String o = readFile(ORIG_FILE).trim();
            if (!o.isEmpty() && !isOurs(o)) {
                Keys.shell("/system/bin/ime set " + o);
                Log.i("keep off -> back to " + o);
            }
        }
    }

    static void writeOrig(String id) {
        try {
            new File("/sdcard/parhelion2").mkdirs();
            FileOutputStream fo = new FileOutputStream(ORIG_FILE);
            fo.write(id.getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    /** 切到我们自己的无界面输入法；返回 true 表示这次真的切了 */
    static boolean ensureOurs() {
        syncRole();
        if (isOurs(currentIme())) return false;
        String cur = currentIme();
        if (!isOurs(cur)) {
            IME_ORIG = cur;
            writeOrig(cur);
        }
        Keys.shell("/system/bin/ime enable " + IME_ID);
        Keys.shell("/system/bin/ime set " + IME_ID);
        Log.i("ime -> ours (was " + cur + ")");
        waitEditor(6000);
        Log.i("ime ours ready editor=" + IME_EDITOR + " ic=" + IME_IC);
        return true;
    }

    /** 还原成原来的输入法：后台做，绝不阻塞发送队列 */
    static void restoreIme() {
        if (KEEP_IME) return;
        forceRestore();
    }

    /** 无视 keep，强制切回原输入法 */
    static void forceRestore() {
        String o = IME_ORIG;
        IME_ORIG = null;
        if (o == null || o.isEmpty()) o = readFile(ORIG_FILE).trim();
        if (o == null || o.isEmpty() || isOurs(o)) return;
        final String target = o;
        Thread t = new Thread(new Runnable() {
            public void run() {
                Keys.shell("/system/bin/ime set " + target);
                Log.i("ime -> " + target);
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static void waitEditor(int ms) {
        int w = 0;
        while (IME_IC == 0 && w < ms) {
            Daemon.sleep(100);
            w += 100;
        }
    }

    /** 输入法来取指令：commit / grab / nop */
    static String poll() {
        String c = IME_CMD;
        if (c == null) return "nop";
        if (Daemon.now() - IME_CMD_AT > 8000) {
            IME_CMD = null;
            return "nop";
        }
        IME_CMD = null;
        return c;
    }

    static boolean commit(String text) {
        for (int att = 0; att < 3; att++) {
            IME_OK = null;
            IME_TEXT = null;
            IME_CMD = "commit\n" + text;
            IME_CMD_AT = Daemon.now();
            int w = 0;
            int budget = Math.min(20000, 3000 + text.length() * 180);   // 逐字上屏，按字数放宽
            while (IME_OK == null && w < budget) {
                Daemon.sleep(100);
                w += 100;
            }
            boolean ok = Boolean.TRUE.equals(IME_OK);
            if (IME_CMD != null) IME_CMD = null;
            if (ok) {
                Log.i("COMMIT ok len=" + text.length() + " att=" + att);
                return true;
            }
            Log.i("COMMIT fail att=" + att + " ic=" + IME_IC + " editor=" + IME_EDITOR);
            if (att >= 2) break;
            Keys.shell("/system/bin/ime set " + IME_ID);
            waitEditor(2500);
        }
        return false;
    }








    static String readFile(String p) {
        try {
            File f = new File(p);
            if (!f.exists()) return "";
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new FileInputStream(f), "UTF-8"));
            StringBuilder b = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) b.append(l).append('\n');
            br.close();
            return b.toString();
        } catch (Throwable t) {
            return "";
        }
    }


    static String readIme() {
        waitEditor(2500);
        String last = null;
        for (int round = 0; round < 2; round++) {
            IME_OK = null;
            IME_TEXT = null;
            IME_CMD = "grab";
            IME_CMD_AT = Daemon.now();
            int w = 0;
            while (IME_TEXT == null && w < 1500) {
                Daemon.sleep(100);
                w += 100;
            }
            String t = IME_TEXT;
            if (IME_CMD != null) IME_CMD = null;
            Log.i("IME GRAB round=" + round + " ic=" + IME_IC + " len=" + (t == null ? -1 : t.length()));
            if (t != null && !t.isEmpty()) return t;
            last = t;
            Daemon.sleep(250);
        }
        return last;
    }

    static String grab() {
        Keys.ensureKb();
        boolean switched = ensureOurs();
        waitEditor(2500);
        String t = readIme();
        if (switched) restoreImeBlocking();
        if (t == null) t = "";
        LAST_GRAB = t;
        return t;
    }

    /** 还原成原来的输入法（阻塞版：人类端任务结束必须切回） */
    static void restoreImeBlocking() {
        String o = IME_ORIG;
        IME_ORIG = null;
        if (o == null || o.isEmpty()) o = readFile(ORIG_FILE).trim();
        if (o == null || o.isEmpty() || isOurs(o)) return;
        Keys.shell("/system/bin/ime set " + o);
        Log.i("ime restore(block) -> " + o);
        Daemon.sleep(200);
    }

    /** 人类端：切输入法 → 读框 → 发送 → 一定切回原输入法 */
    static String sendHuman() {
        Keys.ensureKb();
        boolean switched = ensureOurs();
        waitEditor(2500);
        String t = readIme();
        if (t == null) t = "";
        LAST_GRAB = t;
        if (t.isEmpty()) {
            if (switched) restoreImeBlocking();
            Log.i("HUMAN send empty");
            return "{\"ok\":false,\"t\":\"\",\"why\":\"empty\"}";
        }
        // 发送：优先输入法 action（不会插字符），失败才用硬件回车
        boolean sentByIme = sendViaIme();
        if (!sentByIme) {
            Daemon.KB.tap(0x28, 0, 60);
            Daemon.sleep(150);
        }
        // 让它先真的发出去，再切回原来的输入法
        Daemon.sleep(400);
        if (switched) restoreImeBlocking();
        Log.i("HUMAN sent len=" + t.length() + " by=" + (sentByIme ? "ime" : "enter"));
        return "{\"ok\":true,\"t\":" + Daemon.j(t) + "}";
    }

    // ================= 发送队列 =================
static void enqueue(String text, int base, int gap, boolean strip, boolean keepQ, int pcMs) {
        if (text == null || text.trim().isEmpty()) return;
        synchronized (Q) {
            Q.addLast(new String[]{text, String.valueOf(pcMs), strip ? "1" : "0", keepQ ? "1" : "0"});
        }
        Log.i("SPEAK enqueue len=" + text.length() + " q=" + qsize()
                + " strip=" + strip + " keepQ=" + keepQ + " pc=" + pcMs);
        if (!SPEAKING) {
            SPEAKING = true;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    speakLoop();
                }
            });
            t.setDaemon(true);
            t.start();
        }
    }

    static void speakLoop() {
        try {
            while (true) {
                String[] it;
                synchronized (Q) {
                    it = Q.pollFirst();
                    if (it == null) break;
                }
                LAST_SPOKEN = it[0];
                runScript(it[0], "1".equals(it[2]), "1".equals(it[3]), Daemon.intv(it[1], 250));
            }
        } catch (Throwable t) {
            Log.e("speakLoop", t);
        } finally {
            SPEAKING = false;
            LAST_SPOKEN = "";
        }
    }


    static final Pattern TAG = Pattern.compile("\\[\\s*(?i)(key|music)\\s*[:：]\\s*([^\\]]*)\\]");

    /** 按原文顺序执行：文字块 / [key:..] / [music:..] 谁在前谁先 */
    static void runScript(String text, boolean strip, boolean keepQ, int pcMs) {
        if (text == null) return;
        syncRole();
        Log.i("SCRIPT len=" + text.length() + " keep=" + KEEP_IME + " pc=" + pcMs);
        Matcher m = TAG.matcher(text);
        int last = 0;
        boolean switched = false;
        try {
            while (m.find()) {
                String seg = text.substring(last, m.start());
                if (!seg.trim().isEmpty()) {
                    if (!switched) switched = ensureOurs();
                    speakBlock(seg, strip, keepQ, pcMs);
                }
                String kind = m.group(1).toLowerCase();
                String val = m.group(2);
                if ("key".equals(kind)) {
                    Log.i("STEP key " + val);
                    Keys.runKeys(val);
                } else {
                    Log.i("STEP music " + val);
                    Keys.ensureKb();
                    Keys.playMusic(val);
                }
                last = m.end();
            }
            String seg = text.substring(last);
            if (!seg.trim().isEmpty()) {
                if (!switched) switched = ensureOurs();
                speakBlock(seg, strip, keepQ, pcMs);
            }
        } catch (Throwable t) {
            Log.e("runScript", t);
        } finally {
            if (switched) restoreIme();
        }
    }


    /** 只按 。！？!? 和换行分句；[] 标签内部与 () 内的标点不切 */
    static java.util.List<String> splitSentences(String t) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        int paren = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '[') depth++;
            if (c == ']' && depth > 0) depth--;
            if (c == '(' || c == '（') paren++;
            if (c == ')' || c == '）') {
                if (paren > 0) paren--;
            }
            if (c == '\n' && depth == 0) {
                out.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
            if (depth > 0 || paren > 0) continue;
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?') {
                out.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
    /** AI 端：整段文字 → 开框一次 → 逐句「等一会 → 上屏 → 回车发送」→ 最后回车关框 */
    static void speakBlock(String text, boolean strip, boolean keepQ, int pcMs) {
        java.util.List<String> lines = new java.util.ArrayList<String>();
        for (String raw : splitSentences(text)) {
            String s = raw.trim();
            if (s.isEmpty()) continue;
            s = finish(s, strip, keepQ);
            if (s.isEmpty()) continue;
            if (s.length() > 60) s = s.substring(0, 60);
            lines.add(s);
        }
        if (lines.isEmpty()) return;
        if (!ensureImeOurs()) {
            Log.i("BLOCK skip: ime not ours");
            return;
        }
        Keys.ensureKb();
        Daemon.KB.tap(0x28, 0, 60);          // 开框
        Daemon.sleep(750);
        Log.i("BLOCK open lines=" + lines.size() + " pc=" + pcMs);
        for (int i = 0; i < lines.size(); i++) {
            String s = lines.get(i);
            int wait = pacing(s.length(), pcMs);
            Daemon.sleep(wait);              // 拟人间隔
            commit(s);                       // 放入文本（逐字上屏）
            Daemon.sleep(140);
            // 光遇的"发送"是输入法 action；硬件回车它只当普通输入（会变空白）
            boolean sentByIme = sendViaIme();
            if (!sentByIme) Daemon.KB.tap(0x28, 0, 60);
            Daemon.sleep(140);
            Log.i("LINE " + (i + 1) + "/" + lines.size() + " wait=" + wait
                    + " send=" + (sentByIme ? "ime" : "enter") + " : " + s);
        }
        Daemon.sleep(200);
        Daemon.KB.tap(0x28, 0, 60);          // 关框
        Log.i("BLOCK close");
    }

    /** 拟人间隔 = 字数 × 每字毫秒，夹在 200ms ~ 8s */
    static int pacing(int chars, int pcMs) {
        int p = pcMs <= 0 ? 250 : pcMs;
        int w = chars * p;
        return Math.max(200, Math.min(8000, w));
    }

    /** 句末处理：可选去标点；去标点时可选保留问号 */
    static String finish(String s, boolean strip, boolean keepQ) {
        if (!strip) return s;
        boolean q = s.endsWith("？") || s.endsWith("?");
        String t = s.replaceAll("[。，,.！!？?；;：:~～\\s]+$", "");
        if (t.isEmpty()) t = s;
        if (q && keepQ) t = t + "？";
        return t;
    }



    /** 让输入法自己触发「发送」（performEditorAction），比硬件回车可靠 */
    static boolean sendViaIme() {
        IME_OK = null;
        IME_CMD = "send";
        IME_CMD_AT = Daemon.now();
        int w = 0;
        while (IME_OK == null && w < 2500) {
            Daemon.sleep(100);
            w += 100;
        }
        boolean ok = Boolean.TRUE.equals(IME_OK);
        if (IME_CMD != null) IME_CMD = null;
        Log.i("IMESEND ok=" + ok);
        return ok;
    }



    static boolean ensureImeOurs() {
        if (isOurs(currentIme())) return true;
        ensureOurs();
        return isOurs(currentIme());
    }

}