package com.oplus.util;

import android.content.Context;

/** ColorOS 动画等级查询在非 OPPO 机型上降级为最低等级。 */
public final class OplusPlatformLevelUtils {
    private static final OplusPlatformLevelUtils INSTANCE = new OplusPlatformLevelUtils();

    private OplusPlatformLevelUtils() {
    }

    public static OplusPlatformLevelUtils getInstance(Context context) {
        return INSTANCE;
    }

    public int getPlatformAnimationLevel() {
        return 0;
    }
}
