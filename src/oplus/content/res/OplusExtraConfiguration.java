package oplus.content.res;

/**
 * OPPO 定制的 oplus.content.res.OplusExtraConfiguration 桩。
 *
 * ColorOS 在 android.content.res.OplusBaseConfiguration 里挂了一个
 * 类型为 oplus.content.res.OplusExtraConfiguration 的字段
 * mOplusExtraConfiguration，Seedling 引擎会读取它的子字段。
 * 小米没有这套类，缺字段会抛 NoSuchFieldError。
 *
 * 这里提供独立类并镜像常见字段，供读取路径使用。
 */
public class OplusExtraConfiguration {

    public int mExtraFlag;
    public int mOplusConfigFlag;

    public int mNeedRecreateForRtl;
    public int mOplusFontScale;

    public int mThemeChanged;
    public int mThemeId;

    public int mIconPackChanged;
    public String mIconPackName;

    public int mColorModeChanged;

    public int mOplusLayoutDirection;

    public int mNeedUpdateResources;

    public String mOplusThemePath;

    public int mUIMode;

    public int mScreenLayout;

    public int mNavigationHidden;

    public int mSmallestScreenWidthDp;
    public int mScreenWidthDp;
    public int mScreenHeightDp;

    public float mFontScale = 1.0f;

    /** 新 Seedling Lite 字体路径读取的 ColorOS 扩展字段，在非 OPPO 设备使用默认值。 */
    public int mFlipFont;
    public int mFontVariationSettings;

    public int mDensityDpi;

    public OplusExtraConfiguration() {
    }

    public OplusExtraConfiguration(OplusExtraConfiguration o) {
        if (o != null) {
            this.mExtraFlag = o.mExtraFlag;
            this.mOplusConfigFlag = o.mOplusConfigFlag;
            this.mNeedRecreateForRtl = o.mNeedRecreateForRtl;
            this.mOplusFontScale = o.mOplusFontScale;
            this.mThemeChanged = o.mThemeChanged;
            this.mThemeId = o.mThemeId;
            this.mIconPackChanged = o.mIconPackChanged;
            this.mIconPackName = o.mIconPackName;
            this.mColorModeChanged = o.mColorModeChanged;
            this.mOplusLayoutDirection = o.mOplusLayoutDirection;
            this.mNeedUpdateResources = o.mNeedUpdateResources;
            this.mOplusThemePath = o.mOplusThemePath;
            this.mUIMode = o.mUIMode;
            this.mScreenLayout = o.mScreenLayout;
            this.mNavigationHidden = o.mNavigationHidden;
            this.mSmallestScreenWidthDp = o.mSmallestScreenWidthDp;
            this.mScreenWidthDp = o.mScreenWidthDp;
            this.mScreenHeightDp = o.mScreenHeightDp;
            this.mFontScale = o.mFontScale;
            this.mDensityDpi = o.mDensityDpi;
        }
    }
}
