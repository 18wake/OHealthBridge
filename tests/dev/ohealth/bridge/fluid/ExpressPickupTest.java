package dev.ohealth.bridge.fluid;

import com.oplus.seedling.sdk.seedling.EngineTreeNodeData;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dev.ohealth.bridge.fluid.ExpressPickupChannel.SlotTable;
import dev.ohealth.bridge.fluid.ExpressPickupData.Result;
import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;

/** Express pickup custom Standard UPK (536878933), multi-slot, icon, and wiring checks. */
public final class ExpressPickupTest {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("express pickup check " + (checks + 1));
        checks++;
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

    private static EngineTreeNodeData child(EngineTreeNodeData root, String level) {
        if (root == null) return null;
        if (level.equals(root.level)) return root;
        for (EngineTreeNodeData c : root.children) {
            EngineTreeNodeData found = child(c, level);
            if (found != null) return found;
        }
        return null;
    }

    private static byte[] minimalPng(byte salt) {
        byte[] data = new byte[40];
        data[0] = (byte) 137;
        data[1] = 80;
        data[2] = 78;
        data[3] = 71;
        data[4] = 13;
        data[5] = 10;
        data[6] = 26;
        data[7] = 10;
        data[39] = salt;
        return data;
    }

    public static void main(String[] args) throws Exception {
        Path root = resolveRoot();
        testUpkIntegrity(root);
        testParsingAndFormatting();
        testHyperIslandVoiceAssistCouriers();
        testStandardTreeAndIcon();
        testMultiSlotIsolation();
        testFingerprintIgnoresTimestamp();
        testPrivateAndPublicVersion();
        testNonHijacking();
        testEndedStates();
        testTransientVoiceAssist();
        testWiring(root);
        System.out.println("ExpressPickupTest checks=" + checks);
    }

    private static Path resolveRoot() {
        Path cwd = Paths.get("").toAbsolutePath();
        if (Files.isRegularFile(cwd.resolve("assets/miums/upk/536878933_express_pickup_standard.upk"))) {
            return cwd;
        }
        return cwd.resolve("OHealthBridge-taobao");
    }

    private static void testUpkIntegrity(Path root) throws Exception {
        Path upkPath = root.resolve("assets/miums/upk/536878933_express_pickup_standard.upk");
        check(Files.isRegularFile(upkPath));
        check(!Files.exists(root.resolve("assets/miums/upk/536878933_express_pickup.upk")));
        check(Files.isRegularFile(root.resolve("assets/images/express_pickup_logo.png")));
        try (ZipFile zip = new ZipFile(upkPath.toFile())) {
            JSONObject config = new JSONObject(zipText(zip, "config.json"));
            JSONObject identifier = config.getJSONObject("identifier");
            check("536878933".equals(identifier.getString("id")));
            check(identifier.getLong("versionCode") == 1000100L);
            JSONObject intent = config.getJSONObject("intent");
            check("delivery".equals(intent.getString("domain")));
            check("pantanal.intent.delivery.FLUID_v3".equals(
                    intent.getJSONArray("action").getString(0)));
            JSONArray devices = config.getJSONObject("runtime")
                    .getJSONObject("support-hardware").getJSONArray("device");
            boolean hasWatch = false;
            for (int i = 0; i < devices.length(); i++) {
                if ("WATCH".equals(devices.getJSONObject(i).getString("type"))) {
                    hasWatch = true;
                }
            }
            check(hasWatch);
            check(zip.getEntry("assets/images/logo.png") != null);
        }
    }

