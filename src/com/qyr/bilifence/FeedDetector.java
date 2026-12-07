package com.qyr.bilifence;

import android.content.Context;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 视频流判定核心。
 *
 * 两层判定：
 * A) 「是不是全屏信息流」—— 用界面控件特征打分（评论区/简介栏出现就一票否决）
 * B) 「有没有换到下一个视频」—— 用「静止锚点集合」比对，弹幕因为一直在移动，
 *    永远进不了锚点集，从物理上被排除。
 *
 * 关键点：B 站弹幕是实时滚动的，任何「整页文本哈希」的做法都会被弹幕打爆，
 * 所以锚点必须同时满足：位置两帧完全没动 + 位于标题区或右侧互动栏 + 不是数字。
 */
public class FeedDetector {

    public static class Result {
        public boolean isFeed = false;
        public int score = 0;
        /** 本帧的静止锚点，用来判断是否换了视频。为空表示这一帧不可比（例如动画中）。 */
        public List<String> anchors = new ArrayList<>();
        public String debug = "";
    }

    private static final Pattern DURATION = Pattern.compile("^\\d{1,2}:\\d{2}(:\\d{2})?$");
    private static final Pattern NUMERIC = Pattern.compile("^[\\d.,]+\\s*[万亿wW]?$");
    private static final Pattern PROGRESS = Pattern.compile("\\d{1,2}:\\d{2}\\s*/\\s*\\d{1,2}:\\d{2}");

    private static final String[] UI_WORDS = {
            "首页", "我的", "动态", "热门", "关注", "点赞", "投币", "收藏", "分享", "充电",
            "评论", "弹幕", "简介", "相关推荐", "上滑", "下滑", "搜索", "发送", "复制",
            "已关注", "稍后再看", "不感兴趣", "倍速", "自动连播"
    };

    /**
     * 搜索结果页顶部的筛选栏词。这一排是全屏视频流绝对不会出现的东西，
     * 用它来区分「搜索结果列表」和「全屏推荐流」——两者都没有底部导航，
     * 单列大卡片一屏又可能只露出 1 个时长，光靠 durationCount 拦不住。
     */
    private static final String[] SEARCH_TABS = {
            "综合", "视频", "番剧", "影视", "直播", "专栏", "用户", "话题", "商品"
    };

    /**
     * 直播间特征词。直播间也是全屏、右侧也有互动栏、也没有底部导航，
     * 光看版式和全屏视频流几乎一样；但直播间会周期性重绘（人气/礼物/进场提示），
     * 锚点集合一直在变，会表现为「手不动也在涨计数」，直到锁屏。
     *
     * 强词：全屏视频流里基本不可能出现，单独命中即可否决。
     * 弱词：视频标题里可能出现（比如「开箱一堆礼物」），要凑够 2 个才否决。
     */
    private static final String[] LIVE_STRONG = {
            "人看过", "直播间", "粉丝团", "关注主播", "看过本场", "说点什么"
    };

    private static final String[] LIVE_WEAK = {
            "人气", "礼物", "打赏", "点亮", "正在看", "在线"
    };

    private static final String[] VOLATILE_WORDS = {
            "正在看", "人看", "人在看", "热度", "在线", "加载中", "网络"
    };

    /** 上一帧的「文本@坐标」快照，用于剔除动画元素。 */
    private static Set<String> prevKeys = new HashSet<>();
    private static long prevAt = 0L;

    private static class It {
        String text = "";
        String desc = "";
        String cls = "";
        int l, t, r, b;

        String key() {
            // 坐标量化到 4px，容忍一点点渲染抖动，但不容忍弹幕那种位移
            return text + "\u0001" + (l / 4) + "\u0001" + (t / 4);
        }
    }

