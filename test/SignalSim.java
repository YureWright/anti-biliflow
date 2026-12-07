import com.qyr.novideofeed.SignalHub;

import java.util.HashSet;
import java.util.Set;

/**
 * 2.0.1 判定逻辑离线验证（纯 JVM，不需要手机）。
 * 跑法：
 *   javac -encoding UTF-8 -d tout test\SignalSim.java src\com\qyr\novideofeed\SignalHub.java
 *   java -Dfile.encoding=UTF-8 -cp tout SignalSim
 */
public class SignalSim {

    static final int TH = 3;              // 阈值：3 次翻页
    static final int BREAK = 600000;      // 10 分钟没翻页 = 离开
    static final int OLD_GAP = 8000;      // 2.0.0 那版用过的 8 秒阈值，仅作对照

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (ok) pass++; else fail++;
    }

    static Set<String> make(String prefix, int n) {
        Set<String> s = new HashSet<String>();
        for (int i = 0; i < n; i++) s.add(prefix + i);
        return s;
    }

    /** 复刻 2.0.0 的旧计数：间隔超过 8 秒就重置。只用来对照。 */
    static int legacyFlips(int cur, long gap, int gapLimit, int chainBreak) {
        if (gap < 0 || gap > chainBreak) return 1;
        if (gap > gapLimit) return 1;
        return cur + 1;
    }

    /**
     * 复刻 FeedGuardService 通道 B 的判据，保证测试和线上一致。
     * 阈值 0.45 与线上 BIG_CHANGE_SIM 保持一致；采集层已经过滤掉长度 < 5 的 UI 短词，
     * 所以这里的集合都当"长文本"处理。
     */
    static boolean isFlip(Set<String> a, Set<String> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        double sim = SignalHub.jaccard(a, b);
        int diff = Math.abs(a.size() - b.size());
        int allow = Math.max(6, a.size() / 2);
        return sim < 0.45 && diff <= allow;
    }

    public static void main(String[] args) {
        System.out.println("=== 计数规则（2.0.1：不看间隔，只看有没有离开）===");

        SignalHub.reset();
        SignalHub.onFlip(0, TH, BREAK);
        SignalHub.onFlip(3000, TH, BREAK);
        SignalHub.Verdict v = SignalHub.onFlip(6000, TH, BREAK);
        check("[1] 3 秒一翻，连翻 3 个 → 锁", v.lock && v.flips == 3,
                "flips=" + v.flips + " lock=" + v.lock);

        // 这是本次改动最核心的一条：停下来把一条视频看完再划，仍然算在流里
        SignalHub.reset();
        SignalHub.onFlip(0, TH, BREAK);
        v = SignalHub.onFlip(180000, TH, BREAK);          // 看了 3 分钟
        check("[2] 看 3 分钟再划下一个 → 仍然计入", v.flips == 2 && !v.lock,
                "flips=" + v.flips + " (" + v.note + ")");

        int oldResult = legacyFlips(1, 180000, OLD_GAP, BREAK);
        check("[3] 旧规则同场景对照", oldResult == 1,
                "2.0.0 会把计数打回 " + oldResult + " → 等于替「认真看」开脱，这正是要去掉 8 秒阈值的原因");

        SignalHub.reset();
        SignalHub.onFlip(0, TH, BREAK);
        v = SignalHub.onFlip(700000, TH, BREAK);          // 离开 11 分钟
        check("[4] 离开超过 10 分钟再划 → 重新起一串", v.flips == 1,
                "flips=" + v.flips + " (" + v.note + ")");

        SignalHub.reset();
        SignalHub.onFlip(0, TH, BREAK);
        SignalHub.onFlip(2000, TH, BREAK);
        boolean expired = SignalHub.expire(700000, BREAK);
        check("[5] 切走 / 长时间无翻页 → 计数清零", expired && SignalHub.flips() == 0,
                "flips=" + SignalHub.flips());

        SignalHub.reset();
        v = SignalHub.onFlip(0, TH, BREAK);
        check("[6] 第一页只算 1，不会一进来就锁", v.flips == 1 && !v.lock, "flips=" + v.flips);

        SignalHub.reset();
        SignalHub.onFlip(0, TH, BREAK);
        SignalHub.onFlip(2000, TH, BREAK);
        SignalHub.onFlip(240000, TH, BREAK);              // 第 3 个隔了 4 分钟
        v = SignalHub.onFlip(250000, TH, BREAK);
        check("[7] 中间看 4 分钟，第 4 页才锁", v.lock && v.flips == 4,
                "flips=" + v.flips + " lock=" + v.lock + "（阈值 3 时第 3 页就锁）");

        System.out.println("\n=== 通道 B：整屏换页判定 ===");

        Set<String> feedA = make("视频A标题", 20);
        Set<String> feedB = make("视频B标题", 20);
        check("[8] 滑到下一个视频（整屏全换）→ 算翻页", isFlip(feedA, feedB),
                "sim=" + String.format("%.2f", SignalHub.jaccard(feedA, feedB)));

        Set<String> withComments = new HashSet<String>(feedA);
        withComments.addAll(make("评论楼层", 45));
        check("[9] 突然展开评论区（文本量暴涨）→ 不算翻页", !isFlip(feedA, withComments),
                "size " + feedA.size() + " → " + withComments.size()
                        + "，sim=" + String.format("%.2f", SignalHub.jaccard(feedA, withComments))
                        + "，靠「数量差」挡住");

        Set<String> danmaku = new HashSet<String>(feedA);
        danmaku.add("这波操作");
        danmaku.add("哈哈哈哈哈");
        check("[10] 弹幕滚动（只多两条）→ 不算翻页", !isFlip(feedA, danmaku),
                "sim=" + String.format("%.2f", SignalHub.jaccard(feedA, danmaku)));

        Set<String> c1 = make("评论", 20);
        Set<String> c2 = new HashSet<String>();
        for (int i = 5; i < 25; i++) c2.add("评论" + i);
        check("[11] 在评论区往下滑（大量重叠）→ 不算翻页", !isFlip(c1, c2),
                "sim=" + String.format("%.2f", SignalHub.jaccard(c1, c2)));

        Set<String> xhs1 = make("笔记", 18);
        Set<String> xhs2 = make("笔记B", 18);
        check("[12] 小红书双列整行推进 → 算翻页", isFlip(xhs1, xhs2),
                "sim=" + String.format("%.2f", SignalHub.jaccard(xhs1, xhs2)));

        // 同一个合集/剧场里的下一集：标题大半相似，只换集数和副标题。
        // 放宽到 0.45 后仍然要能判出来，否则连播就看不出翻页。
        Set<String> ep1 = make("某某剧场第1集", 12);
        Set<String> ep2 = new HashSet<String>();
        for (int i = 0; i < 9; i++) ep2.add("某某剧场第2集" + i);
        ep2.addAll(make("某某剧场第1集", 3));           // 保留 3 条相同的栏目词
        check("[13] 连播下一集（少量长词相同）→ 仍算翻页", isFlip(ep1, ep2),
                "sim=" + String.format("%.2f", SignalHub.jaccard(ep1, ep2)));

        System.out.println("\n" + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
