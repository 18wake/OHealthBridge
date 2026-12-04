package dev.ohealth.bridge.fluid;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** 读取高德自身派发的行程更新，保留原调用和返回值。 */
final class AmapSceneSource {
    static final String ACTION = "dev.ohealth.bridge.action.AMAP_TRIP";
    static final String TAG = "OHealthBridge.AmapScene";
    static final int MAX_PAYLOAD = 65536;
    static final int TRANSIT = 103;
    static final int DRIVE = 111;
    static final int DRIVE_GLASS = 113;
    static final int TAXI = 201;
    static final int TAXI_V2 = 202;

    private AmapSceneSource() {
    }

    static void install() {
        if (Build.VERSION.SDK_INT < 34) {
            return;
        }
        AmapLocalGuidance.install();
        try {
            Class<?> wearable = Xp.findClass("com.amap.bundle.wearable.ajx.NativesModuleWearable");
            Class<?> callback = Xp.findClass("com.autonavi.minimap.ajx3.core.JsFunctionCallback");
            boolean update = hook(wearable, "sendMessage", int.class, String.class, callback);
            boolean begin = hook(wearable, "bizBeginWithData", int.class, String.class, callback, callback);
            boolean notify = hook(wearable, "sendNotify", int.class, String.class, String.class, callback);
            boolean lock = hook(wearable, "sendLockScreenMessage", int.class, int.class, String.class);
            boolean end = hook(wearable, "bizEnd", int.class);
            Xp.log(TAG, "hooks message=" + update + " begin=" + begin + " notify=" + notify
                    + " lock=" + lock + " end=" + end);
        } catch (ClassNotFoundException ignored) {
            Xp.log(TAG, "wearable_dispatch_unavailable");
        }
    }

    private static boolean hook(Class<?> owner, String method, Class<?>... args) {
        return Xp.hookMethod(owner, method, args, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                int type = (Integer) chain.getArg(0);
                if (!AmapSceneData.supports(type)) {
                    return PROCEED;
                }
                try {
                    AmapSceneData trip;
                    switch (method) {
                        case "bizEnd":
                            trip = AmapSceneData.end(type);
                            break;
                        case "sendNotify":
                            trip = AmapSceneData.fromText(type, (String) chain.getArg(1),
                                    (String) chain.getArg(2));
                            break;
                        case "sendLockScreenMessage":
                            trip = AmapSceneData.fromPayload(type, (String) chain.getArg(2));
                            break;
                        default:
                            trip = AmapSceneData.fromPayload(type, (String) chain.getArg(1));
                            break;
                    }
                    if (trip != null) {
                        send(trip);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Xp.log(TAG, "update_skipped " + e.getClass().getSimpleName());
                }
                return PROCEED;
            }
        });
    }

    static void send(AmapSceneData trip) throws ReflectiveOperationException {
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Context context = (Context) thread.getMethod("currentApplication").invoke(null);
        if (context == null) {
            return;
        }
        Intent event = new Intent(ACTION).setPackage(Config.TARGET_PKG)
                .putExtra("type", trip.type).putExtra("end", trip.end)
                .putExtra("title", trip.title).putExtra("body", trip.body)
                .putExtra("meters", trip.meters).putExtra("seconds", trip.seconds)
                .putExtra("percent", trip.percent)
                .putExtra("transit_nodes", trip.transitNodes)
                .putExtra("transit_index", trip.transitIndex);
        if (trip.arrow != null) {
            event.putExtra("arrow", trip.arrow);
        }
        BroadcastOptions options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true);
        context.sendBroadcast(event, null, options.toBundle());
    }
}
