package com.qyr.novideofeed;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashSet;
import java.util.Set;

/**
 * 唯一的核心服务。
 *
 * 三条通道盯「整屏翻页」，按优先级：
 *   P. 像素通道（API 30+）：无障碍服务自带 takeScreenshot()，不额外弹授权。
 *      整屏帧差上升沿 = 翻页。这是唯一能吃到视频画面的通道，
 *      也是唯一对微信视频号有效的通道。
 *   A. 滚动事件：|scrollDeltaY| 达到 55% 屏高，或列表索引跳变。
 *   B. 文本指纹：整屏文本相似度暴跌。短视频流里基本读不到文本，
 *      这条只作为低版本/截图失败时的兜底。
 *
 * 三条通道共享 doFlip 的冷却，同一次翻页不会重复计数。
 */
public class FeedGuardService extends AccessibilityService {

    private static final long POLL_MS = 400L;
    private static final long SHOT_MS = 150L;
    private static final long FLIP_COOLDOWN_MS = 1000L;

    private static final double BIG_CHANGE_SIM = 0.45;
    private static final double FLIP_RATIO = 0.55;

    private static final int PW = 64, PH = 112;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final PixelFlipDetector pixel = new PixelFlipDetector(PW, PH);

    private String curPkg;
    private long lastFlipAt = 0L;
    private long lastBannerAt = 0L;

    private Set<String> prevSig;
    private long prevSigAt = 0L;

    private int changeEvents = 0;
    private long changeWindowAt = 0L;
    private int changeRate = 0;

    private int scrollEvents = 0;
    private int shotOk = 0;
    private int shotFail = 0;
    private int lastShotErr = -1;
    private String lastWhy = "-";

