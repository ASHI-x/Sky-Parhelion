package com.ashi.sky.parhelion;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 双机通道：
 *  - AI 端：开 WebSocket 服务端 + UDP 广播自己（"PH_AI:端口"）
 *  - 人类端：UDP 监听找到 AI 端后自动连上
 * 收到的文字塞进 daemon 的 /inbox/push，AI 端再把它转给 Operit。
 */
public class Net {

    static final String TAG = "PhNet";
    public static final int WS_PORT = 8790;
    public static final int UDP_PORT = 8899;
    static final String BASE = "http://127.0.0.1:47100";

    public interface Listener {
        void onMsg(String s);

        void onState(String s);
    }

    static final Object STATE_LOCK = new Object();
    static final Object LOG_LOCK = new Object();
    static final Set<WebSocket> AUTHED = Collections.newSetFromMap(new ConcurrentHashMap<WebSocket, Boolean>());

    static volatile boolean running = false;
    static volatile long generation = 0;
    static volatile WebSocketServer srv;
    static volatile WebSocketClient cli;
    static volatile WebSocket peer = null;
    static volatile long lastPeerAt = 0;
    static volatile boolean hbRunning = false;
    static volatile boolean serverStarted = false;
    static volatile ScheduledExecutorService scheduler;
    static volatile ScheduledFuture<?> heartbeatTask, reconnectTask, broadcastTask, forwardTask;
    static volatile DatagramSocket discoverySocket;
    static Thread discoveryThread;
    static volatile Listener listener;
    static volatile Context appCtx;

    public static void setAppContext(Context c) {
        appCtx = c.getApplicationContext();
    }

