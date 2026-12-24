package dev.ohealth.bridge.fluid;

import android.os.Bundle;
import android.os.Parcelable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.miums.NativeSeedlingClient;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.SeedlingOutputModifier;
import io.github.libxposed.api.XposedInterface;

/**
 * 12306 火车/高铁（536877079，slot 0）与航班（536872751，slot 1）官方 Seedling 通道。
 *
 * <p>因为两个官方 UPK 的 {@code entry: "notification"} 模板本体为空壳（RemoteView），
 * 这里在 {@code SeedlingUIData} 层直接挂载原老模板的 {@code custom:travel} 完整节点树与资源，
 * 并在 {@code ConverterWorker#convertFluidNew} 中强制 {@code KEY_TYPES="custom:travel"}、
 * 震动档位及桌面指示窗（无 A、A1 应用 Logo、B 白色、B0 金色 #FFFFD166）。完全自挂载，
 * 严格按 {@code sActivePkgs} 隔离。</p>
 */
public final class TravelSeedlingChannel {
    private static final String TAG = "OHealthBridge.Travel";
    private static final int SLOT_COUNT = 2;

    enum PublishResult {
        DELIVERED,
        UNAVAILABLE
    }

    private static final TravelSeedlingData.IndicatorOverride[] sOverrides =
            new TravelSeedlingData.IndicatorOverride[SLOT_COUNT];
    private static final AtomicBoolean[] sPendingVibrate = new AtomicBoolean[]{
            new AtomicBoolean(false), new AtomicBoolean(false)
    };
    private static final Map<String, Integer> sActivePkgs = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> sRegisteredKeys = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> sUnmatchedPkgsLogged = new ConcurrentHashMap<>();
    private static volatile ClassLoader sAppCl;
    private static final ThreadLocal<Boolean> IN_TREE_HOOK = new ThreadLocal<>();
    private static final WeakHashMap<Object, Boolean> PATCHED_TREES = new WeakHashMap<>();
    private static volatile boolean sTreeHooked;
    private static volatile boolean sConverterHooked;
    private static volatile String sLastTreeLogKey = "";
    private static volatile String sLastOutputLogKey = "";
    private static volatile String sLastPublishLogKey = "";

    private TravelSeedlingChannel() {
    }

    public static synchronized void install(ClassLoader cl, XposedInterface xp) {
        sAppCl = cl;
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
            try {
                Method mTitle = uiCls.getDeclaredMethod("getTitle");
                mTitle.setAccessible(true);
                xp.hook(mTitle).intercept(hooker);
                hookedAny = true;
            } catch (Throwable ignored) {
            }
            try {
                final XposedInterface.Hooker ctorHooker = new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object res = chain.proceed();
                        if (sOverrides[0] != null || sOverrides[1] != null) {
                            Object self = chain.getThisObject();
                            if (self != null && !Boolean.TRUE.equals(IN_TREE_HOOK.get())) {
                                ensureTreePatched(self);
                            }
                        }
                        return res;
                    }
                };
                for (Constructor<?> ctor : uiCls.getDeclaredConstructors()) {
                    try {
                        ctor.setAccessible(true);
                        xp.hook(ctor).intercept(ctorHooker);
                        hookedAny = true;
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            if (hookedAny) {
                sTreeHooked = true;
                Xp.log(TAG, "travel tree SDK hooks ready");
            }
        } catch (Throwable t) {
            Xp.log(TAG, "travel tree SDK hooks unavailable " + t.getClass().getSimpleName());
        }
    }

