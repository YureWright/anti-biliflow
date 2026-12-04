package com.qyr.bilifence;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/**
 * 无障碍服务。
 *
 * 关键修复：不能只靠界面变化事件。B 站视频流页面停住之后几十秒都不发一个
 * AccessibilityEvent（播放器画面自刷，不碰 UI 树），纯事件驱动会导致"识别不到"。
 * 所以这里用 Handler 每 450ms 主动轮询一次 getRootInActiveWindow()，
 * 事件只作为"立刻再评估一次"的加速器。
 */
public class FeedGuardService extends AccessibilityService {

    private static final String[] BILI_PKG = {"tv.danmaku.bili", "tv.danmaku.bilibilihd"};
    private static final String WECHAT_PKG = "com.tencent.mm";

    private static final long POLL_MS = 450L;
    private static final long EVENT_THROTTLE_MS = 300L;
    /** 锚点重叠率低于这个值，才认定换了视频。 */
    private static final double SWITCH_OVERLAP = 0.5;
    private static final int MIN_ANCHORS = 2;

    /** 离开视频流后多久确认「真离开」。用于过滤页面切换时的一两帧误判。 */
    private static final long LEAVE_GRACE_MS = 1200L;
    /** 分数低到这个程度，说明是明确的播放页/评论页，立刻清零，不等宽限。 */
    private static final int STRONG_LEAVE_SCORE = -3;
    /** 连续几帧判定为视频流才真正承认进入。防单帧误判直接开计数。 */
    private static final int FEED_CONFIRM_FRAMES = 2;

    private final Handler h = new Handler(Looper.getMainLooper());

    private long lastEvalAt = 0L;
    private long lastCountAt = 0L;
    private long enterFeedAt = 0L;

