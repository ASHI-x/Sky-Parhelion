package com.ashi.sky.parhelion;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.FileOutputStream;

public class MainActivity extends Activity {

    // ---------- palette ----------
    static final int BEIGE = 0xFFF9F6F0;
    static final int CARD = 0xFFFDFCF9;
    static final int INK = 0xFF2B2B2B;
    static final int MUTED = 0xFF8B8B84;
    static final int LINE = 0xFFE6E1D7;
    static final int BLUE = 0xFF9CC7E8;
    static final int PINK = 0xFFF0A9BC;

    FrameLayout root, contentHolder, ecgCard;
    ScrollView scroll;
    LinearLayout pageWrap, sidebar;
    View mask;
    boolean open = false;
    int wClosed, wOpen;

    Ecg ecgMain;
    TextView status, log, stickyState, stickyIp;
    LinearLayout pKeys, pFloat, pKb, pLog, pPrompt, pAbout;

    Button btnStart, btnRole;
    final java.util.ArrayList<View> itemRows = new java.util.ArrayList<View>();
    volatile boolean connOk = false;
    String daemonState = "检查中…";
    TextView dhInfo;
    TextView devReport;
    EditText ipBox, chatIdBox, groupBox, authBox, promptBox, spPcBox;
    CheckBox spKeepQChk;
    CheckBox spStripChk;
    StringBuilder history = new StringBuilder();
    TextView promptPreview;
    int pingSeq = 0;
    android.os.Handler pollHandler;
    Runnable pollTask;
    Net.Listener netListener;
    DaemonLauncher.Cb daemonCb;
    rikka.shizuku.Shizuku.OnRequestPermissionResultListener permListener;

