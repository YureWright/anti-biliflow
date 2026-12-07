package com.qyr.novideofeed;

import java.util.Set;

/**
 * 2.0 的判定核心：只看「行为」，不看「页面长什么样」。
 *
 * 1.x 的思路是识别页面身份（这是 B 站视频流吗？），所以每换一个 App、每改一次版
 * 都要补一套词表和否决，永远补不完。2.0 反过来：不管你在哪个 App，
 * 只问「你是不是在做『连续整屏翻页』这个动作」。
 *
 * 整屏翻页是所有短视频流的物理共同点：
 *   - 抖音/B站/视频号：一次上滑，整屏换成下一个视频
 *   - 小红书双列：一次上滑，整行（两卡）换成下一行
 * 而评论区、搜索结果、聊天记录、文章正文都是"小位移滚动"，位移幅度到不了整屏，
 * 天然不会被计入。所以这里不需要任何页面特征、不用读文案、也不用管 App 是谁。
 *
 * 计数规则：
 *   - 相邻两次翻页间隔 <= gapLimit（默认 8 秒）→ 认为在"刷"，连续计数 +1
 *   - 间隔超过 gapLimit → 认为你在认真看，这串断掉，从 1 重新数
 *   - 超过 chainBreak（默认 15 秒）没有任何翻页 → 整串清零
 * 这条规则让"认真看一部电影/一篇攻略"永远不会触发，因为它不产生连续快翻。
 */
public final class SignalHub {

    /** 一次翻页的判定结果。 */
    public static final class Verdict {
        public final boolean counted;   // 这次翻页是否计入
        public final int flips;         // 当前连续计数
        public final int gapMs;         // 距上次翻页的间隔，-1 表示这是串首
        public final boolean lock;      // 是否该锁机
        public final String note;       // 诊断说明

        Verdict(boolean counted, int flips, int gapMs, boolean lock, String note) {
            this.counted = counted;
            this.flips = flips;
            this.gapMs = gapMs;
            this.lock = lock;
            this.note = note;
        }
    }

    /** -1 表示"还没翻过"。不能用 0 当哨兵：0 也是合法时间戳，会把串首误判成很多次。 */
    private static long lastFlipAt = -1L;
    private static int flips = 0;

    private SignalHub() {}

    public static synchronized void reset() {
        lastFlipAt = -1L;
        flips = 0;
    }

    public static synchronized int flips() {
        return flips;
    }

    public static synchronized long lastFlipAt() {
        return lastFlipAt;
    }

    /** 超时无翻页则清零（服务定时调用）。 */
    public static synchronized boolean expire(long now, int chainBreakMs) {
        if (lastFlipAt >= 0 && now - lastFlipAt > chainBreakMs) {
            lastFlipAt = -1L;
            flips = 0;
            return true;
        }
        return false;
    }

    /**
     * 记一次整屏翻页。
     *
     * @param now         当前时间戳
     * @param threshold   达到几次锁机
     * @param gapLimitMs  相邻翻页的间隔上限，超过则视为"在认真看"
     * @param chainBreakMs 串超时
     */
    public static synchronized Verdict onFlip(long now, int threshold, int gapLimitMs, int chainBreakMs) {
        int gap = lastFlipAt < 0 ? -1 : (int) (now - lastFlipAt);

        String note;
        if (gap < 0) {
            flips = 1;
            note = "串首";
        } else if (gap > chainBreakMs) {
            flips = 1;
            note = "超时断串，重新计数";
        } else if (gap > gapLimitMs) {
            flips = 1;
            note = "间隔 " + (gap / 1000.0) + " 秒，判为认真看，重新计数";
        } else {
            flips++;
            note = "间隔 " + (gap / 1000.0) + " 秒";
        }

        lastFlipAt = now;
        boolean lock = flips >= Math.max(1, threshold);
        return new Verdict(true, flips, gap, lock, note);
    }

    // ---------------- 内容指纹 ----------------

    /**
     * 两屏的文本集合相似度（Jaccard）。
     * 用来兜底判断"整屏内容是否被换掉了"：翻页时标题、作者、文案整套换人，
     * 相似度会掉到 0.3 以下；而弹幕、点赞数变化只影响少数文本，相似度仍很高。
     */
    public static double jaccard(Set<String> a, Set<String> b) {
        if (a == null || b == null) return 0;
        if (a.isEmpty() && b.isEmpty()) return 1;
        int inter = 0;
        for (String s : a) {
            if (b.contains(s)) inter++;
        }
        int union = a.size() + b.size() - inter;
        return union <= 0 ? 1 : (double) inter / union;
    }
}
