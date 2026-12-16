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

    private FluidSettingsGate() {
    }

    static void install(ClassLoader cl, XposedInterface xp) {
        hookSwitches(cl, xp);
        hookUmsProvider(cl, xp);
        StartActivityGuard.install(cl, xp);
        InAppFluidDetailPage.installHooks(cl, xp);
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
                final Class<?> obfSecure = Class.forName("uh1.d", false, cl);
                final Method getInt = obfSecure.getDeclaredMethod(
                        "a", ContentResolver.class, String.class, int.class);
                getInt.setAccessible(true);
                xp.hook(getInt).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        final Object key = chain.getArg(1);
                        if (key instanceof String && SWITCH_KEYS.contains(key)) {
                            Xp.log(TAG, "[GATE] uh1.d.a(" + key + ") -> 1");
                            return 1;
                        }
                        return chain.proceed();
                    }
                });
                Xp.log(TAG, "hooked switch get : uh1.d#a");
            } catch (Throwable t2) {
                Xp.log(TAG, "SKIP uh1.d#a: " + t2.getClass().getSimpleName());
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
}
