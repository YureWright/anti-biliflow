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
    static final String[] SEARCH_TABS = {"综合", "视频", "番剧", "影视", "直播", "专栏", "用户", "话题", "商品"};
    static final String[] LIVE_STRONG = {"人看过", "直播间", "粉丝团", "关注主播", "看过本场", "说点什么"};
    static final String[] LIVE_WEAK = {"人气", "礼物", "打赏", "点亮", "正在看", "在线"};

    static class R { boolean isFeed; int score; String why; }

    static R detect(List<N> items) {
        boolean commentBox = false, tabIntro = false, tabRelated = false;
        boolean navHome = false, navMine = false;
        boolean follow = false, duration = false, longTitle = false;
        boolean like = false, coin = false, fav = false, share = false;
        int durationCount = 0, liveStrong = 0, liveWeak = 0;
        Set<String> searchTabs = new HashSet<>();
        boolean searchWord = false, commentTab = false, commentList = false;

        for (N it : items) {
            String s = it.text;
            if (s.length() == 0) continue;
            if (it.cls.contains("EditText")) commentBox = true;
            if (it.text.equals("首页") && it.t > H * 0.72) navHome = true;
            if (it.text.equals("我的") && it.t > H * 0.72) navMine = true;
            if (it.text.equals("简介")) tabIntro = true;
            if (it.text.equals("相关推荐") || it.text.equals("评论")) tabRelated = true;

            if (it.t < H * 0.16) for (String tb : SEARCH_TABS) if (tb.equals(it.text)) searchTabs.add(it.text);
            if (it.t < H * 0.12 && s.contains("搜索")) searchWord = true;

            if (it.text.equals("评论") && it.l < W * 0.55) commentTab = true;
            if (s.contains("条评论") || it.text.equals("按热度") || it.text.equals("按时间")
                    || it.text.equals("最新") || it.text.equals("最热")) commentList = true;

            if (it.text.equals("关注")) follow = true;
            if (s.matches(DURATION_RE)) { duration = true; durationCount++; }
            if (s.contains("点赞")) like = true;
            if (s.contains("投币")) coin = true;
            if (s.contains("收藏")) fav = true;
            if (s.contains("分享")) share = true;
            if (s.length() >= 12 && it.t > H * 0.52) longTitle = true;

            for (String w : LIVE_STRONG) if (s.contains(w)) liveStrong++;
            for (String w : LIVE_WEAK) if (s.contains(w)) liveWeak++;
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

        boolean searchPage = searchTabs.size() >= 2 || (searchWord && searchTabs.size() >= 1);
        boolean livePage = liveStrong >= 1 || liveWeak >= 2;

        StringBuilder why = new StringBuilder();
        if (commentBox) why.append("评论框 ");
        if (tabIntro && tabRelated) why.append("简介+相关 ");
        if (navHome || navMine) why.append("首页/我的 ");
        if (bottomNav) why.append("底部导航栏 ");
        if (durationCount >= 2) why.append("多时长(").append(durationCount).append(") ");
        if (searchPage) why.append("搜索结果页 ");
        if (commentTab) why.append("评论标签 ");
        if (commentList) why.append("评论条数/排序 ");
        if (livePage) why.append("直播间(强").append(liveStrong).append("/弱").append(liveWeak).append(") ");

        boolean veto = commentBox || (tabIntro && tabRelated) || navHome || navMine
                || bottomNav || durationCount >= 2
                || searchPage || commentTab || commentList || livePage;

        R r = new R();
        r.score = s;
        r.isFeed = (s >= 3) && !veto;
        r.why = why.toString().trim();
        return r;
    }

    /**
     * 搜索结果页「滑动之后」的真实状态：
     * 卡片被滑到屏幕中下部，标题落进 y>0.52H 区间（longTitle +2），时长 +2 = 4 分；
     * 而上一张卡片的时长已经滚出屏幕，一屏只剩 1 个时长，durationCount 拦不住。
     * 顶部筛选栏仍然吸顶存在 —— 这正是新规则赖以否决的依据。
     */
    static List<N> searchResultPage() {
        List<N> n = new ArrayList<>();
        n.add(new N("深度学习课程", 60, (int) (H * 0.05)));
        n.add(new N("搜索", 960, (int) (H * 0.05)));
        String[] tabs = {"综合", "视频", "番剧", "影视", "专栏"};
        for (int i = 0; i < tabs.length; i++) n.add(new N(tabs[i], 40 + i * 200, (int) (H * 0.11)));
        // 卡片滑到下半屏
        n.add(new N("深度学习入门到精通的完整课程", 60, (int) (H * 0.60)));
        n.add(new N("某大学公开课", 60, (int) (H * 0.66)));
        n.add(new N("03:24", 900, (int) (H * 0.58)));
        return n;
    }

    /**
     * 播放页往下拉看评论：视频仍在播，右侧互动栏还在（cat=4 → +3），
     * 标题滑到下半屏（+2），时长（+2）；输入框没进节点树，只剩「评论」标签。
     */
    static List<N> commentArea() {
        List<N> n = new ArrayList<>();
        n.add(new N("评论", 60, (int) (H * 0.34)));
        n.add(new N("共 3287 条评论", 200, (int) (H * 0.34)));
        n.add(new N("按热度", 60, (int) (H * 0.40)));
        n.add(new N("用户A：讲得真清楚", 60, (int) (H * 0.46)));
        n.add(new N("用户B：求课件", 60, (int) (H * 0.52)));
        // 视频标题滑到下半屏
        n.add(new N("深度学习入门到精通的完整课程", 60, (int) (H * 0.72)));
        n.add(new N("08:30", 900, (int) (H * 0.70)));
        // 右侧互动栏还在，分数被拉高
        n.add(new N("点赞 12.3万", 950, (int) (H * 0.42)));
        n.add(new N("投币 8.5万", 950, (int) (H * 0.50)));
        n.add(new N("收藏 3.1万", 950, (int) (H * 0.58)));
        n.add(new N("分享 1.2万", 950, (int) (H * 0.66)));
        return n;
    }

    /**
     * B 站直播间：全屏、右侧也有互动栏、没有底部导航。
     * 版式和全屏视频流几乎一样，但会周期性重绘（人气/礼物/进场提示），
     * 导致锚点一直在变 —— 表现就是「手不动也在涨计数」。
     */
    static List<N> liveRoom() {
        List<N> n = new ArrayList<>();
        n.add(new N("关注", 950, (int) (H * 0.30)));
        n.add(new N("点赞 12.3万", 950, (int) (H * 0.38)));
        n.add(new N("投币 8.5万", 950, (int) (H * 0.46)));
        n.add(new N("收藏 3.1万", 950, (int) (H * 0.54)));
        n.add(new N("分享 1.2万", 950, (int) (H * 0.62)));
        // 直播专属
        n.add(new N("1.2万人看过", 60, (int) (H * 0.08)));
        n.add(new N("人气 328", 60, (int) (H * 0.12)));
        n.add(new N("礼物", 900, (int) (H * 0.92)));
        n.add(new N("说点什么", 60, (int) (H * 0.94)));
        // 底部标题（直播间标题也长）
        n.add(new N("深度学习答疑直播中，有问题直接问", 60, (int) (H * 0.76)));
        return n;
    }

    /** 全屏视频流，但标题里带「礼物」——只有一个弱词，不能被误杀。 */
    static List<N> feedWithGiftTitle() {
        List<N> n = new ArrayList<>();
        n.add(new N("关注", 950, (int) (H * 0.36)));
        n.add(new N("点赞 12.3万", 950, (int) (H * 0.42)));
        n.add(new N("投币 8.5万", 950, (int) (H * 0.50)));
        n.add(new N("收藏 3.1万", 950, (int) (H * 0.58)));
        n.add(new N("分享 1.2万", 950, (int) (H * 0.66)));
        n.add(new N("我拆了一箱粉丝送的礼物", 60, (int) (H * 0.76)));
        n.add(new N("某某实验室", 60, (int) (H * 0.82)));
        n.add(new N("03:24", 900, (int) (H * 0.88)));
        return n;
    }

    /** 复刻 v1.4 原始规则（不含本次新增的三条否决），用来证明 bug 真实存在。 */
    static boolean legacyIsFeed(List<N> items) {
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

        boolean bottomNav = false;
        Map<Integer, List<N>> rows = new HashMap<>();
        for (N it : items) {
            if (it.t < H * 0.85) continue;
            String s = it.text;
            if (s.length() < 1 || s.length() > 4) continue;
            if (s.matches(NUMERIC_RE) || s.matches(DURATION_RE)) continue;
            rows.computeIfAbsent(it.t / 60, k -> new ArrayList<>()).add(it);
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

        boolean veto = commentBox || (tabIntro && tabRelated) || navHome || navMine
                || bottomNav || durationCount >= 2;
        return (s >= 3) && !veto;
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

        R sr = detect(searchResultPage());
        boolean srLegacy = legacyIsFeed(searchResultPage());
        System.out.println("[5] 搜索结果页(卡片滑到下半屏) -> isFeed=" + sr.isFeed + " score=" + sr.score
                + "  veto=" + sr.why);
        System.out.println("      v1.4 旧规则=" + srLegacy + " (误判) / v1.4.1=" + sr.isFeed
                + "  expect false  " + (!sr.isFeed ? "PASS" : "FAIL"));
        if (sr.isFeed) fails++;

        R cm = detect(commentArea());
        boolean cmLegacy = legacyIsFeed(commentArea());
        System.out.println("[6] 播放页评论区(输入框没露出)   -> isFeed=" + cm.isFeed + " score=" + cm.score
                + "  veto=" + cm.why);
        System.out.println("      v1.4 旧规则=" + cmLegacy + " (误判) / v1.4.1=" + cm.isFeed
                + "  expect false  " + (!cm.isFeed ? "PASS" : "FAIL"));
        if (cm.isFeed) fails++;

        R live = detect(liveRoom());
        boolean liveLegacy = legacyIsFeed(liveRoom());
        System.out.println("[7] 直播间(无评论输入框)     -> isFeed=" + live.isFeed + " score=" + live.score
                + "  veto=" + live.why);
        System.out.println("      v1.4 旧规则=" + liveLegacy + " (误判) / v1.4.1=" + live.isFeed
                + "  expect false  " + (!live.isFeed ? "PASS" : "FAIL"));
        if (live.isFeed) fails++;

        R gift = detect(feedWithGiftTitle());
        System.out.println("[8] 全屏流标题含「礼物」     -> isFeed=" + gift.isFeed + " score=" + gift.score
                + "  veto=[" + gift.why + "]  expect true  " + (gift.isFeed ? "PASS" : "FAIL"));
        if (!gift.isFeed) fails++;

        System.out.println("\n" + (fails == 0 ? "ALL PASS" : fails + " CASE(S) FAILED"));
        if (fails != 0) System.exit(1);
    }
}