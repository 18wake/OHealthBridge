package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.app.NotificationManager;

import org.json.JSONException;
import org.json.JSONObject;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** 高德进程侧，只把路线总剩余时间和距离加到它原本发布的导航通知。 */
public final class AmapRouteSource {
    public static final String AMAP_PACKAGE = "com.autonavi.minimap";
    static final String EXTRA_DISTANCE = "dev.ohealth.bridge.amap.remaining_distance_m";
    static final String EXTRA_TIME = "dev.ohealth.bridge.amap.remaining_time_s";
    private static final String TAG = "OHealthBridge.AmapRoute";
    private static final String FOCUS_PARAM = "miui.focus.param";
    private static final String DEVICE_BASE = "com.amap.bundle.wearable.connect.third.xiaomi.";
    private static final ThreadLocal<Progress> PENDING = new ThreadLocal<>();
    private static int lastSourceStatus = -1;

    private AmapRouteSource() {
    }

    public static void install(XposedInterface framework) {
        boolean notificationHook = Xp.hookMethod(NotificationManager.class, "notify",
                new Class<?>[]{int.class, Notification.class}, new Xp.MethodHook() {
                    @Override
                    protected Object before(XposedInterface.Chain chain) {
                        Progress progress = PENDING.get();
                        if (progress == null) {
                            return PROCEED;
                        }
                        Notification notification = (Notification) chain.getArg(1);
                        if (notification != null && notification.extras != null
                                && notification.extras.containsKey(FOCUS_PARAM)) {
                            notification.extras.putInt(EXTRA_DISTANCE, progress.distanceMeters);
                            notification.extras.putInt(EXTRA_TIME, progress.timeSeconds);
                        }
                        return PROCEED;
                    }
                });
        if (!notificationHook) {
            Xp.log(TAG, "route_notification_hook_failed");
            return;
        }
        boolean footRide = hookSender(framework, "XIAOMIFootRideConnectDevice");
        boolean general = hookSender(framework, "XIAOMIConnectDevice");
        Xp.log(TAG, "route_source_hooks foot_ride=" + footRide + " general=" + general);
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
            int distance = source.optInt("route_remain_dist", -1);
            int time = source.optInt("route_remain_time", -1);
            return distance >= 0 && time >= 0 ? new Progress(distance, time) : null;
        } catch (JSONException e) {
            return null;
        }
    }

    private static final class Progress {
        final int distanceMeters;
        final int timeSeconds;

        Progress(int distanceMeters, int timeSeconds) {
            this.distanceMeters = distanceMeters;
            this.timeSeconds = timeSeconds;
        }
    }
}