    private static synchronized void installConverterHook(ClassLoader cl, XposedInterface xp) {
        if (sConverterHooked || cl == null || xp == null) return;
        try {
            final Method convM = OHealthCompat.resolveConvertFluidNew(cl);
            if (convM == null) {
                Xp.log(TAG, "travel converter hook unavailable");
                return;
            }
            convM.setAccessible(true);
            xp.hook(convM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object arg1 = chain.getArg(1);
                    if (arg1 instanceof Bundle) {
                        final Bundle b = (Bundle) arg1;
                        final TravelSeedlingData.IndicatorOverride ov =
                                resolveOverrideForBundle(chain.getArg(0), b);
                        if (ov != null) {
                            applyWatchBundle(b, ov, "converter");
                        }
                    }
                    return chain.proceed();
                }
            });
            sConverterHooked = true;
            Xp.log(TAG, "travel converter hook ready: "
                    + convM.getDeclaringClass().getName() + "#" + convM.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "travel converter hook failed " + t.getClass().getSimpleName());
        }
    }

    private static void ensureTransportModifier(final String serviceId, final String pkg) {
        if (serviceId == null || pkg == null || pkg.isEmpty()) return;
        final String key = serviceId + "|" + pkg;
        if (sRegisteredKeys.putIfAbsent(key, Boolean.TRUE) != null) return;
        NavigationTransport.registerModifier(serviceId, pkg, new SeedlingOutputModifier() {
            @Override
            public void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
                ensureTreePatched(seedlingUiData);
            }

            @Override
            public void onWatchOutput(Bundle data, boolean isTransit) {
                if (data == null) return;
                Integer slotObj = sActivePkgs.get(pkg);
                if (slotObj == null) return;
                TravelSeedlingData.IndicatorOverride ov = sOverrides[slotObj];
                if (ov != null && serviceId.equals(ov.serviceId)) {
                    applyWatchBundle(data, ov, "transport");
                }
            }
        });
    }

    static boolean isReady(int slot) {
        if (slot < 0 || slot >= SLOT_COUNT) return false;
        String sid = TravelSeedlingData.serviceIdForSlot(slot);
        return NativeSeedlingClient.isReady()
                && NativeSeedlingClient.forSlot(sid, 0) != null;
    }

    static void setNotificationKey(int slot, String key) {
        if (slot < 0 || slot >= SLOT_COUNT) return;
        String sid = TravelSeedlingData.serviceIdForSlot(slot);
        NativeSeedlingClient client = NativeSeedlingClient.forSlot(sid, 0);
        if (client != null) {
            client.setNotificationKey(key);
        }
    }

    static PublishResult tryPublish(int slot, String targetPkg, String title, String body,
                                    FluidTemplateSpec spec, int level) {
        if (slot < 0 || slot >= SLOT_COUNT || targetPkg == null || targetPkg.isEmpty()) {
            return PublishResult.UNAVAILABLE;
        }
        String sid = TravelSeedlingData.serviceIdForSlot(slot);
        NativeSeedlingClient client = NativeSeedlingClient.forSlot(sid, 0);
        if (!NativeSeedlingClient.isReady() || client == null) {
            return PublishResult.UNAVAILABLE;
        }
        ensureTransportModifier(sid, targetPkg);
        try {
            TravelSeedlingData.Result res = TravelSeedlingData.build(
                    slot, targetPkg, title, body, spec, level, System.currentTimeMillis());
            sOverrides[slot] = res.override;
            sActivePkgs.put(targetPkg, slot);
            if (level == 1) {
                sPendingVibrate[slot].set(true);
            }
            boolean published = client.publish(res.json, res.fingerprint,
                    "travel sid=" + sid + " flight=" + res.override.isFlight);
            if (published) {
                String pubKey = slot + "|" + targetPkg + "|" + res.override.statusTitle
                        + "|" + res.override.indicatorText + "|" + res.override.indicatorRightText;
                if (!pubKey.equals(sLastPublishLogKey)) {
                    sLastPublishLogKey = pubKey;
                    Xp.log(TAG, "travel publish slot=" + slot
                            + " pkg=" + targetPkg
                            + " title=" + res.override.statusTitle
                            + " ind=" + res.override.indicatorText + "|" + res.override.indicatorRightText);
                }
            }
            return published ? PublishResult.DELIVERED : PublishResult.UNAVAILABLE;
        } catch (Throwable t) {
            Xp.log(TAG, "travel publish fallback " + t.getClass().getSimpleName());
            return PublishResult.UNAVAILABLE;
        }
    }

    static void clearSlot(int slot) {
        if (slot < 0 || slot >= SLOT_COUNT) return;
        TravelSeedlingData.IndicatorOverride old = sOverrides[slot];
        sOverrides[slot] = null;
        sPendingVibrate[slot].set(false);
        if (old != null && !old.dataSourcePkg.isEmpty()) {
            Integer mapped = sActivePkgs.get(old.dataSourcePkg);
            if (mapped != null && mapped == slot) {
                sActivePkgs.remove(old.dataSourcePkg);
            }
        }
        String sid = TravelSeedlingData.serviceIdForSlot(slot);
        NativeSeedlingClient client = NativeSeedlingClient.forSlot(sid, 0);
        if (client != null) {
            client.clear();
        }
    }

    private static TravelSeedlingData.IndicatorOverride resolveOverrideForBundle(Object bean, Bundle b) {
        String pkg = b.getString("KEY_DATA_SOURCE_PKG", "");
        if ((pkg == null || pkg.isEmpty()) && bean != null) {
            try {
                Object pkgObj = bean.getClass().getMethod("getPackageName").invoke(bean);
                if (pkgObj != null) pkg = String.valueOf(pkgObj);
            } catch (Throwable ignored) {
            }
        }
        if (pkg != null && !pkg.isEmpty()) {
            Integer slotObj = sActivePkgs.get(pkg);
            if (slotObj != null && slotObj >= 0 && slotObj < SLOT_COUNT) {
                TravelSeedlingData.IndicatorOverride ov = sOverrides[slotObj];
                if (ov != null) return ov;
            }
        }
        String sid = b.getString("KEY_SERVICE_ID", "");
        if (TravelSeedlingData.TRAIN_SERVICE_ID.equals(sid) && sOverrides[0] != null) {
            return sOverrides[0];
        }
        if (TravelSeedlingData.FLIGHT_SERVICE_ID.equals(sid) && sOverrides[1] != null) {
            return sOverrides[1];
        }
        return null;
    }

    private static void applyWatchBundle(Bundle data, TravelSeedlingData.IndicatorOverride ov,
                                         String source) {
        if (data == null || ov == null) return;
        data.putString("KEY_TYPES", "custom:travel");
        data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
        int level = -1;
        if ("transport".equals(source)) {
            level = sPendingVibrate[ov.slot].getAndSet(false) ? 1 : 0;
            data.putInt("KEY_NOTIFY_LEVEL", level);
        }
        try {
            if (!ov.indicatorText.isEmpty()) {
                data.putString("B", ov.indicatorText);
                data.putString("compatLeftText", ov.indicatorText);
            } else {
                data.remove("B");
            }
            if (!ov.indicatorRightText.isEmpty()) {
                data.putString("B0", ov.indicatorRightText);
                data.putString("compatRightText", ov.indicatorRightText);
                if (ov.indicatorRightColor != 0) {
                    data.putInt("B0_COLOR", ov.indicatorRightColor);
                }
            } else {
                data.remove("B0");
                data.remove("B0_COLOR");
            }
            data.putInt("F1_COLOR", ov.bgColorStart);
            data.putInt("F1_COLOR_START", ov.bgColorStart);
            data.putInt("F1_COLOR_END", ov.bgColorEnd);
            populateTravelTexts(data, ov);
        } catch (Throwable t) {
            Xp.log(TAG, "travel bundle override skipped " + t.getClass().getSimpleName());
        }
        String outKey = source + "|" + ov.serviceId + "|" + ov.indicatorText + "|" + ov.indicatorRightText + "|" + level;
        if (level == 1 || !outKey.equals(sLastOutputLogKey)) {
            sLastOutputLogKey = outKey;
            Xp.log(TAG, "travel watch-output confirmed src=" + source
                    + " sid=" + ov.serviceId
                    + " types=" + data.getString("KEY_TYPES", "")
                    + " notify=" + level
                    + " keys=" + data.keySet());
        }
    }

    /**
     * 100% 纯 MiUMS 管线补齐 {@code custom:travel} 所需的自定义 {@code KEY_TEXTS} 槽位，
     * 不再经由旧通道 {@code doInject} 额外派发手表卡片。
     */
    private static void populateTravelTexts(Bundle data, TravelSeedlingData.IndicatorOverride ov) {
        try {
            ArrayList<Parcelable> texts = data.getParcelableArrayList("KEY_TEXTS");
            if (texts == null || texts.isEmpty()) return;
            Set<String> existingLevels = new HashSet<String>();
            Class<?> textInfoClass = null;
            for (Object item : texts) {
                if (item == null) continue;
                if (textInfoClass == null) {
                    textInfoClass = item.getClass();
                }
                Object lvl = item.getClass().getMethod("getLevel").invoke(item);
                if (lvl != null) {
                    existingLevels.add(String.valueOf(lvl));
                }
            }
            if (textInfoClass == null) return;
            Constructor<?> ctor = textInfoClass.getConstructor(
                    String.class, String.class, int.class, long.class,
                    boolean.class, int.class, int.class, ArrayList.class);
            String sub1Text = ov.sub2.isEmpty() ? ov.sub1 : (ov.sub1 + " ");
            appendMissingTravelText(texts, existingLevels, ctor, "title", ov.statusTitle,
                    ov.statusColor != 0 ? ov.statusColor : 0xFF4DA3FF);
            appendMissingTravelText(texts, existingLevels, ctor, "number", ov.number, 0xCCFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "date", ov.date, 0xCCFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "departureStation", ov.depStation, 0xFFFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "arrivalStation", ov.arrStation, 0xFFFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "departureTime", ov.depTime, 0xFFFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "arrivalTime", ov.arrTime, 0xCCFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "subTitle1", sub1Text,
                    ov.sub1Color != 0 ? ov.sub1Color : 0xCCFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "subTitle2", ov.sub2,
                    ov.sub2Color != 0 ? ov.sub2Color : 0xFF66C7FF);
            appendMissingTravelText(texts, existingLevels, ctor, "compatLeftText", ov.indicatorText, 0xFFFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "compatRightText", ov.indicatorRightText,
                    ov.indicatorRightColor != 0 ? ov.indicatorRightColor : 0xFFFFD166);
            appendMissingTravelText(texts, existingLevels, ctor, "B1", ov.headline, 0xFFFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "C1", ov.sub1,
                    ov.sub1Color != 0 ? ov.sub1Color : 0xCCFFFFFF);
            appendMissingTravelText(texts, existingLevels, ctor, "C2", ov.sub2,
                    ov.sub2Color != 0 ? ov.sub2Color : 0xFF66C7FF);
        } catch (Throwable t) {
            Xp.log(TAG, "travel KEY_TEXTS populate skipped " + t.getClass().getSimpleName());
        }
    }

    private static void appendMissingTravelText(ArrayList<Parcelable> texts,
                                                Set<String> existingLevels,
                                                Constructor<?> ctor,
                                                String level, String value, int color)
            throws Exception {
        if (value == null || value.isEmpty() || existingLevels.contains(level)) {
            return;
        }
        Object item = ctor.newInstance(value, level, color, 0L, false, 0, 0, new ArrayList<Object>());
        if (item instanceof Parcelable) {
            texts.add((Parcelable) item);
            existingLevels.add(level);
        }
    }

    private static void ensureTreePatched(Object seedlingUiData) {
        if (seedlingUiData == null || Boolean.TRUE.equals(IN_TREE_HOOK.get())) return;
        final String pkg;
        try {
            Object p = seedlingUiData.getClass().getMethod("getDataSourcePkgName")
                    .invoke(seedlingUiData);
            pkg = p == null ? "" : String.valueOf(p);
        } catch (Throwable ignored) {
            return;
        }
        Integer slotObj = pkg.isEmpty() ? null : sActivePkgs.get(pkg);
        TravelSeedlingData.IndicatorOverride ov = (slotObj != null && slotObj >= 0 && slotObj < SLOT_COUNT)
                ? sOverrides[slotObj] : null;
        if (ov == null && (pkg.isEmpty()
                || "com.miui.personalassistant".equals(pkg)
                || "com.coloros.sceneservice".equals(pkg))) {
            try {
                Object titleObj = seedlingUiData.getClass().getMethod("getTitle").invoke(seedlingUiData);
                String titleStr = titleObj == null ? "" : String.valueOf(titleObj).trim();
                if (!titleStr.isEmpty()) {
                    for (int i = 0; i < SLOT_COUNT; i++) {
                        TravelSeedlingData.IndicatorOverride cand = sOverrides[i];
                        if (cand != null && titleStr.equals(cand.statusTitle)) {
                            ov = cand;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (ov == null) {
            if ((sOverrides[0] != null || sOverrides[1] != null)
                    && !"com.baidu.BaiduMap".equals(pkg)
                    && !"com.autonavi.minimap".equals(pkg)) {
                String key = pkg.isEmpty() ? "<empty>" : pkg;
                if (sUnmatchedPkgsLogged.putIfAbsent(key, Boolean.TRUE) == null) {
                    String titleStr = "";
                    try {
                        Object titleObj = seedlingUiData.getClass().getMethod("getTitle").invoke(seedlingUiData);
                        titleStr = titleObj == null ? "" : String.valueOf(titleObj).trim();
                    } catch (Throwable ignored) {
                    }
                    Xp.log(TAG, "travel tree unmatched pkg=" + key + " title=" + titleStr);
                }
            }
            return;
        }
        boolean alreadyPatched;
        synchronized (PATCHED_TREES) {
            alreadyPatched = PATCHED_TREES.containsKey(seedlingUiData);
        }
        if (alreadyPatched) {
            boolean needsRepatch = false;
            IN_TREE_HOOK.set(Boolean.TRUE);
            try {
                Object root = seedlingUiData.getClass().getMethod("getRootNode").invoke(seedlingUiData);
                Object titleObj = seedlingUiData.getClass().getMethod("getTitle").invoke(seedlingUiData);
                String titleStr = titleObj == null ? "" : String.valueOf(titleObj).trim();
                needsRepatch = (root == null || titleStr.isEmpty());
            } catch (Throwable ignored) {
            } finally {
                IN_TREE_HOOK.remove();
            }
            if (!needsRepatch) return;
        } else {
            synchronized (PATCHED_TREES) {
                PATCHED_TREES.put(seedlingUiData, Boolean.TRUE);
            }
        }
        IN_TREE_HOOK.set(Boolean.TRUE);
        try {
            attachTravelTree(seedlingUiData, ov);
        } finally {
            IN_TREE_HOOK.remove();
        }
    }

    /** 构造与原老模板一致的 custom:travel 完整节点树并挂到 SeedlingUIData。 */
    private static void attachTravelTree(Object seedlingUiData,
                                         TravelSeedlingData.IndicatorOverride ov) {
        try {
            ClassLoader loader = seedlingUiData.getClass().getClassLoader();
            Class<?> nodeType = Class.forName(
                    "com.oplus.seedling.sdk.seedling.EngineTreeNodeData", true, loader);
            Constructor<?> nodeCtor = nodeType.getConstructor(
                    String.class, String.class, Map.class, List.class);
            Constructor<?> rawCtor = Class.forName(
                    "com.oplus.seedling.sdk.seedling.EngineRawData", true, loader)
                    .getConstructor(String.class, String.class, byte[].class);

            Map<Object, Object> rawMap = new HashMap<>();
            String miniKey = null;
            if (ov.miniIconBytes != null && ov.miniIconBytes.length > 0) {
                miniKey = "assets/images/travel_logo_" + md5Hex(ov.miniIconBytes).substring(0, 8) + ".png";
                rawMap.put(miniKey, rawCtor.newInstance(miniKey, "image", ov.miniIconBytes));
            }

            // 1) compact 桌面指示窗（无 A 图标、A1 应用 Logo、B 白色、B0 金色）
            List<Object> compactChildren = new ArrayList<>();
            if (miniKey != null) {
                compactChildren.add(makeImageNode(nodeCtor, "A1", miniKey));
            }
            if (!ov.indicatorText.isEmpty()) {
                compactChildren.add(makeTextNode(nodeCtor, "B", ov.indicatorText,
                        toHexArgb(ov.indicatorColor != 0 ? ov.indicatorColor : 0xFFFFFFFF)));
            }
            if (!ov.indicatorRightText.isEmpty()) {
                compactChildren.add(makeTextNode(nodeCtor, "B0", ov.indicatorRightText,
                        toHexArgb(ov.indicatorRightColor != 0 ? ov.indicatorRightColor : 0xFFFFD166)));
            }
            Object compactNode = nodeCtor.newInstance(
                    "compact", "", new HashMap<String, Object>(), compactChildren);

            // 2) expanded（F1 深蓝底 + center:common 包含原 custom:travel 全部槽位）
            List<Object> centerChildren = new ArrayList<>();
            addTextIfNonEmpty(centerChildren, nodeCtor, "title", ov.statusTitle,
                    toHexArgb(ov.statusColor != 0 ? ov.statusColor : 0xFF4DA3FF));
            addTextIfNonEmpty(centerChildren, nodeCtor, "number", ov.number, "#CCFFFFFF");
            addTextIfNonEmpty(centerChildren, nodeCtor, "date", ov.date, "#CCFFFFFF");
            addTextIfNonEmpty(centerChildren, nodeCtor, "departureStation", ov.depStation, "#FFFFFFFF");
            addTextIfNonEmpty(centerChildren, nodeCtor, "arrivalStation", ov.arrStation, "#FFFFFFFF");
            addTextIfNonEmpty(centerChildren, nodeCtor, "departureTime", ov.depTime, "#FFFFFFFF");
            addTextIfNonEmpty(centerChildren, nodeCtor, "arrivalTime", ov.arrTime, "#CCFFFFFF");
            String sub1Text = ov.sub2.isEmpty() ? ov.sub1 : (ov.sub1 + " ");
            addTextIfNonEmpty(centerChildren, nodeCtor, "subTitle1", sub1Text,
                    toHexArgb(ov.sub1Color != 0 ? ov.sub1Color : 0xCCFFFFFF));
            addTextIfNonEmpty(centerChildren, nodeCtor, "subTitle2", ov.sub2,
                    toHexArgb(ov.sub2Color != 0 ? ov.sub2Color : 0xFF66C7FF));
            addTextIfNonEmpty(centerChildren, nodeCtor, "compatLeftText", ov.indicatorText, "#FFFFFFFF");
            addTextIfNonEmpty(centerChildren, nodeCtor, "compatRightText", ov.indicatorRightText,
                    toHexArgb(ov.indicatorRightColor != 0 ? ov.indicatorRightColor : 0xFFFFD166));
            // 兜底槽位 B1 / C1 / C2
            addTextIfNonEmpty(centerChildren, nodeCtor, "B1", ov.headline, "#FFFFFFFF");
            addTextIfNonEmpty(centerChildren, nodeCtor, "C1", ov.sub1,
                    toHexArgb(ov.sub1Color != 0 ? ov.sub1Color : 0xCCFFFFFF));
            addTextIfNonEmpty(centerChildren, nodeCtor, "C2", ov.sub2,
                    toHexArgb(ov.sub2Color != 0 ? ov.sub2Color : 0xFF66C7FF));
            if (miniKey != null) {
                centerChildren.add(makeImageNode(nodeCtor, "icon", miniKey));
                centerChildren.add(makeImageNode(nodeCtor, "D1", miniKey));
            }

            Map<String, Object> centerProps = new HashMap<>();
            centerProps.put("category", "common");
            Object centerNode = nodeCtor.newInstance("center", "", centerProps, centerChildren);

            String bgHex = toHexArgb(ov.bgColorStart);
            Map<String, Object> expandedProps = new HashMap<>();
            expandedProps.put("bgColor", bgHex);
            expandedProps.put("bg-color", bgHex);
            List<Object> expandedChildren = new ArrayList<>();
            expandedChildren.add(centerNode);
            Object expandedNode = nodeCtor.newInstance("expanded", "F1", expandedProps, expandedChildren);

            List<Object> rootChildren = new ArrayList<>();
            rootChildren.add(compactNode);
            rootChildren.add(expandedNode);
            Object root = nodeCtor.newInstance("stack", "", new HashMap<String, Object>(), rootChildren);

            seedlingUiData.getClass().getMethod("setRawDataMap", Map.class).invoke(seedlingUiData, rawMap);
            seedlingUiData.getClass().getMethod("setRootNode", nodeType).invoke(seedlingUiData, root);
            try {
                java.lang.reflect.Field titleField =
                        seedlingUiData.getClass().getDeclaredField("title");
                titleField.setAccessible(true);
                titleField.set(seedlingUiData, ov.statusTitle);
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Field desField =
                        seedlingUiData.getClass().getDeclaredField("des");
                desField.setAccessible(true);
                desField.set(seedlingUiData, ov.sub2.isEmpty() ? ov.sub1 : (ov.sub1 + " " + ov.sub2));
            } catch (Throwable ignored) {
            }
            if (!ov.dataSourcePkg.isEmpty()) {
                try {
                    java.lang.reflect.Field pkgField =
                            seedlingUiData.getClass().getDeclaredField("dataSourcePkgName");
                    pkgField.setAccessible(true);
                    Object existing = pkgField.get(seedlingUiData);
                    if (existing == null || String.valueOf(existing).trim().isEmpty()) {
                        pkgField.set(seedlingUiData, ov.dataSourcePkg);
                    }
                } catch (Throwable ignored) {
                }
            }

            String logKey = ov.serviceId + "|" + ov.dataSourcePkg + "|" + ov.indicatorText + "|" + ov.indicatorRightText;
            if (!logKey.equals(sLastTreeLogKey)) {
                sLastTreeLogKey = logKey;
                Xp.log(TAG, "travel tree attached sid=" + ov.serviceId
                        + " pkg=" + ov.dataSourcePkg
                        + " b=" + ov.indicatorText
                        + " b0=" + ov.indicatorRightText);
            }
        } catch (Throwable t) {
            Xp.log(TAG, "travel tree attach failed " + t.getClass().getSimpleName());
        }
    }

    private static void addTextIfNonEmpty(List<Object> list, Constructor<?> nodeCtor,
                                          String level, String text, String colorHex) throws Exception {
        if (text != null && !text.isEmpty()) {
            list.add(makeTextNode(nodeCtor, level, text, colorHex));
        }
    }

    private static Object makeTextNode(Constructor<?> nodeCtor, String level,
                                       String text, String colorHex) throws Exception {
        Map<String, Object> props = new HashMap<>();
        props.put("text", text);
        props.put("value", text);
        props.put("color", colorHex);
        return nodeCtor.newInstance("text", level, props, new ArrayList<Object>());
    }

    private static Object makeImageNode(Constructor<?> nodeCtor, String level, String src) throws Exception {
        Map<String, Object> props = new HashMap<>();
        props.put("src", src);
        return nodeCtor.newInstance("image", level, props, new ArrayList<Object>());
    }

    private static String toHexArgb(int color) {
        return String.format("#%08X", color);
    }

    private static String md5Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "00000000";
        }
    }
}
