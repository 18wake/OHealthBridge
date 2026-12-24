package dev.ohealth.bridge.miums;

import android.os.Bundle;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.ohealth.bridge.CoreDexResolver;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.fluid.FluidMethods;
import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** 只在健康正在组装虚拟卡时处理缺少 OPPO 系统包引起的进度降级，并支持按服务号注册输出修饰器。 */
public final class NavigationTransport {
    private static final String TAG = "OHealthBridge.MiUms";
    private static final String NOTIFICATION = "com.heytap.health.watch.notification.";
    private static final ThreadLocal<Boolean> NAVIGATION = new ThreadLocal<>();
    private static final ThreadLocal<String> EXTRA_SERVICE_ID = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> TRANSIT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> FORCE_NEW_FIELDS = new ThreadLocal<>();
    private static final ThreadLocal<Integer> LEGACY_NOTIFY = new ThreadLocal<>();
    private static final FluidFeedbackPolicy STANDARD_FEEDBACK = new FluidFeedbackPolicy();
    private static final Map<String, String> EXTRA_PACKAGES = new ConcurrentHashMap<>();
    private static final Map<String, SeedlingOutputModifier> EXTRA_MODIFIERS = new ConcurrentHashMap<>();
    private static String lastFeedbackLog = "";

    private NavigationTransport() {}

    public static void registerModifier(String serviceId, String dataSourcePkg,
                                        SeedlingOutputModifier modifier) {
        if (serviceId == null || dataSourcePkg == null) return;
        EXTRA_PACKAGES.put(serviceId, dataSourcePkg);
        if (modifier != null) EXTRA_MODIFIERS.put(serviceId, modifier);
        else EXTRA_MODIFIERS.remove(serviceId);
    }

