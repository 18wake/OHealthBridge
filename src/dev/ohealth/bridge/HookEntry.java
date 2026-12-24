package dev.ohealth.bridge;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Method;

import dev.ohealth.bridge.alarm.AlarmBridge;
import dev.ohealth.bridge.alarm.AlarmSettingsPage;
import dev.ohealth.bridge.audio.AudioBridgeConstants;
import dev.ohealth.bridge.audio.OppoHealthAudioHooks;
import dev.ohealth.bridge.audio.XiaomiInCallHooks;
import dev.ohealth.bridge.clock.ClockLink;
import dev.ohealth.bridge.dnd.DndBridge;
import dev.ohealth.bridge.dnd.DndSync;
import dev.ohealth.bridge.fluid.AmapFluidBridge;
import dev.ohealth.bridge.fluid.AmapRouteSource;
import dev.ohealth.bridge.fluid.BaiduTransitHook;
import dev.ohealth.bridge.fluid.FluidGates;
import dev.ohealth.bridge.util.Diag;
import dev.ohealth.bridge.watchcard.FindWatchDispatcher;
import dev.ohealth.bridge.watchcard.HeytapBattery;
import dev.ohealth.bridge.watchcard.MilinkWatchCard;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/**
 * OHealthBridge 入口(libxposed API 101/102)。
 *
 * 目标: com.heytap.health (OPPO 健康) 在非 OPPO/ColorOS 手机(小米 HyperOS 等)上
 * 启用 OPPO Watch 的 勿扰同步 与 闹钟同步。
 */
public class HookEntry extends XposedModule {

