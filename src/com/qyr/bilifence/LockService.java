package com.qyr.bilifence;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 锁机期间的前台服务：维持常驻通知（降低被系统杀的概率），
 * 并每 1.5 秒确认一次全屏遮罩还在（万一被系统回收，重新补上）。
 */
public class LockService extends Service {

    private static final String CH = "lock";

    private final Handler h = new Handler(Looper.getMainLooper());

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!LockManager.isLocked(LockService.this)) {
                LockOverlay.hide();
                stopSelf();
                return;
            }
            int sec = (int) Math.ceil(LockManager.leftMillis(LockService.this) / 1000.0);
            notifyText(String.format("锁机中 %02d:%02d", sec / 60, sec % 60));
            LockOverlay.ensure(LockService.this);
            h.postDelayed(this, 1500L);
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CH, "锁机状态", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        notifyText("锁机中");           // 必须在 5 秒内完成，否则 ANR
        h.removeCallbacks(tick);
        h.post(tick);
        return START_STICKY;
    }

    private void notifyText(String text) {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(this, 1, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CH)
                    : new Notification.Builder(this);
            b.setContentTitle("防刷屏 · B站")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setOngoing(true)
                    .setContentIntent(pi);
            startForeground(9527, b.build());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(tick);
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}