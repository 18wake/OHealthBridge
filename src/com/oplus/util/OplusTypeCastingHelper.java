package com.oplus.util;

import android.content.res.Configuration;
import android.content.res.OplusBaseConfiguration;

/** ColorOS 配置强转在非 OPPO 框架上的安全实现。 */
public final class OplusTypeCastingHelper {
    private OplusTypeCastingHelper() {
    }

    @SuppressWarnings("unchecked")
    public static <T> T typeCasting(Class<T> type, Object value) {
        if (value == null || type == null) return null;
        if (type.isInstance(value)) return (T) value;
        if (value instanceof Configuration
                && "android.content.res.OplusBaseConfiguration".equals(type.getName())) {
            Configuration source = (Configuration) value;
            OplusBaseConfiguration target = new OplusBaseConfiguration();
            target.fontScale = source.fontScale;
            target.mcc = source.mcc;
            target.mnc = source.mnc;
            target.locale = source.locale;
            target.screenLayout = source.screenLayout;
            target.colorMode = source.colorMode;
            target.touchscreen = source.touchscreen;
            target.keyboard = source.keyboard;
            target.keyboardHidden = source.keyboardHidden;
            target.hardKeyboardHidden = source.hardKeyboardHidden;
            target.navigation = source.navigation;
            target.navigationHidden = source.navigationHidden;
            target.orientation = source.orientation;
            target.uiMode = source.uiMode;
            target.screenWidthDp = source.screenWidthDp;
            target.screenHeightDp = source.screenHeightDp;
            target.smallestScreenWidthDp = source.smallestScreenWidthDp;
            target.densityDpi = source.densityDpi;
            return (T) target;
        }
        return null;
    }
}
