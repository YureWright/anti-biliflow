import java.util.*;

/**
 * State-machine simulator for FeedGuardService.
 *
 * Verifies the counter against the real timing constants, including the bug where
 * a growing anchor set (fixed-position danmaku appearing one by one) used to be
 * mistaken for a page switch under Jaccard similarity.
 *
 * javac -encoding UTF-8 StateSim.java && java StateSim
 */
public class StateSim {

    static final int THRESHOLD = 3;
    static final long POLL = 450;
    static final double SWITCH_OVERLAP = 0.5;
    static final long LEAVE_GRACE = 1200;
    static final int STRONG_LEAVE = -3;
    /** 时钟起点取一个较大的值，避免 lastCountAt=0 的初始节流把前几帧吃掉。 */
    static final long T0 = 100000;

    static class Engine {
        int count = 0;
        boolean inFeed = false;
        int lockEvents = 0;
        long enterFeedAt = 0, lastCountAt = 0, lastFeedSeenAt = 0;
        List<String> lastAnchors = null;
        String log = "";

        void reset() { count = 0; lastCountAt = 0; lastAnchors = null; lastFeedSeenAt = 0; }

        void tick(long now, boolean isFeed, int score, List<String> anchors) {
            if (count > 0 && lastCountAt > 0 && now - lastCountAt > 180000) reset();

            if (!isFeed) {
                boolean strong = score <= STRONG_LEAVE;
                boolean expired = lastFeedSeenAt > 0 && now - lastFeedSeenAt > LEAVE_GRACE;
                if (strong || expired) {
                    inFeed = false;
                    lastAnchors = null;
                    if (count > 0) { log += "  t=" + now + " CLEAR before=" + count + "\n"; reset(); }
                }
                return;
            }
            lastFeedSeenAt = now;

            if (!inFeed) {
                inFeed = true;
                enterFeedAt = now;
                lastAnchors = anchors;
                return;
            }
            if (anchors.size() < 2) return;
            if (lastAnchors == null || lastAnchors.size() < 2) { lastAnchors = anchors; return; }
            if (now - enterFeedAt < 900) return;
            if (now - lastCountAt < 1100) return;

            double ov = overlap(lastAnchors, anchors);
            if (ov >= SWITCH_OVERLAP) {
                lastAnchors = anchors;      // 同一视频：同步锚点
                return;
            }
            lastAnchors = anchors;
            lastCountAt = now;
            count++;
            log += "  t=" + now + " swipe -> count=" + count + " (overlap=" + String.format("%.2f", ov) + ")\n";
            if (count >= THRESHOLD) {
                count = 0;
                lockEvents++;
                log += "  t=" + now + " *** LOCKED ***\n";
            }
        }
    }

    /** 重叠率：交集 / 较小集合（与 FeedDetector.overlap 一致）。 */
    static double overlap(List<String> a, List<String> b) {
        Set<String> sa = new HashSet<>(a), sb = new HashSet<>(b);
        if (sa.isEmpty() || sb.isEmpty()) return 0;
        int inter = 0;
        for (String x : sb) if (sa.contains(x)) inter++;
        int min = Math.min(sa.size(), sb.size());
        return min == 0 ? 0 : (double) inter / min;
    }

    static List<String> A(String s) { return new ArrayList<>(Arrays.asList(s + "-title", s + "-up")); }

    static void holdFeed(Engine e, long[] clock, String vid, int frames) {
        for (int i = 0; i < frames; i++) {
            e.tick(clock[0], true, 9, A(vid));
            clock[0] += POLL;
        }
    }

    static void holdPlayer(Engine e, long[] clock, int frames, int score) {
        for (int i = 0; i < frames; i++) {
            e.tick(clock[0], false, score, new ArrayList<String>());
            clock[0] += POLL;
        }
    }