    // 健康 6.13.2 中 u 已变为管道类，必须按完整方法签名验证候选。
    private static Method resolveSend(ClassLoader cl) throws ReflectiveOperationException {
        CoreDexResolver.Targets dex = Targets.coreDex();
        if (dex != null && !dex.fluidSendClass.isEmpty()) {
            try {
                for (Method m : Class.forName(dex.fluidSendClass, false, cl).getDeclaredMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (m.getName().equals(dex.fluidSendMethod) && m.getReturnType() == boolean.class
                            && p.length == 5 && p[0].getName().equals("pantanal.app.bean.CardViewInfo")
                            && p[1].getName().equals("com.oplus.seedling.sdk.seedling.SeedlingUIData")
                            && p[2] == boolean.class && p[3] == Integer.class) return m;
                }
            } catch (ClassNotFoundException | LinkageError ignored) {}
        }
        Class<?>[] args = {
                Class.forName("pantanal.app.bean.CardViewInfo", false, cl),
                Class.forName("com.oplus.seedling.sdk.seedling.SeedlingUIData", false, cl),
                boolean.class, Integer.class, Class.forName(NOTIFICATION + "impl.fluid.n", false, cl)
        };
        for (String suffix : new String[]{"u", "t"}) {
            try {
                Method send = Class.forName(NOTIFICATION + "impl.fluid." + suffix, false, cl)
                        .getDeclaredMethod("d", args);
                if (send.getReturnType() == boolean.class) return send;
            } catch (ClassNotFoundException | NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException("fluid send");
    }

    static void install(ClassLoader cl, XposedInterface xp) {
        try {
            Method send = resolveSend(cl);
            CoreDexResolver.Targets dex = Targets.coreDex();
            boolean resolved = dex != null && !dex.fluidCompatClass.isEmpty() && !dex.fluidCompatMethod.isEmpty();
            Method compat = Class.forName(resolved ? dex.fluidCompatClass : "zs.f1", false, cl)
                    .getDeclaredMethod(resolved ? dex.fluidCompatMethod : "o3");
            if (compat.getReturnType() != boolean.class) return;
            xp.hook(send).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    Boolean previous = NAVIGATION.get();
                    String previousExtra = EXTRA_SERVICE_ID.get();
                    Boolean previousTransit = TRANSIT.get();
                    boolean navigation = isNavigation(c.getArg(0), c.getArg(1));
                    String extraSid = navigation ? null : resolveExtraService(c.getArg(0), c.getArg(1));
                    boolean matched = navigation || extraSid != null;
                    boolean transit = matched && isPublicTransitTree(c.getArg(1));
                    NAVIGATION.set(navigation);
                    EXTRA_SERVICE_ID.set(extraSid);
                    TRANSIT.set(transit);
                    if (extraSid != null) {
                        SeedlingOutputModifier modifier = EXTRA_MODIFIERS.get(extraSid);
                        if (modifier != null) {
                            try {
                                modifier.onSeedlingTree(c.getArg(1), transit);
                            } catch (Throwable t) {
                                Xp.log(TAG, "seedling tree modifier error sid=" + extraSid
                                        + " " + t.getClass().getSimpleName());
                            }
                        }
                    }
                    try {
                        return c.proceed();
                    } finally {
                        if (previous == null) NAVIGATION.remove();
                        else NAVIGATION.set(previous);
                        if (previousExtra == null) EXTRA_SERVICE_ID.remove();
                        else EXTRA_SERVICE_ID.set(previousExtra);
                        if (previousTransit == null) TRANSIT.remove();
                        else TRANSIT.set(previousTransit);
                    }
                }
            });
            xp.hook(compat).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    return Boolean.TRUE.equals(NAVIGATION.get())
                            || EXTRA_SERVICE_ID.get() != null
                            || Boolean.TRUE.equals(FORCE_NEW_FIELDS.get())
                            ? Boolean.FALSE : c.proceed();
                }
            });
            Xp.log(TAG, "navigation progress hook ready " + send.getDeclaringClass().getName());
            hookOutput(cl, xp);
            hookLegacyInjector(cl, xp);
            hookTrafficClassifier(cl, xp);
            hookConverterTransitFields(cl, xp);
        } catch (Throwable e) {
            Xp.log(TAG, "navigation progress hook unavailable " + e.getClass().getSimpleName());
        }
    }

    static void resetFeedback() {
        STANDARD_FEEDBACK.reset();
    }

    private static boolean isNavigation(Object info, Object ui) {
        try {
            return "536879184".equals(info.getClass().getMethod("getServiceId").invoke(info))
                    && "com.autonavi.minimap".equals(ui.getClass().getMethod("getDataSourcePkgName").invoke(ui));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String resolveExtraService(Object info, Object ui) {
        if (info == null || EXTRA_PACKAGES.isEmpty()) return null;
        try {
            Object sidObj = info.getClass().getMethod("getServiceId").invoke(info);
            if (sidObj == null) return null;
            String sid = String.valueOf(sidObj);
            if (EXTRA_PACKAGES.containsKey(sid)) {
                return sid;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Lite 生成的节点树里是否包含原生公共交通尾栏。 */
    private static boolean isPublicTransitTree(Object ui) {
        if (ui == null) return false;
        try {
            Object root = ui.getClass().getMethod("getRootNode").invoke(ui);
            return containsPublicTransit(root, 0);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean containsPublicTransit(Object node, int depth) {
        if (node == null || depth > 24) return false;
        try {
            Object props = node.getClass().getMethod("getProps").invoke(node);
            if (props instanceof Map<?, ?>) {
                Object category = ((Map<?, ?>) props).get("category");
                if (category != null && String.valueOf(category).startsWith("public-transit")) {
                    return true;
                }
            }
            Object children = node.getClass().getMethod("getChildren").invoke(node);
            if (children instanceof Iterable<?>) {
                for (Object child : (Iterable<?>) children) {
                    if (containsPublicTransit(child, depth + 1)) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static String resolveExtraServiceFromOutput(Object bean, Bundle data) {
        if (EXTRA_PACKAGES.isEmpty()) return null;
        String candidate = data == null ? null : data.getString("KEY_DATA_SOURCE_PKG", null);
        if (candidate == null || candidate.isEmpty()) {
            if (bean != null) {
                try {
                    Object pkgObj = bean.getClass().getMethod("getPackageName").invoke(bean);
                    if (pkgObj != null) candidate = String.valueOf(pkgObj);
                } catch (Exception ignored) {
                }
            }
        }
        if (candidate == null || candidate.isEmpty()) return null;
        for (Map.Entry<String, String> entry : EXTRA_PACKAGES.entrySet()) {
            if (candidate.equals(entry.getValue())) return entry.getKey();
        }
        return null;
    }

    private static void hookOutput(ClassLoader cl, XposedInterface xp) {
        try {
            CoreDexResolver.Targets dex = Targets.coreDex();
            Class<?> bean = Class.forName(NOTIFICATION + "HealthNotificationBean", false, cl);
            Method output = null;
            for (String name : new String[]{dex == null ? "" : dex.fluidTransceiverClass, NOTIFICATION + "d0"}) {
                if (name.isEmpty()) continue;
                try {
                    Class<?> owner = Class.forName(name, false, cl);
                    try {
                        output = owner.getDeclaredMethod("onNotificationFluid", bean, Bundle.class);
                    } catch (NoSuchMethodException legacy) {
                        output = owner.getDeclaredMethod("f", bean, Bundle.class);
                    }
                    break;
                } catch (ClassNotFoundException | NoSuchMethodException ignored) {}
            }
            if (output == null) throw new NoSuchMethodException("notification fluid");
            xp.hook(output).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    String extraSid = EXTRA_SERVICE_ID.get();
                    if (extraSid == null && !Boolean.TRUE.equals(NAVIGATION.get())
                            && LEGACY_NOTIFY.get() == null && c.getArg(1) instanceof Bundle) {
                        extraSid = resolveExtraServiceFromOutput(c.getArg(0), (Bundle) c.getArg(1));
                    }
                    if (extraSid != null && c.getArg(1) instanceof Bundle) {
                        try {
                            Bundle data = (Bundle) c.getArg(1);
                            data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
                            SeedlingOutputModifier modifier = EXTRA_MODIFIERS.get(extraSid);
                            if (modifier != null) {
                                modifier.onWatchOutput(data, Boolean.TRUE.equals(TRANSIT.get()));
                            }
                            List<?> images = data.getParcelableArrayList("KEY_IMAGES");
                            String types = data.getString("KEY_TYPES", "");
                            String[] transitNodes = data.getStringArray(
                                    "key_process_transit_node_names");
                            Xp.log(TAG, "extra output sid=" + extraSid
                                    + " types=" + types
                                    + " images=" + (images == null ? 0 : images.size())
                                    + " progress=" + data.containsKey("PERCENT")
                                    + " transitNodes=" + (transitNodes == null ? 0 : transitNodes.length)
                                    + " notify=" + data.getInt("KEY_NOTIFY_LEVEL", 0));
                        } catch (RuntimeException ignored) {}
                    } else if (Boolean.TRUE.equals(NAVIGATION.get()) && c.getArg(1) instanceof Bundle) {
                        try {
                            Bundle data = (Bundle) c.getArg(1);
                            int original = data.getInt("KEY_NOTIFY_LEVEL", 0);
                            int desired = STANDARD_FEEDBACK.onStandard(isEnding(data));
                            data.putInt("KEY_NOTIFY_LEVEL", desired);
                            data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
                            List<?> images = data.getParcelableArrayList("KEY_IMAGES");
                            String types = data.getString("KEY_TYPES", "");
                            String[] transitNodes = data.getStringArray(
                                    "key_process_transit_node_names");
                            Xp.log(TAG, "navigation output common=" + types.contains("center:common")
                                    + " types=" + types
                                    + " images=" + (images == null ? 0 : images.size())
                                    + " progress=" + data.containsKey("PERCENT")
                                    + " labels=" + data.containsKey("KEY_D13_NODES")
                                    + " modeIcon=" + data.containsKey("KEY_D12_IMAGE")
                                    + " transitNodes=" + (transitNodes == null ? 0 : transitNodes.length)
                                    + " notify=" + original + "->" + desired);
                        } catch (RuntimeException ignored) {}
                    } else if (LEGACY_NOTIFY.get() != null && c.getArg(1) instanceof Bundle) {
                        try {
                            Bundle data = (Bundle) c.getArg(1);
                            int original = data.getInt("KEY_NOTIFY_LEVEL", 0);
                            int desired = LEGACY_NOTIFY.get() == 1 ? 1 : 0;
                            data.putInt("KEY_NOTIFY_LEVEL", desired);
                            data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
                            String note = "legacy notify=" + original + "->" + desired;
                            if (!note.equals(lastFeedbackLog)) {
                                lastFeedbackLog = note;
                                Xp.log(TAG, note);
                            }
                        } catch (RuntimeException ignored) {}
                    }
                    return c.proceed();
                }
            });
            Xp.log(TAG, "navigation output hook ready " + output.getName());
        } catch (Throwable e) {
            Xp.log(TAG, "navigation output hook unavailable " + e.getClass().getSimpleName());
        }
    }

    /**
     * 高德手机导航实际服务号是 536879184，健康却只把 536879317 交给
     * NTF_FluidTrafficTravel 处理公共交通尾栏。只在当前确实是公共交通实例时补上归类。
     */
    private static void hookTrafficClassifier(ClassLoader cl, XposedInterface xp) {
        try {
            Method classify = FluidMethods.resolve(cl, "traffic", NOTIFICATION + "impl.fluid.j",
                    "h", boolean.class, String.class, String.class);
            if (classify.getReturnType() != boolean.class) return;
            xp.hook(classify).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    if (Boolean.TRUE.equals(TRANSIT.get())) {
                        Object pkg = c.getArg(0);
                        Object sid = c.getArg(1);
                        if ("com.autonavi.minimap".equals(pkg) && "536879184".equals(sid)) {
                            return Boolean.TRUE;
                        }
                        if (sid != null && pkg != null) {
                            String expected = EXTRA_PACKAGES.get(String.valueOf(sid));
                            if (expected != null && expected.equals(String.valueOf(pkg))) {
                                return Boolean.TRUE;
                            }
                        }
                    }
                    return c.proceed();
                }
            });
            Xp.log(TAG, "watch transit classifier hook ready");
        } catch (Throwable t) {
            Xp.log(TAG, "watch transit classifier unavailable " + t.getClass().getSimpleName());
        }
    }

    /** 转换器异步执行，沿用创建线程的 ThreadLocal 会在另一个线程丢掉原生类型。 */
    private static void hookConverterTransitFields(ClassLoader cl, XposedInterface xp) {
        try {
            Method convert = dev.ohealth.bridge.fluid.OHealthCompat.resolveConvertFluidNew(cl);
            if (convert == null) throw new NoSuchMethodException("converter fields");
            convert.setAccessible(true);
            xp.hook(convert).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    Boolean previous = FORCE_NEW_FIELDS.get();
                    boolean changed = false;
                    try {
                        Object info = c.getArg(0);
                        Bundle data = c.getArg(1) instanceof Bundle ? (Bundle) c.getArg(1) : null;
                        String pkg = String.valueOf(info.getClass().getMethod("getPackageName")
                                .invoke(info));
                        String types = data == null ? "" : data.getString("KEY_TYPES", "");
                        boolean transit = ("com.autonavi.minimap".equals(pkg)
                                && types.startsWith("center:public-transit"))
                                || (EXTRA_PACKAGES.containsValue(pkg)
                                && (types.startsWith("center:public-transit")
                                || types.startsWith("center:realtime_vehicle_arrival")
                                || types.startsWith("center:pickup-code")
                                || types.startsWith("center:access-code")
                                || types.startsWith("center:common")));
                        if (transit) {
                            FORCE_NEW_FIELDS.set(Boolean.TRUE);
                            changed = true;
                            String[] nodes = data.getStringArray("key_process_transit_node_names");
                            Xp.log(TAG, "converter native transit types=" + types
                                    + " nodes=" + (nodes == null ? 0 : nodes.length));
                        }
                        return c.proceed();
                    } finally {
                        if (changed) {
                            if (previous == null) FORCE_NEW_FIELDS.remove();
                            else FORCE_NEW_FIELDS.set(previous);
                        }
                    }
                }
            });
            Xp.log(TAG, "watch transit converter hook ready");
        } catch (Throwable t) {
            Xp.log(TAG, "watch transit converter unavailable " + t.getClass().getSimpleName());
        }
    }

    /** 兼容卡注入器会把档位强制改成1；在进入最终发送前恢复业务给出的首帧/静默档位。 */
    private static void hookLegacyInjector(ClassLoader cl, XposedInterface xp) {
        try {
                Object[] target = dev.ohealth.bridge.fluid.OHealthCompat.resolveDoInject(cl);
                if (target == null) throw new NoSuchMethodException("inject");
                Method inject = (Method) target[1];
                xp.hook(inject).intercept(new XposedInterface.Hooker() {
                    @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                        Object arg = c.getArg(0);
                        Bundle fluid = arg instanceof Bundle ? ((Bundle) arg).getBundle("fluid_data") : null;
                        if (fluid == null || !"com.autonavi.minimap".equals(
                                fluid.getString("KEY_DATA_SOURCE_PKG"))) return c.proceed();
                        Integer previous = LEGACY_NOTIFY.get();
                        LEGACY_NOTIFY.set(fluid.getInt("ohealth_bridge_focus_notify_level", 1));
                        try {
                            return c.proceed();
                        } finally {
                            if (previous == null) LEGACY_NOTIFY.remove();
                            else LEGACY_NOTIFY.set(previous);
                        }
                    }
                });
                Xp.log(TAG, "feedback legacy hook=" + inject.getDeclaringClass().getName());
                return;
        } catch (Throwable ignored) {}
        Xp.log(TAG, "feedback legacy hook unavailable");
    }

    private static boolean isEnding(Bundle data) {
        for (String key : data.keySet()) {
            try {
                Object value = data.get(key);
                if (value instanceof String && isEndingText((String) value)) return true;
                if (value instanceof Iterable<?>) {
                    for (Object item : (Iterable<?>) value) {
                        String text = item instanceof String ? (String) item
                                : item == null ? "" : String.valueOf(
                                        item.getClass().getMethod("getText").invoke(item));
                        if (isEndingText(text)) return true;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        return false;
    }

    private static boolean isEndingText(String text) {
        return text != null && (text.contains("导航结束") || text.contains("已退出导航")
                || text.contains("已到达终点") || text.contains("已到终点"));
    }
}
