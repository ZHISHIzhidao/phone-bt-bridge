package com.btbridge.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 前台服务：持有 HTTP 服务和蓝牙桥，保证锁屏后连接不被系统回收。
 */
public class BridgeService extends Service {

    public static final int PORT = 8765;
    private static final String TAG = "BtBridge";
    private static final String CHANNEL_ID = "btbridge";
    private static final int NOTIF_ID = 1001;

    public static volatile boolean running = false;
    private static final List<String> LOGS = new ArrayList<>();
    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static final int MAX_LOGS = 60;

    private BleManager ble;
    private BridgeServer server;

    public static synchronized void log(String msg) {
        String line = TIME_FMT.format(new Date()) + "  " + msg;
        LOGS.add(line);
        while (LOGS.size() > MAX_LOGS) LOGS.remove(0);
        try {
            Log.i(TAG, msg);
        } catch (Exception ignored) {
        }
    }

    public static synchronized List<String> getLogs() {
        return new ArrayList<>(LOGS);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startAsForeground();

        BleManager.Logger logger = BridgeService::log;
        ble = new BleManager(this, logger);
        server = new BridgeServer(this, ble, logger);
        try {
            server.start();
            running = true;
            log("电脑蓝牙已开启，等待电脑连接（端口 " + PORT + "）");
        } catch (Exception e) {
            running = false;
            log("HTTP 服务启动失败：" + e.getMessage());
        }
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "手机蓝牙桥", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("保持手机蓝牙桥在后台运行");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("手机蓝牙桥运行中")
                .setContentText("电脑可通过 USB 使用手机蓝牙 · 端口 " + PORT)
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false);

        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        try {
            if (server != null) server.stop();
        } catch (Exception ignored) {
        }
        try {
            if (ble != null) ble.destroy();
        } catch (Exception ignored) {
        }
        log("电脑蓝牙已关闭");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
