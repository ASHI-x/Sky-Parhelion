package com.ashi.sky.parhelion;

import android.inputmethodservice.InputMethodService;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 无界面输入法：屏幕上不画任何键盘。
 *   1. 把 daemon 下发的文字 commitText 进当前输入框（AI 端发言）
 *   2. getTextBeforeCursor 读当前输入框的文字（人类端抓取）
 *
 * 所有 InputConnection 调用都放在主线程做（跨线程调 IC 在部分机型上会拿到空文本）。
 */
public class PhIme extends InputMethodService {

    static final String BASE = "http://127.0.0.1:47100";

    volatile boolean loop = true;
    Thread worker;
    Handler main;

    volatile boolean hasEditor = false;
    volatile String editorPkg = "";

    volatile boolean cmdDone = false;
    volatile boolean cmdOk = false;
    volatile String cmdText = null;

    @Override
    public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        log("create");
        start();
    }

    @Override
    public View onCreateInputView() {
        return null;
    }

    @Override
    public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        hasEditor = true;
        editorPkg = (info == null || info.packageName == null) ? "" : info.packageName;
        log("startInput pkg=" + editorPkg + " restart=" + restarting);
    }

    @Override
    public void onFinishInput() {
        hasEditor = false;
        log("finishInput");
        super.onFinishInput();
    }

    void start() {
        if (worker != null && worker.isAlive()) return;
        loop = true;
        worker = new Thread(new Runnable() {
            public void run() {
                long lastPing = 0;
                while (loop) {
                    try {
                        long now = System.currentTimeMillis();
                        if (now - lastPing > 700) {
                            lastPing = now;
                            get(BASE + "/ime/ping?ic=" + (getCurrentInputConnection() != null ? 1 : 0)
                                    + "&ed=" + (hasEditor ? 1 : 0));
                        }
                        String r = get(BASE + "/ime/poll");
                        if (r != null && !r.isEmpty() && !"nop".equals(r.trim())) {
                            int nl = r.indexOf('\n');
                            String cmd = (nl >= 0 ? r.substring(0, nl) : r).trim();
                            String arg = nl >= 0 ? r.substring(nl + 1) : "";
                            doCmd(cmd, arg);
                        }
                        Thread.sleep(120);
                    } catch (Throwable ignore) {
                        try {
                            Thread.sleep(400);
                        } catch (Throwable ignore2) {
                        }
                    }
                }
            }
        });
        worker.setDaemon(true);
        worker.start();
    }

    /** worker 线程调度，真正的 IC 操作丢给主线程 */
    void doCmd(final String cmd, final String arg) {
        // 上屏：照老版本做法逐字提交（Unity 会在 commitText 后重建连接，整段提交会留换行）
        if ("commit".equalsIgnoreCase(cmd)) {
            commitChars(arg);
            return;
        }
        cmdDone = false;
        cmdOk = false;
        cmdText = null;
        main.post(new Runnable() {
            public void run() {
                try {
                    InputConnection ic = getCurrentInputConnection();
                    if ("commit".equalsIgnoreCase(cmd)) {
                        if (ic != null && arg != null && !arg.isEmpty()) {
                            ic.commitText(arg, 1);
                            cmdOk = true;
                        }
                        log("commit len=" + (arg == null ? 0 : arg.length()) + " ok=" + cmdOk
                                + " ic=" + (ic != null));
                    } else if ("send".equalsIgnoreCase(cmd)) {
                        boolean ok = false;
                        String tail = "";
                        if (ic != null) {
                            try {
                                CharSequence cs = ic.getTextBeforeCursor(3, 0);
                                if (cs != null) tail = cs.toString();
                                // 框里末尾是换行就用纯文本操作删掉（不按键）
                                CharSequence all = ic.getTextBeforeCursor(200, 0);
                                String body = all == null ? "" : all.toString();
                                if (body.endsWith("\n") || body.endsWith("\r")) {
                                    ic.deleteSurroundingText(1, 0);
                                    body = body.substring(0, body.length() - 1);
                                    log("send dropTailNL rest=" + body.length());
                                }
                            } catch (Throwable ignore) {
                            }
                            try {
                                ok = ic.performEditorAction(EditorInfo.IME_ACTION_SEND);
                            } catch (Throwable ignore) {
                            }
                            if (!ok) {
                                try {
                                    ok = ic.performEditorAction(EditorInfo.IME_ACTION_DONE);
                                } catch (Throwable ignore) {
                                }
                            }
                        }
                        cmdOk = ok;
                        log("send ok=" + ok + " ic=" + (ic != null) + " tail=" + esc(tail));
                    } else if ("grab".equalsIgnoreCase(cmd)) {
                        String t = "";
                        if (ic != null) {
                            CharSequence cs = ic.getTextBeforeCursor(1000, 0);
                            if (cs != null) t = cs.toString();
                            if (t.isEmpty()) {
                                CharSequence sel = ic.getSelectedText(0);
                                if (sel != null && sel.length() > 0) t = sel.toString();
                            }
                        }
                        cmdText = t;
                        cmdOk = ic != null;
                        log("grab len=" + t.length() + " ic=" + (ic != null) + " pkg=" + editorPkg);
                    } else {
                        cmdOk = true;
                    }
                } catch (Throwable e) {
                    log("cmd err " + e);
                } finally {
                    cmdDone = true;
                }
            }
        });
        long w = 0;
        while (!cmdDone && w < 2000) {
            try {
                Thread.sleep(50);
            } catch (Throwable ignore) {
            }
            w += 50;
        }
        try {
            if ("grab".equalsIgnoreCase(cmd)) {
                String t = cmdText == null ? "" : cmdText;
                get(BASE + "/ime/res?ok=" + (cmdOk ? 1 : 0) + "&t=" + Uri.encode(t));
            } else {
                get(BASE + "/ime/res?ok=" + (cmdOk ? 1 : 0));
            }
        } catch (Throwable ignore) {
        }
    }

    /** 逐字上屏：每字重新取连接（Unity 会重建连接），最后 finishComposingText */
    void commitChars(String text) {
        if (text == null || text.isEmpty()) {
            get(BASE + "/ime/res?ok=0");
            return;
        }
        int done = 0;
        for (int i = 0; i < text.length(); i++) {
            String ch = String.valueOf(text.charAt(i));
            boolean okOne = false;
            for (int t = 0; t < 8 && !okOne; t++) {
                InputConnection c = getCurrentInputConnection();
                if (c != null) {
                    try {
                        c.commitText(ch, 1);
                        okOne = true;
                    } catch (Throwable ignore) {
                    }
                }
                if (!okOne) {
                    try {
                        Thread.sleep(40);
                    } catch (Throwable ignore) {
                    }
                }
            }
            if (!okOne) break;
            done++;
            try {
                Thread.sleep(60 + (int) (Math.random() * 70));
            } catch (Throwable ignore) {
            }
        }
        try {
            InputConnection c = getCurrentInputConnection();
            if (c != null) c.finishComposingText();
        } catch (Throwable ignore) {
        }
        boolean full = done == text.length();
        log("commitChars " + done + "/" + text.length() + " full=" + full);
        get(BASE + "/ime/res?ok=" + (full ? 1 : 0));
    }

    /** 把不可见字符转成可读形式写日志 */
    static String esc(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c == ' ') b.append("_");
            else b.append(c);
        }
        return b.toString();
    }

    static String get(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(700);
            c.setReadTimeout(1500);
            if (c.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder b = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) b.append(l).append('\n');
            br.close();
            return b.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static void log(String s) {
        try {
            File d = new File("/sdcard/parhelion2/logs");
            if (!d.exists()) d.mkdirs();
            FileOutputStream fo = new FileOutputStream(new File(d, "ime.log"), true);
            fo.write((System.currentTimeMillis() / 1000 + " " + s + "\n").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    @Override
    public void onDestroy() {
        loop = false;
        log("destroy");
        super.onDestroy();
    }
}