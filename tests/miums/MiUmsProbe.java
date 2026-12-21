package dev.ohealth.bridge;

import android.content.ContentResolver;
import android.net.Uri;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.lang.reflect.Method;
import io.github.libxposed.api.XposedInterface;

/** 仅隔离实验使用，不进入正常构建。禁止记录通知内容和导航目的地。 */
public final class MiUmsProbe {
    private static void event(String name) {
        Log.i("MiUmsProbe", name);
    }

    public static void install(ClassLoader cl, String process, boolean enabled) {
        event("start " + process + " fluid=" + enabled);
        try {
            for (Method m : ContentResolver.class.getDeclaredMethods()) {
                String name = m.getName();
                if (!name.equals("query") && !name.equals("call") && !name.equals("openFileDescriptor")) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 0 || (p[0] != Uri.class && p[0] != String.class)) continue;
                Xp.hookMethod(m, new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain c, Object result) {
                        Object arg = c.getArg(0);
                        String authority = arg instanceof Uri ? ((Uri)arg).getAuthority() : (String)arg;
                        if (authority != null && authority.startsWith("com.oplus.pantanal.ums."))
                            event(name + " " + authority + " result=" + (result != null));
                        return result;
                    }
                });
            }
        } catch (Throwable e) { event("resolver unavailable"); }
        observe(cl, "pantanal.internal.datachannel.d", "b", 6, "sdk_channel");
        observe(cl, "com.heytap.health.watch.commonnotification.HeytapNotificationListenerService",
                "onNotificationPosted", 2, "amap_post");
        observe(cl, "com.heytap.health.watch.commonnotification.HeytapNotificationListenerService",
                "onNotificationRemoved", -1, "amap_remove");
    }

    private static void observe(ClassLoader cl, String cls, String method, int count, String label) {
        int installed = 0;
        try {
            for (Method m : Class.forName(cls, false, cl).getDeclaredMethods()) {
                if (!method.equals(m.getName()) || (count >= 0 && m.getParameterCount() != count)) continue;
                if (m.getParameterCount() == 0) continue;
                if (Xp.hookMethod(m, new Xp.MethodHook() {
                    @Override protected Object before(XposedInterface.Chain c) {
                        Object arg = c.getArg(0);
                        if (label.equals("sdk_channel")) event(label);
                        else if (arg instanceof StatusBarNotification
                                && "com.autonavi.minimap".equals(((StatusBarNotification)arg).getPackageName())) {
                            StatusBarNotification sbn = (StatusBarNotification)arg;
                            event(label + " ongoing=" + sbn.isOngoing());
                        }
                        return PROCEED;
                    }
                })) installed++;
            }
        } catch (Throwable e) { event(label + " unavailable"); }
        event("installed " + label + "=" + installed);
    }
}
