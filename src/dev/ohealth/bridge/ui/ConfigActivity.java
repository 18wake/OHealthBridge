package dev.ohealth.bridge.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.HookEntry;
import dev.ohealth.bridge.util.SuShell;

/**
 * 模块配置界面（Miuix / HyperLight 风格 + AndroidLiquidGlass 底部悬浮栏，纯 Java 8）。
 *
 * 包含 5 个页面：
 * - PAGE_HOME：功能页（默认启动页），变更后防抖自动保存并弹出悬浮胶囊 Toast
 * - PAGE_ABOUT：关于页（Omi 精修图标、平铺开发者卡片、感谢名单、系统/适配信息、引用与开源组件）
 * - PAGE_DND：勿扰同步二级页（含勿扰权限：Root 兜底、授权勿扰访问、测试开关）
 * - PAGE_ALARM：闹钟同步二级页（含闹钟识别：按通知类别识别、应用白名单）
 * - PAGE_DONATE：捐赠与支持二级页（微信赞赏码、保存相册、拉起微信扫一扫）
 */
public class ConfigActivity extends Activity {

    private static final ExecutorService CONFIG_WRITER = Executors.newSingleThreadExecutor();

    private static final String HEALTH_PKG = "com.heytap.health";
    private static final String[] DEFAULT_SCOPE_APPS = {
            "com.heytap.health",
            "com.autonavi.minimap",
            "com.baidu.BaiduMap",
            "com.android.camera",
            "com.android.incallui",
            "com.milink.service"
    };
    private static final Pattern PKG_PATTERN = Pattern.compile("^[A-Za-z0-9_.]+$");
    private static final String HEALTH_CFG_XML =
            "/data/data/" + HEALTH_PKG + "/shared_prefs/ohealth_bridge_cfg.xml";

    private static final int PAGE_HOME = 0;
    private static final int PAGE_ABOUT = 1;
    private static final int PAGE_DND = 2;
    private static final int PAGE_ALARM = 3;
    private static final int PAGE_DONATE = 4;
    private static final int PAGE_FLUID = 5;
    private static final int PAGE_FLUID_APP_DETAIL = 6;
    private static final int PAGE_WELCOME = 7;

    private static final long AUTO_SAVE_SWITCH_MS = 350L;
    private static final long AUTO_SAVE_INPUT_MS = 600L;
    private static final long TOAST_DURATION_MS = 2000L;

    private SharedPreferences uiPrefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Bundle draftValues = new Bundle();
    private boolean alarmEdited;
    private int alarmEditRevision;
    private boolean isBindingUi;
    private boolean hasPendingAutoSave;

    private int currentPage = PAGE_HOME;
    private int prevMainTab = PAGE_HOME;

    // 视图引用
    private BackdropHostLayout backdropHost;
    private ScrollView pageHome;
    private ScrollView pageAbout;
    private ScrollView pageDnd;
    private ScrollView pageAlarm;
    private ScrollView pageDonate;
    private ScrollView pageFluid;
    private ScrollView pageFluidAppDetail;
    private ScrollView pageWelcome;
    private WelcomePageBuilder.Controller welcomeController;
    private boolean welcomeFromHome;
    private String currentDetailAppTitle = "";

    private LinearLayout topBar;
    private View topBarDivider;
    private FrameLayout backBtn;
    private FrameLayout restartBtn;
    private FrameLayout heartBtn;
    private volatile boolean restartingScope;
    private TextView topBarTitle;
    private LiquidGlassNavBar navBar;

    private LinearLayout toastView;
    private TextView toastText;

    // 状态联动引用
    private View masterDot;
    private TextView masterTitle;
    private LinearLayout featureGroups;
    private Miuix.Switch swDndMain;
    private Miuix.Switch swDndDetail;
    private Miuix.Switch swAlarmMain;
    private Miuix.Switch swAlarmDetail;
    private Miuix.Switch swFluidMain;
    private Miuix.Switch swFluidDetail;
    private Miuix.Switch swNonXiaomiOs;
    private FluidPageBuilder.Controller fluidPageController;
    private EditText clockPackagesInput;
    private EditText lowBatInput;
    private SeekBar lowBatSeekBar;
    private TextView lowBatSubtitleView;

    // 草稿字段（供自动保存统一读取）
    private boolean vEnabled;
    private boolean vDnd;
    private boolean vAlarm;
    private boolean vFluid;
    private boolean vNonXiaomiOs;
    private String vFluidCompatApps = "";
    private boolean vNativeSeedling;
    private boolean vCamera;
    private boolean vBattery;
    private boolean vMusic;
    private boolean vAudioBridge;
    private boolean vAudioPreferPhone;
    private boolean vWatchCard;
    private boolean vWatchLowBattery;
    private int vWatchLowBatteryThreshold;
    private boolean vHourlyCharts;
    private boolean vAutoSnore;
    private boolean vAnyPkg;
    private boolean vRootFallback;
    private String vClockPkgs;

    private final Runnable autoSaveRunnable = new Runnable() {
        @Override
        public void run() {
            hasPendingAutoSave = false;
            commitAutoSave(false);
        }
    };

