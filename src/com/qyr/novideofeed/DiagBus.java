package com.qyr.novideofeed;

/** 诊断信息总线：无障碍服务写入，界面轮询读取。 */
public final class DiagBus {

    public static volatile String text = "等待中…";
    public static volatile long at = 0L;
    /** 服务心跳：每次轮询都更新，用来判断无障碍服务是否还活着。 */
    public static volatile long beat = 0L;

    private DiagBus() {}

    public static void publish(String s) {
        text = s;
        at = System.currentTimeMillis();
    }

    public static void heartbeat() {
        beat = System.currentTimeMillis();
    }

    public static long beatAge() {
        return beat == 0L ? -1L : System.currentTimeMillis() - beat;
    }
}