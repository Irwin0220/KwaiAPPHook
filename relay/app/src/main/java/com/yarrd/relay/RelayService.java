package com.yarrd.relay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

public class RelayService extends Service {

    public static RelayServer server = null;
    private static final String CH_ID = "relay";

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "取号通道",
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CH_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle("取号通道运行中")
         .setContentText("正在本机 19000 端口等待请求")
         .setSmallIcon(android.R.drawable.stat_sys_upload);
        startForeground(1, b.build());

        if (server == null) {
            server = new RelayServer();
        }
        server.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (server != null) {
            server.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (server != null) {
            server.stop();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
