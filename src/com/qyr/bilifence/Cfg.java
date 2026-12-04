package com.qyr.bilifence;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 全局配置与统计读写。 */
public final class Cfg {

    public static final String NAME = "bilifence";
    public static final String PKG = "com.qyr.bilifence";

    private Cfg() {}

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static int threshold(Context c) {
        return clamp(sp(c).getInt("threshold", 3), 1, 99);
    }

    public static int lockMinutes(Context c) {
        return clamp(sp(c).getInt("lockMinutes", 5), 1, 120);
    }

    public static int resetSec(Context c) {
        return clamp(sp(c).getInt("resetSec", 180), 10, 3600);
    }

    public static boolean diag(Context c) {
        return sp(c).getBoolean("diag", false);
    }

    /** 是否同时监控微信视频号。默认关闭，避免微信里到处误判。 */
    public static boolean wechatEnabled(Context c) {
        return sp(c).getBoolean("wechatEnabled", false);
    }

    public static String excludeWords(Context c) {
        return sp(c).getString("excludeWords", "发个友善的弹幕|说点什么|写评论|善语结善缘|简介|相关推荐");
    }

    public static String forceWords(Context c) {
        return sp(c).getString("forceWords", "");
    }

    /** 把 "a|b|c" 或 "a,b,c" 拆成数组，去空白。 */
    public static String[] split(String s) {
        if (s == null) return new String[0];
        String[] raw = s.split("[|,，\\s]+");
        StringBuilder sb = new StringBuilder();
        for (String r : raw) {
            if (r != null && r.trim().length() > 0) sb.append(r.trim()).append('\u0001');
        }
        if (sb.length() == 0) return new String[0];
        return sb.toString().split("\u0001");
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