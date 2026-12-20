package com.ashi.sky.parhelion;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.IBinder;

/** 前台保活服务：让双机通道和 daemon 看门狗在切到游戏后仍保持进程。 */
public class CoreService extends Service {
    static final String CHANNEL_ID = "parhelion_core";
    static final int NOTIFICATION_ID = 1001;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Parhelion 后台运行", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Parhelion 正在运行")
                .setContentText("双机通道和守护进程保持在线")
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTIFICATION_ID, buildNotification());
        } catch (Throwable ignore) {
        }
        SharedPreferences sp = getSharedPreferences(Auth.PREFS, Context.MODE_PRIVATE);
        Net.setAppContext(this);
        if (sp.getBoolean("net_wanted", false)) {
            // 进程被系统重建时，按上次选择自动恢复通道与 daemon 看门狗。
            if (!Net.isRunning()) {
                if ("human".equals(sp.getString("role", "human"))) {
                    Net.startHuman(sp.getString("ip", ""));
                } else {
                    Net.startAI();
                }
            }
            if (Net.isRunning() && !DaemonLauncher.stopRequested()) {
                DaemonLauncher.start(this);
            }
            if (!Net.isRunning()) {
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
