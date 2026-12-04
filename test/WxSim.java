import java.util.ArrayList;
import java.util.List;

/**
 * 微信视频号判定的离线验证（v1.6）。
 * 用例 A 完全按用户提供的真机截图（841x1860）等比换算到 1080x2340 构造。
 *
 * 编译运行：
 *   javac -encoding UTF-8 WxSim.java && java WxSim
 */
public class WxSim {

    static final int W = 1080;
    static final int H = 2340;

    static class N {
        String text;
        int l, t, r, b;

        N(String text, double xp, double yp, int wid) {
            this.text = text;
            this.l = (int) (xp * W);
            this.t = (int) (yp * H);
            this.r = this.l + wid;
            this.b = this.t + 56;
        }
    }

    static final String[] UI_WORDS = {
            "首页", "我的", "动态", "热门", "关注", "点赞", "投币", "收藏", "分享", "充电",
            "评论", "弹幕", "简介", "相关推荐", "上滑", "下滑", "搜索", "发送", "复制",
            "已关注", "稍后再看", "不感兴趣", "倍速", "自动连播",
            "微信", "通讯录", "发现", "我", "返回", "关闭", "更多"
    };

    static final String[] VOLATILE_WORDS = {
            "正在看", "人看", "人在看", "热度", "在线", "加载中", "网络", "播放", "弹幕数"
    };

    static boolean isUiWord(String s) {
        for (String x : UI_WORDS) if (x.equals(s)) return true;
        return false;
    }

    static boolean isVolatile(String s) {
        for (String x : VOLATILE_WORDS) if (s.contains(x)) return true;
        return false;
    }

    static boolean isNumeric(String s) {
        return s.matches("^[\\d.,]+\\s*[万亿wW]?$");
    }

    /** 复刻 hasBottomBar */
    static boolean hasBottomBar(List<N> items) {
        java.util.Map<Integer, List<N>> rows = new java.util.HashMap<>();
        for (N it : items) {
            if (it.t < H * 0.85) continue;
            String s = it.text;
            if (s.length() < 1 || s.length() > 4) continue;
            if (isNumeric(s)) continue;
            if (s.matches("^\\d{1,2}:\\d{2}(:\\d{2})?$")) continue;
            Integer row = it.t / 60;
            List<N> list = rows.get(row);
            if (list == null) {
                list = new ArrayList<>();
                rows.put(row, list);
            }
            list.add(it);
        }
        for (List<N> r : rows.values()) {
            if (r.size() < 3) continue;
            int minL = Integer.MAX_VALUE, maxR = Integer.MIN_VALUE;
            for (N it : r) {
                if (it.l < minL) minL = it.l;
                if (it.r > maxR) maxR = it.r;
            }
            if (maxR - minL > W * 0.6) return true;
        }
        return false;
    }

    static boolean evaluate(List<N> items, String name) {
        boolean bottomTab = hasBottomBar(items);

        int midText = 0, numCount = 0;
        int numMinX = Integer.MAX_VALUE, numMaxX = Integer.MIN_VALUE;
        boolean caption = false, followBtn = false, topTab = false, musicCard = false, hasEdit = false;

        for (N it : items) {
            String s = it.text;
            if (s.length() == 0) continue;
            if (s.contains(":input:")) hasEdit = true;

            if (it.t > H * 0.20 && it.b < H * 0.66 && it.l < W * 0.75) {
                if (!isUiWord(it.text)) midText++;
            }
            if (it.t < H * 0.16 && (s.equals("推荐") || s.equals("朋友") || s.equals("关注"))) {
                topTab = true;
            }
            if (it.t > H * 0.70) {
                if (s.length() >= 6 && !isVolatile(s)) caption = true;
                if (s.contains("关注") && s.length() <= 5) followBtn = true;
                if (s.contains("听全曲")) musicCard = true;
                if (isNumeric(it.text) && it.text.length() <= 8) {
                    numCount++;
                    if (it.l < numMinX) numMinX = it.l;
                    if (it.r > numMaxX) numMaxX = it.r;
                }
            }
        }

        boolean numberRow = numCount >= 2 && (numMaxX - numMinX) > W * 0.22;
        boolean videoCanvas = midText <= 2;

        int s = 0;
        if (videoCanvas) s += 3;
        if (numberRow) s += 2;
        if (followBtn) s += 2;
        if (topTab) s += 1;
        if (caption || musicCard) s += 1;

        boolean veto = bottomTab;
        boolean isFeed = (s >= 5) && !veto && videoCanvas;

        System.out.println("── " + name);
        System.out.println("   分数=" + s
                + "  中部空=" + (videoCanvas ? 1 : 0) + "(文本" + midText + ")"
                + "  底部数字=" + numCount + (numberRow ? "(成排)" : "")
                + "  +关注=" + (followBtn ? 1 : 0)
                + "  顶部Tab=" + (topTab ? 1 : 0)
                + "  文案=" + (caption ? 1 : 0)
                + "  底部Tab=" + (bottomTab ? 1 : 0));
        System.out.println("   => " + (isFeed ? "判定为视频流（计入）" : "非视频流（不计数）"));
        return isFeed;
    }