    private static void testParsingAndFormatting() throws Exception {
        JSONObject cainiaoPayload = new JSONObject().put("param_v2", new JSONObject()
                .put("baseInfo", new JSONObject()
                        .put("title", "待取件")
                        .put("content", "取件码：3-2-1045，已放至菜鸟驿站"))
                .put("param_island", new JSONObject().put("bigIslandArea", new JSONObject()
                        .put("imageTextInfoLeft", new JSONObject().put("textInfo",
                                new JSONObject().put("title", "待取件")))
                        .put("imageTextInfoRight", new JSONObject().put("textInfo",
                                new JSONObject().put("title", "3-2-1045"))))));
        FocusData cainiaoFocus = HyperOsFocusParser.parsePayload(
                cainiaoPayload.toString(), "com.cainiao.wireless", null, null, null);
        Result cainiao = ExpressPickupData.build(cainiaoFocus, "菜鸟驿站",
                "取件码：3-2-1045，已放至菜鸟驿站", "com.cainiao.wireless", "k-cainiao", 1000L);
        check(cainiao != null && !cainiao.ended);
        check("3-2-1045".equals(cainiao.pickupCode));
        JSONObject ui = new JSONObject(cainiao.json).getJSONObject("ui_data");
        JSONObject opts = new JSONObject(cainiao.json).getJSONObject("options");
        check("pages/index".equals(opts.getString("pageId")));
        check("com.heytap.health:express".equals(opts.getString("dataSourcePkgName")));
        check("expressPickup".equals(ui.getString("scene")));
        check("3-2-1045".equals(ui.getString("title")));
        check("3-2-1045".equals(ui.getString("primaryInfo")));
        check("菜鸟驿站".equals(ui.getString("subtitle")));
        check("菜鸟驿站".equals(ui.getString("secondaryInfo")));
        check("菜鸟".equals(ui.getString("leftText")));
        check("3-2-1045".equals(ui.getString("rightText")));
        check(ui.getLong("timeStamp") == 1000L);

        // 顺丰 + 丰巢快递柜
        Result sf = ExpressPickupData.build(null, "顺丰速运",
                "您的快件已放入丰巢快递柜，取件码：882193",
                "com.sf.activity", "k-sf", 1000L);
        check(sf != null && "SF".equals(sf.carrier));
        JSONObject sfUi = new JSONObject(sf.json).getJSONObject("ui_data");
        check("顺丰".equals(sfUi.getString("leftText")));
        check("882193".equals(sfUi.getString("title")));
        check("丰巢快递柜".equals(sfUi.getString("subtitle")));
        check(sfUi.getString("detail").contains("扫码开柜"));
        check(sfUi.getBoolean("isCabinet"));

        // 京东 + 长站点名
        Result longStation = ExpressPickupData.build(null, "京东快递",
                "取件码：9-1-2048，已放至北京市朝阳区幸福家园北门菜鸟驿站(东门总店)",
                "com.jd.app", "k-jd", 1000L);
        check(longStation != null && "JD".equals(longStation.carrier));
        JSONObject jdUi = new JSONObject(longStation.json).getJSONObject("ui_data");
        check("京东".equals(jdUi.getString("leftText")));
        check(jdUi.getString("detail").length() > 10);

        // 负一屏 / 小爱记忆 / 淘宝快递
        Result pa = ExpressPickupData.build(null, "快递待取",
                "您的包裹取件码 A-12-304，已到达兔喜生活", "com.miui.personalassistant", "k-pa", 2000L);
        check(pa != null && "A-12-304".equals(pa.pickupCode));
        Result va = ExpressPickupData.build(null, "取件码 5-4-1028",
                "请到妈妈驿站领取快递", "com.miui.voiceassist", "k-va", 3000L);
        check(va != null && "5-4-1028".equals(va.pickupCode));
        Result tb = ExpressPickupData.build(null, "菜鸟裹裹提醒",
                "您的淘宝包裹已到菜鸟驿站，取件码：88-3-1029", "com.taobao.taobao", "k-tb", 4000L);
        check(tb != null && "88-3-1029".equals(tb.pickupCode));
    }

