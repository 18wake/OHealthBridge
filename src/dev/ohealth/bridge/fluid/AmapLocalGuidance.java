package dev.ohealth.bridge.fluid;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import dalvik.system.InMemoryDexClassLoader;
import org.json.JSONObject;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.net.URLDecoder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** 观察高德自行生成的路线通知和驾车导航语音文本。 */
final class AmapLocalGuidance {
    private static final AtomicBoolean DRIVE_SEEN = new AtomicBoolean();
    private static final AtomicBoolean TRANSIT_SEEN = new AtomicBoolean();
    private static final AtomicLong TRANSIT_NOTICE_SESSION = new AtomicLong();
    private static volatile Object drivingPresenter;
    private static final AtomicBoolean OBSERVER_REGISTERED = new AtomicBoolean();
    private static volatile boolean drivingPage;
    private static AmapSceneData lastCue;
    private static int arrowId = -1;
    private static byte[] arrowPng;
    private static int routeMeters = -1;
    private static int routeSeconds = -1;
    private static int routePercent = -1;
    private static long lastRouteUpdate;
    private static volatile long lastEngineEvent;
    private static int cueManeuverId = -1;
    private static int engineManeuverId = -1;
    private static int engineSegmentDistance = -1;
    private static String engineNextRoad = "";
    private static long lastSegmentEvent;

    private AmapLocalGuidance() {
    }

    static void install() {
        boolean notification = hookRouteNotification();
        boolean drive = hookDrivingAudio();
        boolean image = hookDrivingImage();
        boolean page = hookDrivingPage();
        Xp.log(AmapSceneSource.TAG, "local_guidance route_notice=" + notification + " drive_audio=" + drive
                + " drive_image=" + image + " drive_page=" + page);
    }