    public static Result evaluate(AccessibilityNodeInfo root, int w, int h, Context ctx, long now) {
        Result res = new Result();
        if (root == null || w <= 0 || h <= 0) return res;

        ArrayList<It> items = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        Rect rect = new Rect();

        while (!q.isEmpty() && guard < 2200) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            guard++;

            CharSequence t = n.getText();
            CharSequence d = n.getContentDescription();
            if ((t != null && t.length() > 0) || (d != null && d.length() > 0)) {
                It it = new It();
                it.text = t == null ? "" : t.toString().trim();
                it.desc = d == null ? "" : d.toString().trim();
                it.cls = n.getClassName() == null ? "" : n.getClassName().toString();
                n.getBoundsInScreen(rect);
                it.l = rect.left;
                it.t = rect.top;
                it.r = rect.right;
                it.b = rect.bottom;
                items.add(it);
            }

            int n2 = n.getChildCount();
            for (int i = 0; i < n2; i++) {
                AccessibilityNodeInfo ch = n.getChild(i);
                if (ch != null) q.add(ch);
            }
        }

        // ---------- A. 页面类型打分 ----------
        boolean commentBox = false, tabIntro = false, tabRelated = false;
        boolean navHome = false, navMine = false;
        boolean follow = false, duration = false, longTitle = false;
        boolean like = false, coin = false, fav = false, share = false;
        boolean forceHit = false, excludeHit = false;
        /** 一屏内的时长标签个数：全屏信息流只有 1 个，列表页一屏有 2 个以上。 */
        int durationCount = 0;
        /** 搜索结果页：顶部筛选栏出现过的不同词（综合/视频/番剧…）。 */
        Set<String> searchTabs = new HashSet<>();
        boolean searchWord = false;
        /** 评论区：左侧的「评论」标签、条数、排序方式。 */
        boolean commentTab = false, commentList = false;
        /** 直播间特征。 */
        int liveStrong = 0, liveWeak = 0;

        String[] exclude = Cfg.split(Cfg.excludeWords(ctx));
        String[] force = Cfg.split(Cfg.forceWords(ctx));

        for (It it : items) {
            String s = it.text.length() > 0 ? it.text : it.desc;
            if (s.length() == 0) continue;

            if (it.cls.contains("EditText")) commentBox = true;

            for (String k : exclude) if (k.length() > 0 && s.contains(k)) excludeHit = true;
            for (String k : force) if (k.length() > 0 && s.contains(k)) forceHit = true;

            if (it.text.equals("首页") && it.t > h * 0.72) navHome = true;
            if (it.text.equals("我的") && it.t > h * 0.72) navMine = true;
            if (it.text.equals("简介")) tabIntro = true;
            if (it.text.equals("相关推荐") || it.text.equals("评论")) tabRelated = true;

            // ---- 搜索结果页特征：顶部筛选栏 + 顶部搜索框 ----
            if (it.t < h * 0.16) {
                for (String tb : SEARCH_TABS) if (tb.equals(it.text)) searchTabs.add(it.text);
            }
            if (it.t < h * 0.12 && (it.text.contains("搜索") || it.desc.contains("搜索"))) {
                searchWord = true;
            }

            // ---- 评论区特征 ----
            // 只看左边，右侧竖排互动栏的「评论」按钮在 x > 0.7W，不能算进来
            if (it.text.equals("评论") && it.l < w * 0.55) commentTab = true;
            if (s.contains("条评论") || it.text.equals("按热度") || it.text.equals("按时间")
                    || it.text.equals("最新") || it.text.equals("最热")) {
                commentList = true;
            }

            if (it.text.equals("关注") || it.desc.contains("关注")) follow = true;
            if (DURATION.matcher(it.text).matches()) {
                duration = true;
                durationCount++;
            }

            // ---- 直播间特征 ----
            for (String lw : LIVE_STRONG) if (s.contains(lw)) liveStrong++;
            for (String lw : LIVE_WEAK) if (s.contains(lw)) liveWeak++;

            if (s.contains("点赞")) like = true;
            if (s.contains("投币")) coin = true;
            if (s.contains("收藏")) fav = true;
            if (s.contains("分享")) share = true;

            if (s.length() >= 12 && it.t > h * 0.52) longTitle = true;
        }

