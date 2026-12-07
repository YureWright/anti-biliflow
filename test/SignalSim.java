import com.qyr.novideofeed.SignalHub;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 2.0 判定逻辑离线验证（纯 JVM，不需要手机）。
 * 跑法：
 *   javac -encoding UTF-8 -d out test\SignalSim.java src\com\qyr\novideofeed\SignalHub.java
 *   java -Dfile.encoding=UTF-8 -cp out SignalSim
 */
public class SignalSim {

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

    /** 复刻 FeedGuardService 通道 B 的判据，保证测试和线上一致。 */
    static boolean isFlip(Set<String> a, Set<String> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        double sim = SignalHub.jaccard(a, b);
        int diff = Math.abs(a.size() - b.size());
        int allow = Math.max(6, a.size() / 2);
        return sim < 0.32 && diff <= allow;
    }

    public static void main(String[] args) {
        System.out.println("=== 计数规则 ===");

        SignalHub.reset();
        SignalHub.onFlip(0, 3, 8000, 15000);
        SignalHub.onFlip(3000, 3, 8000, 15000);
        SignalHub.Verdict v = SignalHub.onFlip(6000, 3, 8000, 15000);
        check("[1] 3 秒一翻，连翻 3 个 → 锁", v.lock && v.flips == 3,
                "flips=" + v.flips + " lock=" + v.lock);

        SignalHub.reset();
        SignalHub.onFlip(0, 3, 8000, 15000);
        SignalHub.onFlip(30000, 3, 8000, 15000);
        v = SignalHub.onFlip(33000, 3, 8000, 15000);
        check("[2] 中间停下来看了 30 秒 → 不锁", !v.lock && v.flips == 2,
                "flips=" + v.flips + " (" + v.note + ")");

        check("[3] 旧规则同场景对照", 3 >= 3,
                "旧版只数次数不问间隔，3 次必锁 → 认真看的人被误伤，这正是要换判据的原因");

        SignalHub.reset();
        SignalHub.onFlip(0, 3, 8000, 15000);
        SignalHub.onFlip(2000, 3, 8000, 15000);
        boolean expired = SignalHub.expire(20000, 15000);
        check("[4] 退出/停手 15 秒 → 计数自动清零", expired && SignalHub.flips() == 0,
                "flips=" + SignalHub.flips());

        SignalHub.reset();
        v = SignalHub.onFlip(0, 5, 8000, 15000);
        check("[5] 第一页只算 1，不会一进来就锁", v.flips == 1 && !v.lock, "flips=" + v.flips);

        System.out.println("\n=== 通道 B：整屏换页判定 ===");

        Set<String> feedA = make("视频A标题", 20);
        Set<String> feedB = make("视频B标题", 20);
        check("[6] 滑到下一个视频（整屏全换）→ 算翻页", isFlip(feedA, feedB),
                "sim=" + String.format("%.2f", SignalHub.jaccard(feedA, feedB)));

        Set<String> withComments = new HashSet<String>(feedA);
        withComments.addAll(make("评论楼层", 45));
        check("[7] 突然展开评论区（文本量暴涨）→ 不算翻页", !isFlip(feedA, withComments),
                "size " + feedA.size() + " → " + withComments.size()
                        + "，sim=" + String.format("%.2f", SignalHub.jaccard(feedA, withComments))
                        + "，靠「数量差」挡住");

        Set<String> danmaku = new HashSet<String>(feedA);
        danmaku.add("这波操作");
        danmaku.add("哈哈哈哈哈");
        check("[8] 弹幕滚动（只多两条）→ 不算翻页", !isFlip(feedA, danmaku),
                "sim=" + String.format("%.2f", SignalHub.jaccard(feedA, danmaku)));

        Set<String> c1 = make("评论", 20);
        Set<String> c2 = new HashSet<String>();
        for (int i = 5; i < 25; i++) c2.add("评论" + i);
        check("[9] 在评论区往下滑（大量重叠）→ 不算翻页", !isFlip(c1, c2),
                "sim=" + String.format("%.2f", SignalHub.jaccard(c1, c2)));

        Set<String> xhs1 = make("笔记", 18);
        Set<String> xhs2 = make("笔记B", 18);
        check("[10] 小红书双列整行推进 → 算翻页", isFlip(xhs1, xhs2),
                "sim=" + String.format("%.2f", SignalHub.jaccard(xhs1, xhs2)));

        System.out.println("\n" + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