    private static void testHyperIslandVoiceAssistCouriers() throws Exception {
        // Real HyperIsland com.miui.voiceassist payload (STO, #FD6802, android.subText merged)
        JSONObject stoPayload = new JSONObject()
                .put("business", "memory")
                .put("param_island", new JSONObject()
                        .put("islandProperty", 1)
                        .put("islandPriority", 1)
                        .put("islandTimeout", 3600)
                        .put("highlightColor", "#FD6802")
                        .put("bigIslandArea", new JSONObject()
                                .put("imageTextInfoLeft", new JSONObject()
                                        .put("type", 1)
                                        .put("picInfo", new JSONObject().put("type", 1).put("pic", "ic_logo_sto"))
                                        .put("textInfo", new JSONObject().put("title", "取件码")))
                                .put("textInfo", new JSONObject()
                                        .put("title", "92-3-2710")
                                        .put("showHighlightColor", true)))
                        .put("smallIslandArea", new JSONObject()
                                .put("picInfo", new JSONObject().put("type", 1).put("pic", "ic_logo_sto"))));
        FocusData stoFocus = HyperOsFocusParser.parsePayload(
                stoPayload.toString(), "com.miui.voiceassist", null, null, null);
        check(stoFocus != null);
        Result sto = ExpressPickupData.build(stoFocus, "92-3-2710",
                "取件码 菜鸟驿站·西区示范公寓3栋", "com.miui.voiceassist", "k-sto", 1000L);
        check(sto != null && !sto.ended);
        check("STO".equals(sto.carrier));
        check("92-3-2710".equals(sto.pickupCode));
        check("菜鸟驿站·西区示范公寓3栋".equals(sto.station));
        check("#FD6802".equals(sto.accentColor));
        check("92-3-2710".equals(sto.capsuleText));
        JSONObject stoRoot = new JSONObject(sto.json);
        check(stoRoot.getJSONObject("options").getInt("importance") == 4);
        JSONObject stoUi = stoRoot.getJSONObject("ui_data");
        check("申通 · 取件码".equals(stoUi.getString("pickupLabel")));
        check("申通".equals(stoUi.getString("leftText")));
        check("菜鸟驿站·西区示范公寓3栋".equals(stoUi.getString("subtitle")));
        check("#FD6802".equals(stoUi.getString("accentColor")));

        // Super XiaoAi memory courier icon (ic_logo_sf-express) + 4-digit 20xx pickup code
        JSONObject sf20xxPayload = new JSONObject()
                .put("business", "memory")
                .put("param_island", new JSONObject()
                        .put("islandProperty", 1)
                        .put("highlightColor", "#FF4966")
                        .put("bigIslandArea", new JSONObject()
                                .put("imageTextInfoLeft", new JSONObject()
                                        .put("type", 1)
                                        .put("picInfo", new JSONObject().put("type", 1).put("pic", "ic_logo_sf-express"))
                                        .put("textInfo", new JSONObject().put("title", "取件码")))
                                .put("textInfo", new JSONObject()
                                        .put("title", "2048")
                                        .put("showHighlightColor", true)))
                        .put("smallIslandArea", new JSONObject()
                                .put("picInfo", new JSONObject().put("type", 1).put("pic", "ic_logo_sf-express"))));
        FocusData sf20xxFocus = HyperOsFocusParser.parsePayload(
                sf20xxPayload.toString(), "com.miui.voiceassist", null, null, null);
        check(sf20xxFocus != null && sf20xxFocus.isMemoryDeliveryIsland());
        Result sf20xx = ExpressPickupData.build(sf20xxFocus, "2048",
                "取件码 菜鸟驿站", "com.miui.voiceassist", "k-sf-2048", 1500L);
        check(sf20xx != null && "2048".equals(sf20xx.pickupCode));
        check("2048".equals(sf20xx.capsuleText));
        check(new JSONObject(sf20xx.json).getJSONObject("options").getInt("importance") == 4);

        // Second HyperIsland courier: YTO (#B16AFF, 25-3-1085)
        JSONObject ytoPayload = new JSONObject()
                .put("business", "memory")
                .put("param_island", new JSONObject()
                        .put("islandProperty", 1)
                        .put("highlightColor", "#B16AFF")
                        .put("bigIslandArea", new JSONObject()
                                .put("imageTextInfoLeft", new JSONObject()
                                        .put("picInfo", new JSONObject().put("pic", "ic_logo_yto"))
                                        .put("textInfo", new JSONObject().put("title", "取件码")))
                                .put("textInfo", new JSONObject().put("title", "25-3-1085"))));
        FocusData ytoFocus = HyperOsFocusParser.parsePayload(
                ytoPayload.toString(), "com.miui.voiceassist", null, null, null);
        Result yto = ExpressPickupData.build(ytoFocus, "25-3-1085",
                "取件码 菜鸟驿站", "com.miui.voiceassist", "k-yto", 2000L);
        check(yto != null && !yto.ended);
        check("YTO".equals(yto.carrier));
        check("25-3-1085".equals(yto.pickupCode));
        check("#B16AFF".equals(yto.accentColor));
        JSONObject ytoUi = new JSONObject(yto.json).getJSONObject("ui_data");
        check("圆通 · 取件码".equals(ytoUi.getString("pickupLabel")));
        check("圆通".equals(ytoUi.getString("leftText")));
        check("菜鸟驿站".equals(ytoUi.getString("subtitle")));

        // 地点包含空格时应完整保留，且不加快递品牌前缀
        Result spaceStation = ExpressPickupData.build(ytoFocus, "201-6-7121",
                "取件码 菜鸟驿站 djdj地方", "com.miui.voiceassist", "k-yto-space", 2500L);
        check(spaceStation != null && "菜鸟驿站 djdj地方".equals(spaceStation.station));
        JSONObject spaceUi = new JSONObject(spaceStation.json).getJSONObject("ui_data");
        check("菜鸟驿站 djdj地方".equals(spaceUi.getString("subtitle")));
        FakeSeedling fakeSpace = new FakeSeedling();
        check(attachTreeViaReflection(fakeSpace, new JSONObject(spaceStation.json),
                spaceUi, minimalPng((byte) 0x11)));
        check("菜鸟驿站 djdj地方".equals(child(fakeSpace.root, "C25").props.get("text")));

        Result spaceSentence = ExpressPickupData.build(ytoFocus, "201-6-7121",
                "已放至菜鸟驿站 djdj地方，取件码：201-6-7121",
                "com.miui.voiceassist", "k-yto-space2", 2600L);
        check(spaceSentence != null && "菜鸟驿站 djdj地方".equals(spaceSentence.station));
        check("菜鸟驿站 djdj地方".equals(
                new JSONObject(spaceSentence.json).getJSONObject("ui_data").getString("subtitle")));
    }

