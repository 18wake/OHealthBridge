/* Intercepts jumps to the OPPO notification manager's private fluid-cloud detail
 * page and redirects them to the in-app per-app toggle page.
 * Adapted from FluidCloudBridge (MIT), com.oppohealth.fluidcloud.MainHook.
 */
package dev.ohealth.bridge.fluid;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;

import java.lang.reflect.Method;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/**
 * 官方流体云设置页点击应用项 → 启动 com.oplus.notificationmanager 私有详情页
 * （两个 action 变体），非 ColorOS 手机上组件不存在 → ActivityNotFoundException 闪退。
 *
 * 主拦截点：{@link Instrumentation#execStartActivity}（动态匹配 Intent 参数位置）；
 * 备份拦截点：OPPO 健康 BaseActivity#startActivity。
 * 命中后改跳 OPPO 健康应用内的 {@link InAppFluidDetailPage}。
 */
final class StartActivityGuard {

    private static final String TAG = "OHealthBridge.Fluid";

    private static final String OPPO_NMS_PKG = "com.oplus.notificationmanager";
    private static final String ACTION_MAIN =
            "oplus.fluid.seeding.settings.main";
    private static final String ACTION_DETAIL =
            "com.oplus.notificationmanager.action.activity.FLUID_SEED_SERVICE_SETTING_APP_DETAIL";

    private StartActivityGuard() {
    }

    static void install(ClassLoader cl, XposedInterface xp) {
        hookInstrumentation(xp);
        hookBaseActivity(cl, xp);
    }

