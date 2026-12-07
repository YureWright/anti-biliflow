package com.qyr.novideofeed;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 全局配置与统计读写。 */
public final class Cfg {

    public static final String NAME = "novideofeed";

    private Cfg() {}

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** 连续翻页达到几次触发拦截。 */
    public static int threshold(Context c) {
        return clamp(sp(c).getInt("threshold", 3), 1, 50);
    }

    /** 锁机时长（分钟）。 */
    public static int lockMinutes(Context c) {
        return clamp(sp(c).getInt("lockMinutes", 5), 1, 180);
    }

    /**
     * 判定「在刷」的相邻翻页间隔上限（毫秒）。
     * 两次翻页间隔超过这个值，就认为你在认真看，连续计数清零重来。
     * 默认 8 秒：刷的人 3 秒一个，找东西的人会停在某页看十几秒。
     */
    public static int gapLimitMs(Context c) {
        return clamp(sp(c).getInt("gapLimitMs", 8000), 1500, 60000);
    }

    /** 多久没翻页就断开这一串（毫秒）。 */
    public static int chainBreakMs(Context c) {
        return clamp(sp(c).getInt("chainBreakMs", 15000), 3000, 300000);
    }

    public static boolean diag(Context c) {
        return sp(c).getBoolean("diag", true);
    }

    // ---------------- 受管应用 ----------------

    public static boolean onBili(Context c)   { return sp(c).getBoolean("onBili", true); }
    public static boolean onDouyin(Context c) { return sp(c).getBoolean("onDouyin", true); }
    public static boolean onXhs(Context c)    { return sp(c).getBoolean("onXhs", true); }
    public static boolean onWechat(Context c) { return sp(c).getBoolean("onWechat", true); }

    public static void setApp(Context c, String key, boolean v) {
        sp(c).edit().putBoolean(key, v).apply();
    }

    /** 该包名是否在受管范围。 */
    public static boolean isWatched(Context c, String pkg) {
        if (pkg == null) return false;
        if (("tv.danmaku.bili".equals(pkg) || "tv.danmaku.bilibilihd".equals(pkg))) return onBili(c);
        if ("com.ss.android.ugc.aweme".equals(pkg) || "com.ss.android.ugc.aweme.lite".equals(pkg)) return onDouyin(c);
        if ("com.xingin.xhs".equals(pkg)) return onXhs(c);
        if ("com.tencent.mm".equals(pkg)) return onWechat(c);
        return false;
    }

    /** 应用中文名（用于提示文案）。 */
    public static String appLabel(String pkg) {
        if (pkg == null) return "视频流";
        if (pkg.startsWith("tv.danmaku.bili")) return "B站";
        if (pkg.startsWith("com.ss.android.ugc.aweme")) return "抖音";
        if ("com.xingin.xhs".equals(pkg)) return "小红书";
        if ("com.tencent.mm".equals(pkg)) return "视频号";
        return "视频流";
    }

    public static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ---------------- 统计 ----------------

    public static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    private static void roll(Context c) {
        SharedPreferences p = sp(c);
        String d = p.getString("statDate", "");
        String now = today();
        if (!now.equals(d)) {
            p.edit()
                    .putString("statDate", now)
                    .putInt("todayEnter", 0)
                    .putInt("todaySwipe", 0)
                    .putInt("todayLock", 0)
                    .apply();
        }
    }

    public static void bumpEnter(Context c) {
        roll(c);
        SharedPreferences p = sp(c);
        p.edit().putInt("todayEnter", p.getInt("todayEnter", 0) + 1).apply();
    }

    public static void bumpSwipe(Context c) {
        roll(c);
        SharedPreferences p = sp(c);
        p.edit().putInt("todaySwipe", p.getInt("todaySwipe", 0) + 1).apply();
    }

    public static void bumpLock(Context c) {
        roll(c);
        SharedPreferences p = sp(c);
        p.edit()
                .putInt("todayLock", p.getInt("todayLock", 0) + 1)
                .putInt("totalLock", p.getInt("totalLock", 0) + 1)
                .apply();
    }

    public static int todayEnter(Context c) { roll(c); return sp(c).getInt("todayEnter", 0); }
    public static int todaySwipe(Context c) { roll(c); return sp(c).getInt("todaySwipe", 0); }
    public static int todayLock(Context c) { roll(c); return sp(c).getInt("todayLock", 0); }
    public static int totalLock(Context c) { return sp(c).getInt("totalLock", 0); }
}
