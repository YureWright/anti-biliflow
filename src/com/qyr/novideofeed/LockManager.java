package com.qyr.novideofeed;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * 锁机状态。状态存 SharedPreferences，服务被杀重启不丢。
 *
 * 触发顺序很关键：
 *  1) 先 addView 全屏悬浮窗 —— 唯一不受"后台启动限制"影响的方式，必须最先做
 *  2) 再尝试启动 LockActivity —— 能起来更好（能接管返回键），起不来无所谓
 *  3) 最后 lockNow() 熄屏 —— 需要设备管理员，没有就只是盖住
 */
public final class LockManager {

    private LockManager() {}

    public static boolean isLocked(Context c) {
        return Cfg.sp(c).getLong("lockUntil", 0L) > System.currentTimeMillis();
    }

    public static long leftMillis(Context c) {
        long left = Cfg.sp(c).getLong("lockUntil", 0L) - System.currentTimeMillis();
        return left < 0 ? 0 : left;
    }

    public static void begin(Context c, int swipes) {
        long now = System.currentTimeMillis();
        long until = now + Cfg.lockMinutes(c) * 60000L;
        Cfg.sp(c).edit()
                .putLong("lockUntil", until)
                .putLong("lockStart", now)
                .putInt("lockSwipes", swipes)
                .apply();
        Cfg.bumpLock(c);

        // 1) 全屏遮罩（最关键，必须第一个做）
        LockOverlay.show(c);

        // 2) 前台服务：维持通知 + 兜底维持遮罩
        try {
            Intent svc = new Intent(c, LockService.class);
            c.startForegroundService(svc);
        } catch (Throwable ignored) {
        }

        // 3) 熄屏（可选）
        boolean dimmed = false;
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName cn = new ComponentName(c, AdminReceiver.class);
            if (dpm != null && dpm.isAdminActive(cn)) {
                dpm.lockNow();
                dimmed = true;
            }
        } catch (Throwable ignored) {
        }

        if (!dimmed) {
            Banner.show(c, "已盖住屏幕。想直接熄屏，请回 App 激活「设备管理员」", 4000L);
        }
    }

    public static void clear(Context c) {
        Cfg.sp(c).edit().putLong("lockUntil", 0L).apply();
        LockOverlay.hide();
    }
}