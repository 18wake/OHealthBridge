package dev.ohealth.bridge.fluid;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

import java.io.File;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/**
 * 复用 OPPO 健康原生 BreenoAdviceActivity / BreenoAdviceFragment 作为流体云按应用详情页：
 * - 100% 原生页面切换动画、COUIToolbar 顶栏与返回按钮、深浅色主题
 * - 100% 原生 COUIPreferenceFragment 列表按压反馈与 COUISwitchPreference 开关
 * 仅当 Intent 携带 {@link #EXTRA_PKG} 时激活，不影响原生 BreenoAdviceActivity 功能。
 */
final class InAppFluidDetailPage {

    private static final String TAG = "OHealthBridge.Fluid";
    private static final String DISABLED_DIR = "ohealth_fluid_disabled";

    private static final String EXTRA_PKG = "ohu_fluid_detail_pkg";
    private static final String EXTRA_NAME = "ohu_fluid_detail_name";

    private static final String ACTIVITY_CLS =
            "com.heytap.health.watch.notification.impl.ui.BreenoAdviceActivity";
    private static final String FRAGMENT_CLS =
            "com.heytap.health.watch.notification.impl.ui.BreenoAdviceFragment";
    private static final long WATCH_GATE_RETRY_MS = 3_000L;
    private static final int WATCH_GATE_MAX_RETRIES = 20;

    private static volatile boolean sWatchGateHooked;
    private static volatile boolean sWatchGateRetryScheduled;
    private static volatile int sWatchGateRetryCount;

    private InAppFluidDetailPage() {
    }

    private static File markerFile(Context ctx, String pkg) {
        Context app = ctx.getApplicationContext();
        if (app == null) {
            app = ctx;
        }
        final File dir = new File(app.getFilesDir(), DISABLED_DIR);
        // Hex encoding is collision-free (unlike ':'/'/' -> '_').
        final byte[] bytes = pkg.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        final StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return new File(dir, sb.toString());
    }

    private static File legacyMarkerFile(Context ctx, String pkg) {
        Context app = ctx.getApplicationContext();
        if (app == null) {
            app = ctx;
        }
        final File dir = new File(app.getFilesDir(), DISABLED_DIR);
        final String safe = pkg.replace(':', '_').replace('/', '_').replace("..", "_");
        return new File(dir, safe);
    }

