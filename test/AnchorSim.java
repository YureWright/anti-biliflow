import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 锚点抽取的回归验证（v1.7）。
 *
 * 复现的 bug：v1.6 第一版把「微信/通讯录/发现/我/返回/关闭/更多」这 7 个词
 * 合并进了 B 站同一张 UI 词表。B 站全屏视频流底部能当锚点的文本本来就只剩
 * 「标题」「更多」两个左右，一旦「更多」被排除，锚点掉到 1 个，
 * 而换页判定要求 >= 2 个锚点，于是永远不触发 —— 表现为「B 站完全不计数」。
 *
 * 编译运行：
 *   javac -encoding UTF-8 AnchorSim.java && java AnchorSim
 */
public class AnchorSim {

    static final int W = 1080;
    static final int H = 2340;

    static class It {
        String text;
        int l, t, r, b;

        It(String text, int l, int t, int w) {
            this.text = text;
            this.l = l;
            this.t = t;
            this.r = l + w;
            this.b = t + 76;
        }

        String key() {
            return text + "\u0001" + (l / 4) + "\u0001" + (t / 4);
        }
    }

    // v1.6 第一版：B 站和微信共用一张表（含"更多"）
    static final String[] WORDS_MERGED = {
            "首页", "我的", "动态", "热门", "关注", "点赞", "投币", "收藏", "分享", "充电",
            "评论", "弹幕", "简介", "相关推荐", "上滑", "下滑", "搜索", "发送", "复制",
            "已关注", "稍后再看", "不感兴趣", "倍速", "自动连播",
            "微信", "通讯录", "发现", "我", "返回", "关闭", "更多"
    };

    // v1.7：B 站专用（就是 v1.5 那张表，一个词都没加）
    static final String[] WORDS_BILI = {
            "首页", "我的", "动态", "热门", "关注", "点赞", "投币", "收藏", "分享", "充电",
            "评论", "弹幕", "简介", "相关推荐", "上滑", "下滑", "搜索", "发送", "复制",
            "已关注", "稍后再看", "不感兴趣", "倍速", "自动连播"
    };

    static boolean isUi(String s, String[] words) {
        for (String x : words) if (x.equals(s)) return true;
        return false;
    }

    static boolean isNum(String s) {
        return s.matches("^[\\d.,]+\\s*[万亿wW]?$");
    }

    static boolean isDur(String s) {
        return s.matches("^\\d{1,2}:\\d{2}(:\\d{2})?$");
    }

    /** 复刻 anchorsOf，strict/loose 两轮。 */
    static List<String> anchors(List<It> items, Set<String> prevKeys,
                                String[] words, boolean useLoose) {
        List<String> strict = new ArrayList<>();
        List<String> loose = new ArrayList<>();
        for (It it : items) {
            String tx = it.text;
            if (tx.length() < 2 || tx.length() > 60) continue;
            if (!prevKeys.contains(it.key())) continue;
            if (isNum(tx) || isDur(tx)) continue;
            if (isUi(tx, words)) continue;

            boolean inTitle = it.t > H * 0.55;
            boolean inRail = it.l > W * 0.70 && it.t > H * 0.12;
            if (inTitle || inRail) strict.add(tx);
            loose.add(tx);
        }
        List<String> out = strict.size() >= 2 ? strict : (useLoose ? loose : strict);
        Set<String> seen = new HashSet<>();
        List<String> ded = new ArrayList<>();
        for (String s : out) if (seen.add(s)) ded.add(s);
        return ded;
    }

    public static void main(String[] a) {
        int pass = 0, total = 0;

        // 第一帧：B 站全屏视频流
        //   标题（底部 y=0.62H）、「更多」（右下 y=0.60H）、两条弹幕（中部）
        List<It> f1 = new ArrayList<>();
        f1.add(new It("【硬核】20分钟看懂LLM原理", 40, (int) (H * 0.62), 800));
        f1.add(new It("更多", 1000, (int) (H * 0.60), 60));
        f1.add(new It("这条弹幕在滚", 200, 900, 400));
        f1.add(new It("还有一条弹幕", 200, 1000, 400));

        Set<String> prev = new HashSet<>();
        for (It it : f1) prev.add(it.key());

        // 第二帧：手不动，弹幕往上滚了 40px，标题和「更多」没动
        List<It> f2 = new ArrayList<>();
        f2.add(new It("【硬核】20分钟看懂LLM原理", 40, (int) (H * 0.62), 800));
        f2.add(new It("更多", 1000, (int) (H * 0.60), 60));
        f2.add(new It("这条弹幕在滚", 200, 860, 400));
        f2.add(new It("还有一条弹幕", 200, 960, 400));

        // ---- 1. 复现：合并词表（含"更多"）→ 锚点只剩 1 个 → 换页永远不触发
        List<String> bad = anchors(f2, prev, WORDS_MERGED, false);
        System.out.println("[1] 合并词表（v1.6 第一版）锚点数 = " + bad.size() + "  " + bad);
        System.out.println("    >= MIN_ANCHORS(2)? " + (bad.size() >= 2) + "   ← 1 个，所以 B 站完全不计数");
        total++;
        if (bad.size() < 2) pass++;

        // ---- 2. 修复：B 站专用词表，"更多"不再被排除 → 锚点 2 个 → 恢复正常
        List<String> good = anchors(f2, prev, WORDS_BILI, true);
        System.out.println("[2] B 站专用词表（v1.7）锚点数 = " + good.size() + "  " + good);
        System.out.println("    >= MIN_ANCHORS(2)? " + (good.size() >= 2) + "   ← 恢复计数");
        total++;
        if (good.size() >= 2) pass++;

        // ---- 3. 极端情况：底部连标题都读不到，只剩中部静止文本 → 全屏兜底救回来
        List<It> f3 = new ArrayList<>();
        f3.add(new It("这条弹幕在滚", 200, 900, 400));
        f3.add(new It("视频简介里的固定文字", 200, 1200, 600));
        f3.add(new It("另一段固定文字", 200, 1300, 600));
        Set<String> prev3 = new HashSet<>();
        for (It it : f3) prev3.add(it.key());

        List<It> f4 = new ArrayList<>();
        f4.add(new It("这条弹幕在滚", 200, 860, 400));
        f4.add(new It("视频简介里的固定文字", 200, 1200, 600));
        f4.add(new It("另一段固定文字", 200, 1300, 600));

        List<String> strictOnly = anchors(f4, prev3, WORDS_BILI, false);
        List<String> withLoose = anchors(f4, prev3, WORDS_BILI, true);
        System.out.println("[3] 无底部锚点时  收紧=" + strictOnly.size() + "  兜底=" + withLoose.size());
        total++;
        if (withLoose.size() >= 2) pass++;

        // ---- 4. 弹幕不能被兜底放进来（安全底线）
        boolean danmakuLeaked = false;
        for (String s : withLoose) if (s.contains("弹幕在滚")) danmakuLeaked = true;
        System.out.println("[4] 兜底后弹幕是否混进锚点 = " + danmakuLeaked + "   （必须 false）");
        total++;
        if (!danmakuLeaked) pass++;

        System.out.println();
        System.out.println("通过 " + pass + "/" + total);
        if (pass < total) System.exit(1);
    }
}