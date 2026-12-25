package dev.ohealth.bridge.miums;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.security.CodeSource;
import java.util.Collections;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import org.json.JSONObject;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.fluid.FluidMethods;
import dev.ohealth.bridge.fluid.FluidSettingsHooks;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;

/**
 * P0：由模块提供 UMS 的插件资源与缺失的 ColorOS 兼容类，让健康继续运行原生预加载。
 *
 * <p>本类只处理插件资产、系统兼容和原生初始化。业务决策、UPK 下发和 UIData 注入在后续阶段接入。</p>
 */
public final class VirtualUmsBootstrap {
    private static final String TAG = "OHealthBridge.MiUms";
    private static final java.util.concurrent.CopyOnWriteArrayList<StandardTreeBuilder> TREE_BUILDERS =
            new java.util.concurrent.CopyOnWriteArrayList<StandardTreeBuilder>();

    public static void registerStandardTreeBuilder(StandardTreeBuilder builder) {
        if (builder != null) {
            TREE_BUILDERS.addIfAbsent(builder);
        }
    }
    private static final String MODULE_PACKAGE = "dev.ohealth.bridge";
    private static final String UMS_PACKAGE = "com.oplus.pantanal.ums";
    private static final String[] PLUGIN_LOADERS = {
            "com.oplus.seedling.sdk.plugin.classloader.SeedlingClassLoader",
            "com.oplus.seedling.sdk.plugin.classloader.a"
    };
    private static final ThreadLocal<Boolean> RESOLVING = new ThreadLocal<>();
    private static final Set<String> MISSING_LOGGED = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Set<String> CARD_ENGINE_HOOKED =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Map<Object, Object> STANDARD_PARSE_CALLBACKS =
            Collections.synchronizedMap(new WeakHashMap<Object, Object>());

    private static volatile java.util.Properties plugin = new java.util.Properties();
    private static volatile String configClass = "f8.t5";
    private static volatile String configMethod = "b";
    private static volatile String proxyClass = "z5.d";
    private static volatile java.util.Set<String> managerClasses =
            new java.util.HashSet<>(java.util.Arrays.asList("x5.b0", "x5.d0", "x5.g0"));

    private static String pluginMethod(String key, String fallback) {
        String hit = plugin.getProperty("hook." + key, "");
        return hit.startsWith(proxyClass + "#") ? hit.substring(hit.indexOf('#') + 1) : fallback;
    }

    private static volatile boolean sInstalled;
    private static volatile boolean sT5Hooked;
    private static volatile String sModulePath;

    private VirtualUmsBootstrap() {
    }

    public static synchronized void install(ClassLoader appCl, XposedInterface xp) {
        if (sInstalled || appCl == null || xp == null) {
            return;
        }
        if (Targets.coreDex() != null) {
            plugin = Targets.coreDex().fluidHooks;
            String config = plugin.getProperty("hook.systemConfig", "");
            if (config.contains("#")) {
                configClass = config.substring(0, config.indexOf('#'));
                configMethod = config.substring(config.indexOf('#') + 1);
            }
            String managers = plugin.getProperty("hook.managers");
            if (managers != null) managerClasses = new java.util.HashSet<>(java.util.Arrays.asList(managers.split(",")));
            String proxy = plugin.getProperty("hook.proxy", "");
            if (proxy.contains("#")) proxyClass = proxy.substring(0, proxy.indexOf('#'));
        }
        sInstalled = true;
        log("P0 install");
        int ok = 0;
        ok += installResolver(xp);
        ok += hookPluginClassLoader(appCl, xp);
        ok += hookSystemConfigId(appCl, xp);
        ok += hookSeedlingSupport(appCl, xp);
        ok += hookAbilityGate(appCl, xp);
        ok += hookPhoneFluidSupport(appCl, xp);
        ok += hookStandardEngine(appCl, xp);
        ok += hookOsUtils(appCl, xp);
        ok += hookPluginBootstrap(appCl, xp);
        ok += hookPluginReadonly(appCl, xp);
        Diag.record("miums_p0", "installed steps=" + ok);
        log("P0 hooks installed=" + ok);
    }

    private static void log(String message) {
        Xp.log(TAG, message);
    }

    private static boolean isOplusProvided(String name) {
        if (name == null) {
            return false;
        }
        return name.startsWith("com.oplus.") || name.startsWith("com.oppo.")
                || name.startsWith("oplus.")
                || (name.startsWith("android.") && (name.contains(".Oplus") || name.contains(".Oppo")));
    }