    private static byte[] minimalWebp(byte fill) {
        byte[] data = new byte[32];
        data[0] = 'R'; data[1] = 'I'; data[2] = 'F'; data[3] = 'F';
        data[4] = 24;
        data[8] = 'W'; data[9] = 'E'; data[10] = 'B'; data[11] = 'P';
        data[12] = 'V'; data[13] = 'P'; data[14] = '8'; data[15] = ' ';
        data[16] = fill;
        return data;
    }

    private static void testStandardTreeAndIcon() throws Exception {
        byte[] islandIcon = minimalPng((byte) 0x5A);
        byte[] fallbackLogo = minimalPng((byte) 0x11);
        byte[] productWebp = minimalWebp((byte) 0x33);
        byte[] productPng = minimalPng((byte) 0x44);
        FocusData stoFocus = new FocusData();
        stoFocus.brandName = "申通快递";
        stoFocus.progressColor = 0xFFFD6802;
        Result res = ExpressPickupData.build(stoFocus, "菜鸟驿站·西区示范公寓3栋",
                "取件码：92-3-2710",
                "com.miui.voiceassist", "k-tree", 1000L, islandIcon, productWebp, productPng);
        check(res != null);
        JSONObject rootJson = new JSONObject(res.json);
        JSONObject ui = rootJson.getJSONObject("ui_data");
        check(Base64.getEncoder().encodeToString(islandIcon).equals(ui.getString("islandIconB64")));
        check(Base64.getEncoder().encodeToString(productWebp).equals(ui.getString("productWebpB64")));
        check(Base64.getEncoder().encodeToString(productPng).equals(ui.getString("productPngB64")));
        check("菜鸟驿站".equals(ui.getString("cardHeader")));
        check("西区示范公寓3栋".equals(ui.getString("cardDetail")));

        // 无效 WebP 不应写入 ui_data
        Result badWebp = ExpressPickupData.build(stoFocus, "菜鸟驿站·西区示范公寓3栋",
                "取件码：92-3-2710",
                "com.miui.voiceassist", "k-tree", 1000L, islandIcon,
                new byte[]{1, 2, 3, 4}, null);
        check(badWebp != null && !new JSONObject(badWebp.json).getJSONObject("ui_data").has("productWebpB64"));

        // 指纹应随 D19 图变化，且相同字节稳定不变
        Result resSame = ExpressPickupData.build(stoFocus, "菜鸟驿站·西区示范公寓3栋",
                "取件码：92-3-2710",
                "com.miui.voiceassist", "k-tree", 9999L, islandIcon, productWebp, productPng);
        Result resNoD19 = ExpressPickupData.build(stoFocus, "菜鸟驿站·西区示范公寓3栋",
                "取件码：92-3-2710",
                "com.miui.voiceassist", "k-tree", 1000L, islandIcon);
        check(res.fingerprint.equals(resSame.fingerprint));
        check(!res.fingerprint.equals(resNoD19.fingerprint));

        FakeSeedling fake = new FakeSeedling();
        boolean attached = attachTreeViaReflection(fake, rootJson, ui, fallbackLogo);
        check(attached && fake.root != null);
        check("#FF2B2B2E".equals(child(fake.root, "F1").props.get("bgColor")));
        EngineTreeNodeData center = null;
        for (EngineTreeNodeData c : fake.root.children) {
            if ("center".equals(c.type)) center = c;
        }
        check(center != null && "multi-texts".equals(center.props.get("category")));
        check(child(fake.root, "B") == null);
        EngineTreeNodeData b1 = child(fake.root, "B1");
        EngineTreeNodeData b0 = child(fake.root, "B0");
        EngineTreeNodeData c1 = child(fake.root, "C1");
        EngineTreeNodeData c2 = child(fake.root, "C2");
        EngineTreeNodeData c25 = child(fake.root, "C25");
        check(b1 != null && "92-3-2710".equals(b1.props.get("text"))
                && "#FD6802".equals(b1.props.get("color")));
        check(b0 != null && "92-3-2710".equals(b0.props.get("text"))
                && "#FD6802".equals(b0.props.get("color")));
        check(c1 == null);
        check(c2 != null && "申通 · 取件码".equals(c2.props.get("text"))
                && "#FFE7E7E7".equals(c2.props.get("color")));
        check(c25 != null && "菜鸟驿站·西区示范公寓3栋".equals(c25.props.get("text"))
                && "#FF8F8F8F".equals(c25.props.get("color")));
        check("菜鸟驿站·西区示范公寓3栋".equals(
                dev.ohealth.bridge.miums.ExpressPickupStandardTree.lookupC2("92-3-2710")));
        EngineTreeNodeData nodeA0 = child(fake.root, "A0");
        EngineTreeNodeData nodeD1 = child(fake.root, "D1");
        EngineTreeNodeData nodeD19 = child(fake.root, "D19");
        check(child(fake.root, "A") == null && child(fake.root, "A1") == null);
        check(nodeA0 != null && nodeD1 != null && nodeD19 == null);
        String iconKey = String.valueOf(nodeA0.props.get("src"));
        check(iconKey.equals(nodeD1.props.get("src")));
        check(fake.rawData != null
                && fake.rawData.size() == 1
                && fake.rawData.containsKey(iconKey));

        // 仅静态 PNG 时也不应挂载 D19，保留 A0/D1 图标
        Result staticOnly = ExpressPickupData.build(stoFocus, "菜鸟驿站·西区示范公寓3栋",
                "取件码：92-3-2710",
                "com.miui.voiceassist", "k-static", 1000L, islandIcon, null, productPng);
        FakeSeedling fakeStatic = new FakeSeedling();
        check(attachTreeViaReflection(fakeStatic, new JSONObject(staticOnly.json),
                new JSONObject(staticOnly.json).getJSONObject("ui_data"), fallbackLogo));
        check(child(fakeStatic.root, "D19") == null);
        check(child(fakeStatic.root, "A0") != null && child(fakeStatic.root, "D1") != null);

        // 无超级岛图标时回退到 fallback logo，无主题色时回退到 #FFD166，C2 为 pickupLabel、C25 为完整站点
        Result noIcon = ExpressPickupData.build(null, "菜鸟驿站",
                "取件码：11-2-3344，已放至南门菜鸟驿站",
                "com.cainiao.wireless", "k-no-icon", 1000L, null);
        JSONObject noIconUi = new JSONObject(noIcon.json).getJSONObject("ui_data");
        noIconUi.remove("accentColor");
        FakeSeedling fakeFallback = new FakeSeedling();
        check(attachTreeViaReflection(fakeFallback, new JSONObject(noIcon.json),
                noIconUi, fallbackLogo));
        EngineTreeNodeData fbA0 = child(fakeFallback.root, "A0");
        check(fbA0 != null && !iconKey.equals(fbA0.props.get("src")));
        check("#FFD166".equals(child(fakeFallback.root, "B1").props.get("color")));
        check(child(fakeFallback.root, "C1") == null);
        check(noIconUi.getString("pickupLabel").equals(child(fakeFallback.root, "C2").props.get("text")));
        check("南门菜鸟驿站".equals(child(fakeFallback.root, "C25").props.get("text")));
    }

