package com.qyr.novideofeed;

import android.accessibilityservice.AccessibilityService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashSet;
import java.util.Set;

/**
 * 唯一的核心服务。
 *
 * 两条通道同时盯「整屏翻页」：
 *   A. 滚动事件：|scrollDeltaY| 达到 55% 屏高，直接算一页
 *   B. 内容指纹：每 400ms 采一次整屏文本，若「几乎全换」且「数量没暴涨」，
 *      算一页。用来兜住那些不发滚动事件的 App（微信自研渲染最典型）
 *
 * 判断"是不是刷"交给 SignalHub；本类只负责采信号和动手锁机。
 */
public class FeedGuardService extends AccessibilityService {

    /** 轮询间隔。事件只当加速器，主要靠主动扫描，否则会"切出去再切回来才认得出"。 */
    private static final long POLL_MS = 400L;

    /** 两次翻页之间的最小间隔，防止 A/B 两通道把同一次翻页记两遍。 */
    private static final long FLIP_COOLDOWN_MS = 1000L;

    /**
     * 整屏文本相似度低于此值，认为整屏被换掉了。
     * 只统计长度 ≥ 5 的文本（标题、文案），UI 短词（关注/点赞/收藏/分享）被排除，
     * 否则固定 UI 词会把相似度顶到 0.33~0.4，永远压不到阈值以下。
     */
    private static final double BIG_CHANGE_SIM = 0.45;

    /** 翻页要求：整屏位移达到屏高的这个比例。 */
    private static final double FLIP_RATIO = 0.55;

    private final Handler h = new Handler(Looper.getMainLooper());

    private String curPkg;
    private long lastFlipAt = 0L;
    private long lastBannerAt = 0L;

    private Set<String> prevSig;
    private long prevSigAt = 0L;

    private int changeEvents = 0;
    private long changeWindowAt = 0L;
    private int changeRate = 0;

    private int scrollEvents = 0;
    private int lastSigSize = 0;
    private String lastWhy = "-";

    private int screenH = 1920;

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

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        screenH = Math.max(1, getResources().getDisplayMetrics().heightPixels);
        DiagBus.heartbeat();
        DiagBus.publish("服务已启动，等待目标应用…");
        h.removeCallbacks(poll);
        h.post(poll);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        DiagBus.heartbeat();

        int type = e.getEventType();
        CharSequence pn = e.getPackageName();
        String pkg = pn == null ? null : pn.toString();

        // 包名切换：离开受管应用立刻清零
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (pkg != null && !pkg.equals(curPkg)) {
                curPkg = pkg;
                if (!Cfg.isWatched(this, pkg)) {
                    SignalHub.reset();
                }
            }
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
            // 很多 App 根本不填位移量。退一步看"第一个可见项"的索引有没有跳变：
            // RecyclerView 系会在事件里带 from/to index，翻一页就是 index 整体前进。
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
        if (Math.abs(dy) < screenH * FLIP_RATIO) return;   // 小位移=看评论，不算翻页
        doFlip("滚动 " + dy + "px");
    }

    /** 通道 B：整屏指纹是否被换掉。 */
    private void tick() {
        DiagBus.heartbeat();
        long now = System.currentTimeMillis();

        // 内容变化速率（每 3 秒算一次）
        if (now - changeWindowAt >= 3000L) {
            changeRate = changeEvents * 1000 / Math.max(1, (int) (now - changeWindowAt));
            changeEvents = 0;
            changeWindowAt = now;
        }

        // 每次轮询都用当前活动窗口刷新包名。
        // 只在 null 时读一次是不够的：一旦启动时读到的是桌面，而窗口事件又没带包名，
        // curPkg 会永远错下去，导致每轮都判成"不在受管应用"并清零计数 ——
        // 表现出来就是"有提示（来自滚动事件），但数字一直是 1/3"。
        try {
            AccessibilityNodeInfo root0 = getRootInActiveWindow();
            if (root0 != null) {
                CharSequence p = root0.getPackageName();
                if (p != null && p.length() > 0) curPkg = p.toString();
                root0.recycle();
            }
        } catch (Throwable ignored) {
        }

        boolean watched = Cfg.isWatched(this, curPkg);
        boolean locked = LockManager.isLocked(this);

        if (locked) {
            LockOverlay.ensure(this);
            publish("已锁机 · " + Cfg.appLabel(curPkg));
            return;
        }

        // 串超时清零（这就是"退出视频流计数清零"的机制）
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
                // 相似度崩了、而且不是"突然多出一大堆文本"（那是打开了评论区/弹幕面板），才算换页
                if (sim < BIG_CHANGE_SIM && diff <= allowDiff) {
                    doFlip("整屏换页 sim=" + String.format("%.2f", sim));
                }
            }
        }
        if (sig != null) {
            prevSig = sig;
            prevSigAt = now;
        }

        lastSigSize = sig == null ? 0 : sig.size();
        publish("▶ " + Cfg.appLabel(curPkg)
                + " · 翻页 " + SignalHub.flips() + "/" + Cfg.threshold(this)
                + " · 指纹 " + lastSigSize
                + " · 滚动事件 " + scrollEvents
                + " · 变化 " + changeRate + "/s"
                + " · 上次 " + lastWhy);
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

        // 第一次翻页就提示：进了流就应该知道自己在流里
        if (now - lastBannerAt > 800L) {
            lastBannerAt = now;
            Banner.show(this, label + " · 你在视频流里 " + v.flips + "/" + Cfg.threshold(this), 1600L);
        }
        DiagBus.publish("▶ " + label + " · " + v.flips + "/" + Cfg.threshold(this) + " · " + why);
    }

    /** 采一屏文本指纹。 */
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
            // 只收"像标题/文案"的文本。短词基本都是按钮（关注/点赞/收藏/分享），
            // 翻页前后都不变，会把相似度垫高，导致翻页永远压不到阈值以下。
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
        super.onDestroy();
    }
}
