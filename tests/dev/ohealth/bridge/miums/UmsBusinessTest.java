package dev.ohealth.bridge.miums;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/** 业务准入、导航帧与状态兼容性检查，不依赖 Android 运行时。 */
public final class UmsBusinessTest {
    private static final UmsBusiness NAV = NavigationBusiness.INSTANCE;
    private static final String SID = "536879184";
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("business check " + (checks + 1));
        checks++;
    }

    public static void main(String[] args) throws Exception {
        registration();
        frames();
        templates();
        lifecycle();
        migration();
        isolation();
        System.out.println("UmsBusinessTest checks=" + checks);
    }

    private static void registration() {
        check(SID.equals(NAV.serviceId()));
        check("nav-".equals(NAV.instancePrefix()));
        check("navigation".equals(NAV.domain()));
        check("pantanal.intent.prompt.NAVIGATION_PROMPT_V6".equals(NAV.action()));
        check(SeedlingBusinesses.all().size() == 16);
        check(SeedlingBusinesses.forService("536878999") == CompatFluidBusiness.INSTANCE);
        check(CompatFluidBusiness.INSTANCE.instanceCount() == 4);
        check(!CompatFluidBusiness.INSTANCE.upk("pages/index").lite);
        UmsBusiness.Frame compatLive = CompatFluidBusiness.INSTANCE.accept(
                "{\"options\":{\"pageId\":\"pages/index\",\"dataSourcePkgName\":\"com.heytap.health:pickup\"},"
                + "\"ui_data\":{\"primaryInfo\":\"取餐码 A01\",\"secondaryInfo\":\"瑞幸咖啡\",\"ended\":false}}");
        check(!compatLive.terminal && compatLive.ttlMs == 1800000L);
        UmsBusiness.Frame compatEnd = CompatFluidBusiness.INSTANCE.accept(
                "{\"options\":{\"pageId\":\"pages/index\",\"dataSourcePkgName\":\"com.heytap.health:pickup\"},"
                + "\"ui_data\":{\"primaryInfo\":\"已取餐\",\"secondaryInfo\":\"瑞幸咖啡\",\"ended\":true}}");
        check(compatEnd.terminal && compatEnd.ttlMs == 3000L);
        checkLite(LiteSeedlingBusiness.MEITUAN, "536878029", "takeout",
                "pantanal.intent.takeout.MEITUAN_ORDER_PROGRESS",
                "pages/index2", 10026015L, "536878029_meituan_takeout.upk",
                "com.sankuai.meituan", "cardStatus");
        checkLite(LiteSeedlingBusiness.ELEME, "536878973", "takeout",
                "pantanal.intent.takeout.ELEME_ORDER_PROGRESS",
                "pages/index", 1001018L, "536878973_eleme_takeout.upk",
                "me.ele", "fluidTitle");
        checkLite(LiteSeedlingBusiness.JD_TAKEOUT, "536878631", "takeout",
                "pantanal.intent.takeout.JD_ORDER_PROGRESS",
                "pages/index", 1005015L, "536878631_jd_takeout.upk",
                "com.jingdong.app.mall", "cardStatus");
        checkLite(LiteSeedlingBusiness.PUPU, "536878835", "takeout",
                "pantanal.intent.takeout.PUPU_ORDER_PROGRESS",
                "pages/index", 1007015L, "536878835_pupu_fresh.upk",
                "com.pupumall.customer", "bigCardTitle");
        checkLite(LiteSeedlingBusiness.DIDI, "536879187", "taxi",
                "pantanal.intent.taxi.DIDI_ORDER_PROGRESS",
                "pages/index", 1000005L, "536879187_didi_ride.upk",
                "com.sdu.didi.psnger", "fluidTitle");
        checkLite(LiteSeedlingBusiness.AMAP_TAXI, "536879321", "taxi",
                "pantanal.intent.taxi.AMAP_ORDER_PROGRESS",
                "pages/index", 1000002L, "536879321_amap_taxi.upk",
                "com.autonavi.minimap", "fluid_pnael_title");
        checkLite(LiteSeedlingBusiness.HELLOBIKE, "536878855", "bike",
                "pantanal.intent.bike.HELLOBIKE_RIDE",
                "pages/index", 1001018L, "536878855_hellobike.upk",
                "com.jingyao.easybike", "title");
        checkLite(LiteSeedlingBusiness.TAOPIAOPAO, "536878360", "movie",
                "pantanal.intent.movie.TAOPIAOPAO_TICKET",
                "pages/index", 1004015L, "536878360_taopiaopiao_movie.upk",
                "com.taobao.movie.android", "movieName");
        checkLite(LiteSeedlingBusiness.DAMAI, "536878300", "ticket",
                "pantanal.intent.ticket.DAMAI_EVENT",
                "pages/index", 1000023L, "536878300_damai.upk",
                "cn.damai", "name");
        check(SeedlingBusinesses.forService(SID) == NAV);
        check(SeedlingBusinesses.forService("536879239") == BaiduBusiness.INSTANCE);
        check(SeedlingBusinesses.forCard("536879239", 0) == BaiduBusiness.INSTANCE);
        check(SeedlingBusinesses.forCard("", 536879239) == BaiduBusiness.INSTANCE);
        check(BaiduBusiness.INSTANCE.upk("pages/walkAndBike").lite);
        check(BaiduBusiness.INSTANCE.upk("pages/on_bus").lite);
        check(SeedlingBusinesses.forService("536877079") == TrainBusiness.INSTANCE);
        check(!TrainBusiness.INSTANCE.upk("pages/index").lite);
        check(SeedlingBusinesses.forService("536872751") == FlightBusiness.INSTANCE);
        check(!FlightBusiness.INSTANCE.upk("pages/index").lite);
        check(SeedlingBusinesses.forService("536878642") == TaobaoBusiness.INSTANCE);
        check(SeedlingBusinesses.slot("536878642", 0).business == TaobaoBusiness.INSTANCE);
        check("takeout".equals(TaobaoBusiness.INSTANCE.domain()));
        check("pantanal.intent.takeout.VIEW_ORDER_PROGRESS_V3".equals(TaobaoBusiness.INSTANCE.action()));
        UmsBusiness.Upk taobaoUpk = TaobaoBusiness.INSTANCE.upk("pages/index");
        check(taobaoUpk.lite && taobaoUpk.version == 1004017L
                && "536878642_taobao_flash.upk".equals(taobaoUpk.file));
        UmsBusiness.Frame taobaoEnded = TaobaoBusiness.INSTANCE.accept(
                "{\"options\":{\"pageId\":\"pages/index\",\"dataSourcePkgName\":\"com.taobao.taobao\"},"
                + "\"ui_data\":{\"fluidTitle\":\"已取消\",\"title\":\"已取消\",\"ended\":true}}");
        check(taobaoEnded.terminal && taobaoEnded.ttlMs == 3000L);
        check(SeedlingBusinesses.forService("536878933") == ExpressPickupBusiness.INSTANCE);
        check(SeedlingBusinesses.forCard("", 536878933) == ExpressPickupBusiness.INSTANCE);
        check(ExpressPickupBusiness.INSTANCE.instanceCount() == 4);
        for (int i = 0; i < 4; i++) {
            check(SeedlingBusinesses.slot("536878933", i).business == ExpressPickupBusiness.INSTANCE);
        }
        check(SeedlingBusinesses.slot("536878933", 4) == null);
        UmsBusiness.Upk expressUpk = ExpressPickupBusiness.INSTANCE.upk("pages/index");
        check(!expressUpk.lite && expressUpk.version == 1000100L
                && "536878933_express_pickup_standard.upk".equals(expressUpk.file));
        check("delivery".equals(ExpressPickupBusiness.INSTANCE.domain()));
        check("pantanal.intent.delivery.FLUID_v3".equals(ExpressPickupBusiness.INSTANCE.action()));
        UmsBusiness.Frame expressLive = ExpressPickupBusiness.INSTANCE.accept(
                "{\"options\":{\"pageId\":\"pages/index\",\"dataSourcePkgName\":\"com.heytap.health:express\"},"
                + "\"ui_data\":{\"title\":\"3-2-1045\",\"primaryInfo\":\"3-2-1045\","
                + "\"secondaryInfo\":\"菜鸟驿站\",\"ended\":false}}");
        check(!expressLive.terminal && expressLive.ttlMs == 1800000L);
        UmsBusiness.Frame expressEnded = ExpressPickupBusiness.INSTANCE.accept(
                "{\"options\":{\"pageId\":\"pages/index\",\"dataSourcePkgName\":\"com.heytap.health:express\"},"
                + "\"ui_data\":{\"title\":\"已取件\",\"primaryInfo\":\"已取件\","
                + "\"secondaryInfo\":\"菜鸟驿站\",\"ended\":true}}");
        check(expressEnded.terminal && expressEnded.ttlMs == 3000L);
        check(!UmsBusiness.canRenew(true, true));
        check(UmsBusiness.canRenew(true, false));
        check(!UmsBusiness.canRenew(false, false));
        check(SeedlingBusinesses.forService("other") == null);
        check(SeedlingBusinesses.optionalServiceId(null).equals(SID));
        check(SeedlingBusinesses.optionalServiceId(" \t").equals(SID));
        check(SeedlingBusinesses.optionalServiceId("other").equals("other"));
        check(SeedlingBusinesses.optionalServiceId(536879184) == null);
        check(SeedlingBusinesses.optionalServiceId(JSONObject.NULL) == null);
        check(SeedlingBusinesses.forCard(SID, 7) == NAV);
        check(SeedlingBusinesses.forCard("", 536879184) == NAV);
        check(SeedlingBusinesses.forCard(null, 536879184) == NAV);
        check(SeedlingBusinesses.forCard("", 7) == null);
        check(SeedlingBusinesses.forCard("other", 536879184) == null);
        check(SeedlingBusinesses.forCard(" ", 536879184) == null);
    }

    private static void checkLite(UmsBusiness biz, String sid, String domain, String action,
                                  String defaultPage, long version, String file,
                                  String pkg, String titleKey) {
        check(SeedlingBusinesses.forService(sid) == biz);
        check(SeedlingBusinesses.forCard("", Integer.parseInt(sid)) == biz);
        check(SeedlingBusinesses.slot(sid, 0).business == biz);
        check(domain.equals(biz.domain()));
        check(action.equals(biz.action()));
        check(defaultPage.equals(biz.defaultVariant()));
        UmsBusiness.Upk upk = biz.upk(defaultPage);
        check(upk.lite && upk.version == version && file.equals(upk.file));
        String liveJson = "{\"options\":{\"pageId\":\"" + defaultPage
                + "\",\"dataSourcePkgName\":\"" + pkg + "\"},"
                + "\"ui_data\":{\"" + titleKey + "\":\"测试\",\"ended\":false}}";
        UmsBusiness.Frame live = biz.accept(liveJson);
        check(!live.terminal && live.ttlMs == 1800000L && defaultPage.equals(live.variant));
        String endedJson = "{\"options\":{\"pageId\":\"" + defaultPage
                + "\",\"dataSourcePkgName\":\"" + pkg + "\"},"
                + "\"ui_data\":{\"" + titleKey + "\":\"已取消\",\"ended\":true}}";
        UmsBusiness.Frame ended = biz.accept(endedJson);
        check(ended.terminal && ended.ttlMs == 3000L);
        try {
            biz.accept("{\"options\":{\"pageId\":\"" + defaultPage
                    + "\",\"dataSourcePkgName\":\"com.invalid.pkg\"},"
                    + "\"ui_data\":{\"" + titleKey + "\":\"测试\",\"ended\":false}}");
            throw new AssertionError("expected invalid pkg rejection for " + sid);
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    private static JSONObject frame(int mode) throws Exception {
        return new JSONObject()
                .put("ui_data", new JSONObject().put("primaryInfo", "直行").put("mode", mode))
                .put("options", new JSONObject().put("pageId", "pages/index"));
    }

    private static void reject(String json) {
        try {
            NAV.accept(json);
            throw new AssertionError("invalid frame accepted");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    private static void frames() throws Exception {
        for (int mode : new int[]{0, 101, 102, 111, 113}) {
            UmsBusiness.Frame accepted = NAV.accept(frame(mode).toString());
            check(accepted.ttlMs == 120000L);
            check("standard".equals(accepted.variant));
        }
        JSONObject frame = frame(103);
        JSONObject ui = frame.getJSONObject("ui_data");
        JSONObject options = frame.getJSONObject("options");
        options.put("dataSourcePkgName", "com.autonavi.minimap");
        check("transit".equals(NAV.accept(frame.toString()).variant));
        check(NAV.accept(frame.toString()).ttlMs == 120000L);
        ui.put("ended", true);
        check(NAV.accept(frame.toString()).ttlMs == 3000L);
        ui.remove("mode");
        check("standard".equals(NAV.accept(frame.toString()).variant));
        options.put("dataSourcePkgName", "other");
        reject(frame.toString());
        options.remove("dataSourcePkgName");
        options.put("pageId", "pages/other");
        reject(frame.toString());
        options.put("pageId", "pages/index");
        ui.put("primaryInfo", "");
        reject(frame.toString());
        ui.put("primaryInfo", "  \t ");
        reject(frame.toString());
        reject("{}");
        reject("{");
        reject(null);
    }

    private static boolean apply(ServiceState state, String data, long now, long deadline) {
        return state.update(state.business.accept(data), data, UmsSubscriptionLedger.digest(data), now, deadline);
    }

    private static void lifecycle() throws Exception {
        ServiceState state = new ServiceState(NAV);
        String walk = frame(101).toString();
        String ride = frame(102).toString();
        String transit = frame(103).toString();
        check(state.instanceId().isEmpty() && state.effectiveVersion() == 1000004L);
        check(apply(state, walk, 100L, Long.MAX_VALUE));
        check(state.deadline == 120100L && state.generation == 1L && "nav-100".equals(state.instanceId()));
        check(!apply(state, walk, 200L, Long.MAX_VALUE));
        check(state.deadline == 120200L && state.generation == 1L);
        check(!apply(state, ride, 300L, 500L));
        check(state.deadline == 500L && state.generation == 2L && state.decisionTime == 100L);
        check(apply(state, ride, 500L, Long.MAX_VALUE));
        check(state.generation == 3L && state.decisionTime == 500L);
        check(apply(state, transit, 600L, 10000L));
        check(state.generation == 4L && state.decisionTime == 600L);
        check(state.effectiveVersion() == 1000010L && state.nextOverrideVersion() == 1000005L);
        String before = state.encode();
        try {
            apply(state, walk, 700L, 700L);
            throw new AssertionError("expired frame accepted");
        } catch (IllegalArgumentException expected) {
            check(before.equals(state.encode()));
        }
        state.overrideVersion = 2000000L;
        check(apply(state, walk, 800L, Long.MAX_VALUE));
        check(state.effectiveVersion() == 2000000L && state.nextOverrideVersion() == 2000001L);
        state.reset();
        check(!state.active && state.uiData == null && state.digest == null && state.generation == 6L);
        check(state.decisionTime == 0L && state.deadline == 0L && state.instanceId().isEmpty());
        check(state.effectiveVersion() == 2000000L);
    }

    private static Map<String, Object> legacy() throws Exception {
        Map<String, Object> prefs = new HashMap<>();
        prefs.put("active", true);
        prefs.put("uiData", frame(103).toString());
        prefs.put("generation", 42L);
        prefs.put("decisionTime", 1700000000000L);
        prefs.put("deadline", 1700000120000L);
        return prefs;
    }

    private static void migration() throws Exception {
        Map<String, Object> prefs = legacy();
        ServiceState state = new ServiceState(NAV);
        check(state.stateKey.equals("state_" + SID) && state.versionKey.equals("version_" + SID));
        check(state.overrideFile.equals("536879184_override.upk"));
        check(state.restore(prefs));
        check(state.active && state.generation == 42L && state.deadline == 1700000120000L);
        check(state.instanceId().equals("nav-1700000000000") && state.variant.equals("transit"));
        check(state.uiData.equals(prefs.get("uiData"))
                && state.digest.equals(UmsSubscriptionLedger.digest(state.uiData)));
        String encoded = state.encode();
        prefs.put(state.stateKey, encoded);
        prefs.put("active", false);
        prefs.put("generation", 77L);
        ServiceState restored = new ServiceState(NAV);
        check(restored.restore(prefs));
        check(restored.encode().equals(encoded) && restored.digest.equals(state.digest));
        prefs.clear();
        JSONObject withoutVariant = new JSONObject(encoded);
        withoutVariant.remove("variant");
        prefs.put(state.stateKey, withoutVariant.toString());
        check(!restored.restore(prefs) && restored.encode().equals(encoded));
        state.reset();
        prefs.put(state.stateKey, state.encode());
        check(!restored.restore(prefs) && !restored.active && restored.generation == 43L);
        check(restored.uiData == null && restored.digest == null && restored.variant.equals("standard"));
        prefs = legacy();
        prefs.remove("uiData");
        prefs.put("active", false);
        check(restored.restore(prefs) && restored.uiData == null && restored.generation == 42L);
        prefs.clear();
        prefs.put("version", 1000004L);
        check(restored.restoreOverride(prefs) && restored.overrideVersion == 0L);
        prefs.put("version", 1000010L);
        check(restored.restoreOverride(prefs) && restored.overrideVersion == 1000010L);
        prefs.put(restored.versionKey, 1000011L);
        check(restored.restoreOverride(prefs) && restored.overrideVersion == 1000011L);
        prefs.remove("version");
        check(!restored.restoreOverride(prefs) && restored.nextOverrideVersion() == 1000012L);
    }

    private static void isolation() throws Exception {
        ServiceState nav = new ServiceState(NAV);
        ServiceState other = new ServiceState(new UmsBusiness() {
            @Override public String serviceId() { return "999"; }
            @Override public String instancePrefix() { return "test-"; }
            @Override public String domain() { return "test"; }
            @Override public String action() { return "test"; }
            @Override public boolean acceptsCardType(int type) { return type == 42; }
            @Override public String defaultVariant() { return "test"; }
            @Override public Frame accept(String data) { return new Frame(1000L, "test"); }
            @Override public Upk upk(String variant) { return new Upk(300L, "test.upk"); }
        });
        Map<String, Object> prefs = legacy();
        prefs.put("version", 2000000L);
        check(!other.restore(prefs) && !other.active && other.generation == 0L);
        check(!other.restoreOverride(prefs) && other.effectiveVersion() == 300L);
        check(!other.overrideFile.equals(nav.overrideFile) && other.nextOverrideVersion() == 301L);
        check(apply(other, "test", 50L, Long.MAX_VALUE) && other.deadline == 1050L);
        prefs.put(other.stateKey, other.encode());
        prefs.put(other.versionKey, 400L);
        nav.restore(prefs);
        nav.restoreOverride(prefs);
        check(nav.active && nav.effectiveVersion() == 2000000L);
        nav.reset();
        prefs.put(nav.stateKey, nav.encode());
        other.restore(prefs);
        other.restoreOverride(prefs);
        check(other.active && other.instanceId().equals("test-50") && other.generation == 1L);
        check(other.effectiveVersion() == 400L && other.uiData.equals("test"));
    }

    private static void templates() {
        UmsBusiness.Upk standard = NAV.upk("standard");
        check(standard.version == 1000004L);
        check("536879184_standard_custom.upk".equals(standard.file));
        check("miums/upk/536879184_standard_custom.upk".equals(standard.asset));
        UmsBusiness.Upk transit = NAV.upk("transit");
        check(transit.version == 1000010L);
        check("536879184_transit_lite.upk".equals(transit.file));
        check("miums/upk/536879184_transit_lite.upk".equals(transit.asset));
        try {
            NAV.upk("unknown");
            throw new AssertionError("unknown variant accepted");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
        UmsBusiness.Upk baidu = BaiduBusiness.INSTANCE.upk("pages/on_bus");
        check(baidu.version == 1000063L && baidu.lite);
        check("536879239_baidu_transit.upk".equals(baidu.file));
        try {
            UmsBusiness.Frame bf = BaiduBusiness.INSTANCE.accept(new JSONObject()
                    .put("ui_data", new JSONObject().put("cardPrimaryInfo", "20米后"))
                    .put("options", new JSONObject()
                            .put("pageId", "pages/walkAndBike")
                            .put("dataSourcePkgName", "com.baidu.BaiduMap"))
                    .toString());
            check(bf.ttlMs == 1800000L && "pages/walkAndBike".equals(bf.variant));
        } catch (Exception e) {
            throw new AssertionError("baidu frame rejected", e);
        }
    }
}
