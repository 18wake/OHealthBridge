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
 * <p>采用手表原生 48sp 彩色大码模板 {@code center:access-code} + {@code F1} 深灰黑背景
 * （#FF2B2B2E → #FF141416），并优先挂载超级岛提取的图标（{@code ui_data.islandIconB64}）
 * 至 {@code A0}/{@code D1}（不发 {@code A}/{@code A1}，避免胶囊双图），
 * 同时将 3D 包裹图挂载至 {@code D19}（WebP + PNG 静态兜底）。</p>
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
    private static final int MAX_PRODUCT_WEBP_B64_LEN = 200000;
    private static final int MAX_PRODUCT_PNG_B64_LEN = 70000;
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
            String header = ui.optString("cardHeader", "").trim();
            String subline = ui.optString("cardDetail", "").trim();
            if (header.isEmpty() || subline.isEmpty()) {
                String[] parts = splitStationDot(station);
                if (header.isEmpty()) {
                    header = !parts[0].isEmpty() ? parts[0] : station;
                }
                if (subline.isEmpty()) {
                    String detailPart = stripPickupPointPrefix(parts[1]);
                    subline = !detailPart.isEmpty() ? detailPart : label;
                }
            }
            if (subline.equals(header)) {
                subline = "待取件";
            }
            rememberC2(code, subline);
            String capsuleRight = ui.optString("capsuleText", "").trim();
            if (capsuleRight.isEmpty()) {
                capsuleRight = ui.optString("rightText", "").trim();
            }
            String accentHex = sanitizeHexColor(ui.optString("accentColor", ""), "#FFD166");

            children.add(node(ctor, "expanded", "F1",
                    "bgColor", BG_COLOR_HEX, "bg-color", BG_COLOR_HEX));
            children.add(node(ctor, "center", "", "category", "access-code"));
            children.add(node(ctor, "text", "B0", "text", capsuleRight, "color", accentHex));
            children.add(node(ctor, "text", "B1", "text", code, "color", accentHex));
            children.add(node(ctor, "text", "C1", "text", header, "color", "#FFE7E7E7"));
            children.add(node(ctor, "text", "C2", "text", subline, "color", "#FF8F8F8F"));

            byte[] iconBytes = decodeIcon(ui.optString("islandIconB64", ""));
            if (!isPng(iconBytes)) {
                iconBytes = isPng(fallbackLogoPng) ? fallbackLogoPng : null;
            }
            byte[] productWebp = decodeWebp(ui.optString("productWebpB64", ""));
            byte[] productPng = decodePng(ui.optString("productPngB64", ""), MAX_PRODUCT_PNG_B64_LEN);
            if (iconBytes != null || productWebp != null || productPng != null) {
                attachImages(seedling, loader, ctor, children, iconBytes, productWebp, productPng);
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

    private static String[] splitStationDot(String text) {
        if (text == null) return new String[]{"", ""};
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return new String[]{"", ""};
        int idx = -1;
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch == '·' || ch == '•' || ch == '・') {
                idx = i;
                break;
            }
        }
        if (idx > 0 && idx < trimmed.length() - 1) {
            String left = trimmed.substring(0, idx).trim();
            String right = trimmed.substring(idx + 1).trim();
            if (!left.isEmpty() && !right.isEmpty()) {
                return new String[]{left, right};
            }
        }
        return new String[]{trimmed, ""};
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

    private static byte[] decodeWebp(String b64) {
        if (b64 == null || b64.isEmpty() || b64.length() > MAX_PRODUCT_WEBP_B64_LEN) return null;
        try {
            byte[] decoded = Base64.getDecoder().decode(b64);
            return isWebp(decoded) ? decoded : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void attachImages(Object seedling, ClassLoader loader,
                                     Constructor<?> ctor, List<Object> children,
                                     byte[] iconPng, byte[] productWebp,
                                     byte[] productStaticPng) {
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
                children.add(node(ctor, "image", "D1", "src", iconKey));
            }
            if (productWebp != null && productStaticPng != null) {
                String webpKey = "assets/images/express_d19_"
                        + Integer.toHexString(Arrays.hashCode(productWebp)) + ".webp";
                String staticKey = "assets/images/express_d19_static_"
                        + Integer.toHexString(Arrays.hashCode(productStaticPng)) + ".png";
                resources.put(webpKey, rawCtor.newInstance(webpKey, "image", productWebp));
                resources.put(staticKey, rawCtor.newInstance(staticKey, "image", productStaticPng));
                children.add(node(ctor, "image", "D19",
                        "src", webpKey, "aod-static-image", staticKey));
            } else if (productStaticPng != null) {
                String staticKey = "assets/images/express_d19_static_"
                        + Integer.toHexString(Arrays.hashCode(productStaticPng)) + ".png";
                resources.put(staticKey, rawCtor.newInstance(staticKey, "image", productStaticPng));
                children.add(node(ctor, "image", "D19", "src", staticKey));
            } else if (productWebp != null) {
                String webpKey = "assets/images/express_d19_"
                        + Integer.toHexString(Arrays.hashCode(productWebp)) + ".webp";
                resources.put(webpKey, rawCtor.newInstance(webpKey, "image", productWebp));
                children.add(node(ctor, "image", "D19", "src", webpKey));
            }
            if (!resources.isEmpty()) {
                seedling.getClass().getMethod("setRawDataMap", Map.class)
                        .invoke(seedling, resources);
            }
        } catch (Throwable ignored) {
            // Keep the Standard text card available when EngineRawData is unavailable.
        }
    }

    private static boolean isWebp(byte[] data) {
        return data != null && data.length > 16
                && data[0] == 'R' && data[1] == 'I'
                && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E'
                && data[10] == 'B' && data[11] == 'P';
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