        // ---------- A2. 底部导航栏结构检测（一票否决） ----------
        // 全屏信息流必须隐藏底部导航，否则会挡住画面。所以底部出现「一排均匀分布的短标签」
        // 就一定是普通页面（首页/动态/我的等列表页）。
        // 用结构而不是文案来判断，这样 B 站改文案也不失效。
        boolean bottomNav = false;
        java.util.HashMap<Integer, java.util.List<It>> rows = new java.util.HashMap<>();
        for (It it : items) {
            if (it.t < h * 0.85) continue;
            String s = it.text;
            if (s.length() < 1 || s.length() > 4) continue;
            if (NUMERIC.matcher(s).matches()) continue;
            if (DURATION.matcher(s).matches()) continue;
            Integer row = it.t / 60;
            java.util.List<It> list = rows.get(row);
            if (list == null) {
                list = new ArrayList<>();
                rows.put(row, list);
            }
            list.add(it);
        }
        for (java.util.List<It> r : rows.values()) {
            if (r.size() < 3) continue;
            int minL = Integer.MAX_VALUE, maxR = Integer.MIN_VALUE;
            for (It it : r) {
                if (it.l < minL) minL = it.l;
                if (it.r > maxR) maxR = it.r;
            }
            if (maxR - minL > w * 0.6) {     // 横跨大半个屏幕 = 导航栏
                bottomNav = true;
                break;
            }
        }

        int cat = 0;
        if (like) cat++;
        if (coin) cat++;
        if (fav) cat++;
        if (share) cat++;

        int s = 0;
        if (cat >= 3) s += 3;
        else if (cat >= 1) s += 1;
        if (follow) s += 2;
        if (duration) s += 2;
        if (longTitle) s += 2;
        if (commentBox) s -= 6;
        if (tabIntro && tabRelated) s -= 5;
        else if (tabIntro || tabRelated) s -= 2;
        if (navHome && navMine) s -= 3;
        else if (navHome) s -= 2;
        if (forceHit) s += 4;
        if (excludeHit) s -= 8;

        res.score = s;

        // 搜索结果页：筛选栏里出现 2 个以上不同词，或「搜索」+ 至少 1 个筛选词
        boolean searchPage = searchTabs.size() >= 2 || (searchWord && searchTabs.size() >= 1);

        // 直播间：强词单个即命中，弱词要凑够 2 个（防止「开箱一堆礼物」这类标题被误杀）
        boolean livePage = liveStrong >= 1 || liveWeak >= 2;

        // 硬否决：任意一条命中，一律不算视频流
        boolean veto =
                commentBox                     // 有评论输入框 => 播放页
                        || (tabIntro && tabRelated)   // 有简介+相关推荐 => 播放页
                        || navHome || navMine         // 底部导航文案命中 => 列表页
                        || bottomNav                  // 底部有导航栏结构 => 列表页
                        || durationCount >= 2         // 一屏多个时长 => 列表页
                        || searchPage                 // 顶部搜索筛选栏 => 搜索结果页
                        || commentTab                 // 左侧「评论」标签 => 评论区
                        || commentList                // 条数/排序 => 评论区
                        || livePage;                  // 人气/礼物/人看过 => 直播间

        res.isFeed = (s >= 3) && !veto;

        // ---------- B. 静止锚点 ----------
        // 只有和上一帧位置完全一致的元素才是「锚点」，弹幕因为在滚，永远不满足。
        boolean comparable = prevAt > 0 && (now - prevAt) <= 1200L;
        boolean sameWindow = true;

        List<String> anchors = new ArrayList<>();
        if (comparable) {
            for (It it : items) {
                String tx = it.text;
                if (tx.length() < 2 || tx.length() > 60) continue;
                if (!prevKeys.contains(it.key())) continue;      // 位置变过 => 动画元素，丢弃

                boolean inTitleZone = it.t > h * 0.55;                      // 底部标题/UP主区
                boolean inRailZone = it.l > w * 0.70 && it.t > h * 0.12;    // 右侧互动栏
                if (!inTitleZone && !inRailZone) continue;

                if (NUMERIC.matcher(tx).matches()) continue;                // 点赞数之类会变
                if (PROGRESS.matcher(tx).find()) continue;
                if (isUiWord(tx)) continue;
                if (isVolatile(tx)) continue;

                anchors.add(tx);
            }
        }

