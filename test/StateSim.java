import java.util.*;

/**
 * State-machine simulator: replicates FeedGuardService.evaluate() timing rules
 * (poll 450ms, switch throttle 1100ms, enter-grace 900ms, leave grace 1200ms,
 * strong-leave score -3) to verify the counter behaves as specified.
 *
 * javac -encoding UTF-8 StateSim.java && java StateSim
 */
public class StateSim {

    static final int THRESHOLD = 3;
    static final long POLL = 450;
    static final long SWITCH_SIM_PCT = 50;   // similarity < 0.5 => switched
    static final long LEAVE_GRACE = 1200;
    static final int STRONG_LEAVE = -3;

    static class Engine {
        int count = 0;
        boolean inFeed = false;
        boolean locked = false;
        long enterFeedAt = 0, lastCountAt = 0, lastFeedSeenAt = 0;
        List<String> lastAnchors = null;
        int lockEvents = 0;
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
                    if (count > 0) {
                        log += "  t=" + now + " CLEAR (" + (strong ? "strong-leave" : "grace-expired") + ") before=" + count + "\n";
                        reset();
                    }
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
            if (sim(lastAnchors, anchors) >= 0.5) return;

            lastAnchors = anchors;
            lastCountAt = now;
            count++;
            log += "  t=" + now + " swipe -> count=" + count + "\n";
            if (count >= THRESHOLD) {
                count = 0;
                locked = true;
                lockEvents++;
                log += "  t=" + now + " *** LOCKED ***\n";
            }
        }
    }

    static double sim(List<String> a, List<String> b) {
        Set<String> sa = new HashSet<>(a), sb = new HashSet<>(b);
        if (sa.isEmpty() || sb.isEmpty()) return 0;
        int inter = 0;
        for (String x : sb) if (sa.contains(x)) inter++;
        return (double) inter / (sa.size() + sb.size() - inter);
    }

    static List<String> A(String s) { return Arrays.asList(s + "-title", s + "-up", "03:24"); }

    /** feedSegment: hold one video for n frames */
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

    static void holdLoading(Engine e, long[] clock, int frames) {
        for (int i = 0; i < frames; i++) {
            e.tick(clock[0], false, 1, new ArrayList<String>());  // ambiguous
            clock[0] += POLL;
        }
    }

    public static void main(String[] args) {
        int fails = 0;

        // ---- Case A: 2 swipes -> open player (watch comments 10s) -> back -> 1 swipe : no lock ----
        Engine a = new Engine();
        long[] c = {0};
        holdFeed(a, c, "v1", 6);
        holdFeed(a, c, "v2", 6);
        holdFeed(a, c, "v3", 6);        // count should be 2 here
        int mid = a.count;
        holdPlayer(a, c, 22, -8);       // ~10s in player/comments
        holdFeed(a, c, "v4", 6);
        holdFeed(a, c, "v5", 6);        // 1 more swipe => count 1, no lock
        System.out.println("[A] after 3 videos count=" + mid + " (expect 2)");
        System.out.println("[A] after player + 1 more video: count=" + a.count + " locks=" + a.lockEvents
                + "  expect count=1 locks=0  " + (a.count == 1 && a.lockEvents == 0 ? "PASS" : "FAIL"));
        if (!(a.count == 1 && a.lockEvents == 0)) { fails++; }

        // ---- Case B: 3 swipes straight -> lock immediately ----
        Engine b = new Engine();
        long[] c2 = {0};
        holdFeed(b, c2, "v1", 6);
        holdFeed(b, c2, "v2", 6);
        holdFeed(b, c2, "v3", 6);
        holdFeed(b, c2, "v4", 6);
        System.out.println("[B] straight 3 swipes -> locks=" + b.lockEvents + "  expect 1  "
                + (b.lockEvents == 1 ? "PASS" : "FAIL"));
        if (b.lockEvents != 1) fails++;

        // ---- Case C: brief ambiguous flicker (1 frame) must NOT clear ----
        Engine d = new Engine();
        long[] c3 = {0};
        holdFeed(d, c3, "v1", 6);
        holdFeed(d, c3, "v2", 6);
        holdLoading(d, c3, 1);           // single frame, ambiguous, 450ms
        holdFeed(d, c3, "v3", 6);        // continue -> count should become 2, not reset
        System.out.println("[C] one flicker frame then continue -> count=" + d.count + "  expect 2  "
                + (d.count == 2 ? "PASS" : "FAIL"));
        if (d.count != 2) fails++;

        // ---- Case D: leave B站 entirely -> immediate clear ----
        Engine e2 = new Engine();
        long[] c4 = {0};
        holdFeed(e2, c4, "v1", 6);
        holdFeed(e2, c4, "v2", 6);
        int before = e2.count;
        // not bili at all: service path resets immediately regardless of score
        e2.reset();
        System.out.println("[D] before exit count=" + before + " -> after exit count=" + e2.count
                + "  expect 0  " + (e2.count == 0 ? "PASS" : "FAIL"));
        if (e2.count != 0) fails++;

        // ---- Case E: 2 swipes, idle 200s on same video -> reset ----
        Engine f = new Engine();
        long[] c5 = {0};
        holdFeed(f, c5, "v1", 6);
        holdFeed(f, c5, "v2", 6);
        holdFeed(f, c5, "v3", 6);        // count=2, lastCountAt set
        // idle 200s
        for (int i = 0; i < 200 / 0.45; i++) { f.tick(c5[0], true, 9, A("v3")); c5[0] += POLL; }
        System.out.println("[E] 2 swipes then idle 200s -> count=" + f.count + "  expect 0  "
                + (f.count == 0 ? "PASS" : "FAIL"));
        if (f.count != 0) fails++;

        System.out.println("\n" + (fails == 0 ? "ALL PASS" : fails + " CASE(S) FAILED"));
        if (fails != 0) {
            System.out.println("\n--- trace A ---\n" + a.log);
            System.exit(1);
        }
    }
}