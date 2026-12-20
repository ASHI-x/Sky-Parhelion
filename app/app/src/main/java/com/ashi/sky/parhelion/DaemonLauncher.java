package com.ashi.sky.parhelion;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;

import rikka.shizuku.Shizuku;

/**
 * 用 Shizuku 拉起内置的 daemon（app_process 跑 shell uid）。
 * daemon 的 dex 作为构建产物放在 assets/daemon.dex，首次运行由 shell 推进 /data/local/tmp。
 */
public class DaemonLauncher {

    static final String TAG = "PhDaemon";
    static final String DEX_SRC = "daemon.dex";
    static final String DEX_TMP = "/data/local/tmp/parhelion/daemon.dex";
    static final String LIB_TMP = "/data/local/tmp/parhelion/libphkb.so";
    static final int DAEMON_PROTO = 3;
    static final String BASE = "http://127.0.0.1:47100";
    static final String STOP_FILE =
            "/sdcard/Android/data/com.ashi.sky.parhelion/files/daemon.stop";

    static final Object LOCK = new Object();
    static volatile boolean watching = false;
    static volatile boolean launching = false;
    static volatile int failCount = 0;
    static long opSeq = 0;

    public interface Cb {
        void onState(String s);
    }

    static volatile Cb cb;

    public static void setCallback(Cb c) {
        cb = c;
    }

    static void state(String s) {
        Log.i(TAG, s);
        try {
            File d = new File("/sdcard/Android/data/com.ashi.sky.parhelion/files");
            d.mkdirs();
            File f = new File(d, "daemon_launcher.log");
            if (f.length() > 256 * 1024) {
                File old = new File(d, "daemon_launcher.log.1");
                try { old.delete(); } catch (Throwable ignore) { }
                f.renameTo(old);
            }
            FileOutputStream fo = new FileOutputStream(f, true);
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss.SSS").format(new Date());
            fo.write((ts + " " + s + "\n").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
        Cb callback = cb;
        if (callback != null) {
            new Handler(Looper.getMainLooper()).post(() -> callback.onState(s));
        }
    }

    /** Shizuku 是否就绪 */
    public static boolean shizukuReady() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasPermission() {
        try {
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void requestPermission() {
        try {
            if (!shizukuReady()) {
                state("Shizuku 没在运行，请先启动 Shizuku");
                return;
            }
            if (!hasPermission()) {
                Shizuku.requestPermission(1001);
            }
        } catch (Throwable t) {
            state("请求权限失败: " + t);
        }
    }

    static void clearStopMarker() {
        try { new File(STOP_FILE).delete(); } catch (Throwable ignore) { }
    }

    static boolean stopRequested() {
        try {
            return new File(STOP_FILE).exists();
        } catch (Throwable t) {
            return false;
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
        } catch (Throwable ignore) { }
    }

    static boolean pushDex(Context ctx) {
        return pushAsset(ctx, DEX_SRC, DEX_TMP, "daemon.dex");
    }

    static boolean pushLib(Context ctx) {
        return pushAsset(ctx, libAsset(), LIB_TMP, "libphkb.so");
    }

    /** 同 APK 带 arm64 与 x86_64 两份 JNI 库，按设备首选 ABI 选择。 */
    static String libAsset() {
        try {
            String[] abis = android.os.Build.SUPPORTED_ABIS;
            if (abis != null && abis.length > 0) {
                if (abis[0].startsWith("x86_64")) return "libphkb_x86_64.so";
                if (abis[0].startsWith("arm64")) return "libphkb_arm64.so";
            }
        } catch (Throwable ignore) {
        }
        return "libphkb_arm64.so";
    }

    /** 通过 stdin 把 asset 灌进 /data/local/tmp（不依赖任何 sdcard 路径） */
    static boolean pushAsset(Context ctx, String asset, String dest, String label) {
        try {
            Process p = exec("mkdir -p /data/local/tmp/parhelion && cat > " + dest);
            long copied = 0;
            java.io.OutputStream os = p.getOutputStream();
            InputStream in = ctx.getAssets().open(asset);
            byte[] buf = new byte[1 << 16];
            int n;
            try {
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    copied += n;
                }
                os.flush();
            } finally {
                try { os.close(); } catch (Throwable ignore) { }
                try { in.close(); } catch (Throwable ignore) { }
            }
            p.waitFor();
            if (p.exitValue() != 0) {
                state("推送 " + label + " 失败: cat exit=" + p.exitValue());
                return false;
            }
            Process chk = exec("wc -c < " + dest);
            java.util.Scanner sc = new java.util.Scanner(chk.getInputStream()).useDelimiter("\\A");
            long len = sc.hasNext() ? Long.parseLong(sc.next().trim()) : 0;
            chk.waitFor();
            state("已推送 " + label + " (" + len + "/" + copied + " 字节)");
            if (copied <= 1000 || len != copied) {
                state("推送 " + label + " 失败: 长度不一致");
                return false;
            }
            return true;
        } catch (Throwable t) {
            state("推送 " + label + " 失败: " + t);
            return false;
        }
    }

    static String assetHash(Context ctx) {
        return assetHash(ctx, DEX_SRC);
    }

    static String assetHash(Context ctx, String asset) {
        InputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = ctx.getAssets().open(asset);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignore) { }
            }
        }
    }

