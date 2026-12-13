package com.ashi.sky.parhelion;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import rikka.shizuku.Shizuku;

/**
 * 用 Shizuku 拉起内置的 daemon（app_process 跑 shell uid）。
 * daemon 的 dex 打包在 assets 里，首次运行复制到外部目录，再由 shell 拷进 /data/local/tmp。
 */
public class DaemonLauncher {

    static final String TAG = "PhDaemon";
    static final String DEX_SRC = "daemon.dex";
    static final String DEX_OUT = "/sdcard/Android/data/com.ashi.sky.parhelion/files/daemon.dex";
    static final String DEX_TMP = "/data/local/tmp/parhelion/daemon.dex";
    static final String BASE = "http://127.0.0.1:47100";

    static boolean watching = false;
    static volatile boolean launching = false;
    static volatile long lastLaunch = 0;
    static volatile int failCount = 0;

    public interface Cb {
        void onState(String s);
    }

    static Cb cb;

    public static void setCallback(Cb c) {
        cb = c;
    }

    static void state(String s) {
        Log.i(TAG, s);
        try {
            File d = new File("/sdcard/Android/data/com.ashi.sky.parhelion/files");
            d.mkdirs();
            FileOutputStream fo = new FileOutputStream(new File(d, "daemon_launcher.log"), true);
            fo.write((System.currentTimeMillis() / 1000 + " " + s + "\n").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
        if (cb != null) {
            new Handler(Looper.getMainLooper()).post(() -> cb.onState(s));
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

    /** 通过 stdin 把 dex 灌进 /data/local/tmp（不依赖任何 sdcard 路径） */
    static boolean pushDex(Context ctx) {
        try {
            Process p = exec("mkdir -p /data/local/tmp/parhelion && cat > " + DEX_TMP);
            java.io.OutputStream os = p.getOutputStream();
            InputStream in = ctx.getAssets().open(DEX_SRC);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            os.flush();
            os.close();
            in.close();
            p.waitFor();
            Process chk = exec("wc -c < " + DEX_TMP);
            java.util.Scanner sc = new java.util.Scanner(chk.getInputStream()).useDelimiter("\\A");
            long len = sc.hasNext() ? Long.parseLong(sc.next().trim()) : 0;
            chk.waitFor();
            state("已推送 daemon.dex (" + len + " 字节)");
            return len > 1000;
        } catch (Throwable t) {
            state("推送 daemon.dex 失败: " + t);
            return false;
        }
    }

    /** 13.x 里 Shizuku.newProcess 是 private，反射调 */
    static Process exec(String cmd) throws Exception {
        java.lang.reflect.Method m = Shizuku.class.getDeclaredMethod("newProcess",
                String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
    }

    /** 启动 daemon（幂等） */
    public static void start(final Context ctx) {
        long now = System.currentTimeMillis();
        if (launching || now - lastLaunch < 20000) {
            return;   // 10 秒内不重复拉起，避免实例风暴
        }
        launching = true;
        lastLaunch = now;
        try {
            startInner(ctx);
        } finally {
            launching = false;
        }
    }

    static void startInner(final Context ctx) {
        if (!shizukuReady()) {
            state("Shizuku 未运行");
            return;
        }
        if (!hasPermission()) {
            state("还没有 Shizuku 权限，请先授权");
            requestPermission();
            return;
        }
        if (alive()) {
            state("daemon 已在运行");
            watch(ctx);
            return;
        }
        if (!pushDex(ctx)) return;

        state("正在启动 daemon…");
        new Thread(() -> {
            try {
                if (alive()) { state("daemon 仍在运行，跳过重启"); return; }
                String cmd = "chmod 644 " + DEX_TMP + "; "
                        + "for p in /proc/[0-9]*; do n=${p#/proc/}; [ $n = $$ ] && continue; c=$(tr '\\0' ' ' < $p/cmdline 2>/dev/null); case $c in *parhelion_daemon*) kill -9 $n 2>/dev/null;; esac; done; "
                        + "nohup app_process -Djava.class.path=" + DEX_TMP + " /system/bin "
                        + "--nice-name=parhelion_daemon com.ashi.parhelion.daemon.Daemon --port 47100 "
                        + "> /dev/null 2>&1 &";
                Process p = exec(cmd);
                p.waitFor();
                Thread.sleep(1800);
                boolean ok = ping();
                state(ok ? "daemon 已启动" : "daemon 启动失败（看日志）");
                if (ok) watch(ctx);
            } catch (Throwable t) {
                state("启动异常: " + t);
            }
        }).start();
    }

    public static void stop() {
        new Thread(() -> {
            try {
                exec("for p in /proc/[0-9]*; do n=${p#/proc/}; [ $n = $$ ] && continue; c=$(tr '\\0' ' ' < $p/cmdline 2>/dev/null); case $c in *parhelion_daemon*) kill -9 $n 2>/dev/null;; esac; done").waitFor();
                state("daemon 已停止");
            } catch (Throwable t) {
                state("停止失败: " + t);
            }
        }).start();
    }

    /** TCP 探活：比 HTTP ping 轻，不会误判 */
    public static boolean alive() {
        java.net.Socket sk = null;
        try {
            sk = new java.net.Socket();
            sk.connect(new java.net.InetSocketAddress("127.0.0.1", 47100), 500);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try {
                if (sk != null) sk.close();
            } catch (Throwable ignore) {
            }
        }
    }

    public static boolean ping() {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + "/ping").openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(2000);
            return c.getResponseCode() == 200;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 心跳：daemon 死了或 Shizuku 掉线重连后，自动拉回来 */
    public static void watch(final Context ctx) {
        if (watching) return;
        watching = true;
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            while (watching) {
                try {
                    Thread.sleep(4000);
                    if (!shizukuReady() || !hasPermission()) continue;
                    if (alive()) {
                        failCount = 0;
                    } else if (++failCount >= 3) {
                        failCount = 0;
                        state("daemon 掉线，自动重启…");
                        start(ctx);
                    }
                } catch (Throwable ignore) {
                }
            }
        }).start();
    }

    public static void unwatch() {
        watching = false;
    }
}