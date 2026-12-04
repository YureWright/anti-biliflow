package com.qyr.bilifence;

import android.content.Context;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 视频流判定核心，支持 B 站和微信视频号两套规则。
 *
 * 两层结构：
 *   A) 「是不是全屏信息流」—— 控件特征打分 + 硬否决
 *   B) 「有没有换到下一个视频」—— 静止锚点集合的重叠率
 *
 * 弹幕/评论这类实时变化的东西永远不会进锚点，因为锚点要求「两帧坐标完全没动」
 * 且「位于底部标题区或右侧互动栏」。
 */
public class FeedDetector {

    public static final int P_BILI = 1;
    public static final int P_WECHAT = 2;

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

    /**
     * 锚点要排除的「纯 UI 词」。两套平台分开列，绝不能混用：
     * B 站的全屏流底部锚点本来就少（标题 + UP 主名），多排除一个词就可能跌破 2 个，
     * 导致换页永远不触发 —— v1.6 第一版把微信词写进同一张表，就是这么把 B 站搞挂的。
     */
    private static final String[] UI_WORDS_BILI = {
            "首页", "我的", "动态", "热门", "关注", "点赞", "投币", "收藏", "分享", "充电",
            "评论", "弹幕", "简介", "相关推荐", "上滑", "下滑", "搜索", "发送", "复制",
            "已关注", "稍后再看", "不感兴趣", "倍速", "自动连播"
    };

    private static final String[] UI_WORDS_WECHAT = {
            "微信", "通讯录", "发现", "我", "返回", "关闭", "更多",
            "关注", "朋友", "推荐", "点赞", "评论", "分享", "收藏"
    };

    private static final String[] VOLATILE_WORDS = {
            "正在看", "人看", "人在看", "热度", "在线", "加载中", "网络", "播放", "弹幕数"
    };

    /** 上一帧的「文本@坐标」快照，用于剔除动画元素。 */
    private static Set<String> prevKeys = new HashSet<>();
    private static long prevAt = 0L;

    private static class It {
        String text = "";
        String desc = "";
        String cls = "";
        int l, t, r, b;

        /** text 为空时用 contentDescription，否则一堆空 text 节点会互相冒充锚点。 */
        String label() {
            return text.length() > 0 ? text : desc;
        }

        String key() {
            // 坐标量化到 4px，容忍一点点渲染抖动，但不容忍弹幕那种位移
            return label() + "\u0001" + (l / 4) + "\u0001" + (t / 4);
        }
    }

    // ================= 对外入口 =================

    public static Result evaluate(AccessibilityNodeInfo root, int w, int h, Context ctx, long now) {
        return evaluate(root, w, h, ctx, now, P_BILI);
    }

    public static Result evaluate(AccessibilityNodeInfo root, int w, int h,
                                  Context ctx, long now, int platform) {
        Result res = new Result();
        if (root == null || w <= 0 || h <= 0) return res;

        List<It> items = collect(root, platform == P_WECHAT ? 1400 : 2200);
        res.anchors = anchorsOf(items, w, h, now, platform);

        if (platform == P_WECHAT) evalWechat(res, items, w, h);
        else evalBili(res, items, w, h, ctx);
        return res;
    }

    // ================= 节点收集 =================

