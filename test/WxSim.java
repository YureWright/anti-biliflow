import java.util.ArrayList;
import java.util.List;

/**
 * 微信视频号判定的离线验证（v1.6）。
 * 复刻 FeedDetector.evalWechat 的算法与常量，不依赖 Android 类，纯 JVM 运行。
 *
 * 编译运行：
 *   javac -d out test/WxSim.java
 *   java -cp out WxSim
 */
public class WxSim {

    static final int W = 1080;
    static final int H = 2340;

    static class N {
        String text;
        int l, t, r, b;

        N(String text, int l, int t, int w, int h) {
            this.text = text;
            this.l = l;
            this.t = t;
            this.r = l + w;
            this.b = t + h;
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

    /** 复刻 hasBottomBar。 */
    static boolean hasBottomBar(List<N> items) {
        java.util.Map<Integer, List<N>> rows = new java.util.HashMap<>();
        for (N it : items) {
            if (it.t < H * 0.85) continue;
            String s = it.text;
            if (s.length() < 1 || s.length() > 4) continue;
            if (s.matches("^[\\d.,]+\\s*[万亿wW]?$")) continue;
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

        int midText = 0, rightText = 0;
        boolean bottomCaption = false, hasEdit = false;

        for (N it : items) {
            String s = it.text;
            if (s.length() == 0) continue;
            if (s.contains(":input:")) hasEdit = true;

            if (it.t > H * 0.22 && it.b < H * 0.62 && it.l < W * 0.75) {
                if (!isUiWord(it.text)) midText++;
            }
            if (it.l > W * 0.72 && it.t > H * 0.25 && it.t < H * 0.88) {
                if (!isUiWord(it.text)) rightText++;
            }
            if (it.t > H * 0.60 && s.length() >= 6 && !isVolatile(s)) {
                bottomCaption = true;
            }
        }

        boolean videoCanvas = midText <= 2;
        int s = 0;
        if (videoCanvas) s += 3;
        if (rightText >= 2) s += 2;
        if (bottomCaption) s += 1;

        boolean veto = bottomTab;
        boolean isFeed = (s >= 4) && !veto && videoCanvas;

        System.out.println("── " + name);
        System.out.println("   分数=" + s
                + "  中部文本=" + midText + "(空=" + (videoCanvas ? 1 : 0) + ")"
                + "  右侧=" + rightText
                + "  底部文案=" + (bottomCaption ? 1 : 0)
                + "  底部Tab=" + (bottomTab ? 1 : 0)
                + "  输入框=" + (hasEdit ? 1 : 0));
        System.out.println("   => " + (isFeed ? "判定为视频流（计入，可能锁机）" : "非视频流（不计数）"));
        return isFeed;
    }

    public static void main(String[] a) {
        int pass = 0, total = 0;

        // ---- A. 视频号信息流：中部是视频画面，右侧互动数，底部文案
        List<N> feed = new ArrayList<>();
        feed.add(new N("1.2万", 940, 1180, 110, 60));
        feed.add(new N("3287", 940, 1380, 110, 60));
        feed.add(new N("164", 940, 1560, 110, 60));
        feed.add(new N("某某日报", 70, 1560, 300, 56));
        feed.add(new N("这是今天最重要的一条消息，看完记得转给家里人", 70, 1640, 800, 60));
        total++;
        if (evaluate(feed, "A 微信视频号信息流")) pass++;

        // ---- B. 微信聊天列表：满是文字 + 底部四个 Tab
        List<N> chat = new ArrayList<>();
        chat.add(new N("张三", 90, 800, 120, 50));
        chat.add(new N("晚上一起吃饭吗", 90, 860, 380, 50));
        chat.add(new N("李四", 90, 1100, 120, 50));
        chat.add(new N("收到，明天见", 90, 1160, 380, 50));
        chat.add(new N("王五", 90, 1400, 120, 50));
        chat.add(new N("文件已发你邮箱了", 90, 1460, 420, 50));
        chat.add(new N("微信", 60, 2200, 90, 60));
        chat.add(new N("通讯录", 330, 2200, 120, 60));
        chat.add(new N("发现", 610, 2200, 80, 60));
        chat.add(new N("我", 900, 2200, 50, 60));
        total++;
        if (!evaluate(chat, "B 微信聊天列表")) pass++;

        // ---- C. 微信「发现」页：列表 + 底部 Tab
        List<N> discover = new ArrayList<>();
        discover.add(new N("朋友圈", 90, 700, 200, 55));
        discover.add(new N("视频号", 90, 900, 200, 55));
        discover.add(new N("扫一扫", 90, 1100, 200, 55));
        discover.add(new N("搜一搜", 90, 1300, 200, 55));
        discover.add(new N("小程序", 90, 1500, 200, 55));
        discover.add(new N("微信", 60, 2200, 90, 60));
        discover.add(new N("通讯录", 330, 2200, 120, 60));
        discover.add(new N("发现", 610, 2200, 80, 60));
        discover.add(new N("我", 900, 2200, 50, 60));
        total++;
        if (!evaluate(discover, "C 微信发现页")) pass++;

        // ---- D. 视频号里点开评论：下半屏被评论面板占据
        List<N> cmt = new ArrayList<>();
        cmt.add(new N("1.2万", 940, 900, 110, 60));
        cmt.add(new N("共 3287 条评论", 70, 1150, 500, 56));
        cmt.add(new N("用户A：这个真的太离谱了哈哈哈", 70, 1260, 850, 56));
        cmt.add(new N("用户B：我也遇到过一模一样的情况", 70, 1380, 850, 56));
        cmt.add(new N("用户C：求个链接谢谢", 70, 1500, 850, 56));
        cmt.add(new N("某某日报", 70, 1750, 300, 56));
        total++;
        if (!evaluate(cmt, "D 视频号评论面板")) pass++;

        // ---- E. 微信图片查看器（全屏看图）：中部没字但也没有互动数
        List<N> img = new ArrayList<>();
        img.add(new N("编辑", 60, 2200, 90, 50));
        img.add(new N("分享", 900, 2200, 90, 50));
        total++;
        if (!evaluate(img, "E 微信全屏看图")) pass++;

        // ---- F. 视频号，但右栏读不到数字（无障碍被微信屏蔽）——靠中部空 + 底部文案
        List<N> feed2 = new ArrayList<>();
        feed2.add(new N("某某日报", 70, 1560, 300, 56));
        feed2.add(new N("这是今天最重要的一条消息，看完记得转给家里人", 70, 1640, 800, 60));
        total++;
        if (evaluate(feed2, "F 视频号（右栏读不到）")) pass++;

        System.out.println();
        System.out.println("通过 " + pass + "/" + total);
        if (pass < total) System.exit(1);
    }
}