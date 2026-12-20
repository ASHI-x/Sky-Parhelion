package com.ashi.parhelion.daemon;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 上屏 / 读字 / 发送队列。
 *
 * AI 端：全部操作走硬件键盘。硬件 Enter 开框，逐字 commitText，再硬件 Enter 发送。
 * 人类端：切到无界面输入法读输入框文字，再发送并转发。
 */
public class Speak {

    static final String IME_ID = "com.ashi.sky.parhelion/.PhIme";
    static final String KEEP_FILE = "/sdcard/parhelion2/ime_keep";
    static final String ORIG_FILE = "/sdcard/parhelion2/ime_orig";
    static final String ROLE_FILE = "/sdcard/Android/data/com.ashi.sky.parhelion/files/role.txt";

    static volatile long IME_PING = 0;
    static volatile int IME_IC = 0;
    static volatile int IME_EDITOR = 0;
    static volatile String IME_ORIG = null;
    static volatile String LAST_GRAB = null;
    static volatile boolean KEEP_IME = false;

    static final Object IME_LOCK = new Object();
    static final Object IME_OP_LOCK = new Object();
    static long IME_NEXT_ID = 0;
    static long IME_ACTIVE_ID = 0;
    static String IME_CMD = null;
    static long IME_CMD_AT = 0;
    static boolean IME_DONE = false;
    static boolean IME_RESP_OK = false;
    static String IME_RESP_TEXT = null;

    static final java.util.ArrayDeque<String[]> Q = new java.util.ArrayDeque<String[]>();
    static volatile boolean SPEAKING = false;
    static volatile String LAST_SPOKEN = "";

    static class ImeResult {
        final boolean ok;
        final String text;

        ImeResult(boolean ok, String text) {
            this.ok = ok;
            this.text = text;
        }
    }

    static boolean imeFresh() {
        return IME_PING > 0 && Daemon.now() - IME_PING < 3000;
    }

