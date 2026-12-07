import com.qyr.novideofeed.PixelFlipDetector;

import java.util.Arrays;

/**
 * PixelFlipDetector 离线验证（纯 JVM，不需要手机）。
 * 跑法：
 *   javac -encoding UTF-8 -d tout test\PixelSim.java src\com\qyr\novideofeed\PixelFlipDetector.java
 *   java -Dfile.encoding=UTF-8 -cp tout PixelSim
 */
public class PixelSim {

    static int pass = 0, fail = 0;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + name + (detail == null ? "" : "   " + detail));
        if (ok) pass++; else fail++;
    }

    /** 4x4 = 16 像素，便于手工控制帧差比例。 */
    static byte[] frame(int base, int changed, int newVal) {
        byte[] a = new byte[16];
        Arrays.fill(a, (byte) base);
        for (int i = 0; i < changed && i < 16; i++) a[i] = (byte) newVal;
        return a;
    }

    public static void main(String[] args) {
        System.out.println("=== 像素翻页检测 ===");

        PixelFlipDetector d = new PixelFlipDetector(4, 4);

        // [1] 视频正常播放：低帧差，不触发
        d.reset();
        d.onFrame(frame(0, 0, 0), 1000L);             // 基准帧
        boolean f1 = d.onFrame(frame(0, 4, 60), 1200L);  // 4/16 变 = 0.25
        check("[1] 视频正常播放（帧差 0.25）→ 不算翻页", !f1, "diff=" + d.lastDiff());

        // [2] 一次翻页：从低帧差跳到高帧差，触发一次
        d.reset();
        d.onFrame(frame(0, 0, 0), 1000L);             // 视频A
        d.onFrame(frame(0, 4, 60), 1200L);            // 播放中 0.25
        boolean f2 = d.onFrame(frame(0, 14, 200), 1400L); // 14/16 变 = 0.875 上升沿
        check("[2] 翻页上升沿（0.25→0.875）→ 算翻页", f2, "diff=" + d.lastDiff());

        // [3] 翻页完成后的残留高帧差，不应重复计
        boolean f3 = d.onFrame(frame(0, 14, 210), 1600L); // 仍 0.875，但上一帧已是尖峰
        check("[3] 翻页完成后连续高帧差 → 不重复计", !f3, "diff=" + d.lastDiff());

        // [4] 冷却期内第二页不算（800ms 内）
        d.reset();
        d.onFrame(frame(0, 0, 0), 1000L);
        d.onFrame(frame(0, 4, 60), 1200L);
        boolean f4a = d.onFrame(frame(0, 14, 200), 1400L);  // 第1页，触发
        d.onFrame(frame(0, 2, 60), 1500L);                  // 回落
        boolean f4b = d.onFrame(frame(0, 14, 200), 1700L);  // 距上次触发 300ms < 800ms
        check("[4] 冷却期内快速翻页 → 合并为一次", f4a && !f4b,
                "第一次=" + f4a + " 第二次(300ms后)=" + f4b);

        // [5] 间隔足够长，第二页正常计入
        d.reset();
        d.onFrame(frame(0, 0, 0), 1000L);
        d.onFrame(frame(0, 4, 60), 1200L);
        boolean f5a = d.onFrame(frame(0, 14, 200), 1400L);  // 第1页
        d.onFrame(frame(0, 2, 60), 1500L);
        d.onFrame(frame(0, 4, 60), 1800L);                  // 回落并持续播放
        boolean f5b = d.onFrame(frame(0, 14, 200), 2500L);  // 距上次 1100ms > 800ms
        check("[5] 间隔 >800ms 的第二页 → 计入", f5a && f5b,
                "第一次=" + f5a + " 第二次=" + f5b);

        // [6] 窗口切换：reset 后第一帧不比较
        d.reset();
        d.onFrame(frame(0, 0, 0), 1000L);
        d.onFrame(frame(0, 4, 60), 1200L);
        d.reset();                                        // 切到新页面
        boolean f6 = d.onFrame(frame(0, 15, 255), 1400L); // 新页面第一帧，即使全变也不算
        check("[6] 窗口切换 reset 后第一帧 → 不算翻页", !f6, "diff=" + d.lastDiff());

        // [7] 帧间隔超过 1.2s 视为断流，不跨间隔比较
        d.reset();
        d.onFrame(frame(0, 0, 0), 1000L);
        boolean f7 = d.onFrame(frame(0, 15, 255), 4000L); // 间隔 3s
        check("[7] 两帧间隔 >1.2s → 不算翻页（断流）", !f7, "diff=" + d.lastDiff());

        // [8] 连续三页（A→B→A，每次间隔 >800ms），应触发三次
        d.reset();
        byte[] aBase = frame(0, 0, 0);       // 视频A 基准
        byte[] aPlay = frame(0, 4, 60);      // 视频A 播放中
        byte[] bBase = frame(200, 16, 200);  // 视频B 基准（全 200）
        byte[] bPlay = frame(200, 4, 140);   // 视频B 播放中
        byte[] flipAB = frame(0, 14, 200);   // A→B 翻页中间态
        byte[] flipBA = frame(200, 14, 0);   // B→A 翻页中间态

        int hits = 0;
        long t = 100L;
        d.onFrame(aBase, t);
        for (int page = 0; page < 3; page++) {
            byte[] play = (page % 2 == 0) ? aPlay : bPlay;
            byte[] flip = (page % 2 == 0) ? flipAB : flipBA;
            byte[] base = (page % 2 == 0) ? bBase : aBase;
            t += 100L;
            d.onFrame(play, t);             // 播放中，低帧差
            t += 100L;
            if (d.onFrame(flip, t)) hits++; // 翻页尖峰
            t += 100L;
            d.onFrame(base, t);             // 新视频基准，回落
            t += 600L;                      // 保证下一页在冷却之外
        }
        check("[8] 连续三页（A→B→A）→ 触发三次", hits == 3, "hits=" + hits);

        System.out.println("\n" + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
