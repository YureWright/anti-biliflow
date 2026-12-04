import java.util.*;

/**
 * Detection simulator: replicates FeedDetector's scoring + veto rules on plain JVM
 * with synthetic node trees, to check the B站首页 (card list) is NOT mistaken for
 * the fullscreen feed.
 *
 * javac -encoding UTF-8 DetectSim.java && java DetectSim
 */
public class DetectSim {

    static final int W = 1080, H = 2400;

    static class N {
        String text = "", cls = "";
        int l, t, r, b;
        N(String text, int l, int t) { this.text = text; this.l = l; this.t = t; this.r = l + 200; this.b = t + 60; }
        N(String text, String cls, int l, int t) { this(text, l, t); this.cls = cls; }
    }

    static final String DURATION_RE = "^\\d{1,2}:\\d{2}(:\\d{2})?$";
    static final String NUMERIC_RE = "^[\\d.,]+\\s*[万亿wW]?$";

    static class R { boolean isFeed; int score; String why; }

    static R detect(List<N> items) {
        boolean commentBox = false, tabIntro = false, tabRelated = false;
        boolean navHome = false, navMine = false;
        boolean follow = false, duration = false, longTitle = false;
        boolean like = false, coin = false, fav = false, share = false;
        int durationCount = 0;

        for (N it : items) {
            String s = it.text;
            if (s.length() == 0) continue;
            if (it.cls.contains("EditText")) commentBox = true;
            if (it.text.equals("首页") && it.t > H * 0.72) navHome = true;
            if (it.text.equals("我的") && it.t > H * 0.72) navMine = true;
            if (it.text.equals("简介")) tabIntro = true;
            if (it.text.equals("相关推荐") || it.text.equals("评论")) tabRelated = true;
            if (it.text.equals("关注")) follow = true;
            if (s.matches(DURATION_RE)) { duration = true; durationCount++; }
            if (s.contains("点赞")) like = true;
            if (s.contains("投币")) coin = true;
            if (s.contains("收藏")) fav = true;
            if (s.contains("分享")) share = true;
            if (s.length() >= 12 && it.t > H * 0.52) longTitle = true;
        }

        // bottom nav structural check
        boolean bottomNav = false;
        Map<Integer, List<N>> rows = new HashMap<>();
        for (N it : items) {
            if (it.t < H * 0.85) continue;
            String s = it.text;
            if (s.length() < 1 || s.length() > 4) continue;
            if (s.matches(NUMERIC_RE)) continue;
            if (s.matches(DURATION_RE)) continue;
            int row = it.t / 60;
            rows.computeIfAbsent(row, k -> new ArrayList<>()).add(it);
        }
        for (List<N> r : rows.values()) {
            if (r.size() < 3) continue;
            int minL = Integer.MAX_VALUE, maxR = Integer.MIN_VALUE;
            for (N it : r) { minL = Math.min(minL, it.l); maxR = Math.max(maxR, it.r); }
            if (maxR - minL > W * 0.6) { bottomNav = true; break; }
        }

        int cat = 0;
        if (like) cat++;
        if (coin) cat++;
        if (fav) cat++;
        if (share) cat++;

        int s = 0;
        if (cat >= 3) s += 3; else if (cat >= 1) s += 1;
        if (follow) s += 2;
        if (duration) s += 2;
        if (longTitle) s += 2;
        if (commentBox) s -= 6;
        if (tabIntro && tabRelated) s -= 5; else if (tabIntro || tabRelated) s -= 2;
        if (navHome && navMine) s -= 3; else if (navHome) s -= 2;

        StringBuilder why = new StringBuilder();
        if (commentBox) why.append("评论框 ");
        if (tabIntro && tabRelated) why.append("简介+相关 ");
        if (navHome || navMine) why.append("首页/我的 ");
        if (bottomNav) why.append("底部导航栏 ");
        if (durationCount >= 2) why.append("多时长(").append(durationCount).append(") ");

        boolean veto = commentBox || (tabIntro && tabRelated) || navHome || navMine
                || bottomNav || durationCount >= 2;

        R r = new R();
        r.score = s;
        r.isFeed = (s >= 3) && !veto;
        r.why = why.toString().trim();
        return r;
    }

