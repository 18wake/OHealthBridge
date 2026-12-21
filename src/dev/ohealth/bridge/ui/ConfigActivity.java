package dev.ohealth.bridge.ui;

import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.util.SuShell;

/**
 * 模块配置界面(HyperOS 风格, 纯代码布局, 无 lambda)。
 * API 101/102 下模块无自有 Context —— 配置经 root 写入目标 App 侧。
 */
public class ConfigActivity extends Activity {
    private static final java.util.concurrent.ExecutorService CONFIG_WRITER =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private static final String HEALTH_PKG = "com.heytap.health";
    private static final String HEALTH_DIAG_XML =
            "/data/data/" + HEALTH_PKG + "/shared_prefs/ohealth_bridge.xml";
    private static final String HEALTH_CFG_XML =
            "/data/data/" + HEALTH_PKG + "/shared_prefs/ohealth_bridge_cfg.xml";

    /** UI 本地镜像(供界面回显) */
    private SharedPreferences uiPrefs;
    private TextView status;
    private TextView saveFeedback;
    private ScrollView homePage;
    private ScrollView settingsPage;
    private View masterRowRef;
    private EditText clockPackagesInput;
    private Miuix.Switch alarmSwitch;
    private boolean alarmEdited;
    private int alarmEditRevision;
    private Bundle draftValues = new Bundle();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 隐藏系统窗口标题, 避免与页面内标题重复
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        uiPrefs = getSharedPreferences("ui_mirror", MODE_PRIVATE);
        if (savedInstanceState != null) {
            Bundle savedDraft = savedInstanceState.getBundle("draftValues");
            if (savedDraft != null) draftValues = savedDraft;
            alarmEdited = savedInstanceState.getBoolean("alarmEdited", false);
            alarmEditRevision = savedInstanceState.getInt("alarmEditRevision", 0);
        }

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

        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(pageBg);
        setContentView(screen);

        homePage = new ScrollView(this);
        homePage.setFillViewport(true);
        homePage.setClipToPadding(false);
        settingsPage = new ScrollView(this);
        settingsPage.setVisibility(View.GONE);
        settingsPage.setFillViewport(true);
        LinearLayout.LayoutParams pageParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        screen.addView(homePage, pageParams);
        screen.addView(settingsPage, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        int pad = Miuix.dp(this, 24);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, Miuix.dp(this, 18), pad, Miuix.dp(this, 24));
        homePage.addView(root);

        LinearLayout settingsRoot = new LinearLayout(this);
        settingsRoot.setOrientation(LinearLayout.VERTICAL);
        settingsRoot.setPadding(pad, Miuix.dp(this, 12), pad, Miuix.dp(this, 24));
        settingsPage.addView(settingsRoot);

        TextView brand = new TextView(this);
        brand.setText("↗  OHealthBridge");
        brand.setTextSize(14);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextColor(Miuix.textMain(this));
        root.addView(brand);

