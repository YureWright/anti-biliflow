package com.qyr.novideofeed;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/** 顶部小胶囊提醒条（悬浮窗实现，不打断操作）。 */
public final class Banner {

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static View cur;
    private static WindowManager wm;

    private Banner() {}

    private static Runnable removeTask = new Runnable() {
        @Override
        public void run() {
            remove();
        }
    };

    public static void show(Context c, String text, long ms) {
        final Context app = c.getApplicationContext();
        if (!Settings.canDrawOverlays(app)) return;
        H.post(new Runnable() {
            @Override
            public void run() {
                try {
                    remove();
                    wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                    if (wm == null) return;

                    TextView tv = new TextView(app);
                    tv.setText(text);
                    tv.setTextColor(Color.WHITE);
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                    tv.setGravity(Gravity.CENTER);
                    tv.setPadding(dp(app, 18), dp(app, 11), dp(app, 18), dp(app, 11));

                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(0xF214141A);
                    bg.setCornerRadius(dp(app, 26));
                    bg.setStroke(dp(app, 1), 0x33FFFFFF);
                    tv.setBackground(bg);
                    tv.setElevation(dp(app, 8));

                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                            android.graphics.PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                    lp.y = dp(app, 96);

                    wm.addView(tv, lp);
                    cur = tv;
                    H.removeCallbacks(removeTask);
                    H.postDelayed(removeTask, ms);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public static void remove() {
        H.removeCallbacks(removeTask);
        try {
            if (cur != null && wm != null) wm.removeView(cur);
        } catch (Throwable ignored) {
        }
        cur = null;
    }

    static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}