    private static boolean attachTreeViaReflection(FakeSeedling fake, JSONObject rootJson,
                                                   JSONObject ui, byte[] fallback) throws Exception {
        Class<?> cls = Class.forName("dev.ohealth.bridge.miums.ExpressPickupStandardTree");
        java.lang.reflect.Method isFrame = cls.getDeclaredMethod("isExpressFrame", JSONObject.class);
        isFrame.setAccessible(true);
        check(Boolean.TRUE.equals(isFrame.invoke(null, rootJson)));
        java.lang.reflect.Method attach = cls.getDeclaredMethod(
                "attach", Object.class, JSONObject.class, byte[].class);
        attach.setAccessible(true);
        return Boolean.TRUE.equals(attach.invoke(null, fake, ui, fallback));
    }

    private static void testMultiSlotIsolation() {
        SlotTable table = new SlotTable(ExpressPickupChannel.SLOT_COUNT);
        int s0 = table.allocate("key-express-1", 100L);
        int s1 = table.allocate("key-express-2", 200L);
        check(s0 == 0 && s1 == 1);
        check(table.allocate("key-express-1", 150L) == 0);
        check(table.find("key-express-2") == 1);
        // 撤销第 1 张不影响第 2 张
        table.release(s0);
        check(table.find("key-express-1") == -1);
        check(table.find("key-express-2") == 1);
        // 同时占满 4 槽后，新通知淘汰最旧槽位
        table.allocate("key-a", 10L);
        table.allocate("key-b", 300L);
        table.allocate("key-c", 400L);
        check(table.allocate("key-d", 500L) == 0);
        check(table.find("key-a") == -1 && table.find("key-d") == 0);
    }

