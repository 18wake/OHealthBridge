package dev.ohealth.bridge.sleep;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.CoreDexResolver;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;

/**
 * 手表开启睡眠模式后自动启动 OPPO 健康手机鼾声监测（参考 V0idream/AutoSnoreOnSleep，默认关闭）。
 */
public final class AutoSnoreOnSleep {

    private static final String TAG = "OHealthBridge.Snore";
    private static final String SLEEP_HISTORY_ACTIVITY =
            "com.heytap.health.sleep.SleepHistoryActivity";
    private static final String SLEEP_MODEL_SETTINGS =
            "com.heytap.databaseengine.model.SleepModelSettings";
    private static final String SLEEP_STATE_PROTO =
            "com.heytap.health.protocol.fitness.FitnessProto$SleepStateChangeNotify";
    private static final String MSG_EVENT_CLS =
            "com.oplus.wearable.linkservice.sdk.common.MessageEvent";
    private static final String AUDIO_RECORD_SERVICE =
            "com.heytap.health.sleep.audio.service.AudioRecordService2";
    private static final String ACTION_SNORE_AUDIO_BROADCAST =
            "com.heytap.health.sleep.broadcast.audio";
    private static final String SNORE_STATE_FILE = "ohealth_snore_state";
    private static final String SNORE_BLOCKED_FILE = "ohealth_snore_blocked";
    private static final String EXTRA_FOREGROUND_START =
            "dev.ohealth.bridge.EXTRA_SNORE_FOREGROUND_START";
    private static final String MONITOR_CHANNEL_ID = "auto_snore_monitoring";
    private static final int MONITOR_NOTIFICATION_ID = 0x534E4F52;
    private static final long DUPLICATE_GUARD_MS = 10_000L;
    private static final long MAIN_PROCESS_RESTART_DELAY_MS = 700L;
    private static final long FOREGROUND_RETRY_MS = 500L;
    private static final long RETURN_HOME_MS = 1_200L;
    private static final long DIRECT_START_POLL_MS = 1_000L;
    private static final long DIRECT_START_TIMEOUT_MS = 12_000L;
    private static final long DIRECT_START_ALIVE_TIMEOUT_MS = 20_000L;

    private static final AtomicLong LAST_TRANSPORT_TRIGGER = new AtomicLong(0L);
    private static final AtomicLong LAST_START = new AtomicLong(0L);
    private static volatile boolean sInstalled;
    private static volatile boolean sIsTransport;
    private static volatile boolean sIsMainProcess;
    private static volatile boolean sBroadcastRegistered;
    private static volatile Context sProcessContext;
    private static volatile boolean sSuppressedZenLinkage;
    private static volatile boolean sRecordingActive;

    private AutoSnoreOnSleep() {
    }

    public static void install(XposedInterface xp, ClassLoader cl, String processName) {
        if (xp == null || cl == null) {
            return;
        }
        synchronized (AutoSnoreOnSleep.class) {
            if (sInstalled) {
                return;
            }
            sInstalled = true;
        }

        sIsTransport = (Config.TARGET_PKG + ":transport").equals(processName);
        sIsMainProcess = Config.TARGET_PKG.equals(processName);
        sProcessContext = Targets.appContext();
        hookProcessContext(xp);
        if ((sIsTransport || sIsMainProcess) && sProcessContext != null) {
            registerSnoreStateReceiver(sProcessContext);
        }

        if (sIsTransport) {
            hookWatchSleepModeSignal(xp, cl);
            hookWatchSleepStateSignal(xp, cl);
            hookSleepStateSyncEnable(xp, cl);
            hookSuppressZenLinkage(xp, cl);
        } else if (sIsMainProcess) {
            hookSleepHistoryCreate(xp, cl);
            hookSleepHistoryResume(xp, cl);
            hookAudioService(xp, cl);
        }
        Diag.record("auto_snore", "installed process=" + processName);
    }