    public static final String TARGET_PKG = "com.heytap.health";
    public static final String MODULE_VERSION = "2.104.2";
    private static final String TAG = "OHealthBridge";
    private static boolean sNotified = false;
    private static boolean sInstalled = false;
    private static volatile String sProcessName;
    private static volatile boolean sDndScheduled = false;
    private static volatile boolean sDndInstalled = false;
    private static boolean sCameraInstalled = false;
    private static boolean sCameraScheduled = false;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        Xp.init(this, null);
        sProcessName = param.getProcessName();
        // 相机进程需要经远端 SharedPreferences 读取开关，这里先把模块实例交出去。
        dev.ohealth.bridge.ui.CameraSettings.attach(this);
        Xp.log(TAG, "onModuleLoaded process=" + sProcessName
                + " framework=" + getFrameworkName() + " api=" + getApiVersion());
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        dev.ohealth.bridge.sleep.SystemServerSnoreHook.install(this, param.getClassLoader());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        installCamera(param.getPackageName(), param.getClassLoader(), param.getApplicationInfo());
        installAll(param.getPackageName(), param.getClassLoader(), param.getApplicationInfo(), "ready");
    }

    private void installCamera(String pkg, ClassLoader cl, android.content.pm.ApplicationInfo appInfo) {
        if (!TARGET_PKG.equals(pkg) && !"com.android.camera".equals(pkg)) return;
        if (TARGET_PKG.equals(pkg) && (!Config.get().enabled || !Config.get().cameraSync)) return;
        if ("com.android.camera".equals(pkg)) {
            synchronized (HookEntry.class) {
                if (sCameraScheduled) return;
                sCameraScheduled = true;
            }
            Xp.hookMethod(Application.class, "attachBaseContext", new Class<?>[]{Context.class},
                    new Xp.MethodHook() {
                        @Override protected Object after(XposedInterface.Chain chain, Object result) {
                            Context context = (Context) chain.getArg(0);
                            // 读不到配置时 isEnabled 返回 true（fail-open）；
                            // 同时把 module 显式传入，保证远端 prefs 一定能取到。
                            if (dev.ohealth.bridge.ui.CameraSettings.isEnabled(HookEntry.this, context)) {
                                installCameraHooks(pkg, cl, appInfo);
                            }
                            return result;
                        }
                    });
            return;
        }
        installCameraHooks(pkg, cl, appInfo);
    }

    private void installCameraHooks(String pkg, ClassLoader cl, android.content.pm.ApplicationInfo appInfo) {
        synchronized (HookEntry.class) {
            if (sCameraInstalled) return;
            sCameraInstalled = true;
        }
        try {
            String apkPath = appInfo == null ? null : appInfo.sourceDir;
            java.io.File cacheDir = appInfo == null || appInfo.dataDir == null
                    ? null : new java.io.File(appInfo.dataDir, "cache");
            com.mioppo.watchcam.CameraEntry.install(this, pkg, cl, sProcessName, apkPath, cacheDir);
        } catch (Throwable t) {
            Xp.log(TAG, "camera hook installation failed: " + t);
        }
    }

    /** 兼容两种生命周期: 部分框架只回调 onPackageLoaded */
    @Override
    public void onPackageLoaded(io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam param) {
        installAll(param.getPackageName(), param.getDefaultClassLoader(), param.getApplicationInfo(), "loaded");
    }

    private void installAll(String pkg, ClassLoader cl, android.content.pm.ApplicationInfo appInfo, String phase) {
        try {
            if (BaiduTransitHook.BAIDU_MAP_PKG.equals(pkg) && sProcessName != null
                    && (pkg.equals(sProcessName) || sProcessName.startsWith(pkg + ":"))) {
                synchronized (HookEntry.class) {
                    if (sInstalled || !"ready".equals(phase)) {
                        return;
                    }
                    sInstalled = true;
                }
                Xp.setAppClassLoader(cl);
                installMapWhenEnabled(new Runnable() {
                    @Override public void run() { BaiduTransitHook.install(cl, HookEntry.this); }
                });
                return;
            }
            if (AmapRouteSource.AMAP_PACKAGE.equals(pkg)
                    && AmapRouteSource.AMAP_PACKAGE.equals(sProcessName)) {
                synchronized (HookEntry.class) {
                    if (sInstalled) {
                        return;
                    }
                    sInstalled = true;
                }
                Xp.setAppClassLoader(cl);
                installAmapWhenEnabled();
                return;
            }
            if (AudioBridgeConstants.PKG_XIAOMI_INCALLUI.equals(pkg)) {
                synchronized (HookEntry.class) {
                    if (sInstalled || !"ready".equals(phase)) {
                        return;
                    }
                    sInstalled = true;
                }
                Xp.setAppClassLoader(cl);
                installAudioWhenEnabled(cl);
                return;
            }
            if ("com.milink.service".equals(pkg)) {
                synchronized (HookEntry.class) {
                    if (sInstalled || !"ready".equals(phase)) {
                        return;
                    }
                    sInstalled = true;
                }
                Xp.setAppClassLoader(cl);
                installWatchCardWhenEnabled(cl, appInfo);
                return;
            }
            if (!TARGET_PKG.equals(pkg)) {
                return;
            }
            Xp.setAppClassLoader(cl);
            Config.reload();
            Targets.init(this, appInfo);
        Diag.record("module_version", MODULE_VERSION);
            Diag.record("target_gen", Targets.isNewGen() ? "NEW(6.10+)" : "OLD(6.7-6.9)");
            Diag.record("package_loaded", pkg + " phase=" + phase
                    + " @" + System.currentTimeMillis());

            if (!Config.get().enabled) {
                Diag.record("module_state", "disabled_by_config");
                return;
            }
            BrandGate gate = BrandGate.fromConfig();
            if (!gate.enabledHere()) {
                Xp.log(TAG, "device is OPPO-family (native support), module idle.");
                Diag.record("module_state", "idle_oplus_family");
                return;
            }

            synchronized (HookEntry.class) {
                if (sInstalled) {
                    return;
                }
                sInstalled = true;
            }

            hookAppAnchor();
            if (Config.get().musicControl) {
                dev.ohealth.bridge.music.MusicControl.install(this, cl, appInfo);
            }
            if (Config.get().audioBridge) {
                OppoHealthAudioHooks.install(this, cl, appInfo);
            }
            if (Config.get().watchCard || Config.get().watchLowBattery) {
                HeytapBattery.install(this, cl, appInfo, sProcessName);
                FindWatchDispatcher.install(this, cl, appInfo, sProcessName);
            }
            if (Config.get().hourlyCharts && TARGET_PKG.equals(sProcessName)) {
                dev.ohealth.bridge.chart.HourlyChartUnlock.install(this, cl, appInfo);
            }
            if (Config.get().autoSnoreOnSleep) {
                dev.ohealth.bridge.sleep.AutoSnoreOnSleep.install(this, cl, sProcessName);
            }
            Diag.record("audio_bridge_enabled", String.valueOf(Config.get().audioBridge));
            installUiGateHooks();
            // v2.14: DND 类一律延迟到 Application.onCreate 之后安装, 早期绝不触碰
            // DoNotDisturbManager / DoNotDisturbRepository (见 hookAppAnchor / onAppReady)
            boolean hasAlarmSettingsPage = Targets.isNewGen()
                    && "xiaomi".equalsIgnoreCase(Build.MANUFACTURER);
            if (hasAlarmSettingsPage || Config.isAlarmSyncEnabled()) {
                installAlarmHooks();
            }
            if (hasAlarmSettingsPage && TARGET_PKG.equals(sProcessName)) {
                AlarmSettingsPage.install();
            }
            boolean nativeSeedling = Config.get().nativeSeedling;
            if (nativeSeedling) {
                dev.ohealth.bridge.miums.VirtualUmsBootstrap.install(cl, this);
            }
            if (Config.get().fluidSync || nativeSeedling) {
                FluidGates.install(cl, this, isMainProcess());
            }
            if (Config.get().fluidSync || nativeSeedling) {
                dev.ohealth.bridge.fluid.FluidSettingsHooks.install(cl, this, isMainProcess());
            }
            if ((TARGET_PKG + ":transport").equals(sProcessName)) {
                Diag.record("fluid_sync_enabled", String.valueOf(Config.get().fluidSync));
                Diag.record("native_seedling_enabled", String.valueOf(nativeSeedling));
                if (nativeSeedling) {
                    dev.ohealth.bridge.miums.NativeSeedlingClient.install(cl, this);
                    dev.ohealth.bridge.miums.NavigationDelegate.install(cl, this);
                    dev.ohealth.bridge.fluid.BaiduSeedlingChannel.install(cl, this);
                    dev.ohealth.bridge.fluid.TravelSeedlingChannel.install(cl, this);
                    dev.ohealth.bridge.fluid.TaobaoSeedlingChannel.install(cl, this);
                    dev.ohealth.bridge.fluid.ExpressPickupChannel.install(cl, this);
                    AmapFluidBridge.installNative(cl, this);
                } else {
                    AmapFluidBridge.install(cl, this, Config.get().fluidSync);
                }
            }
            installInitHooks();
            Diag.record("module_state", "installed_all_hooks");
        } catch (Throwable t) {
            Xp.log(TAG, "installAll failed in phase " + phase, t);
            Diag.record("module_state", "installAll FAILED: " + t);
        }
    }

    private void installMapWhenEnabled(Runnable install) {
        Xp.hookMethod(Application.class, "attachBaseContext", new Class<?>[]{Context.class},
                new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain chain, Object result) {
                        Context context = (Context) chain.getArg(0);
                        if (context != null && dev.ohealth.bridge.ui.CameraSettings.isFluidEnabled(HookEntry.this, context)) {
                            install.run();
                        }
                        return result;
                    }
                });
    }

    /** 两个模式独立可用。原生取数只允许在高德主进程和用户显式启用时安装。 */
    private void installAmapWhenEnabled() {
        Xp.hookMethod(Application.class, "attachBaseContext", new Class<?>[]{Context.class},
                new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain chain, Object result) {
                        Context context = (Context) chain.getArg(0);
                        if (context == null) return result;
                        boolean nativeMode = dev.ohealth.bridge.ui.CameraSettings
                                .isNativeSeedlingEnabled(HookEntry.this, context);
                        if (nativeMode || dev.ohealth.bridge.ui.CameraSettings
                                .isFluidEnabled(HookEntry.this, context)) {
                            AmapRouteSource.install(HookEntry.this, nativeMode);
                        }
                        return result;
                    }
                });
    }

    private void installAudioWhenEnabled(final ClassLoader cl) {
        Xp.hookMethod(Application.class, "attachBaseContext", new Class<?>[]{Context.class},
                new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain chain, Object result) {
                        Context context = (Context) chain.getArg(0);
                        if (context != null && dev.ohealth.bridge.ui.CameraSettings.isAudioBridgeEnabled(HookEntry.this, context)) {
                            boolean preferPhone = dev.ohealth.bridge.ui.CameraSettings.isAudioPreferPhoneEnabled(
                                    HookEntry.this, context);
                            XiaomiInCallHooks.install(HookEntry.this, cl, preferPhone);
                        }
                        return result;
                    }
                });
    }

    private void installWatchCardWhenEnabled(final ClassLoader cl,
                                             final android.content.pm.ApplicationInfo appInfo) {
        Xp.hookMethod(Application.class, "attachBaseContext", new Class<?>[]{Context.class},
                new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain chain, Object result) {
                        Context context = (Context) chain.getArg(0);
                        if (context != null && dev.ohealth.bridge.ui.CameraSettings.isWatchCardEnabled(HookEntry.this, context)) {
                            MilinkWatchCard.install(HookEntry.this, cl, appInfo, sProcessName);
                        }
                        return result;
                    }
                });
    }

    /* ---------------- 目标 App 上下文锚点 + 注入通知 ---------------- */

    private void hookAppAnchor() {
        boolean ok = Xp.hookMethod(Application.class, "attachBaseContext",
                new Class<?>[]{Context.class}, new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        try {
                            Context c = (Context) chain.getArg(0);
                            if (c != null) {
                                Context app = c.getApplicationContext();
                                if (app == null) {
                                    app = c;
                                }
                                Diag.setTargetContext(app);
                                notifyInjected(app);
                                if (Config.get().dndSync) {
                                    DndSync.ensureObserver(app);
                                }
                                scheduleAppReady(app);
                            }
                        } catch (Throwable t) {
                            Xp.log(TAG, "anchor diag failed", t);
                        }
                        return null;
                    }
                });
        boolean okCreate = Xp.hookMethod(Application.class, "onCreate", new Class<?>[0],
                new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        try {
                            Object application = chain.getThisObject();
                            if (application instanceof Context && Config.get().dndSync) {
                                DndSync.ensureObserver((Context) application);
                                if (isMainProcess()) {
                                    DndSync.startSupportMonitoring((Context) application);
                                }
                            }
                            onAppReady();
                        } catch (Throwable t) {
                            Xp.log(TAG, "onAppReady from onCreate failed", t);
                        }
                        return result;
                    }
                });
        Diag.record("hook_anchor", (ok && okCreate) ? "installed"
                : "PARTIAL(" + ok + "," + okCreate + ")");
    }

    /** Application 子类不调 super.onCreate 时的兜底: 主 Looper 延迟 1.5s */
    private void scheduleAppReady(Context c) {
        if (sDndScheduled) {
            return;
        }
        sDndScheduled = true;
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        onAppReady();
                    } catch (Throwable t) {
                        Xp.log(TAG, "deferred onAppReady failed", t);
                    }
                }
            }, 1500L);
        } catch (Throwable t) {
            Xp.log(TAG, "scheduleAppReady failed", t);
        }
    }

    /**
     * App 全局 Context 就绪后才会走到这里 (onCreate after / 延迟兜底 / MainActivity.onResume),
     * 幂等。此时才允许加载 DND 相关类并安装 Hook。
     */
    private void onAppReady() {
        if (isMainProcess() && Config.get().batteryReminder) {
            try {
                dev.ohealth.bridge.battery.BatteryReminder.install(Targets.appContext());
            } catch (Throwable t) {
                Xp.log(TAG, "battery reminder install failed", t);
            }
        }
        if (Config.get().dndSync) {
            DndSync.ensureObserver(Targets.appContext());
            if (isMainProcess()) {
                DndSync.startSupportMonitoring(Targets.appContext());
            }
        }
        synchronized (HookEntry.class) {
            if (sDndInstalled) {
                return;
            }
            sDndInstalled = true;
        }
        DndSync.markReady();
        Diag.record("dnd_ready", "process=" + sProcessName + " @" + System.currentTimeMillis());
        if (!Config.get().dndSync) {
            return;
        }
        // 手表 DND 事件(cmd109)在 :transport 进程的 DNDMsgProcessor 里接收, 必须全进程安装
        installWatchDndHooks();
        // 手表连接握手和勿扰能力检查也可能运行在传输进程。
        boolean transport = (TARGET_PKG + ":transport").equals(sProcessName);
        if (!isMainProcess() && !transport && !Config.get().dndAllProcesses) {
            Diag.record("hook_dnd", "skip_non_main process=" + sProcessName);
            return;
        }
        try {
            installDndHooks();
            Diag.record("hook_dnd_deferred", "installed process=" + sProcessName
                    + " @" + System.currentTimeMillis());
        } catch (Throwable t) {
            Xp.log(TAG, "DND hook install failed (non-fatal)", t);
            Diag.record("hook_dnd_deferred", "FAILED: " + t);
        }
    }

    private static boolean isMainProcess() {
        String p = sProcessName;
        return p == null || TARGET_PKG.equals(p);
    }

    /**
     * v2.15 手表→手机 DND 事件入口 (orig classes15.dex 实证):
     *   com.heytap.device.data.sporthealth.receive.DNDMsgProcessor
     *     acceptMsgTypes() = MsgType.create(1, 109)
     *     onMessageReceived(String mac, MessageEvent event)
     *       → DNDProto$DoNotDisturb.parseFrom(event.getData())
     *       → DoNotDisturbManager.onDeviceDNDChanged(status==1, statusChangedTime, supportLinkage==1)
     * 该类由 ReceiveMsgManager.initTransportProcessor 注册, 运行在 :transport 进程。
     * 之前只 hook 主进程的 onDeviceDNDChanged, 所以完全没有 source=WATCH 日志。
     */
    private void installWatchDndHooks() {
        try {
            Class<?> proc = Targets.dndMsgProcessorClass();
            Class<?> evtCls = Xp.findClass(
                    "com.oplus.wearable.linkservice.sdk.common.MessageEvent");
            boolean ok = Xp.hookMethod(proc, "onMessageReceived",
                    new Class<?>[]{String.class, evtCls}, new Xp.MethodHook() {
                        @Override
                        protected Object before(XposedInterface.Chain chain) {
                            try {
                                Object evt = chain.getArg(1);
                                String mac = String.valueOf(chain.getArg(0));
                                String svc = String.valueOf(Xp.callMethod(evt, "getServiceId"));
                                String cmd = String.valueOf(Xp.callMethod(evt, "getCommandId"));
                                Object data = Xp.callMethod(evt, "getData");
                                int len = data instanceof byte[] ? ((byte[]) data).length : -1;
                                Diag.record("watch_dnd_raw", "mac=" + mac + " svc=" + svc
                                        + " cmd=" + cmd + " dataLen=" + len
                                        + " @" + System.currentTimeMillis());
                                if ("1".equals(svc) && "109".equals(cmd) && data instanceof byte[]) {
                                    Object proto = Xp.callStaticMethod(Xp.findClass(
                                            "com.heytap.health.protocol.dnd.DNDProto$DoNotDisturb"),
                                            "parseFrom", data);
                                    if (proto != null) {
                                        Object s = Xp.callMethod(proto, "getStatus");
                                        Object t = Xp.callMethod(proto, "getStatusChangedTime");
                                        Object l = Xp.callMethod(proto, "getSupportLinkage");
                                        boolean enable = s instanceof Integer && (Integer) s == 1;
                                        int time = t instanceof Integer ? (Integer) t : 0;
                                        boolean linkage = l instanceof Integer && (Integer) l == 1;
                                        DndSync.onWatchState(enable, time, linkage);
                                    }
                                }
                            } catch (Throwable t) {
                                Diag.record("watch_dnd_raw", "parse FAILED: " + t);
                            }
                            return Xp.MethodHook.PROCEED;
                        }
                    });
            Diag.record("hook_watch_dnd", ok ? "installed process=" + sProcessName
                    : "FAILED process=" + sProcessName);
        } catch (Throwable t) {
            Xp.log(TAG, "watch DND msg hook FAILED", t);
            Diag.record("hook_watch_dnd", "FAILED: " + t);
        }
    }

    private void notifyInjected(Context c) {
        if (sNotified || c == null) {
            return;
        }
        sNotified = true;
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            String ch = "ohealth_bridge";
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(ch, "OHealthBridge",
                        NotificationManager.IMPORTANCE_LOW));
                Notification n = new Notification.Builder(c, ch)
                        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                        .setContentTitle("OHealthBridge")
                        .setContentText("勿扰与闹钟同步运行中")
                        .setAutoCancel(true)
                        .build();
                nm.notify(1001, n);
            }
        } catch (Throwable t) {
            Xp.log(TAG, "notifyInjected failed", t);
        }
    }

    /* ---------------- UI 入口 / 握手伪装网关 ---------------- */

    /** 栈白名单命中判定: 可读类名用 contains, 混淆短名用精确匹配 */
    private static boolean stackHit(String[] containsList, String[] exactList) {
        StackTraceElement[] st = new Throwable().getStackTrace();
        for (StackTraceElement e : st) {
            String cn = e.getClassName();
            for (String w : containsList) {
                if (cn.contains(w)) {
                    return true;
                }
            }
            for (String w : exactList) {
                if (cn.equals(w)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 被 hook 方法 (属于 hookedCls) 的直接调用者类名 */
    private static String directCallerOf(String hookedCls) {
        StackTraceElement[] st = new Throwable().getStackTrace();
        for (int i = 0; i < st.length - 1; i++) {
            if (st[i].getClassName().equals(hookedCls)) {
                return st[i + 1].getClassName();
            }
        }
        return "";
    }

    private static final String[] LINKAGE_STACK_CONTAINS = {
            "MoreSettingItemAbility",
            "MessageEventBuild",
            "ClockMessageManager",
            "ClockOobeReceiver",
            "ClockLinkManager",
            "GlobalClockDataController",
            "InterConnSyncMainInitializer",
            "ClockSyncHandler",
            "InterAbility",
            // 闹钟/时钟/手表设置 包前缀域(闹钟设置页内部链路)
            "com.heytap.wearable.watch.clock",
            "com.heytap.health.settings.watch",
            "SleepSettingUtil",
            "DeviceSetCardItem",
            "device_settings",
            // v2.20 新版链路
            "DoNotDisturbManager",
            "com.heytap.device.sleep",
            "sleep.disturb",
            "linkage.watch",
            "moresettings",
    };
    private static final String[] LINKAGE_STACK_EXACT = {
            "mt.c", // 6.10.15 DeviceInfoRequesterData 组包
            "tt.c", // 6.11.10 DeviceInfoRequesterData 组包
    };

    private static boolean isHandshakeCaller(String systemUtilsClass) {
        String caller = directCallerOf(systemUtilsClass);
        String resolvedHs = Targets.handshakeClassName();
        if (resolvedHs != null && !resolvedHs.isEmpty() && resolvedHs.equals(caller)) {
            return true;
        }
        if ("tt.c".equals(caller) || "mt.c".equals(caller)) {
            return true;
        }
        return false;
    }

    private void installUiGateHooks() {
        // 1. 勿扰设置页闸门 (仅旧版; 新版由 sleep.e#b isPhoneSupportDND hook 覆盖)
        try {
            Class<?> ssu = Xp.findClass("com.heytap.device.data.utils.SleepSettingUtil");
            boolean ok = Xp.hookMethod(ssu, "isPhoneSupportZenModeLinkage", new Class<?>[0],
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            return Boolean.TRUE;
                        }
                    });
            Diag.record("hook_ui_dnd", ok ? "installed" : "FAILED");
        } catch (Throwable t) {
            Diag.record("hook_ui_dnd", "N/A(new gen): " + t.getClass().getSimpleName());
        }

        // 2. 时钟版本闸门 (仅旧版; 新版闹钟链路不依赖)
        try {
            Class<?> gcv = Xp.findClass("com.heytap.health.base.oplus.GlobalClockVersionUtils");
            Class<?> ctx = Xp.findClass("android.content.Context");
            boolean ok1 = Xp.hookMethod(gcv, "isClockInstalled", new Class<?>[]{ctx},
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            return Boolean.TRUE;
                        }
                    });
            boolean ok2 = Xp.hookMethod(gcv, "isClockVersion7_2", new Class<?>[]{ctx},
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            return Boolean.TRUE;
                        }
                    });
            Diag.record("hook_ui_clock", (ok1 && ok2) ? "installed" : "FAILED(" + ok1 + "," + ok2 + ")");
        } catch (Throwable t) {
            Diag.record("hook_ui_clock", "N/A(new gen): " + t.getClass().getSimpleName());
        }

        // 3. ColorOS 版本伪装: 旧 MessageEventBuild.getColorOsVersion()I,
        //    新 base.app.v.g()I (getRomVersionCode) — 仅在联动栈/mt.c 作用域内放行
        try {
            Class<?> meb = Xp.findClass("com.heytap.health.devicemanager.pbbuild.MessageEventBuild");
            boolean ok = Xp.hookMethod(meb, "getColorOsVersion", new Class<?>[0],
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            int v = result instanceof Integer ? (Integer) result : 0;
                            return v < 17 ? Integer.valueOf(17) : result;
                        }
                    });
            Diag.record("hook_coloros_ver", ok ? "installed" : "FAILED");
        } catch (Throwable tOld) {
            try {
                final String suName = Targets.systemUtilsClass().getName();
                final String romMethod = Targets.sysRomVersionMethodName();
                boolean ok = Xp.hookMethod(Targets.systemUtilsClass(), romMethod, new Class<?>[0],
                        new Xp.MethodHook() {
                            @Override
                            protected Object after(XposedInterface.Chain chain, Object result) {
                                int v = result instanceof Integer ? (Integer) result : 0;
                                if (v >= 17) {
                                    return result;
                                }
                                if (stackHit(LINKAGE_STACK_CONTAINS, LINKAGE_STACK_EXACT)
                                        || isHandshakeCaller(suName)) {
                                    return Integer.valueOf(17);
                                }
                                return result;
                            }
                        });
                Diag.record("hook_coloros_ver", ok ? "installed(new " + romMethod + ")" : "FAILED(new)");
            } catch (Throwable tNew) {
                Diag.record("hook_coloros_ver", "FAILED: " + tNew);
            }
        }

        // 4. 联动版本闸门: 旧 SystemUtils.isLinkageRom (栈白名单) /
        //    新 base.app.v.o() (ColorOS>=17, interconnection.V 等闸门共用, 同样栈白名单) +
        //    base.app.v.r() (Oplus 系判定, 仅 mt.c 组包时放行, 避免误伤升级/推送等调用点)
        try {
            Class<?> su = Targets.systemUtilsClass();
            String name = Targets.isNewGen() ? "isLinkageRom" : "isLinkageRom";
            boolean ok;
            if (!Targets.isNewGen()) {
                ok = Xp.hookMethod(su, name, new Class<?>[0],
                        new Xp.MethodHook() {
                            @Override
                            protected Object after(XposedInterface.Chain chain, Object result) {
                                if (Boolean.TRUE.equals(result)) {
                                    return result;
                                }
                                return stackHit(LINKAGE_STACK_CONTAINS, LINKAGE_STACK_EXACT)
                                        ? Boolean.TRUE : result;
                            }
                        });
                Diag.record("hook_linkage_rom", ok ? "installed" : "FAILED");
            } else {
                final String suName = su.getName();
                final String linkageMethod = Targets.sysLinkageRomMethodName();
                final String oplusMethod = Targets.sysOplusRomMethodName();
                boolean okO = Xp.hookMethod(su, linkageMethod, new Class<?>[0],
                        new Xp.MethodHook() {
                            @Override
                            protected Object after(XposedInterface.Chain chain, Object result) {
                                if (Boolean.TRUE.equals(result)) {
                                    return result;
                                }
                                if (stackHit(LINKAGE_STACK_CONTAINS, LINKAGE_STACK_EXACT)
                                        || isHandshakeCaller(suName)) {
                                    return Boolean.TRUE;
                                }
                                return result;
                            }
                        });
                boolean okR = Xp.hookMethod(su, oplusMethod, new Class<?>[0],
                        new Xp.MethodHook() {
                            @Override
                            protected Object after(XposedInterface.Chain chain, Object result) {
                                if (Boolean.TRUE.equals(result)) {
                                    return result;
                                }
                                return isHandshakeCaller(suName)
                                        ? Boolean.TRUE : result;
                            }
                        });
                Diag.record("hook_linkage_rom", (okO && okR)
                        ? "installed(new " + linkageMethod + "+" + oplusMethod + ")"
                        : "PARTIAL(new " + okO + okR + ")");
                ok = okO && okR;
            }
            if (!ok && !Targets.isNewGen()) {
                Diag.record("hook_linkage_rom", "FAILED");
            }
        } catch (Throwable t) {
            Diag.record("hook_linkage_rom", "FAILED: " + t);
        }
    }

    /* ---------------- DND 勿扰同步 ---------------- */

    private void installDndHooks() {
        try {
            Class<?> companion = Targets.dndRepoCompanionClass();

            boolean ok1 = Xp.hookMethod(Targets.dndIsPhoneSupportMethod(companion),
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            return (DndBridge.hasPolicyAccess() || Config.get().rootFallback)
                                    ? Boolean.TRUE : result;
                        }
                    });

            boolean ok2 = Xp.hookMethod(Targets.dndReadPhoneMethod(companion),
                    new Xp.MethodHook() {
                        @Override
                        protected Object before(XposedInterface.Chain chain) {
                            Object proto = DndBridge.readDnd();
                            return proto != null ? proto : Xp.MethodHook.PROCEED;
                        }
                    });

            boolean ok3 = Xp.hookMethod(Targets.dndChangePhoneMethod(companion),
                    new Xp.MethodHook() {
                        @Override
                        protected Object before(XposedInterface.Chain chain) {
                            boolean enable = chain.getArgs().size() >= 2
                                    ? Boolean.TRUE.equals(chain.getArg(1))
                                    : Boolean.TRUE.equals(chain.getArg(0));
                            return DndBridge.setDnd(enable) ? null : Xp.MethodHook.PROCEED;
                        }
                    });

            Xp.log(TAG, "DND hooks installed");
            Diag.record("hook_dnd", (ok1 && ok2 && ok3) ? "installed" : "PARTIAL(" + ok1 + ok2 + ok3 + ")");
        } catch (Throwable t) {
            Xp.log(TAG, "DND hooks FAILED (app version changed?)", t);
            Diag.record("hook_dnd", "FAILED: " + t);
        }
        installDndSyncHooks();
    }

    /**
     * 6.9.37 关键补充: onPhoneDNDChanged() 在 isSyncOpen=false 时直接 return,
     * onDeviceDNDChanged() 也会在 isSyncOpen=false 时 return; 两者都发生在本模块 hook 之后,
     * 所以在这里各自补一条不依赖 App 内部闸门的直连链路。
     * 新版 (6.10+) 设备入口变为 static c(I time, Z enable, Z fromSleep) 。
     */
    private void installDndSyncHooks() {
        int okCount = 0;
        try {
            if (!Targets.isNewGen()) {
                Class<?> mgr = Targets.dndManagerClass();
                boolean ok1 = Xp.hookMethod(mgr, "onPhoneDNDChanged", new Class<?>[0],
                        new Xp.MethodHook() {
                            @Override
                            protected Object after(XposedInterface.Chain chain, Object result) {
                                DndSync.onPhoneStateChanged();
                                return result;
                            }
                        });
                if (ok1) {
                    okCount++;
                }
            }
            java.lang.reflect.Method m = Targets.deviceDndChangedMethod();
            final boolean newGen = Targets.isNewGen();
            boolean ok2 = Xp.hookMethod(m, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    Object a0 = chain.getArg(0);
                    Object a1 = chain.getArg(1);
                    Object a2 = chain.getArg(2);
                    boolean enable;
                    int time;
                    boolean syncOpen;
                    if (newGen) {
                        // (I time, Z enable, Z fromSleep)
                        time = a0 instanceof Integer ? (Integer) a0 : 0;
                        enable = Boolean.TRUE.equals(a1);
                        syncOpen = Boolean.TRUE.equals(a2);
                    } else {
                        // (Z enable, I time, Z syncOpen)
                        enable = Boolean.TRUE.equals(a0);
                        time = a1 instanceof Integer ? (Integer) a1 : 0;
                        syncOpen = Boolean.TRUE.equals(a2);
                    }
                    DndSync.onWatchState(enable, time, syncOpen);
                    return Xp.MethodHook.PROCEED;
                }
            });
            if (ok2) {
                okCount++;
            }
            Diag.record("hook_dnd_sync", okCount + "/2 installed");
        } catch (Throwable t) {
            Xp.log(TAG, "DND sync hooks FAILED", t);
            Diag.record("hook_dnd_sync", "FAILED: " + t);
        }
        installDndAckHooks();
    }

    /**
     * v2.15: changeDeviceDND(Z,I) 是异步的 —— 反射调用返回 ≠ 手表执行成功。
     * 它的回调类 DoNotDisturbRepository$Companion$changeDeviceDND$1 实现 DMMessageCallback:
     *   onSuccess(String mac, MessageEvent response) / onError(DMCallException)
     * 这里 hook 两者作为真正的设备回执; 并 hook readDNDFromDevice 记录手表状态回读。
     */
    private void installDndAckHooks() {
        int ok = 0;
        if (!Targets.isNewGen()) {
            // 旧版: changeDeviceDND(Z,I) 异步回调类 (Diag 观测)
            try {
                Class<?> cb = Xp.findClass(
                        "com.heytap.device.sleep.DoNotDisturbRepository$Companion$changeDeviceDND$1");
                Class<?> evtCls = Xp.findClass(
                        "com.oplus.wearable.linkservice.sdk.common.MessageEvent");
                if (Xp.hookMethod(cb, "onSuccess", new Class<?>[]{String.class, evtCls},
                        new Xp.MethodHook() {
                            @Override
                            protected Object after(XposedInterface.Chain chain, Object result) {
                                Object mac = chain.getArg(0);
                                Object evt = chain.getArg(1);
                                String sid = evt == null ? "null" : String.valueOf(Xp.callMethod(evt, "getServiceId"));
                                String cid = evt == null ? "null" : String.valueOf(Xp.callMethod(evt, "getCommandId"));
                                Object data = evt == null ? null : Xp.callMethod(evt, "getData");
                                int len = data instanceof byte[] ? ((byte[]) data).length : -1;
                                Diag.record("dnd_ack", "onSuccess mac=" + mac + " svc=" + sid
                                        + " cmd=" + cid + " dataLen=" + len
                                        + " @" + System.currentTimeMillis());
                                return result;
                            }
                        })) {
                    ok++;
                }
                if (Xp.hookMethod(cb, "onError", new Class<?>[]{Xp.findClass(
                        "com.heytap.health.devicemanager.client.call.DMCallException")},
                        new Xp.MethodHook() {
                            @Override
                            protected Object after(XposedInterface.Chain chain, Object result) {
                                Diag.record("dnd_ack", "onError ex=" + chain.getArg(0)
                                        + " @" + System.currentTimeMillis());
                                return result;
                            }
                        })) {
                    ok++;
                }
            } catch (Throwable t) {
                Xp.log(TAG, "DND ack hooks FAILED", t);
                Diag.record("dnd_ack", "hook FAILED: " + t);
            }
        }
        // 手表状态回读 (cmd107): 旧 readDNDFromDevice / 新 c(ContinuationImpl)
        try {
            Class<?> companion = Targets.dndRepoCompanionClass();
            java.lang.reflect.Method readDev = Targets.dndReadDeviceMethod(companion);
            boolean hooked = Xp.hookMethod(readDev, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    if (result != null && result.getClass().getName().contains("DoNotDisturb")) {
                        Object s = Xp.callMethod(result, "getStatus");
                        Object t = Xp.callMethod(result, "getStatusChangedTime");
                        Object l = Xp.callMethod(result, "getSupportLinkage");
                        Diag.record("watch_dnd_read", "status=" + s + " time=" + t
                                + " supportLinkage=" + l
                                + " @" + System.currentTimeMillis());
                        Diag.record("dnd_support_linkage", "value=" + l
                                + " source=readDNDFromDevice(cmd107) @"
                                + System.currentTimeMillis());
                    }
                    return result;
                }
            });
            if (hooked) {
                ok++;
            }
        } catch (Throwable t) {
            Xp.log(TAG, "readDNDFromDevice hook FAILED", t);
        }
        Diag.record("hook_dnd_ack", ok + "/3 installed");
    }

    /* ---------------- 闹钟同步 ---------------- */

    private void installAlarmHooks() {
        if (!Targets.isNewGen()) {
            // 旧版 (6.7-6.9): 手表→手机 关闭/贪睡 命令入口在 AlarmDataController
            try {
                Class<?> ctrl = Targets.alarmControllerClass();
                boolean ok1 = Xp.hookMethod(ctrl, "closePhoneAlarm", new Class<?>[0],
                        new Xp.MethodHook() {
                            @Override
                            protected Object before(XposedInterface.Chain chain) {
                                return AlarmBridge.dismissCurrent() ? null : Xp.MethodHook.PROCEED;
                            }
                        });
                boolean ok2 = Xp.hookMethod(ctrl, "delayPhoneAlarm", new Class<?>[0],
                        new Xp.MethodHook() {
                            @Override
                            protected Object before(XposedInterface.Chain chain) {
                                return AlarmBridge.snoozeCurrent() ? null : Xp.MethodHook.PROCEED;
                            }
                        });
                Xp.log(TAG, "Alarm controller hooks installed");
                Diag.record("hook_alarm_ctrl", (ok1 && ok2) ? "installed" : "PARTIAL(" + ok1 + ok2 + ")");
            } catch (Throwable t) {
                Xp.log(TAG, "Alarm controller hooks FAILED", t);
                Diag.record("hook_alarm_ctrl", "FAILED: " + t);
            }
        } else {
            // 新版 (6.10+): 命令处理内联进 ClockSyncHandler.onMessageReceived
            // (svc=10, cmd=9/24 关闭，10/25 贪睡；原实现依赖 OPPO 时钟 AIDL)
            try {
                Class<?> handler = Targets.clockSyncHandlerClass();
                int n = Xp.hookAllMethods(handler, "onMessageReceived", new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) {
                        try {
                            java.util.List<Object> args = chain.getArgs();
                            Object evt = args.isEmpty() ? null : args.get(args.size() - 1);
                            if (Targets.dispatchWatchAlarmCommand(evt)) {
                                return null; // 已处理, 跳过原 AIDL 逻辑
                            }
                        } catch (Throwable t) {
                            Diag.record("hook_alarm_ctrl", "dispatch FAILED: " + t);
                        }
                        return Xp.MethodHook.PROCEED;
                    }
                });
                Xp.log(TAG, "ClockSyncHandler hooks installed x" + n);
                Diag.record("hook_alarm_ctrl", n > 0 ? "installed(clocksynchandler x" + n + ")"
                        : "FAILED");
            } catch (Throwable t) {
                Xp.log(TAG, "ClockSyncHandler hooks FAILED", t);
                Diag.record("hook_alarm_ctrl", "FAILED: " + t);
            }
        }

        // 手机→手表: 响铃通知监听 (两代同名同签名)
        try {
            Class<?> svc = Xp.findClass(
                    "com.heytap.health.watch.commonnotification.HeytapNotificationListenerService");
            int n1 = Xp.hookAllMethods(svc, "onNotificationPosted", new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    Object sbn = chain.getArgs().isEmpty() ? null : chain.getArg(0);
                    Object thiz = chain.getThisObject();
                    if (sbn != null && thiz instanceof Context) {
                        AlarmBridge.onNotificationPosted((Context) thiz, sbn);
                    }
                    return null;
                }
            });
            int n2 = Xp.hookAllMethods(svc, "onNotificationRemoved", new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    Object sbn = chain.getArgs().isEmpty() ? null : chain.getArg(0);
                    if (sbn != null) {
                        AlarmBridge.onNotificationRemoved(sbn);
                    }
                    return null;
                }
            });
            Xp.log(TAG, "NotificationListener hooks installed x" + n1 + "/" + n2);
            Diag.record("hook_ntl", (n1 > 0 && n2 > 0) ? "installed" : "PARTIAL(" + n1 + "," + n2 + ")");
        } catch (Throwable t) {
            Xp.log(TAG, "NotificationListener hooks FAILED", t);
            Diag.record("hook_ntl", "FAILED: " + t);
        }
    }

    /* ---------------- 初始化保底 ---------------- */

    private void installInitHooks() {
        try {
            Class<?> main = Xp.findClass("com.heytap.health.main.MainActivity");
            Xp.hookMethod(main, "onResume", new Class<?>[0], new Xp.MethodHook() {
                private boolean done = false;

                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    Object activity = chain.getThisObject();
                    if (activity instanceof Context && Config.get().dndSync) {
                        DndSync.ensureObserver((Context) activity);
                        if (isMainProcess()) {
                            DndSync.startSupportMonitoring((Context) activity);
                        }
                    }
                    onAppReady();
                    if (done) {
                        return result;
                    }
                    done = true;
                    Diag.record("module_active", "onResume@" + System.currentTimeMillis());
                    try {
                        boolean ok = Targets.tryInitDnd();
                        Xp.log(TAG, "tryInitDND " + (ok ? "ok" : "failed"));
                        if (Config.get().dndSync) {
                            DndSync.sendSupportIfNeeded();
                        }
                    } catch (Throwable t) {
                        Xp.log(TAG, "tryInitDND failed", t);
                    }
                    try {
                        ClockLink.warmUp();
                    } catch (Throwable t) {
                        Xp.log(TAG, "ClockLink warmUp failed", t);
                    }
                    return result;
                }
            });
            Xp.log(TAG, "init hooks installed");
            Diag.record("hook_init", "installed");
        } catch (Throwable t) {
            Xp.log(TAG, "MainActivity hook FAILED (non-fatal)", t);
            Diag.record("hook_init", "FAILED: " + t);
        }
    }
}
