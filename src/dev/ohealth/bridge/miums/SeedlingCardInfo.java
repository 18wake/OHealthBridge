package dev.ohealth.bridge.miums;

import java.lang.reflect.Method;

/** 从健康的 CardViewInfo 或插件的 SeedlingIntent 读取卡片归属，不依赖混淆类的编译产物。 */
final class SeedlingCardInfo {
    final String serviceId;
    final String instanceId;
    final long timestamp;

    private SeedlingCardInfo(String serviceId, String instanceId, long timestamp) {
        this.serviceId = serviceId;
        this.instanceId = instanceId;
        this.timestamp = timestamp;
    }

    /** 内置 17.24.8 插件的 D0 是 x5.r 上的 protected 方法，不能用 getMethod 查找。 */
    static Method intentGetter(Class<?> type) throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            Method hit = null;
            for (Method candidate : current.getDeclaredMethods()) {
                if (candidate.getParameterCount() != 0 || !candidate.getReturnType().getName()
                        .equals("com.oplus.seedling.sdk.seedling.SeedlingIntent")) continue;
                if (hit != null) throw new NoSuchMethodException("ambiguous SeedlingIntent");
                hit = candidate;
            }
            if (hit != null) {
                hit.setAccessible(true);
                return hit;
            }
            try {
                Method getter = current.getDeclaredMethod("D0");
                getter.setAccessible(true);
                return getter;
            } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException("D0");
    }

    static SeedlingCardInfo read(Object info) {
        Object serviceId = get(info, "getServiceId");
        Object instanceId = get(info, "getServiceInstanceId");
        Object timestamp = get(info, "getTimestamp");
        return new SeedlingCardInfo(serviceId == null ? null : serviceId.toString(),
                instanceId == null ? null : instanceId.toString(),
                timestamp instanceof Number ? ((Number) timestamp).longValue() : 0L);
    }

    private static Object get(Object info, String method) {
        if (info == null) return null;
        try {
            return info.getClass().getMethod(method).invoke(info);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