    private static List<It> collect(AccessibilityNodeInfo root, int maxNodes) {
        ArrayList<It> items = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        Rect rect = new Rect();

        while (!q.isEmpty() && guard < maxNodes) {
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
        return items;
    }

    // ================= 静止锚点 =================

    /** 区域收紧时，锚点少于这个数就退化成「全屏静止文本」。 */
    private static final int STRICT_ANCHOR_MIN = 2;

    private static List<String> anchorsOf(List<It> items, int w, int h, long now, int platform) {
        boolean comparable = prevAt > 0 && (now - prevAt) <= 1200L;

        List<String> strict = new ArrayList<>();   // 底部标题区 / 右侧互动栏
        List<String> loose = new ArrayList<>();    // 全屏静止文本（兜底）

        if (comparable) {
            for (It it : items) {
                String tx = it.label();
                if (tx.length() < 2 || tx.length() > 60) continue;
                if (!prevKeys.contains(it.key())) continue;      // 位置变过 => 动画元素，丢弃

                if (NUMERIC.matcher(tx).matches()) continue;                // 点赞数之类会变
                if (PROGRESS.matcher(tx).find()) continue;                  // 01:23 / 05:40
                if (DURATION.matcher(tx).matches()) continue;               // 可能是播放进度，会走秒
                if (isUiWord(tx, platform)) continue;
                if (isVolatile(tx)) continue;

                boolean inTitleZone = it.t > h * 0.55;                      // 底部标题/UP主区
                boolean inRailZone = it.l > w * 0.70 && it.t > h * 0.12;    // 右侧互动栏
                if (inTitleZone || inRailZone) strict.add(tx);
                loose.add(tx);
            }
        }

        List<String> anchors;
        if (strict.size() >= STRICT_ANCHOR_MIN) {
            anchors = dedup(strict);
        } else {
            // 收紧区域凑不够 2 个，就放宽到全屏。
            // 安全性不受影响：能进集合的前提是「两帧坐标完全没动」，滚动的弹幕依然进不来。
            anchors = dedup(loose);
        }

        Set<String> curKeys = new HashSet<>();
        for (It it : items) curKeys.add(it.key());
        prevKeys = curKeys;
        prevAt = now;

        return anchors;
    }

    private static List<String> dedup(List<String> in) {
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>(in.size());
        for (String s : in) if (seen.add(s)) out.add(s);
        return out;
    }

    // ================= B 站判定 =================

    private static void evalBili(Result res, List<It> items, int w, int h, Context ctx) {
        boolean commentBox = false, tabIntro = false, tabRelated = false;
        boolean navHome = false, navMine = false;
        boolean follow = false, duration = false, longTitle = false;
        boolean like = false, coin = false, fav = false, share = false;
        boolean forceHit = false, excludeHit = false;
        int durationCount = 0;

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

            if (it.text.equals("关注") || it.desc.contains("关注")) follow = true;
            if (DURATION.matcher(it.text).matches()) {
                duration = true;
                durationCount++;
            }

            if (s.contains("点赞")) like = true;
            if (s.contains("投币")) coin = true;
            if (s.contains("收藏")) fav = true;
            if (s.contains("分享")) share = true;

            if (s.length() >= 12 && it.t > h * 0.52) longTitle = true;
        }

        boolean bottomNav = hasBottomBar(items, w, h);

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

        boolean veto =
                commentBox                     // 有评论输入框 => 播放页
                        || (tabIntro && tabRelated)   // 有简介+相关推荐 => 播放页
                        || navHome || navMine         // 底部导航文案命中 => 列表页
                        || bottomNav                  // 底部有导航栏结构 => 列表页
                        || durationCount >= 2;        // 一屏多个时长 => 列表页

        res.isFeed = (s >= 3) && !veto;

        StringBuilder sb = new StringBuilder();
        sb.append("【B站】判定：").append(res.isFeed ? "▶ 视频流（计入）" : "— 非视频流（不计数)");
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
        if (veto) {
            sb.append("\n⛔ 已被一票否决：");
            if (commentBox) sb.append("有评论框 ");
            if (tabIntro && tabRelated) sb.append("有简介+相关推荐 ");
            if (navHome || navMine) sb.append("底部有首页/我的 ");
            if (bottomNav) sb.append("底部有导航栏 ");
            if (durationCount >= 2) sb.append("一屏多个时长(").append(durationCount).append(") ");
        }
        sb.append(anchorText(res.anchors));
        res.debug = sb.toString();
    }

    // ================= 微信视频号判定 =================

    /**
     * 视频号判定（按真机截图校准）。
     *
     * 真实布局（截图 841x1860）：
     *   顶部 y≈0.07~0.10： 「关注」「朋友」「推荐」三个 Tab
     *   中部 y≈0.12~0.82： 视频画面（视频里的字是像素，读不到节点树，所以这里基本没文本）
     *   底部 y≈0.83~0.87： 「弹」字幕开关、音乐卡片「♪ 傻子的约定 · 听全曲 >」
     *   底部 y≈0.90：      话题文案「#解压视频#小游戏」
     *   底部 y≈0.96：      头像 + 账号名 + 「+关注」 + 点赞/转发/收藏/评论 四个横排数字
     *
     * 注意：和 B 站完全不同 —— 视频号的互动数在**底部横排**（B 站是右侧竖排），
     * 而且底部自带评论输入框，所以 B 站那套「有输入框就否决」在这里绝对不能沿用。
     */
    private static void evalWechat(Result res, List<It> items, int w, int h) {
        boolean bottomTab = hasBottomBar(items, w, h);

        int midText = 0;              // 中部视频画面区的文本数（视频里的字读不到，所以应该 ≈0）
        boolean caption = false;      // 底部话题/文案
        boolean followBtn = false;    // 「+关注」
        boolean topTab = false;       // 顶部「推荐 / 朋友 / 关注」
        boolean musicCard = false;    // 「听全曲」
        int numCount = 0;             // 底部横排的互动数字
        int numMinX = Integer.MAX_VALUE, numMaxX = Integer.MIN_VALUE;
        boolean hasEdit = false;

        for (It it : items) {
            String s = it.text.length() > 0 ? it.text : it.desc;
            if (s.length() == 0) continue;
            if (it.cls.contains("EditText")) hasEdit = true;

            // ---- 中部视频画面区：这一带出现成片文字，就是列表/评论区，不是视频
            if (it.t > h * 0.20 && it.b < h * 0.66 && it.l < w * 0.75) {
                if (!isUiWord(it.label(), P_WECHAT)) midText++;
            }

            // ---- 顶部 Tab（视频号独有，微信其他页面没有这个组合）
            if (it.t < h * 0.16 && (s.equals("推荐") || s.equals("朋友") || s.equals("关注"))) {
                topTab = true;
            }

            // ---- 底部区（文案、关注按钮、互动数字都在这）
            if (it.t > h * 0.70) {
                if (s.length() >= 6 && !isVolatile(s)) caption = true;
                if (s.contains("关注") && s.length() <= 5) followBtn = true;
                if (s.contains("听全曲")) musicCard = true;
                if (NUMERIC.matcher(it.text).matches() && it.text.length() <= 8) {
                    numCount++;
                    if (it.l < numMinX) numMinX = it.l;
                    if (it.r > numMaxX) numMaxX = it.r;
                }
            }
        }

        boolean numberRow = numCount >= 2 && (numMaxX - numMinX) > w * 0.22;
        boolean videoCanvas = midText <= 2;   // 中部基本没字 => 是视频画面

        int s = 0;
        if (videoCanvas) s += 3;
        if (numberRow) s += 2;
        if (followBtn) s += 2;
        if (topTab) s += 1;
        if (caption || musicCard) s += 1;

        res.score = s;

        // 微信主界面（有底部 Tab）一律否决
        boolean veto = bottomTab;

        // 中部必须是视频画面，这是必要条件：评论区/聊天列表中部一定有字
        res.isFeed = (s >= 5) && !veto && videoCanvas;

        StringBuilder sb = new StringBuilder();
        sb.append("【微信视频号】判定：").append(res.isFeed ? "▶ 视频流（计入）" : "— 非视频流（不计数)");
        sb.append("\n分数=").append(s)
                .append("   中部空=").append(videoCanvas ? 1 : 0)
                .append("  底部数字=").append(numCount).append(numberRow ? "(成排)" : "")
                .append("  +关注=").append(followBtn ? 1 : 0)
                .append("  顶部Tab=").append(topTab ? 1 : 0)
                .append("  文案=").append(caption ? 1 : 0);
        sb.append("\n底部Tab(微信主界面)=").append(bottomTab ? "有 → 否决" : "无")
                .append("   中部文本数=").append(midText)
                .append("   有输入框=").append(hasEdit ? 1 : 0);
        sb.append(anchorText(res.anchors));
        sb.append("\n提示：若一直显示「非视频流」，把这段截图发我。");
        res.debug = sb.toString();
    }