    private static void testFingerprintIgnoresTimestamp() {
        Result r1 = ExpressPickupData.build(null, "菜鸟驿站",
                "取件码：3-2-1045，已放至菜鸟驿站", "com.cainiao.wireless", "k1", 1000L);
        Result r2 = ExpressPickupData.build(null, "菜鸟驿站",
                "取件码：3-2-1045，已放至菜鸟驿站", "com.cainiao.wireless", "k1", 999999L);
        check(r1 != null && r2 != null);
        check(r1.fingerprint.equals(r2.fingerprint));
        Result r3 = ExpressPickupData.build(null, "菜鸟驿站",
                "取件码：3-2-1046，已放至菜鸟驿站", "com.cainiao.wireless", "k1", 999999L);
        check(r3 != null && !r1.fingerprint.equals(r3.fingerprint));
        // 图标变化应产生不同指纹以触发手表刷新
        Result r4 = ExpressPickupData.build(null, "菜鸟驿站",
                "取件码：3-2-1045，已放至菜鸟驿站", "com.cainiao.wireless", "k1", 1000L,
                minimalPng((byte) 0x77));
        check(r4 != null && !r1.fingerprint.equals(r4.fingerprint));
    }

    private static void testPrivateAndPublicVersion() throws Exception {
        FocusData priv = new FocusData();
        priv.title = "待取件";
        priv.content = "取件码：7-8-9012";
        FocusData pub = new FocusData();
        pub.title = "菜鸟驿站";
        pub.content = "已放至南门菜鸟驿站";
        Result res = ExpressPickupData.buildPrivate(
                priv, pub, "", "", "com.cainiao.wireless", "k-priv", 1234L);
        check(res != null && "7-8-9012".equals(res.pickupCode));
        JSONObject ui = new JSONObject(res.json).getJSONObject("ui_data");
        check("南门菜鸟驿站".equals(ui.getString("subtitle")));

        Result plainPriv = ExpressPickupData.buildPrivate(
                null, null, "丰巢", "取件码 123456 已放入丰巢快递柜",
                "com.fcbox.hivebox", "k-plain-priv", 1234L);
        check(plainPriv != null && "123456".equals(plainPriv.pickupCode));
    }