    private int screenH = 1920;
    private boolean shooting = false;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (Throwable ignored) {
            }
            h.postDelayed(this, POLL_MS);
        }
    };

    private final Runnable shooter = new Runnable() {
        @Override
        public void run() {
            try {
                if (canShoot()) captureOnce();
            } catch (Throwable ignored) {
            }
            h.postDelayed(this, SHOT_MS);
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        screenH = Math.max(1, getResources().getDisplayMetrics().heightPixels);
        DiagBus.heartbeat();
        DiagBus.publish("服务已启动，等待目标应用…");

        // takeScreenshot 需要 CAPABILITY_CAN_TAKE_SCREENSHOT。
        // API 33+ 已由 xml 的 android:canTakeScreenshot="true" 声明；
        // API 30-32 没有公开 setter，capabilities 是 @hide 字段，只能反射写。
        // 只有 XML 没生效时才反射，避免重复 setServiceInfo 打断事件流。
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                AccessibilityServiceInfo info = getServiceInfo();
                if ((info.getCapabilities()
                        & AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) == 0) {
                    int cap = info.getCapabilities()
                            | AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT;
                    try {
                        java.lang.reflect.Method m = AccessibilityServiceInfo.class
                                .getDeclaredMethod("setCapabilities", int.class);
                        m.setAccessible(true);
                        m.invoke(info, cap);
                    } catch (Throwable noSetter) {
                        java.lang.reflect.Field f = AccessibilityServiceInfo.class
                                .getDeclaredField("capabilities");
                        f.setAccessible(true);
                        f.setInt(info, cap);
                    }
                    setServiceInfo(info);
                }
            } catch (Throwable ignored) {
            }
        }

        h.removeCallbacks(poll);
        h.removeCallbacks(shooter);
        h.post(poll);
        h.post(shooter);
    }

    private boolean canShoot() {
        return Build.VERSION.SDK_INT >= 30
                && !LockManager.isLocked(this)
                && Cfg.isWatched(this, curPkg)
                && !shooting;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        DiagBus.heartbeat();

        int type = e.getEventType();
        CharSequence pn = e.getPackageName();
        String pkg = pn == null ? null : pn.toString();

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // 任何窗口/页面切换都重置基准：进入新页面的第一帧只存不比较。
            // 否则「从聊天列表进视频号」会被当成一次整屏翻页。
            if (pkg != null && !pkg.equals(curPkg)) {
                curPkg = pkg;
            }
            if (!Cfg.isWatched(this, pkg)) {
                SignalHub.reset();
            }
            pixel.reset();
            prevSig = null;
            return;
        }

        if (pkg == null) pkg = curPkg;
        if (!Cfg.isWatched(this, pkg)) return;
        if (LockManager.isLocked(this)) return;

        if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            handleScroll(e);
        } else if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            changeEvents++;
        }
    }

    /** 通道 A：滚动事件里的位移量。 */
    private void handleScroll(AccessibilityEvent e) {
        scrollEvents++;
        CharSequence pn = e.getPackageName();
        if (pn != null && pn.length() > 0) curPkg = pn.toString();

        int dy = 0;
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                dy = e.getScrollDeltaY();
            } catch (Throwable ignored) {
            }
        }
        if (dy == 0) {
            int from = -1, to = -1;
            try {
                from = e.getFromIndex();
                to = e.getToIndex();
            } catch (Throwable ignored) {
            }
            if (from >= 0 && to >= 0 && to - from >= 1) {
                doFlip("列表索引 " + from + "→" + to);
            }
            return;
        }
        if (Math.abs(dy) < screenH * FLIP_RATIO) return;
        doFlip("滚动 " + dy + "px");
    }

    /** 通道 B：整屏文本指纹（低版本/截图失败时的兜底）。 */
    private void tick() {
        DiagBus.heartbeat();
        long now = System.currentTimeMillis();

        if (now - changeWindowAt >= 3000L) {
            changeRate = changeEvents * 1000 / Math.max(1, (int) (now - changeWindowAt));
            changeEvents = 0;
            changeWindowAt = now;
        }

        String pkgBefore = curPkg;
        try {
            AccessibilityNodeInfo root0 = getRootInActiveWindow();
            if (root0 != null) {
                CharSequence p = root0.getPackageName();
                if (p != null && p.length() > 0) curPkg = p.toString();
                root0.recycle();
            }
        } catch (Throwable ignored) {
        }
        // 不依赖 TYPE_WINDOW_STATE_CHANGED 也能发现「切走/切进」：
        // 只要包名变了，就清空基准，跨页面不比较。否则进微信的第一帧会被当成整屏翻页。
        if (pkgBefore != null && !pkgBefore.equals(curPkg)) {
            prevSig = null;
            pixel.reset();
        }

        boolean watched = Cfg.isWatched(this, curPkg);
        boolean locked = LockManager.isLocked(this);

        if (locked) {
            LockOverlay.ensure(this);
            publish("已锁机 · " + Cfg.appLabel(curPkg));
            return;
        }

        if (SignalHub.expire(now, Cfg.chainBreakMs(this))) {
            prevSig = null;
        }

        if (!watched) {
            SignalHub.reset();
            publish("待机 · 当前 " + (curPkg == null ? "无" : curPkg));
            return;
        }

        Set<String> sig = snapshot();
        if (sig != null && prevSig != null && !sig.isEmpty() && !prevSig.isEmpty()) {
            long dt = now - prevSigAt;
            if (dt > 0 && dt <= 1600L) {
                double sim = SignalHub.jaccard(prevSig, sig);
                int diff = Math.abs(sig.size() - prevSig.size());
                int allowDiff = Math.max(6, prevSig.size() / 2);
                if (sim < BIG_CHANGE_SIM && diff <= allowDiff) {
                    doFlip("整屏换页 sim=" + String.format("%.2f", sim));
                }
            }
        }
        if (sig != null) {
            prevSig = sig;
            prevSigAt = now;
        }

        publish("▶ " + Cfg.appLabel(curPkg)
                + " · 翻页 " + SignalHub.flips() + "/" + Cfg.threshold(this)
                + " · 指纹 " + (sig == null ? 0 : sig.size())
                + " · 滚动 " + scrollEvents
                + " · 帧差 " + String.format("%.2f", pixel.lastDiff())
                + " · 截图 " + shotOk + "/" + shotFail
                + (shotFail > 0 ? "(err" + lastShotErr + ")" : "")
                + " · 上次 " + lastWhy);
    }

    /** 通道 P：截屏 + 像素翻页检测。 */
    private void captureOnce() {
        shooting = true;
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult result) {
                            shotOk++;
                            Bitmap bmp = null;
                            try {
                                bmp = Bitmap.wrapHardwareBuffer(
                                        result.getHardwareBuffer(), result.getColorSpace());
                                if (bmp != null) {
                                    Bitmap small = Bitmap.createScaledBitmap(bmp, PW, PH, true);
                                    byte[] gray = toGray(small);
                                    small.recycle();
                                    if (pixel.onFrame(gray, System.currentTimeMillis())) {
                                        doFlip("像素翻页");
                                    }
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                if (bmp != null) {
                                    try {
                                        bmp.recycle();
                                    } catch (Throwable ignored) {
                                    }
                                }
                                try {
                                    result.getHardwareBuffer().close();
                                } catch (Throwable ignored) {
                                }
                                shooting = false;
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            shotFail++;
                            lastShotErr = errorCode;
                            shooting = false;
                        }
                    });
        } catch (Throwable ignored) {
            shotFail++;
            shooting = false;
        }
    }

    private byte[] toGray(Bitmap bmp) {
        int w = bmp.getWidth(), hgt = bmp.getHeight();
        int[] px = new int[w * hgt];
        bmp.getPixels(px, 0, w, 0, 0, w, hgt);
        byte[] gray = new byte[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
            gray[i] = (byte) ((r * 77 + g * 150 + b * 29) >> 8);
        }
        return gray;
    }

    /** 记一次翻页，必要时锁机。 */
    private void doFlip(String why) {
        long now = System.currentTimeMillis();
        if (now - lastFlipAt < FLIP_COOLDOWN_MS) return;
        lastFlipAt = now;
        lastWhy = why;

        SignalHub.Verdict v = SignalHub.onFlip(now, Cfg.threshold(this), Cfg.chainBreakMs(this));
        Cfg.bumpSwipe(this);

        String label = Cfg.appLabel(curPkg);

        if (v.lock) {
            SignalHub.reset();
            prevSig = null;
            LockManager.begin(this, v.flips);
            Banner.show(this, label + " 连刷 " + v.flips + " 个 · 锁机 " + Cfg.lockMinutes(this) + " 分钟", 4000L);
            DiagBus.publish("锁机 · " + label + " · " + why);
            return;
        }

        if (now - lastBannerAt > 800L) {
            lastBannerAt = now;
            Banner.show(this, label + " · 你在视频流里 " + v.flips + "/" + Cfg.threshold(this), 1600L);
        }
        DiagBus.publish("▶ " + label + " · " + v.flips + "/" + Cfg.threshold(this) + " · " + why);
    }

    private Set<String> snapshot() {
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable ignored) {
        }
        if (root == null) return null;
        Set<String> set = new HashSet<String>();
        try {
            collect(root, set, 0);
        } catch (Throwable ignored) {
        }
        try {
            root.recycle();
        } catch (Throwable ignored) {
        }
        return set;
    }

    private void collect(AccessibilityNodeInfo n, Set<String> set, int depth) {
        if (n == null || depth > 22 || set.size() > 110) return;
        CharSequence t = n.getText();
        if (t == null) t = n.getContentDescription();
        if (t != null) {
            String s = t.toString().trim();
            if (s.length() >= 5 && s.length() <= 60) set.add(s);
        }
        int cnt = n.getChildCount();
        for (int i = 0; i < cnt; i++) {
            AccessibilityNodeInfo c = null;
            try {
                c = n.getChild(i);
            } catch (Throwable ignored) {
            }
            if (c != null) {
                collect(c, set, depth + 1);
                try {
                    c.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void publish(String s) {
        if (Cfg.diag(this)) {
            DiagBus.publish(s + "\n包名: " + (curPkg == null ? "未识别" : curPkg));
        }
    }

    @Override
    public void onInterrupt() {
        // 系统要求实现，无实际用途
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(poll);
        h.removeCallbacks(shooter);
        super.onDestroy();
    }
}
