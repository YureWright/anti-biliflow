package com.qyr.novideofeed;

/**
 * 像素级「整屏翻页」检测器（纯逻辑，无 Android 依赖，可离线测）。
 *
 * 为什么文本指纹在视频流里失效：视频画面是 SurfaceView/自绘，无障碍树里读不到，
 * 标题又常常是图片。所以只能看屏幕实际发出的光。
 *
 * 原理：短视频流的翻页 = 整屏内容在约 200~400ms 内被整体替换。
 * 视频播放中的画面变化是「部分像素、中低幅度、持续」的，降采样后帧差通常 0.2~0.6；
 * 翻页瞬间帧差飙到接近 1.0。
 *
 * 判定：当前帧差 > SPIKE 且上一帧差 < SPIKE（标准上升沿）→ 计一次翻页。
 * 冷却 800ms 防止同一次翻页被中间帧反复计。
 *
 * 已知局限：视频内部的快速镜头切换也可能产生上升沿，会被计一次。
 * 但短视频流里「滑动翻页」远比「单视频内转场」密集，且阈值可调；
 * 这是「不读文本、不改版也不失效」的代价，真机数据回来后再收紧。
 */
public final class PixelFlipDetector {

    public static final double SPIKE = 0.72;
    public static final long COOLDOWN_MS = 800;
    public static final long MAX_GAP_MS = 1200;

    private final int w, h;
    private byte[] prev;
    private long prevAt = -1;
    private long lastFlipAt = -1;
    private boolean prevSpike = false;
    private double lastDiff = 0;

    public PixelFlipDetector(int w, int h) {
        this.w = w;
        this.h = h;
    }

    /** 窗口切换 / 进入新页面时调用，避免跨页面比较。 */
    public void reset() {
        prev = null;
        prevAt = -1;
        prevSpike = false;
        // 必须重置冷却，否则「切窗口后立刻翻页」会被上一次的冷却误吞
        lastFlipAt = -1;
    }

    /** 最近一次的帧差比例，用于诊断面板。 */
    public double lastDiff() {
        return lastDiff;
    }

    /** 喂入一帧灰度图（w*h）。返回 true 表示检测到一次整屏翻页。 */
    public boolean onFrame(byte[] gray, long now) {
        if (gray == null || gray.length != w * h) return false;
        if (prev == null) {
            prev = gray.clone();
            prevAt = now;
            prevSpike = false;
            return false;
        }
        long dt = now - prevAt;
        if (dt <= 0) return false;
        // 两帧隔太久说明中间停过 / 切走了，不跨这个间隔比较
        if (dt > MAX_GAP_MS) {
            prev = gray.clone();
            prevAt = now;
            prevSpike = false;
            return false;
        }

        double diff = diffRatio(prev, gray);
        lastDiff = diff;
        boolean spike = diff > SPIKE;
        boolean rising = spike && !prevSpike;

        prev = gray.clone();
        prevAt = now;
        prevSpike = spike;

        if (rising && (lastFlipAt < 0 || now - lastFlipAt >= COOLDOWN_MS)) {
            lastFlipAt = now;
            return true;
        }
        return false;
    }

    /** 像素差异比例：亮度差 > 30 的像素占比。 */
    public static double diffRatio(byte[] a, byte[] b) {
        int n = a.length;
        int changed = 0;
        for (int i = 0; i < n; i++) {
            int d = (a[i] & 0xff) - (b[i] & 0xff);
            if (d < 0) d = -d;
            if (d > 30) changed++;
        }
        return changed / (double) n;
    }
}
