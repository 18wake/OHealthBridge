package dev.ohealth.bridge.miums;

import com.oplus.seedling.sdk.seedling.EngineRawData;
import com.oplus.seedling.sdk.seedling.EngineTreeNodeData;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Map;

/** Exercises the real Standard callback tree path with the JVM SDK node stub. */
public final class TaobaoStandardTreeTest {
    private static int checks;

    private static void check(boolean ok) {
        checks++;
        if (!ok) throw new AssertionError("taobao standard check " + checks);
    }

    public static final class FakeSeedling {
        public EngineTreeNodeData root;
        public Map<String, Object> rawData;
        public void setRootNode(EngineTreeNodeData root) {
            this.root = root;
        }
        public void setRawDataMap(Map<String, Object> rawData) {
            this.rawData = rawData;
        }
    }

    private static JSONObject root(int progress, String eta, String etaText,
                                   String status, String title, String brandName) throws Exception {
        return root(progress, eta, etaText, status, title, "", brandName);
    }

    private static JSONObject root(int progress, String eta, String etaText,
                                   String status, String title, String subtitle,
                                   String brandName) throws Exception {
        JSONObject options = new JSONObject();
        options.put("dataSourcePkgName", "com.taobao.taobao");
        options.put("pageId", "pages/index");
        JSONObject ui = new JSONObject();
        ui.put("title", title);
        ui.put("subtitle", subtitle);
        if (brandName != null) ui.put("brandName", brandName);
        ui.put("status", status);
        ui.put("eta", eta);
        ui.put("etaText", etaText);
        ui.put("progress", progress);
        ui.put("progressText", progress < 0 ? "" : progress + "%");
        ui.put("detail", "不应展示的大卡详情 · " + status + " · " + etaText);
        ui.put("primaryInfo", title);
        ui.put("secondaryInfo", etaText + " · 进度 " + progress + "%");
        ui.put("scene", "foodDelivery");
        ui.put("ended", false);
        JSONObject root = new JSONObject();
        root.put("options", options);
        root.put("ui_data", ui);
        return root;
    }

    private static byte[] riderPng() throws Exception {
        return Files.readAllBytes(Paths.get(TaobaoStandardTree.RIDER_ASSET));
    }

    public static EngineTreeNodeData render(String json) throws Exception {
        UmsBusiness.Frame frame = TaobaoBusiness.INSTANCE.accept(json);
        JSONObject data = new JSONObject(json);
        FakeSeedling seedling = new FakeSeedling();
        if (TaobaoBusiness.INSTANCE.upk(frame.variant).lite
                || !TaobaoStandardTree.isFlashFrame(data)
                || !TaobaoStandardTree.attach(seedling, data.getJSONObject("ui_data"), riderPng())) {
            throw new AssertionError("Taobao Standard frame rejected");
        }
        return seedling.root;
    }

