/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedModule;

/**
 * 在 {@code com.heytap.health} 进程接收融合设备中心「查找手表」指令并向手表下发响铃/停止报文
 * （集成自 WatchBridge，致谢：酷安@无心者眠）。
 */
public final class FindWatchDispatcher {

    private static final String TAG = "OHealthBridge.WatchCard";

    private static final int SERVICE_ID = 1;
    private static final int CMD_FIND_DEVICE = 40;
    private static final int CMD_FIND_DEVICE_MCU = 57;
    private static final int SERVICE_ID_FIND_WATCH = 268;
    private static final int CMD_FIND_WATCH_SYNC = 1;
    private static final long AUTO_STOP_MS = 180000L;

    private static final long MIN_TS = System.currentTimeMillis();

    private static volatile boolean sInstalled;
    private static volatile long sLastTs = 0L;
    private static Handler sBg;
    private static ClassLoader sLoader;
    private static WatchCardHealthDexResolver.Targets sTargets;
    private static Runnable sAutoStopTask;

    private FindWatchDispatcher() {
    }

    public static synchronized void install(final XposedModule module, final ClassLoader cl,
                                            final ApplicationInfo appInfo, final String processName) {
        if (sInstalled || module == null || cl == null) {
            return;
        }
        if (processName != null && !processName.endsWith(":transport")) {
            return;
        }
        sInstalled = true;
        sLoader = cl;
        sTargets = WatchCardHealthDexResolver.resolve(module, appInfo);

        HandlerThread ht = new HandlerThread("OHealth-FindWatch");
        ht.setDaemon(true);
        ht.start();
        sBg = new Handler(ht.getLooper());

        sBg.post(new Runnable() {
            int tries = 0;

            @Override
            public void run() {
                Context ctx = WatchState.context();
                if (ctx == null && tries++ < 30) {
                    sBg.postDelayed(this, 1000L);
                    return;
                }
                if (ctx != null) {
                    registerReceiver(ctx);
                }
            }
        });

        sBg.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    poll();
                } catch (Throwable ignored) {
                }
                if (sBg != null) {
                    sBg.postDelayed(this, 10000L);
                }
            }
        }, 10000L);

        Log.i(TAG, "FindWatchDispatcher installed proc=" + processName);
    }

    private static void registerReceiver(Context ctx) {
        try {
            IntentFilter filter = new IntentFilter(WatchState.ACTION_FIND);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    handle(WatchState.findCommand(context), "broadcast", context);
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
                } catch (Throwable ignored) {
                    ctx.registerReceiver(receiver, filter);
                }
            } else {
                ctx.registerReceiver(receiver, filter);
            }
        } catch (Throwable t) {
            Log.w(TAG, "registerReceiver failed: " + t.getMessage());
        }
    }

    private static void poll() {
        Context ctx = WatchState.context();
        Bundle cmd = WatchState.findCommand(ctx);
        if (cmd == null) {
            return;
        }
        long ts = cmd.getLong("ts", 0L);
        if (ts <= 0L || ts <= sLastTs || ts < MIN_TS - 2000L) {
            return;
        }
        handle(cmd, "poll", ctx);
    }

    private static void handle(Bundle cmd, String source, Context ctx) {
        if (cmd == null) {
            return;
        }
        long ts = cmd.getLong("ts", 0L);
        String state = cmd.getString("state");
        if (ts <= 0L || ts <= sLastTs || state == null || state.isEmpty()) {
            return;
        }
        if (ts < MIN_TS - 2000L) {
            return;
        }
        if (!Targets.isCurrentConnected() || resolveFindSender() == null) {
            Xp.log(TAG, "FindWatch skipped: connected=" + Targets.isCurrentConnected()
                    + " sender=" + (resolveFindSender() != null));
            return;
        }
        if (!WatchState.claimSeed(ctx, "findcmd_" + ts, 60000L)) {
            sLastTs = ts;
            return;
        }
        sLastTs = ts;
        dispatch("start".equals(state), ts, source);
    }

    private static Object resolveFindSender() {
        Object dp = null;
        WatchCardHealthDexResolver.Targets targets = sTargets;
        if (targets != null && !targets.dmHeytapClass.isEmpty() && sLoader != null) {
            try {
                Class<?> dmCls = Class.forName(targets.dmHeytapClass, false, sLoader);
                dp = getStaticField(dmCls, "devicePrimary");
            } catch (Throwable ignored) {
            }
        }
        if (dp == null) {
            try {
                dp = getStaticField(Targets.dmHolderClass(), "devicePrimary");
            } catch (Throwable ignored) {
            }
        }
        if (dp != null && targets != null && !targets.findSenderClass.isEmpty()) {
            for (Class<?> c = dp.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(dp);
                        if (val != null && (targets.findSenderClass.equals(val.getClass().getName())
                                || targets.findSenderClass.equals(f.getType().getName()))) {
                            return val;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return Targets.primaryMessageApi();
    }

    private static boolean sendEvent(Object event) {
        if (event == null) {
            return false;
        }
        WatchCardHealthDexResolver.Targets targets = sTargets;
        Object sender = resolveFindSender();
        if (sender != null && targets != null && !targets.findSenderMethod.isEmpty()) {
            try {
                Method m = sender.getClass().getMethod(targets.findSenderMethod, event.getClass());
                m.setAccessible(true);
                Object r = m.invoke(sender, event);
                return !(r instanceof Boolean) || (Boolean) r;
            } catch (Throwable t) {
                for (Class<?> c = sender.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Method dm : c.getDeclaredMethods()) {
                        if (!targets.findSenderMethod.equals(dm.getName())) {
                            continue;
                        }
                        Class<?>[] pts = dm.getParameterTypes();
                        if (pts.length == 1 && pts[0].isAssignableFrom(event.getClass())) {
                            try {
                                dm.setAccessible(true);
                                Object r = dm.invoke(sender, event);
                                return !(r instanceof Boolean) || (Boolean) r;
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                Xp.log(TAG, "FindWatch direct invoke failed ("
                        + sender.getClass().getName() + "#" + targets.findSenderMethod
                        + "): " + t.getMessage());
            }
        }
        return Targets.sendMessageToWatch(event);
    }

    private static synchronized void cancelAutoStop() {
        if (sBg != null && sAutoStopTask != null) {
            sBg.removeCallbacks(sAutoStopTask);
        }
        sAutoStopTask = null;
    }

    private static synchronized void scheduleAutoStop() {
        cancelAutoStop();
        if (sBg == null) {
            return;
        }
        sAutoStopTask = new Runnable() {
            @Override
            public void run() {
                dispatch(false, System.currentTimeMillis(), "auto-timeout");
            }
        };
        sBg.postDelayed(sAutoStopTask, AUTO_STOP_MS);
    }

    private static void dispatch(boolean start, long ts, String source) {
        cancelAutoStop();
        int status = start ? 1 : 0;
        boolean ok = false;
        WatchCardHealthDexResolver.Targets targets = sTargets;
        String senderInfo = targets != null && !targets.findSenderClass.isEmpty()
                ? targets.findSenderClass + "#" + targets.findSenderMethod : "fallback";
        try {
            int cmd = commandId();
            byte[] payload = findDevicePayload(status);
            Object event = newEvent(SERVICE_ID, cmd, payload);
            ok = sendEvent(event);
            Xp.log(TAG, "FindWatch dispatch start=" + start + " cmd=" + cmd
                    + " sender=" + senderInfo + " source=" + source + " result=" + ok);
            if (!start) {
                int alt = cmd == CMD_FIND_DEVICE ? CMD_FIND_DEVICE_MCU : CMD_FIND_DEVICE;
                Object event2 = newEvent(SERVICE_ID, alt, payload);
                boolean ok2 = sendEvent(event2);
                ok = ok || ok2;
            }
        } catch (Throwable t) {
            Xp.log(TAG, "FindWatch channelA failed: " + t.getMessage());
        }

        if (start && ok) {
            scheduleAutoStop();
        }

        if (!ok && start) {
            try {
                byte[] payload = findWatchInfoPayload(1);
                Object event = newEvent(SERVICE_ID_FIND_WATCH, CMD_FIND_WATCH_SYNC, payload);
                boolean okB = sendEvent(event);
                Xp.log(TAG, "FindWatch channelB start=true result=" + okB);
            } catch (Throwable t) {
                Xp.log(TAG, "FindWatch channelB failed: " + t.getMessage());
            }
        }
    }

    private static int commandId() {
        try {
            Object mgr = Targets.managerApi();
            if (mgr == null) {
                WatchCardHealthDexResolver.Targets targets = sTargets;
                if (targets != null && !targets.dmHeytapClass.isEmpty() && sLoader != null) {
                    Class<?> dmCls = Class.forName(targets.dmHeytapClass, false, sLoader);
                    mgr = getStaticField(dmCls, "managerApi");
                }
            }
            if (mgr != null) {
                Method isStub = mgr.getClass().getMethod("isStubModule");
                Object stub = isStub.invoke(mgr);
                if (Boolean.TRUE.equals(stub)) {
                    return CMD_FIND_DEVICE_MCU;
                }
            }
        } catch (Throwable ignored) {
        }
        return CMD_FIND_DEVICE;
    }

    private static Object newEvent(int svc, int cmd, byte[] payload) throws Exception {
        WatchCardHealthDexResolver.Targets targets = sTargets;
        String clsName = (targets != null && !targets.findMessageEventClass.isEmpty())
                ? targets.findMessageEventClass
                : "com.oplus.wearable.linkservice.sdk.common.MessageEvent";
        if (sLoader == null) {
            throw new IllegalStateException("MessageEvent class not resolved");
        }
        Class<?> meCls = Class.forName(clsName, false, sLoader);
        Constructor<?> ctor = meCls.getDeclaredConstructor(int.class, int.class, byte[].class);
        ctor.setAccessible(true);
        return ctor.newInstance(svc, cmd, payload);
    }

    private static byte[] findDevicePayload(int status) {
        // proto3 中 status=0 会被 serialize 成空数组，手表端不认空包，因此停止时显式发 {0x08, 0x00}
        if (status != 1) {
            return new byte[]{0x08, 0x00};
        }
        WatchCardHealthDexResolver.Targets targets = sTargets;
        if (targets != null && !targets.findDeviceProtoClass.isEmpty() && sLoader != null) {
            try {
                Class<?> cls = Class.forName(targets.findDeviceProtoClass, false, sLoader);
                Object b = cls.getDeclaredMethod("newBuilder").invoke(null);
                b.getClass().getMethod("setStatus", int.class).invoke(b, 1);
                Object msg = b.getClass().getMethod("build").invoke(b);
                Object bytes = msg.getClass().getMethod("toByteArray").invoke(msg);
                if (bytes instanceof byte[] && ((byte[]) bytes).length > 0) {
                    return (byte[]) bytes;
                }
            } catch (Throwable ignored) {
            }
        }
        return new byte[]{0x08, 0x01};
    }

    private static byte[] findWatchInfoPayload(int action) {
        WatchCardHealthDexResolver.Targets targets = sTargets;
        if (targets != null && !targets.findWatchInfoProtoClass.isEmpty() && sLoader != null) {
            try {
                Class<?> cls = Class.forName(targets.findWatchInfoProtoClass, false, sLoader);
                Object b = cls.getDeclaredMethod("newBuilder").invoke(null);
                b.getClass().getMethod("setAction", int.class).invoke(b, action);
                Object msg = b.getClass().getMethod("build").invoke(b);
                Object bytes = msg.getClass().getMethod("toByteArray").invoke(msg);
                if (bytes instanceof byte[]) {
                    return (byte[]) bytes;
                }
            } catch (Throwable ignored) {
            }
        }
        return action == 1 ? new byte[]{0x08, 0x01} : new byte[0];
    }

    private static Object getStaticField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(null);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }
}
