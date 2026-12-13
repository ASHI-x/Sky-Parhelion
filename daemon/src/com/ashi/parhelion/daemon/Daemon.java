package com.ashi.parhelion.daemon;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parhelion 2.0 daemon —— 控制口 + 路由。
 * 按键/动作/乐器在 Keys.java，上屏与读字在 Speak.java。
 */
public class Daemon {

    public static UhidKeyboard KB = new UhidKeyboard();

    static int port = 47100;
    static final String IME_ID = "com.ashi.sky.parhelion/.PhIme";
    static final String ACT_FILE = "/sdcard/parhelion/actions.txt";
    static final String LOG_DIR = "/sdcard/parhelion2/logs";
    static final long START_AT = System.currentTimeMillis();

    static final java.util.ArrayDeque<String> INBOX = new java.util.ArrayDeque<String>();

    public static void main(String[] a) throws Exception {
        for (int i = 0; i < a.length; i++) {
            if ("--port".equals(a[i]) && i + 1 < a.length) {
                try {
                    port = Integer.parseInt(a[i + 1]);
                } catch (Throwable ignore) {
                }
            }
        }
        try {
            new File(LOG_DIR).mkdirs();
        } catch (Throwable ignore) {
        }
        Log.init();
        Acts.load();
        Speak.loadKeep();
        Log.i("=== Parhelion daemon 2.0 port=" + port + " ===");
        serve();
    }

    static void serve() throws Exception {
        ServerSocket ss = new ServerSocket(port, 64, InetAddress.getByName("127.0.0.1"));
        ss.setReuseAddress(true);
        Log.i("listen 127.0.0.1:" + port);
        while (true) {
            final Socket s = ss.accept();
            Thread t = new Thread(new Runnable() {
                public void run() {
                    handle(s);
                }
            });
            t.setDaemon(true);
            t.start();
        }
    }

