package com.oplus.os;

/**
 * 自包含的 OplusBuild 桩实现（不依赖任何 android.* / OPPO 专有类）。
 *
 * 为什么需要它：
 *   健康 App 引用了 com.oplus.os.OplusBuild 却不在自己 dex 里定义
 *   （全 17 个 dex 的 class_defs 已核实），小米系统也没有该类。
 *   原实现会 NoClassDefFoundError。
 *
 * 为什么不用 oplus-framework.jar 里的真实类：
 *   真实 OplusBuild 的静态初始化链依赖 android.os.OplusPropertyList
 *   （OPPO 魔改 framework），小米没有，加载即崩。
 *
 * 关键作用：
 *   健康 App 的选路开关 o.a.b() 判定为
 *       Build.VERSION.SDK_INT >= 33 && OplusBuild.VERSION.SDK_VERSION >= 30
 *   小米上真实实现会算出 24（ro.build.version.oplusrom 缺失），导致返回 false，
 *   App 转去连接全盘无人声明的 authority，链路断掉。
 *   本桩固定 SDK_VERSION=40，使判定成立，App 走 UMS 的卡片服务分支。
 */
public class OplusBuild {

    public static final int UNKNOWN = 0;

    public static final int OplusOS_1_0 = 1;
    public static final int OplusOS_1_2 = 2;
    public static final int OplusOS_1_4 = 3;
    public static final int OplusOS_2_0 = 4;
    public static final int OplusOS_2_1 = 5;
    public static final int OplusOS_3_0 = 6;
    public static final int OplusOS_3_1 = 7;
    public static final int OplusOS_3_2 = 8;
    public static final int OplusOS_5_0 = 9;
    public static final int OplusOS_5_1 = 10;
    public static final int OplusOS_5_2 = 11;
    public static final int OplusOS_6_0 = 12;
    public static final int OplusOS_6_1 = 13;
    public static final int OplusOS_6_2 = 14;
    public static final int OplusOS_6_7 = 15;
    public static final int OplusOS_7_0 = 16;
    public static final int OplusOS_7_1 = 17;
    public static final int OplusOS_7_2 = 18;
    public static final int OplusOS_11_0 = 19;
    public static final int OplusOS_11_1 = 20;
    public static final int OplusOS_11_2 = 21;
    public static final int OplusOS_11_3 = 22;
    public static final int OplusOS_12_0 = 23;
    public static final int OplusOS_12_1 = 24;
    public static final int OplusOS_12_2 = 25;
    @Deprecated public static final int OplusOS_13_0 = 26;
    @Deprecated public static final int OplusOS_13_1 = 27;

    public static final String MARKET = "";

    public static final class OsdkVersionCodes {
        public static final int OS_13_0 = 26;
        public static final int OS_13_1 = 27;
        public static final int OS_13_1_1 = 28;
        public static final int OS_13_2 = 29;
        public static final int OS_14_0 = 30;
        public static final int OS_14_0_1 = 31;
        public static final int OS_14_0_2 = 32;
        public static final int OS_14_1_0 = 33;
        public static final int OS_15_0_0 = 34;
        public static final int OS_15_0_1 = 35;
        public static final int OS_15_0_2 = 36;
        public static final int OS_16_0 = 37;
        public static final int OS_16_1 = 38;
        public static final int OS_17_0 = 40;
    }

    public static class VERSION {
        public static final String RELEASE = "V15.0.0";
        public static final int SDK_VERSION = 40;
        public static final int SDK_SUB_VERSION = 1;
    }

    public static int getOplusOSVERSION() {
        return VERSION.SDK_VERSION;
    }

    public static String getVersionProp(String property) {
        return "";
    }
}