    static void invalidateImeState() {
        IME_PING = 0;
        IME_IC = 0;
        IME_EDITOR = 0;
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
        synchronized (IME_OP_LOCK) {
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
                forceRestore();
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

    /** 切到我们自己的无界面输入法；返回 true 表示这次真的切了。调用方持有 IME_OP_LOCK 时可重入。 */
    static boolean ensureOurs() {
        synchronized (IME_OP_LOCK) {
            syncRole();
            if (isOurs(currentIme())) return false;
            String cur = currentIme();
            if (!isOurs(cur)) {
                IME_ORIG = cur;
                writeOrig(cur);
            }
            invalidateImeState();
            Keys.shell("/system/bin/ime enable " + IME_ID);
            Keys.shell("/system/bin/ime set " + IME_ID);
            Log.i("ime -> ours (was " + cur + ")");
            waitImeOnline(6000);
            Log.i("ime ours ready editor=" + IME_EDITOR + " ic=" + IME_IC);
            return true;
        }
    }

    static void restoreIme() {
        if (KEEP_IME) return;
        forceRestore();
    }

    /** 无视 keep，强制切回原输入法。若用户已经手动切到别家，则不再改动。 */
    static void forceRestore() {
        synchronized (IME_OP_LOCK) {
            if (!isOurs(currentIme())) return;
            String o = IME_ORIG;
            IME_ORIG = null;
            if (o == null || o.isEmpty()) o = readFile(ORIG_FILE).trim();
            String target = o == null ? "" : o.trim();
            if (target.isEmpty() || isOurs(target)) return;
            Keys.shell("/system/bin/ime set " + target);
            invalidateImeState();
            Log.i("ime -> " + target);
            Daemon.sleep(200);
        }
    }

    static boolean waitEditor(int ms) {
        int w = 0;
        while (w < ms) {
            if (imeFresh() && IME_IC != 0 && IME_EDITOR != 0) return true;
            Daemon.sleep(100);
            w += 100;
        }
        return imeFresh() && IME_IC != 0 && IME_EDITOR != 0;
    }

    /** IME 进程在线即可；是否有输入框由开框后的 waitEditor 判断。 */
    static boolean waitImeOnline(int ms) {
        int w = 0;
        while (w < ms) {
            if (imeFresh()) return true;
            Daemon.sleep(100);
            w += 100;
        }
        return imeFresh();
    }

    /** 输入法来取指令。返回 "<id>\n<cmd>"；无指令为 "0\nnop"。 */
    static String poll() {
        synchronized (IME_LOCK) {
            if (IME_CMD == null || IME_ACTIVE_ID == 0) return "0\nnop";
            if (Daemon.now() - IME_CMD_AT > 5000) {
                IME_CMD = null;
                return "0\nnop";
            }
            String c = IME_CMD;
            long id = IME_ACTIVE_ID;
            IME_CMD = null;
            return id + "\n" + c;
        }
    }

    /** 只接受当前活动请求的结果，迟到/重复的结果直接丢弃。 */
    static boolean handleImeResult(long id, boolean ok, String text) {
        synchronized (IME_LOCK) {
            if (id == 0 || id != IME_ACTIVE_ID || IME_DONE) return false;
            IME_RESP_OK = ok;
            IME_RESP_TEXT = text;
            IME_DONE = true;
            IME_LOCK.notifyAll();
            return true;
        }
    }

    static ImeResult imeCall(String cmd, long timeoutMs) {
        synchronized (IME_LOCK) {
            long id = ++IME_NEXT_ID;
            IME_ACTIVE_ID = id;
            IME_DONE = false;
            IME_RESP_OK = false;
            IME_RESP_TEXT = null;
            IME_CMD = cmd;
            IME_CMD_AT = Daemon.now();
            long deadline = Daemon.now() + Math.max(1, timeoutMs);
            while (!IME_DONE) {
                long remain = deadline - Daemon.now();
                if (remain <= 0) break;
                try {
                    IME_LOCK.wait(remain);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            boolean ok = IME_DONE && IME_RESP_OK;
            String text = IME_RESP_TEXT;
            IME_ACTIVE_ID = 0;
            IME_CMD = null;
            IME_DONE = true;
            return new ImeResult(ok, text);
        }
    }

    static boolean commit(String text) {
        for (int att = 0; att < 3; att++) {
            int cps = text.codePointCount(0, text.length());
            long budget = Math.min(25000L, 5000L + (long) cps * 250L);
            ImeResult r = imeCall("commit\n" + text, budget);
            if (r.ok) {
                Log.i("COMMIT ok len=" + text.length() + " att=" + att);
                return true;
            }
            Log.i("COMMIT fail att=" + att + " ic=" + IME_IC + " editor=" + IME_EDITOR);
            if ("partial".equals(r.text)) {
                Log.i("COMMIT partial left, skip whole-text retry");
                return false;
            }
            if (att >= 2) break;
            invalidateImeState();
            Keys.shell("/system/bin/ime set " + IME_ID);
            waitEditor(2500);
        }
        return false;
    }

    static String readFile(String p) {
        try {
            File f = new File(p);
            if (!f.exists()) return "";
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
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
        long start = Daemon.now();
        long deadline = start + 8000;
        String last = null;
        int round = 0;
        while (Daemon.now() < deadline) {
            if (imeFresh() && IME_IC != 0 && IME_EDITOR != 0) {
                ImeResult r = imeCall("grab", 2500);
                String t = r.text;
                Log.i("IME GRAB round=" + round + " ic=" + IME_IC
                        + " len=" + (t == null ? -1 : t.length())
                        + " waited=" + (Daemon.now() - start));
                if (t != null && !t.isEmpty()) return t;
                last = t;
            } else if (round == 0 || round % 4 == 0) {
                Log.i("IME GRAB wait round=" + round + " ic=" + IME_IC
                        + " editor=" + IME_EDITOR + " waited=" + (Daemon.now() - start));
            }
            round++;
            Daemon.sleep(250);
        }
        return last;
    }

    static String grab() {
        synchronized (IME_OP_LOCK) {
            ensureOurs();
            waitEditor(2500);
            String t = readIme();
            if (!KEEP_IME) restoreImeBlocking();
            if (t == null) t = "";
            LAST_GRAB = t;
            return t;
        }
    }

    /**
     * 人类端：切到 PhIme → 等游戏把输入框交过来 → 持续读框最多 8 秒 → 硬件回车发送 → 恢复原输入法。
     * 切输入法后 startInput/InputConnection 会经历短暂的 refresh，不能只读两次就放弃并恢复；
     * 手动切到 PhIme 后成功的日志里，第一次拿到文字是在切换后约 4 秒。
     */
    static String sendHuman() {
        synchronized (IME_OP_LOCK) {
            ensureOurs();
            waitEditor(2500);
            String t = readIme();
            if (t == null) t = "";
            LAST_GRAB = t;
            if (t.trim().isEmpty()) {
                if (!KEEP_IME) restoreImeBlocking();
                Log.i("HUMAN send empty");
                return "{\"ok\":false,\"t\":\"\",\"why\":\"empty\"}";
            }
            // 发送只走硬件回车；无界面输入法不再触发 performEditorAction。
            boolean sent = false;
            synchronized (Keys.HARDWARE_LOCK) {
                if (Keys.ensureKb()) sent = Keys.tapEnter(60);
            }
            Daemon.sleep(sent ? 400 : 100);
            if (!KEEP_IME) restoreImeBlocking();
            Log.i("HUMAN send len=" + t.length() + " sent=" + sent + " by=hardware-enter");
            if (!sent) return "{\"ok\":false,\"t\":" + Daemon.j(t) + ",\"why\":\"send_failed\"}";
            return "{\"ok\":true,\"t\":" + Daemon.j(t) + "}";
        }
    }

    // ================= 发送队列 =================
    static void startWorkerLocked() {
        if (SPEAKING) return;
        SPEAKING = true;
        Thread t = new Thread(new Runnable() {
            public void run() {
                speakLoop();
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static void enqueue(String text, int base, int gap, boolean strip, boolean keepQ, int pcMs) {
        if (text == null || text.trim().isEmpty()) return;
        synchronized (Q) {
            while (Q.size() >= 100) {
                Q.pollFirst();
                Log.i("SPEAK queue full, dropped oldest");
            }
            Q.addLast(new String[]{text, String.valueOf(pcMs), strip ? "1" : "0", keepQ ? "1" : "0"});
            startWorkerLocked();
        }
        Log.i("SPEAK enqueue len=" + text.length() + " q=" + qsize()
                + " strip=" + strip + " keepQ=" + keepQ + " pc=" + pcMs);
    }

    static void speakLoop() {
        try {
            while (true) {
                String[] it;
                synchronized (Q) {
                    it = Q.pollFirst();
                    if (it == null) {
                        SPEAKING = false;
                        return;
                    }
                }
                LAST_SPOKEN = it[0];
                runScript(it[0], "1".equals(it[2]), "1".equals(it[3]), Daemon.intv(it[1], 250));
            }
        } catch (Throwable t) {
            Log.e("speakLoop", t);
            synchronized (Q) {
                SPEAKING = false;
                if (!Q.isEmpty()) startWorkerLocked();
            }
        } finally {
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
                    // 提示词里的 [key:hug] 是动作名，要先查动作库展开成按键序列；
                    // 若查不到再把它当成原始按键序列（例如 [key:space]）。
                    String keys = Acts.actOf(val);
                    boolean action = !keys.isEmpty();
                    if (!action) keys = val;
                    Log.i("STEP key name=" + val + " action=" + action + " keys=" + keys);
                    if (!Keys.runKeys(keys)) {
                        Log.i("STEP key failed name=" + val + " keys=" + keys);
                    }
                } else {
                    Log.i("STEP music " + val);
                    Keys.ensureKb();
                    Keys.playMusic(val);
                }
                last = m.end();
            }
            String seg = text.substring(last);
            if (!seg.trim().isEmpty()) {
                if (!switched) ensureOurs();
                speakBlock(seg, strip, keepQ, pcMs);
            }
        } catch (Throwable t) {
            Log.e("runScript", t);
        } finally {
            // 即使开始时输入法已经是 ours，human/临时关闭 keep 的情况也要恢复。
            if (!KEEP_IME && isOurs(currentIme())) restoreImeBlocking();
        }
    }

    static boolean isSentenceEnd(char c) {
        return c == '。' || c == '！' || c == '？' || c == '!' || c == '?'
                || c == '～' || c == '~';
    }

    static char openingCloser(char c) {
        switch (c) {
            case '“': return '”';
            case '‘': return '’';
            case '「': return '」';
            case '『': return '』';
            case '《': return '》';
            case '〈': return '〉';
            case '（': return '）';
            case '(': return ')';
            case '[': return ']';
            case '{': return '}';
            case '"': return '"';
            default: return 0;
        }
    }

    static boolean isClosingMark(char c) {
        return "”’」』》〉）)]}\"".indexOf(c) >= 0;
    }

    static boolean endsWithSentenceEnd(CharSequence s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || isClosingMark(c)) continue;
            return isSentenceEnd(c);
        }
        return false;
    }

    static boolean nextIsSentenceEnd(String t, int from) {
        int i = from;
        while (i < t.length() && (t.charAt(i) == ' ' || t.charAt(i) == '\t')) i++;
        return i < t.length() && isSentenceEnd(t.charAt(i));
    }

    static char nextNonWhitespace(String t, int from) {
        for (int i = from; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!Character.isWhitespace(c)) return c;
        }
        return 0;
    }

    static boolean isAsciiWord(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    static void flushSentence(List<String> out, StringBuilder cur) {
        if (cur.length() > 0) {
            out.add(cur.toString());
            cur.setLength(0);
        }
    }

    /**
     * 按句末标点分句，但不切进引号/书名号/括号内部，也不在冒号、逗号处切。
     * 引号里可以包含多个句号，等闭合引号出现后整段作为一句；若开标点没有配对，
     * 则不把它当成保护层，避免一个孤立引号吞掉后面全部句子。
     * 换行不再强制分句：AI 常在冒号后换行，例如“来一个程序员味的：\n一个小伙子…”。
     */
    static List<String> splitSentences(String t) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        java.util.ArrayDeque<Character> closers = new java.util.ArrayDeque<Character>();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\r') continue;
            if (c == '\n') {
                // 保留英文单词之间的空格；中文换行直接接上（尤其是冒号后的换行）。
                if (cur.length() > 0 && cur.charAt(cur.length() - 1) != ' ') {
                    char prev = cur.charAt(cur.length() - 1);
                    char next = nextNonWhitespace(t, i + 1);
                    if (next != 0 && isAsciiWord(prev) && isAsciiWord(next)) cur.append(' ');
                }
                continue;
            }
            if (!closers.isEmpty() && c == closers.peek()) {
                closers.pop();
                cur.append(c);
                if (closers.isEmpty() && endsWithSentenceEnd(cur)
                        && !nextIsSentenceEnd(t, i + 1)) {
                    flushSentence(out, cur);
                }
                continue;
            }
            char closer = openingCloser(c);
            if (closer != 0) {
                cur.append(c);
                if (t.indexOf(closer, i + 1) >= 0) closers.push(closer);
                continue;
            }
            cur.append(c);
            if (!isSentenceEnd(c) || !closers.isEmpty()) continue;
            // “？！”、“……”这种连续标点是一句，等最后一个标点再切。
            if (!nextIsSentenceEnd(t, i + 1)) flushSentence(out, cur);
        }
        if (cur.length() > 0) {
            if (closers.isEmpty()) {
                flushSentence(out, cur);
            } else {
                // 未闭合的开标点被当作普通字符处理，但已写进当前句，收尾仍要发出。
                flushSentence(out, cur);
            }
        }
        return out;
    }

    static void addChunks(List<String> out, String s, int maxCodePoints) {
        int start = 0;
        int count = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (count == maxCodePoints) {
                out.add(s.substring(start, i));
                start = i;
                count = 0;
            }
            i += Character.charCount(cp);
            count++;
        }
        if (start < s.length()) out.add(s.substring(start));
    }

    /**
     * 光遇输入框规则：Enter 开框；有文本时 Enter 只发送、不关框；空文本时 Enter 才关框。
     * 所以多句只开框一次，每句“上屏 → Enter 发送”，全部发完再按一次空 Enter 关框。
     * 不在每句前面重复开框，也不调用 performEditorAction。
     */
    static void speakBlock(String text, boolean strip, boolean keepQ, int pcMs) {
        List<String> lines = new ArrayList<String>();
        for (String raw : splitSentences(text)) {
            String s = raw.trim();
            if (s.isEmpty()) continue;
            s = finish(s, strip, keepQ);
            if (s.isEmpty()) continue;
            addChunks(lines, s, 60);
        }
        if (lines.isEmpty()) return;
        synchronized (IME_OP_LOCK) {
            if (!ensureImeOurs()) {
                Log.i("BLOCK skip: ime not ours");
                return;
            }
            synchronized (Keys.HARDWARE_LOCK) {
                if (!Keys.ensureKb()) {
                    Log.i("BLOCK stop: keyboard disabled/unmounted");
                    return;
                }
                if (!Keys.tapEnter(60)) {
                    Log.i("BLOCK stop: open enter failed");
                    return;
                }
                Daemon.sleep(750);
                Log.i("BLOCK open lines=" + lines.size() + " pc=" + pcMs);
                waitEditor(2000);
                for (int i = 0; i < lines.size(); i++) {
                    String s = lines.get(i);
                    int wait = pacing(s.length(), pcMs);
                    Daemon.sleep(wait);
                    if (!Keys.ensureKb()) {
                        Log.i("BLOCK stop: keyboard disabled/unmounted");
                        return;
                    }
                    boolean committed = commit(s);
                    Daemon.sleep(140);
                    if (!committed) {
                        Log.i("BLOCK stop: commit failed line=" + (i + 1) + "/" + lines.size());
                        Keys.tapEscape(60);
                        return;
                    }
                    boolean sent = Keys.tapEnter(60);
                    Daemon.sleep(sent ? 180 : 140);
                    Log.i("LINE " + (i + 1) + "/" + lines.size() + " wait=" + wait
                            + " send=" + (sent ? "hardware-enter" : "failed") + " : " + s);
                    if (!sent) return;
                }
                // 最后一句发送后输入框仍为空且保持打开；再按一次 Enter 才关闭。
                Daemon.sleep(200);
                if (Keys.tapEnter(60)) {
                    Log.i("BLOCK close lines=" + lines.size());
                    Daemon.sleep(160);
                } else {
                    Log.i("BLOCK close enter failed");
                }
            }
        }
    }

    /** 拟人间隔 = 字数 × 每字毫秒，夹在 200ms ~ 8s。 */
    static int pacing(int chars, int pcMs) {
        int p = pcMs <= 0 ? 250 : pcMs;
        long w = (long) chars * (long) p;
        return (int) Math.max(200L, Math.min(8000L, w));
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

    static void restoreImeBlocking() {
        forceRestore();
    }

    static boolean ensureImeOurs() {
        synchronized (IME_OP_LOCK) {
            if (isOurs(currentIme())) return true;
            ensureOurs();
            return isOurs(currentIme());
        }
    }
}
