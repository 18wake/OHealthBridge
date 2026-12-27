package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Parcelable;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;

/**
 * Renders classic {@link FluidTemplateRouter} compatibility cards inside MiUMS
 * ({@code EngineTreeNodeData} + {@code EngineRawData} + watch {@link Bundle}),
 * eliminating the need to fall back to the legacy {@code doInject} channel.
 */
public final class MiumsCompatBridge {
    private static final String SDK_NODE = "com.oplus.seedling.sdk.seedling.EngineTreeNodeData";
    private static final String SDK_RAW = "com.oplus.seedling.sdk.seedling.EngineRawData";
    static final String GENERIC_DATA_SOURCE_PKG = "com.heytap.health:pickup";
    static final String GENERIC_SCENE = "genericCompat";

    private static final Map<Integer, FluidTemplateSpec> GENERIC_SLOT_SPECS =
            new ConcurrentHashMap<Integer, FluidTemplateSpec>();

    private MiumsCompatBridge() {
    }

    static void putGenericSlotSpec(int slot, FluidTemplateSpec spec) {
        if (spec == null) {
            GENERIC_SLOT_SPECS.remove(slot);
        } else {
            GENERIC_SLOT_SPECS.put(slot, spec);
        }
    }

    static FluidTemplateSpec getGenericSlotSpec(int slot) {
        return GENERIC_SLOT_SPECS.get(slot);
    }

    static FluidTemplateSpec findGenericSpecByText(String b1Text, String c1Text, int fallbackSlot) {
        String b1 = b1Text == null ? "" : b1Text.trim();
        String c1 = c1Text == null ? "" : c1Text.trim();
        FluidTemplateSpec byB1 = null;
        if (!b1.isEmpty()) {
            for (FluidTemplateSpec spec : GENERIC_SLOT_SPECS.values()) {
                if (spec == null) continue;
                String sb1 = findTextByLevel(spec, "B1");
                if (sb1.isEmpty() && spec.legacyB1 != null) {
                    sb1 = spec.legacyB1.trim();
                }
                if (!b1.equals(sb1)) {
                    continue;
                }
                if (!c1.isEmpty() && c1.equals(findTextByLevel(spec, "C1"))) {
                    return spec;
                }
                if (byB1 == null) {
                    byB1 = spec;
                }
            }
        }
        return byB1 != null ? byB1 : GENERIC_SLOT_SPECS.get(fallbackSlot);
    }