        TextView title = new TextView(this);
        title.setText("连接你的手表");
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Miuix.textMain(this));
        title.setPadding(0, Miuix.dp(this, 27), 0, 0);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("在这里管理手机与手表的同步功能");
        sub.setTextSize(13);
        sub.setTextColor(Miuix.textSub(this));
        sub.setPadding(0, Miuix.dp(this, 6), 0, Miuix.dp(this, 22));
        root.addView(sub);

        final boolean[] vEnabled = {draftValues.getBoolean("enabled", uiPrefs.getBoolean("enabled", true))};
        LinearLayout summary = Miuix.card(this);
        GradientDrawable summaryBackground = new GradientDrawable();
        summaryBackground.setColor(0xFF1C1C1C);
        summaryBackground.setCornerRadius(Miuix.dp(this, 20));
        summary.setBackground(summaryBackground);
        summary.setElevation(0);
        root.addView(summary);

        TextView masterLabel = new TextView(this);
        masterLabel.setText("●  模块总开关");
        masterLabel.setTextColor(0xFFB8B8B4);
        masterLabel.setTextSize(11);
        masterLabel.setPadding(Miuix.dp(this, 18), Miuix.dp(this, 16), 0, 0);
        summary.addView(masterLabel);
        final View masterRow = Miuix.switchRow(this, vEnabled[0] ? "同步已开启" : "同步已关闭",
                "设置保存后生效", vEnabled[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vEnabled[0] = checked;
                        draftValues.putBoolean("enabled", checked);
                        LinearLayout texts = (LinearLayout) ((LinearLayout) masterRowRef).getChildAt(0);
                        ((TextView) texts.getChildAt(0)).setText(checked ? "同步已开启" : "同步已关闭");
                    }
                });
        masterRowRef = masterRow;
        LinearLayout masterTexts = (LinearLayout) ((LinearLayout) masterRow).getChildAt(0);
        ((TextView) masterTexts.getChildAt(0)).setTextColor(0xFFFFFFFF);
        ((TextView) masterTexts.getChildAt(0)).setTypeface(Typeface.DEFAULT_BOLD);
        ((TextView) masterTexts.getChildAt(0)).setTextSize(20);
        ((TextView) masterTexts.getChildAt(1)).setTextColor(0xFFB0B0AD);
        ((Miuix.Switch) masterRow.getTag()).setDarkSurface(true);
        summary.addView(masterRow);

        TextView featureHeading = new TextView(this);
        featureHeading.setText("同步功能");
        featureHeading.setTextSize(16);
        featureHeading.setTypeface(Typeface.DEFAULT_BOLD);
        featureHeading.setTextColor(Miuix.textMain(this));
        featureHeading.setPadding(0, Miuix.dp(this, 28), 0, Miuix.dp(this, 12));
        root.addView(featureHeading);
        LinearLayout cardFn = Miuix.card(this);
        cardFn.setElevation(0);
        root.addView(cardFn);

        final boolean[] vDnd = {draftValues.getBoolean("dnd_sync", uiPrefs.getBoolean("dnd_sync", true))};
        cardFn.addView(homeSwitchRow("◔", "勿扰同步", "手机与手表勿扰状态互相跟随",
                vDnd[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vDnd[0] = checked;
                        draftValues.putBoolean("dnd_sync", checked);
                    }
                }));
        Miuix.addDivider(this, cardFn);

        View alarmRow = homeSwitchRow("◷", "闹钟同步", "手表提醒，支持关闭和贪睡",
                savedInstanceState != null
                        ? savedInstanceState.getBoolean("alarmChecked", uiPrefs.getBoolean("alarm_sync", true))
                        : uiPrefs.getBoolean("alarm_sync", true), new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        alarmEdited = true;
                        alarmEditRevision++;
                    }
                });
        alarmSwitch = (Miuix.Switch) alarmRow.getTag();
        cardFn.addView(alarmRow);
        Miuix.addDivider(this, cardFn);

        final boolean[] vFocus = {draftValues.getBoolean(Config.FLUID_SYNC_KEY, uiPrefs.getBoolean(Config.FLUID_SYNC_KEY,
                uiPrefs.getBoolean(Config.AMAP_FLUID_KEY, Config.defaultAmapFluidSync())
                        || uiPrefs.getBoolean(Config.FOCUS_FLUID_KEY, false)))};
        final boolean[] vNativeSeedling = {draftValues.getBoolean(Config.NATIVE_SEEDLING_KEY,
                uiPrefs.getBoolean(Config.NATIVE_SEEDLING_KEY, false))};
        final boolean[] vCamera = {draftValues.getBoolean(Config.CAMERA_KEY, uiPrefs.getBoolean(Config.CAMERA_KEY, true))};
        final boolean[] vBattery = {draftValues.getBoolean(Config.BATTERY_KEY, uiPrefs.getBoolean(Config.BATTERY_KEY, true))};
        final boolean[] vMusic = {draftValues.getBoolean(Config.MUSIC_KEY, uiPrefs.getBoolean(Config.MUSIC_KEY, true))};
        final boolean[] vAudioBridge = {draftValues.getBoolean(Config.AUDIO_BRIDGE_KEY, uiPrefs.getBoolean(Config.AUDIO_BRIDGE_KEY, true))};
        final boolean[] vAudioPreferPhone = {draftValues.getBoolean(Config.AUDIO_PREFER_PHONE_KEY, uiPrefs.getBoolean(Config.AUDIO_PREFER_PHONE_KEY, true))};
        final boolean[] vWatchCard = {draftValues.getBoolean(Config.WATCH_CARD_KEY, uiPrefs.getBoolean(Config.WATCH_CARD_KEY, true))};
        final boolean[] vWatchLowBattery = {draftValues.getBoolean(Config.WATCH_LOW_BATTERY_KEY,
                uiPrefs.getBoolean(Config.WATCH_LOW_BATTERY_KEY, false))};
        final int[] vWatchLowBatteryThreshold = {Config.clampWatchLowBatteryThreshold(
                draftValues.getInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY,
                        uiPrefs.getInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY,
                                Config.DEFAULT_WATCH_LOW_BATTERY_THRESHOLD)))};
        final boolean[] vHourlyCharts = {draftValues.getBoolean(Config.HOURLY_CHARTS_KEY,
                uiPrefs.getBoolean(Config.HOURLY_CHARTS_KEY, false))};
        final boolean[] vAutoSnore = {draftValues.getBoolean(Config.AUTO_SNORE_KEY,
                uiPrefs.getBoolean(Config.AUTO_SNORE_KEY, false))};
        cardFn.addView(homeSwitchRow("◌", "多应用流体云", "同步高德、百度及其他应用的实时信息",
                vFocus[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vFocus[0] = checked;
                        draftValues.putBoolean(Config.FLUID_SYNC_KEY, checked);
                    }
                }));
        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("◇", "原生 Seedling 引擎（实验）",
                "优先读取高德行程消息，缺少导航数据时使用超级岛。保存后重启 OPPO 健康",
                vNativeSeedling[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vNativeSeedling[0] = checked;
                        draftValues.putBoolean(Config.NATIVE_SEEDLING_KEY, checked);
                    }
                }));
        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("◎", "手表相机", "在手表上取景和控制手机相机",
                vCamera[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vCamera[0] = checked;
                        draftValues.putBoolean(Config.CAMERA_KEY, checked);
                    }
                }));
        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("▣", "手机充满电提醒", "充满电时在手表上提醒",
                vBattery[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vBattery[0] = checked;
                        draftValues.putBoolean(Config.BATTERY_KEY, checked);
                    }
                }));
        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("♫", "音乐控制兼容", "允许手表控制更多音乐应用",
                vMusic[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vMusic[0] = checked;
                        draftValues.putBoolean(Config.MUSIC_KEY, checked);
                    }
                }));
        final LinearLayout audioSubContainer = new LinearLayout(this);
        audioSubContainer.setOrientation(LinearLayout.VERTICAL);
        audioSubContainer.setVisibility(vAudioBridge[0] ? View.VISIBLE : View.GONE);
        Miuix.addDivider(this, audioSubContainer);
        View audioPreferRow = homeSwitchRow("🎧", "手表接听优先手机设备", "手表接听时优先用耳机，无耳机用听筒",
                vAudioPreferPhone[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vAudioPreferPhone[0] = checked;
                        draftValues.putBoolean(Config.AUDIO_PREFER_PHONE_KEY, checked);
                    }
                });
        audioPreferRow.setPadding(audioPreferRow.getPaddingLeft() + Miuix.dp(this, 16),
                audioPreferRow.getPaddingTop(), audioPreferRow.getPaddingRight(),
                audioPreferRow.getPaddingBottom());
        audioSubContainer.addView(audioPreferRow);

        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("☏", "通话音频切换", "在手表上切换手机通话音频输出源",
                vAudioBridge[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vAudioBridge[0] = checked;
                        draftValues.putBoolean(Config.AUDIO_BRIDGE_KEY, checked);
                        audioSubContainer.setVisibility(checked ? View.VISIBLE : View.GONE);
                    }
                }));
        cardFn.addView(audioSubContainer);
        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("◫", "融合设备中心手表卡", "在小米融合设备中心显示手表电量与查找手表",
                vWatchCard[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vWatchCard[0] = checked;
                        draftValues.putBoolean(Config.WATCH_CARD_KEY, checked);
                    }
                }));
        final LinearLayout lowBatSubContainer = new LinearLayout(this);
        lowBatSubContainer.setOrientation(LinearLayout.VERTICAL);
        lowBatSubContainer.setVisibility(vWatchLowBattery[0] ? View.VISIBLE : View.GONE);
        Miuix.addDivider(this, lowBatSubContainer);
        LinearLayout lowBatPanel = new LinearLayout(this);
        lowBatPanel.setOrientation(LinearLayout.VERTICAL);
        lowBatPanel.setPadding(Miuix.dp(this, 68), Miuix.dp(this, 10),
                Miuix.dp(this, 18), Miuix.dp(this, 12));
        LinearLayout lowBatHeader = new LinearLayout(this);
        lowBatHeader.setOrientation(LinearLayout.HORIZONTAL);
        lowBatHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView lowBatLabel = label("提醒阈值", 13, Miuix.textMain(this), false);
        lowBatHeader.addView(lowBatLabel, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final EditText lowBatInput = Miuix.edit(this, String.valueOf(vWatchLowBatteryThreshold[0]));
        lowBatInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        lowBatInput.setGravity(Gravity.CENTER);
        lowBatInput.setSingleLine(true);
        lowBatInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        LinearLayout.LayoutParams lowBatInputLp = new LinearLayout.LayoutParams(
                Miuix.dp(this, 72), LinearLayout.LayoutParams.WRAP_CONTENT);
        lowBatInputLp.rightMargin = Miuix.dp(this, 6);
        lowBatHeader.addView(lowBatInput, lowBatInputLp);
        TextView lowBatUnit = label("%", 13, Miuix.textMain(this), true);
        lowBatHeader.addView(lowBatUnit);
        lowBatPanel.addView(lowBatHeader);
        TextView lowBatNote = label(
                "支持 1%～100% 自定义填写（默认 20%）。开启后会每 12 分钟后台轮询查询手表电量，略微增加手表耗电；关闭后仅下拉设备中心时按需刷新。",
                11, Miuix.textSub(this), false);
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        noteLp.topMargin = Miuix.dp(this, 6);
        lowBatPanel.addView(lowBatNote, noteLp);
        lowBatSubContainer.addView(lowBatPanel);

        Miuix.addDivider(this, cardFn);
        final View lowBatSwitchRow = homeSwitchRow("⚡", "手表低电量提醒",
                "电量 ≤ " + vWatchLowBatteryThreshold[0] + "% 时手机通知；每 12 分钟后台查一次电量（略微影响耗电）",
                vWatchLowBattery[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vWatchLowBattery[0] = checked;
                        draftValues.putBoolean(Config.WATCH_LOW_BATTERY_KEY, checked);
                        lowBatSubContainer.setVisibility(checked ? View.VISIBLE : View.GONE);
                    }
                });
        final TextView lowBatSubtitleView = (TextView) ((LinearLayout) ((LinearLayout) lowBatSwitchRow).getChildAt(1)).getChildAt(1);
        lowBatInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String raw = s == null ? "" : s.toString().trim();
                if (raw.isEmpty()) {
                    return;
                }
                try {
                    int val = Config.clampWatchLowBatteryThreshold(Integer.parseInt(raw));
                    vWatchLowBatteryThreshold[0] = val;
                    draftValues.putInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY, val);
                    lowBatSubtitleView.setText("电量 ≤ " + val + "% 时手机通知；每 12 分钟后台查一次电量（略微影响耗电）");
                } catch (NumberFormatException ignored) {
                }
            }
        });
        cardFn.addView(lowBatSwitchRow);
        cardFn.addView(lowBatSubContainer);
        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("▥", "24 小时分时图（实验）", "仅作用于图表界面；关闭时保持原样",
                vHourlyCharts[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vHourlyCharts[0] = checked;
                        draftValues.putBoolean(Config.HOURLY_CHARTS_KEY, checked);
                    }
                }));
        Miuix.addDivider(this, cardFn);
        cardFn.addView(homeSwitchRow("☾", "入睡自动鼾声监测（实验）",
                "手表开启睡眠模式时自动启动手机鼾声监测（需授予后台弹出界面、锁屏显示和麦克风权限；默认关闭）",
                vAutoSnore[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vAutoSnore[0] = checked;
                        draftValues.putBoolean(Config.AUTO_SNORE_KEY, checked);
                    }
                }));

        LinearLayout moreCard = Miuix.card(this);
        moreCard.setElevation(0);
        LinearLayout.LayoutParams moreParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        moreParams.topMargin = Miuix.dp(this, 12);
        root.addView(moreCard, moreParams);
        LinearLayout moreRow = Miuix.row(this);
        moreRow.setMinimumHeight(Miuix.dp(this, 70));
        TextView moreIcon = icon("⚙");
        moreRow.addView(moreIcon);
        LinearLayout moreText = new LinearLayout(this);
        moreText.setOrientation(LinearLayout.VERTICAL);
        TextView moreTitle = label("更多设置", 14, Miuix.textMain(this), true);
        moreText.addView(moreTitle);
        TextView moreSub = label("闹钟识别、权限与诊断工具", 11, Miuix.textSub(this), false);
        moreSub.setPadding(0, Miuix.dp(this, 4), 0, 0);
        moreText.addView(moreSub);
        LinearLayout.LayoutParams moreTextParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        moreTextParams.leftMargin = Miuix.dp(this, 13);
        moreRow.addView(moreText, moreTextParams);
        moreRow.addView(label("›", 24, Miuix.textSub(this), false));
        moreRow.setContentDescription("更多设置，闹钟识别、权限与诊断工具");
        moreRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showSettingsPage(true);
            }
        });
        moreCard.addView(moreRow);

        TextView back = label("‹  返回", 16, Miuix.textMain(this), true);
        back.setPadding(0, Miuix.dp(this, 8), 0, Miuix.dp(this, 12));
        back.setMinHeight(Miuix.dp(this, 48));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showSettingsPage(false);
            }
        });
        settingsRoot.addView(back);
        TextView settingsTitle = label("更多设置", 28, Miuix.textMain(this), true);
        settingsTitle.setPadding(0, Miuix.dp(this, 8), 0, Miuix.dp(this, 8));
        settingsRoot.addView(settingsTitle);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(pad, Miuix.dp(this, 10), pad, Miuix.dp(this, 12));
        screen.addView(footer);
        Button save = Miuix.primaryButton(this, "保存并生效");
        footer.addView(save, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(this, 52)));
        saveFeedback = label("设置需保存后生效", 11, Miuix.textSub(this), false);
        saveFeedback.setGravity(Gravity.CENTER);
        saveFeedback.setMaxLines(2);
        saveFeedback.setEllipsize(TextUtils.TruncateAt.END);
        saveFeedback.setPadding(0, Miuix.dp(this, 7), 0, 0);
        saveFeedback.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showSettingsPage(true);
            }
        });
        footer.addView(saveFeedback);

        /* ---------- 闹钟识别 ---------- */
        settingsRoot.addView(Miuix.sectionTitle(this, "闹钟识别"));
        LinearLayout cardAlarm = Miuix.card(this);
        settingsRoot.addView(cardAlarm);

        final boolean[] vAny = {draftValues.getBoolean("any_package", uiPrefs.getBoolean("any_package", true))};
        cardAlarm.addView(Miuix.switchRow(this, "按通知类别识别", "识别所有应用的闹钟通知，兼容性最好",
                vAny[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vAny[0] = checked;
                        draftValues.putBoolean("any_package", checked);
                    }
                }));
        Miuix.addDivider(this, cardAlarm);

        LinearLayout pkgRow = Miuix.row(this);
        pkgRow.setOrientation(LinearLayout.VERTICAL);
        TextView pkgLabel = new TextView(this);
        pkgLabel.setText("应用白名单");
        pkgLabel.setTextSize(16);
        pkgLabel.setTextColor(Miuix.textMain(this));
        pkgRow.addView(pkgLabel);
        TextView pkgHint = new TextView(this);
        pkgHint.setText("关闭上一项后生效，多个包名用逗号分隔");
        pkgHint.setTextSize(13);
        pkgHint.setTextColor(Miuix.textSub(this));
        pkgHint.setPadding(0, Miuix.dp(this, 2), 0, Miuix.dp(this, 8));
        pkgRow.addView(pkgHint);
        final EditText editPkgs = Miuix.edit(this,
                savedInstanceState != null
                        ? savedInstanceState.getString("clockPackages",
                                uiPrefs.getString("clock_pkgs", Config.DEFAULT_CLOCK_PKGS))
                        : uiPrefs.getString("clock_pkgs", Config.DEFAULT_CLOCK_PKGS));
        clockPackagesInput = editPkgs;
        pkgRow.addView(editPkgs);
        cardAlarm.addView(pkgRow);

        /* ---------- 勿扰权限 ---------- */
        settingsRoot.addView(Miuix.sectionTitle(this, "勿扰权限"));
        LinearLayout cardPerm = Miuix.card(this);
        settingsRoot.addView(cardPerm);

        final boolean[] vRoot = {draftValues.getBoolean("root_fallback", uiPrefs.getBoolean("root_fallback", true))};
        cardPerm.addView(Miuix.switchRow(this, "Root 兜底",
                "未获授权时通过 Root 命令写入勿扰状态",
                vRoot[0], new Miuix.SwitchRowListener() {
                    public void onChanged(boolean checked) {
                        vRoot[0] = checked;
                        draftValues.putBoolean("root_fallback", checked);
                    }
                }));

        Button btnGrant = Miuix.button(this, "授权勿扰访问");
        Button btnTest = Miuix.button(this, "测试开关");
        cardPerm.addView(Miuix.buttonPair(this, btnGrant, btnTest));

        /* ---------- 状态 ---------- */
        settingsRoot.addView(Miuix.sectionTitle(this, "状态"));
        LinearLayout cardStat = Miuix.card(this);
        settingsRoot.addView(cardStat);

        status = new TextView(this);
        status.setTextSize(12);
        status.setTypeface(Typeface.MONOSPACE);
        status.setTextColor(Miuix.textMain(this));
        status.setText("暂无数据。模块初次使用请先「保存并生效」，再重启 OPPO 健康。");
        int sh = Miuix.dp(this, 16);
        status.setPadding(sh, Miuix.dp(this, 14), sh, Miuix.dp(this, 14));
        cardStat.addView(status);

        Button btnDiag = Miuix.button(this, "运行状态");
        LinearLayout diagWrap = new LinearLayout(this);
        diagWrap.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 4),
                Miuix.dp(this, 16), Miuix.dp(this, 12));
        diagWrap.addView(btnDiag, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        cardStat.addView(diagWrap);

        /* ---------- 维护 ---------- */
        settingsRoot.addView(Miuix.sectionTitle(this, "维护"));
        LinearLayout cardTool = Miuix.card(this);
        settingsRoot.addView(cardTool);

        cardTool.addView(Miuix.noteRow(this,
                "模块未生效时，按顺序尝试以下操作。"));

        Button btnLsp = Miuix.button(this, "检查作用域");
        Button btnLogs = Miuix.button(this, "完整日志");
        cardTool.addView(Miuix.buttonPair(this, btnLsp, btnLogs));

        Button btnDb = Miuix.button(this, "查询作用域数据库");
        LinearLayout dbWrap = new LinearLayout(this);
        dbWrap.setPadding(Miuix.dp(this, 16), Miuix.dp(this, 4),
                Miuix.dp(this, 16), Miuix.dp(this, 12));
        dbWrap.addView(btnDb, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        cardTool.addView(dbWrap);

        /* ---------- 事件 ---------- */
        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                autoGrantAndCheck();
            }
        });

        btnTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAsync("cmd notification set_dnd priority && sleep 3 && cmd notification set_dnd off",
                        "勿扰应先开启 3 秒再自动关闭");
            }
        });

        btnDiag.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDiag();
            }
        });

        btnLsp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAsync("echo '== db 注册状态(出现次数) =='; "
                        + "grep -ahoE '(" + Config.MODULE_PKG + "|com.heytap.health)' /data/adb/lspd/config/modules_config.db /data/adb/lspd/config/modules_config.db-wal 2>/dev/null | sort | uniq -c; "
                        + "echo '== modules.log 中模块记录 =='; "
                        + "grep -ai ohealth /data/adb/lspd/log/modules_*.log 2>/dev/null | tail -20; "
                        + "echo '== verbose.log 中模块记录 =='; "
                        + "grep -ai ohealth /data/adb/lspd/log/verbose_*.log 2>/dev/null | tail -20; "
                        + "true",
                        "出现 " + Config.MODULE_PKG + " 即已注册，日志含加载结果");
            }
        });

        btnDb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                queryLspDb();
            }
        });

        btnLogs.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runAsync("echo '== modules.log 最后60行 =='; tail -60 /data/adb/lspd/log/modules_*.log 2>/dev/null; true",
                        "框架模块日志，可复制反馈");
            }
        });

        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String rawTh = lowBatInput.getText().toString().trim();
                int thVal = Config.DEFAULT_WATCH_LOW_BATTERY_THRESHOLD;
                if (!rawTh.isEmpty()) {
                    try {
                        thVal = Integer.parseInt(rawTh);
                    } catch (NumberFormatException ignored) {
                    }
                }
                thVal = Config.clampWatchLowBatteryThreshold(thVal);
                vWatchLowBatteryThreshold[0] = thVal;
                if (!String.valueOf(thVal).equals(rawTh)) {
                    lowBatInput.setText(String.valueOf(thVal));
                }
                saveConfigToHealth(vEnabled[0], vDnd[0], alarmSwitch.isChecked(),
                        vAny[0], vRoot[0], editPkgs.getText().toString().trim(), vFocus[0],
                        vNativeSeedling[0], vCamera[0], vBattery[0], vMusic[0], vAudioBridge[0], vAudioPreferPhone[0],
                        vWatchCard[0], vWatchLowBattery[0], thVal,
                        vHourlyCharts[0], vAutoSnore[0]);
            }
        });
        if (savedInstanceState != null && savedInstanceState.getBoolean("settingsPage", false)) {
            showSettingsPage(true);
        }
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return view;
    }

    private TextView icon(String symbol) {
        TextView icon = label(symbol, 21, Miuix.textMain(this), false);
        icon.setGravity(Gravity.CENTER);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Miuix.dark(this) ? 0xFF303030 : 0xFFF2F2EF);
        background.setCornerRadius(Miuix.dp(this, 12));
        icon.setBackground(background);
        icon.setLayoutParams(new LinearLayout.LayoutParams(Miuix.dp(this, 38), Miuix.dp(this, 38)));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }

    private View homeSwitchRow(String symbol, String title, String subtitle, boolean checked,
                               Miuix.SwitchRowListener listener) {
        LinearLayout row = (LinearLayout) Miuix.switchRow(this, title, subtitle, checked, listener);
        row.setMinimumHeight(Miuix.dp(this, 76));
        LinearLayout texts = (LinearLayout) row.getChildAt(0);
        TextView titleView = (TextView) texts.getChildAt(0);
        titleView.setTextSize(14);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        ((TextView) texts.getChildAt(1)).setTextSize(11);
        LinearLayout.LayoutParams textParams = (LinearLayout.LayoutParams) texts.getLayoutParams();
        textParams.leftMargin = Miuix.dp(this, 13);
        row.addView(icon(symbol), 0);
        return row;
    }

    private void showSettingsPage(boolean show) {
        homePage.setVisibility(show ? View.GONE : View.VISIBLE);
        settingsPage.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            settingsPage.scrollTo(0, 0);
        }
    }

    @Override
    public void onBackPressed() {
        if (settingsPage != null && settingsPage.getVisibility() == View.VISIBLE) {
            showSettingsPage(false);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("settingsPage", settingsPage.getVisibility() == View.VISIBLE);
        outState.putBundle("draftValues", new Bundle(draftValues));
        outState.putBoolean("alarmChecked", alarmSwitch.isChecked());
        outState.putBoolean("alarmEdited", alarmEdited);
        outState.putInt("alarmEditRevision", alarmEditRevision);
        outState.putString("clockPackages", clockPackagesInput.getText().toString());
    }

    /* ---------------- 配置: root 写入目标 App prefs ---------------- */

    @Override
    protected void onResume() {
        super.onResume();
        int revision = alarmEditRevision;
        new Thread(new Runnable() {
            @Override
            public void run() {
                SuShell.Result result = SuShell.exec(
                        "if [ -f '" + Config.ALARM_SYNC_FILE + "' ]; then cat '" + Config.ALARM_SYNC_FILE
                        + "'; elif [ -f '" + HEALTH_CFG_XML + "' ]; then cat '" + HEALTH_CFG_XML
                        + "'; else exit 1; fi", 5L);
                Boolean enabled = result.success ? Config.readAlarmSetting(result.output) : null;
                if (enabled != null) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isDestroyed() && !alarmEdited && alarmEditRevision == revision) {
                                alarmSwitch.setCheckedImmediate(enabled);
                                uiPrefs.edit().putBoolean("alarm_sync", enabled).apply();
                            }
                        }
                    });
                }
            }
        }).start();
    }

    private void saveConfigToHealth(boolean enabled, boolean dnd, boolean alarm,
                                    boolean anyPkg, boolean root, String pkgs, boolean fluidSync,
                                    boolean nativeSeedling, boolean camera, boolean battery, boolean music,
                                    boolean audioBridge, boolean audioPreferPhone,
                                    boolean watchCard, boolean watchLowBattery, int watchLowBatteryThreshold,
                                    boolean hourlyCharts, boolean autoSnore) {
        boolean updateAlarm = alarmEdited;
        int revision = ++alarmEditRevision;
        // 目标 prefs XML（SharedPreferences 格式）
        StringBuilder x = new StringBuilder();
        x.append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n");
        x.append("    <boolean name=\"enabled\" value=\"").append(enabled).append("\" />\n");
        x.append("    <boolean name=\"dnd_sync\" value=\"").append(dnd).append("\" />\n");
        x.append("    <boolean name=\"alarm_sync\" value=\"").append(alarm).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.FLUID_SYNC_KEY).append("\" value=\"").append(fluidSync).append("\" />\n");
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
        x.append("    <int name=\"").append(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY).append("\" value=\"").append(Config.clampWatchLowBatteryThreshold(watchLowBatteryThreshold)).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.HOURLY_CHARTS_KEY).append("\" value=\"").append(hourlyCharts).append("\" />\n");
        x.append("    <boolean name=\"").append(Config.AUTO_SNORE_KEY).append("\" value=\"").append(autoSnore).append("\" />\n");
        x.append("    <boolean name=\"any_package\" value=\"").append(anyPkg).append("\" />\n");
        x.append("    <boolean name=\"root_fallback\" value=\"").append(root).append("\" />\n");
        x.append("    <string name=\"brand_mode\">auto</string>\n");
        x.append("    <string name=\"clock_pkgs\">").append(pkgs.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")).append("</string>\n");
        x.append("</map>\n");
        final String xml = x.toString();

        post("正在写入配置 …");
        CONFIG_WRITER.execute(new Runnable() {
            @Override
            public void run() {
                String generation = uiPrefs.getString("battery_generation", "0");
                if (uiPrefs.getBoolean(Config.BATTERY_KEY, true) != battery
                        || uiPrefs.getBoolean("enabled", true) != enabled) {
                    generation = java.util.UUID.randomUUID().toString();
                }
                String savedXml = xml.replace("BATTERY_GENERATION", generation);
                if (!updateAlarm) {
                    SuShell.Result current = SuShell.exec(
                            "if [ -f '" + Config.ALARM_SYNC_FILE + "' ]; then cat '" + Config.ALARM_SYNC_FILE
                            + "'; elif [ -f '" + HEALTH_CFG_XML + "' ]; then cat '" + HEALTH_CFG_XML
                            + "'; else printf '%s' '" + (alarm ? "1" : "0") + "'; fi", 5L);
                    if (!current.success) {
                        post("无法读取闹钟设置，请确认已 Root：\n" + current.output);
                        return;
                    }
                    Boolean actualAlarm = Config.readAlarmSetting(current.output);
                    if (actualAlarm == null) {
                        post("无法读取闹钟设置，请重试");
                        return;
                    }
                    savedXml = savedXml.replace("name=\"alarm_sync\" value=\"" + alarm + "\"",
                            "name=\"alarm_sync\" value=\"" + actualAlarm + "\"");
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (!isDestroyed() && !alarmEdited && alarmEditRevision == revision) {
                                alarmSwitch.setCheckedImmediate(actualAlarm);
                                uiPrefs.edit().putBoolean("alarm_sync", actualAlarm).apply();
                            }
                        }
                    });
                }
                // ① 写入文件 + 修权限(heredoc 结束符必须独立成行)
                String script =
                        "set -e\n"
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
                    post("写入失败，请确认已 Root：\n" + r.output);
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
                        post("闹钟同步设置写入失败：\n" + r.output);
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
                boolean audioChanged = !cameraPrefs.contains("audio_prefer_phone_enabled")
                        || cameraPrefs.getBoolean("audio_bridge_enabled", true) != audioBridgeEnabled
                        || cameraPrefs.getBoolean("audio_prefer_phone_enabled", true) != effectiveAudioPreferPhone;
                boolean watchCardChanged = cameraPrefs.getBoolean("watch_card_enabled", true) != watchCardEnabled;

                // 首选 Xposed 远端 SharedPreferences：hooked 进程只读该分组，不需要 Provider、不依赖 root，
                // 也避开了自定义 authority 在目标进程解析不到（Unknown authority）的问题。
                boolean remoteWritten = RemoteSettings.writeFlags(
                        cameraEnabled, fluidEnabled, audioBridgeEnabled, effectiveAudioPreferPhone,
                        watchCardEnabled, enabled && nativeSeedling);

                boolean cameraStopped = !cameraChanged
                        || SuShell.exec("am force-stop com.android.camera", 20L).success;
                boolean mapsStopped = (!fluidChanged && !nativeChanged) || SuShell.exec(
                        "am force-stop com.autonavi.minimap"
                                + (fluidChanged ? " && am force-stop com.baidu.BaiduMap" : ""), 20L).success;
                boolean audioStopped = !audioChanged || SuShell.exec(
                        "am force-stop com.android.incallui && (pkill -x com.android.incallui 2>/dev/null || true)",
                        20L).success;
                boolean milinkStopped = !watchCardChanged || SuShell.exec(
                        "am force-stop com.milink.service && (pkill -x com.milink.service 2>/dev/null || true)",
                        20L).success;

                // 无论远端是否可用都同步本地镜像，供界面回显；
                // 但只有当对应宿主强停成功（或无需强停）时才更新 cameraPrefs，
                // 避免某次强停失败后下次保存误判为“未变化”而跳过重试。
                SharedPreferences.Editor camEditor = cameraPrefs.edit();
                if (cameraStopped) {
                    camEditor.putBoolean("enabled", cameraEnabled);
                }
                if (mapsStopped) {
                    camEditor.putBoolean("fluid_enabled", fluidEnabled);
                    camEditor.putBoolean("native_seedling_enabled", enabled && nativeSeedling);
                }
                if (audioStopped) {
                    camEditor.putBoolean("audio_bridge_enabled", audioBridgeEnabled);
                    camEditor.putBoolean("audio_prefer_phone_enabled", effectiveAudioPreferPhone);
                }
                if (milinkStopped) {
                    camEditor.putBoolean("watch_card_enabled", watchCardEnabled);
                }
                camEditor.apply();

                uiPrefs.edit().putBoolean("enabled", enabled).putBoolean("dnd_sync", dnd)
                        .putBoolean(Config.FLUID_SYNC_KEY, fluidSync)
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
                        .putInt(Config.WATCH_LOW_BATTERY_THRESHOLD_KEY, Config.clampWatchLowBatteryThreshold(watchLowBatteryThreshold))
                        .putBoolean(Config.HOURLY_CHARTS_KEY, hourlyCharts)
                        .putBoolean(Config.AUTO_SNORE_KEY, autoSnore)
                        .putBoolean("any_package", anyPkg).putBoolean("root_fallback", root)
                        .putString("clock_pkgs", pkgs).commit();
                dev.ohealth.bridge.miums.VirtualUmsProvider.setEnabled(
                        getApplicationContext(), enabled && nativeSeedling);
                clearModuleCache();
                String msg = (!cameraStopped || !mapsStopped || !audioStopped || !milinkStopped)
                        ? "配置已保存并清除缓存，请到系统设置中重启相关应用及 OPPO 健康后生效"
                        : "配置已保存并清除缓存，请到系统设置中重启 OPPO 健康后生效";
                if (!remoteWritten) {
                    msg += "\n注意：远端设置不可用，跨进程功能将按默认（启用）运行";
                }
                post(msg);
            }
        });
    }

    /* ---------------- 诊断: root 回读目标侧 ---------------- */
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
                        android.content.Intent launch = getPackageManager().getLaunchIntentForPackage(HEALTH_PKG);
                        if (launch != null) {
                            launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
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
            java.io.File filesDir = getFilesDir();
            if (filesDir != null) {
                java.io.File[] entries = filesDir.listFiles();
                if (entries != null) {
                    for (java.io.File entry : entries) {
                        if (entry != null && entry.getName().startsWith("mc.db")) {
                            entry.delete();
                        }
                    }
                }
            }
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

    private static void deleteChildren(java.io.File dir) {
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        java.io.File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (java.io.File child : children) {
            if (child == null) {
                continue;
            }
            if (child.isDirectory()) {
                deleteChildren(child);
            }
            child.delete();
        }
    }

    private void queryLspDb() {
        post("正在读取 LSPosed 配置库 …");
        final String dst = getFilesDir().getAbsolutePath() + "/mc.db";
        new Thread(new Runnable() {
            @Override
            public void run() {
                SuShell.exec("rm -f " + dst + " " + dst + "-wal " + dst + "-shm"
                        + " && cp /data/adb/lspd/config/modules_config.db " + dst
                        + " && cp /data/adb/lspd/config/modules_config.db-wal " + dst + "-wal 2>/dev/null"
                        + " ; chown $(stat -c %u /data/data/" + Config.MODULE_PKG
                        + "):$(stat -c %g /data/data/" + Config.MODULE_PKG + ") "
                        + dst + " " + dst + "-wal 2>/dev/null ; chmod 600 " + dst + " ; true");
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        dumpDb(dst);
                    }
                });
            }
        }).start();
    }

    private void showDiag() {
        post("正在读取运行状态 …");
        new Thread(new Runnable() {
            @Override
            public void run() {
                SuShell.Result r = SuShell.exec("cat " + HEALTH_DIAG_XML);
                final String out = (r.success && r.output != null && r.output.contains("module_state"))
                        ? r.output.replace("><", ">" + (char) 10 + "<")
                        : null;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (out == null) {
                            status.setText("暂无数据：模块尚未写入状态。\n请先「保存并生效」，再重启 OPPO 健康。");
                        } else {
                            status.setText("—— 状态原文 ——" + (char) 10 + out);
                        }
                    }
                });
            }
        }).start();
    }

    private void dumpDb(String path) {
        StringBuilder sb = new StringBuilder();
        try {
            SQLiteDatabase d = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE);
            sb.append("== modules（已识别模块）==\012");
            appendRows(sb, d, "SELECT module_pkg_name, apk_path FROM modules");
            sb.append("\012== modules_state（启用状态，1=开）==\012");
            appendRows(sb, d, "SELECT module_pkg_name, user_id, enabled, scope_request_blocked FROM modules_state");
            sb.append("\012== scope（作用域，应含 com.heytap.health）==\012");
            appendRows(sb, d, "SELECT module_pkg_name, app_pkg_name, user_id FROM scope");
            d.close();
        } catch (Throwable t) {
            sb.append("数据库打开失败: ").append(t);
        }
        final String out = sb.toString();
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                status.setText(out);
            }
        });
    }

    private void appendRows(StringBuilder sb, SQLiteDatabase d, String sql) {
        try {
            Cursor c = d.rawQuery(sql, null);
            while (c.moveToNext()) {
                StringBuilder row = new StringBuilder();
                for (int i = 0; i < c.getColumnCount(); i++) {
                    if (i > 0) {
                        row.append(" | ");
                    }
                    row.append(c.getString(i));
                }
                sb.append(row).append('\012');
            }
            c.close();
        } catch (Throwable t) {
            sb.append("query failed: ").append(t);
        }
    }

    private void autoGrantAndCheck() {
        post("正在授权勿扰访问 …");
        new Thread(new Runnable() {
            @Override
            public void run() {
                SuShell.Result r1 = SuShell.exec("cmd notification allow_dnd " + HEALTH_PKG);
                if (!r1.success) {
                    post("授权失败（Root 不可用或被系统拒绝）\n" + r1.output
                            + "\n可开启 Root 兜底开关使用备用通道。");
                    return;
                }
                post("授权命令已下发，正在重启 OPPO 健康以刷新状态 …");
                SuShell.exec("am force-stop " + HEALTH_PKG);
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException ignored) {
                }
                launchHealth();
                pollPolicyAccess(15);
            }
        }).start();
    }

    private void pollPolicyAccess(final int waitSeconds) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                long deadline = System.currentTimeMillis() + waitSeconds * 1000L;
                String access = null;
                while (System.currentTimeMillis() < deadline) {
                    SuShell.Result r = SuShell.exec("cat " + HEALTH_DIAG_XML);
                    if (r.success && r.output != null && r.output.contains("policy_access")) {
                        access = extractAttr(r.output, "policy_access");
                        if (access != null) {
                            break;
                        }
                    }
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException ignored) {
                    }
                }
                if ("true".equals(access)) {
                    post("勿扰访问权限已授权。");
                } else {
                    post("授权状态: " + (access == null ? "未读取到（OPPO 健康未上报）" : access)
                            + "\n开启 Root 兜底开关即可正常使用勿扰写入。");
                }
            }
        }).start();
    }

    private void runAsync(String cmd, String note) {
        status.setText("执行中: " + cmd.substring(0, Math.min(50, cmd.length())) + "…");
        final String c = cmd;
        final String n = note;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final SuShell.Result r = SuShell.exec(c);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        status.setText((r.success ? "完成" : "失败") + "\n" + n + "\n----\n" + r.output);
                    }
                });
            }
        }).start();
    }

    private void post(final String s) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                status.setText(s);
                saveFeedback.setText(s);
            }
        });
    }

    /* ---------------- 工具 ---------------- */

    private static String extractAttr(String xml, String name) {
        int i = xml.indexOf("name=\"" + name + "\"");
        if (i < 0) {
            return null;
        }
        int v = xml.indexOf("value=\"", i);
        if (v < 0) {
            return null;
        }
        int e = xml.indexOf('"', v + 7);
        return e > 0 ? xml.substring(v + 7, e) : null;
    }
}
