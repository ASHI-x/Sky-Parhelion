package com.ashi.sky.parhelion;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 悬浮条：挂载键盘 / 切换输入法 / 发送，另有收起与关闭。
 * 收起后变成一个小圆点，位置与展开时同一个中心点，不会再跳。
 */
public class FloatService extends Service {

    static final String BASE = "http://127.0.0.1:47100";

    WindowManager wm;
    LinearLayout panel;
    TextView btnKb, btnDot;
    WindowManager.LayoutParams lp;

    View mini;
    WindowManager.LayoutParams miniLp;
    int centerX = -1;
    int lastY = 260;
    int lastH = 0;

    final Handler ui = new Handler(Looper.getMainLooper());
    Runnable ticker;
    volatile boolean destroyed = false;

    @Override
    public void onCreate() {
        super.onCreate();
        wm = getSystemService(WindowManager.class);
        buildPanel();
        panel.post(() -> {
            centerX = lp.x + Math.max(0, panel.getWidth() / 2);
            ticker = new Runnable() {
                public void run() {
                    refresh();
                    ui.postDelayed(this, 2500);
                }
            };
            ui.postDelayed(ticker, 800);
        });
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (ticker != null) ui.removeCallbacks(ticker);
        try {
            if (panel != null) wm.removeView(panel);
        } catch (Throwable ignore) {
        }
        try {
            if (mini != null) wm.removeView(mini);
        } catch (Throwable ignore) {
        }
        panel = null;
        mini = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    // ================= 构建 =================
    void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xCC141A20);
        g.setCornerRadius(dp(18));
        panel.setBackground(g);
        panel.setPadding(dp(6), dp(4), dp(4), dp(4));

        TextView title = new TextView(this);
        title.setText("Parhelion");
        title.setTextSize(11);
        title.setTextColor(0xFFEAF2F8);
        title.setPadding(dp(6), 0, dp(6), 0);
        title.setOnTouchListener(new DragTouch());
        panel.addView(title);

        btnDot = new TextView(this);
        btnDot.setText("\u25cf");
        btnDot.setTextSize(9);
        btnDot.setTextColor(0xFF6B7A88);
        btnDot.setPadding(0, 0, dp(4), 0);
        panel.addView(btnDot);

