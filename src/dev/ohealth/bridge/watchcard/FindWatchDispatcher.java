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

    private static final long MIN_TS = System.currentTimeMillis();

    private static volatile boolean sInstalled;
    private static volatile long sLastTs = 0L;
    private static Handler sBg;
    private static ClassLoader sLoader;
    private static WatchCardHealthDexResolver.Targets sTargets;

    private FindWatchDispatcher() {
    }

    public static synchronized void install(final XposedModule module, final ClassLoader cl,
                                            final ApplicationInfo appInfo, final String processName) {
        if (sInstalled || module == null || cl == null) {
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
        Object sender = resolveSender();
        if (sender == null) {
            return;
        }
        if (!WatchState.claimSeed(ctx, "findcmd_" + ts, 60000L)) {
            sLastTs = ts;
            return;
        }
        sLastTs = ts;
        dispatch(sender, "start".equals(state), ts, source);
    }

    private static Object resolveSender() {
        WatchCardHealthDexResolver.Targets targets = sTargets;
        if (targets == null || targets.dmHeytapClass.isEmpty() || sLoader == null) {
            return null;
        }
        try {
            Class<?> dmCls = Class.forName(targets.dmHeytapClass, false, sLoader);
            Object dp = getStaticField(dmCls, "devicePrimary");
            if (dp == null) {
                return null;
            }
            return getField(dp, "messageApi");
        } catch (Throwable t) {
            return null;
        }
    }

    private static void dispatch(Object sender, boolean start, long ts, String source) {
        int status = start ? 1 : 0;
        boolean ok = false;
        try {
            int cmd = commandId();
            byte[] payload = findDevicePayload(status);
            Object event = newEvent(SERVICE_ID, cmd, payload);
            Method sendM = findSendMessageMethod(sender.getClass(), event.getClass());
            if (sendM == null) {
                return;
            }
            Object r = sendM.invoke(sender, event);
            ok = Boolean.TRUE.equals(r);
            Log.i(TAG, "FindWatch dispatch start=" + start + " cmd=" + cmd
                    + " source=" + source + " result=" + r);
            if (!start) {
                int alt = cmd == CMD_FIND_DEVICE ? CMD_FIND_DEVICE_MCU : CMD_FIND_DEVICE;
                Object event2 = newEvent(SERVICE_ID, alt, payload);
                Object r2 = sendM.invoke(sender, event2);
                ok = ok || Boolean.TRUE.equals(r2);
            }
        } catch (Throwable t) {
            Log.w(TAG, "FindWatch channelA failed: " + t.getMessage());
        }

        if (!ok && start) {
            try {
                byte[] payload = findWatchInfoPayload(1);
                Object event = newEvent(SERVICE_ID_FIND_WATCH, CMD_FIND_WATCH_SYNC, payload);
                Method sendM = findSendMessageMethod(sender.getClass(), event.getClass());
                if (sendM != null) {
                    sendM.invoke(sender, event);
                }
            } catch (Throwable t) {
                Log.w(TAG, "FindWatch channelB failed: " + t.getMessage());
            }
        }
    }

    private static int commandId() {
        WatchCardHealthDexResolver.Targets targets = sTargets;
        if (targets == null || targets.dmHeytapClass.isEmpty() || sLoader == null) {
            return CMD_FIND_DEVICE;
        }
        try {
            Class<?> dmCls = Class.forName(targets.dmHeytapClass, false, sLoader);
            Object mgr = getStaticField(dmCls, "managerApi");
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
        if (targets == null || targets.messageEventClass.isEmpty() || sLoader == null) {
            throw new IllegalStateException("MessageEvent class not resolved");
        }
        Class<?> meCls = Class.forName(targets.messageEventClass, false, sLoader);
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

    private static Method findSendMessageMethod(Class<?> senderCls, Class<?> eventCls) {
        for (Method m : senderCls.getMethods()) {
            if (!"sendMessage".equals(m.getName())) {
                continue;
            }
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length == 1 && pts[0].isAssignableFrom(eventCls)) {
                return m;
            }
        }
        return null;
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

    private static Object getField(Object obj, String name) {
        Class<?> c = obj.getClass();
        while (c != null && c != Object.class) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }
}