    private static void hookInstrumentation(XposedInterface xp) {
        try {
            final Class<?> instr = Instrumentation.class;
            for (final Method m : instr.getDeclaredMethods()) {
                if (!"execStartActivity".equals(m.getName())) {
                    continue;
                }
                final Class<?>[] params = m.getParameterTypes();
                int foundIntentIdx = -1;
                for (int i = 0; i < params.length; i++) {
                    if (params[i] == Intent.class) {
                        foundIntentIdx = i;
                        break;
                    }
                }
                if (foundIntentIdx < 0) {
                    continue;
                }
                final int intentIndex = foundIntentIdx;
                final boolean returnsActivityResult =
                        m.getReturnType() == Instrumentation.ActivityResult.class;
                xp.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        boolean intercepted = false;
                        Context whoCtx = null;
                        String appPkg = null;
                        try {
                            final Object intentObj = chain.getArg(intentIndex);
                            if (intentObj instanceof Intent
                                    && isOppoFluidDetailIntent((Intent) intentObj)) {
                                intercepted = true;
                                appPkg = extractAppPkg((Intent) intentObj);
                                final Object who = chain.getArg(0);
                                whoCtx = who instanceof Context ? (Context) who : null;
                                Xp.log(TAG, "[GUARD] execStartActivity intercept, appPkg=" + appPkg);
                            }
                        } catch (Throwable t) {
                            Xp.log(TAG, "[GUARD] instr inspect error: " + t);
                        }
                        if (intercepted) {
                            redirect(whoCtx, appPkg);
                            return returnsActivityResult ? cancelResult() : null;
                        }
                        return chain.proceed();
                    }
                });
                Xp.log(TAG, "hooked guard : Instrumentation#execStartActivity/"
                        + params.length + " (intentIdx=" + intentIndex + ")");
            }
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP guard Instrumentation: " + t.getClass().getSimpleName());
        }
    }

    private static void hookBaseActivity(ClassLoader cl, XposedInterface xp) {
        try {
            final Class<?> base = Class.forName(
                    "com.heytap.health.base.base.BaseActivity", false, cl);
            for (final Method m : base.getDeclaredMethods()) {
                if (!"startActivity".equals(m.getName())
                        || m.getParameterTypes().length != 1
                        || m.getParameterTypes()[0] != Intent.class) {
                    continue;
                }
                xp.hook(m).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        boolean intercepted = false;
                        Context selfCtx = null;
                        String appPkg = null;
                        try {
                            final Object arg0 = chain.getArg(0);
                            if (arg0 instanceof Intent
                                    && isOppoFluidDetailIntent((Intent) arg0)) {
                                intercepted = true;
                                appPkg = extractAppPkg((Intent) arg0);
                                final Object self = chain.getThisObject();
                                selfCtx = self instanceof Context ? (Context) self : null;
                                Xp.log(TAG, "[GUARD] BaseActivity intercept, appPkg=" + appPkg);
                            }
                        } catch (Throwable t) {
                            Xp.log(TAG, "[GUARD] base inspect error: " + t);
                        }
                        if (intercepted) {
                            redirect(selfCtx, appPkg);
                            return null;
                        }
                        return chain.proceed();
                    }
                });
                Xp.log(TAG, "hooked guard : BaseActivity#startActivity");
            }
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP guard BaseActivity: " + t.getClass().getSimpleName());
        }
    }

    /** 命中后直接在健康进程内弹出应用内二级详情页（无跨应用跳转动画）。 */
    private static void redirect(Context ctx, String appPkg) {
        if (appPkg == null || ctx == null) {
            return;
        }
        try {
            InAppFluidDetailPage.show(ctx, ctx.getClassLoader(), appPkg);
        } catch (Throwable t) {
            Xp.log(TAG, "[GUARD] open in-app detail failed: " + t);
        }
    }

    private static boolean isOppoFluidDetailIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        final String action = intent.getAction();
        final boolean actionMatch = ACTION_MAIN.equals(action) || ACTION_DETAIL.equals(action);
        return actionMatch && OPPO_NMS_PKG.equals(intent.getPackage());
    }

    /** 详情页 intent 的 extras 里带目标应用包名（先查 key_item_detail/flag_service_id，再兜底扫描顶层 String）。 */
    private static String extractAppPkg(Intent intent) {
        try {
            final android.os.Bundle detail = intent.getBundleExtra("key_item_detail");
            if (detail != null) {
                final String id = detail.getString("flag_service_id");
                if (id != null && !id.isEmpty()) {
                    return id;
                }
            }
            final android.os.Bundle extras = intent.getExtras();
            if (extras == null) {
                return null;
            }
            for (final String key : extras.keySet()) {
                final Object v = extras.get(key);
                if (v instanceof String && isValidAppPkg((String) v)) {
                    return (String) v;
                }
            }
            Xp.log(TAG, "[GUARD] extractAppPkg null, keys=" + extras.keySet());
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Package-like check for the extras fallback scan; allows a flag_service_id colon suffix. */
    private static boolean isValidAppPkg(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        final int colon = s.indexOf(':');
        final String pkg = colon >= 0 ? s.substring(0, colon) : s;
        if (colon >= 0) {
            final String suffix = s.substring(colon + 1);
            if (suffix.isEmpty() || suffix.indexOf(':') >= 0) {
                return false;
            }
            for (int i = 0; i < suffix.length(); i++) {
                final char c = suffix.charAt(i);
                if (!isAsciiLetterOrDigit(c) && c != '_' && c != '-' && c != '.') {
                    return false;
                }
            }
        }
        int dotCount = 0;
        boolean segmentStart = true;
        for (int i = 0; i < pkg.length(); i++) {
            final char c = pkg.charAt(i);
            if (c == '.') {
                if (segmentStart) {
                    return false;
                }
                dotCount++;
                segmentStart = true;
            } else if (segmentStart) {
                if (!isAsciiLetter(c)) {
                    return false;
                }
                segmentStart = false;
            } else if (!isAsciiLetterOrDigit(c) && c != '_') {
                return false;
            }
        }
        return dotCount > 0 && !segmentStart;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9');
    }

    /** execStartActivity 正常返回一个 ActivityResult；构造一个"取消"结果绕过真实启动。 */
    private static Object cancelResult() {
        return new Instrumentation.ActivityResult(0, null);
    }
}
