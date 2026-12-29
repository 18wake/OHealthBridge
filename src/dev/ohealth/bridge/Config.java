package dev.ohealth.bridge;

import android.system.ErrnoException;
import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 模块配置(API 101/102: 模块无自有 Context)。
 * UI 通过 root 把配置写到目标 App 私有 prefs 文件 ohealth_bridge_cfg.xml,
 * hook 侧(同 uid)用 java.io 直读; 读不到时全部走默认值(全开)。
 */
public class Config {

    public static final String MODULE_PKG = "dev.ohealth.bridge";
    public static final String TARGET_PKG = HookEntry.TARGET_PKG;
    public static final String CFG_FILE =
            "/data/data/" + TARGET_PKG + "/shared_prefs/ohealth_bridge_cfg.xml";
    public static final String ALARM_SYNC_FILE =
            "/data/data/" + TARGET_PKG + "/shared_prefs/ohealth_bridge_alarm_sync";
    public static final String DEFAULT_CLOCK_PKGS =
            "com.android.deskclock,com.hihonor.deskclock,com.google.android.deskclock,com.sec.android.app.clockpackage";

    public static final String AMAP_FLUID_KEY = "amap_compat_card_sync";
    public static final String FOCUS_FLUID_KEY = "focus_fluid_sync";
    public static final String FLUID_SYNC_KEY = "fluid_sync";
    /** 按应用切换到 MiUMS 兼容卡片（逗号分隔的 appId 或 serviceId，空字符串表示全部使用官方原生卡）。 */
    public static final String FLUID_COMPAT_APPS_KEY = "fluid_compat_apps";
    /** 非小米系统：开启后从 MiUMS Feed Protocol v1 数据提供端获取流体云通知（默认关闭）。 */
    public static final String NON_XIAOMI_OS_KEY = "non_xiaomi_os";
    /** 实验：由 OHealthBridge 在健康进程内模拟 UMS 环境，运行原生 Seedling 引擎。 */
    public static final String NATIVE_SEEDLING_KEY = "native_seedling";
    public static final String CAMERA_KEY = "camera_sync";
    public static final String BATTERY_KEY = "battery_reminder";
    public static final String MUSIC_KEY = "music_control";
    public static final String AUDIO_BRIDGE_KEY = "audio_bridge";
    public static final String AUDIO_PREFER_PHONE_KEY = "audio_prefer_phone";
    public static final String WATCH_CARD_KEY = "watch_card";
    public static final String WATCH_LOW_BATTERY_KEY = "watch_low_battery";
    public static final String WATCH_LOW_BATTERY_THRESHOLD_KEY = "watch_low_battery_threshold";
    public static final int DEFAULT_WATCH_LOW_BATTERY_THRESHOLD = 20;
    public static final String HOURLY_CHARTS_KEY = "hourly_charts";
    public static final String AUTO_SNORE_KEY = "auto_snore_on_sleep";

    public final boolean enabled;
    public final boolean dndSync;
    public final boolean alarmSync;
    public final boolean fluidSync;
    public final java.util.Set<String> fluidCompatApps;
    public final boolean nonXiaomiOs;
    public final boolean nativeSeedling;
    public final boolean cameraSync;
    public final boolean batteryReminder;
    public final String batteryGeneration;
    public final boolean musicControl;
    public final boolean audioBridge;
    public final boolean audioPreferPhone;
    public final boolean watchCard;
    public final boolean watchLowBattery;
    public final int watchLowBatteryThreshold;
    /** 仅放行图表 UI 调用点的分时图，默认关闭 */
    public final boolean hourlyCharts;
    /** 手表开启睡眠模式后自动启动手机鼾声监测，默认关闭 */
    public final boolean autoSnoreOnSleep;
    /** true: 只按 notification.category==alarm 识别, 不校验包名(最通用) */
    public final boolean anyPackage;
    /** 勿扰写权限未授予时, 用 root 执行 cmd notification set_dnd 兜底 */
    public final boolean rootFallback;
    /** true: 严格区分"即将响铃提醒"与"真正响铃"(默认开); 特殊 ROM 可置 false 退回宽松匹配 */
    public final boolean strictRinging;
    /** true: 在 :transport 等非主进程也安装 DND 类 Hook (默认 false, 仅主进程) */
    public final boolean dndAllProcesses;
    /** 响铃通知来源包名白名单(anyPackage=false 时生效), 逗号分隔 */
    public final java.util.List<String> clockPackages;
    /** auto: 非OPPO系自动启用; force: 任何设备强制启用 */
    public final String brandMode;

    private static volatile Config instance;