    private static void testNonHijacking() {
        check(!ExpressPickupData.isExpressPickup("com.miui.personalassistant", null,
                "蜜雪冰城", "取餐码 A023 制作中"));
        check(!ExpressPickupData.isExpressPickup("com.miui.voiceassist", null,
                "瑞幸咖啡", "取单码 618 请取餐"));
        check(!ExpressPickupData.isExpressPickup("com.miui.personalassistant", null,
                "外卖已送达", "请到外卖柜取餐"));
        check(!ExpressPickupData.isExpressPickup("me.ele", null,
                "取件码 1234", "外卖已放至驿站"));
        check(!ExpressPickupData.isExpressPickup("com.sankuai.meituan.takeoutnew", null,
                "取件码 1234", "外卖已放至驿站"));

        FocusData food = new FocusData();
        food.scene = "foodDelivery";
        food.title = "取件码 1234 骑士配送中";
        check(!ExpressPickupData.isExpressPickup("com.taobao.taobao", food,
                "淘宝闪购", "取件码 1234"));

        check(!ExpressPickupData.isExpressPickup("com.autonavi.minimap", null,
                "菜鸟驿站", "前方200米右转"));
        check(!ExpressPickupData.isExpressPickup("com.baidu.BaiduMap", null,
                "菜鸟驿站", "取件码 1234"));
        FocusData taxi = new FocusData();
        taxi.scene = "carHailing";
        taxi.title = "目的地：菜鸟驿站";
        check(!ExpressPickupData.isExpressPickup("com.sdu.didi.psnger", taxi,
                "滴滴出行", "目的地菜鸟驿站"));
    }

    private static void testEndedStates() throws Exception {
        for (String text : new String[]{
                "您的菜鸟驿站包裹已取件",
                "丰巢快递柜包裹已取出",
                "顺丰包裹已签收",
                "驿站包裹已自提"}) {
            Result r = ExpressPickupData.build(null, "快递通知", text,
                    "com.cainiao.wireless", "k-end", 5000L);
            check(r != null && r.ended);
        }
        FocusData cancelled = new FocusData();
        cancelled.cancelled = true;
        check(ExpressPickupData.isEnded(cancelled, "菜鸟驿站"));

        // 复现真机故障：超级岛按钮/副文含「已取件」，但通知本身仍在待取件
        FocusData liveWithButton = new FocusData();
        liveWithButton.title = "待取件";
        liveWithButton.content = "菜鸟驿站";
        liveWithButton.highlightTitle = "92-3-2710";
        liveWithButton.subContent = "已取件";
        liveWithButton.rvTexts.add("菜鸟驿站");
        liveWithButton.rvTexts.add("取件码 92-3-2710");
        liveWithButton.rvTexts.add("已取件");
        Result liveRes = ExpressPickupData.build(liveWithButton, "", "",
                "com.cainiao.wireless", "k-live-btn", 6000L);
        check(liveRes != null && !liveRes.ended);
        JSONObject liveUi = new JSONObject(liveRes.json).getJSONObject("ui_data");
        check("92-3-2710".equals(liveUi.getString("title")));
        check("菜鸟".equals(liveUi.getString("leftText")));
        check("92-3-2710".equals(liveUi.getString("rightText")));

        Result disclaimerRes = ExpressPickupData.build(null, "菜鸟驿站",
                "取件码：92-3-2710，已放至菜鸟驿站，如已取件请忽略",
                "com.cainiao.wireless", "k-disclaimer", 7000L);
        check(disclaimerRes != null && !disclaimerRes.ended);
        check("92-3-2710".equals(new JSONObject(disclaimerRes.json)
                .getJSONObject("ui_data").getString("title")));
    }

