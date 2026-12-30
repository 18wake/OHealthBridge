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
    static final int WALK = 101;
    static final int RIDE = 102;
    static final int TRANSIT = 103;
    static final int DRIVE = 111;
    static final int TRAFFIC = 112;
    static final int DRIVE_GLASS = 113;
    static final int TAXI = 201;
    static final int TAXI_V2 = 202;
    private static final AmapTransitOwnership transit = new AmapTransitOwnership();
    private static final AmapMessageParser.NextStationTracker transitNextStation =
            new AmapMessageParser.NextStationTracker();
    private static boolean nativeMode;

    private AmapSceneSource() {
    }

    static void install(boolean nativeEnabled) {
        if (Build.VERSION.SDK_INT < 34) {
            return;
        }
        nativeMode = nativeEnabled;
        AmapLocalGuidance.install();
        boolean transitEnd = hookTransitPageDestroy();
        if (nativeMode) AmapMessageSource.install();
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
                if (!handles(type)) {
                    return PROCEED;
                }
                try {
                    AmapSceneData trip;
                    switch (method) {
                        case "bizEnd":
                            trip = type == TRAFFIC ? null : AmapSceneData.end(type);
                            break;
                        case "sendNotify":
                            trip = notification(type, (String) chain.getArg(1), (String) chain.getArg(2));
                            break;
                        case "sendLockScreenMessage":
                            trip = parse(type, (String) chain.getArg(2));
                            break;
                        default:
                            trip = parse(type, (String) chain.getArg(1));
                            break;
                    }
                    if (trip != null && type == TRANSIT) {
                        sendTransit(trip, Xp.callMethod(chain.getThisObject(), "getContext"),
                                "bizBeginWithData".equals(method));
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

    private static boolean handles(int type) {
        if (type == WALK || type == RIDE || type == TRAFFIC) return nativeMode;
        return AmapSceneData.supports(type);
    }

    static AmapSceneData parse(int type, String raw) {
        return nativeMode ? AmapMessageParser.parse(type, raw, null) : AmapSceneData.fromPayload(type, raw);
    }

    static AmapSceneData notification(int type, String title, String text) {
        if (!nativeMode) return AmapSceneData.fromText(type, title, text);
        if (text != null && text.trim().startsWith("{")) return parse(type, text);
        if (type == TRAFFIC || (title != null && title.trim().startsWith("{"))) return null;
        return AmapSceneData.fromText(type, title, text);
    }

    static synchronized void onTransitNavigationLabel(Object page, Object text) {
        if ("结束导航".equals(text)) {
            if (transit.navigationStarted(page)) {
                Xp.log(TAG, "transit_navigation_started");
            }
        } else if ("开始导航".equals(text)) {
            AmapSceneData end = transit.navigationStopped(page);
            if (end == null) return;
            Xp.log(TAG, "transit_navigation_stopped");
            emitEnd(end, "navigation_stopped");
        }
    }

    private static synchronized void endTransitPage(Object page, String reason) {
        if (page == null) {
            return;
        }
        AmapSceneData end = transit.pageDestroyed(page, isTransitPage(page));
        if (end != null) emitEnd(end, reason);
    }

    private static boolean isTransitPage(Object page) {
        Object path = Xp.callMethod(page, "getJsPath");
        return path instanceof String && ((String) path).startsWith("path://amap_bundle_busnavi/");
    }

    static synchronized long transitSession() {
        return transit.session();
    }

    static synchronized void sendTransitEndForSession(long expected, String reason) {
        AmapSceneData end = transit.endForSession(expected);
        if (end != null) emitEnd(end, reason);
    }

    private static void emitEnd(AmapSceneData end, String reason) {
        try {
            transitNextStation.reset();
            sendRaw(end);
            Xp.log(TAG, "transit_page_end reason=" + reason);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Xp.log(TAG, "transit_page_end_failed " + e.getClass().getSimpleName());
        }
    }

    private static synchronized void sendTransit(AmapSceneData trip, Object page, boolean businessStart)
            throws ReflectiveOperationException {
        boolean destroyed = page != null && Boolean.TRUE.equals(Xp.callMethod(page, "hasDestroy"));
        AmapSceneData event = transit.transit(trip, page, destroyed, businessStart);
        if (event != null) {
            event = transitNextStation.onTransitFrame(event, android.os.SystemClock.elapsedRealtime());
        }
        if (event != null) sendRaw(event);
    }

    static synchronized void send(AmapSceneData trip) throws ReflectiveOperationException {
        if (trip == null) return;
        AmapSceneData event;
        if (trip.type == TRANSIT) {
            event = transit.transit(trip, null, false);
            if (event != null) {
                event = transitNextStation.onTransitFrame(event, android.os.SystemClock.elapsedRealtime());
            }
        } else if (trip.type == WALK) {
            event = transit.walk(trip);
            if (event != null && event.details != null
                    && event.details.optLong(AmapTransitOwnership.DETAIL_TAKEOVER, 0L) > 0L) {
                transitNextStation.reset();
            }
        } else {
            event = trip;
        }
        if (event != null) sendRaw(event);
    }

    private static void sendRaw(AmapSceneData trip) throws ReflectiveOperationException {
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Context context = (Context) thread.getMethod("currentApplication").invoke(null);
        if (context == null) {
            return;
        }
        Intent event = new Intent(ACTION).setPackage(Config.TARGET_PKG)
                .putExtra("sent_at", android.os.SystemClock.elapsedRealtime())
                .putExtra("type", trip.type).putExtra("end", trip.end)
                .putExtra("title", trip.title).putExtra("body", trip.body)
                .putExtra("meters", trip.meters).putExtra("seconds", trip.seconds)
                .putExtra("percent", trip.percent)
                .putExtra("transit_nodes", trip.transitNodes)
                .putExtra("transit_index", trip.transitIndex);
        if (trip.details != null) event.putExtra("details", trip.details.toString());
        if (trip.arrow != null) {
            event.putExtra("arrow", trip.arrow);
        }
        BroadcastOptions options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true);
        context.sendBroadcast(event, null, options.toBundle());
    }
}
