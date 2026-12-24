package dev.ohealth.bridge.fluid;

import android.os.Bundle;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.miums.NativeSeedlingClient;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.SeedlingOutputModifier;
import io.github.libxposed.api.XposedInterface;

/**
 * 百度地图官方 536879239（百度公共交通导航卡 v1.0.63）Seedling 通道。
 *
 * <p>基于上游多业务并发架构（{@code NativeSeedlingClient.forSlot}），在
 * {@code impl.fluid.u#d} 入口直接修饰 {@code EngineTreeNodeData} 与 {@code RawDataMap}
 * 锁定桌面指示窗（A / A1 / B / B0）、{@code D1} 图标及 {@code walkAndBike} 蓝灰色背景，
 * 并消除与外部注入器的双卡并存。</p>
 */
public final class BaiduSeedlingChannel {
    private static final String TAG = "OHealthBridge.Baidu";
    static final String SERVICE_ID = BaiduSeedlingData.SERVICE_ID;

    enum PublishResult {
        /** 已交由 Seedling 引擎接管（不再同时发外部注入卡，杜绝双卡）。 */
        DELIVERED,
        /** Seedling 不可用或构造失败，需回退外部注入器。 */
        UNAVAILABLE
    }

    private static final Object CHANNEL_LOCK = new Object();
    private static final long TAXI_PRIORITY_MS = 15_000L;
    private static volatile long sTaxiLastPublishMs = 0L;
    private static volatile BaiduSeedlingData.IndicatorOverride sOverride;
    private static final java.util.concurrent.atomic.AtomicBoolean sPendingVibrate =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile String sPublishedPage = "";
    private static volatile String sConfirmedPage = "";
    private static volatile String sLastTreeLogKey = "";
    private static volatile boolean sRegistered;
    private static volatile boolean sTreeHooked;
    private static volatile boolean sConverterHooked;
    private static final ThreadLocal<Boolean> IN_TREE_HOOK = new ThreadLocal<>();
    private static final WeakHashMap<Object, Boolean> PATCHED_TREES = new WeakHashMap<>();

    private BaiduSeedlingChannel() {
    }

    public static synchronized void install(ClassLoader cl, XposedInterface xp) {
        install();
        installTreeHooks(cl, xp);
        installConverterHook(cl, xp);
    }

