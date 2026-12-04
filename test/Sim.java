import java.util.*;

/**
 * Offline simulator: replicates FeedDetector's "stable anchors + Jaccard" logic
 * on plain JVM with fake node data, to verify that scrolling danmaku does NOT
 * increment the counter while swiping to a new video DOES.
 *
 * javac -encoding UTF-8 Sim.java && java Sim
 */
public class Sim {

    static class Node {
        String text; int l, t;
        Node(String text, int l, int t) { this.text = text; this.l = l; this.t = t; }
        String key() { return text + "\u0001" + (l / 4) + "\u0001" + (t / 4); }
    }

    static final int W = 1080, H = 2400;
    static final double TH = 0.5;
    static final int MIN = 2;

    static Set<String> prevKeys = new HashSet<>();
    static boolean hasPrev = false;

    static final String[] UI_WORDS = {"Home", "Me", "Like", "Coin", "Fav", "Share", "Follow"};
    static final String[] VOLATILE = {"watching", "hot", "online"};

    static boolean isUi(String s) { for (String x : UI_WORDS) if (x.equals(s)) return true; return false; }
    static boolean isVol(String s) { for (String x : VOLATILE) if (s.contains(x)) return true; return false; }
    static boolean isNum(String s) { return s.matches("^[\\d.,]+\\s*[kKmMwW]?$"); }

    static List<String> anchorsOf(List<Node> nodes) {
        List<String> out = new ArrayList<>();
        if (hasPrev) {
            for (Node n : nodes) {
                String tx = n.text;
                if (tx.length() < 2 || tx.length() > 60) continue;
                if (!prevKeys.contains(n.key())) continue;
                boolean inTitle = n.t > H * 0.55;
                boolean inRail = n.l > W * 0.70 && n.t > H * 0.12;
                if (!inTitle && !inRail) continue;
                if (isNum(tx) || isUi(tx) || isVol(tx)) continue;
                out.add(tx);
            }
        }
        Set<String> cur = new HashSet<>();
        for (Node n : nodes) cur.add(n.key());
        prevKeys = cur;
        hasPrev = true;
        return out;
    }

    static double sim(List<String> a, List<String> b) {
        if (a == null || b == null) return 0;
        Set<String> sa = new HashSet<>(a), sb = new HashSet<>(b);
        if (sa.isEmpty() || sb.isEmpty()) return 0;
        int inter = 0;
        for (String x : sb) if (sa.contains(x)) inter++;
        int union = sa.size() + sb.size() - inter;
        return union == 0 ? 0 : (double) inter / union;
    }

    /**
     * @param frame  frame index, drives danmaku text + position (like real scrolling)
     */
    static List<Node> page(String title, String up, String likeCount, int frame) {
        List<Node> ns = new ArrayList<>();
        ns.add(new Node(title, 80, (int) (H * 0.76)));
        ns.add(new Node(up, 80, (int) (H * 0.82)));
        ns.add(new Node("03:24", 900, (int) (H * 0.88)));
        ns.add(new Node(likeCount, 950, (int) (H * 0.45)));
        ns.add(new Node("8.5k", 950, (int) (H * 0.52)));
        // danmaku: both text AND position change every frame
        for (int i = 0; i < 8; i++) {
            int x = 400 + i * 90 - (frame % 12) * 45;
            ns.add(new Node("dm" + frame + "_" + i, x, (int) (H * 0.20) + (i % 3) * 90));
        }
        return ns;
    }

    /** service-equivalent loop: returns final swipe count */
    static int runScenario(List<List<Node>> frames, boolean verbose, String label) {
        prevKeys = new HashSet<>(); hasPrev = false;
        int count = 0;
        List<String> last = null;
        for (int f = 0; f < frames.size(); f++) {
            List<String> a = anchorsOf(frames.get(f));
            if (a.size() < MIN) continue;                 // <-- do NOT touch 'last'
            if (last == null || last.size() < MIN) { last = a; continue; }
            double s = sim(last, a);
            if (verbose) {
                System.out.println("  frame " + f + "  anchors=" + a.size()
                        + "  sim=" + String.format("%.2f", s) + "  " + (s < TH ? "<-- SWITCH" : ""));
            }
            if (s < TH) { count++; last = a; }
        }
        if (verbose) System.out.println("  >>> [" + label + "] count = " + count);
        return count;
    }

    public static void main(String[] args) {
        int fails = 0;

        // ---------- 1: stay on same video, danmaku keeps scrolling (5s, 25 frames) ----------
        List<List<Node>> s1 = new ArrayList<>();
        for (int f = 0; f < 25; f++) s1.add(page("LLM in 20 minutes", "SomeLab", "12.3w", f));
        int c1 = runScenario(s1, false, "1 same video, danmaku scrolling");
        System.out.println("Case 1  same video + scrolling danmaku, 25 frames -> count=" + c1 + "  expect 0  " + (c1 == 0 ? "PASS" : "FAIL"));
        if (c1 != 0) fails++;

        // ---------- 2: swipe through 4 videos ----------
        String[][] vids = {
                {"LLM in 20 minutes", "SomeLab", "12.3w"},
                {"My cat can open doors", "CatDaily", "56k"},
                {"Still not using git in 2026", "OldWang", "982k"},
                {"Midnight hotpot for one", "EatLab", "31k"},
        };
        List<List<Node>> s2 = new ArrayList<>();
        for (String[] v : vids)
            for (int f = 0; f < 6; f++) s2.add(page(v[0], v[1], v[2], f));
        int c2 = runScenario(s2, true, "2 swiping through 4 videos");
        System.out.println("Case 2  4 videos -> count=" + c2 + "  expect 3  " + (c2 == 3 ? "PASS" : "FAIL"));
        if (c2 != 3) fails++;

        // ---------- 3: same video, danmaku scrolls AND like count grows ----------
        String[] likes = {"12.3w", "12.3w", "12.4w", "12.4w", "12.5w", "12.5w"};
        List<List<Node>> s3 = new ArrayList<>();
        for (int f = 0; f < 12; f++) s3.add(page("LLM in 20 minutes", "SomeLab", likes[f % likes.length], f));
        int c3 = runScenario(s3, false, "3 same video + like count changing");
        System.out.println("Case 3  same video + changing like count -> count=" + c3 + "  expect 0  " + (c3 == 0 ? "PASS" : "FAIL"));
        if (c3 != 0) fails++;

        // ---------- 4: OLD algorithm (whole-page text hash) for comparison ----------
        System.out.println("\n--- baseline: OLD algorithm = hash of ALL page text ---");
        int old = 0, lastHash = 0;
        for (int f = 0; f < 25; f++) {
            StringBuilder sb = new StringBuilder();
            for (Node n : page("LLM in 20 minutes", "SomeLab", "12.3w", f)) sb.append(n.text);
            int hc = sb.toString().hashCode();
            if (f > 0 && hc != lastHash) old++;
            lastHash = hc;
        }
        System.out.println("OLD algorithm on case 1 -> fake count = " + old + "  (this is the bug you pointed out)");
        if (old == 0) { System.out.println("  WARNING: baseline did not reproduce; check fixture"); fails++; }

        System.out.println("\n" + (fails == 0 ? "ALL PASS" : fails + " CASE(S) FAILED"));
        if (fails != 0) System.exit(1);
    }
}