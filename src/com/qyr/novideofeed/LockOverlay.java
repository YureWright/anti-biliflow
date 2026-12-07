package com.qyr.novideofeed;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 全屏锁机遮罩。
 *
 * 为什么不用 Activity？Android 10+ 禁止后台应用启动 Activity，无障碍服务虽在豁免名单里，
 * 国产 ROM 仍会拦。悬浮窗（TYPE_APPLICATION_OVERLAY）只要有 SYSTEM_ALERT_WINDOW 授权，
 * 任何时刻都能 addView，不需要"后台弹出界面"权限，这是唯一可靠的方式。
 *
 * 遮罩会吃掉所有触摸，用户点不到下面的 B 站。
 */
public final class LockOverlay {

    private static final Handler H = new Handler(Looper.getMainLooper());

    private static View rootView;
    private static WindowManager wm;
    private static TextView tvCd;
    private static int lastSec = -1;

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            Context c = rootView == null ? null : rootView.getContext();
            if (c == null) return;
            if (!LockManager.isLocked(c)) {
                hide();
                return;
            }
            int sec = (int) Math.ceil(LockManager.leftMillis(c) / 1000.0);
            if (sec != lastSec && tvCd != null) {
                lastSec = sec;
                tvCd.setText(String.format("%02d:%02d", sec / 60, sec % 60));
            }
            H.postDelayed(this, 250L);
        }
    };

    private LockOverlay() {}

    public static boolean isShowing() {
        return rootView != null;
    }

    /** 幂等：已经在显示就直接返回。必须在主线程调用。 */
    public static void show(final Context ctx) {
        H.post(new Runnable() {
            @Override
            public void run() {
                final Context app = ctx.getApplicationContext();
                if (rootView != null) return;
                if (!Settings.canDrawOverlays(app)) {
                    Banner.show(app, "缺少悬浮窗权限，锁机界面无法显示，请回到 App 授权", 5000L);
                    return;
                }
                try {
                    wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                    if (wm == null) return;

                    float d = app.getResources().getDisplayMetrics().density;

                    LinearLayout box = new LinearLayout(app);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.setGravity(Gravity.CENTER);
                    box.setBackgroundColor(0xFF08080A);
                    box.setClickable(true);         // 吃掉触摸
                    box.setFocusable(true);
                    box.setKeepScreenOn(true);

                    TextView tag = new TextView(app);
                    tag.setText("STOP SCROLLING");
                    tag.setTextColor(0xFFFF4D4F);
                    tag.setTextSize(11f);
                    tag.setLetterSpacing(0.3f);
                    box.addView(tag);

                    TextView big = new TextView(app);
                    big.setText("别刷了");
                    big.setTextColor(Color.WHITE);
                    big.setTextSize(44f);
                    big.setTypeface(Typeface.DEFAULT_BOLD);
                    big.setPadding(0, (int) (18 * d), 0, 0);
                    box.addView(big);

                    TextView sub = new TextView(app);
                    int swipes = Math.max(1, Cfg.sp(app).getInt("lockSwipes", Cfg.threshold(app)));
                    int mins = Cfg.lockMinutes(app);
                    sub.setText("你连续上滑了 " + swipes + " 个视频流，先歇 " + mins + " 分钟。\n别急着划下一个，它不会跑。");
                    sub.setTextColor(0xB3FFFFFF);
                    sub.setTextSize(15f);
                    sub.setGravity(Gravity.CENTER);
                    sub.setLineSpacing((int) (4 * d), 1f);
                    sub.setPadding((int) (36 * d), (int) (14 * d), (int) (36 * d), 0);
                    box.addView(sub);

                    tvCd = new TextView(app);
                    tvCd.setTextColor(Color.WHITE);
                    tvCd.setTextSize(64f);
                    tvCd.setTypeface(Typeface.MONOSPACE);
                    tvCd.setText("--:--");
                    tvCd.setPadding(0, (int) (42 * d), 0, 0);
                    box.addView(tvCd);

                    TextView hint = new TextView(app);
                    hint.setText("时间到自动解锁");
                    hint.setTextColor(0x66FFFFFF);
                    hint.setTextSize(12f);
                    hint.setPadding(0, (int) (6 * d), 0, 0);
                    box.addView(hint);

                    View line = new View(app);
                    LinearLayout.LayoutParams lineLp =
                            new LinearLayout.LayoutParams((int) (60 * d), (int) (2 * d));
                    lineLp.topMargin = (int) (46 * d);
                    line.setBackgroundColor(0xFFFF4D4F);
                    box.addView(line, lineLp);

                    TextView foot = new TextView(app);
                    foot.setText("今日第 " + Cfg.todayLock(app) + " 次拦截    累计 " + Cfg.totalLock(app) + " 次");
                    foot.setTextColor(0x80FFFFFF);
                    foot.setTextSize(12f);
                    foot.setPadding(0, (int) (22 * d), 0, 0);
                    box.addView(foot);

                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                    | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                            PixelFormat.OPAQUE);
                    lp.gravity = Gravity.TOP | Gravity.START;
                    lp.x = 0;
                    lp.y = 0;
                    // FLAG_LAYOUT_NO_LIMITS 已足够覆盖状态栏；不调用 API 30 的 setFitInsetsTypes，
                    // 否则 Android 11 以下会 NoSuchMethodError，导致遮罩反而加不上。

                    wm.addView(box, lp);
                    rootView = box;
                    lastSec = -1;

                    H.removeCallbacks(TICK);
                    H.post(TICK);

                    // 同时在任务列表里也留一个界面（可选，起不来也不影响上层遮罩）
                    try {
                        android.content.Intent i = new android.content.Intent(app, LockActivity.class);
                        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                        app.startActivity(i);
                    } catch (Throwable ignored) {
                        // 后台启动被拦是正常的，遮罩已经在盖了
                    }
                } catch (Throwable t) {
                    Banner.show(app, "锁机界面创建失败：" + t.getClass().getSimpleName(), 5000L);
                }
            }
        });
    }

    /** 幂等关闭。 */
    public static void hide() {
        H.post(new Runnable() {
            @Override
            public void run() {
                H.removeCallbacks(TICK);
                if (rootView != null && wm != null) {
                    try {
                        wm.removeView(rootView);
                    } catch (Throwable ignored) {
                    }
                }
                rootView = null;
                tvCd = null;
                lastSec = -1;
            }
        });
    }

    /** 锁机期间反复调用，保证遮罩还在（防止被系统回收）。 */
    public static void ensure(Context c) {
        if (LockManager.isLocked(c) && !isShowing()) show(c);
        if (!LockManager.isLocked(c) && isShowing()) hide();
    }
}