    private static void testTransientVoiceAssist() {
        check(ExpressPickupChannel.isTransientVoiceAssistRaw(
                "{\"param_v2\":{\"title\":\"记忆中\"}}"));
        check(ExpressPickupChannel.isTransientVoiceAssistRaw(
                "{\"param_v2\":{\"icon\":\"xiaoai_thinking\"}}"));
        check(!ExpressPickupChannel.isTransientVoiceAssistRaw(
                "{\"param_v2\":{\"title\":\"取件码 3-2-1045\"}}"));
        check(!ExpressPickupChannel.isTransientVoiceAssistRaw(null));
    }

    private static void testWiring(Path root) throws Exception {
        String hookEntry = read(root, "src/dev/ohealth/bridge/HookEntry.java");
        String bridge = read(root, "src/dev/ohealth/bridge/fluid/AmapFluidBridge.java");
        String focusCards = read(root, "src/dev/ohealth/bridge/fluid/FocusFluidCards.java");
        String transport = read(root, "src/dev/ohealth/bridge/miums/NavigationTransport.java");
        String tree = read(root, "src/dev/ohealth/bridge/miums/ExpressPickupStandardTree.java");
        String channel = read(root, "src/dev/ohealth/bridge/fluid/ExpressPickupChannel.java");
        String businesses = read(root, "src/dev/ohealth/bridge/miums/SeedlingBusinesses.java");
        String client = read(root, "src/dev/ohealth/bridge/miums/NativeSeedlingClient.java");
        String bootstrap = read(root, "src/dev/ohealth/bridge/miums/VirtualUmsBootstrap.java");
        check(hookEntry.contains("dev.ohealth.bridge.fluid.ExpressPickupChannel.install(cl, this);"));
        check(bridge.contains("ExpressPickupChannel.handle(service, sbn)"));
        check(bridge.contains("ExpressPickupChannel.remove(service, sbn.getKey())"));
        check(bridge.contains("scheduleRemovedReconcile"));
        check(channel.contains("static boolean remove("));
        check(bridge.contains("ExpressPickupChannel.replaySnapshot(service, active, capturedEpoch)"));
        check(bridge.contains("ExpressPickupChannel.isConfirmedExpressPickup(context, sbn)"));
        check(bridge.contains("ExpressPickupChannel.runIfEpochCurrent("));
        check(focusCards.contains("ExpressPickupChannel.isConfirmedExpressPickup(context, sbn)"));
        check(focusCards.contains("\"com.cainiao.wireless\""));
        check(focusCards.contains("\"com.fcbox.hivebox\""));
        check(focusCards.contains("\"com.sf.activity\""));
        check(transport.contains("center:pickup-code"));
        check(transport.contains("center:access-code"));
        check(tree.contains("access-code"));
        check(tree.contains("\"A0\""));
        check(channel.contains("EXTRA_SUB_TEXT"));
        check(channel.contains("getSmallIcon"));
        check(channel.contains("KEY_NOTIFY_LEVEL"));
        check(channel.contains("restoreC2Text"));
        check(bridge.contains("bridge.enabled && bridge.nativeMode"));
        check(businesses.contains("ExpressPickupBusiness.INSTANCE"));
        check(client.contains("SeedlingBusinesses.forService(card.serviceId)"));
        check(bootstrap.contains("ExpressPickupStandardTree.isExpressFrame(root)"));
        check(bootstrap.contains("ExpressPickupStandardTree.attach("));
    }

    private static String read(Path root, String rel) throws Exception {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }

    private static String zipText(ZipFile zip, String name) throws Exception {
        ZipEntry entry = zip.getEntry(name);
        check(entry != null);
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