    public static EngineTreeNodeData child(EngineTreeNodeData root, String level) {
        for (EngineTreeNodeData node : root.children) {
            if (level.equals(node.level)) return node;
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        JSONObject flash = root(50, "12:21", "12:21送达",
                "骑士到店", "预计5分钟后可送出", "骑士已到店 · 测试品牌", "测试品牌");
        check(TaobaoStandardTree.isFlashFrame(flash));
        JSONObject ordinary = new JSONObject(flash.toString());
        ordinary.getJSONObject("options").put("dataSourcePkgName", "com.taobao.taobao");
        ordinary.getJSONObject("ui_data").put("scene", "logistics");
        check(!TaobaoStandardTree.isFlashFrame(ordinary));
        JSONObject nonTaobao = new JSONObject(flash.toString());
        nonTaobao.getJSONObject("options").put("dataSourcePkgName", "com.eg.android.AlipayGphone");
        check(!TaobaoStandardTree.isFlashFrame(nonTaobao));

        byte[] rider = riderPng();
        check(rider.length > 24 && rider[0] == (byte) 137 && rider[1] == 80);
        FakeSeedling seedling = new FakeSeedling();
        check(TaobaoStandardTree.attach(seedling, flash.getJSONObject("ui_data"), rider));
        check(seedling.root != null && "stack".equals(seedling.root.type));
        EngineTreeNodeData f1 = child(seedling.root, "F1");
        check(f1 != null && "expanded".equals(f1.type));
        check("#FF451E05".equals(f1.props.get("bgColor")));
        check("#FF451E05".equals(f1.props.get("bg-color")));
        check("骑士到店".equals(child(seedling.root, "B").props.get("text")));
        check("12:21".equals(child(seedling.root, "B0").props.get("text")));
        check("预计5分钟后可送出".equals(child(seedling.root, "B1").props.get("text")));
        check("骑士已到店 · 测试品牌".equals(child(seedling.root, "C1").props.get("text")));
        check("骑士已到店 · 测试品牌".equals(child(seedling.root, "C2").props.get("text")));
        // Empty subtitle falls back to etaText + shop
        JSONObject emptySubFlash = root(50, "12:21", "12:21送达",
                "骑士到店", "预计5分钟后可送出", "", "测试品牌");
        FakeSeedling emptySub = new FakeSeedling();
        check(TaobaoStandardTree.attach(emptySub, emptySubFlash.getJSONObject("ui_data"), rider));
        check("12:21送达 · 测试品牌".equals(child(emptySub.root, "C1").props.get("text")));
        check("12:21送达 · 测试品牌".equals(child(emptySub.root, "C2").props.get("text")));
        // Reference full-title card layout
        JSONObject refCard = root(50, "12:21", "12:21送达",
                "骑士到店", "骑士正在店内取货，请耐心等待",
                "骑士已到店 · CoCo都可·现制茶饮(示例店)", "CoCo都可·现制茶饮");
        FakeSeedling ref = new FakeSeedling();
        check(TaobaoStandardTree.attach(ref, refCard.getJSONObject("ui_data"), rider));
        check("骑士到店".equals(child(ref.root, "B").props.get("text")));
        check("骑士正在店内取货，请耐心等待".equals(child(ref.root, "B1").props.get("text")));
        check("骑士已到店 · CoCo都可·现制茶饮(示例店)".equals(child(ref.root, "C1").props.get("text")));
        check("骑士已到店 · CoCo都可·现制茶饮(示例店)".equals(child(ref.root, "C2").props.get("text")));
        EngineTreeNodeData refProgress = child(ref.root, "D13");
        check(refProgress != null && "2".equals(refProgress.props.get("step"))
                && "2".equals(refProgress.props.get("current-step"))
                && "0".equals(refProgress.props.get("percent")));
        check(child(ref.root, "D12") != null && "image".equals(child(ref.root, "D12").type));
        // Generic title falls back to status for B1
        JSONObject genericFrame = root(50, "12:21", "12:21送达",
                "骑士到店", "淘宝闪购", "", "");
        FakeSeedling generic = new FakeSeedling();
        check(TaobaoStandardTree.attach(generic, genericFrame.getJSONObject("ui_data"), rider));
        check("骑士到店".equals(child(generic.root, "B").props.get("text")));
        check("骑士到店".equals(child(generic.root, "B1").props.get("text")));
        check("12:21送达".equals(child(generic.root, "C1").props.get("text")));
        check("12:21送达".equals(child(generic.root, "C2").props.get("text")));
        EngineTreeNodeData progress = child(seedling.root, "D13");
        check(progress != null && "progress".equals(progress.type));
        check("2".equals(progress.props.get("step")));
        check("0".equals(progress.props.get("percent")));
        check("2".equals(progress.props.get("current-step")));
        check("[接单,取货,送达]".equals(progress.props.get("node-labels")));
        EngineTreeNodeData riderNode = child(seedling.root, "D12");
        check(riderNode != null && "image".equals(riderNode.type));
        check(TaobaoStandardTree.RIDER_ASSET.equals(riderNode.props.get("src")));
        check(seedling.rawData != null);
        EngineRawData raw = (EngineRawData) seedling.rawData.get(TaobaoStandardTree.RIDER_ASSET);
        check(raw != null && TaobaoStandardTree.RIDER_ASSET.equals(raw.key));
        check("image".equals(raw.type) && Arrays.equals(rider, raw.data));
        for (EngineTreeNodeData node : seedling.root.children) {
            if ("text".equals(node.type)) {
                String text = String.valueOf(node.props.get("text"));
                check(!text.contains("导航") && !text.contains("路线"));
            }
        }

        // Older hosts without raw-image registration still receive the complete
        // text and D13 progress tree, without a dangling D12 image reference.
        FakeSeedling textOnly = new FakeSeedling();
        check(TaobaoStandardTree.attach(textOnly, flash.getJSONObject("ui_data")));
        check(textOnly.root != null && child(textOnly.root, "D12") == null);
        check(textOnly.rawData == null && child(textOnly.root, "D13") != null);
        for (EngineTreeNodeData node : textOnly.root.children) {
            check(!"image".equals(node.type));
        }

        FakeSeedling badImage = new FakeSeedling();
        check(TaobaoStandardTree.attach(badImage, flash.getJSONObject("ui_data"),
                new byte[]{1, 2, 3, 4}));
        check(child(badImage.root, "D12") == null && badImage.rawData == null);

        // F8 is empty: both B and B1 fall back to the current title.  Missing
        // X8 brandName must stay empty even when detail/progress/status exist.
        JSONObject unknownFrame = root(-1, "", "", "", "待确认", null);
        check(TaobaoStandardTree.isFlashFrame(unknownFrame));
        FakeSeedling unknown = new FakeSeedling();
        check(TaobaoStandardTree.attach(unknown, unknownFrame.getJSONObject("ui_data"), rider));
        check(unknown.root != null && child(unknown.root, "D13") == null);
        EngineTreeNodeData unknownF1 = child(unknown.root, "F1");
        check(unknownF1 != null && "expanded".equals(unknownF1.type)
                && "#FF451E05".equals(unknownF1.props.get("bgColor"))
                && "#FF451E05".equals(unknownF1.props.get("bg-color")));
        check(child(unknown.root, "D12") == null && unknown.rawData == null);
        check("".equals(child(unknown.root, "B0").props.get("text")));
        check("待确认".equals(child(unknown.root, "B").props.get("text")));
        check("待确认".equals(child(unknown.root, "B1").props.get("text")));
        check("".equals(child(unknown.root, "C1").props.get("text")));
        check("".equals(child(unknown.root, "C2").props.get("text")));

        JSONObject noBrandFrame = root(50, "12:21", "12:21送达",
                "骑士到店", "预计5分钟后可送出", null);
        check(TaobaoStandardTree.isFlashFrame(noBrandFrame));
        FakeSeedling noBrand = new FakeSeedling();
        check(TaobaoStandardTree.attach(noBrand, noBrandFrame.getJSONObject("ui_data")));
        check("预计5分钟后可送出".equals(child(noBrand.root, "B1").props.get("text")));
        check("12:21送达".equals(child(noBrand.root, "C1").props.get("text")));
        String emptyBrand = String.valueOf(child(noBrand.root, "C2").props.get("text"));
        check("12:21送达".equals(emptyBrand));
        check(!emptyBrand.contains("不应展示的大卡详情")
                && !emptyBrand.contains("50%") && !emptyBrand.contains("淘宝闪购"));

        for (int p : new int[]{0, 10, 49, 50, 51, 75, 99, 100}) {
            EngineTreeNodeData tree = render(root(p, "", "",
                    "配送中", "进度测试", "测试品牌").toString());
            EngineTreeNodeData bar = child(tree, "D13");
            EngineTreeNodeData icon = child(tree, "D12");
            check(icon != null && "image".equals(icon.type)
                    && TaobaoStandardTree.RIDER_ASSET.equals(icon.props.get("src")));
            int step = Integer.parseInt((String) bar.props.get("current-step"));
            int percent = Integer.parseInt((String) bar.props.get("percent"));
            check(step >= 1 && step <= 2 && percent >= 0 && percent <= 100);
            check((step - 1) * 100 + percent == p * 2);
        }

        check(!TaobaoStandardTree.attach(new Object(), flash.getJSONObject("ui_data")));
        check(!TaobaoStandardTree.attach(null, flash.getJSONObject("ui_data")));

        String source = new String(Files.readAllBytes(Paths.get(
                "src/dev/ohealth/bridge/miums/VirtualUmsBootstrap.java")), StandardCharsets.UTF_8);
        check(source.contains("TaobaoStandardTree.isFlashFrame(root)"));
        check(source.contains("moduleAsset(TaobaoStandardTree.RIDER_ASSET)"));
        check(source.contains("TaobaoStandardTree.attach(updated, ui, rider)"));
        check(source.contains("else if (taobaoFlash)"));
        System.out.println("TaobaoStandardTreeTest checks=" + checks);
    }
}