    public static boolean isRunning() {
        return running;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    /** 真实连接状态：最近 7 秒内收到过对端任何数据（含心跳） */
    public static boolean isConnected() {
        return lastPeerAt > 0 && System.currentTimeMillis() - lastPeerAt < 7000;
    }

    static boolean isGen(long gen) {
        return running && generation == gen;
    }

    static String authKey() {
        if (appCtx == null) return "";
        SharedPreferences sp = appCtx.getSharedPreferences(Auth.PREFS, Context.MODE_PRIVATE);
        String k = sp.getString(Auth.PREF_KEY, "");
        return k == null ? "" : k.trim();
    }

    static void state(String s) {
        log("STATE " + s);
        Listener l = listener;
        if (l != null) l.onState(s);
    }

    /** 通道/转发/Operit 调度日志写入 net.log，时间采用本地可读格式。 */
    static void log(String s) {
        Log.i(TAG, s);
        Context ctx = appCtx;
        if (ctx == null) return;
        synchronized (LOG_LOCK) {
            FileOutputStream fo = null;
            try {
                File d = ctx.getExternalFilesDir(null);
                if (d == null) d = ctx.getFilesDir();
                if (!d.exists()) d.mkdirs();
                File f = new File(d, "net.log");
                if (f.length() > 512 * 1024) {
                    File old = new File(d, "net.log.1");
                    try { old.delete(); } catch (Throwable ignore) { }
                    f.renameTo(old);
                }
                String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS").format(new Date());
                fo = new FileOutputStream(f, true);
                fo.write((ts + " " + s + "\n").getBytes("UTF-8"));
            } catch (Throwable ignore) {
            } finally {
                if (fo != null) {
                    try { fo.close(); } catch (Throwable ignore) { }
                }
            }
        }
    }

    static String oneLine(String s, int max) {
        if (s == null) return "";
        String x = s.replace("\r", " ").replace("\n", " ");
        return x.length() <= max ? x : x.substring(0, max) + "…";
    }

    static ScheduledExecutorService newScheduler() {
        return Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "PhNet-scheduler");
                t.setDaemon(true);
                return t;
            }
        });
    }

    static void startHeartbeat(final long gen) {
        if (hbRunning) return;
        ScheduledExecutorService ex = scheduler;
        if (ex == null) return;
        hbRunning = true;
        heartbeatTask = ex.scheduleAtFixedRate(new Runnable() {
            public void run() {
                if (!isGen(gen)) return;
                try {
                    WebSocket c = peer;
                    if (c != null && c.isOpen()) c.send("{\"t\":\"hb\"}");
                } catch (Throwable ignore) {
                }
            }
        }, 0, 2000, TimeUnit.MILLISECONDS);
    }

    static void authenticate(WebSocket conn, long gen) {
        if (!isGen(gen) || conn == null) return;
        AUTHED.add(conn);
        peer = conn;
        lastPeerAt = System.currentTimeMillis();
        startHeartbeat(gen);
        state("人类端已接入: " + conn.getRemoteSocketAddress());
    }

    static void handleAuth(WebSocket conn, String message, long gen) {
        try {
            JSONObject o = new JSONObject(message);
            if (!"auth".equals(o.optString("t"))) return;
            if (authKey().equals(o.optString("key", ""))) {
                authenticate(conn, gen);
            } else {
                state("身份验证失败，已断开: " + conn.getRemoteSocketAddress());
                conn.close(4001, "unauthorized");
            }
        } catch (Throwable ignore) {
            conn.close(4003, "bad auth");
        }
    }

    /** AI 端 */
    public static void startAI() {
        stop();
        final long gen;
        synchronized (STATE_LOCK) {
            generation++;
            gen = generation;
            running = true;
            serverStarted = false;
        }
        final ScheduledExecutorService exec = newScheduler();
        scheduler = exec;
        try {
            final WebSocketServer server = new WebSocketServer(new InetSocketAddress(WS_PORT)) {
                @Override
                public void onOpen(WebSocket conn, ClientHandshake h) {
                    if (!isGen(gen)) {
                        conn.close();
                        return;
                    }
                    if (authKey().isEmpty()) {
                        authenticate(conn, gen);
                    } else {
                        exec.schedule(new Runnable() {
                            public void run() {
                                if (isGen(gen) && !AUTHED.contains(conn)) {
                                    conn.close(4001, "auth timeout");
                                }
                            }
                        }, 5, TimeUnit.SECONDS);
                    }
                }

                @Override
                public void onClose(WebSocket conn, int code, String reason, boolean remote) {
                    boolean was = AUTHED.remove(conn);
                    if (!isGen(gen)) return;
                    if (peer == conn) {
                        peer = null;
                        lastPeerAt = 0;
                    }
                    if (was) state("连接断开: " + reason);
                }

                @Override
                public void onMessage(WebSocket conn, String message) {
                    if (!isGen(gen)) return;
                    if (!AUTHED.contains(conn)) {
                        handleAuth(conn, message, gen);
                        return;
                    }
                    lastPeerAt = System.currentTimeMillis();
                    handleIncoming(message, false, gen);
                }

                @Override
                public void onError(WebSocket conn, Exception ex) {
                    if (!isGen(gen)) return;
                    state("WS 错误: " + ex);
                    if (!serverStarted && conn == null) {
                        synchronized (STATE_LOCK) {
                            if (gen == generation) running = false;
                        }
                    }
                }

                @Override
                public void onStart() {
                    if (!isGen(gen)) return;
                    serverStarted = true;
                    state("AI 端已启动，端口 " + WS_PORT);
                    startBroadcast(gen, exec);
                    forwardTask = exec.scheduleWithFixedDelay(new Runnable() {
                        public void run() {
                            if (isGen(gen)) drainForward();
                        }
                    }, 1000, 1000, TimeUnit.MILLISECONDS);
                }
            };
            srv = server;
            server.setReuseAddr(true);
            server.start();
        } catch (Throwable t) {
            state("启动失败: " + t);
            synchronized (STATE_LOCK) {
                if (gen == generation) running = false;
            }
            exec.shutdownNow();
            if (scheduler == exec) scheduler = null;
        }
    }

    /** 人类端 */
    public static void startHuman(final String manualIp) {
        stop();
        final long gen;
        synchronized (STATE_LOCK) {
            generation++;
            gen = generation;
            running = true;
        }
        final ScheduledExecutorService exec = newScheduler();
        scheduler = exec;
        try {
            if (manualIp != null && !manualIp.trim().isEmpty()) {
                final URI uri = normalizeWsUri(manualIp);
                if (uri == null) {
                    synchronized (STATE_LOCK) {
                        if (gen == generation) running = false;
                    }
                    exec.shutdownNow();
                    if (scheduler == exec) scheduler = null;
                    state("IP 格式无效: " + manualIp);
                    return;
                }
                reconnectTask = exec.scheduleWithFixedDelay(new Runnable() {
                    public void run() {
                        if (!isGen(gen)) return;
                        WebSocketClient c = cli;
                        if (c == null || !c.isOpen()) connect(uri, gen);
                    }
                }, 0, 3000, TimeUnit.MILLISECONDS);
                return;
            }
            state("正在局域网内查找 AI 端…");
            discoveryThread = new Thread(new Runnable() {
                public void run() {
                    discoveryLoop(gen);
                }
            }, "PhNet-discovery");
            discoveryThread.start();
        } catch (Throwable t) {
            state("启动失败: " + t);
            synchronized (STATE_LOCK) {
                if (gen == generation) running = false;
            }
            exec.shutdownNow();
            if (scheduler == exec) scheduler = null;
        }
    }

    static URI normalizeWsUri(String input) {
        try {
            String raw = input == null ? "" : input.trim();
            if (raw.isEmpty()) return null;
            if (!raw.contains("://")) raw = "ws://" + raw;
            URI u = URI.create(raw);
            if (!"ws".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) return null;
            int port = u.getPort() > 0 ? u.getPort() : WS_PORT;
            String path = (u.getPath() == null || u.getPath().isEmpty()) ? "/" : u.getPath();
            return new URI("ws", null, u.getHost(), port, path, u.getQuery(), null);
        } catch (Throwable t) {
            return null;
        }
    }

    static URI uriForIp(String ip) {
        try {
            return normalizeWsUri("ws://" + ip + ":" + WS_PORT);
        } catch (Throwable t) {
            return null;
        }
    }

    static void connect(final URI uri, final long gen) {
        if (!isGen(gen) || uri == null) return;
        synchronized (STATE_LOCK) {
            if (!isGen(gen)) return;
            WebSocketClient old = cli;
            if (old != null) {
                try { old.close(); } catch (Throwable ignore) { }
            }
            state("连接 " + uri);
            final WebSocketClient client = new WebSocketClient(uri) {
                @Override
                public void onOpen(org.java_websocket.handshake.ServerHandshake h) {
                    if (!isGen(gen) || cli != this) {
                        try { close(); } catch (Throwable ignore) { }
                        return;
                    }
                    peer = this;
                    lastPeerAt = System.currentTimeMillis();
                    startHeartbeat(gen);
                    try {
                        JSONObject o = new JSONObject();
                        o.put("t", "auth");
                        o.put("key", authKey());
                        send(o.toString());
                    } catch (Throwable ignore) {
                    }
                    state("已连接 " + uri.getHost());
                }

                @Override
                public void onMessage(String message) {
                    if (!isGen(gen) || cli != this) return;
                    lastPeerAt = System.currentTimeMillis();
                    handleIncoming(message, true, gen);
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    if (!isGen(gen) || cli != this) return;
                    cli = null;
                    peer = null;
                    lastPeerAt = 0;
                    state("断开: " + reason);
                }

                @Override
                public void onError(Exception ex) {
                    if (!isGen(gen) || cli != this) return;
                    state("WS 错误: " + ex);
                }
            };
            cli = client;
            try {
                client.connect();
            } catch (Throwable t) {
                if (cli == client) cli = null;
                state("连接失败: " + t);
            }
        }
    }

    /** 人类端发送一句话；协议包装避免普通文本与心跳 JSON 混淆。 */
    public static boolean send(String text) {
        try {
            WebSocketClient c = cli;
            if (c != null && c.isOpen()) {
                JSONObject o = new JSONObject();
                o.put("t", "msg");
                o.put("text", text == null ? "" : text);
                c.send(o.toString());
                log("WS_SEND len=" + (text == null ? 0 : text.length())
                        + " text=" + oneLine(text, 100));
                return true;
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    static void handleIncoming(String message, boolean fromServer, long gen) {
        if (message == null) return;
        String payload = message;
        try {
            if (message.startsWith("{")) {
                JSONObject o = new JSONObject(message);
                String t = o.optString("t", "");
                if ("hb".equals(t) || "ping".equals(t) || "auth".equals(t)) return;
                if ("msg".equals(t)) payload = o.optString("text", "");
            }
        } catch (Throwable ignore) {
        }
        if (payload == null || payload.isEmpty()) return;
        log((fromServer ? "WS_RECV_AI " : "WS_RECV_HUMAN ") + "len=" + payload.length()
                + " text=" + oneLine(payload, 100));
        pushInbox(payload);
        Listener l = listener;
        if (fromServer && l != null) l.onMsg(payload);
        if (!fromServer) forwardToOperit(payload);
    }

    public static void stop() {
        final ScheduledExecutorService ex;
        final Thread dt;
        final DatagramSocket ds;
        final WebSocketClient c;
        final WebSocketServer s;
        synchronized (STATE_LOCK) {
            running = false;
            generation++;
            lastPeerAt = 0;
            peer = null;
            hbRunning = false;
            serverStarted = false;
            heartbeatTask = null;
            reconnectTask = null;
            broadcastTask = null;
            forwardTask = null;
            ex = scheduler;
            scheduler = null;
            dt = discoveryThread;
            discoveryThread = null;
            ds = discoverySocket;
            discoverySocket = null;
            c = cli;
            cli = null;
            s = srv;
            srv = null;
            AUTHED.clear();
        }
        synchronized (Net.class) {
            FWD.clear();
            OUTSTANDING.clear();
        }
        if (ds != null) {
            try { ds.close(); } catch (Throwable ignore) { }
        }
        if (dt != null) dt.interrupt();
        if (ex != null) ex.shutdownNow();
        if (c != null) {
            try { c.close(); } catch (Throwable ignore) { }
        }
        if (s != null) {
            try { s.stop(); } catch (Throwable ignore) { }
        }
        state("已停止");
    }

    // ================= 自动发现 / 广播 =================
    static String hmacHex(String text, String key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] b = mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    static String discoveryPacket() {
        String base = "PH_AI:" + WS_PORT;
        String k = authKey();
        return k.isEmpty() ? base : base + ":" + hmacHex(base, k);
    }

    static void startBroadcast(final long gen, final ScheduledExecutorService exec) {
        broadcastTask = exec.scheduleAtFixedRate(new Runnable() {
            public void run() {
                if (!isGen(gen)) return;
                try {
                    DatagramSocket s = new DatagramSocket();
                    try {
                        s.setBroadcast(true);
                        byte[] b = discoveryPacket().getBytes(StandardCharsets.UTF_8);
                        s.send(new DatagramPacket(b, b.length,
                                InetAddress.getByName("255.255.255.255"), UDP_PORT));
                    } finally {
                        s.close();
                    }
                } catch (Throwable ignore) {
                }
            }
        }, 0, 2000, TimeUnit.MILLISECONDS);
    }

    static void discoveryLoop(final long gen) {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket(null);
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(UDP_PORT));
            s.setSoTimeout(1000);
            discoverySocket = s;
            byte[] buf = new byte[512];
            while (isGen(gen)) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (SocketTimeoutException te) {
                    continue;
                }
                String body = new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8).trim();
                if (!body.startsWith("PH_AI")) continue;
                String key = authKey();
                if (!key.isEmpty()) {
                    String[] parts = body.split(":");
                    if (parts.length != 3) continue;
                    String base = parts[0] + ":" + parts[1];
                    if (!hmacHex(base, key).equalsIgnoreCase(parts[2])) continue;
                } else if (!body.startsWith("PH_AI:")) {
                    continue;
                }
                String ip = p.getAddress().getHostAddress();
                WebSocketClient current = cli;
                if (current != null && current.isOpen()) continue;
                URI uri = uriForIp(ip);
                if (uri == null) continue;
                state("发现 AI 端 " + ip);
                connect(uri, gen);
            }
        } catch (Throwable t) {
            if (isGen(gen)) {
                synchronized (STATE_LOCK) {
                    if (gen == generation) running = false;
                }
                state("发现失败: " + t);
            }
        } finally {
            if (s != null) {
                try { s.close(); } catch (Throwable ignore) { }
            }
            if (discoverySocket == s) {
                discoverySocket = null;
            }
        }
    }

    /** 只在 AI 端把消息转给 Operit，让它在固定窗口里生成回复。 */
    static final java.util.ArrayDeque<String> FWD = new java.util.ArrayDeque<String>();

    static class PendingOp {
        final long at;

        PendingOp(long at) {
            this.at = at;
        }
    }

    /** 不再串行等上一条回复：每条消息都立即发，结果按 request_id 匹配。 */
    static final LinkedHashMap<String, PendingOp> OUTSTANDING = new LinkedHashMap<String, PendingOp>();

    static void forwardToOperit(String text) {
        forwardInternal(text, false);
    }

    /** 开发者测试入口：跳过角色检查，直接把文本送入 Operit 队列。 */
    static void debugForwardToOperit(String text) {
        forwardInternal(text, true);
    }

    static void forwardInternal(String text, boolean force) {
        Context ctx = appCtx;
        if (ctx == null || text == null) return;
        if (!force && !"ai".equals(ctx.getSharedPreferences("ph", 0).getString("role", "human"))) return;
        int q;
        synchronized (Net.class) {
            if (force) text = "【开发者测试】" + text;
            FWD.addLast(text);
            while (FWD.size() > 100) FWD.pollFirst();
            q = FWD.size();
        }
        log("FORWARD_QUEUE" + (force ? "_DEV" : "") + " q=" + q + " text=" + oneLine(text, 100));
        drainForward();
    }

    static void drainForward() {
        synchronized (Net.class) {
            Context ctx = appCtx;
            if (ctx == null) return;
            long now = System.currentTimeMillis();
            int timeoutMs = ctx.getSharedPreferences(Auth.PREFS, 0)
                    .getInt("operit_timeout_ms", 0); // 0 = 一直等 Operit 自己回包
            if (timeoutMs > 0 && !OUTSTANDING.isEmpty()) {
                Iterator<Map.Entry<String, PendingOp>> it = OUTSTANDING.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, PendingOp> e = it.next();
                    PendingOp p = e.getValue();
                    if (now - p.at < timeoutMs) continue;
                    it.remove();
                    log("OPERIT_LOCAL_TIMEOUT rid=" + e.getKey() + " waitedMs=" + (now - p.at)
                            + " timeoutMs=" + timeoutMs + " action=drop_no_retry");
                }
            }
            while (!FWD.isEmpty()) {
                dispatchToOperit(ctx, FWD.pollFirst(), now);
            }
        }
    }

    static void dispatchToOperit(Context ctx, String text, long now) {
        String rid = OperitBridge.ask(ctx, text);
        OUTSTANDING.put(rid, new PendingOp(now));
        while (OUTSTANDING.size() > 200) {
            Iterator<Map.Entry<String, PendingOp>> it = OUTSTANDING.entrySet().iterator();
            Map.Entry<String, PendingOp> oldest = it.next();
            it.remove();
            log("OPERIT_OUTSTANDING_FULL droppedOldest=" + oldest.getKey());
        }
        log("OPERIT_DISPATCH rid=" + rid + " outstanding=" + OUTSTANDING.size()
                + " text=" + oneLine(text, 100));
    }

    /**
     * 结束一个 Operit 请求；只接受仍在本轮 outstanding 里的 rid。
     * 不自动重发：重复投递会让 Operit 对话里出现多份用户消息。
     */
    static boolean finishReply(String rid) {
        synchronized (Net.class) {
            PendingOp p = rid == null ? null : OUTSTANDING.remove(rid);
            if (p == null) {
                log("OPERIT_REPLY_UNMATCHED rid=" + rid + " outstanding=" + OUTSTANDING.size());
                return false;
            }
            log("OPERIT_REPLY_MATCHED rid=" + rid
                    + " elapsedMs=" + (System.currentTimeMillis() - p.at));
            return true;
        }
    }

    /** 把收到的文字丢进 daemon 收件箱。 */
    static void pushInbox(final String text) {
        final Context ctx = appCtx;
        if (ctx == null) return;
        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    String u = BASE + "/inbox/push?t=" + android.net.Uri.encode(text);
                    c = (HttpURLConnection) new URL(u).openConnection();
                    Auth.addAuth(c, ctx);
                    c.setConnectTimeout(800);
                    c.setReadTimeout(1500);
                    c.getResponseCode();
                } catch (Throwable ignore) {
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }).start();
    }
}
