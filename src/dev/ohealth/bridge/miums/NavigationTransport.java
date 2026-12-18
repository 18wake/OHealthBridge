package dev.ohealth.bridge.miums;

import android.os.Bundle;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import dev.ohealth.bridge.CoreDexResolver;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** 只在健康正在组装虚拟高德卡时处理缺少 OPPO 系统包引起的进度降级。 */
final class NavigationTransport {
    private static final String TAG = "OHealthBridge.MiUms";
    private static final String NOTIFICATION = "com.heytap.health.watch.notification.";
    private static final ThreadLocal<Boolean> NAVIGATION = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> TRANSIT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> FORCE_NEW_FIELDS = new ThreadLocal<>();
    private static final ThreadLocal<Integer> LEGACY_NOTIFY = new ThreadLocal<>();
    private static final FluidFeedbackPolicy STANDARD_FEEDBACK = new FluidFeedbackPolicy();
    private static String lastFeedbackLog = "";

    private NavigationTransport() {}

    static void install(ClassLoader cl, XposedInterface xp) {
        try {
            Class<?> manager = Class.forName(NOTIFICATION + "impl.fluid.u", false, cl);
            Method send = manager.getDeclaredMethod("d",
                    Class.forName("pantanal.app.bean.CardViewInfo", false, cl),
                    Class.forName("com.oplus.seedling.sdk.seedling.SeedlingUIData", false, cl),
                    boolean.class, Integer.class, Class.forName(NOTIFICATION + "impl.fluid.n", false, cl));
            if (send.getReturnType() != boolean.class) return;
            CoreDexResolver.Targets dex = Targets.coreDex();
            boolean resolved = dex != null && !dex.fluidCompatClass.isEmpty() && !dex.fluidCompatMethod.isEmpty();
            Method compat = Class.forName(resolved ? dex.fluidCompatClass : "zs.f1", false, cl)
                    .getDeclaredMethod(resolved ? dex.fluidCompatMethod : "o3");
            if (compat.getReturnType() != boolean.class) return;
            xp.hook(send).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    Boolean previous = NAVIGATION.get();
                    Boolean previousTransit = TRANSIT.get();
                    boolean navigation = isNavigation(c.getArg(0), c.getArg(1));
                    NAVIGATION.set(navigation);
                    TRANSIT.set(navigation && isPublicTransitTree(c.getArg(1)));
                    try {
                        return c.proceed();
                    } finally {
                        if (previous == null) NAVIGATION.remove();
                        else NAVIGATION.set(previous);
                        if (previousTransit == null) TRANSIT.remove();
                        else TRANSIT.set(previousTransit);
                    }
                }
            });
            xp.hook(compat).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    return Boolean.TRUE.equals(NAVIGATION.get())
                            || Boolean.TRUE.equals(FORCE_NEW_FIELDS.get())
                            ? Boolean.FALSE : c.proceed();
                }
            });
            Xp.log(TAG, "navigation progress hook ready");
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

    private static void hookOutput(ClassLoader cl, XposedInterface xp) {
        try {
            Method output = Class.forName(NOTIFICATION + "d0", false, cl).getDeclaredMethod("f",
                    Class.forName(NOTIFICATION + "HealthNotificationBean", false, cl), Bundle.class);
            xp.hook(output).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    if (Boolean.TRUE.equals(NAVIGATION.get()) && c.getArg(1) instanceof Bundle) {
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
        } catch (Throwable ignored) {}
    }

    /**
     * 高德手机导航实际服务号是 536879184，健康却只把 536879317 交给
     * NTF_FluidTrafficTravel 处理公共交通尾栏。只在当前确实是公共交通实例时补上归类。
     */
    private static void hookTrafficClassifier(ClassLoader cl, XposedInterface xp) {
        try {
            Class<?> types = Class.forName(NOTIFICATION + "impl.fluid.j", false, cl);
            Method classify = types.getDeclaredMethod("h", String.class, String.class);
            if (classify.getReturnType() != boolean.class) return;
            xp.hook(classify).intercept(new XposedInterface.Hooker() {
                @Override public Object intercept(XposedInterface.Chain c) throws Throwable {
                    if (Boolean.TRUE.equals(TRANSIT.get())
                            && "com.autonavi.minimap".equals(c.getArg(0))
                            && "536879184".equals(c.getArg(1))) {
                        return Boolean.TRUE;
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
            Class<?> converter = Class.forName("jg0.f", false, cl);
            Method convert = null;
            for (Method method : converter.getDeclaredMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length == 3 && parameters[1] == Bundle.class
                        && method.getReturnType().getName().endsWith(".MessageEvent")) {
                    convert = method;
                    break;
                }
            }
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
                        boolean transit = "com.autonavi.minimap".equals(pkg)
                                && types.startsWith("center:public-transit");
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
        for (String name : new String[]{NOTIFICATION + "impl.fluid.external.a",
                NOTIFICATION + "impl.fluid.external.ExternalFluidCloudInjector"}) {
            try {
                Class<?> type = Class.forName(name, false, cl);
                Method inject = null;
                for (Method method : type.getDeclaredMethods()) {
                    if (method.getParameterCount() == 1 && method.getParameterTypes()[0] == Bundle.class
                            && ("a".equals(method.getName()) || "doInject".equals(method.getName()))) {
                        inject = method;
                        break;
                    }
                }
                if (inject == null) continue;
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
                Xp.log(TAG, "feedback legacy hook=" + name);
                return;
            } catch (Throwable ignored) {}
        }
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