    private static synchronized void installTreeHooks(ClassLoader cl, XposedInterface xp) {
        if (sTreeHooked || cl == null || xp == null) return;
        try {
            final Class<?> uiCls = Class.forName(
                    "com.oplus.seedling.sdk.seedling.SeedlingUIData", false, cl);
            final XposedInterface.Hooker hooker = new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    ensureTreePatched(chain.getThisObject());
                    return chain.proceed();
                }
            };
            boolean hookedAny = false;
            try {
                Method mRoot = uiCls.getDeclaredMethod("getRootNode");
                mRoot.setAccessible(true);
                xp.hook(mRoot).intercept(hooker);
                hookedAny = true;
            } catch (Throwable ignored) {
            }
            try {
                Method mRaw = uiCls.getDeclaredMethod("getRawDataMap");
                mRaw.setAccessible(true);
                xp.hook(mRaw).intercept(hooker);
                hookedAny = true;
            } catch (Throwable ignored) {
            }
            if (hookedAny) {
                sTreeHooked = true;
                Xp.log(TAG, "seedling tree SDK hooks ready");
            }
        } catch (Throwable t) {
            Xp.log(TAG, "seedling tree SDK hooks unavailable " + t.getClass().getSimpleName());
        }
    }

    private static void ensureTreePatched(Object seedlingUiData) {
        if (seedlingUiData == null || Boolean.TRUE.equals(IN_TREE_HOOK.get())) return;
        BaiduSeedlingData.IndicatorOverride ov = sOverride;
        if (ov == null) return;
        if (!isBaiduSeedlingUiData(seedlingUiData)) return;
        synchronized (PATCHED_TREES) {
            if (PATCHED_TREES.containsKey(seedlingUiData)) return;
            PATCHED_TREES.put(seedlingUiData, Boolean.TRUE);
        }
        IN_TREE_HOOK.set(Boolean.TRUE);
        try {
            applySeedlingTreeOverride(seedlingUiData, ov);
        } finally {
            IN_TREE_HOOK.remove();
        }
    }

    private static boolean isBaiduSeedlingUiData(Object seedlingUiData) {
        try {
            Object pkg = seedlingUiData.getClass().getMethod("getDataSourcePkgName")
                    .invoke(seedlingUiData);
            return BaiduSeedlingData.DATA_SOURCE_PKG.equals(String.valueOf(pkg));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static synchronized void install() {
        if (sRegistered) return;
        sRegistered = true;
        NavigationTransport.registerModifier(SERVICE_ID, BaiduSeedlingData.DATA_SOURCE_PKG,
                new SeedlingOutputModifier() {
                    @Override public void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
                        ensureTreePatched(seedlingUiData);
                    }

                    @Override public void onWatchOutput(Bundle data, boolean isTransit) {
                        applyWatchBundle(data, "transport");
                    }
                });
    }

    private static synchronized void installConverterHook(ClassLoader cl, XposedInterface xp) {
        if (sConverterHooked || cl == null || xp == null) return;
        try {
            final Method convM = OHealthCompat.resolveConvertFluidNew(cl);
            if (convM == null) {
                Xp.log(TAG, "seedling converter hook unavailable");
                return;
            }
            convM.setAccessible(true);
            xp.hook(convM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object arg1 = chain.getArg(1);
                    if (arg1 instanceof Bundle) {
                        final Bundle b = (Bundle) arg1;
                        if (!b.containsKey(FluidCardPayload.NOTIFY_LEVEL_KEY)
                                && isBaiduSeedlingBundle(chain.getArg(0), b)) {
                            applyWatchBundle(b, "converter");
                        }
                    }
                    return chain.proceed();
                }
            });
            sConverterHooked = true;
            Xp.log(TAG, "seedling converter hook ready: "
                    + convM.getDeclaringClass().getName() + "#" + convM.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "seedling converter hook failed " + t.getClass().getSimpleName());
        }
    }

    private static boolean isBaiduSeedlingBundle(Object bean, Bundle b) {
        if (BaiduSeedlingData.DATA_SOURCE_PKG.equals(b.getString("KEY_DATA_SOURCE_PKG"))
                || BaiduSeedlingData.SERVICE_ID.equals(b.getString("KEY_SERVICE_ID"))) {
            return true;
        }
        if (bean != null) {
            try {
                final Object pkgObj = bean.getClass().getMethod("getPackageName").invoke(bean);
                if (BaiduSeedlingData.DATA_SOURCE_PKG.equals(String.valueOf(pkgObj))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static void applyWatchBundle(Bundle data, String source) {
        if (data == null) return;
        String pub = sPublishedPage;
        String prevConfirmed = sConfirmedPage;
        sConfirmedPage = pub;
        if (!pub.isEmpty() && !pub.equals(prevConfirmed)) {
            Xp.log(TAG, "seedling watch-output confirmed src=" + source
                    + " page=" + pub
                    + " types=" + data.getString("KEY_TYPES", ""));
        }
        sanitizeColorString(data, "F_COLOR",
                BaiduSeedlingData.PAGE_TAXI_PROGRESS.equals(pub) ? 0xFF53B8FF : 0xFF009DFF);
        sanitizeColorString(data, "BG_COLOR", 0x33FFFFFF);
        BaiduSeedlingData.IndicatorOverride ov = sOverride;
        int level = sPendingVibrate.getAndSet(false) ? 1 : 0;
        data.putInt("KEY_NOTIFY_LEVEL", level);
        data.putInt(FluidCardPayload.NOTIFY_LEVEL_KEY, level);
        data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
        if (level == 1) {
            Xp.log(TAG, "seedling vibrate dispatched src=" + source
                    + " page=" + pub
                    + " types=" + data.getString("KEY_TYPES", ""));
        }
        if (ov != null) {
            applyBundleOverride(data, ov);
        }
    }

    static boolean isReady() {
        return NativeSeedlingClient.isReady()
                && NativeSeedlingClient.forSlot(SERVICE_ID, 0) != null;
    }

    static boolean isTaxiPriorityActive() {
        if (BaiduSeedlingData.PAGE_TAXI_PROGRESS.equals(sPublishedPage)) {
            return true;
        }
        long last = sTaxiLastPublishMs;
        return last > 0L && (android.os.SystemClock.elapsedRealtime() - last) < TAXI_PRIORITY_MS;
    }

    static void bindHostToken(android.os.IBinder token) {
        synchronized (CHANNEL_LOCK) {
            NativeSeedlingClient client = NativeSeedlingClient.forSlot(SERVICE_ID, 0);
            if (client != null) {
                client.bindHostToken(token);
            }
        }
    }

    static void setNotificationKey(String key) {
        synchronized (CHANNEL_LOCK) {
            NativeSeedlingClient client = NativeSeedlingClient.forSlot(SERVICE_ID, 0);
            if (client != null) {
                client.setNotificationKey(key);
            }
        }
    }

    static PublishResult tryPublish(String title, String body, FluidTemplateSpec spec, int level) {
        synchronized (CHANNEL_LOCK) {
            NativeSeedlingClient client = NativeSeedlingClient.forSlot(SERVICE_ID, 0);
            if (!NativeSeedlingClient.isReady() || client == null) {
                return PublishResult.UNAVAILABLE;
            }
            install();
            try {
                BaiduSeedlingData.Result res = BaiduSeedlingAdapter.build(
                        title, body, spec, level, System.currentTimeMillis());
                sOverride = res.override;
                if (level == 1) {
                    sPendingVibrate.set(true);
                }
                sPublishedPage = res.pageId;
                boolean published = client.publish(res.json, res.fingerprint,
                        "baidu snapshot page=" + res.pageId);
                if (published && BaiduSeedlingData.PAGE_TAXI_PROGRESS.equals(res.pageId)) {
                    sTaxiLastPublishMs = android.os.SystemClock.elapsedRealtime();
                }
                return published ? PublishResult.DELIVERED : PublishResult.UNAVAILABLE;
            } catch (Throwable t) {
                Xp.log(TAG, "seedling publish fallback " + t.getClass().getSimpleName());
                return PublishResult.UNAVAILABLE;
            }
        }
    }

    static void clearIfPage(String pageId) {
        synchronized (CHANNEL_LOCK) {
            if (pageId != null && pageId.equals(sPublishedPage)) {
                clear();
            }
        }
    }

    static void clearIfNotPage(String excludedPageId) {
        synchronized (CHANNEL_LOCK) {
            if (excludedPageId == null || !excludedPageId.equals(sPublishedPage)) {
                clear();
            }
        }
    }

    static void clear() {
        synchronized (CHANNEL_LOCK) {
            sOverride = null;
            sPendingVibrate.set(false);
            sPublishedPage = "";
            sConfirmedPage = "";
            sTaxiLastPublishMs = 0L;
            NativeSeedlingClient client = NativeSeedlingClient.forSlot(SERVICE_ID, 0);
            if (client != null) {
                client.clear();
            }
        }
    }

    /** 在 impl.fluid.u#d 入口直接修饰 SeedlingUIData 的节点树与 RawDataMap，精确锁定桌面指示窗与背景。 */
    @SuppressWarnings("unchecked")
    private static void applySeedlingTreeOverride(Object seedlingUiData,
                                                  BaiduSeedlingData.IndicatorOverride ov) {
        try {
            ClassLoader loader = seedlingUiData.getClass().getClassLoader();
            Object root = seedlingUiData.getClass().getMethod("getRootNode").invoke(seedlingUiData);
            if (root == null) return;

            Map<Object, Object> rawMap = null;
            try {
                Object existingRaw = seedlingUiData.getClass().getMethod("getRawDataMap")
                        .invoke(seedlingUiData);
                if (existingRaw instanceof Map<?, ?>) {
                    rawMap = new HashMap<>((Map<Object, Object>) existingRaw);
                } else {
                    rawMap = new HashMap<>();
                }
            } catch (Throwable ignored) {
                rawMap = new HashMap<>();
            }

            Constructor<?> nodeCtor = Class.forName(
                    "com.oplus.seedling.sdk.seedling.EngineTreeNodeData", true, loader)
                    .getConstructor(String.class, String.class, Map.class, List.class);
            Constructor<?> rawCtor = Class.forName(
                    "com.oplus.seedling.sdk.seedling.EngineRawData", true, loader)
                    .getConstructor(String.class, String.class, byte[].class);

            boolean replaceD1 = ov.d1PngBytes != null && ov.d1PngBytes.length > 0;
            String d1Key = null;
            if (replaceD1) {
                d1Key = "assets/images/baidu_d1_" + md5Hex(ov.d1PngBytes).substring(0, 8) + ".png";
                rawMap.put(d1Key, rawCtor.newInstance(d1Key, "image", ov.d1PngBytes));
            }
            boolean replaceD12 = ov.d12PngBytes != null && ov.d12PngBytes.length > 0;
            String d12Key = null;
            if (replaceD12) {
                d12Key = "assets/images/baidu_d12_" + md5Hex(ov.d12PngBytes).substring(0, 8) + ".png";
                rawMap.put(d12Key, rawCtor.newInstance(d12Key, "image", ov.d12PngBytes));
            }
            boolean lockWalkBg = BaiduSeedlingData.PAGE_WALK_AND_BIKE.equals(ov.pageId)
                    && ov.bgColorStart != 0;
            String walkBgHex = lockWalkBg ? toHexArgb(ov.bgColorStart) : null;
            String progressColorHex = (BaiduSeedlingData.PAGE_WALK_AND_BIKE.equals(ov.pageId)
                    && ov.hasProcess && ov.progressColor != 0)
                    ? toHexArgb(ov.progressColor) : null;

            Object compactNode = findAndCleanTree(root, d1Key, d12Key, walkBgHex, progressColorHex, 0);
            Object targetContainer = compactNode != null ? compactNode : root;
            List<Object> containerChildren = getMutableChildren(targetContainer);
            if (containerChildren != null) {
                if (ov.arcIconBytes != null && ov.arcIconBytes.length > 0) {
                    String arcKey = "assets/images/baidu_a_" + md5Hex(ov.arcIconBytes).substring(0, 8) + ".png";
                    rawMap.put(arcKey, rawCtor.newInstance(arcKey, "image", ov.arcIconBytes));
                    Map<String, Object> props = new HashMap<>();
                    props.put("src", arcKey);
                    containerChildren.add(nodeCtor.newInstance("image", "A", props, new ArrayList<Object>()));
                }
                if (ov.miniIconBytes != null && ov.miniIconBytes.length > 0) {
                    String miniKey = "assets/images/baidu_a1_" + md5Hex(ov.miniIconBytes).substring(0, 8) + ".png";
                    rawMap.put(miniKey, rawCtor.newInstance(miniKey, "image", ov.miniIconBytes));
                    Map<String, Object> props = new HashMap<>();
                    props.put("src", miniKey);
                    containerChildren.add(nodeCtor.newInstance("image", "A1", props, new ArrayList<Object>()));
                }
                if (!ov.indicatorText.isEmpty()) {
                    String bHex = toHexArgb(ov.indicatorColor != 0 ? ov.indicatorColor : 0xFFFFFFFF);
                    Map<String, Object> props = new HashMap<>();
                    props.put("text", ov.indicatorText);
                    props.put("value", ov.indicatorText);
                    props.put("color", bHex);
                    containerChildren.add(nodeCtor.newInstance("text", "B", props, new ArrayList<Object>()));
                }
                if (!ov.indicatorRightText.isEmpty()) {
                    String b0Hex = toHexArgb(ov.indicatorRightColor != 0 ? ov.indicatorRightColor : 0xFFFFFFFF);
                    Map<String, Object> props = new HashMap<>();
                    props.put("text", ov.indicatorRightText);
                    props.put("value", ov.indicatorRightText);
                    props.put("color", b0Hex);
                    containerChildren.add(nodeCtor.newInstance("text", "B0", props, new ArrayList<Object>()));
                }
            }

            Method setRawDataMap = seedlingUiData.getClass().getMethod("setRawDataMap", Map.class);
            setRawDataMap.invoke(seedlingUiData, rawMap);
            if (replaceD1 || replaceD12) {
                String logKey = ov.pageId + "|" + (d1Key == null ? "" : d1Key)
                        + "|" + (d12Key == null ? "" : d12Key);
                if (!logKey.equals(sLastTreeLogKey)) {
                    sLastTreeLogKey = logKey;
                    Xp.log(TAG, "seedling tree patched page=" + ov.pageId
                            + " d1=" + (d1Key == null ? "-" : d1Key)
                            + " d12=" + (d12Key == null ? "-" : d12Key)
                            + " b=" + ov.indicatorText
                            + " b0=" + ov.indicatorRightText);
                }
            }
        } catch (Throwable t) {
            Xp.log(TAG, "seedling tree override skipped " + t.getClass().getSimpleName());
        }
    }

    @SuppressWarnings("unchecked")
    private static Object findAndCleanTree(Object node, String d1Key, String d12Key,
                                           String walkBgHex, String progressColorHex, int depth) {
        if (node == null || depth > 24) return null;
        Object foundCompact = null;
        try {
            String type = String.valueOf(node.getClass().getMethod("getType").invoke(node));
            if ("compact".equals(type)) {
                foundCompact = node;
            }
            if (walkBgHex != null) {
                String level = normalizeLevel(String.valueOf(
                        node.getClass().getMethod("getLevel").invoke(node)));
                if ("F1".equals(level)) {
                    Object props = node.getClass().getMethod("getProps").invoke(node);
                    if (props instanceof Map<?, ?>) {
                        ((Map<Object, Object>) props).put("bgColor", walkBgHex);
                        ((Map<Object, Object>) props).put("bg-color", walkBgHex);
                    }
                }
            }
            List<Object> children = getMutableChildren(node);
            if (children != null) {
                Iterator<Object> it = children.iterator();
                while (it.hasNext()) {
                    Object child = it.next();
                    if (child == null) continue;
                    String level = normalizeLevel(String.valueOf(
                            child.getClass().getMethod("getLevel").invoke(child)));
                    if ("A".equals(level) || "A1".equals(level)
                            || "B".equals(level) || "B0".equals(level)) {
                        it.remove();
                        continue;
                    }
                    if (d1Key != null && "D1".equals(level)) {
                        Object props = child.getClass().getMethod("getProps").invoke(child);
                        if (props instanceof Map<?, ?>) {
                            ((Map<Object, Object>) props).put("src", d1Key);
                        }
                    } else if (d12Key != null && "D12".equals(level)) {
                        Object props = child.getClass().getMethod("getProps").invoke(child);
                        if (props instanceof Map<?, ?>) {
                            ((Map<Object, Object>) props).put("src", d12Key);
                        }
                    } else if (progressColorHex != null && "D13".equals(level)) {
                        Object props = child.getClass().getMethod("getProps").invoke(child);
                        if (props instanceof Map<?, ?>) {
                            Map<Object, Object> pm = (Map<Object, Object>) props;
                            pm.put("color", progressColorHex);
                            pm.put("bg-color", "#33FFFFFF");
                        }
                    } else if ("C2".equals(level)) {
                        Object props = child.getClass().getMethod("getProps").invoke(child);
                        if (props instanceof Map<?, ?>) {
                            Map<Object, Object> pm = (Map<Object, Object>) props;
                            Object c = pm.get("color");
                            if (c == null || String.valueOf(c).trim().isEmpty()) {
                                pm.put("color", "#CCFFFFFF");
                            }
                        }
                    }
                    Object sub = findAndCleanTree(child, d1Key, d12Key, walkBgHex, progressColorHex, depth + 1);
                    if (foundCompact == null && sub != null) {
                        foundCompact = sub;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return foundCompact;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> getMutableChildren(Object node) {
        try {
            Object raw = node.getClass().getMethod("getChildren").invoke(node);
            if (raw instanceof List<?>) {
                return (List<Object>) raw;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String normalizeLevel(String level) {
        if (level == null) return "";
        String trimmed = level.trim();
        return trimmed.endsWith("*") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static void sanitizeColorString(Bundle data, String key, int fallbackArgb) {
        if (!data.containsKey(key)) return;
        String raw = data.getString(key, null);
        if (raw == null || raw.isEmpty()) {
            data.putString(key, String.valueOf(fallbackArgb));
            return;
        }
        try {
            Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            data.putString(key, String.valueOf(fallbackArgb));
        }
    }

    private static void applyBundleOverride(Bundle data, BaiduSeedlingData.IndicatorOverride ov) {
        try {
            if (!ov.indicatorText.isEmpty()) {
                data.putString("B", ov.indicatorText);
            } else {
                data.remove("B");
            }
            if (!ov.indicatorRightText.isEmpty()) {
                data.putString("B0", ov.indicatorRightText);
                if (ov.indicatorRightColor != 0) {
                    data.putInt("B0_COLOR", ov.indicatorRightColor);
                }
            } else {
                data.remove("B0");
                data.remove("B0_COLOR");
            }
            if (BaiduSeedlingData.PAGE_WALK_AND_BIKE.equals(ov.pageId)
                    && ov.bgColorStart != 0 && ov.bgColorEnd != 0) {
                data.putInt("F1_COLOR", ov.bgColor != 0 ? ov.bgColor : ov.bgColorStart);
                data.putInt("F1_COLOR_START", ov.bgColorStart);
                data.putInt("F1_COLOR_END", ov.bgColorEnd);
            }
            if (BaiduSeedlingData.PAGE_WALK_AND_BIKE.equals(ov.pageId) && ov.hasProcess) {
                data.putString("PERCENT", String.valueOf(Math.max(0, Math.min(100, ov.progress))));
                if (ov.progressColor != 0) {
                    data.putString("F_COLOR", String.valueOf(ov.progressColor));
                    data.putString("BG_COLOR", String.valueOf(0x33FFFFFF));
                }
            } else if (BaiduSeedlingData.PAGE_TAXI_PROGRESS.equals(ov.pageId) && ov.hasProcess) {
                data.putString("ALL_STEPS", "2");
                data.putString("CURRENT_STEP", String.valueOf(Math.max(1, Math.min(2, ov.currentStep))));
                data.putString("PERCENT", String.valueOf(Math.max(0, Math.min(100, ov.progress))));
            }
        } catch (Throwable t) {
            Xp.log(TAG, "baidu bundle override skipped " + t.getClass().getSimpleName());
        }
    }

    private static String toHexArgb(int color) {
        return String.format("#%08X", color);
    }

    private static volatile byte[] sLastMd5Bytes;
    private static volatile String sLastMd5Hex = "";

    private static String md5Hex(byte[] data) {
        if (data == null || data.length == 0) return "";
        if (data == sLastMd5Bytes && !sLastMd5Hex.isEmpty()) {
            return sLastMd5Hex;
        }
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte v : digest) {
                sb.append(Character.forDigit((v >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(v & 0xF, 16));
            }
            String hex = sb.toString();
            sLastMd5Bytes = data;
            sLastMd5Hex = hex;
            return hex;
        } catch (Throwable ignored) {
            return "";
        }
    }
}