    static boolean isAppEnabled(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) {
            return true;
        }
        return !markerFile(ctx, pkg).exists() && !legacyMarkerFile(ctx, pkg).exists();
    }

    static void setAppEnabled(Context ctx, String pkg, boolean enabled) {
        if (ctx == null || pkg == null || pkg.isEmpty()) {
            return;
        }
        try {
            final File f = markerFile(ctx, pkg);
            if (enabled) {
                if (f.exists()) {
                    f.delete();
                }
                final File legacy = legacyMarkerFile(ctx, pkg);
                if (legacy.exists()) {
                    legacy.delete();
                }
            } else {
                final File dir = f.getParentFile();
                if (dir != null && !dir.exists()) {
                    dir.mkdirs();
                }
                f.createNewFile();
            }
        } catch (Throwable t) {
            Xp.log(TAG, "[UI] setAppEnabled failed: " + t);
        }
    }

    static void show(Context ctx, ClassLoader cl, String idOrPkg) {
        if (ctx == null || idOrPkg == null || idOrPkg.isEmpty()) {
            return;
        }
        final String[] resolved = FakeData.resolveByIdOrPkg(cl, idOrPkg);
        final String hostPkg = resolved[0].isEmpty() ? idOrPkg : resolved[0];
        String appName = resolved[1].isEmpty() ? hostPkg : resolved[1];

        if (appName.equals(hostPkg)) {
            try {
                final PackageManager pm = ctx.getPackageManager();
                final String realPkg = hostPkg.contains(":") ? ctx.getPackageName() : hostPkg;
                final ApplicationInfo ai = pm.getApplicationInfo(realPkg, 0);
                final CharSequence label = pm.getApplicationLabel(ai);
                if (label != null && label.length() > 0) {
                    appName = label.toString();
                }
            } catch (Throwable ignored) {
            }
        }

        final Intent intent = new Intent();
        intent.setClassName(ctx.getPackageName(), ACTIVITY_CLS);
        intent.putExtra(EXTRA_PKG, hostPkg);
        intent.putExtra(EXTRA_NAME, appName);
        if (!(ctx instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        ctx.startActivity(intent);
    }

    /** 设置页相关 hook 只需装在主进程（BreenoAdviceActivity/Fragment 所在进程）。 */
    static void installHooks(ClassLoader cl, XposedInterface xp) {
        hookFragmentShowScreen(cl, xp);
    }

    /**
     * 手表出口门控必须装在实际发卡进程（com.heytap.health:transport），
     * 而不是设置页所在的主进程；由 FluidGates.install 对所有进程调用。
     */
    static void installWatchSendGate(final ClassLoader cl, final XposedInterface xp) {
        if (sWatchGateHooked) {
            return;
        }
        if (hookWatchSendGate(cl, xp)) {
            return;
        }
        synchronized (InAppFluidDetailPage.class) {
            if (sWatchGateHooked || sWatchGateRetryScheduled
                    || sWatchGateRetryCount >= WATCH_GATE_MAX_RETRIES) {
                return;
            }
            sWatchGateRetryScheduled = true;
            sWatchGateRetryCount++;
        }
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    synchronized (InAppFluidDetailPage.class) {
                        sWatchGateRetryScheduled = false;
                    }
                    if (!sWatchGateHooked) {
                        installWatchSendGate(cl, xp);
                    }
                }
            }, WATCH_GATE_RETRY_MS);
        } catch (Throwable t) {
            synchronized (InAppFluidDetailPage.class) {
                sWatchGateRetryScheduled = false;
            }
            Xp.log(TAG, "Schedule watch send gate retry failed: " + t.getClass().getSimpleName());
        }
    }

    /**
     * 统一在手表流体云注入出口（ExternalFluidCloudInjector#doInject，由 DexKit 自动定位）门控：
     * 仅拦截发往手表的流体云卡片，绝不干扰手机系统通知；自动覆盖所有现有及未来新增应用。
     */
    private static boolean hookWatchSendGate(ClassLoader cl, XposedInterface xp) {
        synchronized (InAppFluidDetailPage.class) {
            if (sWatchGateHooked) {
                return true;
            }
        }
        try {
            final Object[] resolved = OHealthCompat.resolveDoInject(cl);
            if (resolved == null || !(resolved[1] instanceof Method)) {
                Xp.log(TAG, "SKIP watch send gate: doInject not resolved");
                return false;
            }
            final Method doInject = (Method) resolved[1];
            synchronized (InAppFluidDetailPage.class) {
                if (sWatchGateHooked) {
                    return true;
                }
                sWatchGateHooked = true;
            }
            xp.hook(doInject).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    boolean blocked = false;
                    String blockedPkg = null;
                    try {
                        final Object arg0 = chain.getArg(0);
                        if (arg0 instanceof Bundle) {
                            final Bundle b = (Bundle) arg0;
                            String pkg = b.getString("sbn_package");
                            if (pkg == null || pkg.isEmpty()) {
                                final Bundle fd = b.getBundle("fluid_data");
                                if (fd != null) {
                                    pkg = fd.getString("KEY_DATA_SOURCE_PKG");
                                }
                            }
                            final Context ctx = OHealthCompat.appContext();
                            if (ctx != null && pkg != null && !pkg.isEmpty()
                                    && !isAppEnabled(ctx, pkg)) {
                                blocked = true;
                                blockedPkg = pkg;
                            }
                        }
                    } catch (Throwable t) {
                        Xp.log(TAG, "[GATE] watch send gate check failed: " + t);
                    }
                    if (blocked) {
                        Xp.log(TAG, "[GATE] doInject blocked disabled app: " + blockedPkg);
                        return null;
                    }
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "hooked gate    : " + doInject.getDeclaringClass().getName()
                    + "#" + doInject.getName());
            return true;
        } catch (Throwable t) {
            sWatchGateHooked = false;
            Xp.log(TAG, "SKIP watch send gate: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static void hookFragmentShowScreen(final ClassLoader cl, XposedInterface xp) {
        try {
            final Class<?> frag = Class.forName(FRAGMENT_CLS, false, cl);
            final Class<?> screenCls = Class.forName("androidx.preference.PreferenceScreen", false, cl);
            Method target = null;
            for (Method m : frag.getDeclaredMethods()) {
                if (!m.isSynthetic()
                        && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == screenCls) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                Xp.log(TAG, "SKIP BreenoAdviceFragment: no (PreferenceScreen) method");
                return;
            }
            target.setAccessible(true);

            xp.hook(target).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Activity activity = null;
                    Object screen = null;
                    String hostPkg = null;
                    String appName = null;
                    try {
                        final Object fragment = chain.getThisObject();
                        screen = chain.getArg(0);
                        if (fragment != null && screen != null) {
                            final Object actObj = fragment.getClass().getMethod("getActivity").invoke(fragment);
                            if (actObj instanceof Activity) {
                                final Activity act = (Activity) actObj;
                                final Intent intent = act.getIntent();
                                if (intent != null) {
                                    final String pkg = intent.getStringExtra(EXTRA_PKG);
                                    if (pkg != null && !pkg.isEmpty()) {
                                        activity = act;
                                        hostPkg = pkg;
                                        appName = intent.getStringExtra(EXTRA_NAME);
                                        if (appName == null || appName.isEmpty()) {
                                            appName = hostPkg;
                                        }
                                    }
                                }
                            }
                        }
                    } catch (Throwable t) {
                        Xp.log(TAG, "[DETAIL] inspect detail intent failed: " + t);
                    }

                    if (activity != null && hostPkg != null) {
                        try {
                            applyNativeTitle(activity, appName);
                            buildNativePreferences(activity, cl, screen, hostPkg, appName);
                            return null;
                        } catch (Throwable t) {
                            Xp.log(TAG, "[DETAIL] buildNativePreferences failed: " + t);
                        }
                    }
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "hooked detail  : BreenoAdviceFragment#" + target.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "SKIP BreenoAdviceFragment: " + t.getClass().getSimpleName());
        }
    }

    private static void applyNativeTitle(Activity activity, String title) {
        activity.setTitle(title);
        final View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (decor != null) {
            setToolbarTitleRecursive(decor, title);
        }
    }

    private static void setToolbarTitleRecursive(View view, String title) {
        if (view.getClass().getName().endsWith("Toolbar")) {
            try {
                view.getClass().getMethod("setTitle", CharSequence.class).invoke(view, title);
            } catch (Throwable ignored) {
            }
        }
        if (view instanceof ViewGroup) {
            final ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                setToolbarTitleRecursive(vg.getChildAt(i), title);
            }
        }
    }

    private static void buildNativePreferences(
            final Activity activity, ClassLoader cl, Object screen, final String hostPkg, String appName)
            throws Throwable {
        screen.getClass().getMethod("removeAll").invoke(screen);

        final Class<?> catCls = Class.forName(
                "com.coui.appcompat.preference.COUIPreferenceCategory", false, cl);
        final Class<?> prefCls = Class.forName(
                "com.coui.appcompat.preference.COUIPreference", false, cl);
        final Class<?> switchPrefCls = Class.forName(
                "com.coui.appcompat.preference.COUISwitchPreference", false, cl);
        final Class<?> basePrefCls = Class.forName(
                "androidx.preference.Preference", false, cl);
        final Method addPrefToScreen = screen.getClass().getMethod("addPreference", basePrefCls);

        // 1) 应用信息分类
        final Object infoCat = newCouiPref(catCls, activity);
        addPrefToScreen.invoke(screen, infoCat);

        final Object infoPref = newCouiPref(prefCls, activity);
        infoPref.getClass().getMethod("setTitle", CharSequence.class).invoke(infoPref, appName);
        infoPref.getClass().getMethod("setSummary", CharSequence.class).invoke(infoPref, hostPkg);
        infoPref.getClass().getMethod("setSelectable", boolean.class).invoke(infoPref, false);
        final Drawable icon = loadAppIcon(activity, hostPkg);
        if (icon != null) {
            infoPref.getClass().getMethod("setIcon", Drawable.class).invoke(infoPref, icon);
        }
        infoCat.getClass().getMethod("addPreference", basePrefCls).invoke(infoCat, infoPref);

        // 2) 通知开关分类
        final Object swCat = newCouiPref(catCls, activity);
        addPrefToScreen.invoke(screen, swCat);

        final Object swPref = newCouiPref(switchPrefCls, activity);
        swPref.getClass().getMethod("setTitle", CharSequence.class)
                .invoke(swPref, "流体云通知同步");
        swPref.getClass().getMethod("setSummary", CharSequence.class)
                .invoke(swPref, "开启后，将此应用的焦点通知同步到手表流体云");
        swPref.getClass().getMethod("setPersistent", boolean.class)
                .invoke(swPref, false);
        swPref.getClass().getMethod("setChecked", boolean.class)
                .invoke(swPref, isAppEnabled(activity, hostPkg));

        final Class<?> listenerCls = Class.forName(
                "androidx.preference.Preference$OnPreferenceChangeListener", false, cl);
        final Object listener = Proxy.newProxyInstance(
                cl,
                new Class<?>[]{listenerCls},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if (method.getDeclaringClass() == Object.class) {
                            String name = method.getName();
                            if ("equals".equals(name)) {
                                return Boolean.valueOf(args != null && args.length > 0 && proxy == args[0]);
                            }
                            if ("hashCode".equals(name)) {
                                return Integer.valueOf(System.identityHashCode(proxy));
                            }
                            if ("toString".equals(name)) {
                                return "OHealthBridge$PrefChangeListener";
                            }
                            return null;
                        }
                        if ("onPreferenceChange".equals(method.getName())
                                && args != null && args.length >= 2
                                && args[1] instanceof Boolean) {
                            final boolean checked = ((Boolean) args[1]).booleanValue();
                            setAppEnabled(activity, hostPkg, checked);
                            Xp.log(TAG, "[UI] native switch " + hostPkg + " -> " + checked);
                            return Boolean.TRUE;
                        }
                        return Boolean.FALSE;
                    }
                });
        swPref.getClass().getMethod("setOnPreferenceChangeListener", listenerCls)
                .invoke(swPref, listener);
        swCat.getClass().getMethod("addPreference", basePrefCls).invoke(swCat, swPref);
    }

    private static Object newCouiPref(Class<?> cls, Context ctx) throws Throwable {
        try {
            return cls.getConstructor(Context.class, AttributeSet.class).newInstance(ctx, null);
        } catch (NoSuchMethodException ignored) {
            return cls.getConstructor(Context.class).newInstance(ctx);
        }
    }

    private static Drawable loadAppIcon(Context ctx, String hostPkg) {
        try {
            final PackageManager pm = ctx.getPackageManager();
            final String realPkg = hostPkg.contains(":") ? ctx.getPackageName() : hostPkg;
            final Drawable raw = pm.getApplicationIcon(pm.getApplicationInfo(realPkg, 0));
            final int size = Math.round(40 * ctx.getResources().getDisplayMetrics().density);
            final Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            final Canvas canvas = new Canvas(bmp);
            raw.setBounds(0, 0, size, size);
            raw.draw(canvas);
            return new BitmapDrawable(ctx.getResources(), bmp);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
