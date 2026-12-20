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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 无界面输入法：屏幕上不画任何键盘。
 *   1. 把 daemon 下发的文字 commitText 进当前输入框（AI 端发言）
 *   2. getTextBeforeCursor 读当前输入框的文字（人类端抓取）
 *
 * 输入框连接只在本服务主线程访问；worker 只负责网络和节奏等待。
 */
public class PhIme extends InputMethodService {

    static final String BASE = "http://127.0.0.1:47100";

    interface MainTask<T> {
        T run();
    }

    static class GrabResult {
        final boolean ok;
        final String text;

        GrabResult(boolean ok, String text) {
            this.ok = ok;
            this.text = text;
        }
    }

    volatile boolean loop = true;
    Thread worker;
    Handler main;

    volatile boolean hasEditor = false;
    volatile String editorPkg = "";
    static volatile String logDir = null;

    @Override
    public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        File d = getExternalFilesDir(null);
        if (d == null) d = getFilesDir();
        logDir = d.getAbsolutePath();
        log("create logDir=" + logDir);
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
                            get(BASE + "/ime/ping?ic=" + (hasEditor ? 1 : 0)
                                    + "&ed=" + (hasEditor ? 1 : 0));
                        }
                        String r = get(BASE + "/ime/poll");
                        if (r != null) {
                            r = r.trim();
                            if (!r.isEmpty() && !"nop".equals(r)) {
                                int nl = r.indexOf('\n');
                                if (nl > 0) {
                                    try {
                                        long id = Long.parseLong(r.substring(0, nl).trim());
                                        String rest = r.substring(nl + 1);
                                        int nl2 = rest.indexOf('\n');
                                        String cmd = (nl2 >= 0 ? rest.substring(0, nl2) : rest).trim();
                                        String arg = nl2 >= 0 ? rest.substring(nl2 + 1) : "";
                                        if (id > 0) handleCommand(id, cmd, arg);
                                    } catch (Throwable ignore) {
                                    }
                                }
                            }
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

    /** 把工作切到主线程并等待结束；不设短超时，避免任务仍会执行却提前报告失败。 */
    <T> T onMainSync(final MainTask<T> task) {
        if (Looper.myLooper() == Looper.getMainLooper()) return task.run();
        final AtomicReference<T> ref = new AtomicReference<T>();
        final CountDownLatch done = new CountDownLatch(1);
        main.post(new Runnable() {
            public void run() {
                try {
                    ref.set(task.run());
                } finally {
                    done.countDown();
                }
            }
        });
        try {
            done.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return ref.get();
    }

    void handleCommand(final long id, final String cmd, final String arg) {
        if ("commit".equalsIgnoreCase(cmd)) {
            commitChars(id, arg);
            return;
        }
        if ("grab".equalsIgnoreCase(cmd)) {
            GrabResult gr = onMainSync(new MainTask<GrabResult>() {
                public GrabResult run() {
                    String t = "";
                    InputConnection ic = getCurrentInputConnection();
                    if (ic != null) {
                        try {
                            // 硬件回车发送的是整个输入框，所以这里必须取光标前后全文，
                            // 光标在旧消息中间时不能只转发前半段。
                            CharSequence before = ic.getTextBeforeCursor(2000, 0);
                            CharSequence sel = ic.getSelectedText(0);
                            CharSequence after = ic.getTextAfterCursor(2000, 0);
                            StringBuilder all = new StringBuilder();
                            if (before != null) all.append(before);
                            if (sel != null) all.append(sel);
                            if (after != null) all.append(after);
                            t = all.toString();
                        } catch (Throwable ignore) {
                        }
                    }
                    log("grab len=" + t.length() + " ic=" + (ic != null) + " pkg=" + editorPkg);
                    return new GrabResult(ic != null, t);
                }
            });
            if (gr == null) gr = new GrabResult(false, "");
            sendRes(id, gr.ok, gr.text);
            return;
        }
        sendRes(id, true, null);
    }

    /** 逐字（按 Unicode code point）上屏，每字重新取连接；失败时尽力撤销已提交部分。 */
    void commitChars(long id, String text) {
        if (text == null || text.isEmpty()) {
            sendRes(id, false, null);
            return;
        }
        int done = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            final String ch = new String(Character.toChars(cp));
            boolean okOne = false;
            for (int t = 0; t < 8 && !okOne; t++) {
                Boolean r = onMainSync(new MainTask<Boolean>() {
                    public Boolean run() {
                        InputConnection c = getCurrentInputConnection();
                        if (c == null) return false;
                        try {
                            c.commitText(ch, 1);
                            return true;
                        } catch (Throwable ignore) {
                            return false;
                        }
                    }
                });
                okOne = Boolean.TRUE.equals(r);
                if (!okOne) {
                    try { Thread.sleep(40); } catch (Throwable ignore) { }
                }
            }
            if (!okOne) break;
            done += ch.length();
            try {
                Thread.sleep(60 + (int) (Math.random() * 70));
            } catch (Throwable ignore) {
            }
        }
        final boolean full = done == text.length();
        if (full) {
            onMainSync(new MainTask<Boolean>() {
                public Boolean run() {
                    try {
                        InputConnection c = getCurrentInputConnection();
                        if (c != null) c.finishComposingText();
                    } catch (Throwable ignore) {
                    }
                    return true;
                }
            });
        } else if (done > 0) {
            final int rollback = done;
            onMainSync(new MainTask<Boolean>() {
                public Boolean run() {
                    try {
                        InputConnection c = getCurrentInputConnection();
                        if (c != null) c.deleteSurroundingText(rollback, 0);
                    } catch (Throwable ignore) {
                    }
                    return true;
                }
            });
        }
        log("commitChars " + done + "/" + text.length() + " full=" + full);
        // 有字符已经提交过时，daemon 不再整段重试，避免回滚失败造成重复前缀。
        sendRes(id, full, full ? null : (done > 0 ? "partial" : "none"));
    }

    static void sendRes(long id, boolean ok, String t) {
        try {
            String u = BASE + "/ime/res?id=" + id + "&ok=" + (ok ? 1 : 0)
                    + (t == null ? "" : "&t=" + Uri.encode(t));
            get(u);
        } catch (Throwable ignore) {
        }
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
            else if (c == ' ') b.append('_');
            else b.append(c);
        }
        return b.toString();
    }

    /** 读取完整响应体，不再通过 readLine 给每行补换行。 */
    static String get(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            Auth.addAuth(c, ParhelionApp.get());
            c.setConnectTimeout(700);
            c.setReadTimeout(1500);
            if (c.getResponseCode() != 200) return null;
            InputStreamReader in = new InputStreamReader(c.getInputStream(), "UTF-8");
            char[] buf = new char[512];
            StringBuilder b = new StringBuilder();
            try {
                int n;
                while ((n = in.read(buf)) > 0) b.append(buf, 0, n);
            } finally {
                in.close();
            }
            return b.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static void log(String s) {
        try {
            if (logDir == null) return;
            File d = new File(logDir);
            if (!d.exists()) d.mkdirs();
            File f = new File(d, "ime.log");
            if (f.length() > 256 * 1024) {
                File old = new File(d, "ime.log.1");
                try { old.delete(); } catch (Throwable ignore) { }
                f.renameTo(old);
            }
            FileOutputStream fo = new FileOutputStream(f, true);
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS").format(new Date());
            fo.write((ts + " " + s + "\n").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    @Override
    public void onDestroy() {
        loop = false;
        if (worker != null) worker.interrupt();
        log("destroy");
        super.onDestroy();
    }
}