    static void handle(Socket s) {
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = br.readLine();
            if (line == null) {
                s.close();
                return;
            }
            String h;
            while ((h = br.readLine()) != null && !h.isEmpty()) {
                // 丢请求头
            }
            String[] parts = line.split(" ");
            String raw = parts.length > 1 ? parts[1] : "/";
            String path = raw, qs = "";
            int q = raw.indexOf('?');
            if (q >= 0) {
                path = raw.substring(0, q);
                qs = raw.substring(q + 1);
            }
            String body = route(path, parseQuery(qs));
            byte[] bb = body.getBytes("UTF-8");
            String head = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + bb.length + "\r\nConnection: close\r\n\r\n";
            OutputStream os = s.getOutputStream();
            os.write(head.getBytes("UTF-8"));
            os.write(bb);
            os.flush();
        } catch (Throwable t) {
            Log.e("handle", t);
        } finally {
            try {
                s.close();
            } catch (Throwable ignore) {
            }
        }
    }

    static Map<String, String> parseQuery(String qs) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (qs == null || qs.isEmpty()) return m;
        for (String kv : qs.split("&")) {
            if (kv.isEmpty()) continue;
            int e = kv.indexOf('=');
            if (e <= 0) {
                m.put(dec(kv), "");
            } else {
                m.put(dec(kv.substring(0, e)), dec(kv.substring(e + 1)));
            }
        }
        return m;
    }

    /** '+' 不当空格保留原样（乐谱 +100 微调要用） */
    static String dec(String s) {
        if (s == null) return "";
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Throwable t) {
            return s;
        }
    }

    public static String j(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 32) b.append(' ');
            else b.append(c);
        }
        return b.append('"').toString();
    }

    static long now() {
        return System.currentTimeMillis();
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (Throwable ignore) {
        }
    }

    static int intv(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    static String tailLog(int n) {
        try {
            File f = new File(LOG_DIR, "daemon.log");
            if (!f.exists()) return "(no log)";
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            java.util.ArrayDeque<String> q = new java.util.ArrayDeque<String>();
            String ln;
            while ((ln = br.readLine()) != null) {
                q.addLast(ln);
                if (q.size() > n) q.pollFirst();
            }
            br.close();
            StringBuilder b = new StringBuilder();
            for (String x : q) b.append(x).append('\n');
            return b.toString();
        } catch (Throwable t) {
            return "(log err " + t + ")";
        }
    }

    // ================= 路由 =================
    static String route(String p, Map<String, String> m) {
        try {
            if ("/ping".equals(p)) return "{\"ok\":true,\"v\":\"2.0\",\"up\":" + ((now() - START_AT) / 1000) + "}";
            if ("/diag".equals(p)) return diag();

            if ("/kb/on".equals(p) || "/kb/mount".equals(p)) {
                Keys.ensureKb();
                return "{\"ok\":true,\"kb\":" + KB.isOpen() + "}";
            }
            if ("/kb/off".equals(p)) {
                KB.destroy();
                return "{\"ok\":true,\"kb\":false}";
            }
            if ("/kb/toggle".equals(p)) {
                if (KB.isOpen()) KB.destroy();
                else Keys.ensureKb();
                return "{\"ok\":true,\"kb\":" + KB.isOpen() + "}";
            }

            if ("/key".equals(p) || "/keyx".equals(p)) {
                String k = m.get("k");
                if (k == null || k.trim().isEmpty()) k = "enter";
                final String kk = k;
                Keys.asyncKeys(kk);
                return "{\"ok\":true,\"keys\":" + j(kk) + "}";
            }
            if ("/act".equals(p)) return Acts.run(m.get("name"));
            if ("/act/get".equals(p)) return Acts.get(m.get("name"));
            if ("/act/list".equals(p)) return Acts.list();
            if ("/act/save".equals(p)) return Acts.save(m.get("name"), m.get("keys"));
            if ("/act/del".equals(p)) return Acts.del(m.get("name"));
            if ("/music".equals(p)) {
                String spec = m.get("spec");
                if (spec == null) spec = m.get("t");
                if (spec == null) return "{\"ok\":false,\"err\":\"need spec\"}";
                Keys.asyncMusic(spec);
                return "{\"ok\":true}";
            }

            if ("/speak".equals(p)) {
                String t = m.get("t");
                if (t == null) t = "";
                Speak.enqueue(t, 0, 0, "1".equals(m.get("strip")),
                        !"0".equals(m.get("keepq")), intv(m.get("pc"), 250));
                return "{\"ok\":true,\"q\":" + Speak.qsize() + ",\"len\":" + t.length() + "}";
            }
            if ("/speak/q".equals(p)) return Speak.status();
            if ("/send".equals(p)) return Speak.sendHuman();
            if ("/grab".equals(p)) {
                String t = Speak.grab();
                return "{\"ok\":" + (t != null) + ",\"t\":" + j(t == null ? "" : t) + "}";
            }

            if ("/ime/ping".equals(p)) {
                Speak.IME_PING = now();
                try {
                    Speak.IME_IC = Integer.parseInt(m.get("ic"));
                } catch (Throwable ignore) {
                }
                try {
                    Speak.IME_EDITOR = Integer.parseInt(m.get("ed"));
                } catch (Throwable ignore) {
                }
                return "{\"ok\":true}";
            }
            if ("/ime/poll".equals(p)) return Speak.poll();
            if ("/ime/res".equals(p)) {
                Speak.IME_OK = Boolean.valueOf("1".equals(m.get("ok")) || "true".equals(m.get("ok")));
                Speak.IME_TEXT = m.get("t");
                return "{\"ok\":true}";
            }
            if ("/ime/ours".equals(p)) {
                Speak.ensureOurs();
                return "{\"ok\":true,\"cur\":" + j(Speak.currentIme()) + "}";
            }
            if ("/ime/restore".equals(p)) {
                Speak.restoreIme();
                return "{\"ok\":true,\"cur\":" + j(Speak.currentIme()) + "}";
            }
            if ("/ime/current".equals(p)) return "{\"ok\":true,\"cur\":" + j(Speak.currentIme()) + "}";
            if ("/ime/off".equals(p)) {
                new Thread(new Runnable() {
                    public void run() {
                        Speak.setKeep(false);
                        Speak.forceRestore();
                    }
                }).start();
                return "{\"ok\":true,\"cur\":" + j(Speak.currentIme()) + "}";
            }
            if ("/ime/keep".equals(p)) {
                final boolean on = "1".equals(m.get("on")) || "true".equals(m.get("on"));
                new Thread(new Runnable() {
                    public void run() {
                        Speak.setKeep(on);
                    }
                }).start();
                return "{\"ok\":true,\"keep\":" + on + "}";
            }

            if ("/inbox/push".equals(p)) {
                String t = m.get("t");
                if (t != null && !t.isEmpty()) {
                    synchronized (INBOX) {
                        INBOX.addLast(t);
                        while (INBOX.size() > 50) INBOX.pollFirst();
                    }
                }
                return "{\"ok\":true}";
            }
            if ("/inbox/pop".equals(p)) {
                synchronized (INBOX) {
                    String t = INBOX.pollFirst();
                    return "{\"ok\":true,\"t\":" + j(t == null ? "" : t) + "}";
                }
            }
            if ("/log".equals(p)) return tailLog(40);
            if ("/stop".equals(p)) {
                new Thread(new Runnable() {
                    public void run() {
                        sleep(300);
                        Log.i("stop by request");
                        System.exit(0);
                    }
                }).start();
                return "{\"ok\":true}";
            }
            return "{\"ok\":false,\"err\":\"no route\",\"path\":" + j(p) + "}";
        } catch (Throwable t) {
            Log.e("route " + p, t);
            return "{\"ok\":false,\"err\":" + j(String.valueOf(t)) + "}";
        }
    }

    static String diag() {
        StringBuilder b = new StringBuilder("{\"ok\":true,\"v\":\"2.0\"");
        b.append(",\"kb\":").append(KB.isOpen());
        b.append(",\"ime\":").append(Speak.imeFresh());
        b.append(",\"ic\":").append(Speak.IME_IC);
        b.append(",\"editor\":").append(Speak.IME_EDITOR);
        b.append(",\"imeAgo\":").append(Speak.IME_PING == 0 ? "\"never\""
                : String.valueOf((now() - Speak.IME_PING) / 1000));
        b.append(",\"speaking\":").append(Speak.SPEAKING);
        b.append(",\"q\":").append(Speak.qsize());
        b.append(",\"acts\":").append(Acts.map.size());
        b.append(",\"cur\":").append(j(Speak.currentIme()));
        b.append(",\"keep\":").append(Speak.KEEP_IME);
        b.append(",\"up\":").append((now() - START_AT) / 1000);
        return b.append("}").toString();
    }
}
