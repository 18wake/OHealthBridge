package dev.ohealth.bridge.miums;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Independent Standard watch tree for Taobao flash-buy.  Unlike navigation
 * cards, this uses only the whitelisted Taobao fields plus the Taobao-specific
 * rider image and never navigation labels, icons or routing.  The reflection
 * boundary matches the host SDK's
 * EngineTreeNodeData constructor and the existing SeedlingUIData callback.
 */
public final class TaobaoStandardTree {
    private static final String SDK_NODE = "com.oplus.seedling.sdk.seedling.EngineTreeNodeData";
    private static final String SDK_RAW = "com.oplus.seedling.sdk.seedling.EngineRawData";
    private static final String PACKAGE = "com.taobao.taobao";
    public static final int BG_COLOR_START = 0xFF451E05;
    public static final int BG_COLOR_END = 0xFF1A0B03;
    static final String BG_COLOR_HEX = "#FF451E05";
    static final String RIDER_ASSET = "assets/images/taobao_progress_rider.png";

    private TaobaoStandardTree() {
    }

    static boolean isFlashFrame(JSONObject root) {
        if (root == null) return false;
        JSONObject options = root.optJSONObject("options");
        JSONObject ui = root.optJSONObject("ui_data");
        if (options == null || ui == null) return false;
        return PACKAGE.equals(options.optString("dataSourcePkgName", ""))
                && "foodDelivery".equalsIgnoreCase(ui.optString("scene", ""))
                && ui.has("status")
                && ui.has("progress")
                && ui.has("primaryInfo")
                && ui.has("secondaryInfo");
    }

    /** Returns true only after setRootNode was invoked on the real seedling. */
    static boolean attach(Object seedling, JSONObject ui) {
        return attach(seedling, ui, null);
    }

    /**
     * Adds the optional D12 progress slider image. The image is registered through
     * EngineRawData before setRootNode; failure to register it leaves the text and
     * D13 progress tree intact instead of breaking the whole card.
     */
    static boolean attach(Object seedling, JSONObject ui, byte[] riderPng) {
        if (seedling == null || ui == null) return false;
        try {
            ClassLoader loader = seedling.getClass().getClassLoader();
            Class<?> nodeType = Class.forName(SDK_NODE, true, loader);
            Constructor<?> ctor = nodeType.getConstructor(
                    String.class, String.class, Map.class, List.class);
            List<Object> children = new ArrayList<>();
            String status = ui.optString("status", "").trim();
            String title = ui.optString("title", "").trim();
            String subtitle = ui.optString("subtitle", "").trim();
            int progress = ui.optInt("progress", -1);
            boolean hasProgress = progress >= 0 && progress <= 100;
            String shop = ui.optString("brandName", "").trim();
            String eta = ui.optString("etaText", "").trim();
            // 桌面指示窗 B 保持简短状态；手表大卡大标题 B1 优先展示完整焦点标题（如「骑士正在店内取货，请耐心等待」），
            // 仅在标题为空或为通用兜底名「淘宝闪购」且有明确 status 时回退到 status。
            boolean genericTitle = title.isEmpty() || "淘宝闪购".equals(title);
            String cardTitle = (!genericTitle || status.isEmpty()) ? title : status;
            String indicatorTitle = status.isEmpty() ? cardTitle : status;
            // 正文 C1/C2 优先展示焦点副标题（如「骑士已到店 · CoCo都可·现...」）；
            // 无副标题时依次回退 etaText / status，并在不重复时补入已识别的店名。
            String line = subtitle.equals(cardTitle) ? "" : subtitle;
            if (line.isEmpty() && !eta.isEmpty() && !cardTitle.contains(eta)) {
                line = eta;
            }
            if (line.isEmpty() && !status.isEmpty() && !cardTitle.contains(status)) {
                line = status;
            }
            if (!shop.isEmpty() && !line.contains(shop) && !cardTitle.contains(shop)) {
                line = line.isEmpty() ? shop : line + " · " + shop;
            }
            children.add(node(ctor, "expanded", "F1",
                    "bgColor", BG_COLOR_HEX, "bg-color", BG_COLOR_HEX));
            children.add(node(ctor, "center", "", "category", "common"));
            children.add(node(ctor, "text", "B",
                    "text", indicatorTitle, "color", "#FFFFFF"));
            children.add(node(ctor, "text", "B0",
                    "text", ui.optString("eta", ""), "color", "#FFD166"));
            children.add(node(ctor, "text", "B1",
                    "text", cardTitle, "color", "#FFFFFF"));
            children.add(node(ctor, "text", "C1",
                    "text", line, "color", "#CCFFFFFF"));
            children.add(node(ctor, "text", "C2",
                    "text", line, "color", "#CCFFFFFF"));
            if (hasProgress) {
                // 三个节点之间只有两段。D13 需要段内百分比，超级岛给的是总百分比。
                boolean second = progress >= 50;
                int percent = (second ? progress - 50 : progress) * 2;
                children.add(node(ctor, "trailing", "", "category", "progress"));
                children.add(node(ctor, "progress", "D13",
                        "step", "2", "current-step", second ? "2" : "1",
                        "percent", Integer.toString(percent),
                        "color", "#FFD166", "bg-color", "#33FFFFFF",
                        "node-labels", "[接单,取货,送达]"));
                if (isPng(riderPng)) {
                    attachRiderImage(seedling, loader, ctor, children, riderPng);
                }
            }
            Object root = ctor.newInstance(
                    "stack", "", new HashMap<String, Object>(), children);
            seedling.getClass().getMethod("setRootNode", nodeType).invoke(seedling, root);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void attachRiderImage(Object seedling, ClassLoader loader,
                                         Constructor<?> ctor, List<Object> children,
                                         byte[] riderPng) {
        try {
            Class<?> rawType = Class.forName(SDK_RAW, true, loader);
            Constructor<?> rawCtor = rawType.getConstructor(
                    String.class, String.class, byte[].class);
            Object raw = rawCtor.newInstance(RIDER_ASSET, "image", riderPng);
            Map<String, Object> resources = new HashMap<>();
            resources.put(RIDER_ASSET, raw);
            seedling.getClass().getMethod("setRawDataMap", Map.class)
                    .invoke(seedling, resources);
            children.add(node(ctor, "image", "D12", "src", RIDER_ASSET));
        } catch (Throwable ignored) {
            // Keep the Standard text/progress card available when a host build
            // does not expose EngineRawData or setRawDataMap.
        }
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