    /** 健康自己的类优先，加载失败时只为缺失的 OPPO 类型回落到模块内的兼容类。 */
    private static int installResolver(XposedInterface xp) {
        try {
            Method load = ClassLoader.class.getDeclaredMethod("loadClass", String.class, boolean.class);
            load.setAccessible(true);
            xp.hook(load).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    String name = (String) chain.getArg(0);
                    try {
                        Object result = chain.proceed();
                        if (result instanceof Class<?>) {
                            patchCardEngineClass(name, (Class<?>) result, xp);
                        }
                        if (configClass.equals(name)) {
                            patchSystemConfig(result);
                        }
                        return result;
                    } catch (Throwable primary) {
                        if (!isOplusProvided(name) || Boolean.TRUE.equals(RESOLVING.get())) {
                            throw primary;
                        }
                        RESOLVING.set(Boolean.TRUE);
                        try {
                            Class<?> fallback = Class.forName(name, false,
                                    VirtualUmsBootstrap.class.getClassLoader());
                            log("platform fallback=" + name);
                            return fallback;
                        } catch (Throwable ignored) {
                            throw primary;
                        } finally {
                            RESOLVING.set(Boolean.FALSE);
                        }
                    }
                }
            });
            log("resolver installed");
            return 1;
        } catch (Throwable t) {
            log("resolver failed " + t);
            return 0;
        }
    }

    private static int hookPluginClassLoader(ClassLoader appCl, XposedInterface xp) {
        for (String className : PLUGIN_LOADERS) {
            try {
                Class<?> loaderClass = Class.forName(className, false, appCl);
                Method target = null;
                for (Class<?> current = loaderClass; current != null && target == null;
                     current = current.getSuperclass()) {
                    for (Method method : current.getDeclaredMethods()) {
                        if (method.getName().equals("loadClass") && method.getParameterCount() == 1
                                && method.getParameterTypes()[0] == String.class) {
                            target = method;
                            break;
                        }
                    }
                }
                if (target == null) {
                    continue;
                }
                target.setAccessible(true);
                xp.hook(target).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        String name = (String) chain.getArg(0);
                        try {
                            Object loaded = chain.proceed();
                            if (loaded instanceof Class<?>) {
                                if (configClass.equals(name)) patchSystemConfig(loaded);
                                patchCardEngineClass(name, (Class<?>) loaded, xp);
                            }
                            return loaded;
                        } catch (Throwable primary) {
                            if (!isOplusProvided(name)) {
                                throw primary;
                            }
                            try {
                                Class<?> fallback = Class.forName(name, true,
                                        VirtualUmsBootstrap.class.getClassLoader());
                                log("plugin class fallback=" + name);
                                return fallback;
                            } catch (Throwable missing) {
                                if (MISSING_LOGGED.add(name)) {
                                    log("plugin fallback miss=" + name);
                                }
                                throw primary;
                            }
                        }
                    }
                });
                log("plugin loader hooked " + className);
                return 1;
            } catch (Throwable ignored) {
            }
        }
        log("plugin loader not found");
        return 0;
    }

    /**
     * 插件用该方法生成系统配置 ID。Lite 的原始实现读取 ColorOS 字体扩展字段，小米的
     * Configuration 没这层结构，所以在此换成真实显示参数的稳定编码。
     */
    private static int hookSystemConfigId(ClassLoader appCl, XposedInterface xp) {
        try {
            Class<?> type = Class.forName(configClass, false, appCl);
            patchSystemConfig(type);
            return sT5Hooked ? 1 : 0;
        } catch (Throwable t) {
            log("waiting for plugin config " + configClass);
            return 0;
        }
    }

    private static synchronized void patchSystemConfig(Object loadedClass) {
        if (sT5Hooked || !(loadedClass instanceof Class<?>)) {
            return;
        }
        Class<?> type = (Class<?>) loadedClass;
        if (!configClass.equals(type.getName())) {
            return;
        }
        try {
            for (Method method : type.getDeclaredMethods()) {
                if (!method.getName().equals(configMethod) || method.getParameterCount() != 1
                        || method.getParameterTypes()[0] != Context.class
                        || method.getReturnType() != String.class) {
                    continue;
                }
                method.setAccessible(true);
                Xp.getInterface().hook(method).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) {
                        Context context = (Context) chain.getArg(0);
                        return stableSystemConfig(context);
                    }
                });
                sT5Hooked = true;
                log("plugin config hooked " + configClass + "#" + configMethod);
                return;
            }
        } catch (Throwable t) {
            log("plugin config patch failed " + t);
        }
    }

    private static String stableSystemConfig(Context context) {
        if (context == null) {
            return "420-false-zh_CN-0-0-0-1-0";
        }
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        android.content.res.Configuration config = context.getResources().getConfiguration();
        boolean night = (config.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        String locale = config.locale == null ? "und" : config.locale.toString();
        return metrics.densityDpi + "-" + night + "-" + locale
                + "-0-0-0-" + config.getLayoutDirection() + "-" + config.orientation;
    }

    private static int hookSeedlingSupport(ClassLoader appCl, XposedInterface xp) {
        try {
            Class<?> type = Class.forName("com.oplus.seedling.sdk.SeedlingSdk", false, appCl);
            int count = 0;
            for (Method method : type.getDeclaredMethods()) {
                if (method.getReturnType() != boolean.class || method.getParameterCount() != 1
                        || method.getParameterTypes()[0] != Context.class) {
                    continue;
                }
                String name = method.getName();
                if (!name.equals("isSupportFluidCloud") && !name.equals("isSeedlingSupport")
                        && !name.equals("isSupportSystemSendIntent")) {
                    continue;
                }
                method.setAccessible(true);
                xp.hook(method).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) {
                        if ("isSupportFluidCloud".equals(name)
                                && FluidSettingsHooks.isSettingsQuery()) {
                            return Boolean.FALSE;
                        }
                        return Boolean.TRUE;
                    }
                });
                count++;
                log("SeedlingSdk." + name + " -> true");
            }
            return count;
        } catch (Throwable t) {
            log("Seedling support hook failed " + t);
            return 0;
        }
    }

    private static int hookAbilityGate(ClassLoader cl, XposedInterface xp) {
        return hookSupport(cl, xp, "ability", "com.heytap.health.watch.notification.t0", "E");
    }

    private static int hookOsUtils(ClassLoader cl, XposedInterface xp) {
        String owner = "com.pantanal.fundation.internal.utils.b";
        return hookSupport(cl, xp, "os14", owner, "a", boolean.class)
                + hookSupport(cl, xp, "os141", owner, "b");
    }

    private static int hookSupport(ClassLoader cl, XposedInterface xp, String key,
                                   String owner, String name, Class<?>... params) {
        try {
            Method method = FluidMethods.resolve(cl, key, owner, name, boolean.class, params);
            xp.hook(method).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain chain) {
                    return Boolean.TRUE;
                }
            });
            log("support hook " + key + " ready " + method.getDeclaringClass().getName());
            return 1;
        } catch (Throwable t) {
            log("support hook " + key + " unavailable " + t.getClass().getSimpleName());
            return 0;
        }
    }

    /**
     * 健康把手表入口配置成 Lite 时，Panta SDK 的 g.a(Configuration) 会显式构造
     * EngineType.LITE。该映射在 seedingConfiguration 为 null 时默认 STANDARD。
     * 只在这个实验开关已启用时隐藏 Lite 配置，让健康加载模块已携带的标准插件和 Flutter 引擎。
     */
    private static int hookStandardEngine(ClassLoader appCl, XposedInterface xp) {
        try {
            Class<?> configuration = Class.forName("pantanal.app.bean.Configuration", false, appCl);
            Class<?> engineType = Class.forName("pantanal.app.seedling.SeedingEngineType", false, appCl);
            Class<?> seedingConfig = configuration.getDeclaredMethod("getSeedingConfiguration").getReturnType();
            @SuppressWarnings({"rawtypes", "unchecked"})
            Object standardEnum = Enum.valueOf((Class<? extends Enum>) engineType, "Standard");
            final Object standardConfig = seedingConfig.getConstructor(engineType)
                    .newInstance(standardEnum);
            for (Method method : configuration.getDeclaredMethods()) {
                if (!method.getName().equals("getSeedingConfiguration")
                        || method.getParameterCount() != 0) {
                    continue;
                }
                method.setAccessible(true);
                xp.hook(method).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) {
                        return standardConfig;
                    }
                });
            }
            Class<?> builder = Class.forName("pantanal.app.bean.Configuration$Builder", false, appCl);
            final Method build = builder.getDeclaredMethod("build");
            build.setAccessible(true);
            final Field field = FluidMethods.uniqueField(configuration, seedingConfig, false);
            field.setAccessible(true);
            xp.hook(build).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    if (result != null) {
                        try {
                            field.set(result, standardConfig);
                        } catch (Throwable t) {
                            log("standard configuration patch failed " + t);
                        }
                    }
                    return result;
                }
            });
            scheduleStandardCardPatch(appCl, xp);
            log("standard engine override installed");
            Diag.record("miums_engine", "standard");
            return 1;
        } catch (Throwable t) {
            log("standard engine override unavailable " + t);
        }
        return 0;
    }

    /**
     * 标准 SDK 的业务类 x5.* 在插件文件复制完成后才加入宿主 ClassLoader。
     * 在后台短暂等待该类可见，再 hook SeedlingManager.u0()，不阻塞健康启动。
     */
    private static void scheduleStandardCardPatch(final ClassLoader appCl,
                                                  final XposedInterface xp) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                java.util.Set<String> names = new java.util.HashSet<>(managerClasses);
                names.add(proxyClass);
                names.add(configClass);
                for (int i = 0; i < 600 && (CARD_ENGINE_HOOKED.size() < names.size() - 1 || !sT5Hooked); i++) {
                    for (String name : names) {
                        if (CARD_ENGINE_HOOKED.contains(name) || (configClass.equals(name) && sT5Hooked)) {
                            continue;
                        }
                        try {
                            Class<?> manager = Class.forName(name, false, appCl);
                            if (configClass.equals(name)) patchSystemConfig(manager);
                            else patchCardEngineClass(name, manager, xp);
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        }, "miums-standard-patch");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * x5.g0 等 SeedlingManager 在插件 ClassLoader 中加载，构造时把引擎类型缓存到字段 I。
     * 在类刚加载、实例尚未创建前替换 u0()，让 EngineViewProxy 按标准版分支创建 t6.g。
     */
    private static synchronized void patchCardEngineClass(String name, Class<?> type,
                                                          XposedInterface xp) {
        if (!(managerClasses.contains(name) || proxyClass.equals(name)) || !CARD_ENGINE_HOOKED.add(name)) {
            return;
        }
        if (proxyClass.equals(name)) {
            hookEngineViewProxyUpdate(type, xp);
            return;
        }
        try {
            Method getter = type.getDeclaredMethod(plugin.getProperty("hook.getter." + name, "u0"));
            Class<?> enumType = getter.getReturnType();
            if (!enumType.isEnum() || !enumType.getName().equals(plugin.getProperty("hook.enum", "x5.c0"))) return;
            Object standardValue = null;
            Object liteValue = null;
            for (Object value : enumType.getEnumConstants()) {
                if ("STANDARD".equals(((Enum<?>) value).name())) standardValue = value;
                if ("LITE".equals(((Enum<?>) value).name())) liteValue = value;
            }
            if (standardValue == null || liteValue == null) return;
            final Object standard = standardValue;
            final Object lite = liteValue;
            getter.setAccessible(true);
            final Method intentGetter = SeedlingCardInfo.intentGetter(type);
            xp.hook(getter).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) {
                    try {
                        SeedlingCardInfo card = SeedlingCardInfo.read(intentGetter.invoke(chain.getThisObject()));
                        boolean useLite = NativeSeedlingClient.useLite(card);
                        log("per-card engine " + name + " service=" + card.serviceId + " lite=" + useLite);
                        return useLite ? lite : standard;
                    } catch (Throwable ignored) {
                        return standard;
                    }
                }
            });
            log("standard card engine hook=" + name);
        } catch (Throwable t) {
            log("standard card engine hook failed " + name + " " + t);
        }
    }

    /**
     * 标准版运行时仍由 x5.b0 承载数据通道回调，但 EngineViewProxy.D() 只处理 Lite 视图，
     * 会在标准视图上打印 “parseData error, lite is null”。标准视图应改走
     * EngineViewProxy.X()，由它调用 Flutter 视图的 updateData（t6.g.k0）。
     */
    private static void hookEngineViewProxyUpdate(Class<?> type, XposedInterface xp) {
        try {
            String view = plugin.getProperty("hook.view", "");
            final Field standardView = view.contains("#")
                    ? FluidMethods.uniqueField(type, Class.forName(view.substring(0, view.indexOf('#')),
                            false, type.getClassLoader()), false) : type.getDeclaredField("b");
            standardView.setAccessible(true);
            Method update = null;
            for (Method method : type.getDeclaredMethods()) {
                if (pluginMethod("update", "X").equals(method.getName()) && method.getParameterCount() == 2
                        && method.getParameterTypes()[0] == String.class) {
                    update = method;
                    break;
                }
            }
            if (update == null) {
                log("standard update method X() not found");
                return;
            }
            update.setAccessible(true);
            final Method standardUpdate = update;
            Method registerCallback = null;
            for (Method method : type.getDeclaredMethods()) {
                if (pluginMethod("callback", "G").equals(method.getName()) && method.getParameterCount() == 1) {
                    registerCallback = method;
                    break;
                }
            }
            if (registerCallback != null) {
                registerCallback.setAccessible(true);
                xp.hook(registerCallback).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        try {
                            Object proxy = chain.getThisObject();
                            if (standardView.get(proxy) != null) {
                                STANDARD_PARSE_CALLBACKS.put(proxy, chain.getArg(0));
                            }
                        } catch (Throwable ignored) {
                        }
                        return chain.proceed();
                    }
                });
            }
            Method legacy = type.getDeclaredMethod(pluginMethod("proxy", "D"), String.class);
            legacy.setAccessible(true);
            xp.hook(legacy).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object proxy = chain.getThisObject();
                    Object view = standardView.get(proxy);
                    Object data = chain.getArg(0);
                    if (view != null && data instanceof String) {
                        try {
                            standardUpdate.invoke(proxy, data, null);
                            Object callback = STANDARD_PARSE_CALLBACKS.remove(proxy);
                            log("standard update routed via EngineViewProxy.X() callback="
                                    + (callback != null));
                            if (callback != null) {
                                deliverStandardSeedlingUIData(callback, (String) data);
                            }
                            return null;
                        } catch (Throwable t) {
                            log("standard update route failed " + t);
                        }
                    }
                    return chain.proceed();
                }
            });
            log("standard data update hook=z5.d.D -> X");
        } catch (Throwable t) {
            log("standard data update hook failed " + t);
        }
    }

    /**
     * 手表通知侧依赖 SeedlingCardImpl 的 parseDataByEngine 回调来取得标题和描述。
     * Standard Flutter 引擎不实现该回调，这里从自建导航页面的 ui_data 字段补出
     * SeedlingUIData，再交回宿主原有的手表流体云发送流程。
     */
    private static void deliverStandardSeedlingUIData(Object callback, String json) {
        try {
            Object targetCallback = callback;
            for (Field field : callback.getClass().getDeclaredFields()) {
                if (field.getType().getName().equals(
                        "com.oplus.seedling.sdk.callback.ParseDataByEngineCallback")) {
                    field.setAccessible(true);
                    Object inner = field.get(callback);
                    if (inner != null) {
                        targetCallback = inner;
                    }
                    break;
                }
            }
            final Object resolvedCallback = targetCallback;
            JSONObject root = new JSONObject(json);
            JSONObject ui = root.optJSONObject("ui_data");
            if (ui == null) {
                log("standard watch data: ui_data missing");
                return;
            }
            final String title = ui.optString("primaryInfo", "").trim();
            String secondary = ui.optString("secondaryInfo", "").trim();
            if (title.isEmpty()) {
                log("standard watch data: primaryInfo empty");
                return;
            }
            boolean navigation = NavigationBusiness.isNavigationSource(root.optJSONObject("options"));
            boolean taobaoFlash = TaobaoStandardTree.isFlashFrame(root);
            boolean expressPickup = ExpressPickupStandardTree.isExpressFrame(root);
            StandardTreeBuilder matchedBuilder = null;
            if (!navigation && !taobaoFlash && !expressPickup) {
                for (StandardTreeBuilder builder : TREE_BUILDERS) {
                    try {
                        if (builder.matches(root)) {
                            matchedBuilder = builder;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            final String des = navigation && secondary.isEmpty() ? "高德导航中" : secondary;
            Object pantanal = null;
            for (Field field : targetCallback.getClass().getDeclaredFields()) {
                if (field.getType().getName().equals("pantanal.app.bean.PantanalUIData")) {
                    field.setAccessible(true);
                    pantanal = field.get(targetCallback);
                    break;
                }
            }
            if (pantanal == null) {
                log("standard watch data: PantanalUIData missing");
                return;
            }
            Object seedling = pantanal.getClass().getMethod("getSeedlingUIData").invoke(pantanal);
            if (seedling == null) {
                log("standard watch data: SeedlingUIData missing");
                return;
            }
            final Object updated = copySeedlingTitleDes(seedling, title, des);
            if (updated == null) {
                log("standard watch data: copy failed");
                return;
            }
            if (navigation) {
                attachNavigationTree(updated, title, des, ui);
            } else if (taobaoFlash) {
                // Taobao flash-buy uses an independent Standard tree: real
                // whitelisted Taobao fields plus its rider image, never
                // navigation wording/icons or the legacy Lite channel.
                byte[] rider = moduleAsset(TaobaoStandardTree.RIDER_ASSET);
                log("standard taobao tree=" + TaobaoStandardTree.attach(updated, ui, rider)
                        + " rider=" + (rider != null));
            } else if (expressPickup) {
                byte[] fallbackLogo = moduleAsset(ExpressPickupStandardTree.FALLBACK_LOGO_ASSET);
                log("standard express tree="
                        + ExpressPickupStandardTree.attach(updated, ui, fallbackLogo)
                        + " logo=" + (fallbackLogo != null)
                        + " d19=" + (ui.has("productWebpB64") || ui.has("productPngB64")));
            } else if (matchedBuilder != null) {
                log("standard registered tree=" + matchedBuilder.attach(updated, ui));
            }
            Runnable task = new Runnable() {
                @Override
                public void run() {
                    try {
                        Method onSuccess = null;
                        for (Method method : resolvedCallback.getClass().getMethods()) {
                            if ("onSuccess".equals(method.getName())
                                    && method.getParameterCount() == 1
                                    && method.getParameterTypes()[0].getName()
                                    .endsWith("SeedlingUIData")) {
                                onSuccess = method;
                                break;
                            }
                        }
                        if (onSuccess == null) {
                            log("standard watch data: onSuccess missing");
                            return;
                        }
                        onSuccess.invoke(resolvedCallback, updated);
                        log("standard watch data delivered");
                    } catch (Throwable t) {
                        log("standard watch data deliver failed " + t);
                    }
                }
            };
            if (Looper.myLooper() == Looper.getMainLooper()) {
                task.run();
            } else {
                new Handler(Looper.getMainLooper()).post(task);
            }
        } catch (Throwable t) {
            log("standard watch data parse failed " + t.getClass().getSimpleName());
        }
    }

    private static Object copySeedlingTitleDes(Object source, String title, String des) {
        try {
            Field titleField = source.getClass().getDeclaredField("title");
            Field desField = source.getClass().getDeclaredField("des");
            titleField.setAccessible(true);
            desField.setAccessible(true);
            titleField.set(source, title);
            desField.set(source, des);
            return source;
        } catch (Throwable t) {
            log("standard watch field patch failed " + t);
            return null;
        }
    }

    private static final Map<String, byte[]> NAV_ASSETS = new HashMap<>();
    private static final Map<String, byte[]> MODULE_ASSETS = new HashMap<>();

    /** 从模块 APK 读取独立资源，供淘宝 D12 等非导航树使用。 */
    private static synchronized byte[] moduleAsset(String path) {
        if (path == null || !path.matches("assets/images/[a-z0-9_]{1,56}\\.png")) return null;
        if (MODULE_ASSETS.containsKey(path)) return MODULE_ASSETS.get(path);
        try {
            Context context = currentApplication();
            if (context == null) return null;
            String apk = moduleApkPath(context);
            if (apk == null) return null;
            try (java.util.zip.ZipFile module = new java.util.zip.ZipFile(apk)) {
                java.util.zip.ZipEntry entry = module.getEntry(path);
                if (entry == null) return null;
                try (java.io.InputStream in = module.getInputStream(entry)) {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    byte[] data = out.toByteArray();
                    MODULE_ASSETS.put(path, data);
                    return data;
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 健康的图片读取器以 props.src 为键查找 EngineRawData，不接受只有文件名的图片节点。 */
    private static synchronized byte[] navigationAsset(String path) throws Exception {
        if (path == null || !path.matches("assets/images/[a-z0-9_]{1,56}\\.png")) return null;
        if (NAV_ASSETS.isEmpty()) {
            Context context = currentApplication();
            if (context == null) return null;
            String apk = moduleApkPath(context);
            if (apk == null) return null;
            try (java.util.zip.ZipFile module = new java.util.zip.ZipFile(apk);
                 java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(module.getInputStream(
                         module.getEntry("assets/miums/upk/536879184_standard_custom.upk")))) {
                java.util.zip.ZipEntry entry;
                byte[] buf = new byte[4096];
                while ((entry = zip.getNextEntry()) != null) {
                    if (!entry.getName().matches("assets/images/[a-z0-9_]{1,56}\\.png")) continue;
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    int n;
                    while ((n = zip.read(buf)) > 0) out.write(buf, 0, n);
                    NAV_ASSETS.put(entry.getName(), out.toByteArray());
                }
            }
        }
        return NAV_ASSETS.get(path);
    }

    private static Object node(Constructor<?> ctor, String type, String level, String... attributes)
            throws Exception {
        Map<String, Object> props = new HashMap<>();
        for (int i = 0; i + 1 < attributes.length; i += 2) props.put(attributes[i], attributes[i + 1]);
        return ctor.newInstance(type, level, props, new ArrayList<Object>());
    }

    private static void attachNavigationTree(Object seedling, String title, String des, JSONObject ui) {
        try {
            ClassLoader loader = seedling.getClass().getClassLoader();
            Class<?> nodeType = Class.forName(
                    "com.oplus.seedling.sdk.seedling.EngineTreeNodeData", true, loader);
            Constructor<?> ctor = nodeType.getConstructor(String.class, String.class, Map.class, List.class);
            List<Object> children = new ArrayList<>();
            children.add(node(ctor, "text", "B", "text", ui.optString("rightInfo", title), "color", "#FFFFFF"));
            children.add(node(ctor, "text", "B1", "text", title, "color", "#FFFFFF"));
            children.add(node(ctor, "text", "C1", "text", des, "color", "#CCFFFFFF"));
            children.add(node(ctor, "text", "C2", "text", des, "color", "#CCFFFFFF"));
            children.add(node(ctor, "center", "", "category", "common"));
            boolean progress = ui.optBoolean("showProgress", false) && ui.optJSONArray("node_labels") != null;
            if (progress) {
                children.add(node(ctor, "trailing", "", "category", "progress"));
                children.add(node(ctor, "progress", "D13", "step", "1", "current-step", "1",
                        "percent", Integer.toString(Math.max(0, Math.min(100, ui.optInt("percent")))),
                        "color", "#009DFF", "bg-color", "#33FFFFFF",
                        "node-labels", "[" + ui.optJSONArray("node_labels").optString(0).replace(",", "，")
                                + "," + ui.optJSONArray("node_labels").optString(1).replace(",", "，") + "]"));
            }
            try {
                Constructor<?> raw = Class.forName("com.oplus.seedling.sdk.seedling.EngineRawData",
                        true, loader).getConstructor(String.class, String.class, byte[].class);
                Map<String, Object> resources = new HashMap<>();
                String icon = ui.optString("navigation_icon", "");
                String logo = "assets/images/logo.png";
                String mode = ui.optString("progress_icon", "");
                byte[] turn = navigationAsset(icon);
                String encoded = ui.optString("turnPng", "");
                if (!encoded.isEmpty() && encoded.length() <= 90000) {
                    byte[] bytes = java.util.Base64.getDecoder().decode(encoded);
                    if (bytes.length > 8 && bytes[0] == (byte)137 && bytes[1] == 80
                            && bytes[2] == 78 && bytes[3] == 71) {
                        icon = "assets/images/turn_" + Integer.toHexString(java.util.Arrays.hashCode(bytes)) + ".png";
                        turn = bytes;
                    }
                }
                if (turn == null) {
                    icon = "assets/images/fnt_action0.png";
                    turn = navigationAsset(icon);
                }
                if (turn != null) resources.put(icon, raw.newInstance(icon, "image", turn));
                for (String path : new String[]{logo, mode}) {
                    byte[] image = navigationAsset(path);
                    if (image == null && "assets/images/nav_drive.png".equals(path)) {
                        image = dev.ohealth.bridge.fluid.AmapFluidBridge.drawNavigationModeIcon("car");
                    }
                    if (image != null) resources.put(path, raw.newInstance(path, "image", image));
                }
                seedling.getClass().getMethod("setRawDataMap", Map.class).invoke(seedling, resources);
                if (resources.containsKey(icon)) {
                    children.add(node(ctor, "image", "A", "src", icon));
                    children.add(node(ctor, "image", "D1", "src", icon));
                }
                if (resources.containsKey(logo)) children.add(node(ctor, "image", "A1", "src", logo));
                if (progress && resources.containsKey(mode)) children.add(node(ctor, "image", "D12", "src", mode));
                log("watch tree images=" + resources.size() + " progress=" + progress);
            } catch (Throwable e) {
                log("watch images unavailable " + e.getClass().getSimpleName());
            }
            Object root = ctor.newInstance("stack", "", new HashMap<String, Object>(), children);
            seedling.getClass().getMethod("setRootNode", nodeType).invoke(seedling, root);
        } catch (Throwable t) {
            log("standard watch tree attach failed " + t.getClass().getSimpleName());
        }
    }

    /**
     * 健康 transport 的 isPhoneSupportFluid 会读取 UMS APK 的 supportWatch 元数据。
     * 虚拟 UMS 没有独立 APK，只对这一个最终能力入口返回真，保留其余系统能力判定。
     */
    private static int hookPhoneFluidSupport(ClassLoader cl, XposedInterface xp) {
        dev.ohealth.bridge.CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.fluidSupportClass.isEmpty() && !dex.fluidSupportMethod.isEmpty()) {
            int count = hookSupport(cl, xp, "phone", dex.fluidSupportClass, dex.fluidSupportMethod);
            if (count > 0) return count;
        }
        return hookSupport(cl, xp, "phone", "zs.h1", "n3");
    }

    private static int hookPluginBootstrap(ClassLoader appCl, XposedInterface xp) {
        try {
            final Class<?> files = Class.forName(
                    "com.oplus.seedling.sdk.plugin.SeedlingSdkPluginFileUtils", false, appCl);
            Class<?> initConfig = Class.forName("com.oplus.seedling.sdk.SeedlingInitConfig", false, appCl);
            for (Method method : files.getDeclaredMethods()) {
                if (!method.getName().equals("initPluginFiles") || method.getParameterCount() != 1
                        || method.getParameterTypes()[0] != initConfig) {
                    continue;
                }
                final Method inner = files.getDeclaredMethod("initSeedlingSdkPluginFiles",
                        Context.class, initConfig);
                inner.setAccessible(true);
                xp.hook(method).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Context app = currentApplication();
                        if (app == null) {
                            log("bootstrap: no health context");
                            return chain.proceed();
                        }
                        try {
                            String apk = moduleApkPath(app);
                            if (apk == null) {
                                log("bootstrap: module apk path missing");
                                return chain.proceed();
                            }
                            Context assets = new ModuleAssetContext(app, apk, appCl);
                            Object value = inner.invoke(null, assets, chain.getArg(0));
                            int code = value instanceof Number ? ((Number) value).intValue() : -1;
                            log("bootstrap code=" + code + " apk=" + new File(apk).length());
                            Diag.record("miums_p0", "bootstrap_code=" + code);
                            return code;
                        } catch (Throwable failure) {
                            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                            log("bootstrap failed " + cause);
                            Xp.log(TAG, "bootstrap failure", cause);
                            return chain.proceed();
                        }
                    }
                });
                log("plugin bootstrap hooked");
                return 1;
            }
        } catch (Throwable t) {
            log("plugin bootstrap hook failed " + t);
        }
        return 0;
    }

    private static String moduleApkPath(Context app) {
        String cached = sModulePath;
        if (cached != null) {
            return cached;
        }
        try {
            CodeSource source = VirtualUmsBootstrap.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                URI uri = source.getLocation().toURI();
                if ("file".equals(uri.getScheme())) {
                    File file = new File(uri);
                    if (file.isFile()) {
                        sModulePath = file.getAbsolutePath();
                        return sModulePath;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object info = app.getPackageManager().getApplicationInfo(MODULE_PACKAGE, 0);
            Field dir = info.getClass().getField("sourceDir");
            String path = String.valueOf(dir.get(info));
            if (path != null && !path.isEmpty() && !path.equals("null")) {
                sModulePath = path;
                return path;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 只改变健康能看到哪个 APK 的资产，Application Context 和包身份仍属于健康。 */
    private static final class ModuleAssetContext extends ContextWrapper {
        private final AssetManager manager;
        private final Resources resources;
        private final ClassLoader classLoader;

        ModuleAssetContext(Context base, String apk, ClassLoader classLoader) throws Exception {
            super(base);
            this.classLoader = classLoader;
            Class<?> managerType = AssetManager.class;
            Constructor<?> ctor = managerType.getDeclaredConstructor();
            ctor.setAccessible(true);
            manager = (AssetManager) ctor.newInstance();
            Method addPath = managerType.getDeclaredMethod("addAssetPath", String.class);
            addPath.setAccessible(true);
            Object cookie = addPath.invoke(manager, apk);
            if (!(cookie instanceof Number) || ((Number) cookie).intValue() == 0) {
                throw new IllegalStateException("addAssetPath failed");
            }
            DisplayMetrics metrics = base.getResources().getDisplayMetrics();
            android.content.res.Configuration configuration = base.getResources().getConfiguration();
            resources = new Resources(manager, metrics, configuration);
        }

        @Override
        public AssetManager getAssets() {
            return manager;
        }

        @Override
        public Resources getResources() {
            return resources;
        }

        @Override
        public String getPackageName() {
            return UMS_PACKAGE;
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public ClassLoader getClassLoader() {
            return classLoader;
        }
    }

    private static int hookPluginReadonly(ClassLoader appCl, XposedInterface xp) {
        try {
            Class<?> manager = Class.forName("com.oplus.seedling.sdk.plugin.PluginManager", false, appCl);
            int count = 0;
            for (Method method : manager.getDeclaredMethods()) {
                if (!method.getName().equals("initPluginClassLoader")) {
                    continue;
                }
                method.setAccessible(true);
                xp.hook(method).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        makeReadonly();
                        return chain.proceed();
                    }
                });
                count++;
            }
            return count == 0 ? 0 : 1;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void makeReadonly() {
        Context context = currentApplication();
        if (context == null) {
            return;
        }
        File files = context.getFilesDir();
        if (files != null) {
            chmodTree(new File(files, "seedlingsdk_plugin"));
        }
    }

    private static void chmodTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    chmodTree(child);
                }
            }
            return;
        }
        String name = file.getName();
        if (!name.endsWith(".apk") && !name.endsWith(".dex") && !name.endsWith(".so")) {
            return;
        }
        if (file.canWrite()) {
            file.setReadable(true, false);
            file.setWritable(false, false);
            log("plugin readonly=" + name);
        }
    }

    private static Context currentApplication() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method current = activityThread.getDeclaredMethod("currentApplication");
            current.setAccessible(true);
            Object value = current.invoke(null);
            return value instanceof Context ? (Context) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