        // 更新快照（整体替换引用，零拷贝）
        Set<String> curKeys = new HashSet<>();
        for (It it : items) curKeys.add(it.key());
        prevKeys = curKeys;
        prevAt = now;

        res.anchors = anchors;

        // ---------- 诊断文本 ----------
        StringBuilder sb = new StringBuilder();
        sb.append("判定：").append(res.isFeed ? "▶ 视频流（计入）" : "— 非视频流（不计数)");
        sb.append("\n分数=").append(s)
                .append("   互动栏=").append(cat)
                .append("  关注=").append(follow ? 1 : 0)
                .append("  时长=").append(duration ? 1 : 0);
        sb.append("\n评论框=").append(commentBox ? 1 : 0)
                .append("   简介/相关=").append(tabIntro ? 1 : 0).append("/").append(tabRelated ? 1 : 0)
                .append("   底部导航=").append(navHome ? 1 : 0).append("/").append(navMine ? 1 : 0)
                .append("\n底部导航栏结构=").append(bottomNav ? "有（列表页）" : "无")
                .append("   一屏时长标签数=").append(durationCount);
        sb.append("\n强判词=").append(forceHit ? 1 : 0).append("  排除词=").append(excludeHit ? 1 : 0);
        sb.append("\n搜索筛选栏=").append(searchTabs.isEmpty() ? "无" : searchTabs.toString())
                .append("   搜索框=").append(searchWord ? 1 : 0);
        sb.append("\n评论标签=").append(commentTab ? 1 : 0)
                .append("   评论条数/排序=").append(commentList ? 1 : 0);
        sb.append("\n直播强特征=").append(liveStrong)
                .append("   直播弱特征=").append(liveWeak);
        if (veto) {
            sb.append("\n⛔ 已被一票否决：");
            if (commentBox) sb.append("有评论框 ");
            if (tabIntro && tabRelated) sb.append("有简介+相关推荐 ");
            if (navHome || navMine) sb.append("底部有首页/我的 ");
            if (bottomNav) sb.append("底部有导航栏 ");
            if (durationCount >= 2) sb.append("一屏多个时长(").append(durationCount).append(") ");
            if (searchPage) sb.append("搜索结果页(筛选栏) ");
            if (commentTab) sb.append("评论区(评论标签) ");
            if (commentList) sb.append("评论区(条数/排序) ");
            if (livePage) sb.append("直播间(人气/礼物/人看过) ");
        }
        sb.append("\n\n静止锚点（" ).append(anchors.size()).append(" 个，弹幕不会出现在这里）：\n");
        int k = 0;
        for (String a : anchors) {
            if (k++ >= 6) {
                sb.append("  … 等 ").append(anchors.size()).append(" 项\n");
                break;
            }
            sb.append("  · ").append(a.length() > 22 ? a.substring(0, 22) + "…" : a).append('\n');
        }
        if (anchors.isEmpty()) sb.append("  （本帧无锚点：可能正好在上滑动画中）\n");

        res.debug = sb.toString();
        return res;
    }

    private static boolean isUiWord(String s) {
        for (String x : UI_WORDS) if (x.equals(s)) return true;
        return false;
    }

    private static boolean isVolatile(String s) {
        for (String x : VOLATILE_WORDS) if (s.contains(x)) return true;
        return false;
    }

    /** 两个锚点集合的 Jaccard 相似度。 */
    public static double similarity(List<String> a, List<String> b) {
        if (a == null || b == null) return 0.0;
        Set<String> sa = new HashSet<>(a);
        Set<String> sb = new HashSet<>(b);
        if (sa.isEmpty() || sb.isEmpty()) return 0.0;
        int inter = 0;
        for (String x : sb) if (sa.contains(x)) inter++;
        int union = sa.size() + sb.size() - inter;
        return union == 0 ? 0.0 : (double) inter / union;
    }
}