/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.content.ContentResolver;
import android.net.Uri;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/**
 * 让「设备 → 通知 → 流体云」设置页在非 ColorOS 环境下也能正常打开并显示开关。
 */
final class FluidSettingsGate {

    private static final String TAG = "OHealthBridge.Fluid";

    private static final Set<String> SWITCH_KEYS = new HashSet<>(Arrays.asList(
            "metis_strengthen_service_toggle",
            "key_com_coloros_sceneservice",
            "fluid_seeding_enable_wizard"
    ));

    private static final String UMS_AUTHORITY = "com.oplus.pantanal.ums.settings";
    private static final String UMS_METHOD = "query_brand_list";
    private static final String UMS_RESULT_KEY = "result";

    private static volatile boolean brandListLoggedOnce;
    private static volatile boolean appListLoggedOnce;

    private FluidSettingsGate() {
    }

    static void install(ClassLoader cl, XposedInterface xp) {
        hookLoadData(cl, xp);
        hookSwitches(cl, xp);
        hookTransport(cl, xp);
        hookUmsProvider(cl, xp);
        hookNetwork(cl, xp);
        StartActivityGuard.install(cl, xp);
        InAppFluidDetailPage.installHooks(cl, xp);
    }

    private static void hookLoadData(ClassLoader cl, XposedInterface xp) {
        try {
            final Class<?> vm = Class.forName(
                    "com.heytap.health.watch.notification.impl.ui.FluidViewModel", false, cl);
            final Class<?> handle = Class.forName("androidx.lifecycle.SavedStateHandle", false, cl);
            final Class<?> cont = Class.forName("kotlin.coroutines.Continuation", false, cl);

            Method loadData;
            try {
                loadData = FluidMethods.resolve(cl, "settingsLoad", vm.getName(), "loadData",
                        Object.class, handle, cont);
            } catch (ReflectiveOperationException missing) {
                loadData = OHealthCompat.findFirstMethod(vm, new String[]{"r", "s"}, handle, cont);
            }
            if (loadData == null) {
                for (Method m : vm.getDeclaredMethods()) {
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 2 && pts[0] == handle && pts[1] == cont
                            && m.getReturnType() == Object.class) {
                        m.setAccessible(true);
                        loadData = m;
                        break;
                    }
                }
            }
            if (loadData == null) {
                throw new NoSuchMethodException("FluidViewModel#loadData/r/s");
            }

            xp.hook(loadData).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object uiData = FluidUiFactory.build(cl);
                    if (uiData != null) {
                        Xp.log(TAG, "[GATE] FluidViewModel#loadData -> injected FluidUiData");
                        return uiData;
                    }
                    Xp.log(TAG, "loadData: inject failed, falling back to original");
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "hooked loadData : FluidViewModel#loadData (decisive)");
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP FluidViewModel#loadData: " + t.getClass().getSimpleName());
        }
    }

    private static void hookSwitches(ClassLoader cl, XposedInterface xp) {
        try {
            final Class<?> secure = Class.forName("com.oplus.providers.AppSettings$Secure", false, cl);
            final Method getInt = secure.getDeclaredMethod(
                    "getInt", ContentResolver.class, String.class, int.class);
            getInt.setAccessible(true);
            xp.hook(getInt).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object key = chain.getArg(1);
                    if (key instanceof String && SWITCH_KEYS.contains(key)) {
                        Xp.log(TAG, "[GATE] Secure.getInt(" + key + ") -> 1");
                        return 1;
                    }
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "hooked switch get : AppSettings$Secure#getInt");

            try {
                final Method putInt = secure.getDeclaredMethod(
                        "putInt", ContentResolver.class, String.class, int.class);
                putInt.setAccessible(true);
                xp.hook(putInt).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object key = chain.getArg(1);
                        if (key instanceof String && SWITCH_KEYS.contains(key)) {
                            Xp.log(TAG, "[GATE] Secure.putInt(" + key + ") -> true (not persisted)");
                            return Boolean.TRUE;
                        }
                        return chain.proceed();
                    }
                });
                Xp.log(TAG, "hooked switch put : AppSettings$Secure#putInt");
            } catch (Throwable t) {
                Xp.log(TAG, "SKIP putInt: " + t.getClass().getSimpleName());
            }
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP AppSettings$Secure: " + t.getClass().getSimpleName() + ", trying uh1.d");
            try {
                final Method getInt = FluidMethods.resolve(cl, "secure", "uh1.d", "a", int.class,
                        ContentResolver.class, String.class, int.class);
                if (getInt.getReturnType() == int.class) {
                    getInt.setAccessible(true);
                    xp.hook(getInt).intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            final Object key = chain.getArg(1);
                            if (key instanceof String && SWITCH_KEYS.contains(key)) {
                                Xp.log(TAG, "[GATE] Secure.getInt(" + key + ") -> 1");
                                return 1;
                            }
                            return chain.proceed();
                        }
                    });
                    Xp.log(TAG, "hooked switch get : Secure#getInt");
                }
            } catch (Throwable t2) {
                Xp.log(TAG, "SKIP Secure#getInt: " + t2.getClass().getSimpleName());
            }
        }

        try {
            final Method sysGetInt = android.provider.Settings.Secure.class.getDeclaredMethod(
                    "getInt", ContentResolver.class, String.class, int.class);
            sysGetInt.setAccessible(true);
            xp.hook(sysGetInt).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object key = chain.getArg(1);
                    if (key instanceof String && SWITCH_KEYS.contains(key)) {
                        return 1;
                    }
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "hooked switch get : Settings$Secure#getInt");
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP Settings$Secure#getInt: " + t.getClass().getSimpleName());
        }

        try {
            final Class<?> vm = Class.forName(
                    "com.heytap.health.watch.notification.impl.ui.FluidViewModel", false, cl);
            final Method getMainSwitch = vm.getDeclaredMethod("getMainSwitch");
            getMainSwitch.setAccessible(true);
            xp.hook(getMainSwitch).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) {
                    Xp.log(TAG, "[GATE] FluidViewModel#getMainSwitch -> true");
                    return Boolean.TRUE;
                }
            });
            Xp.log(TAG, "hooked main switch: FluidViewModel#getMainSwitch");
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP FluidViewModel#getMainSwitch: " + t.getClass().getSimpleName());
        }
    }

    private static void hookTransport(ClassLoader cl, XposedInterface xp) {
        try {
            final Class<?> apis = Class.forName(
                    "com.heytap.health.watch.notification.NotificationTransportApis", false, cl);
            final Class<?> callback = Class.forName(
                    "com.heytap.health.watch.notification.INotificationBundleCallback", false, cl);

            final Method getFluidSupportApps = apis.getDeclaredMethod("getFluidSupportApps", callback);
            getFluidSupportApps.setAccessible(true);

            xp.hook(getFluidSupportApps).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) {
                    final Object cb = chain.getArg(0);
                    final Bundle reply = new Bundle();
                    reply.putString("key_fluid_app_list_json", FakeData.fluidAppListJson(cl));

                    if (!appListLoggedOnce) {
                        appListLoggedOnce = true;
                        Xp.log(TAG, "[GATE] getFluidSupportApps -> injecting fake support-app list");
                    }
                    deliver(cb, reply);
                    return null;
                }
            });
            Xp.log(TAG, "hooked transport : NotificationTransportApis#getFluidSupportApps");
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP getFluidSupportApps: " + t.getClass().getSimpleName());
        }
    }

    private static void deliver(Object callback, Bundle bundle) {
        if (callback == null) {
            Xp.log(TAG, "deliver: callback is null");
            return;
        }
        for (Class<?> c = callback.getClass(); c != null; c = c.getSuperclass()) {
            try {
                final Method m = c.getDeclaredMethod("onResult", Bundle.class);
                m.setAccessible(true);
                m.invoke(callback, bundle);
                return;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable t) {
                Xp.log(TAG, "deliver onResult failed: " + t);
                return;
            }
        }
        Xp.log(TAG, "deliver: onResult(Bundle) not found on " + callback.getClass().getName());
    }

    private static void hookUmsProvider(ClassLoader cl, XposedInterface xp) {
        try {
            final Class<?> cr = ContentResolver.class;
            final Method call = cr.getDeclaredMethod(
                    "call", Uri.class, String.class, String.class, Bundle.class);
            call.setAccessible(true);

            xp.hook(call).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object uriArg = chain.getArg(0);
                    final Object methodArg = chain.getArg(1);

                    if (UMS_METHOD != methodArg && !UMS_METHOD.equals(methodArg)) {
                        return chain.proceed();
                    }
                    if (!(uriArg instanceof Uri)) {
                        return chain.proceed();
                    }
                    if (!UMS_AUTHORITY.equals(((Uri) uriArg).getAuthority())) {
                        return chain.proceed();
                    }

                    final Bundle reply = new Bundle();
                    reply.putString(UMS_RESULT_KEY, FakeData.brandListJson(cl));
                    if (!brandListLoggedOnce) {
                        brandListLoggedOnce = true;
                        Xp.log(TAG, "[GATE] ContentResolver.call(" + UMS_AUTHORITY
                                + "#" + UMS_METHOD + ") -> injecting fake brand list");
                    }
                    return reply;
                }
            });
            Xp.log(TAG, "hooked provider  : ContentResolver#call (ums.settings)");
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP ContentResolver#call: " + t.getClass().getSimpleName());
        }
    }

    private static void hookNetwork(ClassLoader cl, XposedInterface xp) {
        try {
            final Class<?> util = Class.forName("com.heytap.health.base.network.NetworkUtil", false, cl);
            final Method isNetworkEnable = util.getDeclaredMethod("isNetworkEnable");
            isNetworkEnable.setAccessible(true);
            xp.hook(isNetworkEnable).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) {
                    Xp.log(TAG, "[GATE] NetworkUtil#isNetworkEnable -> true");
                    return Boolean.TRUE;
                }
            });
            Xp.log(TAG, "hooked network   : NetworkUtil#isNetworkEnable");
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP NetworkUtil#isNetworkEnable: " + t.getClass().getSimpleName());
        }
    }
}