    static List<N> homePage() {
        List<N> n = new ArrayList<>();
        // bottom nav: 5 labels evenly spread
        String[] nav = {"首页", "动态", "发布", "消息", "我的"};
        for (int i = 0; i < nav.length; i++) n.add(new N(nav[i], 40 + i * 210, (int) (H * 0.94)));
        // card 1
        n.add(new N("这可能是B站最硬核的AI教程了", 60, (int) (H * 0.26)));
        n.add(new N("某某实验室", 60, (int) (H * 0.32)));
        n.add(new N("03:24", 900, (int) (H * 0.30)));
        n.add(new N("关注", 900, (int) (H * 0.36)));
        // card 2
        n.add(new N("深夜食堂：一个人的火锅有多香", 60, (int) (H * 0.50)));
        n.add(new N("吃饭研究所", 60, (int) (H * 0.56)));
        n.add(new N("12:05", 900, (int) (H * 0.54)));
        // card 3
        n.add(new N("2026年了你还不会用git吗", 60, (int) (H * 0.72)));
        n.add(new N("码农老王", 60, (int) (H * 0.78)));
        n.add(new N("08:47", 900, (int) (H * 0.76)));
        n.add(new N("1.2万", 900, (int) (H * 0.80)));
        return n;
    }

    static List<N> fullscreenFeed() {
        List<N> n = new ArrayList<>();
        // right rail
        n.add(new N("关注", 950, (int) (H * 0.36)));
        n.add(new N("点赞 12.3万", 950, (int) (H * 0.42)));
        n.add(new N("投币 8.5万", 950, (int) (H * 0.50)));
        n.add(new N("收藏 3.1万", 950, (int) (H * 0.58)));
        n.add(new N("分享 1.2万", 950, (int) (H * 0.66)));
        // bottom title block
        n.add(new N("这可能是B站最硬核的AI教程了", 60, (int) (H * 0.76)));
        n.add(new N("某某实验室", 60, (int) (H * 0.82)));
        n.add(new N("03:24", 900, (int) (H * 0.88)));
        return n;
    }

    static List<N> playerPage() {
        List<N> n = new ArrayList<>();
        n.add(new N("这可能是B站最硬核的AI教程了", 60, (int) (H * 0.12)));
        n.add(new N("发个友善的弹幕见证当下", "android.widget.EditText", 60, (int) (H * 0.90)));
        n.add(new N("简介", 60, (int) (H * 0.94)));
        n.add(new N("评论", 300, (int) (H * 0.94)));
        n.add(new N("相关推荐", 500, (int) (H * 0.94)));
        n.add(new N("03:24", 900, (int) (H * 0.10)));
        return n;
    }

    public static void main(String[] args) {
        int fails = 0;

        R home = detect(homePage());
        System.out.println("[1] B站首页卡片流  -> isFeed=" + home.isFeed + " score=" + home.score
                + "  veto=" + home.why + "   expect false  " + (!home.isFeed ? "PASS" : "FAIL"));
        if (home.isFeed) fails++;

        R feed = detect(fullscreenFeed());
        System.out.println("[2] 全屏推荐流      -> isFeed=" + feed.isFeed + " score=" + feed.score
                + "  veto=[" + feed.why + "]  expect true  " + (feed.isFeed ? "PASS" : "FAIL"));
        if (!feed.isFeed) fails++;

        R player = detect(playerPage());
        System.out.println("[3] 播放页/评论区    -> isFeed=" + player.isFeed + " score=" + player.score
                + "  veto=" + player.why + "  expect false  " + (!player.isFeed ? "PASS" : "FAIL"));
        if (player.isFeed) fails++;

        // home page with nav labels renamed (B站改版) -> structural check must still catch it
        List<N> renamed = homePage();
        for (int i = 0; i < renamed.size(); i++) {
            N x = renamed.get(i);
            if (x.t > H * 0.90 && x.text.length() <= 4) renamed.set(i, new N("T" + i, x.l, x.t));
        }
        R rn = detect(renamed);
        System.out.println("[4] 首页但导航文案全改 -> isFeed=" + rn.isFeed + " score=" + rn.score
                + "  veto=" + rn.why + "   expect false  " + (!rn.isFeed ? "PASS" : "FAIL"));
        if (rn.isFeed) fails++;

        System.out.println("\n" + (fails == 0 ? "ALL PASS" : fails + " CASE(S) FAILED"));
        if (fails != 0) System.exit(1);
    }
}