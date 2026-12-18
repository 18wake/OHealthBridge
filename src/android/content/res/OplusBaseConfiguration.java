package android.content.res;

import java.util.Locale;

/**
 * OPPO 定制的 android.content.res.OplusBaseConfiguration 桩。
 *
 * ColorOS 的 framework 在 android.content.res 下加了 OPPO 专属类，
 * Seedling 引擎的 BaseSeedlingManager.loadSeedling 会直接引用它，
 * 小米的 framework.jar 没有这个类，于是抛：
 *     NoClassDefFoundError: Failed resolution of:
 *       Landroid/content/res/OplusBaseConfiguration;
 * 导致 UPK 加载失败（errorCode 2002）。
 *
 * 注意：android.content.res.Configuration 是 final，无法继承，
 * 因此这里提供独立类，并镜像 Configuration 的公开字段，
 * 以兼容读取这些字段的代码路径。
 */
public class OplusBaseConfiguration {

    /** Seedling 引擎会直接读取此字段的子字段 */
    public oplus.content.res.OplusExtraConfiguration mOplusExtraConfiguration
            = new oplus.content.res.OplusExtraConfiguration();


    /** 镜像 android.content.res.Configuration 的公开常量与字段 */

    public static final int ORIENTATION_UNDEFINED = 0;
    public static final int ORIENTATION_PORTRAIT = 1;
    public static final int ORIENTATION_LANDSCAPE = 2;

    public static final int UI_MODE_NIGHT_NO = 0x10;
    public static final int UI_MODE_NIGHT_YES = 0x20;

    public float fontScale = 1.0f;
    public int mcc;
    public int mnc;
    public Locale locale = Locale.getDefault();

    public int screenLayout;
    public int colorMode;
    public int touchscreen;
    public int keyboard;
    public int keyboardHidden;
    public int hardKeyboardHidden;
    public int navigation;
    public int navigationHidden;
    public int orientation;
    public int uiMode;

    public int screenWidthDp;
    public int screenHeightDp;
    public int smallestScreenWidthDp;

    public int densityDpi;
    public int screenWidth;
    public int screenHeight;
    public int smallestScreenWidth;

    public int seq;
    public boolean userSetLocale;

    public OplusBaseConfiguration() {
    }

    public OplusBaseConfiguration(OplusBaseConfiguration o) {
        if (o != null) {
            this.fontScale = o.fontScale;
            this.mcc = o.mcc;
            this.mnc = o.mnc;
            this.locale = o.locale;
            this.screenLayout = o.screenLayout;
            this.colorMode = o.colorMode;
            this.touchscreen = o.touchscreen;
            this.keyboard = o.keyboard;
            this.keyboardHidden = o.keyboardHidden;
            this.hardKeyboardHidden = o.hardKeyboardHidden;
            this.navigation = o.navigation;
            this.navigationHidden = o.navigationHidden;
            this.orientation = o.orientation;
            this.uiMode = o.uiMode;
            this.screenWidthDp = o.screenWidthDp;
            this.screenHeightDp = o.screenHeightDp;
            this.smallestScreenWidthDp = o.smallestScreenWidthDp;
            this.densityDpi = o.densityDpi;
            this.screenWidth = o.screenWidth;
            this.screenHeight = o.screenHeight;
            this.smallestScreenWidth = o.smallestScreenWidth;
            this.seq = o.seq;
            this.userSetLocale = o.userSetLocale;
        }
    }

    public int getDensityDpi() {
        return densityDpi;
    }

    public int getScreenWidthDp() {
        return screenWidthDp;
    }

    public int getScreenHeightDp() {
        return screenHeightDp;
    }

    public int getOrientation() {
        return orientation;
    }

    public Locale getLocale() {
        return locale;
    }
}