        btnKb = mkBtn("\u952e\u76d8", v -> toggleKb());
        panel.addView(btnKb);
        panel.addView(mkBtn("\u5207\u6362", v -> switchIme()));
        panel.addView(mkBtn("\u53d1\u9001", v -> sendGrab()));
        panel.addView(mkBtn("\u6536\u8d77", v -> collapse()));
        panel.addView(mkBtn("\u5173\u95ed", v -> stopSelf()));

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 40;
        lp.y = lastY;
        try {
            wm.addView(panel, lp);
        } catch (Throwable t) {
            Toast.makeText(this, "悬浮窗失败: " + t, Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    TextView mkBtn(String txt, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(txt);
        b.setTextSize(12);
        b.setTextColor(0xFFEAF2F8);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x1AFFFFFF);
        g.setCornerRadius(dp(12));
        b.setBackground(g);
        b.setOnClickListener(l);
        b.setPadding(dp(9), 0, dp(9), 0);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28));
        p.setMargins(dp(2), 0, dp(2), 0);
        b.setLayoutParams(p);
        return b;
    }

    int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    // ================= 拖动 =================
    class DragTouch implements View.OnTouchListener {
        float downX, downY;
        int sx, sy;
        boolean drag;
        long downAt;

        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    sx = lp.x;
                    sy = lp.y;
                    drag = false;
                    downAt = SystemClock.uptimeMillis();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getRawX() - downX) > dp(8) || Math.abs(e.getRawY() - downY) > dp(8)) drag = true;
                    if (!drag) return true;
                    moveTo(sx + (int) (e.getRawX() - downX), sy + (int) (e.getRawY() - downY));
                    return true;
                case MotionEvent.ACTION_UP:
                    if (drag) {
                        centerX = lp.x + (panel.getWidth() > 0 ? panel.getWidth() / 2 : 0);
                        lastY = lp.y;
                    } else if (SystemClock.uptimeMillis() - downAt >= 500) {
                        collapse();
                    }
                    return true;
            }
            return false;
        }
    }

    void moveTo(int x, int y) {
        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        try {
            wm.getDefaultDisplay().getMetrics(dm);
        } catch (Throwable ignore) {
        }
        int w = panel != null && panel.getWidth() > 0 ? panel.getWidth() : dm.widthPixels / 3;
        int h = panel != null && panel.getHeight() > 0 ? panel.getHeight() : dp(40);
        lp.x = Math.max(0, Math.min(Math.max(0, dm.widthPixels - w), x));
        lp.y = Math.max(0, Math.min(Math.max(0, dm.heightPixels - h), y));
        try {
            wm.updateViewLayout(panel, lp);
        } catch (Throwable ignore) {
        }
    }

    // ================= 收起 / 展开 =================
    void collapse() {
        if (mini != null) return;
        int pw = panel.getWidth() > 0 ? panel.getWidth() : dp(120);
        int ph2 = panel.getHeight() > 0 ? panel.getHeight() : dp(36);
        centerX = lp.x + pw / 2;
        lastY = lp.y;
        lastH = ph2;
        try {
            wm.removeView(panel);
        } catch (Throwable ignore) {
        }
        ImageView miniView = new ImageView(this);
        miniView.setImageResource(R.drawable.ic_float_mini);
        miniView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        miniView.setOnClickListener(v -> expand());
        miniView.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy;
            int sx, sy;
            boolean drag;

            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        dx = e.getRawX();
                        dy = e.getRawY();
                        sx = miniLp.x;
                        sy = miniLp.y;
                        drag = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getRawX() - dx) > dp(8) || Math.abs(e.getRawY() - dy) > dp(8)) drag = true;
                        if (!drag) return true;
                        int size = dp(96);
                        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                        miniLp.x = Math.max(0, Math.min(Math.max(0, dm.widthPixels - size),
                                sx + (int) (e.getRawX() - dx)));
                        miniLp.y = Math.max(0, Math.min(Math.max(0, dm.heightPixels - size),
                                sy + (int) (e.getRawY() - dy)));
                        try {
                            wm.updateViewLayout(mini, miniLp);
                        } catch (Throwable ignore) {
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (drag) {
                            centerX = miniLp.x + dp(48);
                            lastY = miniLp.y;
                        } else {
                            expand();
                        }
                        return true;
                }
                return false;
            }
        });

        miniLp = new WindowManager.LayoutParams(
                dp(96), dp(96),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        miniLp.gravity = Gravity.TOP | Gravity.START;
        miniLp.x = Math.max(0, centerX - dp(48));
        miniLp.y = Math.max(0, lastY + lastH / 2 - dp(48));
        mini = miniView;
        try {
            wm.addView(mini, miniLp);
        } catch (Throwable ignore) {
            mini = null;
            try {
                wm.addView(panel, lp);
            } catch (Throwable ignore2) {
            }
        }
    }

    void expand() {
        if (mini == null) return;
        try {
            wm.removeView(mini);
        } catch (Throwable ignore) {
        }
        mini = null;
        if (panel != null) {
            try { wm.removeView(panel); } catch (Throwable ignore) { }
            lp.y = lastY;
            try {
                wm.addView(panel, lp);
            } catch (Throwable ignore) {
            }
            panel.post(() -> {
                int w = panel.getWidth() > 0 ? panel.getWidth() : dp(120);
                lp.y = lastY;
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                lp.x = Math.max(0, Math.min(Math.max(0, dm.widthPixels - w), centerX - w / 2));
                try {
                    wm.updateViewLayout(panel, lp);
                } catch (Throwable ignore) {
                }
            });
        }
    }

    // ================= 按钮行为 =================
    void toggleKb() {
        bg(() -> {
            String r = get(BASE + "/kb/toggle");
            final boolean on = r != null && r.contains("\"kb\":true");
            ui.post(() -> {
                if (destroyed) return;
                if (btnKb != null) btnKb.setTextColor(on ? 0xFF9CC7E8 : 0xFFEAF2F8);
                toast(on ? "虚拟键盘已挂载" : "虚拟键盘已卸载");
            });
        });
    }

    void switchIme() {
        bg(() -> {
            String cur = get(BASE + "/ime/current");
            boolean ours = cur != null && cur.contains("parhelion");
            String r = get(BASE + (ours ? "/ime/off" : "/ime/keep?on=1"));
            toast(r == null ? "daemon 没响应" : (ours ? "已切回你的输入法" : "已切到 Parhelion（无键盘）"));
        });
    }

    void sendGrab() {
        toast("抓取中…");
        bg(() -> {
            String r = get(BASE + "/send");
            String t = jsonStr(r, "t");
            boolean ok = r != null && r.contains("\"ok\":true");
            if (t == null || t.isEmpty()) {
                if (r == null) toast("daemon 没响应");
                else if (!ok) toast("发送失败");
                else toast("没抓到文字（框是空的 / 输入法没切上）");
                return;
            }
            if (!ok) {
                toast("发送失败，游戏里未确认送出");
                return;
            }
            boolean wasSent = Net.send(t);
            toast(wasSent ? ("已发送并转发 · " + t.length() + " 字") : ("已发送 · 通道未开"));
        });
    }

    void refresh() {
        bg(() -> {
            String r = get(BASE + "/diag");
            final boolean alive = r != null && r.contains("\"ok\":true");
            final boolean kb = r != null && r.contains("\"kb\":true");
            ui.post(() -> {
                if (destroyed) return;
                if (btnDot != null) btnDot.setTextColor(alive ? 0xFF7BC47F : 0xFF6B7A88);
                if (btnKb != null) btnKb.setTextColor(kb ? 0xFF9CC7E8 : 0xFFEAF2F8);
            });
        });
    }

    static String jsonStr(String json, String key) {
        try {
            if (json == null) return null;
            String pat = "\"" + key + "\":\"";
            int i = json.indexOf(pat);
            if (i < 0) return null;
            int st = i + pat.length();
            StringBuilder b = new StringBuilder();
            for (int k = st; k < json.length(); k++) {
                char c = json.charAt(k);
                if (c == '\\') {
                    if (k + 1 >= json.length()) break;
                    char n = json.charAt(k + 1);
                    if (n == 'n') b.append('\n');
                    else if (n == 't') b.append('\t');
                    else if (n == 'r') b.append('\r');
                    else b.append(n);
                    k++;
                    continue;
                }
                if (c == '"') break;
                b.append(c);
            }
            return b.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    void bg(Runnable r) {
        new Thread(r).start();
    }

    void toast(final String s) {
        ui.post(() -> {
            if (destroyed) return;
            try {
                Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignore) {
            }
        });
    }

    String get(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            Auth.addAuth(c, this);
            c.setConnectTimeout(1200);
            c.setReadTimeout(9000);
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
}