    private static void hookProcessContext(XposedInterface xp) {
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            xp.hook(attach).intercept(new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    Object arg0 = chain.getArg(0);
                    if (arg0 instanceof Context) {
                        Context ctx = ((Context) arg0).getApplicationContext();
                        Context resolved = ctx != null ? ctx : (Context) arg0;
                        sProcessContext = resolved;
                        if (sIsTransport || sIsMainProcess) {
                            registerSnoreStateReceiver(resolved);
                        }
                    }
                    return result;
                }
            });
        } catch (Throwable t) {
            Xp.log(TAG, "hook Application#attach failed", t);
        }
    }

    private static void hookWatchSleepModeSignal(XposedInterface xp, ClassLoader cl) {
        try {
            Class<?> settingsCls = Class.forName(SLEEP_MODEL_SETTINGS, false, cl);
            Method mergeMethod = resolveSleepMergeMethod(cl, settingsCls);
            if (mergeMethod == null) {
                Xp.log(TAG, "SleepModeManager merge method not found");
                Diag.record("auto_snore", "sleep_mode_target_missing");
                return;
            }
            mergeMethod.setAccessible(true);
            xp.hook(mergeMethod).intercept(new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    Object settings = chain.getArg(0);
                    if (settings == null) {
                        return PROCEED;
                    }
                    boolean startNow = Boolean.TRUE.equals(Xp.callMethod(settings, "isStartNow"));
                    boolean syncSleepMode = Boolean.TRUE.equals(
                            Xp.callMethod(settings, "isSyncSleepMode"));
                    Object timestamp = Xp.callMethod(settings, "getTimestamp");
                    Xp.log(TAG, "Watch sleep-mode setting received: startNow=" + startNow
                            + ", syncSleepMode=" + syncSleepMode
                            + ", timestamp=" + timestamp);
                    if (startNow) {
                        triggerMainProcessFromTransport("SleepModelSettings.startNow");
                    } else {
                        stopSnoreFromTransport("SleepModelSettings.startNow=false");
                    }
                    return PROCEED;
                }
            });
            Xp.log(TAG, "hooked sleep mode trigger: "
                    + mergeMethod.getDeclaringClass().getName() + "#" + mergeMethod.getName());
            Diag.record("auto_snore", "hooked:" + mergeMethod.getDeclaringClass().getName()
                    + "#" + mergeMethod.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "Watch sleep-mode hook failed", t);
        }
    }

    private static Method resolveSleepMergeMethod(ClassLoader cl, Class<?> settingsCls) {
        CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.sleepModeManagerClass.isEmpty()
                && !dex.sleepModeMergeMethod.isEmpty()) {
            try {
                Class<?> cls = Class.forName(dex.sleepModeManagerClass, false, cl);
                return Xp.findMethodExact(cls, dex.sleepModeMergeMethod, settingsCls);
            } catch (Throwable ignored) {
            }
        }
        String[][] fallbacks = {
                {"com.heytap.device.sleep.o", "c"},
                {"com.heytap.device.sleep.SleepModeManager", "t"},
        };
        for (int i = 0; i < fallbacks.length; i++) {
            try {
                Class<?> cls = Class.forName(fallbacks[i][0], false, cl);
                return Xp.findMethodExact(cls, fallbacks[i][1], settingsCls);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void hookWatchSleepStateSignal(XposedInterface xp, ClassLoader cl) {
        try {
            CoreDexResolver.Targets dex = Targets.coreDex();
            String clsName = (dex != null && !dex.sleepStateProcessorClass.isEmpty())
                    ? dex.sleepStateProcessorClass
                    : "com.heytap.device.data.sporthealth.receive.l2";
            Class<?> procCls = Class.forName(clsName, false, cl);
            Class<?> msgCls = Class.forName(MSG_EVENT_CLS, false, cl);
            final Class<?> protoCls = Class.forName(SLEEP_STATE_PROTO, false, cl);
            Method onMsg = Xp.findMethodExact(procCls, "onMessageReceived", String.class, msgCls);
            xp.hook(onMsg).intercept(new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    try {
                        Object msg = chain.getArg(1);
                        byte[] data = msg == null ? null : (byte[]) Xp.callMethod(msg, "getData");
                        if (data == null || data.length == 0) {
                            return PROCEED;
                        }
                        Object notify = Xp.callStaticMethod(protoCls, "parseFrom", data);
                        Object stateObj = notify == null ? null : Xp.callMethod(notify, "getState");
                        if (stateObj instanceof Number) {
                            int state = ((Number) stateObj).intValue();
                            Xp.log(TAG, "Watch sleep-state notify received: state=" + state);
                            if (state == 1) {
                                triggerMainProcessFromTransport("SleepStateChangeNotify.state=1");
                            } else if (state == 0) {
                                stopSnoreFromTransport("SleepStateChangeNotify.state=0");
                            }
                        }
                    } catch (Throwable t) {
                        Xp.log(TAG, "Parse SleepStateChangeNotify failed", t);
                    }
                    return PROCEED;
                }
            });
            Xp.log(TAG, "hooked sleep state trigger: " + clsName + "#onMessageReceived");
        } catch (Throwable t) {
            Xp.log(TAG, "Watch sleep-state hook failed", t);
        }
    }

    private static void hookSleepStateSyncEnable(XposedInterface xp, ClassLoader cl) {
        try {
            Class<?> settingsCls = Class.forName(SLEEP_MODEL_SETTINGS, false, cl);
            Method builder = resolveSleepProtoBuilder(cl, settingsCls);
            if (builder == null) {
                Xp.log(TAG, "SleepModelSetting proto builder not found");
                return;
            }
            builder.setAccessible(true);
            xp.hook(builder).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length < 1 || args[0] == null) {
                        return chain.proceed();
                    }
                    Object orig = args[0];
                    Object stateSyncObj = Xp.callMethod(orig, "getStateSync");
                    if (!(stateSyncObj instanceof Number) || ((Number) stateSyncObj).intValue() != 1) {
                        sSuppressedZenLinkage = true;
                        Object cloned = Xp.callMethod(orig, "clone");
                        if (cloned != null) {
                            Xp.callMethod(cloned, "setStateSync", 1);
                            Xp.callMethod(cloned, "setStateSyncUpdateTime",
                                    System.currentTimeMillis() / 1000L);
                            args[0] = cloned;
                            Xp.log(TAG, "Injected watch stateSync=1 into outgoing SleepModelSetting (cmd="
                                    + (args.length > 1 ? args[1] : "?") + ")");
                            return chain.proceed(args);
                        }
                    }
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "hooked sleep proto builder: "
                    + builder.getDeclaringClass().getName() + "#" + builder.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "SleepModelSetting proto builder hook failed", t);
        }
    }

    private static Method resolveSleepProtoBuilder(ClassLoader cl, Class<?> settingsCls) {
        CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.sleepProtoBuilderClass.isEmpty()
                && !dex.sleepProtoBuilderMethod.isEmpty()) {
            try {
                Class<?> cls = Class.forName(dex.sleepProtoBuilderClass, false, cl);
                return Xp.findMethodExact(cls, dex.sleepProtoBuilderMethod, settingsCls, int.class);
            } catch (Throwable ignored) {
            }
        }
        String[][] fallbacks = {
                {"com.heytap.device.sleep.h", "d"},
                {"com.heytap.device.sleep.j", "d"},
        };
        for (int i = 0; i < fallbacks.length; i++) {
            try {
                Class<?> cls = Class.forName(fallbacks[i][0], false, cl);
                return Xp.findMethodExact(cls, fallbacks[i][1], settingsCls, int.class);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void hookSuppressZenLinkage(XposedInterface xp, ClassLoader cl) {
        try {
            Method zenMethod = resolveSleepZenMethod(cl);
            if (zenMethod == null) {
                Xp.log(TAG, "Sleep zen-mode linkage method not found");
                return;
            }
            zenMethod.setAccessible(true);
            xp.hook(zenMethod).intercept(new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    if (sSuppressedZenLinkage || !Config.get().dndSync) {
                        Xp.log(TAG, "Suppressed phone zen-mode linkage from sleep mode (auto-snore independent)");
                        return null;
                    }
                    return PROCEED;
                }
            });
            Xp.log(TAG, "hooked sleep zen-mode guard: "
                    + zenMethod.getDeclaringClass().getName() + "#" + zenMethod.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "Sleep zen-mode guard hook failed", t);
        }
    }

    private static Method resolveSleepZenMethod(ClassLoader cl) {
        CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.sleepLinkageZenClass.isEmpty()
                && !dex.sleepLinkageZenMethod.isEmpty()) {
            try {
                Class<?> cls = Class.forName(dex.sleepLinkageZenClass, false, cl);
                return Xp.findMethodExact(cls, dex.sleepLinkageZenMethod, int.class, boolean.class);
            } catch (Throwable ignored) {
            }
        }
        try {
            Class<?> cls = Class.forName("com.heytap.device.sleep.o", false, cl);
            return Xp.findMethodExact(cls, "b", int.class, boolean.class);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void triggerMainProcessFromTransport(String source) {
        long now = SystemClock.elapsedRealtime();
        long previous = LAST_TRANSPORT_TRIGGER.get();
        if (now - previous < DUPLICATE_GUARD_MS
                || !LAST_TRANSPORT_TRIGGER.compareAndSet(previous, now)) {
            Xp.log(TAG, "Duplicate transport trigger ignored: " + source);
            return;
        }
        Context context = sProcessContext != null ? sProcessContext : Targets.appContext();
        if (context == null) {
            Xp.log(TAG, "Cannot forward sleep-mode trigger: context unavailable");
            return;
        }
        beginBackgroundStart(context, source);
    }

    private static void stopSnoreFromTransport(String source) {
        LAST_TRANSPORT_TRIGGER.set(0L);
        LAST_START.set(0L);
        Context context = sProcessContext != null ? sProcessContext : Targets.appContext();
        if (context == null) {
            return;
        }
        if (!isHealthRecordingActive(context)) {
            Xp.log(TAG, "Stop ignored (not recording): " + source);
            return;
        }
        try {
            Intent service = new Intent();
            service.setClassName(Config.TARGET_PKG, AUDIO_RECORD_SERVICE);
            service.putExtra("AUDIO_RECORD_KEY", 1);
            context.startService(service);
            writeSnoreState(context, findHealthMainPid(context), false);
            Xp.log(TAG, "Native snore stop command dispatched from " + source);
        } catch (Throwable t) {
            Xp.log(TAG, "Native snore stop failed (" + source + ")", t);
        }
    }

    private static void beginBackgroundStart(final Context context, final String source) {
        if (isHealthRecordingActive(context)) {
            Xp.log(TAG, "Sleep trigger ignored because Health is already recording: " + source);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long previous = LAST_START.get();
        if (now - previous < DUPLICATE_GUARD_MS || !LAST_START.compareAndSet(previous, now)) {
            Xp.log(TAG, "Duplicate sleep signal ignored: " + source);
            return;
        }

        final long startedAt = SystemClock.elapsedRealtime();
        setSnoreBlocked(context, false);
        Xp.log(TAG, "Sleep trigger accepted from " + source
                + "; attempting direct background snore start");
        if (tryDirectBackgroundStart(context, source)) {
            scheduleDirectStartVerify(context, source, now, startedAt);
            return;
        }
        launchHealthForeground(context);
    }

    private static void scheduleDirectStartVerify(
            final Context context,
            final String source,
            final long startToken,
            final long startedAt) {
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (LAST_START.get() != startToken) {
                    return;
                }
                if (readNativeSnoreRecording(context)) {
                    Xp.log(TAG, "Direct background snore start confirmed active (" + source + ")");
                    return;
                }
                if (isSnoreBlocked(context)) {
                    Xp.log(TAG, "Direct background start rejected in main process; falling back to foreground bridge");
                    launchHealthForeground(context);
                    return;
                }
                long elapsed = SystemClock.elapsedRealtime() - startedAt;
                int mainPid = findHealthMainPid(context);
                long limit = mainPid > 0 ? DIRECT_START_ALIVE_TIMEOUT_MS : DIRECT_START_TIMEOUT_MS;
                if (elapsed < limit) {
                    scheduleDirectStartVerify(context, source, startToken, startedAt);
                    return;
                }
                Xp.log(TAG, "Direct background start timed out after " + elapsed
                        + "ms (mainPid=" + mainPid + "); falling back to foreground bridge");
                launchHealthForeground(context);
            }
        }, DIRECT_START_POLL_MS);
    }

    private static boolean tryDirectBackgroundStart(Context sourceContext, String source) {
        Context context = sourceContext.getApplicationContext();
        if (context == null) {
            context = sourceContext;
        }
        Intent service = new Intent();
        service.setClassName(Config.TARGET_PKG, AUDIO_RECORD_SERVICE);
        service.putExtra("AUDIO_RECORD_KEY", 0);
        service.putExtra("KEY_START_ALARM", true);
        service.putExtra("KEY_FROM_WEB_VIEW", false);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(service);
            } else {
                context.startService(service);
            }
            Xp.log(TAG, "Direct background snore start dispatched (" + source + ")");
            return true;
        } catch (Throwable t) {
            Xp.log(TAG, "Direct background snore start blocked (" + source + "), will use foreground bridge", t);
            return false;
        }
    }

    private static boolean isHealthRecordingActive(Context context) {
        if (readNativeSnoreRecording(context)) {
            Xp.log(TAG, "Native AudioRecordService2 state is recording");
            return true;
        }
        return false;
    }

    private static void registerSnoreStateReceiver(Context context) {
        if (context == null || sBroadcastRegistered) {
            return;
        }
        synchronized (AutoSnoreOnSleep.class) {
            if (sBroadcastRegistered) {
                return;
            }
            sBroadcastRegistered = true;
        }
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (intent == null || !ACTION_SNORE_AUDIO_BROADCAST.equals(intent.getAction())) {
                        return;
                    }
                    int actionType = intent.getIntExtra("action_type", -1);
                    int mainPid = findHealthMainPid(ctx);
                    if (mainPid <= 0 && sIsMainProcess) {
                        mainPid = Process.myPid();
                    }
                    if (actionType == 1) {
                        boolean started = intent.getBooleanExtra(
                                "broadcast_start_record_result_value", false);
                        sRecordingActive = started;
                        writeSnoreState(ctx, mainPid, started);
                        Xp.log(TAG, "Native snore broadcast: start result=" + started
                                + " pid=" + mainPid);
                    } else if (actionType == 2) {
                        boolean active = intent.getBooleanExtra(
                                "broadcast_audio_state_value", false);
                        sRecordingActive = active;
                        writeSnoreState(ctx, mainPid, active);
                        Xp.log(TAG, "Native snore broadcast: state=" + active
                                + " pid=" + mainPid);
                    } else if (actionType == 3) {
                        boolean stopped = intent.getBooleanExtra(
                                "broadcast_stop_record_result_value", true);
                        if (stopped) {
                            sRecordingActive = false;
                            writeSnoreState(ctx, mainPid, false);
                        }
                        Xp.log(TAG, "Native snore broadcast: stop result=" + stopped
                                + " pid=" + mainPid);
                    }
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_SNORE_AUDIO_BROADCAST);
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            Xp.log(TAG, "Registered snore state broadcast receiver");
        } catch (Throwable t) {
            sBroadcastRegistered = false;
            Xp.log(TAG, "Failed to register snore state receiver", t);
        }
    }

    private static int findHealthMainPid(Context context) {
        try {
            ActivityManager am =
                    (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> procs =
                    am == null ? null : am.getRunningAppProcesses();
            if (procs != null) {
                for (int i = 0; i < procs.size(); i++) {
                    ActivityManager.RunningAppProcessInfo p = procs.get(i);
                    if (Config.TARGET_PKG.equals(p.processName)) {
                        return p.pid;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static void writeSnoreState(Context ctx, int pid, boolean recording) {
        if (ctx == null) {
            return;
        }
        try {
            File file = new File(ctx.getCacheDir(), SNORE_STATE_FILE);
            String payload = pid + ":" + (recording ? "1" : "0");
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(payload.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setSnoreBlocked(Context ctx, boolean blocked) {
        if (ctx == null) {
            return;
        }
        try {
            File file = new File(ctx.getCacheDir(), SNORE_BLOCKED_FILE);
            if (blocked) {
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write('1');
                }
            } else if (file.exists()) {
                file.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isSnoreBlocked(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            return new File(ctx.getCacheDir(), SNORE_BLOCKED_FILE).isFile();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean readNativeSnoreRecording(Context ctx) {
        if (ctx == null) {
            return false;
        }
        File file = new File(ctx.getCacheDir(), SNORE_STATE_FILE);
        if (!file.isFile()) {
            return false;
        }
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String line = br.readLine();
            if (line == null) {
                return false;
            }
            int sep = line.indexOf(':');
            if (sep <= 0) {
                return false;
            }
            int savedPid = Integer.parseInt(line.substring(0, sep).trim());
            boolean savedRec = "1".equals(line.substring(sep + 1).trim());
            if (!savedRec || savedPid <= 0) {
                return false;
            }
            int liveMainPid = findHealthMainPid(ctx);
            return liveMainPid > 0 && liveMainPid == savedPid;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void killHealthMainProcess(Context context) {
        if (isHealthRecordingActive(context)) {
            Xp.log(TAG, "Health main process kill blocked: recording is active");
            return;
        }
        try {
            ActivityManager am =
                    (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> procs =
                    am == null ? null : am.getRunningAppProcesses();
            if (procs == null) {
                return;
            }
            for (int i = 0; i < procs.size(); i++) {
                ActivityManager.RunningAppProcessInfo p = procs.get(i);
                if (Config.TARGET_PKG.equals(p.processName) && p.pid != Process.myPid()) {
                    Xp.log(TAG, "Killing Health main process pid=" + p.pid);
                    Process.killProcess(p.pid);
                    return;
                }
            }
            Xp.log(TAG, "Health main process was not running");
        } catch (Throwable t) {
            Xp.log(TAG, "Unable to kill Health main process", t);
        }
    }

    private static void launchHealthForeground(Context sourceContext) {
        Context context = sourceContext.getApplicationContext();
        if (context == null) {
            context = sourceContext;
        }
        Intent activity = new Intent();
        activity.setClassName(Config.TARGET_PKG, SLEEP_HISTORY_ACTIVITY);
        activity.putExtra("tab", "0");
        activity.putExtra(EXTRA_FOREGROUND_START, true);
        activity.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            context.startActivity(activity);
            Xp.log(TAG, "Health foreground launch dispatched");
        } catch (Throwable t) {
            Xp.log(TAG, "Health foreground launch failed", t);
        }
    }

    private static void hookSleepHistoryCreate(XposedInterface xp, ClassLoader cl) {
        try {
            Class<?> cls = Class.forName(SLEEP_HISTORY_ACTIVITY, false, cl);
            Method m = Xp.findMethodExact(cls, "onCreate", Bundle.class);
            xp.hook(m).intercept(new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    Object self = chain.getThisObject();
                    if (!(self instanceof Activity)) {
                        return PROCEED;
                    }
                    Activity activity = (Activity) self;
                    Intent intent = activity.getIntent();
                    if (intent == null || !intent.getBooleanExtra(EXTRA_FOREGROUND_START, false)) {
                        return PROCEED;
                    }
                    if (Build.VERSION.SDK_INT >= 27) {
                        activity.setShowWhenLocked(true);
                        activity.setTurnScreenOn(true);
                    }
                    Xp.log(TAG, "Lock-screen foreground bridge enabled");
                    return PROCEED;
                }
            });
            Xp.log(TAG, "SleepHistoryActivity onCreate hook installed");
        } catch (Throwable t) {
            Xp.log(TAG, "SleepHistoryActivity onCreate hook failed", t);
        }
    }

    private static void hookSleepHistoryResume(XposedInterface xp, ClassLoader cl) {
        try {
            Class<?> cls = Class.forName(SLEEP_HISTORY_ACTIVITY, false, cl);
            Method m = Xp.findMethodExact(cls, "onResume");
            xp.hook(m).intercept(new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    Object self = chain.getThisObject();
                    if (!(self instanceof Activity)) {
                        return result;
                    }
                    final Activity activity = (Activity) self;
                    Intent intent = activity.getIntent();
                    if (intent == null || !intent.getBooleanExtra(EXTRA_FOREGROUND_START, false)) {
                        return result;
                    }
                    intent.removeExtra(EXTRA_FOREGROUND_START);
                    Xp.log(TAG, "Health foreground start flow resumed");
                    startSnoreService(activity, "foreground resumed");
                    Handler handler = new Handler(Looper.getMainLooper());
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!sRecordingActive) {
                                startSnoreService(activity, "foreground retry");
                            }
                        }
                    }, FOREGROUND_RETRY_MS);
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            finishBridgeActivity(activity);
                        }
                    }, RETURN_HOME_MS);
                    return result;
                }
            });
            Xp.log(TAG, "SleepHistoryActivity onResume hook installed");
        } catch (Throwable t) {
            Xp.log(TAG, "SleepHistoryActivity onResume hook failed", t);
        }
    }

    private static void hookAudioService(XposedInterface xp, ClassLoader cl) {
        try {
            Class<?> cls = Class.forName(AUDIO_RECORD_SERVICE, false, cl);
            Method m = Xp.findMethodExact(cls, "onStartCommand", Intent.class, int.class, int.class);
            xp.hook(m).intercept(new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    Object arg0 = chain.getArg(0);
                    Intent intent = arg0 instanceof Intent ? (Intent) arg0 : null;
                    int command = intent == null ? -100 : intent.getIntExtra("AUDIO_RECORD_KEY", -100);
                    Xp.log(TAG, "AudioRecordService2 onStartCommand command=" + command);
                    Object self = chain.getThisObject();
                    if (self instanceof Service && command == 0) {
                        sRecordingActive = true;
                        if (ensureMicrophoneForeground((Service) self, "before command=0")) {
                            writeSnoreState((Service) self, Process.myPid(), true);
                        }
                    }
                    return PROCEED;
                }

                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    Object arg0 = chain.getArg(0);
                    Intent intent = arg0 instanceof Intent ? (Intent) arg0 : null;
                    int command = intent == null ? -100 : intent.getIntExtra("AUDIO_RECORD_KEY", -100);
                    Object self = chain.getThisObject();
                    if (!(self instanceof Service)) {
                        return result;
                    }
                    final Service service = (Service) self;
                    if (command == 0) {
                        sRecordingActive = true;
                        if (ensureMicrophoneForeground(service, "after command=0")) {
                            writeSnoreState(service, Process.myPid(), true);
                        }
                        Handler handler = new Handler(Looper.getMainLooper());
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (sRecordingActive) {
                                    ensureMicrophoneForeground(service, "1000ms check");
                                }
                            }
                        }, 1000L);
                    } else if (command == 1) {
                        sRecordingActive = false;
                        writeSnoreState(service, Process.myPid(), false);
                        if (Build.VERSION.SDK_INT >= 24) {
                            service.stopForeground(Service.STOP_FOREGROUND_REMOVE);
                        } else {
                            service.stopForeground(true);
                        }
                        Xp.log(TAG, "Forced microphone foreground stopped");
                    }
                    return result;
                }
            });
            try {
                Method onDestroy = Xp.findMethodExact(cls, "onDestroy");
                xp.hook(onDestroy).intercept(new Xp.MethodHook() {
                    @Override
                    protected Object after(XposedInterface.Chain chain, Object result) {
                        sRecordingActive = false;
                        Object self = chain.getThisObject();
                        if (self instanceof Service) {
                            writeSnoreState((Service) self, Process.myPid(), false);
                        }
                        return result;
                    }
                });
            } catch (Throwable ignored) {
            }
            Xp.log(TAG, "AudioRecordService2 hook installed");
        } catch (Throwable t) {
            Xp.log(TAG, "AudioRecordService2 hook failed", t);
        }
    }

    private static boolean ensureMicrophoneForeground(Service service, String phase) {
        try {
            NotificationManager manager =
                    (NotificationManager) service.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = new NotificationChannel(
                        MONITOR_CHANNEL_ID,
                        "睡眠鼾声监测",
                        NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("保持手机鼾声监测在后台运行");
                channel.setShowBadge(false);
                channel.setSound(null, null);
                manager.createNotificationChannel(channel);
            }

            int icon = service.getApplicationInfo().icon;
            if (icon == 0) {
                icon = android.R.drawable.ic_btn_speak_now;
            }
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(service, MONITOR_CHANNEL_ID)
                    : new Notification.Builder(service);
            builder.setSmallIcon(icon)
                    .setContentTitle("手机监测鼾声")
                    .setContentText("正在进行睡眠鼾声监测")
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false);
            if (Build.VERSION.SDK_INT >= 21) {
                builder.setCategory(Notification.CATEGORY_SERVICE);
            }
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
            }
            Notification notification = builder.build();
            if (Build.VERSION.SDK_INT >= 29) {
                service.startForeground(
                        MONITOR_NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                service.startForeground(MONITOR_NOTIFICATION_ID, notification);
            }
            setSnoreBlocked(service, false);
            Xp.log(TAG, "Microphone foreground enforced: " + phase);
            return true;
        } catch (Throwable t) {
            setSnoreBlocked(service, true);
            Xp.log(TAG, "Unable to enforce microphone foreground: " + phase, t);
            return false;
        }
    }

    private static void startSnoreService(Context sourceContext, String phase) {
        Context context = sourceContext.getApplicationContext();
        if (context == null) {
            context = sourceContext;
        }
        Intent service = new Intent();
        service.setClassName(Config.TARGET_PKG, AUDIO_RECORD_SERVICE);
        service.putExtra("AUDIO_RECORD_KEY", 0);
        service.putExtra("KEY_START_ALARM", true);
        service.putExtra("KEY_FROM_WEB_VIEW", false);
        try {
            context.startService(service);
            Xp.log(TAG, "Native background snore start command dispatched: " + phase);
        } catch (Throwable t) {
            Xp.log(TAG, "Native background snore start command failed: " + phase, t);
        }
    }

    private static void finishBridgeActivity(Activity activity) {
        try {
            if (activity.hasWindowFocus() && !activity.isFinishing() && !activity.isDestroyed()) {
                activity.moveTaskToBack(true);
                activity.finish();
                Xp.log(TAG, "Recording start dispatched; bridge activity closed");
            }
        } catch (Throwable t) {
            Xp.log(TAG, "Unable to close bridge activity", t);
        }
    }
}