    private Config(boolean enabled, boolean dnd, boolean alarm, boolean anyPkg, boolean root,
                   boolean strict, boolean dndAllProc, String mode, java.util.List<String> pkgs,
                   boolean fluidSync, boolean nativeSeedling, boolean cameraSync,
                   boolean batteryReminder, boolean musicControl, String batteryGeneration,
                   boolean audioBridge, boolean audioPreferPhone, boolean watchCard,
                   boolean watchLowBattery, int watchLowBatteryThreshold,
                   boolean hourlyCharts, boolean autoSnoreOnSleep,
                   java.util.Set<String> fluidCompatApps, boolean nonXiaomiOs) {
        this.enabled = enabled;
        this.dndSync = dnd;
        this.alarmSync = alarm;
        this.fluidSync = fluidSync;
        this.fluidCompatApps = fluidCompatApps == null
                ? java.util.Collections.<String>emptySet()
                : java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<String>(fluidCompatApps));
        this.nonXiaomiOs = nonXiaomiOs;
        this.nativeSeedling = nativeSeedling;
        this.cameraSync = cameraSync;
        this.batteryReminder = batteryReminder;
        this.batteryGeneration = batteryGeneration;
        this.musicControl = musicControl;
        this.audioBridge = audioBridge;
        this.audioPreferPhone = audioPreferPhone;
        this.watchCard = watchCard;
        this.watchLowBattery = watchLowBattery;
        this.watchLowBatteryThreshold = clampWatchLowBatteryThreshold(watchLowBatteryThreshold);
        this.hourlyCharts = hourlyCharts;
        this.autoSnoreOnSleep = autoSnoreOnSleep;
        this.anyPackage = anyPkg;
        this.rootFallback = root;
        this.strictRinging = strict;
        this.dndAllProcesses = dndAllProc;
        this.brandMode = mode;
        this.clockPackages = pkgs;
    }

    public static boolean defaultAmapFluidSync() {
        return "xiaomi".equalsIgnoreCase(android.os.Build.MANUFACTURER);
    }

    public static int clampWatchLowBatteryThreshold(int value) {
        if (value < 1) return 1;
        if (value > 100) return 100;
        return value;
    }

    private static java.util.List<String> parsePkgs(String csv) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (csv != null) {
            for (String s : csv.split(",")) {
                s = s.trim();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    public static Config get() {
        Config c = instance;
        if (c == null) {
            synchronized (Config.class) {
                c = instance;
                if (c == null) {
                    instance = c = load();
                }
            }
        }
        return c;
    }

    public static boolean isAlarmSyncEnabled() {
        try (FileInputStream in = new FileInputStream(ALARM_SYNC_FILE)) {
            int value = in.read();
            if (value == '1' || value == '0') {
                return value == '1';
            }
        } catch (IOException ignored) {
            // 旧版配置在用户首次切换前仍然生效。
        }
        return get().alarmSync;
    }

    public static Boolean readAlarmSetting(String contents) {
        String text = contents.trim();
        if ("1".equals(text) || "0".equals(text)) {
            return "1".equals(text);
        }
        if (text.startsWith("<?xml") || text.startsWith("<map")) {
            return parseBool(text, "alarm_sync", true);
        }
        return null;
    }

    public static void setAlarmSyncEnabled(boolean enabled) throws IOException {
        File destination = new File(ALARM_SYNC_FILE);
        Path directory = destination.getParentFile().toPath();
        Files.createDirectories(directory);
        Path pending = Files.createTempFile(directory, "ohealth-alarm-", ".tmp");
        try {
            Files.write(pending, new byte[]{(byte) (enabled ? '1' : '0')});
            Os.rename(pending.toString(), destination.getPath());
        } catch (ErrnoException e) {
            throw new IOException(e);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static Config load() {
        boolean enabled = true, dnd = true, alarm = true, anyPkg = true, root = true,
                strict = true, dndAllProc = false;
        boolean fluidSync = defaultAmapFluidSync();
        boolean nativeSeedling = false;
        boolean cameraSync = true, batteryReminder = true, musicControl = true,
                audioBridge = true, audioPreferPhone = true, watchCard = true;
        boolean watchLowBattery = false;
        int watchLowBatteryThreshold = DEFAULT_WATCH_LOW_BATTERY_THRESHOLD;
        boolean hourlyCharts = false;
        boolean autoSnoreOnSleep = false;
        String batteryGeneration = "0";
        String fluidCompatAppsCsv = "";
        boolean nonXiaomiOs = false;
        String mode = "auto", pkgs = DEFAULT_CLOCK_PKGS;

        // 目标 App 私有 prefs 文件(UI root 写入并 chown; hook 侧同 uid 直读)
        try {
            File f = new File(CFG_FILE);
            if (f.canRead()) {
                StringBuilder sb = new StringBuilder();
                BufferedReader r = new BufferedReader(new FileReader(f));
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                r.close();
                String xml = sb.toString();
                enabled = parseBool(xml, "enabled", enabled);
                dnd = parseBool(xml, "dnd_sync", dnd);
                alarm = parseBool(xml, "alarm_sync", alarm);
                fluidSync = readFluidSync(xml, fluidSync);
                fluidCompatAppsCsv = parseString(xml, FLUID_COMPAT_APPS_KEY, "");
                nonXiaomiOs = parseBool(xml, NON_XIAOMI_OS_KEY, false);
                nativeSeedling = parseBool(xml, NATIVE_SEEDLING_KEY, false);
                cameraSync = parseBool(xml, CAMERA_KEY, true);
                batteryReminder = parseBool(xml, BATTERY_KEY, true);
                batteryGeneration = parseString(xml, "battery_generation", "0");
                musicControl = parseBool(xml, MUSIC_KEY, true);
                audioBridge = parseBool(xml, AUDIO_BRIDGE_KEY, true);
                audioPreferPhone = audioBridge && parseBool(xml, AUDIO_PREFER_PHONE_KEY, true);
                watchCard = parseBool(xml, WATCH_CARD_KEY, true);
                watchLowBattery = parseBool(xml, WATCH_LOW_BATTERY_KEY, false);
                watchLowBatteryThreshold = clampWatchLowBatteryThreshold(
                        parseInt(xml, WATCH_LOW_BATTERY_THRESHOLD_KEY, DEFAULT_WATCH_LOW_BATTERY_THRESHOLD));
                hourlyCharts = parseBool(xml, HOURLY_CHARTS_KEY, false);
                autoSnoreOnSleep = parseBool(xml, AUTO_SNORE_KEY, false);
                anyPkg = parseBool(xml, "any_package", anyPkg);
                root = parseBool(xml, "root_fallback", root);
                strict = parseBool(xml, "strict_ringing", strict);
                dndAllProc = parseBool(xml, "dnd_all_processes", dndAllProc);
                mode = parseString(xml, "brand_mode", mode);
                pkgs = parseString(xml, "clock_pkgs", pkgs);
            }
        } catch (Throwable ignored) {
        }

        return new Config(enabled, dnd, alarm, anyPkg, root, strict, dndAllProc,
                mode, parsePkgs(pkgs), fluidSync, fluidSync, cameraSync,
                batteryReminder, musicControl, batteryGeneration, audioBridge, audioPreferPhone, watchCard,
                watchLowBattery, watchLowBatteryThreshold, hourlyCharts, autoSnoreOnSleep,
                parseCsvSet(fluidCompatAppsCsv), nonXiaomiOs);
    }

    public static java.util.Set<String> parseCsvSet(String csv) {
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        if (csv != null) {
            for (String s : csv.split(",")) {
                String trimmed = s.trim();
                if (!trimmed.isEmpty()) {
                    out.add(trimmed);
                }
            }
        }
        return out;
    }

    public static String joinCsvSet(java.util.Collection<String> items) {
        if (items == null || items.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (item == null) continue;
            String trimmed = item.trim();
            if (trimmed.isEmpty()) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(trimmed);
        }
        return sb.toString();
    }

    static boolean readFluidSync(String xml, boolean amapDefault) {
        boolean amapEnabled = parseBool(xml, AMAP_FLUID_KEY, amapDefault);
        boolean focusEnabled = parseBool(xml, FOCUS_FLUID_KEY, false);
        return parseBool(xml, FLUID_SYNC_KEY, amapEnabled || focusEnabled);
    }

    /** SharedPreferences XML: boolean/int 用 value="..", string 用元素文本 */
    private static boolean parseBool(String xml, String name, boolean def) {
        String v = attrValue(xml, name, "value");
        if (v == null) {
            v = elementText(xml, name);
        }
        return v == null ? def : Boolean.parseBoolean(v);
    }

    private static int parseInt(String xml, String name, int def) {
        String v = attrValue(xml, name, "value");
        if (v == null) {
            v = elementText(xml, name);
        }
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static String parseString(String xml, String name, String def) {
        String v = elementText(xml, name);
        if (v == null) {
            v = attrValue(xml, name, "value");
        }
        return v == null ? def : v;
    }

    private static String attrValue(String xml, String name, String attr) {
        int i = xml.indexOf("name=\"" + name + "\"");
        if (i < 0) {
            return null;
        }
        int v = xml.indexOf(attr + "=\"", i);
        if (v < 0) {
            return null;
        }
        int s = v + attr.length() + 2;
        int e = xml.indexOf('"', s);
        return e > 0 ? xml.substring(s, e) : null;
    }

    private static String elementText(String xml, String name) {
        int i = xml.indexOf("name=\"" + name + "\"");
        if (i < 0) {
            return null;
        }
        int gt = xml.indexOf('>', i);
        int lt = xml.indexOf("</string>", gt);
        if (gt > 0 && lt > gt) {
            return xml.substring(gt + 1, lt);
        }
        return null;
    }

    /** 供 hook 侧在 package load 时刷新 */
    public static void reload() {
        instance = load();
    }
}