    /** 13.x 里 Shizuku.newProcess 是 private，反射调 */
    static Process exec(String cmd) throws Exception {
        java.lang.reflect.Method m = Shizuku.class.getDeclaredMethod("newProcess",
                String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
    }

    /** 只匹配 argv[0] 就是 parhelion_daemon 的进程，避免按子串误杀。 */
    static String killDaemonCommand() {
        return "for p in /proc/[0-9]*; do n=${p#/proc/}; [ \"$n\" = \"$$\" ] && continue; "
                + "c=$(tr '\\0' ' ' < $p/cmdline 2>/dev/null); "
                + "case \"$c\" in \"parhelion_daemon \"*) kill -9 \"$n\" 2>/dev/null;; esac; done; ";
    }

    /** 启动 daemon（所有阻塞工作和 Shizuku 调用都放到后台线程）。 */
    public static void start(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        final long seq;
        synchronized (LOCK) {
            if (launching) return;
            launching = true;
            seq = ++opSeq;
            clearStopMarker();
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    synchronized (LOCK) {
                        if (seq != opSeq) return;
                        startInnerBlocking(app, seq);
                    }
                } catch (Throwable e) {
                    state("启动异常: " + e);
                } finally {
                    synchronized (LOCK) {
                        if (seq == opSeq) launching = false;
                    }
                    if (seq == opSeq) watch(app);
                }
            }
        }, "PhDaemon-start");
        t.setDaemon(true);
        t.start();
    }

    static void startInnerBlocking(Context ctx, long seq) {
        if (seq != opSeq) return;
        if (!shizukuReady()) {
            state("Shizuku 未运行");
            return;
        }
        if (!hasPermission()) {
            state("还没有 Shizuku 权限，请先授权");
            requestPermission();
            return;
        }
        if (ping(ctx)) {
            state("daemon 已在运行");
            return;
        }
        // 旧版本 daemon / 卡死的 daemon 可能仍占着 DEX_TMP，先结束它再覆盖文件。
        try {
            Process old = exec(killDaemonCommand());
            old.waitFor();
        } catch (Throwable t) {
            state("停止旧 daemon 失败: " + t);
            return;
        }
        if (!pushDex(ctx)) return;
        if (!pushLib(ctx)) return;

        state("正在启动 daemon…");
        String cmd = killDaemonCommand() + "chmod 644 " + DEX_TMP + "; chmod 755 " + LIB_TMP + "; "
                + "nohup app_process -Djava.class.path=" + DEX_TMP + " /system/bin "
                + "--nice-name=parhelion_daemon com.ashi.parhelion.daemon.Daemon --port 47100 "
                + "> /dev/null 2>&1 &";
        try {
            Process p = exec(cmd);
            p.waitFor();
            boolean ok = false;
            for (int i = 0; i < 8; i++) {
                if (seq != opSeq) return;
                Thread.sleep(500);
                if (ping(ctx)) {
                    ok = true;
                    break;
                }
            }
            state(ok ? "daemon 已启动" : "daemon 启动失败（看日志）");
        } catch (Throwable t) {
            state("启动异常: " + t);
        }
    }

    public static void stop() {
        final long seq;
        synchronized (LOCK) {
            seq = ++opSeq;
            launching = false;
            watching = false;
        }
        writeStopMarker();
        new Thread(new Runnable() {
            public void run() {
                try {
                    synchronized (LOCK) {
                        if (seq != opSeq) return;
                        exec(killDaemonCommand()).waitFor();
                    }
                    state("daemon 已停止");
                } catch (Throwable t) {
                    state("停止失败: " + t);
                }
            }
        }, "PhDaemon-stop").start();
    }

    public static boolean ping(Context ctx) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + "/ping").openConnection();
            Auth.addAuth(c, ctx);
            c.setConnectTimeout(1500);
            c.setReadTimeout(2000);
            if (c.getResponseCode() != 200) return false;
            InputStream in = c.getInputStream();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, "UTF-8"));
            String line = br.readLine();
            br.close();
            if (line == null || !line.contains("\"ok\":true")) return false;
            if (!line.contains("\"proto\":" + DAEMON_PROTO)) return false;
            String hash = assetHash(ctx);
            String libHash = assetHash(ctx, libAsset());
            return !hash.isEmpty() && !libHash.isEmpty()
                    && line.contains("\"dex\":\"" + hash + "\"")
                    && line.contains("\"lib\":\"" + libHash + "\"");
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 心跳：daemon 死了或 Shizuku 掉线重连后，自动拉回来；手动停止后不再拉起。 */
    public static void watch(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        synchronized (LOCK) {
            if (watching) return;
            if (stopRequested()) return;
            watching = true;
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (watching) {
                    try {
                        Thread.sleep(4000);
                        if (!watching) break;
                        if (stopRequested()) {
                            synchronized (LOCK) {
                                watching = false;
                            }
                            break;
                        }
                        if (!shizukuReady() || !hasPermission()) continue;
                        if (ping(app)) {
                            failCount = 0;
                        } else {
                            failCount++;
                            if (failCount >= 3) {
                                failCount = 0;
                                state("daemon 掉线，自动重启…");
                                start(app);
                            }
                        }
                    } catch (Throwable ignore) {
                    }
                }
            }
        }, "PhDaemon-watch");
        t.setDaemon(true);
        t.start();
    }
}