    public static void main(String[] args) {
        int fails = 0;

        // A: 2 swipes -> watch comments -> back -> 1 swipe = no lock
        Engine a = new Engine();
        long[] c = {T0};
        holdFeed(a, c, "v1", 6);
        holdFeed(a, c, "v2", 6);
        holdFeed(a, c, "v3", 6);
        int mid = a.count;
        holdPlayer(a, c, 22, -8);
        holdFeed(a, c, "v4", 6);
        holdFeed(a, c, "v5", 6);
        System.out.println("[A] 3 videos -> count=" + mid + " | player + 1 video -> count=" + a.count
                + " locks=" + a.lockEvents + "   expect 2 / 1 / 0  "
                + (mid == 2 && a.count == 1 && a.lockEvents == 0 ? "PASS" : "FAIL"));
        if (!(mid == 2 && a.count == 1 && a.lockEvents == 0)) fails++;

        // B: 3 straight swipes -> lock
        Engine b = new Engine();
        long[] c2 = {T0};
        holdFeed(b, c2, "v1", 6);
        holdFeed(b, c2, "v2", 6);
        holdFeed(b, c2, "v3", 6);
        holdFeed(b, c2, "v4", 6);
        System.out.println("[B] straight 3 swipes -> locks=" + b.lockEvents + "  expect 1  "
                + (b.lockEvents == 1 ? "PASS" : "FAIL"));
        if (b.lockEvents != 1) fails++;

        // C: one ambiguous flicker frame must not clear
        Engine d = new Engine();
        long[] c3 = {T0};
        holdFeed(d, c3, "v1", 6);
        holdFeed(d, c3, "v2", 6);
        d.tick(c3[0], false, 1, new ArrayList<String>()); c3[0] += POLL;
        holdFeed(d, c3, "v3", 6);
        System.out.println("[C] 1 flicker frame then continue -> count=" + d.count + "  expect 2  "
                + (d.count == 2 ? "PASS" : "FAIL"));
        if (d.count != 2) fails++;

        // D: 2 swipes, idle 200s -> reset
        Engine f = new Engine();
        long[] c5 = {T0};
        holdFeed(f, c5, "v1", 6);
        holdFeed(f, c5, "v2", 6);
        holdFeed(f, c5, "v3", 6);
        for (int i = 0; i < 200 / 0.45; i++) { f.tick(c5[0], true, 9, A("v3")); c5[0] += POLL; }
        System.out.println("[D] 2 swipes then idle 200s -> count=" + f.count + "  expect 0  "
                + (f.count == 0 ? "PASS" : "FAIL"));
        if (f.count != 0) fails++;

        // E: THE BUG — same video, fixed-position danmaku keep appearing
        Engine g = new Engine();
        long[] c6 = {T0};
        for (int i = 0; i < 4; i++) { g.tick(c6[0], true, 9, A("v1")); c6[0] += POLL; }
        List<String> base = A("v1");
        for (int i = 1; i <= 10; i++) {
            List<String> grow = new ArrayList<>(base);
            for (int k = 1; k <= i; k++) grow.add("danmaku-" + k);
            g.tick(c6[0], true, 9, grow);
            c6[0] += POLL;
        }
        System.out.println("[E] same video, anchors grow 2 -> 12 (danmaku) -> count=" + g.count
                + "  expect 0  " + (g.count == 0 ? "PASS" : "FAIL"));
        if (g.count != 0) fails++;

        // F: same video, anchors SHRINK back (danmaku disappear)
        for (int i = 10; i >= 1; i--) {
            List<String> shrink = new ArrayList<>(base);
            for (int k = 1; k <= i; k++) shrink.add("danmaku-" + k);
            g.tick(c6[0], true, 9, shrink);
            c6[0] += POLL;
        }
        System.out.println("[F] same video, anchors shrink 12 -> 2 -> count=" + g.count
                + "  expect 0  " + (g.count == 0 ? "PASS" : "FAIL"));
        if (g.count != 0) fails++;

        // G: real switch should still count even with a big anchor set
        List<String> big = new ArrayList<>(A("v1"));
        for (int k = 1; k <= 10; k++) big.add("danmaku-" + k);
        g.tick(c6[0], true, 9, big); c6[0] += POLL;
        g.tick(c6[0], true, 9, A("v2")); c6[0] += POLL;
        g.tick(c6[0], true, 9, A("v2")); c6[0] += POLL;
        System.out.println("[G] after danmaku, real switch to new video -> count=" + g.count
                + "  expect 1  " + (g.count == 1 ? "PASS" : "FAIL"));
        if (g.count != 1) fails++;

        System.out.println("\n" + (fails == 0 ? "ALL PASS" : fails + " CASE(S) FAILED"));
        if (fails != 0) { System.out.println("\n--- trace ---\n" + g.log); System.exit(1); }
    }
}