    int pageIndex = 0;
    final String[] MENU = {"连接", "悬浮窗", "快捷键", "提示词", "日志", "关于", "开发"};

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUI();
        writeAuthFile(Auth.getKey(this));
        Net.setAppContext(this);
        netListener = new Net.Listener() {
            public void onMsg(final String s2) {
                runOnUiThread(() -> append("\u2190 " + s2));
            }

            public void onState(final String s2) {
                final boolean ok = s2 != null && (s2.contains("\u5df2\u8fde\u63a5") || s2.contains("\u5df2\u63a5\u5165"));
                final boolean dead = s2 != null && (s2.contains("\u65ad\u5f00") || s2.contains("\u5931\u8d25") || s2.contains("\u5df2\u505c\u6b62"));
                runOnUiThread(() -> {
                    if (ok) connOk = true;
                    if (dead) connOk = false;
                    append("\u901a\u9053\uff1a" + s2);
                    updateStatus();
                });
            }
        };
        Net.setListener(netListener);
        daemonCb = s -> append(s);
        DaemonLauncher.setCallback(daemonCb);
        try {
            permListener = (code, grant) -> {
                if (grant == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    DaemonLauncher.start(this);
                } else if (status != null) {
                    status.setText("Shizuku 权限被拒绝");
                }
            };
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(permListener);
        } catch (Throwable ignore) {
        }
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2002);
        }
        if (getSharedPreferences("ph", MODE_PRIVATE).getBoolean("net_wanted", false)) {
            if (!Net.isRunning()) {
                if ("human".equals(role())) Net.startHuman(ipOrEmpty());
                else Net.startAI();
            }
            try {
                startForegroundService(new Intent(this, CoreService.class));
            } catch (Throwable ignore) {
            }
        }
        // 用户明确“关闭 DM”或 /stop 后，重新进入页面也不自动把它拉起来。
        if (!DaemonLauncher.stopRequested()) {
            DaemonLauncher.start(this);
        }
        pushKeep(role());
        showPage(0);
        pollHandler = new android.os.Handler(getMainLooper());
        pollTask = new Runnable() {
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                updateStatus();
                pollHandler.postDelayed(this, 2000);
            }
        };
        pollHandler.postDelayed(pollTask, 2000);
    }

    // ================= UI skeleton =================
    void buildUI() {
        int sw = getResources().getDisplayMetrics().widthPixels;
        wClosed = Math.round(sw * 0.15f);
        wOpen = Math.round(sw * 0.45f);

        root = new FrameLayout(this);
        root.setBackgroundColor(BEIGE);

        contentHolder = new FrameLayout(this);
        scroll = new ScrollView(this);
        pageWrap = new LinearLayout(this);
        pageWrap.setOrientation(LinearLayout.VERTICAL);
        pageWrap.setPadding(wClosed + dp(10), dp(10), dp(14), dp(90));
        scroll.addView(pageWrap, new ViewGroup.LayoutParams(-1, -2));
        scroll.setFillViewport(false);
        contentHolder.addView(scroll, new ViewGroup.LayoutParams(-1, -1));

        root.addView(contentHolder, new FrameLayout.LayoutParams(-1, -1));

        // dim mask
        mask = new View(this);
        mask.setBackgroundColor(0x66000000);
        mask.setVisibility(View.GONE);
        mask.setOnClickListener(v -> closeSide());
        root.addView(mask, new FrameLayout.LayoutParams(-1, -1));

        // sidebar
        sidebar = new Sidebar(this);
        sidebar.setOrientation(LinearLayout.VERTICAL);
        sidebar.setBackgroundColor(0xFFF3EFE6);
        sidebar.setElevation(dp(8));
        sidebar.setPadding(0, dp(24), 0, 0);
        ((Sidebar) sidebar).setDragListener((dx, up) -> {
            if (up) {
                if (dx > dp(24)) openSide();
                else closeSide();
            } else {
                float frac = Math.max(0f, Math.min(1f, dx / (float) (wOpen - wClosed)));
                if (open) frac = 1f - frac;
                mask.setVisibility(View.VISIBLE);
                mask.setAlpha(frac * 0.6f);
            }
        });
        FrameLayout.LayoutParams sbp = new FrameLayout.LayoutParams(wClosed, -1);
        sbp.gravity = Gravity.START;
        root.addView(sidebar, sbp);

        for (int i = 0; i < MENU.length; i++) {
            sidebar.addView(sideItem(i));
        }
        View spacer = new View(this);
        sidebar.addView(spacer, new LinearLayout.LayoutParams(-1, 0, 1f));
        TextView hint = new TextView(this);
        hint.setText("‹");
        hint.setTextSize(10);
        hint.setTextColor(MUTED);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(8), 0, dp(16));
        sidebar.addView(hint);

        // drag to open / close
        sidebar.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startW;
            boolean dragged;

            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startW = open ? wOpen : wClosed;
                        dragged = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - downX;
                        if (Math.abs(dx) > dp(6)) dragged = true;
                        if (dragged) {
                            int w = (int) Math.max(wClosed, Math.min(wOpen, startW + dx));
                            ViewGroup.LayoutParams lp = sidebar.getLayoutParams();
                            lp.width = w;
                            sidebar.setLayoutParams(lp);
                            mask.setVisibility(View.VISIBLE);
                            mask.setAlpha((w - wClosed) / (float) (wOpen - wClosed) * 0.6f);
                        }
                        return dragged;
                    case MotionEvent.ACTION_UP:
                        if (dragged) {
                            int w = sidebar.getLayoutParams().width;
                            if (w > (wClosed + wOpen) / 2) openSide();
                            else closeSide();
                            return true;
                        }
                        return false;
                }
                return false;
            }
        });

        setContentView(root);
        applyDevVisibility();
    }

    boolean devMode() {
        return getSharedPreferences("ph", MODE_PRIVATE).getBoolean("dev_mode", false);
    }

    void applyDevVisibility() {
        if (itemRows.size() > 6) {
            itemRows.get(6).setVisibility(devMode() ? View.VISIBLE : View.GONE);
        }
    }

    void setDevMode(boolean on) {
        getSharedPreferences("ph", MODE_PRIVATE).edit().putBoolean("dev_mode", on).apply();
        applyDevVisibility();
        if (!on && pageIndex == 6) showPage(4);
    }

    int navIcon(int i) {
        switch (i) {
            case 0: return R.drawable.ic_nav_connect;
            case 1: return R.drawable.ic_nav_float;
            case 2: return R.drawable.ic_nav_keys;
            case 3: return R.drawable.ic_nav_prompt;
            case 4: return R.drawable.ic_nav_log;
            case 5: return R.drawable.ic_nav_about;
            case 6: return R.drawable.ic_nav_kb;
            default: return R.drawable.ic_nav_about;
        }
    }

    View sideItem(final int index) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padL = Math.max(dp(6), (wClosed - dp(30)) / 2);
        row.setPadding(padL, dp(10), dp(10), dp(10));

        android.widget.ImageView icon = new android.widget.ImageView(this);
        icon.setImageResource(navIcon(index));
        icon.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        icon.setBackground(null);
        int s = dp(30);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(s, s);
        ilp.gravity = Gravity.CENTER_VERTICAL;
        row.addView(icon, ilp);

        TextView label = new TextView(this);
        label.setText(MENU[index]);
        label.setTextSize(13);
        label.setTextColor(INK);
        label.setPadding(dp(10), 0, 0, 0);
        label.setAlpha(0f);
        row.addView(label);

        row.setOnClickListener(v -> {
            showPage(index);
            closeSide();
        });
        row.setTag(index);
        itemRows.add(row);
        return row;
    }

    void openSide() {
        open = true;
        animateSidebar(wClosed, wOpen);
        mask.setVisibility(View.VISIBLE);
        mask.animate().alpha(0.6f).setDuration(220).start();
        for (int i = 0; i < sidebar.getChildCount(); i++) {
            View c = sidebar.getChildAt(i);
            if (c instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) c;
                if (row.getChildCount() > 1) row.getChildAt(1).animate().alpha(1f).setDuration(220).start();
            }
        }
    }

    void closeSide() {
        open = false;
        animateSidebar(sidebar.getLayoutParams().width, wClosed);
        mask.animate().alpha(0f).setDuration(180).withEndAction(() -> mask.setVisibility(View.GONE)).start();
        for (int i = 0; i < sidebar.getChildCount(); i++) {
            View c = sidebar.getChildAt(i);
            if (c instanceof LinearLayout) {
                LinearLayout row = (LinearLayout) c;
                if (row.getChildCount() > 1) row.getChildAt(1).animate().alpha(0f).setDuration(150).start();
            }
        }
    }

    void animateSidebar(int from, int to) {
        ValueAnimator va = ValueAnimator.ofInt(from, to);
        va.setDuration(240);
        va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(a -> {
            ViewGroup.LayoutParams lp = sidebar.getLayoutParams();
            lp.width = (int) a.getAnimatedValue();
            sidebar.setLayoutParams(lp);
        });
        va.start();
    }

    void updateSideSelection() {
        for (int i = 0; i < itemRows.size(); i++) {
            View row = itemRows.get(i);
            boolean sel = i == pageIndex;
            if (sel) {
                GradientDrawable g = new GradientDrawable();
                g.setColor(0xFFE9E2D4);
                g.setCornerRadius(dp(14));
                row.setBackground(g);
            } else {
                row.setBackground(null);
            }
            row.setElevation(0f);
        }
    }

    void pickRole() {
        final String[] names = {"Human", "AI"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("角色")
                .setItems(names, (d, which) -> setRole(which == 0 ? "human" : "ai"))
                .show();
    }

    // ================= pages =================
    void showPage(int index) {
        if (index == 6 && !devMode()) index = 4;
        pageIndex = index;
        updateSideSelection();
        pageWrap.removeAllViews();
        scroll.scrollTo(0, 0);
        View v;
        switch (index) {
            case 0: v = buildConnect(); break;
            case 1: v = buildFloat(); break;
            case 2: v = buildKeys(); break;
            case 3: v = buildPrompt(); break;
            case 4: v = buildLog(); break;
            case 5: v = buildAbout(); break;
            case 6: v = buildDeveloper(); break;
            default: v = buildAbout(); break;
        }
        pageWrap.addView(v);
    }

    TextView titleBig(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(27);
        v.setTypeface(android.graphics.Typeface.create("serif", android.graphics.Typeface.ITALIC));
        v.setTextColor(INK);
        v.setPadding(0, dp(2), 0, dp(6));
        return v;
    }

    TextView title(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(20);
        v.setTextColor(INK);
        v.setPadding(0, dp(6), 0, dp(10));
        return v;
    }

    View card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(18));
        g.setStroke(dp(1), LINE);
        c.setBackground(g);
        c.setPadding(dp(14), dp(12), dp(14), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(10));
        c.setLayoutParams(lp);
        return c;
    }

    // ---------- connect ----------
    TextView runDaemon, runIme, runIp;
    LinearLayout foldBox;

    TextView line(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(12);
        v.setTextColor(MUTED);
        v.setPadding(0, dp(2), 0, dp(2));
        return v;
    }

    Button small(String t, View.OnClickListener l) {
        Button b2 = new Button(this);
        b2.setText(t);
        b2.setTextSize(10);
        b2.setAllCaps(false);
        b2.setMinWidth(0);
        b2.setMinimumWidth(0);
        b2.setPadding(0, 0, 0, 0);
        b2.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        b2.setTextColor(INK);
        b2.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        lp.setMargins(0, 0, dp(6), 0);
        b2.setLayoutParams(lp);
        return b2;
    }

    View fold(String name, LinearLayout body) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.setMargins(0, dp(6), 0, dp(10));
        box.setLayoutParams(blp);
        final TextView h = new TextView(this);
        h.setText("\u25b8 " + name);
        h.setTextSize(15);
        h.setTextColor(INK);
        h.setPadding(dp(2), dp(10), 0, dp(10));
        body.setVisibility(View.GONE);
        h.setOnClickListener(v -> {
            boolean show = body.getVisibility() != View.VISIBLE;
            body.setVisibility(show ? View.VISIBLE : View.GONE);
            h.setText((show ? "\u25be " : "\u25b8 ") + name);
        });
        box.addView(h);
        box.addView(body);
        return box;
    }

    View buildConnect() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        headRow.addView(titleBig("Parhelion"), new LinearLayout.LayoutParams(0, -2, 1f));
        btnRole = new Button(this);
        btnRole.setTextSize(11);
        btnRole.setAllCaps(false);
        btnRole.setMinWidth(0);
        btnRole.setPadding(dp(10), 0, dp(10), 0);
        btnRole.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        btnRole.setTextColor(INK);
        btnRole.setOnClickListener(v -> pickRole());
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, dp(32));
        headRow.addView(btnRole, rlp);
        col.addView(headRow);

        ecgCard = new FrameLayout(this);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(dp(18));
        g.setStroke(dp(1), LINE);
        ecgCard.setBackground(g);
        ecgCard.setPadding(dp(14), dp(12), dp(14), dp(8));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, dp(118));
        clp.setMargins(0, 0, 0, dp(10));
        ecgCard.setLayoutParams(clp);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        status = new TextView(this);
        status.setText("未连接");
        status.setTextSize(13);
        status.setTextColor(INK);
        head.addView(status, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView ip = new TextView(this);
        ip.setText("本地 daemon 47100");
        ip.setTextSize(10);
        ip.setTextColor(MUTED);
        head.addView(ip);
        head.setTag("ip");
        ecgMain = new Ecg(this);
        FrameLayout.LayoutParams ep = new FrameLayout.LayoutParams(-1, dp(56));
        ep.topMargin = dp(26);
        ecgCard.addView(ecgMain, ep);
        ecgCard.addView(head, new FrameLayout.LayoutParams(-1, -2));
        dhInfo = new TextView(this);
        dhInfo.setTextSize(12);
        dhInfo.setTextColor(MUTED);
        dhInfo.setLineSpacing(dp(3), 1f);
        dhInfo.setText("\u2014");
        dhInfo.setVisibility(View.GONE);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(-1, -2);
        dlp.topMargin = dp(58);
        ecgCard.addView(dhInfo, dlp);
        TextView tip = new TextView(this);
        tip.setText("\u25be 下拉展开  ·  双击收起");
        tip.setTextSize(10);
        tip.setTextColor(MUTED);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-1, -2);
        tlp.gravity = Gravity.BOTTOM;
        ecgCard.addView(tip, tlp);
        GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                scroll.smoothScrollTo(0, 0);
                collapseEcg();
                return true;
            }
        });
        ecgCard.setOnTouchListener(new View.OnTouchListener() {
            float dy;
            int startH;
            boolean drag;

            public boolean onTouch(View v, MotionEvent e) {
                gd.onTouchEvent(e);
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        dy = e.getRawY();
                        startH = v.getLayoutParams().height;
                        drag = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float d = e.getRawY() - dy;
                        if (Math.abs(d) > dp(8)) drag = true;
                        if (drag) {
                            int h = (int) Math.max(dp(118), Math.min(dp(260), startH + d));
                            v.getLayoutParams().height = h;
                            v.requestLayout();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (drag) {
                            if (v.getLayoutParams().height > dp(180)) expandEcg();
                            else collapseEcg();
                            return true;
                        }
                        return false;
                }
                return false;
            }
        });
        col.addView(ecgCard);

        LinearLayout st = (LinearLayout) card();
        TextView stt = new TextView(this);
        stt.setText("运行状态");
        stt.setTextSize(14);
        stt.setTextColor(INK);
        stt.setPadding(0, 0, 0, dp(6));
        st.addView(stt);
        if (dhInfo != null) dhInfo.setVisibility(View.GONE);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        btnStart = small(Net.isRunning() ? "停止通道" : "启动通道", v -> toggleNet());
        row2.addView(btnStart);
        row2.addView(small("启动 DM", v -> {
            append("请求启动 daemon…");
            DaemonLauncher.start(this);
            bg(() -> {
                try { Thread.sleep(2600); } catch (Throwable ignore) { }
                runOnUiThread(() -> updateStatus());
            });
        }));
        row2.addView(small("修改 IP", v -> {
            if (foldBox != null) {
                if (foldBox.getParent() instanceof LinearLayout) {
                    LinearLayout box = (LinearLayout) foldBox.getParent();
                    if (foldBox.getVisibility() != View.VISIBLE && box.getChildCount() > 0) {
                        box.getChildAt(0).performClick();
                    }
                }
            }
            ipBox.requestFocus();
        }));
        row2.addView(small("关闭 DM", v -> {
            DaemonLauncher.stop();
            daemonState = "已停止";
            append("已请求关闭 daemon");
            updateStatus();
        }));
        row2.addView(small("抓取发送", v -> grabClipSend()));
        row2.addView(small("刷新", v -> updateStatus()));
        st.addView(row2);
        col.addView(st);

        LinearLayout setBody = new LinearLayout(this);
        setBody.setOrientation(LinearLayout.VERTICAL);
        setBody.setBackground(null);
        ipBox = new EditText(this);
        ipBox.setHint("AI端 IP（留空=自动搜索）");
        ipBox.setTextSize(13);
        ipBox.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("ip", ""));
        setBody.addView(ipBox);
        chatIdBox = new EditText(this);
        chatIdBox.setHint("固定窗口 chat_id（AI端用，留空按分组）");
        chatIdBox.setTextSize(13);
        chatIdBox.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("op_chat_id", ""));
        setBody.addView(chatIdBox);
        groupBox = new EditText(this);
        groupBox.setHint("分组 group（例：sky）");
        groupBox.setTextSize(13);
        groupBox.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("op_group", "sky"));
        setBody.addView(groupBox);
        authBox = new EditText(this);
        authBox.setHint("验证密钥（两端需相同；留空不启用；修改后重开通道）");
        authBox.setTextSize(13);
        authBox.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("auth_key", ""));
        setBody.addView(authBox);
        writeAuthFile(authBox.getText().toString());
        android.text.TextWatcher bind = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s2, int a, int b2, int c2) { }
            public void onTextChanged(CharSequence s2, int a, int b2, int c2) { }
            public void afterTextChanged(android.text.Editable e) { saveOperitBind(); }
        };
        ipBox.addTextChangedListener(bind);
        chatIdBox.addTextChangedListener(bind);
        groupBox.addTextChangedListener(bind);
        authBox.addTextChangedListener(bind);
        foldBox = setBody;
        col.addView(fold("通道设置", setBody));

        LinearLayout howBody = new LinearLayout(this);
        howBody.setOrientation(LinearLayout.VERTICAL);
        TextView hb = new TextView(this);
        hb.setTextSize(12);
        hb.setTextColor(MUTED);
        hb.setLineSpacing(dp(3), 1f);
        hb.setText("1. 两台设备连同一个 WiFi 或热点\n"
                + "2. 一台选人类端（自己玩），一台选 AI 端（挂机）\n"
                + "3. 两端都点「启动通道」\n"
                + "4. AI 端要装 Operit，并开启外部对话接口\n"
                + "5. 人类端用你自己的输入法打字，点悬浮条「\u27a4 发送」即可（会自动切一下输入法读字）");
        howBody.addView(hb);
        col.addView(fold("说明", howBody));

        refreshRole();
        updateStatus();
        return col;
    }
    void expandEcg() {
        if (ecgCard == null) return;
        if (dhInfo != null) {
            dhInfo.setVisibility(View.VISIBLE);
            dhInfo.setText(buildInfo());
        }
        ValueAnimator va = ValueAnimator.ofInt(ecgCard.getLayoutParams().height, dp(260));
        va.setDuration(220);
        va.addUpdateListener(a -> {
            ecgCard.getLayoutParams().height = (int) a.getAnimatedValue();
            ecgCard.requestLayout();
        });
        va.start();
    }

    void collapseEcg() {
        if (ecgCard == null) return;
        if (dhInfo != null) dhInfo.setVisibility(View.GONE);
        ValueAnimator va = ValueAnimator.ofInt(ecgCard.getLayoutParams().height, dp(118));
        va.setDuration(220);
        va.addUpdateListener(a -> {
            ecgCard.getLayoutParams().height = (int) a.getAnimatedValue();
            ecgCard.requestLayout();
        });
        va.start();
    }

    // ---------- shortcuts ----------
    View buildKeys() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(title("快捷键"));
        TextView note = new TextView(this);
        note.setText("提示语只做备忘，实际动作需在游戏中设置快捷键。");
        note.setTextSize(11);
        note.setTextColor(MUTED);
        note.setPadding(0, 0, 0, dp(8));
        col.addView(note);

        LinearLayout timingCard = (LinearLayout) card();
        TextView timingTitle = new TextView(this);
        timingTitle.setText("速度设置（按键 / 文字上框）");
        timingTitle.setTextSize(14);
        timingTitle.setTextColor(INK);
        timingCard.addView(timingTitle);
        TextView timingNote = new TextView(this);
        timingNote.setTextSize(11);
        timingNote.setTextColor(MUTED);
        timingNote.setText("按键速度只影响动作/互动按键；按住和间隔越大越慢，动作只触发前几键时先把间隔调大。"
                + "文字上框速度仍按当前句字数 × 每字毫秒等待。");
        timingCard.addView(timingNote);
        final EditText keyHold = new EditText(this);
        keyHold.setTextSize(12);
        keyHold.setHint("按住 ms");
        keyHold.setInputType(InputType.TYPE_CLASS_NUMBER);
        keyHold.setText(String.valueOf(getSharedPreferences("ph", MODE_PRIVATE).getInt("key_hold_ms", 90)));
        final EditText keyGap = new EditText(this);
        keyGap.setTextSize(12);
        keyGap.setHint("按键间隔 ms");
        keyGap.setInputType(InputType.TYPE_CLASS_NUMBER);
        keyGap.setText(String.valueOf(getSharedPreferences("ph", MODE_PRIVATE).getInt("key_gap_ms", 300)));
        final EditText textPc = new EditText(this);
        textPc.setTextSize(12);
        textPc.setHint("文字每字 ms");
        textPc.setInputType(InputType.TYPE_CLASS_NUMBER);
        textPc.setText(String.valueOf(getSharedPreferences("ph", MODE_PRIVATE).getInt("sp_pc", 250)));
        LinearLayout timingRow = new LinearLayout(this);
        timingRow.setOrientation(LinearLayout.HORIZONTAL);
        timingRow.addView(keyHold, new LinearLayout.LayoutParams(0, -2, 1f));
        timingRow.addView(keyGap, new LinearLayout.LayoutParams(0, -2, 1f));
        timingRow.addView(textPc, new LinearLayout.LayoutParams(0, -2, 1f));
        timingCard.addView(timingRow);
        timingCard.addView(mk("保存速度设置（按住ms / 按键间隔ms / 每字上框ms）", v -> {
            int hold = Math.max(20, Math.min(1500, intOf(keyHold.getText().toString(), 90)));
            int gap = Math.max(0, Math.min(3000, intOf(keyGap.getText().toString(), 300)));
            int pc = Math.max(30, Math.min(2000, intOf(textPc.getText().toString(), 250)));
            getSharedPreferences("ph", MODE_PRIVATE).edit()
                    .putInt("key_hold_ms", hold)
                    .putInt("key_gap_ms", gap)
                    .putInt("sp_pc", pc)
                    .apply();
            writeKeyTiming(hold, gap);
            keyHold.setText(String.valueOf(hold));
            keyGap.setText(String.valueOf(gap));
            textPc.setText(String.valueOf(pc));
            append("速度已保存：按住 " + hold + "ms，间隔 " + gap + "ms，上屏 " + pc + "ms/字");
        }));
        writeKeyTiming(getSharedPreferences("ph", MODE_PRIVATE).getInt("key_hold_ms", 90),
                getSharedPreferences("ph", MODE_PRIVATE).getInt("key_gap_ms", 300));
        col.addView(timingCard);

        final LinearLayout numericBox = new LinearLayout(this);
        numericBox.setOrientation(LinearLayout.VERTICAL);
        numericBox.setVisibility(View.GONE);
        col.addView(mk("数字快捷键（点开编辑）", v ->
                numericBox.setVisibility(numericBox.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE)));
        col.addView(numericBox);

        for (int i = 1; i <= 8; i++) {
            LinearLayout c = (LinearLayout) card();
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView k = new TextView(this);
            k.setText(String.valueOf(i));
            k.setTextSize(15);
            k.setTextColor(INK);
            k.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(0xFFFFFFFF);
            g.setStroke(dp(1), LINE);
            k.setBackground(g);
            row.addView(k, new LinearLayout.LayoutParams(dp(30), dp(30)));
            row.addView(new View(this), new LinearLayout.LayoutParams(dp(10), 1));

            EditText name = new EditText(this);
            name.setHint("提示语，例如 点火");
            name.setTextSize(13);
            name.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("hk" + i, ""));
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            EditText memo = new EditText(this);
            memo.setHint("备注");
            memo.setTextSize(12);
            memo.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("hkm" + i, ""));
            row.addView(memo, new LinearLayout.LayoutParams(0, -2, 1f));

            final int idx = i;
            android.text.TextWatcher w = new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int a, int b2, int c2) { }
                public void onTextChanged(CharSequence s, int a, int b2, int c2) { }
                public void afterTextChanged(android.text.Editable e) {
                    getSharedPreferences("ph", MODE_PRIVATE).edit()
                            .putString("hk" + idx, name.getText().toString())
                            .putString("hkm" + idx, memo.getText().toString())
                            .apply();
                }
            };
            name.addTextChangedListener(w);
            memo.addTextChangedListener(w);
            c.addView(row);
            numericBox.addView(c);
        }
        LinearLayout presetCard = (LinearLayout) card();
        TextView pTitle = new TextView(this);
        pTitle.setText("预设动作");
        pTitle.setTextSize(14);
        pTitle.setTextColor(INK);
        presetCard.addView(pTitle);
        TextView pTip = new TextView(this);
        pTip.setTextSize(11);
        pTip.setTextColor(MUTED);
        pTip.setText("改完点「存」覆盖；点「默认」恢复内置序列。兜底唤醒键为 shift。");
        presetCard.addView(pTip);
        final LinearLayout presetBox = new LinearLayout(this);
        presetBox.setOrientation(LinearLayout.VERTICAL);
        presetCard.addView(presetBox);
        presetCard.addView(mk("重置全部预设", v -> {
            append("正在重置预设…");
            bg(() -> {
                final String restart = http(Net.BASE + "/act/reset");
                runOnUiThread(() -> {
                    append("重置预设: " + restart);
                    loadActs(presetBox, null);
                });
            });
        }));
        col.addView(presetCard);

        LinearLayout customCard = (LinearLayout) card();
        TextView cTitle = new TextView(this);
        cTitle.setText("自定义动作");
        cTitle.setTextSize(14);
        cTitle.setTextColor(INK);
        customCard.addView(cTitle);
        TextView cTip = new TextView(this);
        cTip.setTextSize(11);
        cTip.setTextColor(MUTED);
        cTip.setText("中文名 | 识别名 | 按键序列（up*9 表示连按 9 次）；保存后自动出现在键盘的互动页。");
        customCard.addView(cTip);
        final LinearLayout customBox = new LinearLayout(this);
        customBox.setOrientation(LinearLayout.VERTICAL);
        customCard.addView(customBox);
        customCard.addView(mk("添加动作", v -> addActRow(customBox, "", "", "")));
        customCard.addView(mk("刷新动作列表", v -> loadActs(presetBox, customBox)));
        col.addView(customCard);

        // ---------------- 乐器 ----------------
        LinearLayout musicCard = (LinearLayout) card();
        TextView mTitle = new TextView(this);
        mTitle.setText("乐器");
        mTitle.setTextSize(14);
        mTitle.setTextColor(INK);
        musicCard.addView(mTitle);
        TextView mMap = new TextView(this);
        mMap.setTextSize(11);
        mMap.setTextColor(MUTED);
        mMap.setLineSpacing(dp(2), 1f);
        mMap.setText("A1(Y) A2(U) A3(I) A4(O) A5(P)\n"
                + "A6(H) A7(J) B1(K) B2(L) B3(;)\n"
                + "B4(N) B5(M) B6(,) B7(.) C1(/)\n"
                + "低音 A1-A7 / 中音 B1-B7 / 高音 C1，0=休止符");
        musicCard.addView(mMap);
        TextView mTip = new TextView(this);
        mTip.setTextSize(11);
        mTip.setTextColor(0xFFC4738A);
        mTip.setText("请至少配置一个快捷键让 AI 能够打开乐器，然后再开始弹琴。");
        mTip.setPadding(0, dp(6), 0, dp(4));
        musicCard.addView(mTip);

        final EditText mKeys = new EditText(this);
        mKeys.setTextSize(12);
        mKeys.setSingleLine(true);
        mKeys.setHint("打开乐器的按键序列，例：z,z,esc");
        mKeys.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("music_keys_cache", ""));
        musicCard.addView(mKeys);
        musicCard.addView(mk("保存为动作 music（[key:music]）", v -> {
            final String k2 = mKeys.getText().toString().trim();
            if (k2.isEmpty()) {
                append("乐器按键序列为空");
                return;
            }
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("music_keys_cache", k2).apply();
            bg(() -> {
                final String rr = http(Net.BASE + "/act/save?name=music&keys=" + android.net.Uri.encode(k2));
                runOnUiThread(() -> append("music 保存: " + rr));
            });
        }));

        LinearLayout mRow = new LinearLayout(this);
        mRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText mSpeed = new EditText(this);
        mSpeed.setTextSize(12);
        mSpeed.setHint("speed");
        mSpeed.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        mSpeed.setText(String.valueOf(getSharedPreferences("ph", MODE_PRIVATE).getInt("music_speed", 120)));
        final EditText mRest = new EditText(this);
        mRest.setTextSize(12);
        mRest.setHint("rest");
        mRest.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        mRest.setText(String.valueOf(getSharedPreferences("ph", MODE_PRIVATE).getInt("music_rest", 120)));
        writeMusicDefaults(getSharedPreferences("ph", MODE_PRIVATE).getInt("music_speed", 120),
                getSharedPreferences("ph", MODE_PRIVATE).getInt("music_rest", 120));
        mRow.addView(mSpeed, new LinearLayout.LayoutParams(0, -2, 1f));
        mRow.addView(mRest, new LinearLayout.LayoutParams(0, -2, 1f));
        musicCard.addView(mRow);
        musicCard.addView(mk("保存默认 speed / rest", v -> {
            int sp = 120, rs = 120;
            try {
                sp = Integer.parseInt(mSpeed.getText().toString().trim());
            } catch (Throwable ignore) {
            }
            try {
                rs = Integer.parseInt(mRest.getText().toString().trim());
            } catch (Throwable ignore) {
            }
            sp = Math.max(30, Math.min(1500, sp));
            rs = Math.max(0, Math.min(1500, rs));
            getSharedPreferences("ph", MODE_PRIVATE).edit()
                    .putInt("music_speed", sp).putInt("music_rest", rs).apply();
            writeMusicDefaults(sp, rs);
            mSpeed.setText(String.valueOf(sp));
            mRest.setText(String.valueOf(rs));
            append("乐器默认 speed=" + sp + " rest=" + rs);
        }));
        TextView mFmt = new TextView(this);
        mFmt.setTextSize(10);
        mFmt.setTextColor(MUTED);
        mFmt.setText("格式：[music:spee=100,rest=100|key:A1/B2/0/A3-20/C1+100]\n"
                + "speed=每键基础时长(含休止符)，rest=两键之间停顿，/ 分隔，+/- 微调该键毫秒");
        musicCard.addView(mFmt);
        col.addView(musicCard);
        loadActs(presetBox, customBox);

        return col;
    }

    String actCn(String n) {
        if ("hug".equals(n)) return "拥抱";
        if ("lead-by-hand".equals(n)) return "牵手·带领";
        if ("follow-by-hand".equals(n)) return "牵手·跟随";
        if ("follow".equals(n)) return "跟随";
        if ("high-five".equals(n)) return "击掌";
        if ("fist-bump".equals(n)) return "碰拳";
        if ("bear-hug".equals(n)) return "熊抱";
        if ("bridal-carry".equals(n)) return "公主抱";
        if ("piggyback".equals(n)) return "背背";
        if ("head-pat".equals(n)) return "摸头";
        if ("play-swatting".equals(n)) return "打闹";
        return n;
    }

    void genPrompt() {
        java.util.LinkedHashSet<String> vals = new java.util.LinkedHashSet<String>();
        for (String[] pr : PRESET) vals.add(pr[0]);
        bg(() -> {
            final String txt = http(Net.BASE + "/act/list");
            final java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<String>(vals);
            if (txt != null && !txt.startsWith("读取失败")) {
                for (String ln : txt.trim().split("\n")) {
                    int e = ln.indexOf('=');
                    if (e > 0) {
                        String nm = ln.substring(0, e).trim();
                        if (!nm.isEmpty() && !isPreset(nm)) all.add(nm);
                    }
                }
            }
            final StringBuilder sb = new StringBuilder();
            sb.append("【sky游戏中按键互动】\n");
            sb.append("以指定格式输出在正文中可以触发按键互动\n");
            sb.append("[key:value]\n");
            sb.append("value：");
            int i = 0;
            for (String v : all) {
                if (i++ > 0) sb.append('/');
                sb.append(v);
            }
            sb.append("\n");
            if (getSharedPreferences("ph", MODE_PRIVATE).getBoolean("prompt_music_inject", true)) {
                String musicPrompt = getSharedPreferences("ph", MODE_PRIVATE)
                        .getString("prompt_music", "").trim();
                if (!musicPrompt.isEmpty()) sb.append(musicPrompt).append("\n");
            }
            StringBuilder num = new StringBuilder();
            for (int k = 1; k <= 8; k++) {
                String nm = getSharedPreferences("ph", MODE_PRIVATE).getString("hk" + k, "").trim();
                String memo = getSharedPreferences("ph", MODE_PRIVATE).getString("hkm" + k, "").trim();
                if (nm.isEmpty()) continue;
                if (num.length() > 0) num.append("；");
                num.append(k).append('=').append(nm);
                if (!memo.isEmpty()) num.append('（').append(memo).append('）');
            }
            if (num.length() > 0) sb.append("1-8：").append(num).append("\n");
            sb.append("——————以上仅作提示——————");
            final String out = sb.toString();
            runOnUiThread(() -> {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("parhelion", out));
                    android.widget.Toast.makeText(this, "提示词已复制", android.widget.Toast.LENGTH_SHORT).show();
                } catch (Throwable ignore) {
                }
                if (promptPreview != null) promptPreview.setText(out);
                append("===== 一键提示词 =====\n" + out);
            });
        });
    }

    static final String[][] PRESET = {
            {"hug", "拥抱"},
            {"lead-by-hand", "牵手·带领"},
            {"follow-by-hand", "牵手·跟随"},
            {"follow", "跟随"},
            {"high-five", "击掌"},
            {"fist-bump", "碰拳"},
            {"bear-hug", "熊抱"},
            {"bridal-carry", "公主抱"},
            {"piggyback", "背背"},
            {"head-pat", "摸头"},
            {"play-swatting", "打闹"}
    };

    static boolean isPreset(String n) {
        for (String[] p : PRESET) if (p[0].equals(n)) return true;
        return false;
    }

    static String presetDefault(String n) {
        if ("hug".equals(n)) return "shift,f,up,up,up,right,space,esc";
        if ("lead-by-hand".equals(n)) return "shift,f,space,esc";
        if ("follow-by-hand".equals(n)) return "shift,f,f,f,esc";
        if ("follow".equals(n)) return "shift,f,f,esc";
        if ("high-five".equals(n)) return "shift,f,right,space,esc";
        if ("fist-bump".equals(n)) return "shift,f,up,right,space,esc";
        if ("bear-hug".equals(n)) return "shift,f,up*9,space,esc";
        if ("bridal-carry".equals(n)) return "shift,f,up*10,space,esc";
        if ("piggyback".equals(n)) return "shift,f,up*7,right,space,esc";
        if ("head-pat".equals(n)) return "shift,f,up*6,right,space,esc";
        if ("play-swatting".equals(n)) return "shift,f,up*8,right,space,esc";
        return "shift,f,space,esc";
    }

    void loadActs(final LinearLayout presetBox, final LinearLayout customBox) {
        bg(() -> {
            final String txt = http(Net.BASE + "/act/list");
            runOnUiThread(() -> {
                if (presetBox != null) presetBox.removeAllViews();
                if (customBox != null) customBox.removeAllViews();
                java.util.LinkedHashMap<String, String> map = new java.util.LinkedHashMap<String, String>();
                if (txt != null && !txt.startsWith("读取失败")) {
                    for (String ln : txt.trim().split("\n")) {
                        int e = ln.indexOf('=');
                        if (e <= 0) continue;
                        map.put(ln.substring(0, e).trim(), ln.substring(e + 1).trim());
                    }
                }
                if (presetBox != null) {
                    for (String[] p : PRESET) {
                        String k = map.containsKey(p[0]) ? map.get(p[0]) : presetDefault(p[0]);
                        addPresetRow(presetBox, p[1], p[0], k);
                    }
                }
                if (customBox != null) {
                    int n = 0;
                    for (java.util.Map.Entry<String, String> e : map.entrySet()) {
                        if (isPreset(e.getKey())) continue;
                        String cn = getSharedPreferences("ph", MODE_PRIVATE).getString("actcn_" + e.getKey(), e.getKey());
                        addActRow(customBox, cn, e.getKey(), e.getValue());
                        n++;
                    }
                    if (n == 0) {
                        TextView e = new TextView(this);
                        e.setText("还没有自定义动作，点下面「添加动作」");
                        e.setTextSize(11);
                        e.setTextColor(MUTED);
                        customBox.addView(e);
                    }
                }
            });
        });
    }

    void addPresetRow(final LinearLayout box, String cn, final String name, String keys) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(4), 0, dp(6));
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        TextView cnT = new TextView(this);
        cnT.setText(cn);
        cnT.setTextSize(12);
        cnT.setTextColor(INK);
        r1.addView(cnT, new LinearLayout.LayoutParams(dp(84), -2));
        TextView nmT = new TextView(this);
        nmT.setText(name);
        nmT.setTextSize(10);
        nmT.setTextColor(MUTED);
        r1.addView(nmT, new LinearLayout.LayoutParams(0, -2, 1f));
        final EditText kkB = new EditText(this);
        kkB.setTextSize(11);
        kkB.setSingleLine(true);
        kkB.setText(keys);
        Button sv = new Button(this);
        sv.setText("存");
        sv.setTextSize(10);
        sv.setMinWidth(0);
        sv.setMinimumWidth(0);
        sv.setAllCaps(false);
        sv.setPadding(0, 0, 0, 0);
        sv.setOnClickListener(v -> {
            final String k2 = kkB.getText().toString().trim();
            if (k2.isEmpty()) {
                append("按键序列为空");
                return;
            }
            bg(() -> {
                final String rr = http(Net.BASE + "/act/save?name=" + name + "&keys=" + android.net.Uri.encode(k2));
                runOnUiThread(() -> append(name + " 保存: " + rr));
            });
        });
        Button df = new Button(this);
        df.setText("默认");
        df.setTextSize(10);
        df.setMinWidth(0);
        df.setMinimumWidth(0);
        df.setAllCaps(false);
        df.setPadding(0, 0, 0, 0);
        df.setOnClickListener(v -> {
            kkB.setText(presetDefault(name));
            bg(() -> {
                final String rr = http(Net.BASE + "/act/save?name=" + name
                        + "&keys=" + android.net.Uri.encode(presetDefault(name)));
                runOnUiThread(() -> append(name + " 恢复默认: " + rr));
            });
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(38), dp(32));
        r1.addView(sv, blp);
        r1.addView(df, new LinearLayout.LayoutParams(dp(44), dp(32)));
        wrap.addView(r1);
        wrap.addView(kkB, new LinearLayout.LayoutParams(-1, -2));
        box.addView(wrap);
    }

    void addActRow(final LinearLayout box, String cn, String name, String keys) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(4), 0, dp(6));

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);

        final EditText cnB = new EditText(this);
        cnB.setTextSize(11);
        cnB.setHint("中文名");
        cnB.setSingleLine(true);
        cnB.setText(cn);
        r1.addView(cnB, new LinearLayout.LayoutParams(dp(80), -2));

        final EditText nmB = new EditText(this);
        nmB.setTextSize(11);
        nmB.setHint("识别名");
        nmB.setSingleLine(true);
        nmB.setText(name);
        r1.addView(nmB, new LinearLayout.LayoutParams(dp(96), -2));
        final String[] currentName = new String[]{name};

        Button sv = new Button(this);
        sv.setText("存");
        sv.setTextSize(10);
        sv.setPadding(0, 0, 0, 0);
        sv.setMinWidth(0);
        sv.setMinimumWidth(0);
        sv.setAllCaps(false);
        sv.setOnClickListener(v -> {
            final String n2 = nmB.getText().toString().trim();
            final String k2 = ((EditText) wrap.getTag()).getText().toString().trim();
            final String c2 = cnB.getText().toString().trim();
            if (n2.isEmpty() || k2.isEmpty()) {
                append("识别名或按键为空");
                return;
            }
            final String oldName = currentName[0];
            bg(() -> {
                String u = Net.BASE + "/act/save?name=" + android.net.Uri.encode(n2)
                        + "&keys=" + android.net.Uri.encode(k2);
                if (oldName != null && !oldName.isEmpty() && !oldName.equals(n2)) {
                    u += "&old=" + android.net.Uri.encode(oldName);
                }
                final String rr = http(u);
                runOnUiThread(() -> {
                    append(n2 + " 保存: " + rr);
                    if (rr != null && rr.contains("\"ok\":true")) {
                        android.content.SharedPreferences.Editor ed =
                                getSharedPreferences("ph", MODE_PRIVATE).edit();
                        if (c2.isEmpty()) ed.remove("actcn_" + n2);
                        else ed.putString("actcn_" + n2, c2);
                        if (oldName != null && !oldName.isEmpty() && !oldName.equals(n2)) {
                            ed.remove("actcn_" + oldName);
                        }
                        ed.apply();
                        currentName[0] = n2;
                    }
                });
            });
        });
        Button del = new Button(this);
        del.setText("删");
        del.setTextSize(10);
        del.setPadding(0, 0, 0, 0);
        del.setMinWidth(0);
        del.setMinimumWidth(0);
        del.setAllCaps(false);
        del.setOnClickListener(v -> {
            final String n3 = nmB.getText().toString().trim();
            if (n3.isEmpty()) {
                append("识别名为空");
                return;
            }
            bg(() -> {
                final String rr = http(Net.BASE + "/act/del?name=" + android.net.Uri.encode(n3));
                runOnUiThread(() -> {
                    append(n3 + " 删除: " + rr);
                    if (rr != null && rr.contains("\"ok\":true")) {
                        try {
                            ((android.view.ViewGroup) wrap.getParent()).removeView(wrap);
                        } catch (Throwable ignore) {
                        }
                    }
                });
            });
        });
        r1.addView(sv, new LinearLayout.LayoutParams(dp(40), dp(34)));
        r1.addView(del, new LinearLayout.LayoutParams(dp(40), dp(34)));
        wrap.addView(r1, new LinearLayout.LayoutParams(-1, -2));

        final EditText kkB = new EditText(this);
        kkB.setTextSize(11);
        kkB.setHint("q,f,up*9,space,esc");
        kkB.setSingleLine(true);
        kkB.setText(keys);
        wrap.addView(kkB, new LinearLayout.LayoutParams(-1, -2));
        wrap.setTag(kkB);

        box.addView(wrap);
    }


    String jsonStr(String json, String key) {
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

    // ---------- floating bar ----------
    View buildFloat() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(title("\u60ac\u6d6e\u7a97"));

        LinearLayout c = (LinearLayout) card();
        TextView t = new TextView(this);
        t.setTextSize(12);
        t.setTextColor(MUTED);
        t.setLineSpacing(dp(3), 1f);
        t.setText("\u60ac\u6d6e\u6761\u4e0a\u53ea\u6709\u4e09\u4e2a\u6309\u94ae\uff1a\u952e\u76d8 / \u5207\u6362\u8f93\u5165\u6cd5 / \u53d1\u9001\uff0c"
                + "\u53e6\u5916\u5e26\u300c\u6536\u8d77\u300d\u4e0e\u300c\u5173\u95ed\u300d\u3002\n"
                + "\u6536\u8d77\u540e\u53d8\u6210\u4e00\u4e2a\u5c0f\u5706\u70b9\uff0c\u5c55\u5f00\u56de\u5230\u540c\u4e00\u4e2a\u4f4d\u7f6e\uff1b\u62d6\u201cParhelion\u201d\u5b57\u53f7\u53ef\u4ee5\u6362\u4f4d\u7f6e\u3002");
        c.addView(t);
        c.addView(mk("\u663e\u793a\u60ac\u6d6e\u6761", v -> {
            try {
                startService(new Intent(this, FloatService.class));
                append("\u60ac\u6d6e\u6761\u5df2\u542f\u52a8");
            } catch (Throwable e) {
                append("\u542f\u52a8\u5931\u8d25: " + e);
            }
        }));
        c.addView(mk("\u9690\u85cf\u60ac\u6d6e\u6761", v -> {
            try {
                stopService(new Intent(this, FloatService.class));
                append("\u60ac\u6d6e\u6761\u5df2\u505c\u6b62");
            } catch (Throwable e) {
                append("\u505c\u6b62\u5931\u8d25: " + e);
            }
        }));
        c.addView(mk("\u6388\u4e88\u60ac\u6d6e\u7a97\u6743\u9650", v -> {
            try {
                Intent i = new Intent("android.settings.action.MANAGE_OVERLAY_PERMISSION");
                i.setData(android.net.Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable e) {
                append("\u6253\u4e0d\u5f00\u6743\u9650\u9875: " + e);
            }
        }));
        col.addView(c);

        LinearLayout c2 = (LinearLayout) card();
        TextView t2 = new TextView(this);
        t2.setTextSize(12);
        t2.setTextColor(MUTED);
        t2.setText("\u6302\u8f7d\u952e\u76d8\uff1a\u6ca1\u6302\u8f7d\u65f6\u6240\u6709\u6a21\u62df\u6309\u952e\u90fd\u4e0d\u4f1a\u751f\u6548\uff0c\u5f39\u7434\u3001\u52a8\u4f5c\u3001\u56de\u8f66\u53d1\u9001\u5168\u9760\u5b83\u3002\n"
                + "\u5207\u6362\u8f93\u5165\u6cd5\uff1a\u5207\u5230 Parhelion \u65e0\u754c\u9762\u8f93\u5165\u6cd5\uff08\u4e0d\u5f39\u952e\u76d8\uff09\uff0c\u518d\u6309\u4e00\u6b21\u5207\u56de\u3002\n"
                + "\u53d1\u9001\uff1a\u8bfb\u6e38\u620f\u8f93\u5165\u6846\u91cc\u7684\u6587\u5b57 \u2192 \u5207\u56de\u539f\u8f93\u5165\u6cd5 \u2192 \u56de\u8f66\u53d1\u9001 \u2192 \u8f6c\u53d1\u7ed9 AI \u7aef\u3002");
        c2.addView(t2);
        col.addView(c2);

        LinearLayout c3 = (LinearLayout) card();
        TextView t3 = new TextView(this);
        t3.setTextSize(12);
        t3.setTextColor(MUTED);
        t3.setText("当前输入法状态\nParhelion 输入法本身没有键盘界面，只负责读写游戏输入框。");
        c3.addView(t3);
        final TextView imeInfo = new TextView(this);
        imeInfo.setTextSize(12);
        imeInfo.setTextColor(INK);
        imeInfo.setPadding(0, dp(8), 0, dp(4));
        imeInfo.setText(buildImeInfo());
        c3.addView(imeInfo);
        c3.addView(mk("刷新输入法状态", v -> imeInfo.setText(buildImeInfo())));
        col.addView(c3);
        return col;
    }

    // ---------- log ----------
    View buildLog() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(title("日志"));
        CheckBox devChk = new CheckBox(this);
        devChk.setText("开发者模式（显示逐环节测试入口）");
        devChk.setTextSize(12);
        devChk.setChecked(devMode());
        devChk.setOnCheckedChangeListener((btn, chk) -> setDevMode(chk));
        col.addView(devChk);

        // ---- 自测：模拟一条 AI 回复，直接走发送管线 ----
        LinearLayout sim = (LinearLayout) card();
        TextView st = new TextView(this);
        st.setText("模拟回复（不经过 Operit，直接走 daemon 的发送管线）");
        st.setTextSize(12);
        st.setTextColor(MUTED);
        sim.addView(st);
        final EditText simBox = new EditText(this);
        simBox.setTextSize(13);
        simBox.setMinLines(2);
        simBox.setGravity(Gravity.TOP);
        simBox.setText(getSharedPreferences("ph", MODE_PRIVATE)
                .getString("sim_text", "这是一条测试回复。第二句在这里。"));
        sim.addView(simBox);
        sim.addView(mk("模拟回复 → 直接发送", v -> {
            final String t = simBox.getText().toString().trim();
            if (t.isEmpty()) {
                append("模拟内容为空");
                return;
            }
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("sim_text", t).apply();
            append("模拟发送：" + t);
            bg(() -> {
                String r = http(Net.BASE + "/speak?strip=0&t=" + android.net.Uri.encode(t));
                runOnUiThread(() -> {
                    append("/speak → " + r);
                    append("看游戏里有没有打出来 / 发出去；细节在 daemon.log 的 BLOCK / COMMIT / LINE 行");
                });
            });
        }));
        sim.addView(mk("只抓输入框（不发）", v -> bg(() -> {
            String r = http(Net.BASE + "/grab");
            String t = jsonStr(r, "t");
            runOnUiThread(() -> append("抓取 → " + (t == null ? "失败" : (t.length() + " 字：" + t))));
        })));
        sim.addView(mk("看 daemon 日志尾部", v -> bg(() -> {
            String r = http(Net.BASE + "/log");
            runOnUiThread(() -> append("===== daemon.log =====\n" + r));
        })));
        col.addView(sim);

        col.addView(mk("查看运行状态（输入法 / 桥接 / 网络 / daemon）", v -> showDiag()));
        log = new TextView(this);
        log.setTextSize(10);
        log.setTextColor(INK);
        log.setText(history.toString());
        log.setPadding(dp(6), dp(6), dp(6), dp(6));
        LinearLayout c = (LinearLayout) card();
        c.addView(log);
        col.addView(c);
        return col;
    }

    // ---------- prompt ----------
    View buildPrompt() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(title("提示词"));
        LinearLayout c = (LinearLayout) card();
        TextView t = new TextView(this);
        t.setText("附加提示词会拼在每条发给 AI 的消息前面。");
        t.setTextSize(12);
        t.setTextColor(MUTED);
        c.addView(t);
        promptBox = new EditText(this);
        promptBox.setHint("例如：你现在扮演光遇里的角色，回答要短");
        promptBox.setTextSize(13);
        promptBox.setMinLines(3);
        promptBox.setGravity(Gravity.TOP);
        promptBox.setText(getSharedPreferences("ph", MODE_PRIVATE).getString("op_prompt", ""));
        c.addView(promptBox);
        TextView mpt = new TextView(this);
        mpt.setText("音乐输出格式（弹琴用）");
        mpt.setTextSize(12);
        mpt.setTextColor(MUTED);
        mpt.setPadding(0, dp(10), 0, dp(4));
        c.addView(mpt);
        final CheckBox musicInjectChk = new CheckBox(this);
        musicInjectChk.setText("将以上音乐提示词注入每条发给 AI 的消息");
        musicInjectChk.setTextSize(12);
        musicInjectChk.setChecked(getSharedPreferences("ph", MODE_PRIVATE)
                .getBoolean("prompt_music_inject", true));
        musicInjectChk.setOnCheckedChangeListener((btn, chk) ->
                getSharedPreferences("ph", MODE_PRIVATE).edit()
                        .putBoolean("prompt_music_inject", chk).apply());
        c.addView(musicInjectChk);
        final EditText musicBox = new EditText(this);
        musicBox.setTextSize(12);
        musicBox.setMinLines(6);
        musicBox.setGravity(Gravity.TOP);
        String dm2 = getSharedPreferences("ph", MODE_PRIVATE).getString("prompt_music", null);
        if (dm2 == null) {
            dm2 = "【乐器】\n"
                + "低音区 (A1-A7)：Do Re Mi Fa Sol La Si\n"
                + "中音区 (B1-B7)：Do Re Mi Fa Sol La Si\n"
                + "高音区 (C1)：高音 Do，0=休止符\n"
                + "格式：[key:music] 开琴 → [music:spee=100,rest=100|key:A1/B2/0/A3-20/C1+100] → [key:esc] 关琴\n"
                + "速度 speed=每键时长(ms，含休止符)，rest=两键之间停顿，/ 分隔音符，+X/-X 为该键增减毫秒\n"
                + "文字与标签按出现顺序执行：想说话就把文字写在开琴之前，或关琴之后再写。";
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("prompt_music", dm2).apply();
        }
        musicBox.setText(dm2);
        musicBox.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s2, int a, int b2, int c2) { }
            public void onTextChanged(CharSequence s2, int a, int b2, int c2) { }
            public void afterTextChanged(android.text.Editable e) {
                getSharedPreferences("ph", MODE_PRIVATE).edit()
                        .putString("prompt_music", musicBox.getText().toString()).apply();
            }
        });
        c.addView(musicBox);
        c.addView(mk("一键生成提示词（复制到剪贴板）", v -> genPrompt()));
        promptPreview = new TextView(this);
        promptPreview.setTextSize(11);
        promptPreview.setTextColor(INK);
        promptPreview.setPadding(dp(4), dp(8), dp(4), dp(8));
        promptPreview.setText("（点上面按钮生成）");
        c.addView(promptPreview);
        android.text.TextWatcher tw = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c2) { }
            public void onTextChanged(CharSequence s, int a, int b2, int c2) { }
            public void afterTextChanged(android.text.Editable e) { saveOperitBind(); }
        };
        promptBox.addTextChangedListener(tw);
        col.addView(c);

        LinearLayout cKey = (LinearLayout) card();
        TextView kt = new TextView(this);
        kt.setText("\u8bc6\u522b\u952e\u63d0\u793a\u8bcd\uff08{name} \u4f1a\u88ab\u66ff\u6362\u6210\u52a8\u4f5c\u540d\uff09");
        kt.setTextSize(12);
        kt.setTextColor(MUTED);
        cKey.addView(kt);
        final EditText promptKeyBox = new EditText(this);
        promptKeyBox.setTextSize(12);
        promptKeyBox.setMinLines(2);
        promptKeyBox.setGravity(Gravity.TOP);
        promptKeyBox.setText(getSharedPreferences("ph", MODE_PRIVATE)
                .getString("prompt_key", "\uff08\u52a8\u4f5c\u6307\u4ee4\uff1a{name}\uff09"));
        cKey.addView(promptKeyBox);
        col.addView(cKey);

        android.text.TextWatcher pw = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c2) { }
            public void onTextChanged(CharSequence s, int a, int b2, int c2) { }
            public void afterTextChanged(android.text.Editable e) {
                getSharedPreferences("ph", MODE_PRIVATE).edit()
                        .putString("prompt_key", promptKeyBox.getText().toString())
                        .apply();
            }
        };
        promptKeyBox.addTextChangedListener(pw);

        LinearLayout c2 = (LinearLayout) card();
        TextView t1 = new TextView(this);
        t1.setText("文字上框速度：每字毫秒（默认 250 = 0.25s；按当前句字数 × 每字毫秒等待，200ms–8s）");
        t1.setTextSize(12);
        t1.setTextColor(MUTED);
        c2.addView(t1);
        spPcBox = new EditText(this);
        spPcBox.setTextSize(13);
        spPcBox.setInputType(InputType.TYPE_CLASS_NUMBER);
        spPcBox.setText(String.valueOf(getSharedPreferences("ph", MODE_PRIVATE).getInt("sp_pc", 250)));
        c2.addView(spPcBox);
        spStripChk = new CheckBox(this);
        spStripChk.setText("发送时去掉句末标点");
        spStripChk.setTextSize(12);
        spStripChk.setChecked(getSharedPreferences("ph", MODE_PRIVATE).getBoolean("sp_strip", false));
        c2.addView(spStripChk);
        spKeepQChk = new CheckBox(this);
        spKeepQChk.setText("去标点时保留句末问号");
        spKeepQChk.setTextSize(12);
        spKeepQChk.setChecked(getSharedPreferences("ph", MODE_PRIVATE).getBoolean("sp_keepq", true));
        c2.addView(spKeepQChk);
        android.text.TextWatcher w2 = new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b2, int c2) { }
            public void onTextChanged(CharSequence s, int a, int b2, int c2) { }
            public void afterTextChanged(android.text.Editable e) { saveSpeak(); }
        };
        spPcBox.addTextChangedListener(w2);
        spStripChk.setOnCheckedChangeListener((btn, chk) -> saveSpeak());
        spKeepQChk.setOnCheckedChangeListener((btn, chk) -> saveSpeak());
        col.addView(c2);
        return col;
    }

    // ---------- developer ----------
    EditText devBox(final String prefKey, final String def) {
        EditText e = new EditText(this);
        e.setTextSize(12);
        e.setSingleLine(true);
        e.setText(getSharedPreferences("ph", MODE_PRIVATE).getString(prefKey, def));
        return e;
    }

    void devPrint(String s) {
        if (devReport == null) return;
        devReport.append(nowTime() + " " + s + "\n");
        if (devReport.length() > 36000) {
            devReport.setText(devReport.getText().subSequence(devReport.length() - 28000,
                    devReport.length()));
        }
    }

    void devHttp(final String label, final String path) {
        devPrint("→ " + label);
        bg(() -> {
            final String r = http(Net.BASE + path);
            runOnUiThread(() -> devPrint("← " + label + "\n" + prettyJson(r)));
        });
    }

    void devSpeak(final String text) {
        devPrint("→ /speak 长度=" + text.length());
        bg(() -> {
            final String r = http(Net.BASE + "/speak?strip=0&t=" + android.net.Uri.encode(text));
            runOnUiThread(() -> devPrint("← /speak\n" + prettyJson(r)
                    + "\n查看 daemon 日志里的 SCRIPT / BLOCK / COMMIT / LINE。"));
        });
    }

    void devSendHuman() {
        devPrint("→ /send 人类端读框并发送");
        bg(() -> {
            final String r = http(Net.BASE + "/send");
            final String t = jsonStr(r, "t");
            final boolean ok = r != null && r.contains("\"ok\":true");
            runOnUiThread(() -> {
                devPrint("← /send\n" + prettyJson(r));
                if (ok && t != null && !t.isEmpty()) {
                    boolean ws = Net.send(t);
                    devPrint("Net.send -> " + ws + (ws ? "（已进入 WS）" : "（通道未连接/当前不是人类端）"));
                }
            });
        });
    }

    void copyDevReport() {
        if (devReport == null) return;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("parhelion-dev-report",
                    devReport.getText().toString()));
            android.widget.Toast.makeText(this, "诊断结果已复制", android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignore) {
        }
    }

    View buildDeveloper() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(title("开发者测试"));
        TextView intro = new TextView(this);
        intro.setTextSize(11);
        intro.setTextColor(MUTED);
        intro.setText("每个按钮只测一个环节，结果写到本页底部；再用诊断按钮收集 daemon、输入法、桥接和网络日志。"
                + "按键/动作/音乐必须在 AI 端这个页面测试；普通日志页勾选“开发者模式”可显示/隐藏本页。");
        col.addView(intro);

        LinearLayout diagCard = (LinearLayout) card();
        diagCard.addView(mk("全链路诊断（daemon + 各层日志）", v -> {
            if (devReport != null) devReport.setText("正在收集诊断…\n");
            collectDiagnostics(s -> {
                if (devReport != null) {
                    devReport.setText(s);
                    append("开发者诊断已生成");
                }
            });
        }));
        diagCard.addView(mk("复制诊断结果", v -> copyDevReport()));
        col.addView(diagCard);

        LinearLayout imeCard = (LinearLayout) card();
        TextView imeTitle = new TextView(this);
        imeTitle.setText("① 输入法 / 人类端读框与发送");
        imeTitle.setTextSize(13);
        imeTitle.setTextColor(INK);
        imeCard.addView(imeTitle);
        imeCard.addView(mk("切到 Parhelion 输入法（/ime/ours）", v -> devHttp("切到 Parhelion", "/ime/ours")));
        imeCard.addView(mk("恢复原输入法（/ime/restore）", v -> devHttp("恢复原输入法", "/ime/restore")));
        imeCard.addView(mk("查询当前输入法（/ime/current）", v -> devHttp("当前输入法", "/ime/current")));
        imeCard.addView(mk("只读抓输入框（/grab，不发送）", v -> devHttp("抓取输入框", "/grab")));
        imeCard.addView(mk("人类端发送（/send 读框→硬件回车→转发 WS）", v -> devSendHuman()));
        imeCard.addView(mk("挂载键盘（/kb/on）", v -> devHttp("挂载键盘", "/kb/on")));
        imeCard.addView(mk("卸载键盘（/kb/off）", v -> devHttp("卸载键盘", "/kb/off")));
        col.addView(imeCard);

        LinearLayout speakCard = (LinearLayout) card();
        TextView speakTitle = new TextView(this);
        speakTitle.setText("② 回复上屏 / 硬件回车发送（跳过 Operit）");
        speakTitle.setTextSize(13);
        speakTitle.setTextColor(INK);
        speakCard.addView(speakTitle);
        final EditText speakBox = devBox("dev_speak_text", "开发者测试：这是一条模拟回复。");
        speakBox.setSingleLine(false);
        speakBox.setMinLines(2);
        speakBox.setGravity(Gravity.TOP);
        speakCard.addView(speakBox);
        speakCard.addView(mk("模拟回复 → /speak 队列", v -> {
            String t = speakBox.getText().toString().trim();
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("dev_speak_text", t).apply();
            devSpeak(t);
        }));
        final EditText tagBox = devBox("dev_tag_name", "hug");
        tagBox.setHint("动作名，例如 hug / high-five");
        speakCard.addView(tagBox);
        speakCard.addView(mk("AI 端按键测试：模拟对话标签 [key:…] → 展开动作库 → 按真实按键",
                v -> {
                    String name = tagBox.getText().toString().trim();
                    getSharedPreferences("ph", MODE_PRIVATE).edit()
                            .putString("dev_tag_name", name).apply();
                    devSpeak("[key:" + name + "]");
                }));
        col.addView(speakCard);

        LinearLayout hardwareCard = (LinearLayout) card();
        TextView hardwareTitle = new TextView(this);
        hardwareTitle.setText("③ UHID 硬件按键 / 动作 / 音乐");
        hardwareTitle.setTextSize(13);
        hardwareTitle.setTextColor(INK);
        hardwareCard.addView(hardwareTitle);
        final EditText keyBox = devBox("dev_key_spec", "space");
        hardwareCard.addView(keyBox);
        hardwareCard.addView(mk("发送按键序列（/key）", v -> {
            String t = keyBox.getText().toString().trim();
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("dev_key_spec", t).apply();
            devHttp("按键 " + t, "/key?k=" + android.net.Uri.encode(t));
        }));
        final EditText actBox = devBox("dev_act_name", "hug");
        hardwareCard.addView(actBox);
        hardwareCard.addView(mk("执行动作（/act，按动作库）", v -> {
            String t = actBox.getText().toString().trim();
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("dev_act_name", t).apply();
            devHttp("动作 " + t, "/act?name=" + android.net.Uri.encode(t));
        }));
        final EditText musicBox = devBox("dev_music_spec", "spee=120,rest=120|A1/B1/C1");
        hardwareCard.addView(musicBox);
        hardwareCard.addView(mk("播放测试乐谱（/music）", v -> {
            String t = musicBox.getText().toString().trim();
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("dev_music_spec", t).apply();
            devHttp("播放乐谱", "/music?spec=" + android.net.Uri.encode(t));
        }));
        col.addView(hardwareCard);

        LinearLayout wsCard = (LinearLayout) card();
        TextView wsTitle = new TextView(this);
        wsTitle.setText("④ 双机通道（人类端→AI 端）");
        wsTitle.setTextSize(13);
        wsTitle.setTextColor(INK);
        wsCard.addView(wsTitle);
        TextView wsHint = new TextView(this);
        wsHint.setTextSize(11);
        wsHint.setTextColor(MUTED);
        wsHint.setText("Net.send 只在人类端已经连上 AI 端时成功。对端 net.log 应出现 WS_RECV_HUMAN。");
        wsCard.addView(wsHint);
        final EditText wsBox = devBox("dev_ws_text", "开发者测试：WS 通道消息");
        wsCard.addView(wsBox);
        wsCard.addView(mk("通过 WebSocket 发送测试文本", v -> {
            String t = wsBox.getText().toString().trim();
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("dev_ws_text", t).apply();
            boolean ok = Net.send(t);
            devPrint("Net.send -> " + ok + (ok ? "（已进入 WS，等对端回包日志）"
                    : "（失败：需人类端且已连接，或先查看连接状态）"));
        }));
        col.addView(wsCard);

        LinearLayout operitCard = (LinearLayout) card();
        TextView opTitle = new TextView(this);
        opTitle.setText("⑤ Operit 外部对话");
        opTitle.setTextSize(13);
        opTitle.setTextColor(INK);
        operitCard.addView(opTitle);
        TextView opHint = new TextView(this);
        opHint.setTextSize(11);
        opHint.setTextColor(MUTED);
        opHint.setText("直接调用 Operit 入队并等待回包，绕过 WebSocket 和角色检查；用来隔离通道与 Operit 两段。"
                + "看 bridge.log 的 SEND、RECV、RESULT ok；看 net.log 的 OPERIT_DISPATCH、OPERIT_REPLY_MATCHED。");
        operitCard.addView(opHint);
        final EditText opBox = devBox("dev_operit_text", "开发者测试：请回复“收到”。");
        opBox.setSingleLine(false);
        opBox.setMinLines(2);
        opBox.setGravity(Gravity.TOP);
        operitCard.addView(opBox);
        operitCard.addView(mk("直接送给 Operit（跳过 WS）", v -> {
            String t = opBox.getText().toString().trim();
            getSharedPreferences("ph", MODE_PRIVATE).edit().putString("dev_operit_text", t).apply();
            Net.debugForwardToOperit(t);
            devPrint("→ 已送入 Operit 队列（若前面有 pending，会排在后面）");
        }));
        final EditText timeoutBox = new EditText(this);
        timeoutBox.setTextSize(12);
        timeoutBox.setInputType(InputType.TYPE_CLASS_NUMBER);
        timeoutBox.setHint("本地 Operit 等待超时毫秒，0=一直等");
        timeoutBox.setText(String.valueOf(getSharedPreferences("ph", MODE_PRIVATE)
                .getInt("operit_timeout_ms", 0)));
        operitCard.addView(timeoutBox);
        operitCard.addView(mk("保存 Operit 本地等待超时（0=不限）", v -> {
            int ms = 0;
            try { ms = Math.max(0, Integer.parseInt(timeoutBox.getText().toString().trim())); }
            catch (Throwable ignore) { }
            getSharedPreferences("ph", MODE_PRIVATE).edit().putInt("operit_timeout_ms", ms).apply();
            timeoutBox.setText(String.valueOf(ms));
            devPrint("Operit 本地等待超时 = " + (ms == 0 ? "不限（等 Operit 自己回包）" : ms + " ms"));
        }));
        col.addView(operitCard);

        LinearLayout reportCard = (LinearLayout) card();
        TextView reportTitle = new TextView(this);
        reportTitle.setText("开发日志输出（不会随普通 history 丢失）");
        reportTitle.setTextSize(13);
        reportTitle.setTextColor(INK);
        reportCard.addView(reportTitle);
        devReport = new TextView(this);
        devReport.setTextSize(10);
        devReport.setTextColor(INK);
        devReport.setTypeface(android.graphics.Typeface.MONOSPACE);
        devReport.setTextIsSelectable(true);
        devReport.setPadding(dp(4), dp(4), dp(4), dp(4));
        devReport.setText("（尚未运行测试）\n");
        reportCard.addView(devReport);
        col.addView(reportCard);
        // 页面重建后 devReport 指向新控件；首次进入时也可直接从日志页的开发者模式入口使用。
        return col;
    }

    // ---------- about ----------
    View buildAbout() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(title("\u5173\u4e8e"));
        LinearLayout c = (LinearLayout) card();
        TextView t = new TextView(this);
        t.setTextSize(12);
        t.setTextColor(INK);
        t.setLineSpacing(dp(3), 1f);
        t.setText("Parhelion 2.0 \u00b7 \u5149\u9047\u53cc\u5411\u901a\u9053\n\n"
                + "\u4eba\u7c7b\u7aef\uff1a\u7528\u81ea\u5df1\u7684\u8f93\u5165\u6cd5\u5728\u6e38\u620f\u91cc\u6253\u5b57\uff0c\u70b9\u60ac\u6d6e\u6761\u300c\u53d1\u9001\u300d\uff0c\u5b83\u4f1a\u8bfb\u51fa\u8f93\u5165\u6846\u7684\u6587\u5b57\u3001\u66ff\u4f60\u6309\u56de\u8f66\uff0c\u5e76\u628a\u8fd9\u53e5\u8bdd\u4f20\u7ed9 AI \u7aef\u3002\n\n"
                + "AI \u7aef\uff1aOperit \u7684\u56de\u590d\u81ea\u52a8\u5206\u53e5\u3001\u5207\u8f93\u5165\u6cd5\u4e0a\u5c4f\u3001\u56de\u8f66\u53d1\u9001\uff0c"
                + "[key:..] \u4e0e [music:..] \u6807\u7b7e\u6309\u539f\u6587\u987a\u5e8f\u6267\u884c\u3002\n\n"
                + "\u6ca1\u6709\u4e91\u7aef\uff0c\u6ca1\u6709\u8d26\u53f7\uff0c\u6240\u6709\u6570\u636e\u53ea\u5728\u672c\u673a\u4e0e\u5c40\u57df\u7f51\u3002\n\n"
                + "\u7248\u672c 2.0.13");
        c.addView(t);
        col.addView(c);
        return col;
    }

    void grabClipSend() {
        append("\u6293\u53d6\u8f93\u5165\u6846\u6587\u5b57\u2026");
        bg(() -> {
            final String r = http(Net.BASE + "/send");
            String t = jsonStr(r, "t");
            final String txt = t == null ? "" : t;
            final boolean sentOk = r != null && r.contains("\"ok\":true");
            runOnUiThread(() -> {
                if (!sentOk) {
                    append("发送失败或未抓到文字（输入框为空 / daemon 没跑 / 输入法未切）");
                    return;
                }
                if (txt.isEmpty()) {
                    append("发送失败：返回成功但没有文本");
                    return;
                }
                append("\u6293\u5230 " + txt.length() + " \u5b57\uff1a" + txt);
                boolean ok = Net.send(txt);
                append(ok ? "\u5df2\u8f6c\u53d1\u7ed9 AI \u7aef" : "\u901a\u9053\u672a\u5f00\uff0c\u53ea\u6293\u5230\u4e86\u6587\u672c");
            });
        });
    }

    String buildInfo() {
        boolean human = "human".equals(role());
        boolean run = Net.isRunning();
        String ipv = getSharedPreferences("ph", MODE_PRIVATE).getString("ip", "");
        String ime = "…";
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            boolean en = false;
            String cur = "";
            for (android.view.inputmethod.InputMethodInfo mi : imm.getEnabledInputMethodList()) {
                if (mi.getId() != null && mi.getId().contains("parhelion")) en = true;
            }
            String d = android.provider.Settings.Secure.getString(getContentResolver(),
                    android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            if (d != null && d.contains("parhelion")) cur = "（默认）";
            ime = en ? "已开启" + cur : "未开启";
        } catch (Throwable ignore) {
        }
        return "角色：" + (human ? "Human" : "AI")
                + "\n通道：" + (connOk ? "已连接" : (run ? "已启动 · 等待对端" : "未启动"))
                + "\nIP：" + (ipv == null || ipv.trim().isEmpty() ? "自动搜索" : ipv)
                + "\n输入法：" + ime
                + "\ndaemon：" + daemonState;
    }

    void updateStatus() {
        boolean human = "human".equals(role());
        boolean run = Net.isRunning();
        connOk = Net.isConnected();
        if (btnStart != null) btnStart.setText(run ? "停止通道" : "启动通道");
        int st = connOk ? 2 : (run ? 1 : 0);
        setEcg(st, human);
        if (status != null) {
            String who = human ? "人类端" : "AI 端";
            if (connOk) {
                status.setText("已连接 · " + who);
                status.setTextColor(human ? 0xFFC4738A : 0xFF5A8FB5);
            } else if (run) {
                status.setText("已启动 · 等待对端 · " + who);
                status.setTextColor(human ? 0xFFD9A8B6 : 0xFF9DC0D9);
            } else {
                status.setText("未启动 · " + who);
                status.setTextColor(MUTED);
            }
        }
        if (log != null && history.length() > 0) log.setText(history.toString());
        if (dhInfo != null && dhInfo.getVisibility() == View.VISIBLE) dhInfo.setText(buildInfo());
        final int seq = ++pingSeq;
        bg(() -> {
            final String ps = http(Net.BASE + "/ping");
            final boolean ok = ps != null && ps.contains("\"ok\":true");
            runOnUiThread(() -> {
                if (seq != pingSeq || isFinishing() || isDestroyed()) return;
                daemonState = ok ? "运行中" : "未运行";
                if (dhInfo != null && dhInfo.getVisibility() == View.VISIBLE) dhInfo.setText(buildInfo());
            });
        });
    }

    void setEcg(int st, boolean human) {
        if (ecgMain != null) ecgMain.setStatus(st, human);
    }

    // ================= helpers =================
    int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    Button mk(String txt, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(txt);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        b.setTextColor(INK);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(4), 0, dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    void bg(Runnable r) {
        new Thread(r).start();
    }

    void append(String s) {
        history.append(s).append('\n');
        if (history.length() > 30000) history.delete(0, history.length() - 24000);
        if (log != null) log.setText(history.toString());
    }

    String role() {
        return getSharedPreferences("ph", Context.MODE_PRIVATE).getString("role", "human");
    }

    void setRole(String r) {
        getSharedPreferences("ph", Context.MODE_PRIVATE).edit().putString("role", r).apply();
        pushKeep(r);
        getSharedPreferences("ph", MODE_PRIVATE).edit().putBoolean("net_wanted", false).apply();
        Net.stop();
        stopService(new Intent(this, CoreService.class));
        if (btnStart != null) btnStart.setText("启动通道");
        append("角色切换为: " + ("human".equals(r) ? "人类端" : "AI 端"));
        refreshRole();
        updateStatus();
    }

    /** 把角色写进文件，daemon 自己读（比 HTTP 推更稳） */
    void writeRoleFile(String r) {
        try {
            java.io.File d = getExternalFilesDir(null);
            if (d == null) return;
            java.io.FileOutputStream fo = new java.io.FileOutputStream(new java.io.File(d, "role.txt"));
            fo.write(("ai".equals(r) ? "ai" : "human").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignore) {
        }
    }

    /** AI 端常驻无界面输入法：省掉来回切 IME，发送不会卡 */
    void pushKeep(final String r) {
        writeRoleFile(r);
        bg(() -> {
            String res = http(Net.BASE + "/ime/keep?on=" + ("ai".equals(r) ? 1 : 0));
            runOnUiThread(() -> append("\u8f93\u5165\u6cd5\u5e38\u9a7b\u6807\u8bb0: " + res));
        });
    }

    void refreshRole() {
        boolean human = "human".equals(role());
        if (btnRole != null) btnRole.setText(human ? "Human ▾" : "AI ▾");
        if (status != null) status.setText((human ? "人类端" : "AI 端") + " · 未连接");
    }

    String buildImeInfo() {
        try {
            String cur = android.provider.Settings.Secure.getString(
                    getContentResolver(), android.provider.Settings.Secure.DEFAULT_INPUT_METHOD);
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            boolean oursAvailable = false;
            for (android.view.inputmethod.InputMethodInfo mi : imm.getEnabledInputMethodList()) {
                if (mi.getId() != null && mi.getId().contains("parhelion")) oursAvailable = true;
            }
            boolean oursCurrent = cur != null && cur.contains("parhelion");
            return "当前默认输入法：" + (cur == null ? "未知" : cur)
                    + "\nParhelion 输入法：" + (oursAvailable ? "已启用" : "未启用")
                    + (oursCurrent ? "（当前正在使用）" : "（当前未使用）");
        } catch (Throwable t) {
            return "读取输入法状态失败: " + t;
        }
    }

    void writeAuthFile(String key) {
        FileOutputStream fo = null;
        try {
            java.io.File d = getExternalFilesDir(null);
            if (d == null) return;
            if (!d.exists()) d.mkdirs();
            fo = new FileOutputStream(new java.io.File(d, "auth.txt"));
            fo.write((key == null ? "" : key.trim()).getBytes("UTF-8"));
        } catch (Throwable ignore) {
        } finally {
            if (fo != null) {
                try { fo.close(); } catch (Throwable ignore) { }
            }
        }
    }

    void writeMusicDefaults(int speed, int rest) {
        FileOutputStream fo = null;
        try {
            java.io.File d = getExternalFilesDir(null);
            if (d == null) return;
            if (!d.exists()) d.mkdirs();
            fo = new FileOutputStream(new java.io.File(d, "music_defaults.txt"));
            fo.write(("speed=" + speed + "\nrest=" + rest + "\n").getBytes("UTF-8"));
        } catch (Throwable ignore) {
        } finally {
            if (fo != null) {
                try { fo.close(); } catch (Throwable ignore) { }
            }
        }
    }

    void writeKeyTiming(int hold, int gap) {
        FileOutputStream fo = null;
        try {
            java.io.File d = getExternalFilesDir(null);
            if (d == null) return;
            if (!d.exists()) d.mkdirs();
            fo = new FileOutputStream(new java.io.File(d, "key_timing.txt"));
            fo.write(("hold=" + hold + "\ngap=" + gap + "\n").getBytes("UTF-8"));
        } catch (Throwable ignore) {
        } finally {
            if (fo != null) {
                try { fo.close(); } catch (Throwable ignore) { }
            }
        }
    }

    void saveOperitBind() {
        android.content.SharedPreferences.Editor e = getSharedPreferences("ph", MODE_PRIVATE).edit();
        if (chatIdBox != null) e.putString("op_chat_id", chatIdBox.getText().toString().trim());
        if (groupBox != null) e.putString("op_group", groupBox.getText().toString().trim());
        if (promptBox != null) e.putString("op_prompt", promptBox.getText().toString());
        if (ipBox != null) e.putString("ip", ipBox.getText().toString().trim());
        if (authBox != null) e.putString("auth_key", authBox.getText().toString().trim());
        e.apply();
        if (authBox != null) writeAuthFile(authBox.getText().toString());
    }

    void saveSpeak() {
        if (spPcBox == null) return;
        getSharedPreferences("ph", MODE_PRIVATE).edit()
                .putInt("sp_pc", Math.max(30, Math.min(2000, intOf(spPcBox.getText().toString(), 250))))
                .putBoolean("sp_strip", spStripChk.isChecked())
                .putBoolean("sp_keepq", spKeepQChk.isChecked())
                .apply();
    }

    int intOf(String v, int def) {
        try {
            int x = Integer.parseInt(v.trim());
            return x > 0 ? x : def;
        } catch (Throwable t) {
            return def;
        }
    }

    void toggleNet() {
        saveOperitBind();
        if (Net.isRunning()) {
            getSharedPreferences("ph", MODE_PRIVATE).edit().putBoolean("net_wanted", false).apply();
            Net.stop();
            stopService(new Intent(this, CoreService.class));
            if (btnStart != null) btnStart.setText("启动通道");
            updateStatus();
            return;
        }
        getSharedPreferences("ph", MODE_PRIVATE).edit().putBoolean("net_wanted", true).apply();
        try {
            startForegroundService(new Intent(this, CoreService.class));
        } catch (Throwable ignore) {
        }
        if ("human".equals(role())) Net.startHuman(ipOrEmpty());
        else Net.startAI();
        if (!Net.isRunning()) {
            getSharedPreferences("ph", MODE_PRIVATE).edit().putBoolean("net_wanted", false).apply();
            stopService(new Intent(this, CoreService.class));
            append("通道启动失败：请检查 IP 格式或日志");
        }
        if (btnStart != null) btnStart.setText(Net.isRunning() ? "停止通道" : "启动通道");
        new android.os.Handler(getMainLooper()).postDelayed(() -> updateStatus(), 900);
    }

    String ipOrEmpty() {
        return getSharedPreferences("ph", MODE_PRIVATE).getString("ip", "");
    }

    String http(String u) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
            Auth.addAuth(c, this);
            c.setConnectTimeout(1200);
            c.setReadTimeout(2500);
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            br.close();
            c.disconnect();
            return sb.toString();
        } catch (Throwable t) {
            return "读取失败: " + t;
        }
    }

    interface ReportSink {
        void onReport(String s);
    }

    String nowTime() {
        return new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                .format(new java.util.Date());
    }

    String prettyJson(String s) {
        if (s == null) return "(null)";
        String t = s.trim();
        if (t.startsWith("{")) {
            try {
                return new org.json.JSONObject(t).toString(2);
            } catch (Throwable ignore) {
            }
        }
        return t;
    }

    /** 兼容旧版 epoch 秒/毫秒日志，把时间统一成本地可读格式。 */
    String friendlyLogLine(String ln) {
        try {
            int sp = ln.indexOf(' ');
            if (sp >= 10) {
                String ts = ln.substring(0, sp);
                if (ts.matches("\\d{10,13}")) {
                    long v = Long.parseLong(ts);
                    if (v < 100000000000L) v *= 1000L;
                    return new java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                            .format(new java.util.Date(v)) + " " + ln.substring(sp + 1);
                }
            }
        } catch (Throwable ignore) {
        }
        return ln;
    }

    String tailFile(String name, int n) {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) return "(没有可用的外部文件目录)";
            java.io.File f = new java.io.File(dir, name);
            if (!f.exists()) return "(" + name + " 还没有内容)";
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            java.util.ArrayDeque<String> q = new java.util.ArrayDeque<String>();
            String ln;
            while ((ln = br.readLine()) != null) {
                q.addLast(friendlyLogLine(ln));
                if (q.size() > n) q.pollFirst();
            }
            br.close();
            StringBuilder sb = new StringBuilder();
            for (String x : q) sb.append(x).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return "(读 " + name + " 失败: " + t + ")";
        }
    }

    /**
     * 汇总检查：本机状态 + daemon 各接口 + 各层日志。
     * 普通“查看运行状态”和开发者模式共用，开发者模式显示在单独的大文本框里，不会被 history 截掉。
     */
    void collectDiagnostics(final ReportSink sink) {
        final String head = "========== 诊断 " + nowTime() + " ==========\n"
                + "角色=" + role() + " | 通道运行=" + Net.isRunning()
                + " | WS已连接=" + Net.isConnected() + " | daemon=" + daemonState + "\n"
                + buildImeInfo() + "\n";
        bg(() -> {
            StringBuilder sb = new StringBuilder(head);
            String ping = http(Net.BASE + "/ping");
            String diag = http(Net.BASE + "/diag");
            String say = http(Net.BASE + "/speak/q");
            String dlog = http(Net.BASE + "/log");
            sb.append("\n[1] daemon /ping\n").append(prettyJson(ping)).append("\n");
            sb.append("\n[2] daemon /diag\n").append(prettyJson(diag)).append("\n");
            sb.append("\n[3] daemon /speak/q\n").append(prettyJson(say)).append("\n");
            sb.append("\n[4] daemon.log 最近 40 行\n").append(dlog).append("\n");
            sb.append("\n[5] 输入法 ime.log 最近 25 行\n").append(tailFile("ime.log", 25)).append("\n");
            sb.append("\n[6] Operit bridge.log 最近 25 行\n").append(tailFile("bridge.log", 25)).append("\n");
            sb.append("\n[7] 网络 net.log 最近 35 行\n").append(tailFile("net.log", 35)).append("\n");
            sb.append("\n[8] daemon_launcher.log 最近 15 行\n").append(tailFile("daemon_launcher.log", 15)).append("\n");
            sb.append("========== 诊断结束 ==========");
            final String out = sb.toString();
            runOnUiThread(() -> sink.onReport(out));
        });
    }

    void showDiag() {
        append("正在收集诊断…");
        collectDiagnostics(s -> append(s));
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveOperitBind();
        saveSpeak();
    }

    @Override
    protected void onDestroy() {
        if (pollHandler != null && pollTask != null) pollHandler.removeCallbacks(pollTask);
        Net.setListener(null);
        DaemonLauncher.setCallback(null);
        try {
            if (permListener != null) {
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(permListener);
            }
        } catch (Throwable ignore) {
        }
        super.onDestroy();
    }

    static class Sidebar extends LinearLayout {
        interface Drag {
            void onDrag(float dx, boolean up);
        }

        Drag drag;
        float downRawX;
        boolean dragging;

        Sidebar(Context c) {
            super(c);
        }

        void setDragListener(Drag d) {
            drag = d;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && Math.abs(e.getRawX() - downRawX) > 24) dragging = true;
                    if (dragging && drag != null) {
                        drag.onDrag(e.getRawX() - downRawX, false);
                        return true;
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging && drag != null) {
                        drag.onDrag(e.getRawX() - downRawX, true);
                        dragging = false;
                        return true;
                    }
                    dragging = false;
                    break;
            }
            return super.dispatchTouchEvent(e);
        }
    }

    // ================= ECG view =================
    class Ecg extends View {
        Paint wave = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint flat = new Paint(Paint.ANTI_ALIAS_FLAG);
        int st = 0;
        boolean human = false;
        float phase = 0f;
        float amp = 0f;
        ValueAnimator pa, aa;

        Ecg(Context c) {
            super(c);
            wave.setStyle(Paint.Style.STROKE);
            wave.setStrokeWidth(dp(2));
            wave.setStrokeCap(Paint.Cap.ROUND);
            wave.setColor(BLUE);
            flat.setStyle(Paint.Style.STROKE);
            flat.setStrokeWidth(dp(1) * 1.4f);
            flat.setColor(0xFFD9D4C9);
            pa = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2));
            pa.setDuration(2200);
            pa.setRepeatCount(-1);
            pa.setInterpolator(new LinearInterpolator());
            pa.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                invalidate();
            });
        }

        void setStatus(int s, boolean h) {
            st = s;
            human = h;
            float target = s == 2 ? 1f : 0f;
            if (aa != null) aa.cancel();
            aa = ValueAnimator.ofFloat(amp, target);
            aa.setDuration(620);
            aa.addUpdateListener(a -> {
                amp = (float) a.getAnimatedValue();
                invalidate();
            });
            aa.start();
            if (s == 0) {
                if (pa.isRunning()) pa.cancel();
            } else if (!pa.isRunning()) {
                pa.start();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w == 0) return;
            float cy = h * 0.55f;
            if (amp <= 0.02f) {
                c.drawLine(0, cy, w, cy, flat);
                return;
            }
            int col = st == 2 ? (human ? PINK : BLUE) : 0xFFB7CCDD;
            wave.setColor(col);
            wave.setAlpha((int) (255 * Math.min(1f, amp)));
            Path p = new Path();
            for (int x = 0; x <= w; x += 2) {
                float t = x / (float) w;
                double env = Math.exp(-Math.pow((t - 0.5f) * 3.6f, 2));
                double v = Math.sin(t * Math.PI * 6 + phase) * env;
                float y = cy - (float) (v * h * 0.34f * amp);
                if (x == 0) p.moveTo(x, y);
                else p.lineTo(x, y);
            }
            c.drawPath(p, wave);
        }
    }

}
