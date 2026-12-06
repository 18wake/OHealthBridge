package dev.ohealth.bridge.audio;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.telecom.Call;
import android.telecom.CallAudioState;
import android.telecom.InCallService;
import android.text.TextUtils;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

public final class XiaomiInCallHooks {

    private static final String PREFS_NAME = "ohealth_audio_bridge";
    private static final String KEY_WATCH_MAC = "watch_mac";

    private static final long AUTO_ROUTE_WINDOW_MS = 4500L;
    private static final long REDIRECT_INITIAL_DELAY_MS = 250L;
    private static final long REDIRECT_CONFIRM_DELAY_MS = 950L;

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static volatile boolean sPreferPhoneAudioOnWatchAnswer;
    private static volatile String sWatchMac;
    private static volatile InCallService sInCallService;
    private static volatile CallAudioState sLastAudioState;
    private static volatile boolean sReceiverRegistered;
    private static final Handler sMainHandler = new Handler(Looper.getMainLooper());

    private static final Object sCallLock = new Object();
    private static final Map<Call, Long> sCallActiveTimes = new WeakHashMap<Call, Long>();
    private static final Map<Call, Call.Callback> sCallCallbacks = new WeakHashMap<Call, Call.Callback>();
    private static final Set<Call> sRedirectScheduledCalls = Collections.newSetFromMap(new WeakHashMap<Call, Boolean>());
    private static final Set<Call> sHandledCalls = Collections.newSetFromMap(new WeakHashMap<Call, Boolean>());

    private XiaomiInCallHooks() {
    }

    public static void install(XposedModule module, ClassLoader cl) {
        install(module, cl, false);
    }