    private static boolean hookRouteNotification() {
        try {
            Class<?> adapter = Xp.findClass(
                    "com.autonavi.minimap.route.common.notification.NotificationServiceAdapter");
            Class<?> notice = Xp.findClass("com.autonavi.bundle.routecommon.api.IRouteNotification");
            Method title = notice.getMethod("getTitle");
            Method content = notice.getMethod("getContent");
            for (Method m : adapter.getDeclaredMethods()) {
                String name = m.getName();
                if (name.startsWith("cancel") || "removeNotification".equals(name) || "clear".equals(name)) {
                    Xp.hookMethod(m, new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            long session = TRANSIT_NOTICE_SESSION.get();
                            if (session > 0L) {
                                AmapSceneSource.sendTransitEndForSession(session, "route_notice_cancel");
                            }
                            return result;
                        }
                    });
                }
            }
            return Xp.hookMethod(adapter, "notify", new Class<?>[]{notice}, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    Object data = chain.getArg(0);
                    if (data != null) {
                        try {
                            AmapSceneData trip = AmapSceneData.fromNotification(
                                    AmapFluidBridge.clean((String) title.invoke(data)),
                                    AmapFluidBridge.clean((String) content.invoke(data)), true);
                            if (trip != null && trip.type == AmapSceneSource.TRANSIT) {
                                publish(trip, TRANSIT_SEEN, "route_notice");
                                if (!trip.end) {
                                    TRANSIT_NOTICE_SESSION.set(AmapSceneSource.transitSession());
                                }
                            }
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            Xp.log(AmapSceneSource.TAG, "route_notice_skipped " + e.getClass().getSimpleName());
                        }
                    }
                    return PROCEED;
                }
            });
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private static boolean hookDrivingAudio() {
        try {
            Class<?> presenter = Xp.findClass("com.amap.bundle.drive.common.basepage.AjxRouteCarNaviBasePresenter");
            Class<?> manager = Xp.findClass("com.amap.bundle.audio.AudioPlayerManager");
            Class<?> task = Xp.findClass("com.amap.bundle.audio.api.playback.AudioPlayTask");
            Class<?> speech = Xp.findClass("com.amap.bundle.audio.api.playback.AudioPlayTTSTask");
            boolean start = Xp.hookMethod(presenter, "onStart", new Class<?>[0], new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    drivingPresenter = chain.getThisObject();
                    return PROCEED;
                }
            });
            boolean end = Xp.hookMethod(presenter, "onDestroy", new Class<?>[0], new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    if (drivingPresenter == chain.getThisObject()) {
                        drivingPresenter = null;
                        clearDrivingState();
                        publish(AmapSceneData.end(AmapSceneSource.DRIVE), DRIVE_SEEN, "drive_end");
                    }
                    return PROCEED;
                }
            });
            return start && end && Xp.hookMethod(manager, "playAudio", new Class<?>[]{int.class, task},
                    new Xp.MethodHook() {
                        @Override
                        protected Object before(XposedInterface.Chain chain) {
                            Object data = chain.getArg(1);
                            if (drivingPresenter != null && speech.isInstance(data)) {
                                Object value;
                                try {
                                    value = FluidMethods.uniqueField(speech, String.class, false).get(data);
                                } catch (ReflectiveOperationException ignored) {
                                    value = Xp.getObjectField(data, "l");
                                }
                                if (value instanceof String) {
                                    AmapSceneData trip = AmapSceneData.fromDrivingCue((String) value);
                                    if (trip != null && SystemClock.elapsedRealtime() - lastEngineEvent > 5000L) {
                                        publishCue(trip);
                                    }
                                }
                            }
                            return PROCEED;
                        }
                    });
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static boolean hookDrivingPage() {
        try {
            Class<?> label = Xp.findClass("com.autonavi.minimap.ajx3.widget.view.Label");
            return Xp.hookMethod(label, "setText", new Class<?>[]{String.class}, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    Object context = Xp.getObjectField(chain.getThisObject(), "mAjxContext");
                    Object path = context == null ? null : Xp.callMethod(context, "getJsPath");
                    if (isDrivingPage(path)) {
                        drivingPage = true;
                        requestEngineObserver();
                    }
                    if (path instanceof String && ((String) path).startsWith("path://amap_bundle_busnavi/")) {
                        AmapSceneSource.onTransitNavigationLabel(context, chain.getArg(0));
                    }
                    return PROCEED;
                }
            });
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static boolean isDrivingPage(Object path) {
        if (!(path instanceof String)) {
            return false;
        }
        String page = ((String) path).toLowerCase(java.util.Locale.ROOT);
        return page.contains("carnavi") || page.contains("car_navi") || page.contains("drivenavi");
    }

    private static boolean hookDrivingImage() {
        try {
            Class<?> type = Xp.findClass("com.autonavi.minimap.ajx3.widget.property.ResLoadHelper$ResType");
            Class<?> helper = Xp.findClass("com.autonavi.minimap.ajx3.widget.property.ResLoadHelper");
            Method image = DexKitResolver.amapMethod(helper, "a", type, boolean.class, String.class,
                    String.class, Object.class, int.class, int.class);
            if (image == null) return false;
            return Xp.hookMethod(image, new Xp.MethodHook() {
                @Override
                protected Object before(XposedInterface.Chain chain) {
                    if (!(chain.getArg(4) instanceof Bitmap)) return PROCEED;
                    try {
                        String path = URLDecoder.decode(String.valueOf(chain.getArg(3)), "UTF-8");
                        String root = "path://amap_bundle_drive/ajx_modules/amap_bundle_lib_drivecommon/src/img/sou";
                        int start = path.indexOf(root);
                        if (start < 0) return PROCEED;
                        Object context;
                        try {
                            context = FluidMethods.uniqueField(helper, Xp.findClass(
                                    "com.autonavi.minimap.ajx3.context.AjxContext"), false)
                                    .get(chain.getThisObject());
                        } catch (ReflectiveOperationException ignored) {
                            context = Xp.getObjectField(chain.getThisObject(), "a");
                        }
                        Object jsPath = context == null ? null : Xp.callMethod(context, "getJsPath");
                        if (!isDrivingPage(jsPath)) return PROCEED;
                        drivingPage = true;
                        requestEngineObserver();
                        int end = path.indexOf(".webp", start + root.length());
                        if (end < 0) return PROCEED;
                        String id = path.substring(start + root.length(), end).replaceFirst("@[1-4]x$", "");
                        if (!id.matches("[0-9]{1,3}")) return PROCEED;
                        Bitmap image = (Bitmap) chain.getArg(4);
                        if (image.isRecycled() || image.getWidth() > 512 || image.getHeight() > 512) return PROCEED;
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        if (image.compress(Bitmap.CompressFormat.PNG, 100, out) && out.size() <= 65536) {
                            acceptArrow(Integer.parseInt(id), out.toByteArray());
                        }
                    } catch (Exception ignored) {
                    }
                    return PROCEED;
                }
            });
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static void requestEngineObserver() {
        if (!OBSERVER_REGISTERED.compareAndSet(false, true)) return;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
            try {
                Class<?> manager = Xp.findClass("com.autonavi.jni.eyrie.amap.tbt.NaviManager");
                Class<?> receiver = Xp.findClass("com.autonavi.jni.eyrie.amap.tbt.NaviEventReceiver");
                byte[] dex = Base64.decode(AmapProbeObserverDex.DATA, Base64.DEFAULT);
                ClassLoader loader = new InMemoryDexClassLoader(ByteBuffer.wrap(dex), receiver.getClassLoader());
                Class<?> observer = loader.loadClass("dev.ohealth.bridge.amap.probe.EngineObserver");
                Consumer<String> listener = new Consumer<String>() {
                    @Override public void accept(String event) { handleEngineEvent(event); }
                };
                Object instance = observer.getConstructor(Consumer.class).newInstance(listener);
                manager.getMethod("registerEventReceiver", receiver).invoke(manager.getMethod("getInstance").invoke(null), instance);
                Xp.log(AmapSceneSource.TAG, "drive_engine_registered");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                OBSERVER_REGISTERED.set(false);
                Xp.log(AmapSceneSource.TAG, "drive_engine_failed " + e.getClass().getSimpleName());
            }
            }
        });
    }

    private static void handleEngineEvent(String event) {
        if (!drivingPage || event == null || event.length() > 65536) return;
        try {
            JSONObject root = new JSONObject(event);
            int eventType = root.optInt("eventType", -1);
            if (eventType == 1) {
                lastEngineEvent = SystemClock.elapsedRealtime();
                updateRoute(root.optInt("routeTotalDist", -1), root.optInt("routeRemainDist", -1),
                        root.optInt("routeRemainTime", -1));
                updateSegment(root.optInt("curManeuverID", -1), root.optInt("segmentRemainDist", -1),
                        root.optString("nextRouteName", ""));
                publishProgressIfDue();
                return;
            }
            if (eventType != 3) return;
            lastEngineEvent = SystemClock.elapsedRealtime();
            int distance = root.optInt("remainSegmentLen", -1);
            String tip = root.optString("tip", "");
            if (distance < 0 || tip.isEmpty()) return;
            String turn = FluidTemplateRouter.turnLabel(tip);
            String road = tip.replaceFirst("^.*?[，,]\\s*", "");
            if (road.equals(tip)) road = "";
            AmapSceneData trip = turn.isEmpty() ? null : new AmapSceneData(AmapSceneSource.DRIVE,
                    false, distance + "米 " + turn, road, -1, -1, -1);
            if (trip != null) publishEngineCue(trip, root.optInt("maneuverID", -1), distance);
        } catch (org.json.JSONException ignored) {
        }
    }

    private static int cueArrowId(AmapSceneData trip) {
        String turn = FluidTemplateRouter.turnLabel(trip.title);
        if ("左转".equals(turn)) return 2;
        if ("右转".equals(turn)) return 3;
        if ("左前方".equals(turn) || "向左前方".equals(turn) || "左前".equals(turn)) return 4;
        if ("右前方".equals(turn) || "向右前方".equals(turn) || "右前".equals(turn)) return 5;
        return -1;
    }

    private static synchronized void clearDrivingState() {
        drivingPage = false;
        lastCue = null;
        arrowId = -1;
        arrowPng = null;
        routeMeters = -1;
        routeSeconds = -1;
        routePercent = -1;
        lastRouteUpdate = 0;
        lastEngineEvent = 0;
        cueManeuverId = -1;
        engineManeuverId = -1;
        engineSegmentDistance = -1;
        engineNextRoad = "";
        lastSegmentEvent = 0;
    }

    private static synchronized void updateRoute(int total, int remaining, int seconds) {
        if (remaining < 0 || seconds < 0) return;
        routeMeters = remaining;
        routeSeconds = seconds;
        routePercent = AmapRouteSource.routeProgress(total, remaining);
    }

    private static synchronized void publishProgressIfDue() {
        long now = SystemClock.elapsedRealtime();
        if (lastCue != null && now - lastRouteUpdate >= 5_000L) {
            lastRouteUpdate = now;
            publish(withArrow(lastCue), DRIVE_SEEN, "drive_progress");
        }
    }

    private static synchronized void publishEngineCue(AmapSceneData trip, int maneuverId, int distance) {
        long now = SystemClock.elapsedRealtime();
        if (maneuverId == engineManeuverId && engineSegmentDistance >= 0
                && now - lastSegmentEvent < 3000L) {
            String road = engineNextRoad.isEmpty() ? trip.body : "进入" + engineNextRoad;
            trip = new AmapSceneData(AmapSceneSource.DRIVE, false,
                    engineSegmentDistance + "米 " + FluidTemplateRouter.turnLabel(trip.title),
                    road, -1, -1, -1);
        }
        if (lastCue != null && maneuverId == cueManeuverId && trip.body.equals(lastCue.body)
                && now - lastRouteUpdate < 5_000L) {
            return;
        }
        cueManeuverId = maneuverId;
        publishCue(trip);
    }

    private static synchronized void updateSegment(int maneuverId, int distance, String nextRoad) {
        long now = SystemClock.elapsedRealtime();
        if (distance < 0 || maneuverId < 0) {
            return;
        }
        engineManeuverId = maneuverId;
        engineSegmentDistance = distance;
        engineNextRoad = AmapFluidBridge.clean(nextRoad);
        lastSegmentEvent = now;
        String turn;
        switch (maneuverId) {
            case 2: turn = "左转"; break;
            case 3: turn = "右转"; break;
            case 4: turn = "左前方"; break;
            case 5: turn = "右前方"; break;
            default:
                turn = lastCue != null && maneuverId == cueManeuverId
                        ? FluidTemplateRouter.turnLabel(lastCue.title) : "";
                break;
        }
        if (turn.isEmpty()) {
            return;
        }
        String road = engineNextRoad.isEmpty() ? "" : "进入" + engineNextRoad;
        boolean turnChanged = maneuverId != cueManeuverId;
        boolean roadChanged = lastCue == null || !road.equals(lastCue.body);
        boolean distanceChanged = lastCue == null
                || FluidTemplateRouter.distanceMeters(lastCue.title, "") != distance;
        if (!turnChanged && !roadChanged && (!distanceChanged || now - lastRouteUpdate < 5_000L)) return;
        cueManeuverId = maneuverId;
        AmapSceneData trip = new AmapSceneData(AmapSceneSource.DRIVE, false,
                distance + "米 " + turn, road, -1, -1, -1);
        publishCue(trip);
    }

    private static synchronized void publishCue(AmapSceneData trip) {
        lastCue = trip;
        lastRouteUpdate = SystemClock.elapsedRealtime();
        publish(withArrow(trip), DRIVE_SEEN, "drive_audio");
    }

    private static synchronized void acceptArrow(int id, byte[] png) {
        if (arrowId == id && Arrays.equals(arrowPng, png)) {
            return;
        }
        arrowId = id;
        arrowPng = png;
        if (lastCue != null && cueArrowId(lastCue) == id) {
            publish(withArrow(lastCue), DRIVE_SEEN, "drive_image");
            Xp.log(AmapSceneSource.TAG, "drive_original_arrow id=" + id + " bytes=" + png.length);
        }
    }

    private static AmapSceneData withArrow(AmapSceneData trip) {
        byte[] png = cueArrowId(trip) == arrowId && arrowId >= 0 ? arrowPng : null;
        return new AmapSceneData(trip.type, trip.end, trip.title, trip.body, routeMeters,
                routeSeconds, routePercent, png, trip.transitNodes, trip.transitIndex);
    }

    private static void publish(AmapSceneData trip, AtomicBoolean seen, String source) {
        try {
            AmapSceneSource.send(trip.withDetails(new JSONObject().put("source", "engine")));
            if (!trip.end && seen.compareAndSet(false, true)) {
                Xp.log(AmapSceneSource.TAG, "local_event " + source);
            }
        } catch (ReflectiveOperationException | RuntimeException | org.json.JSONException e) {
            Xp.log(AmapSceneSource.TAG, "local_event_skipped " + e.getClass().getSimpleName());
        }
    }
}
