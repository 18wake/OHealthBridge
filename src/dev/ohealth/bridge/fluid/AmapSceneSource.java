package dev.ohealth.bridge.fluid;

import android.app.BroadcastOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.lang.ref.WeakReference;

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
    private static WeakReference<Object> transitPage = new WeakReference<>(null);
    private static WeakReference<Object> transitNavigationPage = new WeakReference<>(null);
    private static boolean transitNavigationEnded;
    private static boolean transitActive;

    private AmapSceneSource() {
    }

    static void install() {
        if (Build.VERSION.SDK_INT < 34) {
            return;
        }
        AmapLocalGuidance.install();
        boolean transitEnd = hookTransitPageDestroy();
        try {
            Class<?> wearable = Xp.findClass("com.amap.bundle.wearable.ajx.NativesModuleWearable");
            Class<?> callback = Xp.findClass("com.autonavi.minimap.ajx3.core.JsFunctionCallback");
            boolean update = hook(wearable, "sendMessage", int.class, String.class, callback);
            boolean begin = hook(wearable, "bizBeginWithData", int.class, String.class, callback, callback);
            boolean notify = hook(wearable, "sendNotify", int.class, String.class, String.class, callback);
            boolean lock = hook(wearable, "sendLockScreenMessage", int.class, int.class, String.class);
            boolean end = hook(wearable, "bizEnd", int.class);
            Xp.log(TAG, "hooks message=" + update + " begin=" + begin + " notify=" + notify
                    + " lock=" + lock + " end=" + end + " transit_destroy=" + transitEnd);
        } catch (ClassNotFoundException ignored) {
            Xp.log(TAG, "wearable_dispatch_unavailable");
        }
    }

    private static boolean hookTransitPageDestroy() {
        try {
            Class<?> context = Xp.findClass("com.autonavi.minimap.ajx3.context.AjxContext");
            return Xp.hookMethod(context, "destroy", new Class<?>[0], new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    endTransitPage(chain.getThisObject(), "page_destroyed");
                    return result;
                }
            });
        } catch (ClassNotFoundException ignored) {
            return false;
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
                    if (trip != null && type == TRANSIT) {
                        sendTransit(trip, Xp.callMethod(chain.getThisObject(), "getContext"));
                    } else if (trip != null) {
                        send(trip);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Xp.log(TAG, "update_skipped " + e.getClass().getSimpleName());
                }
                return PROCEED;
            }
        });
    }

    static synchronized void markTransitActive() {
        transitActive = true;
    }

    static synchronized void onTransitNavigationLabel(Object page, Object text) {
        if ("结束导航".equals(text)) {
            if (page != transitNavigationPage.get() || transitNavigationEnded) {
                transitNavigationPage = new WeakReference<>(page);
                transitNavigationEnded = false;
                Xp.log(TAG, "transit_navigation_started");
            }
        } else if ("开始导航".equals(text)
                && ((page == transitNavigationPage.get() && !transitNavigationEnded) || transitActive)) {
            transitNavigationEnded = true;
            Xp.log(TAG, "transit_navigation_stopped");
            sendTransitEnd("navigation_stopped");
        }
    }

    private static synchronized void endTransitPage(Object page, String reason) {
        if (page == null) {
            return;
        }
        boolean matched = page == transitPage.get()
                || page == transitNavigationPage.get()
                || (transitActive && isTransitPage(page));
        if (!matched) {
            return;
        }
        sendTransitEnd(reason);
    }

    private static boolean isTransitPage(Object page) {
        Object path = Xp.callMethod(page, "getJsPath");
        return path instanceof String && ((String) path).startsWith("path://amap_bundle_busnavi/");
    }

    static synchronized void sendTransitEnd(String reason) {
        if (!transitActive && transitPage.get() == null && transitNavigationPage.get() == null) {
            return;
        }
        transitPage.clear();
        transitNavigationPage.clear();
        transitActive = false;
        try {
            send(AmapSceneData.end(TRANSIT));
            Xp.log(TAG, "transit_page_end reason=" + reason);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Xp.log(TAG, "transit_page_end_failed " + e.getClass().getSimpleName());
        }
    }

    private static synchronized void sendTransit(AmapSceneData trip, Object page)
            throws ReflectiveOperationException {
        if (!trip.end && page != null && ((page == transitNavigationPage.get() && transitNavigationEnded)
                || Boolean.TRUE.equals(Xp.callMethod(page, "hasDestroy")))) {
            return;
        }
        send(trip);
        if (trip.end) {
            transitPage.clear();
            transitActive = false;
        } else {
            transitActive = true;
            if (page != null && page != transitPage.get()) {
                transitPage = new WeakReference<>(page);
                Xp.log(TAG, "transit_page_bound");
            }
        }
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
