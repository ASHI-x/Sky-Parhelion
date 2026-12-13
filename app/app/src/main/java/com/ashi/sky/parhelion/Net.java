package com.ashi.sky.parhelion;

import android.util.Log;

import org.java_websocket.WebSocket;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;

/**
 * 双机通道：
 *  - AI 端：开 WebSocket 服务端 + UDP 广播自己（"PH_AI:端口"）
 *  - 人类端：UDP 监听找到 AI 端后自动连上
 * 收到的文字一律塞进 daemon 的 /inbox/push，供 Operit 等 Agent 取用。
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

    static WebSocketServer srv;
    static WebSocketClient cli;
    static volatile boolean running = false;
    static Listener listener;
    static android.content.Context appCtx;

    public static void setAppContext(android.content.Context c) {
        appCtx = c.getApplicationContext();
    }

    public static boolean isRunning() {
        return running;
    }

    public static void setListener(Listener l) {
        listener = l;
    }

    static volatile long lastPeerAt = 0;
    static volatile WebSocket peer = null;
    static volatile boolean hbRunning = false;

    /** 真实连接状态：最近 7 秒内收到过对端任何数据（含心跳） */
    public static boolean isConnected() {
        return lastPeerAt > 0 && System.currentTimeMillis() - lastPeerAt < 7000;
    }

    static boolean isHb(String m) {
        return m != null && m.length() < 40 && (m.contains("\"hb\"") || m.contains("\"t\":\"ping\""));
    }

    static void startHeartbeat() {
        if (hbRunning) return;
        hbRunning = true;
        Thread t = new Thread(() -> {
            while (hbRunning) {
                try {
                    WebSocket c = peer;
                    if (c != null && c.isOpen()) c.send("{\"t\":\"hb\"}");
                    Thread.sleep(2000);
                } catch (Throwable ignore) {
                    try {
                        Thread.sleep(1500);
                    } catch (Exception e2) {
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static void state(String s) {
        Log.i(TAG, s);
        if (listener != null) listener.onState(s);
    }

    /** AI 端 */
    public static void startAI() {
        stop();
        running = true;
        try {
            srv = new WebSocketServer(new InetSocketAddress(WS_PORT)) {
                @Override
                public void onOpen(WebSocket conn, ClientHandshake h) {
                    peer = conn;
                    lastPeerAt = System.currentTimeMillis();
                    startHeartbeat();
                    state("人类端已接入: " + conn.getRemoteSocketAddress());
                }

                @Override
                public void onClose(WebSocket conn, int code, String reason, boolean remote) {
                    if (peer == conn) {
                        peer = null;
                        lastPeerAt = 0;
                    }
                    state("连接断开: " + reason);
                }

                @Override
                public void onMessage(WebSocket conn, String message) {
                    lastPeerAt = System.currentTimeMillis();
                    if (isHb(message)) return;
                    Log.i(TAG, "recv: " + message);
                    pushInbox(message);
                    forwardToOperit(message);
                    if (listener != null) listener.onMsg(message);
                }

                @Override
                public void onError(WebSocket conn, Exception ex) {
                    state("WS 错误: " + ex);
                }

                @Override
                public void onStart() {
                    state("AI 端已启动，端口 " + WS_PORT);
                }
            };
            srv.setReuseAddr(true);
            srv.start();
            broadcastLoop();
        } catch (Throwable t) {
            state("启动失败: " + t);
            running = false;
        }
    }

    /** 人类端 */
    public static void startHuman(final String manualIp) {
        stop();
        running = true;
        if (manualIp != null && !manualIp.trim().isEmpty()) {
            connect(manualIp.trim());
            return;
        }
        state("正在局域网内查找 AI 端…");
        new Thread(() -> {
            DatagramSocket s = null;
            try {
                s = new DatagramSocket(null);
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(UDP_PORT));
                byte[] buf = new byte[256];
                while (running) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    s.receive(p);
                    String body = new String(p.getData(), 0, p.getLength()).trim();
                    if (!body.startsWith("PH_AI")) continue;
                    String ip = p.getAddress().getHostAddress();
                    if (cli != null && cli.isOpen()) continue;
                    state("发现 AI 端 " + ip);
                    connect(ip);
                }
            } catch (Throwable t) {
                state("发现失败: " + t);
            } finally {
                if (s != null) s.close();
            }
        }).start();
    }

    static void connect(final String ip) {
        try {
            if (cli != null) {
                try {
                    cli.close();
                } catch (Throwable ignore) {
                }
            }
            state("连接 ws://" + ip + ":" + WS_PORT);
            cli = new WebSocketClient(URI.create("ws://" + ip + ":" + WS_PORT)) {
                @Override
                public void onOpen(org.java_websocket.handshake.ServerHandshake h) {
                    peer = (WebSocket) this;
                    lastPeerAt = System.currentTimeMillis();
                    startHeartbeat();
                    state("已连接 " + ip);
                }

                @Override
                public void onMessage(String message) {
                    lastPeerAt = System.currentTimeMillis();
                    if (isHb(message)) return;
                    Log.i(TAG, "recv: " + message);
                    pushInbox(message);
                    if (listener != null) listener.onMsg(message);
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    lastPeerAt = 0;
                    peer = null;
                    state("断开: " + reason);
                }

                @Override
                public void onError(Exception ex) {
                    state("WS 错误: " + ex);
                }
            };
            cli.connect();
        } catch (Throwable t) {
            state("连接失败: " + t);
        }
    }

    /** 人类端发送一句话 */
    public static boolean send(String text) {
        try {
            if (cli != null && cli.isOpen()) {
                cli.send(text);
                return true;
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    public static void stop() {
        running = false;
        hbRunning = false;
        lastPeerAt = 0;
        peer = null;
        try {
            if (cli != null) cli.close();
        } catch (Throwable ignore) {
        }
        try {
            if (srv != null) srv.stop();
        } catch (Throwable ignore) {
        }
        cli = null;
        srv = null;
        state("已停止");
    }

/** 只在 AI 端把消息转给 Operit，让它在固定窗口里生成回复 */
    static String lastFwd = null;
    static long lastFwdAt = 0;

    static final java.util.ArrayDeque<String> FWD = new java.util.ArrayDeque<String>();
    static volatile String pendingRid = null;
    static volatile long pendingAt = 0;

    static void forwardToOperit(String text) {
        if (appCtx == null) return;
        if (!"ai".equals(appCtx.getSharedPreferences("ph", 0).getString("role", "human"))) return;
        if (text == null) return;
        synchronized (Net.class) {
            long now = System.currentTimeMillis();
            if (text.equals(lastFwd) && now - lastFwdAt < 4000) return;
            lastFwd = text;
            lastFwdAt = now;
            FWD.addLast(text);
        }
        drainForward();
    }

    static void drainForward() {
        synchronized (Net.class) {
            if (appCtx == null) return;
            long now = System.currentTimeMillis();
            if (pendingRid != null) {
                if (now - pendingAt < 45000) return;
                pendingRid = null;
            }
            if (FWD.isEmpty()) return;
            String t = FWD.pollFirst();
            String rid = OperitBridge.ask(appCtx, t);
            pendingRid = rid;
            pendingAt = System.currentTimeMillis();
        }
    }

    static void onReply(String rid) {
        synchronized (Net.class) {
            if (rid == null || !rid.equals(pendingRid)) return;
            pendingRid = null;
        }
        drainForward();
    }

    /** 把收到的文字丢进 daemon 收件箱，供 Operit 等 Agent 取 */
    static void pushInbox(String text) {
        new Thread(() -> {
            try {
                String u = BASE + "/inbox/push?t=" + android.net.Uri.encode(text);
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
                c.setConnectTimeout(800);
                c.setReadTimeout(1500);
                c.getResponseCode();
                c.disconnect();
            } catch (Throwable ignore) {
            }
        }).start();
    }

    // UDP 广播自己（AI 端）
    static void broadcastLoop() {
        new Thread(() -> {
            while (running) {
                try {
                    DatagramSocket s = new DatagramSocket();
                    s.setBroadcast(true);
                    byte[] b = ("PH_AI:" + WS_PORT).getBytes();
                    s.send(new DatagramPacket(b, b.length,
                            InetAddress.getByName("255.255.255.255"), UDP_PORT));
                    s.close();
                } catch (Throwable ignore) {
                }
                try {
                    Thread.sleep(2000);
                } catch (Exception ignore) {
                }
            }
        }).start();
    }
}