    public static void main(String[] a) {
        int pass = 0, total = 0;

        // ---- A. 真机截图等比还原：视频号「推荐」信息流
        // 顶部 Tab 0.075 / 视频画面中部无文本 / 底部音乐卡 0.855 / 话题 0.906 / 账号行 0.962
        List<N> feed = new ArrayList<>();
        feed.add(new N("关注", 0.25, 0.075, 90));
        feed.add(new N("朋友", 0.45, 0.075, 90));
        feed.add(new N("推荐", 0.65, 0.075, 90));
        feed.add(new N("弹", 0.95, 0.828, 40));
        feed.add(new N("♪ 傻子的约定 · 听全曲 >", 0.42, 0.853, 420));
        feed.add(new N("#解压视频#小游戏", 0.05, 0.906, 330));
        feed.add(new N("是小喵星人", 0.14, 0.962, 200));
        feed.add(new N("+关注", 0.40, 0.962, 120));
        feed.add(new N("2931", 0.52, 0.966, 90));
        feed.add(new N("1350", 0.63, 0.966, 90));
        feed.add(new N("2052", 0.73, 0.966, 90));
        feed.add(new N("102", 0.83, 0.966, 60));
        total++;
        if (evaluate(feed, "A 视频号信息流（真机截图还原）")) pass++;

        // ---- A2. 同上，但微信没把数字节点暴露出来（无障碍只给了文案和 Tab）
        List<N> feed2 = new ArrayList<>();
        feed2.add(new N("推荐", 0.65, 0.075, 90));
        feed2.add(new N("朋友", 0.45, 0.075, 90));
        feed2.add(new N("#解压视频#小游戏", 0.05, 0.906, 330));
        feed2.add(new N("是小喵星人", 0.14, 0.962, 200));
        feed2.add(new N("+关注", 0.40, 0.962, 120));
        total++;
        if (evaluate(feed2, "A2 视频号（数字读不到）")) pass++;

        // ---- B. 微信聊天列表：满是文字 + 底部四个 Tab
        List<N> chat = new ArrayList<>();
        chat.add(new N("张三", 0.08, 0.34, 120));
        chat.add(new N("晚上一起吃饭吗", 0.08, 0.37, 380));
        chat.add(new N("李四", 0.08, 0.47, 120));
        chat.add(new N("收到，明天见", 0.08, 0.50, 380));
        chat.add(new N("王五", 0.08, 0.60, 120));
        chat.add(new N("文件已发你邮箱了", 0.08, 0.63, 420));
        chat.add(new N("微信", 0.06, 0.96, 90));
        chat.add(new N("通讯录", 0.30, 0.96, 120));
        chat.add(new N("发现", 0.56, 0.96, 80));
        chat.add(new N("我", 0.83, 0.96, 50));
        total++;
        if (!evaluate(chat, "B 微信聊天列表")) pass++;

        // ---- C. 微信「发现」页
        List<N> discover = new ArrayList<>();
        discover.add(new N("朋友圈", 0.08, 0.30, 200));
        discover.add(new N("视频号", 0.08, 0.39, 200));
        discover.add(new N("扫一扫", 0.08, 0.48, 200));
        discover.add(new N("搜一搜", 0.08, 0.56, 200));
        discover.add(new N("小程序", 0.08, 0.64, 200));
        discover.add(new N("微信", 0.06, 0.96, 90));
        discover.add(new N("通讯录", 0.30, 0.96, 120));
        discover.add(new N("发现", 0.56, 0.96, 80));
        discover.add(new N("我", 0.83, 0.96, 50));
        total++;
        if (!evaluate(discover, "C 微信发现页")) pass++;

        // ---- D. 视频号里点开评论：下半屏被评论面板占据，顶部 Tab 消失
        List<N> cmt = new ArrayList<>();
        cmt.add(new N("共 3287 条评论", 0.05, 0.42, 500));
        cmt.add(new N("用户A：这个真的太离谱了哈哈哈", 0.05, 0.48, 850));
        cmt.add(new N("用户B：我也遇到过一模一样的情况", 0.05, 0.53, 850));
        cmt.add(new N("用户C：求个链接谢谢", 0.05, 0.58, 850));
        cmt.add(new N("是小喵星人", 0.14, 0.962, 200));
        cmt.add(new N("2931", 0.52, 0.966, 90));
        cmt.add(new N("1350", 0.63, 0.966, 90));
        total++;
        if (!evaluate(cmt, "D 视频号评论面板")) pass++;

        // ---- E. 微信全屏看图：中部空但没有互动数字和关注按钮
        List<N> img = new ArrayList<>();
        img.add(new N("编辑", 0.06, 0.96, 90));
        img.add(new N("分享", 0.83, 0.96, 90));
        total++;
        if (!evaluate(img, "E 微信全屏看图")) pass++;

        // ---- F. 微信朋友圈某条详情（全屏图文）
        List<N> moments = new ArrayList<>();
        moments.add(new N("张三", 0.08, 0.14, 120));
        moments.add(new N("今天天气真好，出来走走", 0.08, 0.18, 600));
        moments.add(new N("2 小时前", 0.08, 0.24, 200));
        total++;
        if (!evaluate(moments, "F 朋友圈详情")) pass++;

        System.out.println();
        System.out.println("通过 " + pass + "/" + total);
        if (pass < total) System.exit(1);
    }
}