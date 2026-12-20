package com.ashi.parhelion.daemon;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Parhelion 2.0 daemon —— 控制口 + 路由。
 * 按键/动作/乐器在 Keys.java，上屏与读字在 Speak.java。
 */
public class Daemon {

    public static UhidKeyboard KB = new UhidKeyboard();

    static int port = 47100;
    static final String ACT_FILE = "/sdcard/parhelion/actions.txt";
    static final String LOG_DIR = "/sdcard/parhelion2/logs";
    static final String AUTH_FILE = "/sdcard/Android/data/com.ashi.sky.parhelion/files/auth.txt";
    static final String STOP_FILE = "/sdcard/Android/data/com.ashi.sky.parhelion/files/daemon.stop";
    static final long START_AT = System.currentTimeMillis();
    static final int PROTO = 3;
    static final String DEX_TMP = "/data/local/tmp/parhelion/daemon.dex";
    static volatile String DEX_HASH = "";
    static final String LIB_TMP = "/data/local/tmp/parhelion/libphkb.so";
    static volatile String LIB_HASH = "";

    static final java.util.ArrayDeque<String> INBOX = new java.util.ArrayDeque<String>();
    static final ExecutorService WORKERS = Executors.newFixedThreadPool(16);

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
        DEX_HASH = sha256File(DEX_TMP);
        LIB_HASH = sha256File(LIB_TMP);
        Acts.load();
        Speak.loadKeep();
        Keys.loadDefaults();
        Log.i("=== Parhelion daemon 2.0 port=" + port + " ===");
        serve();
    }

    static void serve() throws Exception {
        // SO_REUSEADDR 必须在 bind 前设置，否则快速重启时可能仍被 TIME_WAIT 卡住。
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 64);
        ss.setSoTimeout(2000);
        Log.i("listen 127.0.0.1:" + port);
        while (true) {
            try {
                final Socket s = ss.accept();
                WORKERS.execute(new Runnable() {
                    public void run() {
                        handle(s);
                    }
                });
            } catch (SocketTimeoutException ignore) {
            }
        }
    }

    static String readAuthKey() {
        return Speak.readFile(AUTH_FILE).trim();
    }

    static String sha256File(String path) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            FileInputStream in = new FileInputStream(path);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            in.close();
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    static void writeStopMarker() {
        writeStopFile(STOP_FILE);
    }

    static void writeStopFile(String path) {
        try {
            File f = new File(path);
            File d = f.getParentFile();
            if (d != null) d.mkdirs();
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(String.valueOf(System.currentTimeMillis()).getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    static void handle(Socket s) {
        try {
            s.setSoTimeout(5000);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = br.readLine();
            if (line == null) {
                s.close();
                return;
            }
            String suppliedHeader = null;
            String h;
            while ((h = br.readLine()) != null && !h.isEmpty()) {
                int c = h.indexOf(':');
                if (c > 0 && "X-Parhelion-Key".equalsIgnoreCase(h.substring(0, c).trim())) {
                    // App 端对请求头做了 Uri.encode，以便密钥可包含中文/空格。
                    suppliedHeader = dec(h.substring(c + 1).trim());
                }
            }
            String[] parts = line.split(" ");
            String raw = parts.length > 1 ? parts[1] : "/";
            String path = raw, qs = "";
            int q = raw.indexOf('?');
            if (q >= 0) {
                path = raw.substring(0, q);
                qs = raw.substring(q + 1);
            }
            Map<String, String> query = parseQuery(qs);
            String body;
            String expected = readAuthKey();
            if (!expected.isEmpty()) {
                String supplied = query.get("key");
                if (supplied == null) supplied = suppliedHeader;
                if (!expected.equals(supplied)) {
                    body = "{\"ok\":false,\"err\":\"unauthorized\"}";
                    byte[] bb = body.getBytes("UTF-8");
                    String head = "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\n"
                            + "Content-Length: " + bb.length + "\r\nConnection: close\r\n\r\n";
                    OutputStream os = s.getOutputStream();
                    os.write(head.getBytes("UTF-8"));
                    os.write(bb);
                    os.flush();
                    return;
                }
            }
            body = route(path, query);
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
        if (ms <= 0) return;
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
                    new FileInputStream(f), "UTF-8"));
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
            if ("/ping".equals(p)) {
                return "{\"ok\":true,\"v\":\"2.0.13\",\"proto\":" + PROTO
                        + ",\"dex\":" + j(DEX_HASH)
                        + ",\"lib\":" + j(LIB_HASH)
                        + ",\"up\":" + ((now() - START_AT) / 1000) + "}";
            }
            if ("/diag".equals(p)) return diag();

            if ("/kb/on".equals(p) || "/kb/mount".equals(p)) {
                boolean on = Keys.setKbEnabled(true);
                return "{\"ok\":true,\"kb\":" + on + "}";
            }
            if ("/kb/off".equals(p)) {
                Keys.setKbEnabled(false);
                return "{\"ok\":true,\"kb\":false}";
            }
            if ("/kb/toggle".equals(p)) {
                boolean enable = !Keys.isKbEnabled() || !KB.isOpen();
                boolean on = Keys.setKbEnabled(enable);
                return "{\"ok\":true,\"kb\":" + on + "}";
            }

            if ("/key".equals(p) || "/keyx".equals(p)) {
                String k = m.get("k");
                if (k == null || k.trim().isEmpty()) k = "enter";
                final String kk = k;
                if (!Keys.isKbEnabled()) return "{\"ok\":false,\"err\":\"keyboard disabled\"}";
                if (!Keys.validateKeySpec(kk)) return "{\"ok\":false,\"err\":\"invalid keys\"}";
                if (!Keys.ensureKb()) return "{\"ok\":false,\"err\":\"keyboard not mounted\"}";
                Keys.asyncKeys(kk);
                return "{\"ok\":true,\"keys\":" + j(kk) + "}";
            }
            if ("/act".equals(p)) return Acts.run(m.get("name"));
            if ("/act/get".equals(p)) return Acts.get(m.get("name"));
            if ("/act/list".equals(p)) return Acts.list();
            if ("/act/save".equals(p)) return Acts.save(m.get("name"), m.get("keys"), m.get("old"));
            if ("/act/del".equals(p)) return Acts.del(m.get("name"));
            if ("/act/reset".equals(p)) return Acts.reset();
            if ("/music".equals(p)) {
                String spec = m.get("spec");
                if (spec == null) spec = m.get("t");
                if (spec == null || !Keys.validateMusicSpec(spec))
                    return "{\"ok\":false,\"err\":\"invalid music spec\"}";
                if (!Keys.isKbEnabled()) return "{\"ok\":false,\"err\":\"keyboard disabled\"}";
                if (!Keys.ensureKb()) return "{\"ok\":false,\"err\":\"keyboard not mounted\"}";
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
                try { Speak.IME_IC = Integer.parseInt(m.get("ic")); } catch (Throwable ignore) { }
                try { Speak.IME_EDITOR = Integer.parseInt(m.get("ed")); } catch (Throwable ignore) { }
                Speak.IME_PING = now();
                return "{\"ok\":true}";
            }
            if ("/ime/poll".equals(p)) return Speak.poll();
            if ("/ime/res".equals(p)) {
                long id;
                try {
                    id = Long.parseLong(m.get("id"));
                } catch (Throwable t) {
                    return "{\"ok\":false,\"err\":\"bad id\"}";
                }
                boolean ok = "1".equals(m.get("ok")) || "true".equals(m.get("ok"));
                boolean matched = Speak.handleImeResult(id, ok, m.get("t"));
                return "{\"ok\":" + matched + "}";
            }
            if ("/ime/ours".equals(p)) {
                Speak.ensureOurs();
                return "{\"ok\":true,\"cur\":" + j(Speak.currentIme()) + "}";
            }
            if ("/ime/restore".equals(p)) {
                Speak.forceRestore();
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
                writeStopMarker();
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
        StringBuilder b = new StringBuilder("{\"ok\":true,\"v\":\"2.0.13\"");
        b.append(",\"kb\":").append(KB.isOpen());
        b.append(",\"kbMode\":").append(j(KB.mode()));
        b.append(",\"kbEnabled\":").append(Keys.isKbEnabled());
        b.append(",\"ime\":").append(Speak.imeFresh());
        b.append(",\"ic\":").append(Speak.IME_IC);
        b.append(",\"editor\":").append(Speak.IME_EDITOR);
        b.append(",\"imeAgo\":").append(Speak.IME_PING == 0 ? "\"never\""
                : String.valueOf((now() - Speak.IME_PING) / 1000));
        b.append(",\"speaking\":").append(Speak.SPEAKING);
        b.append(",\"q\":").append(Speak.qsize());
        b.append(",\"acts\":").append(Acts.list().split("\n").length);
        b.append(",\"cur\":").append(j(Speak.currentIme()));
        b.append(",\"keep\":").append(Speak.KEEP_IME);
        b.append(",\"up\":").append((now() - START_AT) / 1000);
        return b.append("}").toString();
    }
}