    static FluidTemplateSpec findGenericSpecForBundle(Bundle data, int fallbackSlot) {
        String b1 = "";
        String c1 = "";
        if (data != null) {
            try {
                ArrayList<?> texts = data.getParcelableArrayList("KEY_TEXTS");
                if (texts != null) {
                    for (Object item : texts) {
                        if (item == null) continue;
                        Object lvlObj = item.getClass().getMethod("getLevel").invoke(item);
                        String lvl = lvlObj == null ? "" : String.valueOf(lvlObj);
                        if (!"B1".equals(lvl) && !"C1".equals(lvl)) continue;
                        Object txtObj = item.getClass().getMethod("getText").invoke(item);
                        String txt = txtObj == null ? "" : String.valueOf(txtObj);
                        if ("B1".equals(lvl)) b1 = txt;
                        else c1 = txt;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return findGenericSpecByText(b1, c1, fallbackSlot);
    }

    private static String findTextByLevel(FluidTemplateSpec spec, String level) {
        if (spec == null || level == null) return "";
        for (FluidTemplateSpec.TextItem item : spec.texts) {
            if (item != null && level.equals(item.level) && item.text != null) {
                return item.text.trim();
            }
        }
        return "";
    }

    public static boolean isGenericCompatFrame(JSONObject root) {
        if (root == null) return false;
        JSONObject options = root.optJSONObject("options");
        JSONObject ui = root.optJSONObject("ui_data");
        if (options == null || ui == null) return false;
        return GENERIC_DATA_SOURCE_PKG.equals(options.optString("dataSourcePkgName", ""))
                && GENERIC_SCENE.equals(ui.optString("scene", ""))
                && ui.has("primaryInfo");
    }

    public static boolean attachGenericCompat(Object seedlingUiData, JSONObject ui) {
        if (seedlingUiData == null || ui == null) return false;
        int slot = ui.optInt("slot", 0);
        FluidTemplateSpec spec = GENERIC_SLOT_SPECS.get(slot);
        if (spec != null) {
            return attachToSeedling(seedlingUiData, spec);
        }
        String title = ui.optString("primaryInfo", "").trim();
        String body = ui.optString("secondaryInfo", "").trim();
        FluidTemplateSpec fallback = new FluidTemplateSpec("generic-compat", "center:common");
        fallback.addText("B1", title, 0xFFFFFFFF, 0);
        if (!body.isEmpty()) {
            fallback.addText("C1", body, 0xCCFFFFFF, 0);
            fallback.addText("C2", body, 0xCCFFFFFF, 0);
        }
        fallback.indicatorText = title;
        fallback.legacyB1 = title;
        fallback.legacyC1 = body;
        fallback.setGradient(0xFF25334A, 0xFF0C1016);
        return attachToSeedling(seedlingUiData, fallback);
    }

    static FluidTemplateSpec buildCompatSpec(Context context, String pkg, String serviceId,
                                             Notification notification, FocusData focus) {
        String title = "";
        String body = "";
        byte[] appIcon = null;
        byte[] notifIcon = null;
        try {
            if (notification != null) {
                String[] parts = FluidNotificationContent.text(notification, focus);
                title = parts[0];
                body = parts[1];
                if (TaobaoSeedlingData.isClickActionNoise(body)) {
                    body = "";
                }
            } else if (focus != null) {
                title = TaobaoSeedlingData.firstNonNoise(focus.title, focus.content);
                body = TaobaoSeedlingData.joinDetails(title, focus.subTitle, focus.content, focus.desc1);
            }
            if (context != null && pkg != null && !pkg.isEmpty()) {
                try {
                    appIcon = FluidNotificationContent.drawableToPng(
                            context.getPackageManager().getApplicationIcon(pkg));
                } catch (PackageManager.NameNotFoundException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        FluidTemplateSpec spec = null;
        try {
            spec = FluidTemplateRouter.route(pkg, title, body, appIcon, notifIcon, focus);
        } catch (Throwable ignored) {
        }
        if (spec == null) {
            spec = new FluidTemplateSpec("compat-" + (serviceId == null ? "common" : serviceId),
                    "center:common");
            String main = TaobaoSeedlingData.firstNonEmpty(title, body, pkg);
            spec.addText("B1", main, 0xFFFFFFFF, 0);
            if (!body.isEmpty() && !body.equals(main)) {
                spec.addText("C1", body, 0xCCFFFFFF, 0);
                spec.addText("C2", body, 0xCCFFFFFF, 0);
            }
            spec.indicatorText = main;
            spec.legacyB1 = main;
            spec.legacyC1 = body;
            if (appIcon != null) {
                spec.addImage("A1", appIcon, false);
                spec.addImage("D1", appIcon, false);
            }
        }
        if (spec.bgColorStart == 0) {
            OfficialLiteSeedlingData.ServiceSpec official = OfficialLiteSeedlingData.specFor(serviceId);
            if (official != null) {
                spec.setGradient(official.bgColorStart, official.bgColorEnd);
            } else {
                spec.setGradient(0xFF25334A, 0xFF0C1016);
            }
        }
        return spec;
    }

    static FluidTemplateSpec buildAmapTaxiCompatSpec(Context context, AmapSceneData event,
                                                     FocusData focus) {
        String title = "";
        String body = "";
        if (focus != null) {
            title = TaobaoSeedlingData.firstNonNoise(focus.title, focus.content);
            body = TaobaoSeedlingData.joinDetails(title, focus.content, focus.desc1);
        }
        if (title.isEmpty() && event != null) {
            title = TaobaoSeedlingData.firstNonNoise(event.title, event.body);
        }
        if (body.isEmpty() && event != null) {
            body = TaobaoSeedlingData.joinDetails(title, event.body);
        }
        byte[] appIcon = null;
        if (context != null) {
            try {
                appIcon = FluidNotificationContent.drawableToPng(
                        context.getPackageManager().getApplicationIcon(OfficialLiteSeedlingData.PKG_AMAP));
            } catch (Throwable ignored) {
            }
        }
        FluidTemplateSpec spec = null;
        try {
            spec = FluidTemplateRouter.buildRideHailing(
                    OfficialLiteSeedlingData.PKG_AMAP, title, body, appIcon, focus);
        } catch (Throwable ignored) {
        }
        if (spec == null) {
            spec = new FluidTemplateSpec("taxi-2step", "center:common");
            spec.addText("B1", title.isEmpty() ? "高德打车" : title, 0xFFFFFFFF, 0);
            if (!body.isEmpty()) {
                spec.addText("C1", body, 0xCCFFFFFF, 0);
                spec.addText("C2", body, 0xCCFFFFFF, 0);
            }
            spec.setGradient(0xFF0B2E5C, 0xFF06152B);
        }
        return spec;
    }

    static boolean attachToSeedling(Object seedlingUiData, FluidTemplateSpec spec) {
        if (seedlingUiData == null || spec == null) return false;
        try {
            ClassLoader loader = seedlingUiData.getClass().getClassLoader();
            Class<?> nodeType = Class.forName(SDK_NODE, true, loader);
            Constructor<?> ctor = nodeType.getConstructor(
                    String.class, String.class, Map.class, List.class);
            List<Object> children = new ArrayList<Object>();

            int bgStart = spec.bgColorStart != 0 ? spec.bgColorStart : 0xFF25334A;
            String bgHex = toHexArgb(bgStart);
            children.add(node(ctor, "expanded", "F1", "bgColor", bgHex, "bg-color", bgHex));
            String category = (spec.keyTypes != null && spec.keyTypes.contains("access-code"))
                    ? "access-code" : "common";
            children.add(node(ctor, "center", "", "category", category));

            boolean hasB = false;
            boolean hasB0 = false;
            boolean hasB1 = false;
            String mainTitle = spec.legacyB1;
            String mainBody = spec.legacyC1;
            for (FluidTemplateSpec.TextItem item : spec.texts) {
                if ("B".equals(item.level)) hasB = true;
                if ("B0".equals(item.level)) hasB0 = true;
                if ("B1".equals(item.level)) hasB1 = true;
                if ((mainTitle == null || mainTitle.isEmpty()) && "B1".equals(item.level)) {
                    mainTitle = item.text;
                }
                if ((mainBody == null || mainBody.isEmpty())
                        && ("C1".equals(item.level) || "C2".equals(item.level))) {
                    mainBody = item.text;
                }
                children.add(node(ctor, "text", item.level,
                        "text", item.text,
                        "color", toHexArgb(item.color != 0 ? item.color : 0xFFFFFFFF)));
            }
            if (!hasB1 && spec.legacyB1 != null && !spec.legacyB1.trim().isEmpty()) {
                children.add(node(ctor, "text", "B1",
                        "text", spec.legacyB1.trim(), "color", "#FFFFFFFF"));
            }
            if (!hasB && spec.indicatorText != null && !spec.indicatorText.isEmpty()) {
                children.add(node(ctor, "text", "B",
                        "text", spec.indicatorText, "color", "#FFFFFFFF"));
            }
            if (!hasB0 && spec.indicatorRightText != null && !spec.indicatorRightText.isEmpty()) {
                int rColor = spec.indicatorRightColor != 0 ? spec.indicatorRightColor : 0xFFFFD166;
                children.add(node(ctor, "text", "B0",
                        "text", spec.indicatorRightText, "color", toHexArgb(rColor)));
            }

            Map<String, Object> rawResources = new HashMap<String, Object>();
            Constructor<?> rawCtor = null;
            try {
                Class<?> rawType = Class.forName(SDK_RAW, true, loader);
                rawCtor = rawType.getConstructor(String.class, String.class, byte[].class);
            } catch (Throwable ignored) {
            }

            if (rawCtor != null) {
                boolean isVerifyCode = "verify-code".equals(spec.sceneName);
                boolean isAccessCode = "access-code".equals(category);
                boolean shareKey = isAccessCode && !isVerifyCode;
                Map<String, String> registeredKeys = new HashMap<String, String>();
                for (FluidTemplateSpec.ImageItem img : spec.images) {
                    if (isVerifyCode) {
                        if (!isAllowedVerifyCodeImageLevel(img.level)) {
                            continue;
                        }
                    } else if (isAccessCode && !isAllowedAccessCodeImageLevel(img.level)) {
                        continue;
                    }
                    if (spec.suppressArcIcon && "A".equals(img.level)) {
                        continue;
                    }
                    boolean hasWebp = img.webpBytes != null && img.webpBytes.length > 0;
                    boolean hasBytes = img.bytes != null && img.bytes.length > 0;
                    if (!hasWebp && !hasBytes) {
                        continue;
                    }
                    String lvlLower = img.level.toLowerCase(Locale.ROOT);
                    if (hasWebp) {
                        String webpKey = "assets/images/compat_" + lvlLower + "_"
                                + Integer.toHexString(Arrays.hashCode(img.webpBytes)) + ".webp";
                        rawResources.put(webpKey, rawCtor.newInstance(webpKey, "image", img.webpBytes));
                        if (hasBytes) {
                            String staticKey = "assets/images/compat_" + lvlLower + "_static_"
                                    + Integer.toHexString(Arrays.hashCode(img.bytes)) + ".png";
                            rawResources.put(staticKey, rawCtor.newInstance(staticKey, "image", img.bytes));
                            children.add(node(ctor, "image", img.level,
                                    "src", webpKey, "aod-static-image", staticKey));
                        } else {
                            children.add(node(ctor, "image", img.level, "src", webpKey));
                        }
                    } else {
                        String contentSig = img.bytes.length + "_" + Arrays.hashCode(img.bytes);
                        String key = shareKey ? registeredKeys.get(contentSig) : null;
                        if (key == null) {
                            key = "assets/images/compat_" + lvlLower + "_"
                                    + Integer.toHexString(Arrays.hashCode(img.bytes)) + ".png";
                            rawResources.put(key, rawCtor.newInstance(key, "image", img.bytes));
                            if (shareKey) {
                                registeredKeys.put(contentSig, key);
                            }
                        }
                        children.add(node(ctor, "image", img.level, "src", key));
                    }
                }
            }

            if (spec.process != null) {
                FluidTemplateSpec.ProcessSpec p = spec.process;
                children.add(node(ctor, "trailing", "", "category", "progress"));
                StringBuilder labels = new StringBuilder("[");
                if (p.d13Nodes != null) {
                    for (int i = 0; i < p.d13Nodes.length; i++) {
                        if (i > 0) labels.append(',');
                        labels.append(p.d13Nodes[i] == null ? "" : p.d13Nodes[i].replace(",", "，"));
                    }
                }
                labels.append(']');
                children.add(node(ctor, "progress", "D13",
                        "step", String.valueOf(p.allSteps),
                        "current-step", String.valueOf(p.currentStep),
                        "percent", String.valueOf(p.percent),
                        "color", toHexArgb(p.foreColorInt != 0 ? p.foreColorInt : 0xFFFFD166),
                        "bg-color", toHexArgb(p.bgColorInt != 0 ? p.bgColorInt : 0x33FFFFFF),
                        "node-labels", labels.toString()));
                if (rawCtor != null && p.d12Bytes != null && p.d12Bytes.length > 0) {
                    String d12Key = "assets/images/compat_d12_"
                            + Integer.toHexString(Arrays.hashCode(p.d12Bytes)) + ".png";
                    rawResources.put(d12Key, rawCtor.newInstance(d12Key, "image", p.d12Bytes));
                    children.add(node(ctor, "image", "D12", "src", d12Key));
                }
            }

            if (!rawResources.isEmpty()) {
                seedlingUiData.getClass().getMethod("setRawDataMap", Map.class)
                        .invoke(seedlingUiData, rawResources);
            }
            Object root = ctor.newInstance(
                    "stack", "", new HashMap<String, Object>(), children);
            seedlingUiData.getClass().getMethod("setRootNode", nodeType).invoke(seedlingUiData, root);
            setFieldQuietly(seedlingUiData, "title", mainTitle == null ? "" : mainTitle);
            setFieldQuietly(seedlingUiData, "des", mainBody == null ? "" : mainBody);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isAllowedAccessCodeImageLevel(String level) {
        return "A0".equals(level) || "D1".equals(level) || "D19".equals(level);
    }

    static boolean isAllowedVerifyCodeImageLevel(String level) {
        return "A".equals(level) || "A1".equals(level) || "D1".equals(level) || "D19".equals(level);
    }

    private static int findTextColor(FluidTemplateSpec spec, String level) {
        if (spec == null || level == null) return 0;
        for (FluidTemplateSpec.TextItem item : spec.texts) {
            if (item != null && level.equals(item.level)) {
                return item.color;
            }
        }
        return 0;
    }

    static void applyWatchBundle(Bundle data, FluidTemplateSpec spec) {
        if (data == null || spec == null) return;
        boolean isVerifyCode = "verify-code".equals(spec.sceneName);
        boolean isAccessCode = spec.keyTypes != null && spec.keyTypes.contains("access-code");
        boolean isCustomTravel = "custom:travel".equals(spec.keyTypes);
        if (isCustomTravel) {
            if (spec.indicatorText != null && !spec.indicatorText.isEmpty()) {
                data.putString("compatLeftText", spec.indicatorText);
            }
            if (spec.indicatorRightText != null && !spec.indicatorRightText.isEmpty()) {
                data.putString("compatRightText", spec.indicatorRightText);
            }
            boolean hasTravelTexts = populateCustomTravelTexts(data, spec);
            data.putString("KEY_TYPES", hasTravelTexts ? "custom:travel" : "center:common");
        } else {
            data.putString("KEY_TYPES", spec.keyTypes);
        }
        data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
        int bgStart = spec.bgColorStart != 0 ? spec.bgColorStart : 0xFF25334A;
        int bgEnd = spec.bgColorEnd != 0 ? spec.bgColorEnd : 0xFF0C1016;
        data.putInt("F1_COLOR", bgStart);
        data.putInt("F1_COLOR_START", bgStart);
        data.putInt("F1_COLOR_END", bgEnd);
        if (isVerifyCode) {
            if (spec.indicatorText != null && !spec.indicatorText.isEmpty()) {
                data.putString("B", spec.indicatorText);
            }
            int bColor = findTextColor(spec, "B");
            if (bColor != 0) {
                data.putInt("B_COLOR", bColor);
            }
            data.remove("B0");
            data.remove("B0_COLOR");
            pruneVerifyCodeBundle(data);
        } else if (isAccessCode) {
            data.remove("B");
            pruneAccessCodeBundle(data);
        } else {
            if (spec.indicatorText != null && !spec.indicatorText.isEmpty()) {
                data.putString("B", spec.indicatorText);
            }
            if (spec.indicatorRightText != null && !spec.indicatorRightText.isEmpty()) {
                data.putString("B0", spec.indicatorRightText);
                if (spec.indicatorRightColor != 0) {
                    data.putInt("B0_COLOR", spec.indicatorRightColor);
                }
            }
        }
        if (spec.process != null) {
            FluidTemplateSpec.ProcessSpec p = spec.process;
            data.putString("ALL_STEPS", String.valueOf(p.allSteps));
            data.putString("CURRENT_STEP", String.valueOf(p.currentStep));
            data.putString("PERCENT", String.valueOf(p.percent));
            data.putString("BG_COLOR", String.valueOf(p.bgColorInt));
            data.putString("F_COLOR", String.valueOf(p.foreColorInt));
            if (p.d13Nodes != null && p.d13Nodes.length > 0) {
                data.putStringArray("KEY_D13_NODES", p.d13Nodes);
            }
        }
        if (spec.transitProcess != null) {
            FluidTemplateSpec.TransitProcessSpec tp = spec.transitProcess;
            data.putStringArray("key_process_transit_node_names", tp.nodeNames);
            data.putIntArray("key_process_transit_node_colors", tp.nodeColors);
            data.putBooleanArray("key_process_transit_node_transfer", tp.nodeTransfers);
            data.putIntArray("key_process_transit_node_types", tp.nodeTypes);
            data.putInt("key_process_transit_cur_index", tp.curIndex);
            data.putBoolean("key_process_transit_is_current", tp.isCurrent);
            data.putBoolean("key_process_transit_is_transfer_line", tp.isTransferLine);
        }
    }

    private static boolean populateCustomTravelTexts(Bundle data, FluidTemplateSpec spec) {
        try {
            ArrayList<Parcelable> texts = data.getParcelableArrayList("KEY_TEXTS");
            if (texts == null || texts.isEmpty()) {
                return false;
            }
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
            if (textInfoClass == null) {
                return false;
            }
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
            for (FluidTemplateSpec.TextItem item : spec.texts) {
                if (item == null || item.level == null || item.text == null || item.text.isEmpty()) {
                    continue;
                }
                if (existingLevels.contains(item.level)) {
                    continue;
                }
                Object created = ctor.newInstance(
                        item.text, item.level,
                        item.color != 0 ? item.color : 0xFFFFFFFF,
                        0L, false, 0, 0, new ArrayList<Object>());
                if (created instanceof Parcelable) {
                    texts.add((Parcelable) created);
                    existingLevels.add(item.level);
                }
            }
            if (spec.indicatorText != null && !spec.indicatorText.isEmpty()
                    && !existingLevels.contains("compatLeftText")) {
                Object left = ctor.newInstance(spec.indicatorText, "compatLeftText",
                        0xFFFFFFFF, 0L, false, 0, 0, new ArrayList<Object>());
                if (left instanceof Parcelable) {
                    texts.add((Parcelable) left);
                    existingLevels.add("compatLeftText");
                }
            }
            if (spec.indicatorRightText != null && !spec.indicatorRightText.isEmpty()
                    && !existingLevels.contains("compatRightText")) {
                int rightColor = spec.indicatorRightColor != 0
                        ? spec.indicatorRightColor : 0xFFFFD166;
                Object right = ctor.newInstance(spec.indicatorRightText, "compatRightText",
                        rightColor, 0L, false, 0, 0, new ArrayList<Object>());
                if (right instanceof Parcelable) {
                    texts.add((Parcelable) right);
                    existingLevels.add("compatRightText");
                }
            }
            return existingLevels.contains("departureStation")
                    || existingLevels.contains("arrivalStation")
                    || existingLevels.contains("title");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void pruneAccessCodeBundle(Bundle data) {
        int prunedImages = 0;
        try {
            ArrayList<?> images = data.getParcelableArrayList("KEY_IMAGES");
            if (images != null && !images.isEmpty()) {
                java.util.Set<String> seen = new java.util.HashSet<String>();
                java.util.Iterator<?> it = images.iterator();
                while (it.hasNext()) {
                    Object item = it.next();
                    if (item == null) continue;
                    Object lvlObj = item.getClass().getMethod("getLevel").invoke(item);
                    String lvl = lvlObj == null ? "" : String.valueOf(lvlObj);
                    if (!isAllowedAccessCodeImageLevel(lvl) || !seen.add(lvl)) {
                        it.remove();
                        prunedImages++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            ArrayList<?> texts = data.getParcelableArrayList("KEY_TEXTS");
            if (texts != null && !texts.isEmpty()) {
                java.util.Iterator<?> it = texts.iterator();
                while (it.hasNext()) {
                    Object item = it.next();
                    if (item == null) continue;
                    Object lvlObj = item.getClass().getMethod("getLevel").invoke(item);
                    String lvl = lvlObj == null ? "" : String.valueOf(lvlObj);
                    if ("B".equals(lvl)) {
                        it.remove();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (prunedImages > 0) {
            dev.ohealth.bridge.Xp.log("OHealthBridge.CompatFluid",
                    "CompatFluid access-code pruned images=" + prunedImages);
        }
    }

    static void pruneVerifyCodeBundle(Bundle data) {
        int prunedImages = 0;
        try {
            ArrayList<?> images = data.getParcelableArrayList("KEY_IMAGES");
            if (images != null && !images.isEmpty()) {
                java.util.Set<String> seen = new java.util.HashSet<String>();
                java.util.Iterator<?> it = images.iterator();
                while (it.hasNext()) {
                    Object item = it.next();
                    if (item == null) continue;
                    Object lvlObj = item.getClass().getMethod("getLevel").invoke(item);
                    String lvl = lvlObj == null ? "" : String.valueOf(lvlObj);
                    if (!isAllowedVerifyCodeImageLevel(lvl) || !seen.add(lvl)) {
                        it.remove();
                        prunedImages++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            ArrayList<?> texts = data.getParcelableArrayList("KEY_TEXTS");
            if (texts != null && !texts.isEmpty()) {
                java.util.Iterator<?> it = texts.iterator();
                while (it.hasNext()) {
                    Object item = it.next();
                    if (item == null) continue;
                    Object lvlObj = item.getClass().getMethod("getLevel").invoke(item);
                    String lvl = lvlObj == null ? "" : String.valueOf(lvlObj);
                    if ("B0".equals(lvl)) {
                        it.remove();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (prunedImages > 0) {
            dev.ohealth.bridge.Xp.log("OHealthBridge.CompatFluid",
                    "CompatFluid verify-code pruned images=" + prunedImages);
        }
    }

    private static void setFieldQuietly(Object target, String fieldName, String value) {
        try {
            Field f = target.getClass().getDeclaredField(fieldName);
            f.setAccessible(true);
            f.set(target, value);
        } catch (Throwable ignored) {
        }
    }

    private static Object node(Constructor<?> ctor, String type, String level,
                               String... attributes) throws Exception {
        Map<String, Object> props = new HashMap<String, Object>();
        for (int i = 0; i + 1 < attributes.length; i += 2) {
            props.put(attributes[i], attributes[i + 1]);
        }
        return ctor.newInstance(type, level, props, new ArrayList<Object>());
    }

    static String toHexArgb(int color) {
        return String.format(Locale.ROOT, "#%08X", color);
    }
}
