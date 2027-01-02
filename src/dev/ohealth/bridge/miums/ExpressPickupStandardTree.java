package dev.ohealth.bridge.miums;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 快递取件码独立 Standard 手表节点树。
 *
 * <p>采用手表原生 {@code center:multi-texts}（{@code template2 / res/U0.xml}）方案 A：
 * {@code F1} 深灰黑背景（#FF2B2B2E → #FF141416），{@code A0}/{@code D1} 图标（84×84，
 * 不发 {@code A}/{@code A1}，避免胶囊双图），右上 {@code B1} 彩色大码（36px/276px）与
 * {@code C2} 品牌/取件码标签（24px/276px，手表端 {@code multi-texts} 读取 {@code C2} 作为
 * 右上第二行），底部全宽 {@code C25} 完整驿站名（24px/372px），
 * 不发 {@code C1}/{@code C3}/{@code B4}/{@code D19}。</p>
 */
public final class ExpressPickupStandardTree {
    private static final String SDK_NODE = "com.oplus.seedling.sdk.seedling.EngineTreeNodeData";
    private static final String SDK_RAW = "com.oplus.seedling.sdk.seedling.EngineRawData";
    static final String DATA_SOURCE_PKG = "com.heytap.health:express";
    static final String SCENE = "expressPickup";
    public static final int BG_COLOR_START = 0xFF2B2B2E;
    public static final int BG_COLOR_END = 0xFF141416;
    public static final int C2_COLOR = 0xFF8F8F8F;
    static final String BG_COLOR_HEX = "#FF2B2B2E";
    static final String FALLBACK_LOGO_ASSET = "assets/images/express_pickup_logo.png";
    private static final int MAX_ICON_B64_LEN = 90000;
    private static final Map<String, String> CODE_TO_C2 = new ConcurrentHashMap<>();

    public static void rememberC2(String code, String c2Text) {
        if (code == null || c2Text == null) return;
        String k = code.trim();
        String v = c2Text.trim();
        if (k.isEmpty() || v.isEmpty()) return;
        if (CODE_TO_C2.size() > 32) {
            CODE_TO_C2.clear();
        }
        CODE_TO_C2.put(k, v);
    }

    public static String lookupC2(String code) {
        if (code == null) return null;
        String k = code.trim();
        if (k.isEmpty()) return null;
        return CODE_TO_C2.get(k);
    }

    private ExpressPickupStandardTree() {
    }

    static boolean isExpressFrame(JSONObject root) {
        if (root == null) return false;
        JSONObject options = root.optJSONObject("options");
        JSONObject ui = root.optJSONObject("ui_data");
        if (options == null || ui == null) return false;
        return DATA_SOURCE_PKG.equals(options.optString("dataSourcePkgName", ""))
                && SCENE.equals(ui.optString("scene", ""))
                && ui.has("title")
                && ui.has("primaryInfo")
                && ui.has("secondaryInfo");
    }

