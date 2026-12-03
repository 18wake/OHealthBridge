package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.app.NotificationManager;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.atomic.AtomicBoolean;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** 在高德进程读取导航数据，并随它原本发布的导航通知转发必要字段。 */
public final class AmapRouteSource {
    public static final String AMAP_PACKAGE = "com.autonavi.minimap";
    static final String EXTRA_DISTANCE = "dev.ohealth.bridge.amap.remaining_distance_m";
    static final String EXTRA_TIME = "dev.ohealth.bridge.amap.remaining_time_s";
    static final String EXTRA_PROGRESS = "dev.ohealth.bridge.amap.route_progress_percent";
    private static final String TAG = "OHealthBridge.AmapRoute";
    private static final String FOCUS_PARAM = "miui.focus.param";
    private static final String DEVICE_BASE = "com.amap.bundle.wearable.connect.third.xiaomi.";
    private static final ThreadLocal<Progress> PENDING = new ThreadLocal<>();
    private static final AtomicBoolean NATIVE_DRIVE_SEEN = new AtomicBoolean();
    private static final AtomicBoolean NATIVE_FOOT_RIDE_SEEN = new AtomicBoolean();
    private static int lastSourceStatus = -1;

    private AmapRouteSource() {
    }

    public static void install(XposedInterface framework) {
        AmapSceneSource.install();
        observeNativeFormats();
        boolean simpleNotify = hookNotification(1, int.class, Notification.class);
        boolean taggedNotify = hookNotification(2, String.class, int.class, Notification.class);
        if (!simpleNotify && !taggedNotify) {
            Xp.log(TAG, "route_notification_hook_failed");
            return;
        }
        boolean footRide = hookSender(framework, "XIAOMIFootRideConnectDevice");
        boolean general = hookSender(framework, "XIAOMIConnectDevice");
        Xp.log(TAG, "route_source_hooks foot_ride=" + footRide + " general=" + general);
    }

    private static boolean hookNotification(int notificationArg, Class<?>... types) {
        return Xp.hookMethod(NotificationManager.class, "notify", types, new Xp.MethodHook() {
            @Override
            protected Object before(XposedInterface.Chain chain) {
                Progress progress = PENDING.get();
                if (progress != null) {
                    Notification notification = (Notification) chain.getArg(notificationArg);
                    if (notification != null && notification.extras != null
                            && notification.extras.containsKey(FOCUS_PARAM)) {
                        notification.extras.putInt(EXTRA_DISTANCE, progress.distanceMeters);
                        notification.extras.putInt(EXTRA_TIME, progress.timeSeconds);
                        notification.extras.putInt(EXTRA_PROGRESS, progress.percent);
                    }
                }
                return PROCEED;
            }
        });
    }

    private static void observeNativeFormats() {
        boolean driving = false;
        boolean footRide = false;
        try {
            Class<?> formatter = Xp.findClass(
                    "com.amap.bundle.wearable.connect.config.drive.DriveLiveViewMsgFormatterForOppo");
            driving = Xp.hookMethod(formatter, "a", new Class<?>[]{JSONObject.class},
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            JSONObject data = (JSONObject) chain.getArg(0);
                            if (!NATIVE_DRIVE_SEEN.get() && data != null && data.has("intentEntity")
                                    && NATIVE_DRIVE_SEEN.compareAndSet(false, true)) {
                                Xp.log(TAG, "native_drive_payload_seen");
                            }
                            return result;
                        }
                    });
        } catch (ClassNotFoundException ignored) {
            // APK 变更时继续使用小米导航通知。
        }
        try {
            Class<?> formatter = Xp.findClass(
                    "com.amap.bundle.wearable.connect.third.oppostorage.OPPOFootRideSharedStorageDevice");
            footRide = Xp.hookMethod(formatter, "a", new Class<?>[]{String.class}, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    if (!NATIVE_FOOT_RIDE_SEEN.get() && result instanceof String) {
                        String payload = (String) result;
                        if (payload.length() <= 65536) {
                            try {
                                JSONObject data = new JSONObject(payload);
                                if (data.optJSONObject("eventBody") != null
                                        && NATIVE_FOOT_RIDE_SEEN.compareAndSet(false, true)) {
                                    Xp.log(TAG, "native_foot_ride_payload_seen");
                                }
                            } catch (JSONException ignored) {
                                // 无结构化数据时只保留原返回值。
                            }
                        }
                    }
                    return result;
                }
            });
        } catch (ClassNotFoundException ignored) {
            // APK 变更时继续使用小米导航通知。
        }
        Xp.log(TAG, "native_format_observers drive=" + driving + " foot_ride=" + footRide);
    }

    private static boolean hookSender(XposedInterface framework, String className) {
        try {
            Class<?> sender = Xp.findClass(DEVICE_BASE + className);
            Class<?> callback = Xp.findClass(
                    "com.amap.bundle.wearable.connect.sdk.inter.IDeviceSendCallback");
            framework.hook(Xp.findMethodExact(sender, "send", String.class, callback))
                    .intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            Progress previous = PENDING.get();
                            Progress progress = parse((String) chain.getArg(0));
                            int state = progress == null ? 0 : 1;
                            if (state != lastSourceStatus) {
                                lastSourceStatus = state;
                                Xp.log(TAG, state == 1 ? "route_metrics_available" : "route_metrics_missing");
                            }
                            if (progress == null) {
                                PENDING.remove();
                            } else {
                                PENDING.set(progress);
                            }
                            try {
                                return chain.proceed();
                            } finally {
                                if (previous == null) {
                                    PENDING.remove();
                                } else {
                                    PENDING.set(previous);
                                }
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            Xp.log(TAG, "route_source_hook_failed " + className + " " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static Progress parse(String data) {
        if (data == null || data.length() > 65536) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(data);
            JSONObject message = root.optJSONObject("message");
            JSONObject source = message == null ? root : message;
            int remainDist = source.optInt("route_remain_dist", -1);
            int remainLength = source.optInt("route_remain_length", -1);
            int distance = remainDist >= 0 ? remainDist : remainLength;
            int time = source.optInt("route_remain_time", -1);
            if (distance < 0 || time < 0) {
                return null;
            }
            int percent = routeProgress(source.optInt("route_total_dist", -1), remainDist);
            if (percent < 0 && distance == remainLength) {
                percent = routeProgress(source.optInt("route_total_length", -1), remainLength);
            }
            return new Progress(distance, time, percent);
        } catch (JSONException e) {
            return null;
        }
    }

    static int routeProgress(int totalMeters, int remainingMeters) {
        if (totalMeters <= 0 || remainingMeters < 0 || remainingMeters > totalMeters) {
            return -1;
        }
        return (int) ((totalMeters - remainingMeters) * 100L / totalMeters);
    }

    private static final class Progress {
        final int distanceMeters;
        final int timeSeconds;
        final int percent;

        Progress(int distanceMeters, int timeSeconds, int percent) {
            this.distanceMeters = distanceMeters;
            this.timeSeconds = timeSeconds;
            this.percent = percent;
        }
    }
}