    private final Runnable hideToastRunnable = new Runnable() {
        @Override
        public void run() {
            if (toastView != null) {
                toastView.animate()
                        .alpha(0f)
                        .translationY(Miuix.dp(ConfigActivity.this, 10))
                        .setDuration(200L)
                        .start();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        uiPrefs = getSharedPreferences("ui_mirror", MODE_PRIVATE);

        if (savedInstanceState != null) {
            Bundle savedDraft = savedInstanceState.getBundle("draftValues");
            if (savedDraft != null) {
                draftValues = savedDraft;
            }
            alarmEdited = savedInstanceState.getBoolean("alarmEdited", false);
            alarmEditRevision = savedInstanceState.getInt("alarmEditRevision", 0);
            currentPage = savedInstanceState.getInt("currentPage", PAGE_HOME);
            prevMainTab = savedInstanceState.getInt("prevMainTab", PAGE_HOME);
        } else if (!uiPrefs.getBoolean("onboarding_done", false)) {
            currentPage = PAGE_WELCOME;
        }

        loadDraftValues(savedInstanceState);
        applySystemBars();

        isBindingUi = true;
        backdropHost = new BackdropHostLayout(this);
        backdropHost.setBackgroundColor(Miuix.pageBg(this));
        setContentView(backdropHost);

        FrameLayout pagesLayer = new FrameLayout(this);
        FrameLayout.LayoutParams fullLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);

        // 创建 5 个页面（放入 pagesLayer 供 LiquidGlass 实时折射采样）
        pageHome = createScrollPage(buildHomePage());
        pageAbout = createScrollPage(AboutPageBuilder.build(this, new Runnable() {
            @Override
            public void run() {
                switchPage(PAGE_DONATE);
            }
        }));
        pageDnd = createScrollPage(buildDndDetailPage());
        pageAlarm = createScrollPage(buildAlarmDetailPage());
        pageDonate = createScrollPage(DonatePageBuilder.build(this, new DonatePageBuilder.ToastCallback() {
            @Override
            public void show(String message) {
                showToast(message);
            }
        }));
        FluidPageBuilder.BuiltPage builtFluid = FluidPageBuilder.build(
                this, vFluid, vNonXiaomiOs, vFluidCompatApps, new FluidPageBuilder.Callbacks() {
                    @Override
                    public void onFluidToggled(boolean checked) {
                        setFluidChecked(checked, false);
                    }

                    @Override
                    public void onNonXiaomiOsToggled(boolean checked) {
                        vNonXiaomiOs = checked;
                        draftValues.putBoolean(Config.NON_XIAOMI_OS_KEY, checked);
                        if (checked && !vFluid) {
                            if (swFluidDetail != null) {
                                swFluidDetail.setCheckedImmediate(true);
                            }
                            setFluidChecked(true, false);
                            return;
                        }
                        onSettingChanged(true);
                    }

                    @Override
                    public void onCompatAppsChanged(String csv) {
                        vFluidCompatApps = csv == null ? "" : csv;
                        draftValues.putString(Config.FLUID_COMPAT_APPS_KEY, vFluidCompatApps);
                        onSettingChanged(true);
                    }

                    @Override
                    public void onOpenAppDetail(
                            final dev.ohealth.bridge.fluid.FluidCardStyleConfig.AppEntry app,
                            String installedPkg) {
                        openFluidAppDetail(app, installedPkg);
                    }
                });
        fluidPageController = builtFluid.controller;
        swFluidDetail = fluidPageController.swFluid;
        swNonXiaomiOs = fluidPageController.swNonXiaomiOs;
        pageFluid = createScrollPage(builtFluid.root);
        pageFluidAppDetail = createScrollPage(new LinearLayout(this));
        WelcomePageBuilder.BuiltPage builtWelcome = WelcomePageBuilder.build(
                this, uiPrefs, new WelcomePageBuilder.Callbacks() {
                    @Override
                    public void onEnterHome() {
                        uiPrefs.edit().putBoolean("onboarding_done", true).apply();
                        if (vEnabled && vFluid) {
                            dev.ohealth.bridge.miums.VirtualUmsKeepAliveService
                                    .applyRootKeepAliveAndStartAsync();
                        }
                        welcomeFromHome = false;
                        switchPage(PAGE_HOME);
                    }

                    @Override
                    public void onToast(String message) {
                        showToast(message);
                    }
                });
        welcomeController = builtWelcome.controller;
        pageWelcome = createScrollPage(builtWelcome.root);

        pagesLayer.addView(pageHome, fullLp);
        pagesLayer.addView(pageAbout, fullLp);
        pagesLayer.addView(pageDnd, fullLp);
        pagesLayer.addView(pageAlarm, fullLp);
        pagesLayer.addView(pageDonate, fullLp);
        pagesLayer.addView(pageFluid, fullLp);
        pagesLayer.addView(pageFluidAppDetail, fullLp);
        pagesLayer.addView(pageWelcome, fullLp);
        backdropHost.addView(pagesLayer, fullLp);
        backdropHost.setContentLayer(pagesLayer);

        // 顶部栏
        buildTopBar(backdropHost);

        // 悬浮 Toast
        buildToast(backdropHost);

        // 底部 LiquidGlass 悬浮胶囊栏
        navBar = new LiquidGlassNavBar(this);
        navBar.setOnTabSelectedListener(new LiquidGlassNavBar.OnTabSelectedListener() {
            @Override
            public void onTabSelected(int tabIndex) {
                switchPage(tabIndex == LiquidGlassNavBar.TAB_ABOUT ? PAGE_ABOUT : PAGE_HOME);
            }
        });
        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        navLp.bottomMargin = Miuix.dp(this, 6);
        backdropHost.addView(navBar, navLp);
        backdropHost.setLiquidGlassNavBar(navBar);

        switchPage(currentPage);
        isBindingUi = false;
        if (vEnabled && vFluid) {
            dev.ohealth.bridge.miums.VirtualUmsKeepAliveService.applyRootKeepAliveAndStartAsync();
        }
    }

    private void loadDraftValues(Bundle savedInstanceState) {
        vEnabled = draftValues.getBoolean("enabled", uiPrefs.getBoolean("enabled", true));
        vDnd = draftValues.getBoolean("dnd_sync", uiPrefs.getBoolean("dnd_sync", true));
        vAlarm = (savedInstanceState != null)
                ? savedInstanceState.getBoolean("alarmChecked", uiPrefs.getBoolean("alarm_sync", true))
                : uiPrefs.getBoolean("alarm_sync", true);
        vFluid = draftValues.getBoolean(Config.FLUID_SYNC_KEY, uiPrefs.getBoolean(Config.FLUID_SYNC_KEY,
                uiPrefs.getBoolean(Config.AMAP_FLUID_KEY, Config.defaultAmapFluidSync())
                        || uiPrefs.getBoolean(Config.FOCUS_FLUID_KEY, false)));
        vNonXiaomiOs = draftValues.getBoolean(Config.NON_XIAOMI_OS_KEY,
                uiPrefs.getBoolean(Config.NON_XIAOMI_OS_KEY, false));
        vFluidCompatApps = draftValues.getString(Config.FLUID_COMPAT_APPS_KEY,
                uiPrefs.getString(Config.FLUID_COMPAT_APPS_KEY, ""));
        vNativeSeedling = draftValues.getBoolean(Config.NATIVE_SEEDLING_KEY,
                uiPrefs.getBoolean(Config.NATIVE_SEEDLING_KEY, false));
        vCamera = draftValues.getBoolean(Config.CAMERA_KEY, uiPrefs.getBoolean(Config.CAMERA_KEY, true));
        vBattery = draftValues.getBoolean(Config.BATTERY_KEY, uiPrefs.getBoolean(Config.BATTERY_KEY, true));
        vMusic = draftValues.getBoolean(Config.MUSIC_KEY, uiPrefs.getBoolean(Config.MUSIC_KEY, true));
        vAudioBridge = draftValues.getBoolean(Config.AUDIO_BRIDGE_KEY,
                uiPrefs.getBoolean(Config.AUDIO_BRIDGE_KEY, true));
        vAudioPreferPhone = draftValues.getBoolean(Config.AUDIO_PREFER_PHONE_KEY,
                uiPrefs.getBoolean(Config.AUDIO_PREFER_PHONE_KEY, true));
        vWatchCard = draftValues.getBoolean(Config.WATCH_CARD_KEY,
                uiPrefs.getBoolean(Config.WATCH_CARD_KEY, true));
        vWatchLowBattery = draftValues.getBoolean(Config.WATCH_LOW_BATTERY_KEY,
                uiPrefs.getBoolean(Config.WATCH_LOW_BATTERY_KEY, false));
        vWatchLowBatteryThreshold = Config.clampWatchLowBatteryThreshold(
                draftValues.getInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY,
                        uiPrefs.getInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY,
                                Config.DEFAULT_WATCH_LOW_BATTERY_THRESHOLD)));
        vHourlyCharts = draftValues.getBoolean(Config.HOURLY_CHARTS_KEY,
                uiPrefs.getBoolean(Config.HOURLY_CHARTS_KEY, false));
        vAutoSnore = draftValues.getBoolean(Config.AUTO_SNORE_KEY,
                uiPrefs.getBoolean(Config.AUTO_SNORE_KEY, false));
        vAnyPkg = draftValues.getBoolean("any_package", uiPrefs.getBoolean("any_package", true));
        vRootFallback = draftValues.getBoolean("root_fallback", uiPrefs.getBoolean("root_fallback", true));
        vClockPkgs = (savedInstanceState != null)
                ? savedInstanceState.getString("clockPackages",
                        uiPrefs.getString("clock_pkgs", Config.DEFAULT_CLOCK_PKGS))
                : uiPrefs.getString("clock_pkgs", Config.DEFAULT_CLOCK_PKGS);
    }

    private void applySystemBars() {
        int pageBg = Miuix.pageBg(this);
        Window w = getWindow();
        w.setStatusBarColor(pageBg);
        w.setNavigationBarColor(pageBg);
        int flags = w.getDecorView().getSystemUiVisibility();
        if (!Miuix.dark(this)) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        w.getDecorView().setSystemUiVisibility(flags);
    }

    private ScrollView createScrollPage(View content) {
        final ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        sv.addView(content);
        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                if (v == activeScrollView()) {
                    updateTopBarScrollState(scrollY);
                    if (backdropHost != null) {
                        backdropHost.invalidate();
                    }
                }
            }
        });
        return sv;
    }

    private void buildTopBar(FrameLayout rootFrame) {
        LinearLayout barWrap = new LinearLayout(this);
        barWrap.setOrientation(LinearLayout.VERTICAL);

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(Miuix.dp(this, 10), Miuix.dp(this, 8), Miuix.dp(this, 10), Miuix.dp(this, 6));
        topBar.setMinimumHeight(Miuix.dp(this, 52));

        backBtn = new FrameLayout(this);
        backBtn.setClickable(true);
        backBtn.setContentDescription("返回");
        Miuix.IconView backIcon = new Miuix.IconView(this, Miuix.ICON_BACK, Miuix.textMain(this), 2.1f);
        FrameLayout.LayoutParams biLp = new FrameLayout.LayoutParams(
                Miuix.dp(this, 22), Miuix.dp(this, 22), Gravity.CENTER);
        backBtn.addView(backIcon, biLp);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (currentPage == PAGE_FLUID_APP_DETAIL) {
                    switchPage(PAGE_FLUID);
                } else {
                    switchPage(prevMainTab);
                }
            }
        });
        topBar.addView(backBtn, new LinearLayout.LayoutParams(Miuix.dp(this, 40), Miuix.dp(this, 40)));

        topBarTitle = Miuix.label(this, "OHealthBridge", 17f, Miuix.textMain(this), true);
        topBarTitle.setPadding(Miuix.dp(this, 6), 0, 0, 0);
        topBarTitle.setAlpha(0f);
        topBar.addView(topBarTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        restartBtn = new FrameLayout(this);
        restartBtn.setClickable(true);
        restartBtn.setContentDescription("一键重启作用域应用");
        Miuix.IconView restartIcon = new Miuix.IconView(this, Miuix.ICON_RESTART, Miuix.textMain(this), 2.0f);
        FrameLayout.LayoutParams riLp = new FrameLayout.LayoutParams(
                Miuix.dp(this, 20), Miuix.dp(this, 20), Gravity.CENTER);
        restartBtn.addView(restartIcon, riLp);
        restartBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                restartAllScopeApps();
            }
        });
        topBar.addView(restartBtn, new LinearLayout.LayoutParams(Miuix.dp(this, 40), Miuix.dp(this, 40)));

        heartBtn = new FrameLayout(this);
        heartBtn.setClickable(true);
        heartBtn.setContentDescription("捐赠与支持");
        Miuix.IconView heartIcon = new Miuix.IconView(this, Miuix.ICON_HEART, Miuix.textMain(this), 1.9f);
        FrameLayout.LayoutParams hiLp = new FrameLayout.LayoutParams(
                Miuix.dp(this, 21), Miuix.dp(this, 21), Gravity.CENTER);
        heartBtn.addView(heartIcon, hiLp);
        heartBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchPage(PAGE_DONATE);
            }
        });
        topBar.addView(heartBtn, new LinearLayout.LayoutParams(Miuix.dp(this, 40), Miuix.dp(this, 40)));

        topBarDivider = new View(this);
        topBarDivider.setBackgroundColor(Miuix.divider(this));
        topBarDivider.setAlpha(0f);

        barWrap.addView(topBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(this, 52)));
        barWrap.addView(topBarDivider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(Miuix.dpf(this, 0.75f)))));

        rootFrame.addView(barWrap, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));
    }

    private void buildToast(FrameLayout rootFrame) {
        toastView = new LinearLayout(this);
        toastView.setOrientation(LinearLayout.HORIZONTAL);
        toastView.setGravity(Gravity.CENTER_VERTICAL);
        toastView.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 9), Miuix.dp(this, 16), Miuix.dp(this, 9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Miuix.dark(this) ? 0xF02C2C30 : 0xE618181C);
        bg.setCornerRadius(Miuix.dp(this, 99));
        toastView.setBackground(bg);
        toastView.setElevation(Miuix.dp(this, 6));
        toastView.setAlpha(0f);

        Miuix.IconView check = new Miuix.IconView(this, Miuix.ICON_CHECK, Miuix.statusOk(), 2.6f);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(Miuix.dp(this, 14), Miuix.dp(this, 14));
        cLp.rightMargin = Miuix.dp(this, 7);
        toastView.addView(check, cLp);

        toastText = Miuix.label(this, "已自动保存 · 重启 OPPO 健康后生效", 12f, 0xFFF5F5F7, true);
        toastView.addView(toastText);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = Miuix.dp(this, 96);
        rootFrame.addView(toastView, lp);
    }

    /* ---------------- 页面构建：功能页 ---------------- */

    private LinearLayout buildHomePage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(this, 58), 0, Miuix.dp(this, 116));

        TextView largeTitle = Miuix.label(this, "OHealthBridge", 31f, Miuix.textMain(this), true);
        largeTitle.setPadding(Miuix.dp(this, 24), Miuix.dp(this, 4), Miuix.dp(this, 24), Miuix.dp(this, 4));
        root.addView(largeTitle);

        TextView sub = Miuix.label(this, "管理手机与手表的同步功能", 13f, Miuix.textSub(this), false);
        sub.setPadding(Miuix.dp(this, 24), 0, Miuix.dp(this, 24), Miuix.dp(this, 14));
        root.addView(sub);

        // 顶部总开关卡片
        LinearLayout heroCard = Miuix.card(this);
        heroCard.setPadding(Miuix.dp(this, 18), Miuix.dp(this, 16), Miuix.dp(this, 18), Miuix.dp(this, 16));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);

        masterDot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(vEnabled ? Miuix.statusOk() : Miuix.statusOff());
        masterDot.setBackground(dotBg);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(Miuix.dp(this, 7), Miuix.dp(this, 7));
        dLp.rightMargin = Miuix.dp(this, 6);
        meta.addView(masterDot, dLp);
        TextView mLabel = Miuix.label(this, "模块总开关", 11f, Miuix.textSub(this), true);
        meta.addView(mLabel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView permBadge = Miuix.pill(this, "权限检测 · v" + HookEntry.MODULE_VERSION,
                Miuix.primarySoft(this), Miuix.primary(this));
        permBadge.setTextSize(10.5f);
        permBadge.setPadding(Miuix.dp(this, 8), Miuix.dp(this, 2),
                Miuix.dp(this, 8), Miuix.dp(this, 2));
        permBadge.setClickable(true);
        permBadge.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                welcomeFromHome = true;
                switchPage(PAGE_WELCOME);
            }
        });
        meta.addView(permBadge);
        heroCard.addView(meta);

        LinearLayout mainRow = new LinearLayout(this);
        mainRow.setOrientation(LinearLayout.HORIZONTAL);
        mainRow.setGravity(Gravity.CENTER_VERTICAL);
        mainRow.setPadding(0, Miuix.dp(this, 8), 0, 0);

        LinearLayout mTexts = new LinearLayout(this);
        mTexts.setOrientation(LinearLayout.VERTICAL);
        masterTitle = Miuix.label(this, vEnabled ? "同步已开启" : "同步已关闭", 19f, Miuix.textMain(this), true);
        mTexts.addView(masterTitle);
        TextView mSub = Miuix.label(this, "开关变更自动保存 · 重启 OPPO 健康生效", 12f, Miuix.textSub(this), false);
        mSub.setPadding(0, Miuix.dp(this, 3), 0, 0);
        mTexts.addView(mSub);
        mainRow.addView(mTexts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final Miuix.Switch swMaster = new Miuix.Switch(this);
        swMaster.setCheckedImmediate(vEnabled);
        swMaster.setCheckedChangeListener(new Miuix.Switch.Listener() {
            @Override
            public void onCheckedChanged(Miuix.Switch view, boolean isChecked) {
                vEnabled = isChecked;
                draftValues.putBoolean("enabled", isChecked);
                updateMasterUi(isChecked);
                onSettingChanged(true);
            }
        });
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(Miuix.dp(this, 48), Miuix.dp(this, 28));
        msLp.leftMargin = Miuix.dp(this, 12);
        mainRow.addView(swMaster, msLp);
        heroCard.addView(mainRow);
        heroCard.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                swMaster.toggle();
            }
        });
        root.addView(heroCard);

        // 功能分组容器（总开关关闭时整体淡出）
        featureGroups = new LinearLayout(this);
        featureGroups.setOrientation(LinearLayout.VERTICAL);
        featureGroups.setAlpha(vEnabled ? 1f : 0.48f);
        root.addView(featureGroups);

        // 分组 1：基础同步
        featureGroups.addView(Miuix.smallTitle(this, "基础同步"));
        LinearLayout basicCard = Miuix.card(this);

        View dndRow = Miuix.splitSwitchRow(this, Miuix.ICON_MOON, 0xFF7C5CFC, 0x1F7C5CFC,
                "勿扰同步", "手机与手表勿扰状态互相跟随 · 点击配置权限", vDnd,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        switchPage(PAGE_DND);
                    }
                },
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        setDndChecked(checked, true);
                    }
                });
        swDndMain = (Miuix.Switch) dndRow.getTag();
        basicCard.addView(dndRow);
        Miuix.addDivider(this, basicCard, 62);

        View alarmRow = Miuix.splitSwitchRow(this, Miuix.ICON_ALARM, 0xFFFF9500, 0x24FF9500,
                "闹钟同步", "手表提醒，支持关闭和贪睡 · 点击配置识别", vAlarm,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        switchPage(PAGE_ALARM);
                    }
                },
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        setAlarmChecked(checked, true);
                    }
                });
        swAlarmMain = (Miuix.Switch) alarmRow.getTag();
        basicCard.addView(alarmRow);
        Miuix.addDivider(this, basicCard, 62);

        basicCard.addView(Miuix.iconSwitchRow(this, Miuix.ICON_BATTERY, 0xFF10B981, 0x2410B981,
                "手机充满电提醒", null, "充满电时在手表上提醒", vBattery,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vBattery = checked;
                        draftValues.putBoolean(Config.BATTERY_KEY, checked);
                        onSettingChanged(true);
                    }
                }));
        Miuix.addDivider(this, basicCard, 62);

        basicCard.addView(Miuix.iconSwitchRow(this, Miuix.ICON_MUSIC, 0xFFF43F5E, 0x1FF43F5E,
                "音乐控制兼容", null, "允许手表控制更多音乐应用", vMusic,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vMusic = checked;
                        draftValues.putBoolean(Config.MUSIC_KEY, checked);
                        onSettingChanged(true);
                    }
                }));
        featureGroups.addView(basicCard);

        // 分组 2：流体云与实时活动（单一总开关，强制 MiUMS 统一驱动）
        featureGroups.addView(Miuix.smallTitle(this, "流体云与实时活动"));
        LinearLayout fluidCard = Miuix.card(this);

        View fluidRow = Miuix.splitSwitchRow(this, Miuix.ICON_CLOUD, 0xFF3482FF, 0x1F3482FF,
                "多应用流体云", "MiUMS 统一驱动 · 点击查看已安装应用与卡片样式", vFluid,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        switchPage(PAGE_FLUID);
                    }
                },
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        setFluidChecked(checked, true);
                    }
                });
        swFluidMain = (Miuix.Switch) fluidRow.getTag();
        fluidCard.addView(fluidRow);
        featureGroups.addView(fluidCard);

        // 分组 3：通话、相机与互联
        featureGroups.addView(Miuix.smallTitle(this, "通话、相机与互联"));
        LinearLayout interCard = Miuix.card(this);

        interCard.addView(Miuix.iconSwitchRow(this, Miuix.ICON_CAMERA, 0xFF3B82F6, 0x1F3B82F6,
                "手表相机", null, "在手表上取景和控制手机相机", vCamera,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vCamera = checked;
                        draftValues.putBoolean(Config.CAMERA_KEY, checked);
                        onSettingChanged(true);
                    }
                }));
        Miuix.addDivider(this, interCard, 62);

        final LinearLayout audioSubWrap = new LinearLayout(this);
        audioSubWrap.setOrientation(LinearLayout.VERTICAL);
        audioSubWrap.setVisibility(vAudioBridge ? View.VISIBLE : View.GONE);
        Miuix.addDivider(this, audioSubWrap, 62);
        View audioPreferRow = Miuix.switchRow(this, "手表接听优先手机设备",
                "优先用耳机，无耳机用听筒", vAudioPreferPhone,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vAudioPreferPhone = checked;
                        draftValues.putBoolean(Config.AUDIO_PREFER_PHONE_KEY, checked);
                        onSettingChanged(true);
                    }
                });
        audioPreferRow.setPadding(Miuix.dp(this, 62), Miuix.dp(this, 12),
                Miuix.dp(this, 16), Miuix.dp(this, 12));
        audioSubWrap.addView(audioPreferRow);

        interCard.addView(Miuix.iconSwitchRow(this, Miuix.ICON_PHONE, 0xFF14B8A6, 0x2114B8A6,
                "通话音频切换", null, "在手表上切换手机通话音频输出源", vAudioBridge,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vAudioBridge = checked;
                        draftValues.putBoolean(Config.AUDIO_BRIDGE_KEY, checked);
                        audioSubWrap.setVisibility(checked ? View.VISIBLE : View.GONE);
                        onSettingChanged(true);
                    }
                }));
        interCard.addView(audioSubWrap);
        Miuix.addDivider(this, interCard, 62);

        interCard.addView(Miuix.iconSwitchRow(this, Miuix.ICON_WATCH, 0xFF6366F1, 0x1F6366F1,
                "融合设备中心手表卡", null, "显示手表电量与查找手表", vWatchCard,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vWatchCard = checked;
                        draftValues.putBoolean(Config.WATCH_CARD_KEY, checked);
                        onSettingChanged(true);
                    }
                }));
        Miuix.addDivider(this, interCard, 62);

        // 低电量提醒 + 阈值滑块子面板
        final LinearLayout lowBatSubWrap = new LinearLayout(this);
        lowBatSubWrap.setOrientation(LinearLayout.VERTICAL);
        lowBatSubWrap.setVisibility(vWatchLowBattery ? View.VISIBLE : View.GONE);
        Miuix.addDivider(this, lowBatSubWrap, 62);

        LinearLayout sliderPanel = new LinearLayout(this);
        sliderPanel.setOrientation(LinearLayout.VERTICAL);
        sliderPanel.setPadding(Miuix.dp(this, 62), Miuix.dp(this, 10),
                Miuix.dp(this, 16), Miuix.dp(this, 14));

        LinearLayout sliderHead = new LinearLayout(this);
        sliderHead.setOrientation(LinearLayout.HORIZONTAL);
        sliderHead.setGravity(Gravity.CENTER_VERTICAL);
        sliderHead.addView(Miuix.label(this, "提醒阈值", 13f, Miuix.textMain(this), true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout numWrap = new LinearLayout(this);
        numWrap.setOrientation(LinearLayout.HORIZONTAL);
        numWrap.setGravity(Gravity.CENTER_VERTICAL);
        numWrap.setPadding(Miuix.dp(this, 8), Miuix.dp(this, 3), Miuix.dp(this, 8), Miuix.dp(this, 3));
        GradientDrawable numBg = new GradientDrawable();
        numBg.setColor(Miuix.surfaceHigh(this));
        numBg.setCornerRadius(Miuix.dp(this, 10));
        numWrap.setBackground(numBg);

        lowBatInput = new EditText(this);
        lowBatInput.setText(String.valueOf(vWatchLowBatteryThreshold));
        lowBatInput.setTextSize(13f);
        lowBatInput.setTypeface(Typeface.DEFAULT_BOLD);
        lowBatInput.setTextColor(Miuix.textMain(this));
        lowBatInput.setGravity(Gravity.CENTER);
        lowBatInput.setSingleLine(true);
        lowBatInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        lowBatInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        lowBatInput.setBackground(null);
        lowBatInput.setPadding(0, 0, 0, 0);
        numWrap.addView(lowBatInput, new LinearLayout.LayoutParams(
                Miuix.dp(this, 38), LinearLayout.LayoutParams.WRAP_CONTENT));
        numWrap.addView(Miuix.label(this, "%", 12f, Miuix.textSub(this), false));
        sliderHead.addView(numWrap);
        sliderPanel.addView(sliderHead);

        lowBatSeekBar = new SeekBar(this);
        lowBatSeekBar.setMax(99); // 0..99 对应 1%..100%
        lowBatSeekBar.setProgress(vWatchLowBatteryThreshold - 1);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.topMargin = Miuix.dp(this, 8);
        sliderPanel.addView(lowBatSeekBar, sbLp);
        lowBatSubWrap.addView(sliderPanel);

        View lowBatRow = Miuix.iconSwitchRow(this, Miuix.ICON_BOLT, 0xFFF59E0B, 0x24F59E0B,
                "手表低电量提醒", null, lowBatSubtitle(vWatchLowBatteryThreshold), vWatchLowBattery,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vWatchLowBattery = checked;
                        draftValues.putBoolean(Config.WATCH_LOW_BATTERY_KEY, checked);
                        lowBatSubWrap.setVisibility(checked ? View.VISIBLE : View.GONE);
                        onSettingChanged(true);
                    }
                });
        lowBatSubtitleView = findSubtitleView(lowBatRow);
        interCard.addView(lowBatRow);
        interCard.addView(lowBatSubWrap);
        featureGroups.addView(interCard);

        lowBatSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                int val = Config.clampWatchLowBatteryThreshold(progress + 1);
                applyLowBatThreshold(val, true, false);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                onSettingChanged(false);
            }
        });

        lowBatInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (isBindingUi) {
                    return;
                }
                String raw = s == null ? "" : s.toString().trim();
                if (raw.isEmpty()) {
                    return;
                }
                try {
                    int val = Config.clampWatchLowBatteryThreshold(Integer.parseInt(raw));
                    applyLowBatThreshold(val, false, true);
                    onSettingChanged(false);
                } catch (NumberFormatException ignored) {
                }
            }
        });

        // 分组 4：健康与实验功能
        featureGroups.addView(Miuix.smallTitle(this, "健康与实验功能"));
        LinearLayout expCard = Miuix.card(this);

        expCard.addView(Miuix.iconSwitchRow(this, Miuix.ICON_CHART, 0xFFEC4899, 0x1FEC4899,
                "24 小时分时图", "实验", "仅作用于图表界面；关闭时保持原样", vHourlyCharts,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vHourlyCharts = checked;
                        draftValues.putBoolean(Config.HOURLY_CHARTS_KEY, checked);
                        onSettingChanged(true);
                    }
                }));
        Miuix.addDivider(this, expCard, 62);

        expCard.addView(Miuix.iconSwitchRow(this, Miuix.ICON_MIC, 0xFF8B5CF6, 0x218B5CF6,
                "入睡自动鼾声监测", "实验", "手表开启睡眠模式时自动启动手机鼾声监测", vAutoSnore,
                new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vAutoSnore = checked;
                        draftValues.putBoolean(Config.AUTO_SNORE_KEY, checked);
                        onSettingChanged(true);
                    }
                }));
        featureGroups.addView(expCard);

        TextView autoFoot = Miuix.label(this, "所有修改将自动保存 · 重启 OPPO 健康后生效",
                11.5f, Miuix.textTertiary(this), false);
        autoFoot.setGravity(Gravity.CENTER);
        autoFoot.setPadding(Miuix.dp(this, 24), Miuix.dp(this, 18), Miuix.dp(this, 24), Miuix.dp(this, 6));
        root.addView(autoFoot);

        return root;
    }

    /* ---------------- 页面构建：勿扰同步二级页 ---------------- */

    private LinearLayout buildDndDetailPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(this, 58), 0, Miuix.dp(this, 42));

        TextView largeTitle = Miuix.label(this, "勿扰同步", 31f, Miuix.textMain(this), true);
        largeTitle.setPadding(Miuix.dp(this, 24), Miuix.dp(this, 4), Miuix.dp(this, 24), Miuix.dp(this, 6));
        root.addView(largeTitle);

        TextView subtitle = Miuix.label(this, "手机与手表勿扰状态双向跟随及权限配置", 13f, Miuix.textSub(this), false);
        subtitle.setPadding(Miuix.dp(this, 24), 0, Miuix.dp(this, 24), Miuix.dp(this, 14));
        root.addView(subtitle);

        LinearLayout enableCard = Miuix.card(this);
        View enableRow = Miuix.switchRow(this, "启用勿扰同步", "变更后自动保存并同步到主列表",
                vDnd, new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        setDndChecked(checked, false);
                    }
                });
        swDndDetail = (Miuix.Switch) enableRow.getTag();
        enableCard.addView(enableRow);
        root.addView(enableCard);

        root.addView(Miuix.smallTitle(this, "勿扰权限"));
        LinearLayout permCard = Miuix.card(this);
        permCard.addView(Miuix.switchRow(this, "Root 兜底", "未获授权时通过 Root 命令写入勿扰状态",
                vRootFallback, new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vRootFallback = checked;
                        draftValues.putBoolean("root_fallback", checked);
                        onSettingChanged(true);
                    }
                }));
        Miuix.addDivider(this, permCard);

        Button btnGrant = Miuix.secondaryButton(this, "授权勿扰访问");
        Button btnTest = Miuix.secondaryButton(this, "测试开关");
        permCard.addView(Miuix.buttonPair(this, btnGrant, btnTest));
        root.addView(permCard);

        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                autoGrantDndAccess();
            }
        });
        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testDndToggle();
            }
        });

        return root;
    }

    /* ---------------- 页面构建：闹钟同步二级页 ---------------- */

    private LinearLayout buildAlarmDetailPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(this, 58), 0, Miuix.dp(this, 42));

        TextView largeTitle = Miuix.label(this, "闹钟同步", 31f, Miuix.textMain(this), true);
        largeTitle.setPadding(Miuix.dp(this, 24), Miuix.dp(this, 4), Miuix.dp(this, 24), Miuix.dp(this, 6));
        root.addView(largeTitle);

        TextView subtitle = Miuix.label(this, "手表闹钟提醒、贪睡与识别规则设置", 13f, Miuix.textSub(this), false);
        subtitle.setPadding(Miuix.dp(this, 24), 0, Miuix.dp(this, 24), Miuix.dp(this, 14));
        root.addView(subtitle);

        LinearLayout enableCard = Miuix.card(this);
        View enableRow = Miuix.switchRow(this, "启用闹钟同步", "变更后自动保存并同步到主列表",
                vAlarm, new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        setAlarmChecked(checked, false);
                    }
                });
        swAlarmDetail = (Miuix.Switch) enableRow.getTag();
        enableCard.addView(enableRow);
        root.addView(enableCard);

        root.addView(Miuix.smallTitle(this, "闹钟识别"));
        LinearLayout recogCard = Miuix.card(this);
        recogCard.addView(Miuix.switchRow(this, "按通知类别识别", "识别所有应用的闹钟通知，兼容性最好",
                vAnyPkg, new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        vAnyPkg = checked;
                        draftValues.putBoolean("any_package", checked);
                        onSettingChanged(true);
                    }
                }));
        Miuix.addDivider(this, recogCard);

        LinearLayout fieldWrap = new LinearLayout(this);
        fieldWrap.setOrientation(LinearLayout.VERTICAL);
        fieldWrap.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 12), Miuix.dp(this, 16), Miuix.dp(this, 15));
        fieldWrap.addView(Miuix.label(this, "应用白名单", 14.5f, Miuix.textMain(this), true));
        TextView hint = Miuix.label(this, "关闭上一项后生效，多个包名用逗号分隔", 12f, Miuix.textSub(this), false);
        hint.setPadding(0, Miuix.dp(this, 2), 0, Miuix.dp(this, 10));
        fieldWrap.addView(hint);

        clockPackagesInput = Miuix.edit(this, vClockPkgs);
        clockPackagesInput.setTypeface(Typeface.MONOSPACE);
        clockPackagesInput.setTextSize(12f);
        clockPackagesInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (isBindingUi) {
                    return;
                }
                vClockPkgs = s == null ? "" : s.toString().trim();
                onSettingChanged(false);
            }
        });
        fieldWrap.addView(clockPackagesInput);
        recogCard.addView(fieldWrap);
        root.addView(recogCard);

        return root;
    }

    /* ---------------- 页面切换与 UI 状态同步 ---------------- */

    private void openFluidAppDetail(
            final dev.ohealth.bridge.fluid.FluidCardStyleConfig.AppEntry app,
            String installedPkg) {
        View detailView = FluidAppDetailBuilder.build(
                this,
                app,
                installedPkg,
                fluidPageController != null && fluidPageController.isCompat(app),
                new FluidAppDetailBuilder.OnStyleSelectedListener() {
                    @Override
                    public void onSelected(
                            dev.ohealth.bridge.fluid.FluidCardStyleConfig.AppEntry selectedApp,
                            boolean useCompat) {
                        if (fluidPageController != null) {
                            vFluidCompatApps = fluidPageController.setCompat(selectedApp, useCompat);
                            draftValues.putString(Config.FLUID_COMPAT_APPS_KEY, vFluidCompatApps);
                            onSettingChanged(true);
                        }
                    }
                });
        pageFluidAppDetail.removeAllViews();
        pageFluidAppDetail.addView(detailView);
        pageFluidAppDetail.scrollTo(0, 0);
        currentDetailAppTitle = app.title;
        switchPage(PAGE_FLUID_APP_DETAIL);
    }

    private void switchPage(int page) {
        boolean isWelcome = (page == PAGE_WELCOME);
        boolean isSub = (page == PAGE_DND || page == PAGE_ALARM
                || page == PAGE_DONATE || page == PAGE_FLUID
                || page == PAGE_FLUID_APP_DETAIL);
        if (!isSub && !isWelcome) {
            prevMainTab = page;
        } else if (page == PAGE_DND || page == PAGE_ALARM
                || page == PAGE_FLUID || page == PAGE_FLUID_APP_DETAIL) {
            prevMainTab = PAGE_HOME;
        } else if (page == PAGE_DONATE) {
            prevMainTab = PAGE_ABOUT;
        }
        currentPage = page;

        pageHome.setVisibility(page == PAGE_HOME ? View.VISIBLE : View.GONE);
        pageAbout.setVisibility(page == PAGE_ABOUT ? View.VISIBLE : View.GONE);
        pageDnd.setVisibility(page == PAGE_DND ? View.VISIBLE : View.GONE);
        pageAlarm.setVisibility(page == PAGE_ALARM ? View.VISIBLE : View.GONE);
        pageDonate.setVisibility(page == PAGE_DONATE ? View.VISIBLE : View.GONE);
        pageFluid.setVisibility(page == PAGE_FLUID ? View.VISIBLE : View.GONE);
        if (page == PAGE_FLUID && fluidPageController != null) {
            fluidPageController.refreshProviderStatusAsync();
        }
        pageFluidAppDetail.setVisibility(page == PAGE_FLUID_APP_DETAIL ? View.VISIBLE : View.GONE);
        pageWelcome.setVisibility(isWelcome ? View.VISIBLE : View.GONE);

        backBtn.setVisibility((isSub || (isWelcome && welcomeFromHome)) ? View.VISIBLE : View.GONE);
        restartBtn.setVisibility(page == PAGE_HOME ? View.VISIBLE : View.GONE);
        heartBtn.setVisibility(page == PAGE_ABOUT ? View.VISIBLE : View.GONE);

        String title;
        switch (page) {
            case PAGE_WELCOME:
                title = "权限与准备";
                break;
            case PAGE_ABOUT:
                title = "关于";
                break;
            case PAGE_DND:
                title = "勿扰同步";
                break;
            case PAGE_ALARM:
                title = "闹钟同步";
                break;
            case PAGE_DONATE:
                title = "捐赠与支持";
                break;
            case PAGE_FLUID:
                title = "多应用流体云";
                break;
            case PAGE_FLUID_APP_DETAIL:
                title = currentDetailAppTitle;
                break;
            default:
                title = "OHealthBridge";
                break;
        }
        topBarTitle.setText(title);

        if (navBar != null) {
            if (!isSub && !isWelcome) {
                navBar.setActiveTab(page == PAGE_ABOUT
                        ? LiquidGlassNavBar.TAB_ABOUT
                        : LiquidGlassNavBar.TAB_HOME, true);
                navBar.animate().alpha(1f).translationY(0f).setDuration(200L).start();
                navBar.setVisibility(View.VISIBLE);
            } else {
                navBar.animate().alpha(0f).translationY(Miuix.dp(this, 18)).setDuration(180L).start();
                navBar.setVisibility(View.GONE);
            }
        }

        if (toastView != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) toastView.getLayoutParams();
            lp.bottomMargin = Miuix.dp(this, (isSub || isWelcome) ? 32 : 96);
            toastView.setLayoutParams(lp);
        }

        if (isWelcome && welcomeController != null) {
            pageWelcome.scrollTo(0, 0);
            welcomeController.refreshAsync();
            welcomeController.playEntranceAnimation();
        }

        ScrollView active = activeScrollView();
        if (active != null) {
            updateTopBarScrollState(active.getScrollY());
        }
        if (backdropHost != null) {
            backdropHost.invalidate();
        }
    }

    private ScrollView activeScrollView() {
        switch (currentPage) {
            case PAGE_WELCOME:
                return pageWelcome;
            case PAGE_ABOUT:
                return pageAbout;
            case PAGE_DND:
                return pageDnd;
            case PAGE_ALARM:
                return pageAlarm;
            case PAGE_DONATE:
                return pageDonate;
            case PAGE_FLUID:
                return pageFluid;
            case PAGE_FLUID_APP_DETAIL:
                return pageFluidAppDetail;
            default:
                return pageHome;
        }
    }

    private void updateTopBarScrollState(int scrollY) {
        boolean scrolled = scrollY > Miuix.dp(this, 24);
        int bg = Miuix.dark(this) ? 0xCC000000 : 0xD1F7F7F7;
        topBar.setBackgroundColor(scrolled ? bg : 0x00000000);
        topBarTitle.setAlpha(scrolled ? 1f : 0f);
        topBarDivider.setAlpha(scrolled ? 1f : 0f);
    }

    private void updateMasterUi(boolean enabled) {
        if (masterTitle != null) {
            masterTitle.setText(enabled ? "同步已开启" : "同步已关闭");
        }
        if (masterDot != null && masterDot.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) masterDot.getBackground()).setColor(
                    enabled ? Miuix.statusOk() : Miuix.statusOff());
        }
        if (featureGroups != null) {
            featureGroups.setAlpha(enabled ? 1f : 0.48f);
        }
    }

    private void setDndChecked(boolean checked, boolean fromMain) {
        vDnd = checked;
        draftValues.putBoolean("dnd_sync", checked);
        if (fromMain && swDndDetail != null && swDndDetail.isChecked() != checked) {
            swDndDetail.setCheckedImmediate(checked);
        } else if (!fromMain && swDndMain != null && swDndMain.isChecked() != checked) {
            swDndMain.setCheckedImmediate(checked);
        }
        onSettingChanged(true);
    }

    private void setFluidChecked(boolean checked, boolean fromMain) {
        vFluid = checked;
        vNativeSeedling = checked;
        draftValues.putBoolean(Config.FLUID_SYNC_KEY, checked);
        draftValues.putBoolean(Config.NATIVE_SEEDLING_KEY, checked);
        if (fromMain && swFluidDetail != null && swFluidDetail.isChecked() != checked) {
            swFluidDetail.setCheckedImmediate(checked);
        } else if (!fromMain && swFluidMain != null && swFluidMain.isChecked() != checked) {
            swFluidMain.setCheckedImmediate(checked);
        }
        onSettingChanged(true);
    }

    private void setAlarmChecked(boolean checked, boolean fromMain) {
        vAlarm = checked;
        alarmEdited = true;
        alarmEditRevision++;
        if (fromMain && swAlarmDetail != null && swAlarmDetail.isChecked() != checked) {
            swAlarmDetail.setCheckedImmediate(checked);
        } else if (!fromMain && swAlarmMain != null && swAlarmMain.isChecked() != checked) {
            swAlarmMain.setCheckedImmediate(checked);
        }
        onSettingChanged(true);
    }

    private void applyLowBatThreshold(int val, boolean updateInput, boolean updateSeekBar) {
        vWatchLowBatteryThreshold = val;
        draftValues.putInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY, val);
        if (lowBatSubtitleView != null) {
            lowBatSubtitleView.setText(lowBatSubtitle(val));
        }
        boolean oldBinding = isBindingUi;
        isBindingUi = true;
        if (updateInput && lowBatInput != null) {
            String text = String.valueOf(val);
            lowBatInput.setText(text);
            lowBatInput.setSelection(text.length());
        }
        if (updateSeekBar && lowBatSeekBar != null) {
            lowBatSeekBar.setProgress(val - 1);
        }
        isBindingUi = oldBinding;
    }

    private static String lowBatSubtitle(int val) {
        return "电量 ≤ " + val + "% 时手机通知；每 12 分钟后台查一次";
    }

    private static TextView findSubtitleView(View row) {
        if (row instanceof LinearLayout) {
            LinearLayout ll = (LinearLayout) row;
            if (ll.getChildCount() >= 2 && ll.getChildAt(1) instanceof LinearLayout) {
                LinearLayout texts = (LinearLayout) ll.getChildAt(1);
                if (texts.getChildCount() >= 2 && texts.getChildAt(1) instanceof TextView) {
                    return (TextView) texts.getChildAt(1);
                }
            }
        }
        return null;
    }

    private void showToast(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isDestroyed() || toastView == null || toastText == null) {
                    return;
                }
                toastText.setText(message);
                mainHandler.removeCallbacks(hideToastRunnable);
                toastView.animate().cancel();
                toastView.setTranslationY(Miuix.dp(ConfigActivity.this, 10));
                toastView.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(220L)
                        .start();
                mainHandler.postDelayed(hideToastRunnable, TOAST_DURATION_MS);
            }
        });
    }

    /* ---------------- 自动保存与生命周期 ---------------- */

    private void onSettingChanged(boolean isSwitch) {
        if (isBindingUi) {
            return;
        }
        if (isSwitch) {
            showToast("已自动保存 · 重启 OPPO 健康后生效");
        }
        scheduleAutoSave(isSwitch ? AUTO_SAVE_SWITCH_MS : AUTO_SAVE_INPUT_MS, !isSwitch);
    }

    private void scheduleAutoSave(long delayMs, final boolean toastOnCommit) {
        hasPendingAutoSave = true;
        mainHandler.removeCallbacks(autoSaveRunnable);
        if (toastOnCommit) {
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (hasPendingAutoSave) {
                        hasPendingAutoSave = false;
                        commitAutoSave(true);
                    }
                }
            }, delayMs);
        } else {
            mainHandler.postDelayed(autoSaveRunnable, delayMs);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (hasPendingAutoSave) {
            mainHandler.removeCallbacks(autoSaveRunnable);
            hasPendingAutoSave = false;
            commitAutoSave(false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (currentPage == PAGE_WELCOME && welcomeController != null) {
            welcomeController.refreshAsync();
        } else if (currentPage == PAGE_FLUID && fluidPageController != null) {
            fluidPageController.refreshProviderStatusAsync();
        }
        final int revision = alarmEditRevision;
        new Thread(new Runnable() {
            @Override
            public void run() {
                SuShell.Result result = SuShell.exec(
                        "if [ -f '" + Config.ALARM_SYNC_FILE + "' ]; then cat '" + Config.ALARM_SYNC_FILE
                                + "'; elif [ -f '" + HEALTH_CFG_XML + "' ]; then cat '" + HEALTH_CFG_XML
                                + "'; else exit 1; fi", 5L);
                final Boolean enabled = result.success ? Config.readAlarmSetting(result.output) : null;
                if (enabled != null) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isDestroyed() && !alarmEdited && alarmEditRevision == revision) {
                                boolean old = isBindingUi;
                                isBindingUi = true;
                                vAlarm = enabled;
                                if (swAlarmMain != null) {
                                    swAlarmMain.setCheckedImmediate(enabled);
                                }
                                if (swAlarmDetail != null) {
                                    swAlarmDetail.setCheckedImmediate(enabled);
                                }
                                uiPrefs.edit().putBoolean("alarm_sync", enabled).apply();
                                isBindingUi = old;
                            }
                        }
                    });
                }
            }
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (currentPage == PAGE_WELCOME && welcomeFromHome) {
            welcomeFromHome = false;
            switchPage(PAGE_HOME);
        } else if (currentPage == PAGE_FLUID_APP_DETAIL) {
            switchPage(PAGE_FLUID);
        } else if (currentPage == PAGE_DND || currentPage == PAGE_ALARM
                || currentPage == PAGE_DONATE || currentPage == PAGE_FLUID) {
            switchPage(prevMainTab);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("currentPage", currentPage);
        outState.putInt("prevMainTab", prevMainTab);
        outState.putBundle("draftValues", new Bundle(draftValues));
        outState.putBoolean("alarmChecked", vAlarm);
        outState.putBoolean("alarmEdited", alarmEdited);
        outState.putInt("alarmEditRevision", alarmEditRevision);
        outState.putString("clockPackages",
                clockPackagesInput != null ? clockPackagesInput.getText().toString() : vClockPkgs);
    }

    /* ---------------- 配置持久化（保持原有跨进程生效逻辑） ---------------- */

    private void commitAutoSave(final boolean showSuccessToast) {
        final boolean enabled = vEnabled;
        final boolean dnd = vDnd;
        final boolean alarm = vAlarm;
        final boolean anyPkg = vAnyPkg;
        final boolean root = vRootFallback;
        final String pkgs = (clockPackagesInput != null ? clockPackagesInput.getText().toString() : vClockPkgs).trim();
        final boolean fluidSync = vFluid;
        final boolean nonXiaomiOs = vNonXiaomiOs;
        final String fluidCompatApps = vFluidCompatApps == null ? "" : vFluidCompatApps.trim();
        final boolean nativeSeedling = fluidSync;
        final boolean camera = vCamera;
        final boolean battery = vBattery;
        final boolean music = vMusic;
        final boolean audioBridge = vAudioBridge;
        final boolean audioPreferPhone = vAudioPreferPhone;
        final boolean watchCard = vWatchCard;
        final boolean watchLowBattery = vWatchLowBattery;
        final int watchLowBatteryThreshold = Config.clampWatchLowBatteryThreshold(vWatchLowBatteryThreshold);
        final boolean hourlyCharts = vHourlyCharts;
        final boolean autoSnore = vAutoSnore;

        final boolean updateAlarm = alarmEdited;
        final int revision = ++alarmEditRevision;

        StringBuilder x = new StringBuilder();
        x.append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n");
        x.append("    <boolean name=\"enabled\" value=\"").append(enabled).append("\" />\n");
        x.append("    <boolean name=\"dnd_sync\" value=\"").append(dnd).append("\" />\n");
        x.append("    <boolean name=\"alarm_sync\" value=\"").append(alarm).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.FLUID_SYNC_KEY).append("\" value=\"").append(fluidSync).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.NON_XIAOMI_OS_KEY).append("\" value=\"").append(nonXiaomiOs).append("\" />\n");
        x.append("    <string name=\"").append(Config.FLUID_COMPAT_APPS_KEY).append("\">")
                .append(fluidCompatApps.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                .append("</string>\n");
        x.append("    <boolean name=\"").append(Config.NATIVE_SEEDLING_KEY).append("\" value=\"").append(nativeSeedling).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.AMAP_FLUID_KEY).append("\" value=\"").append(fluidSync).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.FOCUS_FLUID_KEY).append("\" value=\"").append(fluidSync).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.CAMERA_KEY).append("\" value=\"").append(camera).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.BATTERY_KEY).append("\" value=\"").append(battery).append("\" />\n");
        x.append("    <string name=\"battery_generation\">BATTERY_GENERATION</string>\n");
        x.append("    <boolean name=\"").append(Config.MUSIC_KEY).append("\" value=\"").append(music).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.AUDIO_BRIDGE_KEY).append("\" value=\"").append(audioBridge).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.AUDIO_PREFER_PHONE_KEY).append("\" value=\"").append(audioBridge && audioPreferPhone).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.WATCH_CARD_KEY).append("\" value=\"").append(watchCard).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.WATCH_LOW_BATTERY_KEY).append("\" value=\"").append(watchLowBattery).append("\" />\n");
        x.append("    <int name=\"").append(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY).append("\" value=\"").append(watchLowBatteryThreshold).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.HOURLY_CHARTS_KEY).append("\" value=\"").append(hourlyCharts).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.AUTO_SNORE_KEY).append("\" value=\"").append(autoSnore).append("\" />\n");
        x.append("    <boolean name=\"any_package\" value=\"").append(anyPkg).append("\" />\n");
        x.append("    <boolean name=\"root_fallback\" value=\"").append(root).append("\" />\n");
        x.append("    <string name=\"brand_mode\">auto</string>\n");
        x.append("    <string name=\"clock_pkgs\">")
                .append(pkgs.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
                .append("</string>\n");
        x.append("</map>\n");
        final String xml = x.toString();

        CONFIG_WRITER.execute(new Runnable() {
            @Override
            public void run() {
                String generation = uiPrefs.getString("battery_generation", "0");
                if (uiPrefs.getBoolean(Config.BATTERY_KEY, true) != battery
                        || uiPrefs.getBoolean("enabled", true) != enabled) {
                    generation = UUID.randomUUID().toString();
                }
                String savedXml = xml.replace("BATTERY_GENERATION", generation);
                if (!updateAlarm) {
                    SuShell.Result current = SuShell.exec(
                            "if [ -f '" + Config.ALARM_SYNC_FILE + "' ]; then cat '" + Config.ALARM_SYNC_FILE
                                    + "'; elif [ -f '" + HEALTH_CFG_XML + "' ]; then cat '" + HEALTH_CFG_XML
                                    + "'; else printf '%s' '" + (alarm ? "1" : "0") + "'; fi", 5L);
                    if (current.success) {
                        final Boolean actualAlarm = Config.readAlarmSetting(current.output);
                        if (actualAlarm != null) {
                            savedXml = savedXml.replace("name=\"alarm_sync\" value=\"" + alarm + "\"",
                                    "name=\"alarm_sync\" value=\"" + actualAlarm + "\"");
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (!isDestroyed() && !alarmEdited && alarmEditRevision == revision) {
                                        boolean old = isBindingUi;
                                        isBindingUi = true;
                                        vAlarm = actualAlarm;
                                        if (swAlarmMain != null) swAlarmMain.setCheckedImmediate(actualAlarm);
                                        if (swAlarmDetail != null) swAlarmDetail.setCheckedImmediate(actualAlarm);
                                        uiPrefs.edit().putBoolean("alarm_sync", actualAlarm).apply();
                                        isBindingUi = old;
                                    }
                                }
                            });
                        }
                    }
                }

                String script = "set -e\n"
                        + "mkdir -p /data/data/" + HEALTH_PKG + "/shared_prefs\n"
                        + "pending=$(mktemp '" + HEALTH_CFG_XML + ".XXXXXX')\n"
                        + "trap 'rm -f \"$pending\"' EXIT\n"
                        + "cat > \"$pending\" << 'OHEOF'\n"
                        + savedXml
                        + "OHEOF\n"
                        + "chown $(stat -c %u:%g /data/data/" + HEALTH_PKG + ") \"$pending\"\n"
                        + "chmod 660 \"$pending\"\n"
                        + "restorecon \"$pending\" 2>/dev/null || true\n"
                        + "mv -f \"$pending\" '" + HEALTH_CFG_XML + "'";
                SuShell.Result r = SuShell.exec(script, 25L);
                if (!r.success) {
                    showToast("写入失败，请确认已授予 Root 权限");
                    return;
                }
                if (updateAlarm) {
                    String target = Config.ALARM_SYNC_FILE;
                    r = SuShell.exec("set -e\n"
                            + "pending=$(mktemp '" + target + ".XXXXXX')\n"
                            + "trap 'rm -f \"$pending\"' EXIT\n"
                            + "printf '%s' '" + (alarm ? "1" : "0") + "' > \"$pending\"\n"
                            + "chown $(stat -c %u:%g /data/data/" + HEALTH_PKG + ") \"$pending\"\n"
                            + "chmod 600 \"$pending\"\n"
                            + "restorecon \"$pending\" 2>/dev/null || true\n"
                            + "mv -f \"$pending\" '" + target + "'");
                    if (!r.success) {
                        showToast("闹钟同步设置写入失败");
                        return;
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (alarmEditRevision == revision) {
                                alarmEdited = false;
                                uiPrefs.edit().putBoolean("alarm_sync", alarm).apply();
                            }
                        }
                    });
                }

                SharedPreferences cameraPrefs = getSharedPreferences(CameraSettings.PREFS, MODE_PRIVATE);
                boolean cameraEnabled = enabled && camera;
                boolean fluidEnabled = enabled && fluidSync;
                boolean audioBridgeEnabled = enabled && audioBridge;
                boolean effectiveAudioPreferPhone = enabled && audioBridge && audioPreferPhone;
                boolean watchCardEnabled = enabled && watchCard;
                boolean cameraChanged = cameraPrefs.getBoolean("enabled", true) != cameraEnabled;
                boolean fluidChanged = cameraPrefs.getBoolean("fluid_enabled", true) != fluidEnabled;
                boolean nativeChanged = cameraPrefs.getBoolean("native_seedling_enabled", false)
                        != (enabled && nativeSeedling);
                boolean nonXiaomiOsChanged = cameraPrefs.getBoolean("non_xiaomi_os_enabled", false)
                        != (enabled && nonXiaomiOs);
                boolean audioChanged = !cameraPrefs.contains("audio_prefer_phone_enabled")
                        || cameraPrefs.getBoolean("audio_bridge_enabled", true) != audioBridgeEnabled
                        || cameraPrefs.getBoolean("audio_prefer_phone_enabled", true) != effectiveAudioPreferPhone;
                boolean watchCardChanged = cameraPrefs.getBoolean("watch_card_enabled", true) != watchCardEnabled;

                RemoteSettings.writeFlags(
                        cameraEnabled, fluidEnabled, audioBridgeEnabled, effectiveAudioPreferPhone,
                        watchCardEnabled, enabled && nativeSeedling, fluidCompatApps,
                        enabled && nonXiaomiOs);

                boolean cameraStopped = !cameraChanged
                        || SuShell.exec("am force-stop com.android.camera", 20L).success;
                boolean mapsStopped = (!fluidChanged && !nativeChanged && !nonXiaomiOsChanged) || SuShell.exec(
                        "am force-stop com.autonavi.minimap"
                                + (fluidChanged ? " && am force-stop com.baidu.BaiduMap" : ""), 20L).success;
                boolean audioStopped = !audioChanged || SuShell.exec(
                        "am force-stop com.android.incallui && (pkill -x com.android.incallui 2>/dev/null || true)",
                        20L).success;
                boolean milinkStopped = !watchCardChanged || SuShell.exec(
                        "am force-stop com.milink.service && (pkill -x com.milink.service 2>/dev/null || true)",
                        20L).success;

                SharedPreferences.Editor camEditor = cameraPrefs.edit();
                if (cameraStopped) camEditor.putBoolean("enabled", cameraEnabled);
                if (mapsStopped) {
                    camEditor.putBoolean("fluid_enabled", fluidEnabled);
                    camEditor.putBoolean("native_seedling_enabled", enabled && nativeSeedling);
                    camEditor.putBoolean("non_xiaomi_os_enabled", enabled && nonXiaomiOs);
                }
                if (audioStopped) {
                    camEditor.putBoolean("audio_bridge_enabled", audioBridgeEnabled);
                    camEditor.putBoolean("audio_prefer_phone_enabled", effectiveAudioPreferPhone);
                }
                if (milinkStopped) camEditor.putBoolean("watch_card_enabled", watchCardEnabled);
                camEditor.apply();

                uiPrefs.edit()
                        .putBoolean("enabled", enabled)
                        .putBoolean("dnd_sync", dnd)
                        .putBoolean(Config.FLUID_SYNC_KEY, fluidSync)
                        .putBoolean(Config.NON_XIAOMI_OS_KEY, nonXiaomiOs)
                        .putString(Config.FLUID_COMPAT_APPS_KEY, fluidCompatApps)
                        .putBoolean(Config.NATIVE_SEEDLING_KEY, nativeSeedling)
                        .putBoolean(Config.AMAP_FLUID_KEY, fluidSync)
                        .putBoolean(Config.FOCUS_FLUID_KEY, fluidSync)
                        .putBoolean(Config.CAMERA_KEY, camera)
                        .putBoolean(Config.BATTERY_KEY, battery)
                        .putString("battery_generation", generation)
                        .putBoolean(Config.MUSIC_KEY, music)
                        .putBoolean(Config.AUDIO_BRIDGE_KEY, audioBridge)
                        .putBoolean(Config.AUDIO_PREFER_PHONE_KEY, audioPreferPhone)
                        .putBoolean(Config.WATCH_CARD_KEY, watchCard)
                        .putBoolean(Config.WATCH_LOW_BATTERY_KEY, watchLowBattery)
                        .putInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY, watchLowBatteryThreshold)
                        .putBoolean(Config.HOURLY_CHARTS_KEY, hourlyCharts)
                        .putBoolean(Config.AUTO_SNORE_KEY, autoSnore)
                        .putBoolean("any_package", anyPkg)
                        .putBoolean("root_fallback", root)
                        .putString("clock_pkgs", pkgs)
                        .commit();

                dev.ohealth.bridge.miums.VirtualUmsProvider.setEnabled(
                        getApplicationContext(), enabled && nativeSeedling);
                if (enabled && fluidSync) {
                    SuShell.exec(dev.ohealth.bridge.miums.VirtualUmsKeepAliveService.rootKeepAliveShellScript()
                            + "am startservice -n dev.ohealth.bridge/dev.ohealth.bridge.miums.VirtualUmsKeepAliveService 2>/dev/null || true",
                            10L);
                }
                clearModuleCache();
                if (showSuccessToast) {
                    showToast(nonXiaomiOsChanged
                            ? "已自动保存 · 请重启 OPPO 健康与高德地图后生效"
                            : "已自动保存 · 重启 OPPO 健康后生效");
                }
            }
        });
    }

    /* ---------------- 首页一键 Root 重启作用域 ---------------- */

    private void restartAllScopeApps() {
        if (restartingScope) {
            return;
        }
        restartingScope = true;
        showToast("正在请求 Root 权限并重启作用域应用…");
        final boolean keepAliveEnabled = vEnabled && vFluid;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!SuShell.available()) {
                        showToast("未获取到 Root 权限，无法一键重启");
                        return;
                    }
                    Set<String> candidates = new LinkedHashSet<>();
                    for (String pkg : DEFAULT_SCOPE_APPS) {
                        candidates.add(pkg);
                    }
                    try {
                        Object service = RemoteSettings.awaitService();
                        if (service != null) {
                            Object scope = service.getClass().getMethod("getScope").invoke(service);
                            if (scope instanceof Collection<?>) {
                                for (Object item : (Collection<?>) scope) {
                                    if (item instanceof String) {
                                        candidates.add((String) item);
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }

                    String selfPkg = getPackageName();
                    Set<String> targets = new LinkedHashSet<>();
                    for (String raw : candidates) {
                        if (raw == null) {
                            continue;
                        }
                        String pkg = raw.trim();
                        if (pkg.isEmpty() || "system".equals(pkg) || "android".equals(pkg)
                                || pkg.equals(selfPkg) || !PKG_PATTERN.matcher(pkg).matches()) {
                            continue;
                        }
                        try {
                            getPackageManager().getPackageInfo(pkg, 0);
                            targets.add(pkg);
                        } catch (Throwable ignored) {
                        }
                    }

                    if (targets.isEmpty()) {
                        showToast("未检测到已安装的作用域应用");
                        return;
                    }

                    StringBuilder script = new StringBuilder();
                    for (String pkg : targets) {
                        script.append("am force-stop ").append(pkg).append(" 2>/dev/null || true\n");
                        if ("com.android.incallui".equals(pkg) || "com.milink.service".equals(pkg)) {
                            script.append("pkill -x ").append(pkg).append(" 2>/dev/null || true\n");
                        }
                    }
                    if (keepAliveEnabled) {
                        script.append(dev.ohealth.bridge.miums.VirtualUmsKeepAliveService.rootKeepAliveShellScript());
                        script.append("am startservice -n dev.ohealth.bridge/dev.ohealth.bridge.miums.VirtualUmsKeepAliveService 2>/dev/null || true\n");
                    }

                    SuShell.Result r = SuShell.exec(script.toString(), 25L);
                    if (!r.success) {
                        showToast("重启失败，请确认 Root 权限");
                        return;
                    }
                    clearModuleCache();
                    try {
                        Thread.sleep(500L);
                    } catch (InterruptedException ignored) {
                    }
                    if (targets.contains(HEALTH_PKG)) {
                        launchHealth();
                    }
                    showToast("已重启 " + targets.size() + " 个作用域应用（不含系统框架）");
                } finally {
                    restartingScope = false;
                }
            }
        }).start();
    }

    /* ---------------- 勿扰权限操作 ---------------- */

    private void autoGrantDndAccess() {
        showToast("正在授权勿扰访问…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                SuShell.Result r = SuShell.exec("cmd notification allow_dnd " + HEALTH_PKG);
                if (!r.success) {
                    showToast("授权失败，可开启 Root 兜底开关");
                    return;
                }
                SuShell.exec("am force-stop " + HEALTH_PKG);
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException ignored) {
                }
                launchHealth();
                showToast("勿扰访问已授权，已重启 OPPO 健康");
            }
        }).start();
    }

    private void testDndToggle() {
        showToast("勿扰应先开启 3 秒再自动关闭");
        new Thread(new Runnable() {
            @Override
            public void run() {
                SuShell.Result r = SuShell.exec(
                        "cmd notification set_dnd priority && sleep 3 && cmd notification set_dnd off");
                showToast(r.success ? "勿扰测试已完成" : "测试失败，请确认 Root 权限");
            }
        }).start();
    }

    private void launchHealth() {
        SuShell.Result r = SuShell.exec(
                "act=$(cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "
                        + HEALTH_PKG + " 2>/dev/null | tail -n 1)\n"
                        + "if [ -n \"$act\" ] && [ \"$act\" != \"No activity found\" ]; then "
                        + "am start -n \"$act\"; else "
                        + "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "
                        + HEALTH_PKG + "; fi",
                10L);
        if (!r.success) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent launch = getPackageManager().getLaunchIntentForPackage(HEALTH_PKG);
                        if (launch != null) {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(launch);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    private void clearModuleCache() {
        try {
            deleteChildren(getCacheDir());
            deleteChildren(getCodeCacheDir());
        } catch (Throwable ignored) {
        }
        SuShell.exec(
                "rm -f /data/data/com.heytap.health/cache/ohealth_bridge_audio_dexkit.properties "
                        + "/data/data/com.heytap.health/cache/ohealth_bridge_watchcard_health_dexkit.properties "
                        + "/data/data/com.heytap.health/cache/mioppo_oaf_dexkit_v1.properties "
                        + "/data/data/com.milink.service/cache/ohealth_bridge_milink_dexkit.properties "
                        + "/data/data/com.heytap.health/shared_prefs/ohealth_fluid_dexkit_cache_v1.xml "
                        + "/data/data/com.baidu.BaiduMap/shared_prefs/ohealth_fluid_dexkit_cache_v1.xml "
                        + "2>/dev/null || true",
                10L);
    }

    private static void deleteChildren(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child == null) {
                continue;
            }
            if (child.isDirectory()) {
                deleteChildren(child);
            }
            child.delete();
        }
    }
}
