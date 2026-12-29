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

import org.json.JSONObject;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.StandardTreeBuilder;
import dev.ohealth.bridge.miums.UmsChannel;
import dev.ohealth.bridge.miums.UmsRenderHook;
import dev.ohealth.bridge.miums.VirtualUmsBootstrap;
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
    private static final UmsChannel[] CHANNELS = new UmsChannel[]{
            UmsChannel.of(TravelSeedlingData.TRAIN_SERVICE_ID),
            UmsChannel.of(TravelSeedlingData.FLIGHT_SERVICE_ID)
    };
    private static final Map<String, Integer> sActivePkgs = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> sRegisteredKeys = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> sUnmatchedPkgsLogged = new ConcurrentHashMap<>();
    private static volatile ClassLoader sAppCl;
    private static final ThreadLocal<Boolean> IN_TREE_HOOK = new ThreadLocal<>();
    private static final WeakHashMap<Object, Boolean> PATCHED_TREES = new WeakHashMap<>();
    private static volatile boolean sTreeHooked;
    private static volatile boolean sStandardRegistered;
    private static volatile String sLastTreeLogKey = "";
    private static volatile String sLastOutputLogKey = "";
    private static volatile String sLastPublishLogKey = "";

    private TravelSeedlingChannel() {
    }

    public static synchronized void install(ClassLoader cl, XposedInterface xp) {
        sAppCl = cl;
        registerStandardTreeBuilder();
        ensureTransportModifier(TravelSeedlingData.TRAIN_SERVICE_ID, "com.MobileTicket");
        ensureTransportModifier(TravelSeedlingData.FLIGHT_SERVICE_ID, "com.umetrip.android.msky.app");
    }

    private static void registerStandardTreeBuilder() {
        if (sStandardRegistered) return;
        sStandardRegistered = true;
        VirtualUmsBootstrap.registerStandardTreeBuilder(new StandardTreeBuilder() {
            @Override
            public boolean matches(JSONObject root) {
                if (root == null) return false;
                JSONObject ui = root.optJSONObject("ui_data");
                if (ui == null) return false;
                String sid = ui.optString("serviceId", "");
                return TravelSeedlingData.TRAIN_SERVICE_ID.equals(sid)
                        || TravelSeedlingData.FLIGHT_SERVICE_ID.equals(sid);
            }

            @Override
            public boolean attach(Object seedlingUiData, JSONObject ui) {
                if (seedlingUiData == null || ui == null) return false;
                String sid = ui.optString("serviceId", "");
                int slot = TravelSeedlingData.FLIGHT_SERVICE_ID.equals(sid) ? 1 : 0;
                TravelSeedlingData.IndicatorOverride ov = sOverrides[slot];
                if (ov != null && sid.equals(ov.serviceId)) {
                    synchronized (PATCHED_TREES) {
                        PATCHED_TREES.put(seedlingUiData, Boolean.TRUE);
                    }
                    IN_TREE_HOOK.set(Boolean.TRUE);
                    try {
                        return attachTravelTree(seedlingUiData, ov);
                    } finally {
                        IN_TREE_HOOK.remove();
                    }
                }
                IN_TREE_HOOK.set(Boolean.TRUE);
                try {
                    boolean ok = attachTravelTreeFromJson(seedlingUiData, ui, sid);
                    if (ok) {
                        synchronized (PATCHED_TREES) {
                            PATCHED_TREES.put(seedlingUiData, Boolean.TRUE);
                        }
                    }
                    return ok;
                } finally {
                    IN_TREE_HOOK.remove();
                }
            }
        });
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

    private static void ensureTransportModifier(final String serviceId, final String pkg) {
        if (serviceId == null || pkg == null || pkg.isEmpty()) return;
        final String key = serviceId + "|" + pkg;
        if (sRegisteredKeys.putIfAbsent(key, Boolean.TRUE) != null) return;
        final int slot = TravelSeedlingData.FLIGHT_SERVICE_ID.equals(serviceId) ? 1 : 0;
        NavigationTransport.registerHook(serviceId, pkg, new UmsRenderHook.Adapter() {
            @Override
            public void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
                ensureTreePatched(seedlingUiData);
            }

            @Override
            public void onWatchOutput(Bundle data, boolean isTransit) {
                if (data == null) return;
                TravelSeedlingData.IndicatorOverride ov = sOverrides[slot];
                if (ov != null && serviceId.equals(ov.serviceId)) {
                    applyWatchBundle(data, ov, "transport");
                }
            }

            @Override
            public void onConvertBundle(Bundle data) {
                if (data == null) return;
                TravelSeedlingData.IndicatorOverride ov = sOverrides[slot];
                if (ov != null && serviceId.equals(ov.serviceId)) {
                    applyWatchBundle(data, ov, "converter");
                }
            }

            @Override
            public boolean matchesBundle(Object bean, Bundle data) {
                TravelSeedlingData.IndicatorOverride ov = resolveOverrideForBundle(bean, data);
                return ov != null && serviceId.equals(ov.serviceId);
            }
        }, true);
    }

    static boolean isReady(int slot) {
        return slot >= 0 && slot < SLOT_COUNT && CHANNELS[slot].isReady();
    }

    static void setNotificationKey(int slot, String key) {
        if (slot < 0 || slot >= SLOT_COUNT) return;
        CHANNELS[slot].setNotificationKey(0, key);
    }

    static PublishResult tryPublish(int slot, String targetPkg, String title, String body,
                                    FluidTemplateSpec spec, int level) {
        if (slot < 0 || slot >= SLOT_COUNT || targetPkg == null || targetPkg.isEmpty()) {
            return PublishResult.UNAVAILABLE;
        }
        String sid = TravelSeedlingData.serviceIdForSlot(slot);
        UmsChannel channel = CHANNELS[slot];
        if (!channel.isReady()) {
            return PublishResult.UNAVAILABLE;
        }
        ensureTransportModifier(sid, targetPkg);
        try {
            TravelSeedlingData.Result res = TravelSeedlingData.build(
                    slot, targetPkg, title, body, spec, level, System.currentTimeMillis());
            sOverrides[slot] = res.override;
            sActivePkgs.put(targetPkg, slot);
            boolean published = channel.publish(0, res.json, res.fingerprint,
                    "travel sid=" + sid + " flight=" + res.override.isFlight, level == 1);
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
        if (old != null && !old.dataSourcePkg.isEmpty()) {
            Integer mapped = sActivePkgs.get(old.dataSourcePkg);
            if (mapped != null && mapped == slot) {
                sActivePkgs.remove(old.dataSourcePkg);
            }
        }
        CHANNELS[slot].clear(0);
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
        data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
        boolean hasTravelTexts = false;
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
            hasTravelTexts = populateTravelTexts(data, ov);
        } catch (Throwable t) {
            Xp.log(TAG, "travel bundle override skipped " + t.getClass().getSimpleName());
        }
        if (hasTravelTexts || hasExistingTravelLevel(data)) {
            data.putString("KEY_TYPES", "custom:travel");
        } else {
            String currentTypes = data.getString("KEY_TYPES", "");
            if (currentTypes == null || currentTypes.isEmpty()) {
                data.putString("KEY_TYPES", "center:common");
            }
        }
        String outKey = source + "|" + ov.serviceId + "|" + ov.indicatorText
                + "|" + ov.indicatorRightText + "|" + data.getString("KEY_TYPES", "");
        if (!outKey.equals(sLastOutputLogKey)) {
            sLastOutputLogKey = outKey;
            Xp.log(TAG, "travel watch-output confirmed src=" + source
                    + " sid=" + ov.serviceId
                    + " types=" + data.getString("KEY_TYPES", "")
                    + " travelTexts=" + hasTravelTexts
                    + " keys=" + data.keySet());
        }
    }

    private static boolean hasExistingTravelLevel(Bundle data) {
        try {
            ArrayList<Parcelable> texts = data.getParcelableArrayList("KEY_TEXTS");
            if (texts == null || texts.isEmpty()) return false;
            for (Object item : texts) {
                if (item == null) continue;
                Object lvl = item.getClass().getMethod("getLevel").invoke(item);
                if ("departureStation".equals(lvl) || "arrivalStation".equals(lvl)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 100% 纯 MiUMS 管线补齐 {@code custom:travel} 所需的自定义 {@code KEY_TEXTS} 槽位，
     * 仅在成功补齐（或已包含车站字段）时才切换到 {@code custom:travel}，否则保留 UPK 原生 {@code center:common}。
     */
    private static boolean populateTravelTexts(Bundle data, TravelSeedlingData.IndicatorOverride ov) {
        try {
            ArrayList<Parcelable> texts = data.getParcelableArrayList("KEY_TEXTS");
            if (texts == null || texts.isEmpty()) return false;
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
            if (textInfoClass == null) return false;
            Constructor<?> ctor;
            try {
                ctor = textInfoClass.getConstructor(
                        String.class, String.class, int.class, long.class,
                        boolean.class, int.class, int.class, ArrayList.class);
            } catch (NoSuchMethodException ignored) {
                ctor = textInfoClass.getConstructor(
                        String.class, String.class, int.class, long.class,
                        boolean.class, int.class, int.class, List.class);
            }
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
            return existingLevels.contains("departureStation")
                    || existingLevels.contains("arrivalStation")
                    || existingLevels.contains("title");
        } catch (Throwable t) {
            Xp.log(TAG, "travel KEY_TEXTS populate skipped " + t.getClass().getSimpleName());
            return false;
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

    /** 构造与 Standard 引擎一致的扁平 stack 节点树并挂到 SeedlingUIData。 */
    private static boolean attachTravelTree(Object seedlingUiData,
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

            List<Object> children = new ArrayList<>();
            String bgHex = toHexArgb(ov.bgColorStart);
            Map<String, Object> expandedProps = new HashMap<>();
            expandedProps.put("bgColor", bgHex);
            expandedProps.put("bg-color", bgHex);
            children.add(nodeCtor.newInstance("expanded", "F1", expandedProps, new ArrayList<Object>()));

            Map<String, Object> centerProps = new HashMap<>();
            centerProps.put("category", "common");
            children.add(nodeCtor.newInstance("center", "", centerProps, new ArrayList<Object>()));

            addTextIfNonEmpty(children, nodeCtor, "B", ov.indicatorText,
                    toHexArgb(ov.indicatorColor != 0 ? ov.indicatorColor : 0xFFFFFFFF));
            addTextIfNonEmpty(children, nodeCtor, "B0", ov.indicatorRightText,
                    toHexArgb(ov.indicatorRightColor != 0 ? ov.indicatorRightColor : 0xFFFFD166));
            addTextIfNonEmpty(children, nodeCtor, "title", ov.statusTitle,
                    toHexArgb(ov.statusColor != 0 ? ov.statusColor : 0xFF4DA3FF));
            addTextIfNonEmpty(children, nodeCtor, "number", ov.number, "#CCFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "date", ov.date, "#CCFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "departureStation", ov.depStation, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "arrivalStation", ov.arrStation, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "departureTime", ov.depTime, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "arrivalTime", ov.arrTime, "#CCFFFFFF");
            String sub1Text = ov.sub2.isEmpty() ? ov.sub1 : (ov.sub1 + " ");
            addTextIfNonEmpty(children, nodeCtor, "subTitle1", sub1Text,
                    toHexArgb(ov.sub1Color != 0 ? ov.sub1Color : 0xCCFFFFFF));
            addTextIfNonEmpty(children, nodeCtor, "subTitle2", ov.sub2,
                    toHexArgb(ov.sub2Color != 0 ? ov.sub2Color : 0xFF66C7FF));
            addTextIfNonEmpty(children, nodeCtor, "compatLeftText", ov.indicatorText, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "compatRightText", ov.indicatorRightText,
                    toHexArgb(ov.indicatorRightColor != 0 ? ov.indicatorRightColor : 0xFFFFD166));
            addTextIfNonEmpty(children, nodeCtor, "B1", ov.headline, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "C1", ov.sub1,
                    toHexArgb(ov.sub1Color != 0 ? ov.sub1Color : 0xCCFFFFFF));
            addTextIfNonEmpty(children, nodeCtor, "C2", ov.sub2,
                    toHexArgb(ov.sub2Color != 0 ? ov.sub2Color : 0xFF66C7FF));
            if (miniKey != null) {
                children.add(makeImageNode(nodeCtor, "A1", miniKey));
                children.add(makeImageNode(nodeCtor, "icon", miniKey));
                children.add(makeImageNode(nodeCtor, "D1", miniKey));
            }

            Object root = nodeCtor.newInstance("stack", "", new HashMap<String, Object>(), children);

            if (!rawMap.isEmpty()) {
                seedlingUiData.getClass().getMethod("setRawDataMap", Map.class).invoke(seedlingUiData, rawMap);
            }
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

            String logKey = ov.serviceId + "|" + ov.dataSourcePkg + "|" + ov.statusTitle
                    + "|" + ov.indicatorText + "|" + ov.indicatorRightText;
            if (!logKey.equals(sLastTreeLogKey)) {
                sLastTreeLogKey = logKey;
                Xp.log(TAG, "travel tree attached sid=" + ov.serviceId
                        + " pkg=" + ov.dataSourcePkg
                        + " title=" + ov.statusTitle
                        + " b=" + ov.indicatorText
                        + " b0=" + ov.indicatorRightText);
            }
            return true;
        } catch (Throwable t) {
            Xp.log(TAG, "travel tree attach failed " + t.getClass().getSimpleName());
            return false;
        }
    }

    /** 内存覆盖缺失时（例如冷启动重投），直接从 ui_data JSON 构造扁平 stack 节点树。 */
    private static boolean attachTravelTreeFromJson(Object seedlingUiData, JSONObject ui, String sid) {
        try {
            ClassLoader loader = seedlingUiData.getClass().getClassLoader();
            Class<?> nodeType = Class.forName(
                    "com.oplus.seedling.sdk.seedling.EngineTreeNodeData", true, loader);
            Constructor<?> nodeCtor = nodeType.getConstructor(
                    String.class, String.class, Map.class, List.class);

            String statusTitle = ui.optString("statusTitle", ui.optString("title", "")).trim();
            String headline = ui.optString("headline", statusTitle).trim();
            String sub1 = ui.optString("sub1", "").trim();
            String sub2 = ui.optString("sub2", "").trim();
            String capsuleLeft = ui.optString("capsuleLeftText", "").trim();
            String capsuleRight = ui.optString("capsuleRightText", "").trim();
            String depStation = ui.optString("startPlace", "").trim();
            String arrStation = ui.optString("arrivePlace", "").trim();
            String depTime = ui.optString("startTime", "").trim();
            String arrTime = ui.optString("endTime", "").trim();
            String info = ui.optString("info", "").trim();
            String rawBg = ui.optString("cardBgColor", "").trim();
            String bgHex = (rawBg.matches("^#[0-9A-Fa-f]{6}$") || rawBg.matches("^#[0-9A-Fa-f]{8}$"))
                    ? rawBg.toUpperCase(java.util.Locale.US) : "#FF0A2F52";

            List<Object> children = new ArrayList<>();
            Map<String, Object> expandedProps = new HashMap<>();
            expandedProps.put("bgColor", bgHex);
            expandedProps.put("bg-color", bgHex);
            children.add(nodeCtor.newInstance("expanded", "F1", expandedProps, new ArrayList<Object>()));

            Map<String, Object> centerProps = new HashMap<>();
            centerProps.put("category", "common");
            children.add(nodeCtor.newInstance("center", "", centerProps, new ArrayList<Object>()));

            addTextIfNonEmpty(children, nodeCtor, "B", capsuleLeft, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "B0", capsuleRight, "#FFFFD166");
            addTextIfNonEmpty(children, nodeCtor, "title", statusTitle, "#FF4DA3FF");
            addTextIfNonEmpty(children, nodeCtor, "number", info, "#CCFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "departureStation", depStation, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "arrivalStation", arrStation, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "departureTime", depTime, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "arrivalTime", arrTime, "#CCFFFFFF");
            String sub1Text = sub2.isEmpty() ? sub1 : (sub1 + " ");
            addTextIfNonEmpty(children, nodeCtor, "subTitle1", sub1Text, "#CCFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "subTitle2", sub2, "#FF66C7FF");
            addTextIfNonEmpty(children, nodeCtor, "compatLeftText", capsuleLeft, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "compatRightText", capsuleRight, "#FFFFD166");
            addTextIfNonEmpty(children, nodeCtor, "B1", headline, "#FFFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "C1", sub1, "#CCFFFFFF");
            addTextIfNonEmpty(children, nodeCtor, "C2", sub2, "#FF66C7FF");

            Object root = nodeCtor.newInstance("stack", "", new HashMap<String, Object>(), children);
            seedlingUiData.getClass().getMethod("setRootNode", nodeType).invoke(seedlingUiData, root);
            try {
                java.lang.reflect.Field titleField =
                        seedlingUiData.getClass().getDeclaredField("title");
                titleField.setAccessible(true);
                titleField.set(seedlingUiData, statusTitle);
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Field desField =
                        seedlingUiData.getClass().getDeclaredField("des");
                desField.setAccessible(true);
                desField.set(seedlingUiData, sub2.isEmpty() ? sub1 : (sub1 + " " + sub2));
            } catch (Throwable ignored) {
            }
            String logKey = sid + "|json|" + statusTitle + "|" + capsuleLeft + "|" + capsuleRight;
            if (!logKey.equals(sLastTreeLogKey)) {
                sLastTreeLogKey = logKey;
                Xp.log(TAG, "travel tree attached (json) sid=" + sid
                        + " title=" + statusTitle
                        + " b=" + capsuleLeft
                        + " b0=" + capsuleRight);
            }
            return true;
        } catch (Throwable t) {
            Xp.log(TAG, "travel json tree attach failed " + t.getClass().getSimpleName());
            return false;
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