    public static void install(final XposedModule module, final ClassLoader cl,
                               final boolean preferPhoneAudioOnWatchAnswer) {
        sPreferPhoneAudioOnWatchAnswer = preferPhoneAudioOnWatchAnswer;
        if (module == null || cl == null || !INSTALLED.compareAndSet(false, true)) {
            return;
        }
        try {
            Class<?> inCallServiceCls = Class.forName("com.android.incallui.InCallServiceImpl", false, cl);

            try {
                Method onCreate = inCallServiceCls.getMethod("onCreate");
                module.hook(onCreate).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        InCallService service = (InCallService) chain.getThisObject();
                        if (service != null) {
                            sInCallService = service;
                            ensureReceiverRegistered(module, service.getApplicationContext(), cl);
                        }
                        return res;
                    }
                });
            } catch (Throwable t) {
                module.log(Log.DEBUG, AudioBridgeConstants.TAG, "InCallServiceImpl.onCreate hook skipped", t);
            }

            if (preferPhoneAudioOnWatchAnswer) {
                hookCallLifecycle(module, cl, inCallServiceCls);
            }

            Method onAudioChanged = inCallServiceCls.getDeclaredMethod(
                    "onCallAudioStateChanged", CallAudioState.class);
            module.hook(onAudioChanged).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    InCallService service = (InCallService) chain.getThisObject();
                    CallAudioState audioState = (CallAudioState) chain.getArg(0);
                    if (service != null) {
                        sInCallService = service;
                        ensureReceiverRegistered(module, service.getApplicationContext(), cl);
                    }
                    if (audioState != null) {
                        sLastAudioState = audioState;
                        if (service != null) {
                            sendAudioStateToHealth(module, service.getApplicationContext(), audioState);
                        }
                        if (sPreferPhoneAudioOnWatchAnswer) {
                            maybeRedirectFromWatch(module, cl, audioState);
                        }
                    }
                    return chain.proceed();
                }
            });

            module.log(Log.INFO, AudioBridgeConstants.TAG,
                    "Hooked Xiaomi InCallServiceImpl preferPhoneAudio=" + preferPhoneAudioOnWatchAnswer);
        } catch (Throwable t) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "Failed to hook Xiaomi InCallServiceImpl", t);
        }
    }

    private static void hookCallLifecycle(
            final XposedModule module, final ClassLoader cl, Class<?> inCallServiceCls) {
        try {
            Method onCallAdded = inCallServiceCls.getMethod("onCallAdded", Call.class);
            module.hook(onCallAdded).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object thisObj = chain.getThisObject();
                    Call call = (Call) chain.getArg(0);
                    if (thisObj instanceof InCallService) {
                        InCallService service = (InCallService) thisObj;
                        sInCallService = service;
                        ensureReceiverRegistered(module, service.getApplicationContext(), cl);
                    }
                    if (call != null) {
                        trackCall(module, cl, call);
                    }
                    return chain.proceed();
                }
            });
        } catch (Throwable t) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "Failed to hook onCallAdded", t);
        }

        try {
            Method onCallRemoved = inCallServiceCls.getMethod("onCallRemoved", Call.class);
            module.hook(onCallRemoved).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Call call = (Call) chain.getArg(0);
                    if (call != null) {
                        untrackCall(call);
                    }
                    return chain.proceed();
                }
            });
        } catch (Throwable t) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "Failed to hook onCallRemoved", t);
        }
    }

    private static void trackCall(final XposedModule module, final ClassLoader cl, Call call) {
        final Call.Callback cb = new Call.Callback() {
            @Override
            public void onStateChanged(Call c, int state) {
                if (state == Call.STATE_ACTIVE) {
                    synchronized (sCallLock) {
                        if (!sCallActiveTimes.containsKey(c)) {
                            sCallActiveTimes.put(c, SystemClock.elapsedRealtime());
                        }
                    }
                    InCallService service = sInCallService;
                    CallAudioState audioState = service != null ? service.getCallAudioState() : sLastAudioState;
                    if (audioState != null) {
                        maybeRedirectFromWatch(module, cl, audioState);
                    }
                } else if (state == Call.STATE_DISCONNECTED) {
                    untrackCall(c);
                }
            }
        };
        synchronized (sCallLock) {
            if (call.getState() == Call.STATE_ACTIVE && !sCallActiveTimes.containsKey(call)) {
                sCallActiveTimes.put(call, SystemClock.elapsedRealtime());
            }
            if (!sCallCallbacks.containsKey(call)) {
                sCallCallbacks.put(call, cb);
                try {
                    call.registerCallback(cb, sMainHandler);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void untrackCall(Call call) {
        final Call.Callback cb;
        synchronized (sCallLock) {
            sCallActiveTimes.remove(call);
            sRedirectScheduledCalls.remove(call);
            sHandledCalls.remove(call);
            cb = sCallCallbacks.remove(call);
        }
        if (cb != null) {
            try {
                call.unregisterCallback(cb);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void markAllCurrentCallsHandled() {
        InCallService service = sInCallService;
        if (service == null) {
            return;
        }
        try {
            List<Call> calls = service.getCalls();
            if (calls == null || calls.isEmpty()) {
                return;
            }
            synchronized (sCallLock) {
                for (Call c : calls) {
                    if (c != null) {
                        sHandledCalls.add(c);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void maybeRedirectFromWatch(
            final XposedModule module, final ClassLoader cl, final CallAudioState audioState) {
        if (!sPreferPhoneAudioOnWatchAnswer || audioState == null) {
            return;
        }
        final InCallService service = sInCallService;
        if (service == null || audioState.getRoute() != CallAudioState.ROUTE_BLUETOOTH) {
            return;
        }

        List<Call> calls;
        try {
            calls = service.getCalls();
        } catch (Throwable t) {
            return;
        }
        if (calls == null || calls.isEmpty()) {
            return;
        }

        Call targetCall = null;
        long now = SystemClock.elapsedRealtime();
        synchronized (sCallLock) {
            for (Call call : calls) {
                if (call == null || call.getState() != Call.STATE_ACTIVE) {
                    continue;
                }
                if (sHandledCalls.contains(call)) {
                    continue;
                }
                Long activeAt = sCallActiveTimes.get(call);
                if (activeAt == null) {
                    activeAt = now;
                    sCallActiveTimes.put(call, now);
                }
                if (now - activeAt <= AUTO_ROUTE_WINDOW_MS) {
                    targetCall = call;
                    break;
                }
            }
        }
        if (targetCall == null) {
            return;
        }

        BluetoothDevice activeBt = audioState.getActiveBluetoothDevice();
        if (!isWatchDevice(activeBt)) {
            module.log(Log.INFO, AudioBridgeConstants.TAG,
                    "Skip redirect: activeBT not recognized as watch (" + describeBtDevice(activeBt)
                            + "), syncedWatchMac=" + sWatchMac);
            return;
        }

        synchronized (sCallLock) {
            if (sHandledCalls.contains(targetCall) || !sRedirectScheduledCalls.add(targetCall)) {
                return;
            }
        }

        module.log(Log.INFO, AudioBridgeConstants.TAG,
                "Watch-answered call detected: activeBt=(" + describeBtDevice(activeBt)
                        + "), sWatchMac=" + sWatchMac
                        + ", supportedMask=" + audioState.getSupportedRouteMask()
                        + " -> scheduling redirect 250ms/950ms");

        final Call finalTargetCall = targetCall;
        sMainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                performRedirectIfStillOnWatch(module, cl, finalTargetCall, "initial-250ms", false);
            }
        }, REDIRECT_INITIAL_DELAY_MS);
        sMainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                performRedirectIfStillOnWatch(module, cl, finalTargetCall, "confirm-950ms", true);
            }
        }, REDIRECT_CONFIRM_DELAY_MS);
    }

    private static void performRedirectIfStillOnWatch(
            XposedModule module, ClassLoader cl, Call call, String phase, boolean finalizeCall) {
        if (!sPreferPhoneAudioOnWatchAnswer || call == null) {
            return;
        }
        synchronized (sCallLock) {
            if (sHandledCalls.contains(call)) {
                return;
            }
            if (finalizeCall) {
                sHandledCalls.add(call);
            }
        }
        if (call.getState() != Call.STATE_ACTIVE) {
            return;
        }
        InCallService service = sInCallService;
        if (service == null) {
            return;
        }
        CallAudioState freshState = service.getCallAudioState();
        if (freshState == null) {
            freshState = sLastAudioState;
        }
        if (freshState == null || freshState.getRoute() != CallAudioState.ROUTE_BLUETOOTH) {
            return;
        }
        BluetoothDevice activeBt = freshState.getActiveBluetoothDevice();
        if (!isWatchDevice(activeBt)) {
            return;
        }

        int supportedMask = freshState.getSupportedRouteMask();
        if ((supportedMask & CallAudioState.ROUTE_WIRED_HEADSET) != 0) {
            module.log(Log.INFO, AudioBridgeConstants.TAG,
                    "[" + phase + "] Auto-redirected watch-answered call from watch to wired headset");
            applyAudioRoute(module, cl, CallAudioState.ROUTE_WIRED_HEADSET, null, 0);
            return;
        }

        BluetoothDevice altHeadset = findNonWatchBluetoothDevice(freshState);
        if (altHeadset != null) {
            String mac = altHeadset.getAddress();
            module.log(Log.INFO, AudioBridgeConstants.TAG,
                    "[" + phase + "] Auto-redirected watch-answered call from watch to headset mac=" + mac);
            applyAudioRoute(module, cl, CallAudioState.ROUTE_BLUETOOTH, mac, 0);
            return;
        }

        module.log(Log.INFO, AudioBridgeConstants.TAG,
                "[" + phase + "] Auto-redirected watch-answered call from watch to earpiece");
        applyAudioRoute(module, cl, CallAudioState.ROUTE_EARPIECE, null, 0);
    }

    private static String describeBtDevice(BluetoothDevice device) {
        if (device == null) {
            return "null";
        }
        String name = "";
        String major = "?";
        try {
            name = device.getName();
        } catch (Throwable ignored) {
        }
        try {
            BluetoothClass bc = device.getBluetoothClass();
            if (bc != null) {
                major = String.valueOf(bc.getMajorDeviceClass());
            }
        } catch (Throwable ignored) {
        }
        return "name=" + name + ",mac=" + device.getAddress() + ",majorClass=" + major;
    }

    private static BluetoothDevice findNonWatchBluetoothDevice(CallAudioState state) {
        Collection<BluetoothDevice> devices = state.getSupportedBluetoothDevices();
        if (devices == null) {
            return null;
        }
        for (BluetoothDevice device : devices) {
            if (device != null && !isWatchDevice(device)) {
                return device;
            }
        }
        return null;
    }

    private static boolean isWatchDevice(BluetoothDevice device) {
        if (device == null) {
            return false;
        }
        String watchMac = sWatchMac;
        if (!TextUtils.isEmpty(watchMac) && watchMac.equalsIgnoreCase(device.getAddress())) {
            return true;
        }
        try {
            Method getMetadata = BluetoothDevice.class.getMethod("getMetadata", int.class);
            byte[] raw = (byte[]) getMetadata.invoke(device, 17); // METADATA_DEVICE_TYPE
            if (raw != null) {
                String type = new String(raw, StandardCharsets.UTF_8).trim();
                if ("Watch".equalsIgnoreCase(type)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            BluetoothClass btClass = device.getBluetoothClass();
            if (btClass != null && btClass.getMajorDeviceClass() == BluetoothClass.Device.Major.WEARABLE) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            String name = device.getName();
            if (name != null) {
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                boolean looksLikeHeadset = lower.contains("buds")
                        || lower.contains("airpods")
                        || lower.contains("freebuds")
                        || lower.contains("headset")
                        || lower.contains("earphone")
                        || name.contains("耳机");
                if (!looksLikeHeadset && (lower.contains("watch") || name.contains("手表"))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void ensureReceiverRegistered(
            final XposedModule module, Context context, final ClassLoader cl) {
        if (context == null) {
            return;
        }
        if (TextUtils.isEmpty(sWatchMac)) {
            try {
                SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String savedMac = sp.getString(KEY_WATCH_MAC, "");
                if (!TextUtils.isEmpty(savedMac)) {
                    sWatchMac = savedMac;
                }
            } catch (Throwable ignored) {
            }
        }
        if (sReceiverRegistered) {
            return;
        }
        synchronized (XiaomiInCallHooks.class) {
            if (sReceiverRegistered) {
                return;
            }
            IntentFilter filter = new IntentFilter();
            filter.addAction(AudioBridgeConstants.ACTION_MODIFY_CALL_AUDIO);
            filter.addAction(AudioBridgeConstants.ACTION_REQUEST_AUDIO_STATE);
            filter.addAction(AudioBridgeConstants.ACTION_WATCH_MAC_SYNC);

            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    String syncedWatchMac = intent.getStringExtra(AudioBridgeConstants.EXTRA_WATCH_MAC);
                    if (!TextUtils.isEmpty(syncedWatchMac)) {
                        String trimmed = syncedWatchMac.trim();
                        if (!trimmed.equalsIgnoreCase(sWatchMac)) {
                            sWatchMac = trimmed;
                            try {
                                ctx.getApplicationContext()
                                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                        .edit().putString(KEY_WATCH_MAC, trimmed).apply();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    String action = intent.getAction();
                    if (AudioBridgeConstants.ACTION_REQUEST_AUDIO_STATE.equals(action)) {
                        InCallService service = sInCallService;
                        CallAudioState state = service != null ? service.getCallAudioState() : sLastAudioState;
                        if (state == null) {
                            state = sLastAudioState;
                        }
                        if (state != null) {
                            sendAudioStateToHealth(module, ctx.getApplicationContext(), state);
                        }
                    } else if (AudioBridgeConstants.ACTION_MODIFY_CALL_AUDIO.equals(action)) {
                        markAllCurrentCallsHandled();
                        final int route = intent.getIntExtra(
                                AudioBridgeConstants.EXTRA_AUDIO_ROUTE, CallAudioState.ROUTE_EARPIECE);
                        final String mac = intent.getStringExtra(AudioBridgeConstants.EXTRA_MAC_ADDRESS);
                        final int silentState = intent.getIntExtra(AudioBridgeConstants.EXTRA_SILENT_STATE, 0);
                        sMainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                applyAudioRoute(module, cl, route, mac, silentState);
                            }
                        });
                    }
                }
            };

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            sReceiverRegistered = true;
            module.log(Log.INFO, AudioBridgeConstants.TAG, "Registered Xiaomi InCallUI audio control receiver");
        }
    }

    private static void sendAudioStateToHealth(
            XposedModule module, Context context, CallAudioState audioState) {
        if (context == null || audioState == null) {
            return;
        }
        Intent intent = new Intent(AudioBridgeConstants.ACTION_CALL_AUDIO_STATE);
        intent.setPackage(AudioBridgeConstants.PKG_OPPO_HEALTH);
        intent.putExtra(AudioBridgeConstants.EXTRA_CALL_AUDIO_STATE, audioState);
        intent.putExtra(AudioBridgeConstants.EXTRA_SILENT_STATE, -1);
        context.sendBroadcast(intent);
        module.log(Log.DEBUG, AudioBridgeConstants.TAG, "Sent CallAudioState to OPPO Health: " + audioState);
    }

    private static void applyAudioRoute(
            XposedModule module, ClassLoader cl, int audioRoute, String macAddress, int silentState) {
        InCallService service = sInCallService;
        if (service == null) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "InCallService is null, cannot switch audio route");
            return;
        }
        try {
            if (silentState == 1) {
                service.setMuted(true);
                module.log(Log.INFO, AudioBridgeConstants.TAG, "Muted call from watch silent_state");
                return;
            }

            if (audioRoute == CallAudioState.ROUTE_BLUETOOTH && !TextUtils.isEmpty(macAddress)) {
                BluetoothDevice targetDevice = findBluetoothDevice(service, macAddress);
                if (targetDevice != null) {
                    if (!invokeTelecomAdapterBluetooth(cl, targetDevice)) {
                        service.requestBluetoothAudio(targetDevice);
                    }
                    module.log(Log.INFO, AudioBridgeConstants.TAG,
                            "Switched audio route to BluetoothDevice: " + macAddress);
                    return;
                }
            }

            if (!invokeTelecomAdapterRoute(cl, audioRoute)) {
                service.setAudioRoute(audioRoute);
            }
            module.log(Log.INFO, AudioBridgeConstants.TAG, "Switched audio route to: " + audioRoute);
        } catch (Throwable t) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "Failed to switch Xiaomi audio route", t);
        }
    }

    private static BluetoothDevice findBluetoothDevice(InCallService service, String macAddress) {
        CallAudioState state = service.getCallAudioState();
        if (state == null) {
            state = sLastAudioState;
        }
        if (state != null) {
            Collection<BluetoothDevice> devices = state.getSupportedBluetoothDevices();
            if (devices != null) {
                for (BluetoothDevice device : devices) {
                    if (device != null && macAddress.equalsIgnoreCase(device.getAddress())) {
                        return device;
                    }
                }
            }
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null && BluetoothAdapter.checkBluetoothAddress(macAddress)) {
            return adapter.getRemoteDevice(macAddress);
        }
        return null;
    }

    private static boolean invokeTelecomAdapterRoute(ClassLoader cl, int route) {
        try {
            Object adapter = getTelecomAdapterInstance(cl);
            if (adapter == null) {
                return false;
            }
            Method setRoute = adapter.getClass().getDeclaredMethod("setAudioRoute", int.class);
            setRoute.invoke(adapter, route);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean invokeTelecomAdapterBluetooth(ClassLoader cl, BluetoothDevice device) {
        try {
            Object adapter = getTelecomAdapterInstance(cl);
            if (adapter == null) {
                return false;
            }
            Method setRoute = adapter.getClass().getDeclaredMethod("setAudioRoute", BluetoothDevice.class);
            setRoute.invoke(adapter, device);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object getTelecomAdapterInstance(ClassLoader cl) throws Exception {
        Class<?> adapterCls = Class.forName("com.android.incallui.TelecomAdapter", false, cl);
        Field sInstance = adapterCls.getDeclaredField("sInstance");
        sInstance.setAccessible(true);
        return sInstance.get(null);
    }
}
