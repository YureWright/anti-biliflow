package com.qyr.novideofeed;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * 锁机界面（Activity 版）。
 * 现在它只作为「能起来就更爽」的补充：能接管返回键、能在任务列表里出现。
 * 真正保证盖住屏幕的是 LockOverlay 的全屏悬浮窗。
 */
public class LockActivity extends Activity {

    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView tvCd;
    private int lastSec = -1;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!LockManager.isLocked(LockActivity.this)) {
                finish();
                return;
            }
            int sec = (int) Math.ceil(LockManager.leftMillis(LockActivity.this) / 1000.0);
            if (sec != lastSec) {
                lastSec = sec;
                tvCd.setText(String.format("%02d:%02d", sec / 60, sec % 60));
            }
            h.postDelayed(this, 300L);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!LockManager.isLocked(this)) {
            finish();
            return;
        }
        try {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } catch (Throwable ignored) {
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        setContentView(R.layout.activity_lock);

        tvCd = (TextView) findViewById(R.id.tvCountdown);
        TextView sub = (TextView) findViewById(R.id.tvSub);
        TextView foot = (TextView) findViewById(R.id.tvFoot);

        int swipes = Math.max(1, Cfg.sp(this).getInt("lockSwipes", Cfg.threshold(this)));
        int mins = Cfg.lockMinutes(this);
        sub.setText("你连续上滑了 " + swipes + " 个视频流，先歇 " + mins + " 分钟。\n别急着划下一个，它不会跑。");
        foot.setText("今日第 " + Cfg.todayLock(this) + " 次拦截    累计 " + Cfg.totalLock(this) + " 次");

        h.post(tick);
    }

    @Override
    public void onBackPressed() {
        // 故意不响应
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU) return true;
        return super.dispatchKeyEvent(e);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!LockManager.isLocked(this)) finish();
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacks(tick);
        super.onDestroy();
    }
}