    static boolean attach(Object seedling, JSONObject ui, byte[] fallbackLogoPng) {
        if (seedling == null || ui == null) return false;
        try {
            ClassLoader loader = seedling.getClass().getClassLoader();
            Class<?> nodeType = Class.forName(SDK_NODE, true, loader);
            Constructor<?> ctor = nodeType.getConstructor(
                    String.class, String.class, Map.class, List.class);
            List<Object> children = new ArrayList<>();
            String code = ui.optString("title", "").trim();
            String station = ui.optString("subtitle", "").trim();
            String label = ui.optString("pickupLabel", "").trim();
            if (label.isEmpty()) label = "取件码";
            String bottomLine = !station.isEmpty()
                    ? station
                    : stripPickupPointPrefix(ui.optString("cardDetail", "").trim());
            if (bottomLine.isEmpty() || bottomLine.equals(label)) {
                bottomLine = "待取件";
            }
            rememberC2(code, bottomLine);
            String capsuleRight = ui.optString("capsuleText", "").trim();
            if (capsuleRight.isEmpty()) {
                capsuleRight = ui.optString("rightText", "").trim();
            }
            String accentHex = sanitizeHexColor(ui.optString("accentColor", ""), "#FFD166");

            children.add(node(ctor, "expanded", "F1",
                    "bgColor", BG_COLOR_HEX, "bg-color", BG_COLOR_HEX));
            children.add(node(ctor, "center", "", "category", "multi-texts"));
            children.add(node(ctor, "text", "B0", "text", capsuleRight, "color", accentHex));
            children.add(node(ctor, "text", "B1", "text", code, "color", accentHex));
            children.add(node(ctor, "text", "C2", "text", label, "color", "#FFE7E7E7"));
            children.add(node(ctor, "text", "C25", "text", bottomLine, "color", "#FF8F8F8F"));

            byte[] iconBytes = decodeIcon(ui.optString("islandIconB64", ""));
            if (!isPng(iconBytes)) {
                iconBytes = isPng(fallbackLogoPng) ? fallbackLogoPng : null;
            }
            byte[] cardIconBytes = decodeIcon(ui.optString("cardIconB64", ""));
            if (!isPng(cardIconBytes)) {
                cardIconBytes = iconBytes;
            }
            if (iconBytes != null || cardIconBytes != null) {
                attachImages(seedling, loader, ctor, children, iconBytes, cardIconBytes);
            }

            Object root = ctor.newInstance(
                    "stack", "", new HashMap<String, Object>(), children);
            seedling.getClass().getMethod("setRootNode", nodeType).invoke(seedling, root);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String stripPickupPointPrefix(String text) {
        if (text == null) return "";
        String trimmed = text.trim();
        if (trimmed.startsWith("取件点:") || trimmed.startsWith("取件点：")) {
            return trimmed.substring(4).trim();
        }
        return trimmed;
    }

    private static byte[] decodeIcon(String b64) {
        return decodePng(b64, MAX_ICON_B64_LEN);
    }

    private static byte[] decodePng(String b64, int maxLen) {
        if (b64 == null || b64.isEmpty() || b64.length() > maxLen) return null;
        try {
            byte[] decoded = Base64.getDecoder().decode(b64);
            return isPng(decoded) ? decoded : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void attachImages(Object seedling, ClassLoader loader,
                                     Constructor<?> ctor, List<Object> children,
                                     byte[] iconPng, byte[] cardIconPng) {
        try {
            Class<?> rawType = Class.forName(SDK_RAW, true, loader);
            Constructor<?> rawCtor = rawType.getConstructor(
                    String.class, String.class, byte[].class);
            Map<String, Object> resources = new HashMap<>();
            if (iconPng != null) {
                String iconKey = "assets/images/express_icon_"
                        + Integer.toHexString(Arrays.hashCode(iconPng)) + ".png";
                resources.put(iconKey, rawCtor.newInstance(iconKey, "image", iconPng));
                children.add(node(ctor, "image", "A0", "src", iconKey));
                if (cardIconPng != null && !Arrays.equals(cardIconPng, iconPng)) {
                    String cardKey = "assets/images/express_d1_"
                            + Integer.toHexString(Arrays.hashCode(cardIconPng)) + ".png";
                    resources.put(cardKey, rawCtor.newInstance(cardKey, "image", cardIconPng));
                    children.add(node(ctor, "image", "D1", "src", cardKey));
                } else {
                    children.add(node(ctor, "image", "D1", "src", iconKey));
                }
            } else if (cardIconPng != null) {
                String cardKey = "assets/images/express_d1_"
                        + Integer.toHexString(Arrays.hashCode(cardIconPng)) + ".png";
                resources.put(cardKey, rawCtor.newInstance(cardKey, "image", cardIconPng));
                children.add(node(ctor, "image", "D1", "src", cardKey));
            }
            if (!resources.isEmpty()) {
                seedling.getClass().getMethod("setRawDataMap", Map.class)
                        .invoke(seedling, resources);
            }
        } catch (Throwable ignored) {
            // Keep the Standard text card available when EngineRawData is unavailable.
        }
    }

    private static String sanitizeHexColor(String raw, String fallback) {
        if (raw == null) return fallback;
        String trimmed = raw.trim();
        if (trimmed.matches("^#[0-9A-Fa-f]{6}$") || trimmed.matches("^#[0-9A-Fa-f]{8}$")) {
            return trimmed.toUpperCase(java.util.Locale.US);
        }
        return fallback;
    }

    private static boolean isPng(byte[] data) {
        return data != null && data.length > 24
                && data[0] == (byte) 137 && data[1] == 80
                && data[2] == 78 && data[3] == 71
                && data[4] == 13 && data[5] == 10
                && data[6] == 26 && data[7] == 10;
    }

    private static Object node(Constructor<?> ctor, String type, String level,
                               String... attributes) throws Exception {
        Map<String, Object> props = new HashMap<>();
        for (int i = 0; i + 1 < attributes.length; i += 2) {
            props.put(attributes[i], attributes[i + 1]);
        }
        return ctor.newInstance(type, level, props, new ArrayList<Object>());
    }
}