    // ================= 共用工具 =================

    /** 底部是否有「一排均匀分布、横跨大半个屏幕的短标签」——即 App 的底部导航栏。 */
    private static boolean hasBottomBar(List<It> items, int w, int h) {
        Map<Integer, List<It>> rows = new HashMap<>();
        for (It it : items) {
            if (it.t < h * 0.85) continue;
            String s = it.text;
            if (s.length() < 1 || s.length() > 4) continue;
            if (NUMERIC.matcher(s).matches()) continue;
            if (DURATION.matcher(s).matches()) continue;
            Integer row = it.t / 60;
            List<It> list = rows.get(row);
            if (list == null) {
                list = new ArrayList<>();
                rows.put(row, list);
            }
            list.add(it);
        }
        for (List<It> r : rows.values()) {
            if (r.size() < 3) continue;
            int minL = Integer.MAX_VALUE, maxR = Integer.MIN_VALUE;
            for (It it : r) {
                if (it.l < minL) minL = it.l;
                if (it.r > maxR) maxR = it.r;
            }
            if (maxR - minL > w * 0.6) return true;
        }
        return false;
    }

    private static String anchorText(List<String> anchors) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n\n静止锚点（").append(anchors.size()).append(" 个，弹幕不会出现在这里）：\n");
        int k = 0;
        for (String a : anchors) {
            if (k++ >= 6) {
                sb.append("  … 等 ").append(anchors.size()).append(" 项\n");
                break;
            }
            sb.append("  · ").append(a.length() > 22 ? a.substring(0, 22) + "…" : a).append('\n');
        }
        if (anchors.isEmpty()) sb.append("  （本帧无锚点：可能正好在上滑动画中）\n");
        return sb.toString();
    }

    private static boolean isUiWord(String s, int platform) {
        String[] words = platform == P_WECHAT ? UI_WORDS_WECHAT : UI_WORDS_BILI;
        for (String x : words) if (x.equals(s)) return true;
        return false;
    }

    private static boolean isVolatile(String s) {
        for (String x : VOLATILE_WORDS) if (s.contains(x)) return true;
        return false;
    }

    /**
     * 两个锚点集合的「重叠率」= 交集 ÷ 较小集合的大小。
     *
     * 刻意不用 Jaccard（交集÷并集）：同一个视频停在那一屏时，弹幕会不断出现并
     * 被当成静止锚点加进集合，并集越来越大，Jaccard 会被稀释到阈值以下，
     * 表现为「手没动却被算划了一个」。除以较小集合就没这个问题。
     */
    public static double overlap(List<String> a, List<String> b) {
        if (a == null || b == null) return 0.0;
        Set<String> sa = new HashSet<>(a);
        Set<String> sb = new HashSet<>(b);
        if (sa.isEmpty() || sb.isEmpty()) return 0.0;
        int inter = 0;
        for (String x : sb) if (sa.contains(x)) inter++;
        int min = Math.min(sa.size(), sb.size());
        return min == 0 ? 0.0 : (double) inter / min;
    }

    /** 兼容旧调用名。 */
    public static double similarity(List<String> a, List<String> b) {
        return overlap(a, b);
    }
}