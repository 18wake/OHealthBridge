/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.widget.Toast;

import java.lang.reflect.Method;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/**
 * 兜住因 ColorOS 组件缺失导致的跳转崩溃。
 */
final class CrashGuard {

    private static final String TAG = "OHealthBridge.Fluid";
    private static final String NOTIFY_MGR_PACKAGE = "com.oplus.notificationmanager";

    private static volatile boolean toastShown;

    private CrashGuard() {
    }

    static void install(ClassLoader cl, XposedInterface xp) {
        hookStartActivity(xp);
    }

    private static void hookStartActivity(XposedInterface xp) {
        try {
            final Method startActivity = Activity.class.getDeclaredMethod(
                    "startActivity", Intent.class);
            startActivity.setAccessible(true);

            xp.hook(startActivity).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object intentArg = chain.getArg(0);
                    if (!(intentArg instanceof Intent)) {
                        return chain.proceed();
                    }
                    final Intent intent = (Intent) intentArg;

                    if (!isNotifyMgrIntent(intent)) {
                        return chain.proceed();
                    }

                    final Object self = chain.getThisObject();
                    final Context ctx = self instanceof Activity
                            ? ((Activity) self).getApplicationContext()
                            : OHealthCompat.appContext();

                    Xp.log(TAG, "[GUARD] blocked jump to absent component: " + intent.getAction()
                            + " (" + intent.getPackage() + ")");

                    notifyUnavailable(ctx, intent);
                    return null;
                }
            });
            Xp.log(TAG, "hooked guard    : Activity#startActivity");
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP Activity#startActivity: " + t.getClass().getSimpleName());
        }
    }

    private static boolean isNotifyMgrIntent(Intent intent) {
        if (NOTIFY_MGR_PACKAGE.equals(intent.getPackage())) {
            return true;
        }
        final String action = intent.getAction();
        return action != null && action.startsWith("oplus.fluid.");
    }

    private static void notifyUnavailable(Context ctx, Intent intent) {
        final boolean isMain = intent.getAction() != null
                && intent.getAction().startsWith("oplus.fluid.");
        final String msg = isMain
                ? "该页面由 ColorOS 通知管理提供，当前系统不可用"
                : "应用详情页由 ColorOS 通知管理提供，当前系统不可用";

        Xp.log(TAG, "[GUARD] " + msg);
        if (ctx == null || toastShown) {
            return;
        }
        toastShown = true;
        try {
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Xp.log(TAG, "toast failed: " + t.getClass().getSimpleName());
        }
    }

    @SuppressWarnings("unused")
    private static Context unwrap(Context ctx) {
        Context cur = ctx;
        while (cur instanceof ContextWrapper && !(cur instanceof Activity)) {
            final Context base = ((ContextWrapper) cur).getBaseContext();
            if (base == null || base == cur) {
                break;
            }
            cur = base;
        }
        return cur;
    }
}