    private List<String> lastAnchors = null;
    private int count = 0;
    private boolean inFeed = false;
    private boolean polling = false;
    /** 最后一次确认「在视频流」的时间，用于判断离开多久了。 */
    private long lastFeedSeenAt = 0L;
    /** 连续判定为视频流的帧数，用于过滤单帧误判。 */
    private int feedStreak = 0;
    /** 当前前台平台：0=不关心，1=B站，2=微信视频号。 */
    private int curPlatform = 0;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!polling) return;
            try {
                tick(System.currentTimeMillis());
            } catch (Throwable ignored) {
            }
            // 微信的界面树很大，不在视频流里时降低扫描频率省电
            long delay = POLL_MS;
            if (curPlatform == FeedDetector.P_WECHAT && !inFeed) delay = 800L;
            if (polling) h.postDelayed(this, delay);
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        polling = true;
        h.removeCallbacks(pollTask);
        h.post(pollTask);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        polling = false;
        h.removeCallbacks(pollTask);
        LockOverlay.hide();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        polling = false;
        h.removeCallbacks(pollTask);
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 事件只做加速，真正的主力是轮询
        long now = System.currentTimeMillis();
        if (now - lastEvalAt < EVENT_THROTTLE_MS) return;
        try {
            tick(now);
        } catch (Throwable ignored) {
        }
    }

    /** 唯一的评估入口：事件和轮询都走这里。 */
    private void tick(long now) {
        DiagBus.heartbeat();
        if (now - lastEvalAt < 120L) return;
        lastEvalAt = now;

        // ---- 锁机中：只负责把遮罩维持住 ----
        if (LockManager.isLocked(this)) {
            count = 0;
            inFeed = false;
            lastAnchors = null;
            LockOverlay.ensure(this);
            return;
        }
        // 解锁后确保遮罩消失
        if (LockOverlay.isShowing()) LockOverlay.hide();

        AccessibilityNodeInfo root;
        try {
            root = getRootInActiveWindow();
        } catch (Throwable t) {
            return;
        }
        if (root == null) return;

        CharSequence pn = root.getPackageName();
        String pkg = pn == null ? "" : pn.toString();

        int platform = platformOf(pkg);
        curPlatform = platform;

        if (platform == 0) {
            // 退出 B 站 / 微信，或者微信但没开启视频号监控 = 明确离开，立刻清零
            if (count > 0) reset();
            if (inFeed) {
                inFeed = false;
                lastAnchors = null;
            }
            return;
        }

        evaluate(root, now, platform, pkg);
    }

    /** 判断前台属于哪个受监控的平台。微信要先看开关。 */
    private int platformOf(String pkg) {
        for (String p : BILI_PKG) if (p.equals(pkg)) return FeedDetector.P_BILI;
        if (WECHAT_PKG.equals(pkg) && Cfg.wechatEnabled(this)) return FeedDetector.P_WECHAT;
        return 0;
    }

    private void evaluate(AccessibilityNodeInfo root, long now, int platform, String pkg) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        FeedDetector.Result r = FeedDetector.evaluate(
                root, dm.widthPixels, dm.heightPixels, this, now, platform);

        if (Cfg.diag(this)) {
            DiagBus.publish(r.debug
                    + "\n\n前台：" + pkg
                    + "\n计数：" + count + " / " + Cfg.threshold(this)
                    + "\n轮询：" + POLL_MS + "ms");
        } else {
            // 不开诊断开关也留一条精简判据：出问题时用户只要回到 App 就能看到
            // 「是视频流吗 / 多少分 / 有几个锚点」，足以定位是哪一步没走通。
            DiagBus.publish((r.isFeed ? "▶ 视频流" : "— 非视频流")
                    + " · " + r.score + " 分 · 锚点 " + r.anchors.size() + " 个"
                    + "\n前台：" + pkg
                    + "\n计数：" + count + " / " + Cfg.threshold(this)
                    + "\n（想看逐项判据：打开下面的「实时判定」开关）");
        }

        // 停手太久 -> 归零（基准必须是「最后一次计数」）
        if (count > 0 && lastCountAt > 0 && now - lastCountAt > Cfg.resetSec(this) * 1000L) {
            reset();
        }

        if (!r.isFeed) {
            feedStreak = 0;
            // —— 退出视频流即清零 ——
            // 分两种：明确是播放页/评论页（分数很负）立刻清；
            // 模糊状态（可能在加载、可能有弹窗）给 1.2 秒宽限，避免一帧误判把计数打断。
            boolean strongLeave = r.score <= STRONG_LEAVE_SCORE;
            boolean expired = lastFeedSeenAt > 0 && now - lastFeedSeenAt > LEAVE_GRACE_MS;

            if (strongLeave || expired) {
                if (inFeed) {
                    inFeed = false;
                    lastAnchors = null;
                }
                if (count > 0) {
                    reset();
                    if (Cfg.diag(this)) {
                        DiagBus.publish(r.debug + "\n\n【计数已清零】原因："
                                + (strongLeave ? "离开了视频流（明确判定）" : "已离开 " + LEAVE_GRACE_MS + "ms"));
                    }
                }
            }
            return;
        }

        lastFeedSeenAt = now;
        feedStreak++;

        // 连续 N 帧都是视频流才算真进去，避免单帧误判就开始计数
        if (feedStreak < FEED_CONFIRM_FRAMES) return;

        if (!inFeed) {
            inFeed = true;
            enterFeedAt = now;
            lastAnchors = r.anchors;
            if (count == 0) {
                Cfg.bumpEnter(this);
                String where = curPlatform == FeedDetector.P_WECHAT ? "微信视频号" : "B 站视频流";
                Banner.show(this, "已进入 " + where + "，请做正事", 3200L);
                vibrate();
            }
            return;
        }

        if (r.anchors.size() < MIN_ANCHORS) return;
        if (lastAnchors == null || lastAnchors.size() < MIN_ANCHORS) {
            lastAnchors = r.anchors;
            return;
        }
        if (now - enterFeedAt < 900L) return;
        if (now - lastCountAt < 1100L) return;

        double ov = FeedDetector.overlap(lastAnchors, r.anchors);
        if (ov >= SWITCH_OVERLAP) {
            // 还是同一个视频：同步一次锚点，避免集合滞后漂移造成后面误判
            lastAnchors = r.anchors;
            return;
        }

        lastAnchors = r.anchors;
        lastCountAt = now;
        count++;
        Cfg.bumpSwipe(this);
        onSwipe();
    }

    private void onSwipe() {
        int max = Cfg.threshold(this);
        if (count >= max) {
            int c = count;
            reset();
            LockManager.begin(this, c);     // 内部会立刻弹全屏遮罩
        } else {
            Banner.show(this, "已划 " + count + " / " + max + "，再划 " + (max - count) + " 个自动锁机", 2600L);
        }
    }

    private void reset() {
        count = 0;
        lastCountAt = 0L;
        lastAnchors = null;
        lastFeedSeenAt = 0L;
        feedStreak = 0;
    }

    private void vibrate() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                v.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }
}