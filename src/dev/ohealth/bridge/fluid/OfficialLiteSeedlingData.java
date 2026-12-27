package dev.ohealth.bridge.fluid;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;
import dev.ohealth.bridge.fluid.TaobaoSeedlingData.Eta;

/**
 * Field-aligned payload builders for the 9 official signed OPPO WATCH Lite UPKs
 * extracted unmodified into {@code assets/miums/upk/}.
 *
 * <p>Every {@code ui_data} key, {@code pageId}, built-in asset path, button
 * visibility flag, and progress step formula strictly matches the target UPK's
 * {@code pages/*.json} {@code notification} template tree.</p>
 */
final class OfficialLiteSeedlingData {
    static final String SID_MEITUAN = "536878029";
    static final String SID_ELEME = "536878973";
    static final String SID_JD_TAKEOUT = "536878631";
    static final String SID_PUPU = "536878835";
    static final String SID_DIDI = "536879187";
    static final String SID_AMAP_TAXI = "536879321";
    static final String SID_HELLOBIKE = "536878855";
    static final String SID_TAOPIAOPAO = "536878360";
    static final String SID_DAMAI = "536878300";

    static final String PKG_MEITUAN = "com.sankuai.meituan";
    static final String PKG_MEITUAN_TAKEOUT = "com.sankuai.meituan.takeoutnew";
    static final String PKG_ELEME = "me.ele";
    static final String PKG_JD = "com.jingdong.app.mall";
    static final String PKG_PUPU = "com.pupumall.customer";
    static final String PKG_DIDI = "com.sdu.didi.psnger";
    static final String PKG_AMAP = "com.autonavi.minimap";
    static final String PKG_HELLOBIKE = "com.jingyao.easybike";
    static final String PKG_TAOPIAOPAO = "com.taobao.movie.android";
    static final String PKG_DAMAI = "cn.damai";

    static final ServiceSpec MEITUAN = new ServiceSpec(
            SID_MEITUAN, PKG_MEITUAN, "pages/index2", 0xFF3E2908, 0xFF1A1103);
    static final ServiceSpec ELEME = new ServiceSpec(
            SID_ELEME, PKG_ELEME, "pages/index", 0xFF3D1908, 0xFF1A0B03);
    static final ServiceSpec JD_TAKEOUT = new ServiceSpec(
            SID_JD_TAKEOUT, PKG_JD, "pages/index", 0xFF3E120C, 0xFF1A0705);
    static final ServiceSpec PUPU = new ServiceSpec(
            SID_PUPU, PKG_PUPU, "pages/index", 0xFF06383B, 0xFF03191B);
    static final ServiceSpec DIDI = new ServiceSpec(
            SID_DIDI, PKG_DIDI, "pages/index", 0xFF3E1906, 0xFF1A0A03);
    static final ServiceSpec AMAP_TAXI = new ServiceSpec(
            SID_AMAP_TAXI, PKG_AMAP, "pages/index", 0xFF0A3250, 0xFF041624);
    static final ServiceSpec HELLOBIKE = new ServiceSpec(
            SID_HELLOBIKE, PKG_HELLOBIKE, "pages/index", 0xFF0A3250, 0xFF041624);
    static final ServiceSpec TAOPIAOPAO = new ServiceSpec(
            SID_TAOPIAOPAO, PKG_TAOPIAOPAO, "pages/index", 0xFF2B2B30, 0xFF141417);
    static final ServiceSpec DAMAI = new ServiceSpec(
            SID_DAMAI, PKG_DAMAI, "pages/index", 0xFF3A1022, 0xFF18070F);

    private static final Map<String, ServiceSpec> BY_SERVICE_ID;
    static {
        Map<String, ServiceSpec> m = new LinkedHashMap<String, ServiceSpec>();
        for (ServiceSpec s : new ServiceSpec[]{
                MEITUAN, ELEME, JD_TAKEOUT, PUPU, DIDI, AMAP_TAXI, HELLOBIKE, TAOPIAOPAO, DAMAI}) {
            m.put(s.serviceId, s);
        }
        BY_SERVICE_ID = Collections.unmodifiableMap(m);
    }

    private static final Pattern CLOCK = Pattern.compile("(?<!\\d)([01]?\\d|2[0-3])[:：]([0-5]\\d)(?!\\d)");
    private static final Pattern DURATION = Pattern.compile(
            "(\\d+\\s*(?:小时|时)\\s*\\d+\\s*分(?:钟)?|\\d+\\s*分(?:钟)?|\\d{1,2}:\\d{2}(?::\\d{2})?)");
    private static final Pattern PLATE_PATTERN = Pattern.compile(
            "([京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领]"
                    + "[A-Z][·•\\-\\s]?[A-Z0-9*]{5,6})");
    private static final Pattern ETA_MIN_PATTERN = Pattern.compile(
            "(?:约|预计|还有|剩余|剩)?\\s*(\\d{1,3})\\s*(?:分钟|分)");
    private static final Pattern DISTANCE_PATTERN = Pattern.compile(
            "([0-9]+(?:\\.[0-9]+)?)\\s*(公里|千米|米|km|KM|m)");
    private static final Pattern DAMAI_FULL_DT = Pattern.compile(
            "(20\\d{2})[-/.年](\\d{1,2})[-/.月](\\d{1,2})日?\\s*([01]?\\d|2[0-3])[:：]([0-5]\\d)(?:[:：]([0-5]\\d))?");
    private static final Pattern DAMAI_MONTH_DAY_DT = Pattern.compile(
            "(?<!\\d)(\\d{1,2})[-/.月](\\d{1,2})日?\\s*([01]?\\d|2[0-3])[:：]([0-5]\\d)(?:[:：]([0-5]\\d))?");
    private static final Pattern DAMAI_REL_DT = Pattern.compile(
            "(今天|明天)\\s*([01]?\\d|2[0-3])[:：]([0-5]\\d)(?:[:：]([0-5]\\d))?");
    private static final Pattern SEAT_PATTERN = Pattern.compile(
            "(\\d+排\\d+座(?:\\s*[、,]?\\s*\\d+排\\d+座)*|\\d+排\\s*\\d+号|\\d+层\\d+排)");
    private static final Pattern HALL_PATTERN = Pattern.compile(
            "([0-9A-Za-z一二三四五六七八九十]+号?厅|IMAX厅|巨幕厅|杜比厅|VIP厅|激光厅|Laser厅|CINITY厅|4DX厅)");

    private static final String[][] AMAP_CAR_COLORS = new String[][]{
            {"taxi", "出租车"},
            {"silvery", "银"},
            {"grey", "灰"},
            {"gold", "金"},
            {"yellow", "黄"},
            {"orange", "橙"},
            {"red", "红"},
            {"pink", "粉"},
            {"purple", "紫"},
            {"blue", "蓝"},
            {"green", "绿"},
            {"brown", "棕"},
            {"white", "白"},
    };

    private OfficialLiteSeedlingData() {
    }

    static Map<String, ServiceSpec> specsByServiceId() {
        return BY_SERVICE_ID;
    }

    static ServiceSpec specFor(String serviceId) {
        return serviceId == null ? null : BY_SERVICE_ID.get(serviceId);
    }

    /** Notification packages routed through OfficialLiteSeedlingChannel (AMAP uses AmapFluidBridge). */
    static boolean isCandidatePackage(String pkg) {
        return PKG_MEITUAN.equals(pkg)
                || PKG_MEITUAN_TAKEOUT.equals(pkg)
                || PKG_ELEME.equals(pkg)
                || PKG_JD.equals(pkg)
                || PKG_PUPU.equals(pkg)
                || PKG_DIDI.equals(pkg)
                || PKG_HELLOBIKE.equals(pkg)
                || PKG_TAOPIAOPAO.equals(pkg)
                || PKG_DAMAI.equals(pkg);
    }

    static String matchServiceId(String pkg, FocusData privateFocus, FocusData publicFocus) {
        if (pkg == null) return null;
        FocusData f = privateFocus != null ? privateFocus : publicFocus;
        if (f == null) return null;
        String text = mergedText(privateFocus, publicFocus);

        if (PKG_MEITUAN.equals(pkg) || PKG_MEITUAN_TAKEOUT.equals(pkg)) {
            if (isPickupCodeOnly(text)) return null;
            if (f.isFoodDelivery() || hasFoodDeliverySignal(text)
                    || (publicFocus != null && publicFocus.isFoodDelivery())) {
                return SID_MEITUAN;
            }
            return null;
        }
        if (PKG_ELEME.equals(pkg)) {
            if (isPickupCodeOnly(text)) return null;
            if (f.isFoodDelivery() || hasFoodDeliverySignal(text)
                    || text.contains("饿了么") || text.contains("订单")
                    || (publicFocus != null && publicFocus.isFoodDelivery())) {
                return SID_ELEME;
            }
            return null;
        }
        if (PKG_JD.equals(pkg)) {
            // Strictly food delivery only: never steal JD express pickup codes or regular logistics.
            if (isExpressPickupSignal(text)) return null;
            boolean jdTakeout = f.isFoodDelivery()
                    || (publicFocus != null && publicFocus.isFoodDelivery())
                    || text.contains("京东外卖") || text.contains("外卖")
                    || text.contains("骑手") || text.contains("达达")
                    || text.contains("出餐") || text.contains("取餐")
                    || text.contains("备餐") || text.contains("堂食")
                    || text.contains("配送中");
            return jdTakeout ? SID_JD_TAKEOUT : null;
        }
        if (PKG_PUPU.equals(pkg)) {
            if (isPickupCodeOnly(text)) return null;
            return SID_PUPU;
        }
        if (PKG_DIDI.equals(pkg)) {
            return SID_DIDI;
        }
        if (PKG_HELLOBIKE.equals(pkg)) {
            if (text.contains("骑行") || text.contains("单车") || text.contains("助力车")
                    || text.contains("电动车") || text.contains("电单车") || text.contains("开锁")
                    || text.contains("还车") || text.contains("关锁") || text.contains("停车")
                    || text.contains("哈啰")) {
                return SID_HELLOBIKE;
            }
            return null;
        }
        if (PKG_TAOPIAOPAO.equals(pkg)) {
            return SID_TAOPIAOPAO;
        }
        if (PKG_DAMAI.equals(pkg)) {
            return SID_DAMAI;
        }
        return null;
    }

    static Result buildFromFocus(String pkg, String serviceId, FocusData source,
                                 FocusData fallback, String notificationKey, long now) {
        if (source == null && fallback == null) return null;
        FocusData primary = source != null ? source : fallback;
        FocusData secondary = source != null ? fallback : null;
        if (SID_MEITUAN.equals(serviceId)) {
            return buildMeituan(pkg, primary, secondary, notificationKey, now);
        } else if (SID_ELEME.equals(serviceId)) {
            return buildEleme(primary, secondary, notificationKey, now);
        } else if (SID_JD_TAKEOUT.equals(serviceId)) {
            return buildJdTakeout(primary, secondary, notificationKey, now);
        } else if (SID_PUPU.equals(serviceId)) {
            return buildPupu(primary, secondary, notificationKey, now);
        } else if (SID_DIDI.equals(serviceId)) {
            return buildDidi(primary, secondary, notificationKey, now);
        } else if (SID_AMAP_TAXI.equals(serviceId)) {
            return buildAmapTaxiFromFocus(primary, secondary, notificationKey, now);
        } else if (SID_HELLOBIKE.equals(serviceId)) {
            return buildHellobike(primary, secondary, notificationKey, now);
        } else if (SID_TAOPIAOPAO.equals(serviceId)) {
            return buildTaopiaopiao(primary, secondary, notificationKey, now);
        } else if (SID_DAMAI.equals(serviceId)) {
            return buildDamai(primary, secondary, notificationKey, now);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 1. 美团 / 美团外卖 — 536878029 (pages/index2, 3-node step=2)
    // ------------------------------------------------------------------
    private static Result buildMeituan(String pkg, FocusData source, FocusData fallback,
                                       String key, long now) {
        DeliveryParts p = extractDeliveryParts(source, fallback, "美团外卖");
        boolean isTakeoutApp = PKG_MEITUAN_TAKEOUT.equals(pkg);
        String capsuleLogo = isTakeoutApp
                ? "assets/images/meituan_out_icon.png" : "assets/images/meituan_icon.png";
        String cardLogo = isTakeoutApp
                ? "assets/images/meituan_out_fluid_icon.png" : "assets/images/meituan_fluid_icon.png";
        int step = p.currentProgress >= 50 ? 2 : 1;
        int percent = p.currentProgress >= 50
                ? (p.currentProgress - 50) * 2 : p.currentProgress * 2;
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", p.title);
            ui.put("ended", p.ended);
            ui.put("cardStatus", p.mainTitle);
            ui.put("cardStatusDesc", p.detail);
            ui.put("capsuleLogo", capsuleLogo);
            ui.put("cardLogo", cardLogo);
            ui.put("showCapsuleIcon", p.showCapsuleIcon);
            ui.put("capsuleTitle", p.capsuleLeft);
            ui.put("capsuleCardStatus", p.capsuleRight);
            ui.put("showBigCardGoodsImage", true);
            ui.put("goodsImage", "");
            ui.put("isShowFluidButton", false);
            ui.put("btnSee", "");
            ui.put("showProgress", p.showProgress);
            ui.put("fluidProgressRider", "assets/images/rider.png");
            ui.put("currStep", step);
            ui.put("fluidPercent", percent);
            ui.put("progressTabContent", new JSONArray(Arrays.asList("接单", "取餐", "送达")));
            ui.put("voiceLabel", "");
            return wrap(MEITUAN, PKG_MEITUAN, key, now, ui, p.ended);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 2. 饿了么 — 536878973 (pages/index, identical schema to Taobao 536878642)
    // ------------------------------------------------------------------
    private static Result buildEleme(FocusData source, FocusData fallback,
                                     String key, long now) {
        DeliveryParts p = extractDeliveryParts(source, fallback, "饿了么");
        int step = p.currentProgress >= 50 ? 2 : 1;
        int percent = p.currentProgress >= 50
                ? (p.currentProgress - 50) * 2 : p.currentProgress * 2;
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", p.title);
            ui.put("ended", p.ended);
            ui.put("fluidTitle", p.mainTitle);
            ui.put("fluidContent", p.detail);
            ui.put("capsuleTitle", p.capsuleLeft);
            ui.put("capsuleContent", p.capsuleRight);
            ui.put("showCapsuleIcon", p.showCapsuleIcon);
            ui.put("isShowFluidProgress", p.showProgress);
            ui.put("currentStep", step);
            ui.put("fluidProgress", percent);
            ui.put("progressTabContent", new JSONArray(Arrays.asList("接单", "取货", "送达")));
            ui.put("isShowFluidButton", false);
            ui.put("buttonText", "");
            ui.put("goodsImage", "");
            ui.put("voiceLabel", "");
            return wrap(ELEME, PKG_ELEME, key, now, ui, p.ended);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 3. 京东外卖 — 536878631 (pages/index, 3-span B1* + 3-stage rider)
    // ------------------------------------------------------------------
    private static Result buildJdTakeout(FocusData source, FocusData fallback,
                                         String key, long now) {
        DeliveryParts p = extractDeliveryParts(source, fallback, "京东外卖");
        String projected = "";
        String cardStatus = p.mainTitle;
        String deliver = "";
        if (!p.ended && !p.delivered && !p.eta.shortText.isEmpty()) {
            projected = "预计";
            cardStatus = p.eta.shortText;
            deliver = p.eta.shortText.contains("分钟") ? "后送达" : "送达";
        }
        String rider = p.currentProgress < 25 ? "assets/images/no_rider_96.png"
                : (p.currentProgress < 50 ? "assets/images/rider_shop.png"
                : "assets/images/rider_jd.png");
        int step = p.currentProgress >= 50 ? 2 : 1;
        int percent = p.currentProgress >= 50
                ? (p.currentProgress - 50) * 2 : p.currentProgress * 2;
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", p.title);
            ui.put("ended", p.ended);
            ui.put("projected", projected);
            ui.put("cardStatus", cardStatus);
            ui.put("deliver", deliver);
            ui.put("cardStatusDesc", p.detail);
            ui.put("capsuleLogo", "assets/images/jd_logo.png");
            ui.put("cardLogo", "assets/images/jd_logo.png");
            ui.put("showCapsuleIcon", p.showCapsuleIcon);
            ui.put("capsuleTitle", p.capsuleLeft);
            ui.put("capsuleCardStatus", p.capsuleRight);
            ui.put("goodsImage", "");
            ui.put("showProgress", p.showProgress);
            ui.put("progressRider", rider);
            ui.put("currStep", step);
            ui.put("fluidPercent", percent);
            ui.put("progressTabContent", new JSONArray(Arrays.asList("接单", "取餐", "送达")));
            return wrap(JD_TAKEOUT, PKG_JD, key, now, ui, p.ended);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 4. 朴朴生鲜 — 536878835 (pages/index, 5-node step=4, showImage=true hides E4)
    // ------------------------------------------------------------------
    private static Result buildPupu(FocusData source, FocusData fallback,
                                    String key, long now) {
        DeliveryParts p = extractDeliveryParts(source, fallback, "朴朴超市");
        int step;
        int percent;
        int prog = p.currentProgress;
        if (prog < 25) {
            step = 1;
            percent = prog * 4;
        } else if (prog < 50) {
            step = 2;
            percent = (prog - 25) * 4;
        } else if (prog < 75) {
            step = 3;
            percent = (prog - 50) * 4;
        } else {
            step = 4;
            percent = Math.min(100, (prog - 75) * 4);
        }
        String rider = step <= 2 ? "assets/images/dishes.png"
                : (step == 3 ? "assets/images/deliver.png" : "assets/images/riderInRoad.png");
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", p.title);
            ui.put("ended", p.ended);
            ui.put("bigCardTitle", p.mainTitle);
            ui.put("bigCardDescription", p.detail);
            ui.put("capsuleLogo", "assets/images/pupu_logo.png");
            ui.put("cardLogo", "assets/images/pupu_logo.png");
            ui.put("cardIcon", "");
            ui.put("showCapsuleIcon", p.showCapsuleIcon);
            ui.put("capsuleTextLeft", p.capsuleLeft);
            ui.put("capsuleTextRight", p.capsuleRight);
            ui.put("capsuleTextSize", "");
            ui.put("showImage", true);
            ui.put("bigCardButtonText", "");
            ui.put("showProgress", p.showProgress);
            ui.put("progressRider", rider);
            ui.put("currentStep", step);
            ui.put("fluidPercent", percent);
            ui.put("progressTabContent",
                    new JSONArray(Arrays.asList("待备货", "备货中", "准备配送", "配送中", "已送达")));
            return wrap(PUPU, PKG_PUPU, key, now, ui, p.ended);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 5. 滴滴出行 — 536879187 (pages/index, 3-node step=2)
    // ------------------------------------------------------------------
    private static Result buildDidi(FocusData source, FocusData fallback,
                                    String key, long now) {
        TaxiParts p = extractTaxiParts(source, fallback, null, "滴滴出行");
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", p.title);
            ui.put("ended", p.ended);
            ui.put("fluidTitle", p.mainTitle);
            ui.put("fluidContent", p.detail);
            ui.put("showCapsuleIcon", p.showCapsuleIcon);
            ui.put("capsuleTitle", p.capsuleLeft);
            ui.put("capsuleContent", p.capsuleRight);
            ui.put("isShowFluidButton", false);
            ui.put("buttonDesc", "");
            ui.put("isShowFluidProgress", p.showProgress);
            ui.put("imageTopView", "assets/images/car_progress.png");
            ui.put("currentStep", p.step);
            ui.put("fluidProgress", p.percent);
            ui.put("progressTabContent", new JSONArray(Arrays.asList("接单", "上车点", "目的地")));
            ui.put("voiceLabel", "");
            return wrap(DIDI, PKG_DIDI, key, now, ui, p.ended, p.stage, p.etaMin, p.near);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 6. 高德打车 — 536879321 (pages/index, EXACT typo keys + 13 car colors)
    // ------------------------------------------------------------------
    static Result buildAmapTaxiFromFocus(FocusData source, FocusData fallback,
                                         String key, long now) {
        TaxiParts p = extractTaxiParts(source, fallback, null, "高德打车");
        return buildAmapTaxiPayload(p, key, now);
    }

    static Result buildAmapTaxiFromScene(AmapSceneData event, FocusData focus,
                                         String key, long now) {
        if (event == null && focus == null) return null;
        FocusData primary = focus;
        if (primary == null && event != null) {
            primary = new FocusData();
            primary.title = TaobaoSeedlingData.safe(event.title);
            primary.content = TaobaoSeedlingData.safe(event.body);
            primary.progress = event.percent;
            primary.cancelled = event.end;
        }
        TaxiParts p = extractTaxiParts(primary, null, event, "高德打车");
        return buildAmapTaxiPayload(p, key, now);
    }

    private static Result buildAmapTaxiPayload(TaxiParts p, String key, long now) {
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", p.title);
            ui.put("ended", p.ended);
            // Exact typos from official 536879321 pages/index.json — MUST match verbatim.
            ui.put("isShowCasupleIcon", p.showCapsuleIcon);
            ui.put("fluid_pnael_title", p.mainTitle);
            ui.put("fluid_pnael_detail_info", p.detail);
            ui.put("fluid_capsule_left", p.capsuleLeft);
            ui.put("fluid_capsule_status", p.capsuleRight);
            ui.put("isShowFluidButton", false);
            ui.put("fluidBtnText", "");
            ui.put("isShowProgress", p.showProgress);
            ui.put("fluid_percent_step", p.step);
            ui.put("fluid_percent", p.percent);
            ui.put("progressTabContent", new JSONArray(Arrays.asList("接单", "上车点", "目的地")));
            ui.put("car_progress", amapCarProgressAsset(p.rawText));
            ui.put("voiceLabel", "");
            return wrap(AMAP_TAXI, PKG_AMAP, key, now, ui, p.ended, p.stage, p.etaMin, p.near);
        } catch (Throwable t) {
            return null;
        }
    }

    static String amapCarProgressAsset(String text) {
        String s = TaobaoSeedlingData.safe(text);
        for (String[] pair : AMAP_CAR_COLORS) {
            if ("taxi".equals(pair[0])) {
                if (s.contains(pair[1])) {
                    return "assets/images/car_progress_taxi.png";
                }
                continue;
            }
            if (s.contains(pair[1] + "色") || s.contains(pair[1] + "·")
                    || s.contains(pair[1] + "车")) {
                return "assets/images/car_progress_" + pair[0] + ".png";
            }
        }
        for (String[] pair : AMAP_CAR_COLORS) {
            if (s.contains(pair[1])) {
                return "assets/images/car_progress_" + pair[0] + ".png";
            }
        }
        return "assets/images/car_progress_white.png";
    }

    // ------------------------------------------------------------------
    // 7. 哈啰单车 — 536878855 (pages/index, bike vs moto + duration)
    // ------------------------------------------------------------------
    private static Result buildHellobike(FocusData source, FocusData fallback,
                                         String key, long now) {
        String text = mergedText(source, fallback);
        boolean ended = isBikeEnded(source, fallback, text);
        boolean isBike = !(text.contains("助力车") || text.contains("电动车")
                || text.contains("电单车") || text.contains("小蓝驴") || text.contains("两轮电动"));
        String title = TaobaoSeedlingData.firstNonNoise(
                source.title, source.content, source.subTitle,
                fallback != null ? fallback.title : "",
                isBike ? "哈啰单车" : "哈啰助力车");
        String desc = detailsFor(source, fallback, title);
        String matchedDuration = extractDuration(text);
        String rideStart;
        String rideTime;
        if (!matchedDuration.isEmpty()) {
            rideStart = "骑行时长:";
            rideTime = matchedDuration;
        } else {
            rideStart = "当前状态:";
            rideTime = TaobaoSeedlingData.firstNonEmpty(
                    ended ? "已还车" : "",
                    source.islandLeftText,
                    source.islandText,
                    title);
        }
        String left = ended ? "已还车" : (isBike ? "骑行中" : "助力车");
        String right = !matchedDuration.isEmpty() ? matchedDuration : rideTime;
        boolean sameAsLeft = right.isEmpty() || right.equals(left)
                || left.contains(right) || right.contains(left);
        boolean showFluidLeftIcon = sameAsLeft;
        if (right.isEmpty()) {
            right = left;
        }
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", title);
            ui.put("ended", ended);
            ui.put("desc", desc);
            ui.put("isBike", isBike);
            ui.put("rideStart", rideStart);
            ui.put("space", " ");
            ui.put("rideTime", rideTime);
            ui.put("btn_txt", "");
            ui.put("iconPath", "assets/images/icon_location.png");
            ui.put("showFluidLeftIcon", showFluidLeftIcon);
            ui.put("fluidLeftText", left);
            ui.put("fluidRightText", right);
            ui.put("fluidText", TaobaoSeedlingData.firstNonEmpty(right, left));
            return wrap(HELLOBIKE, PKG_HELLOBIKE, key, now, ui, ended);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 8. 淘票票 — 536878360 (pages/index, takeCodeStatus=false, movie_img.png)
    // ------------------------------------------------------------------
    private static Result buildTaopiaopiao(FocusData source, FocusData fallback,
                                           String key, long now) {
        String text = mergedText(source, fallback);
        boolean ended = source.cancelled || text.contains("已退票") || text.contains("已取消");
        String movieName = TaobaoSeedlingData.firstNonNoise(
                source.title, source.highlightTitle, source.content,
                fallback != null ? fallback.title : "", "淘票票");
        String secondary = detailsFor(source, fallback, movieName);
        String seat = extractMatch(SEAT_PATTERN, text);
        String hall = extractMatch(HALL_PATTERN, text);
        if (hall.isEmpty()) {
            Matcher clock = CLOCK.matcher(text);
            if (clock.find()) {
                hall = clock.group(1) + ":" + clock.group(2) + " 开场";
            } else {
                hall = TaobaoSeedlingData.firstNonEmpty(source.islandRightText, "待入场");
            }
        }
        String cinema = TaobaoSeedlingData.firstNonNoise(
                source.brandName, source.subTitle,
                fallback != null ? fallback.brandName : "",
                "待观影");
        String capsuleLeft = ended ? "已退票" : "观影";
        String capsuleRight = TaobaoSeedlingData.firstNonEmpty(
                hall, seat, source.islandRightText, movieName);
        if (capsuleRight.equals(capsuleLeft) || capsuleLeft.contains(capsuleRight)) {
            capsuleRight = "";
        }
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", movieName);
            ui.put("ended", ended);
            ui.put("takeCodeStatus", false);
            ui.put("posterUrl", "assets/images/movie_img.png");
            ui.put("movieName", movieName);
            ui.put("fluidSecondaryText", secondary);
            ui.put("seatText", seat);
            ui.put("fluidCinemaName", cinema);
            ui.put("hallName", hall);
            ui.put("fluidLeftText", capsuleLeft);
            ui.put("fluidRightText", capsuleRight);
            ui.put("headsetText", "");
            return wrap(TAOPIAOPAO, PKG_TAOPIAOPAO, key, now, ui, ended);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 9. 大麦 — 536878300 (pages/index, liveview_default_poster.png + countdown)
    // ------------------------------------------------------------------
    private static Result buildDamai(FocusData source, FocusData fallback,
                                     String key, long now) {
        String text = mergedText(source, fallback);
        boolean ended = source.cancelled || text.contains("已退票") || text.contains("已取消")
                || text.contains("演出已结束");
        String name = TaobaoSeedlingData.firstNonNoise(
                source.title, source.highlightTitle, source.content,
                fallback != null ? fallback.title : "", "大麦演出");
        String desc = detailsFor(source, fallback, name);
        String trailingHint;
        if (text.contains("抢票") || text.contains("开抢") || text.contains("开售")) {
            trailingHint = "距开抢还剩";
        } else if (text.contains("开演") || text.contains("入场") || text.contains("检票")
                || text.contains("演出")) {
            trailingHint = "距开演还剩";
        } else {
            trailingHint = "演出提醒";
        }
        String countdown = ended ? "" : formatDamaiCountdown(text, now);
        String emptyText = countdown.isEmpty()
                ? TaobaoSeedlingData.firstNonEmpty(
                        source.islandRightText, source.islandLeftText,
                        extractClockText(text), desc, ended ? "已结束" : "即将开始")
                : "";
        if ("准备开抢".equals(emptyText)) {
            emptyText = "";
        }
        try {
            JSONObject ui = new JSONObject();
            ui.put("title", name);
            ui.put("ended", ended);
            ui.put("name", name);
            ui.put("desc", desc);
            ui.put("poster", "assets/images/liveview_default_poster.png");
            ui.put("trailingHint", trailingHint);
            ui.put("countDownFormatUPK", countdown);
            ui.put("emptyText", emptyText);
            ui.put("divider", true);
            ui.put("divider-thickness", "3");
            return wrap(DAMAI, PKG_DAMAI, key, now, ui, ended);
        } catch (Throwable t) {
            return null;
        }
    }

    static String formatDamaiCountdown(String text, long now) {
        if (text == null || text.isEmpty()) return "";
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);

        Matcher m = DAMAI_FULL_DT.matcher(text);
        if (m.find()) {
            Calendar target = Calendar.getInstance();
            target.clear();
            target.set(
                    Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)) - 1,
                    Integer.parseInt(m.group(3)),
                    Integer.parseInt(m.group(4)),
                    Integer.parseInt(m.group(5)),
                    m.group(6) != null ? Integer.parseInt(m.group(6)) : 0);
            if (target.getTimeInMillis() > now) {
                return formatCountdownBracket(target);
            }
        }
        m = DAMAI_MONTH_DAY_DT.matcher(text);
        if (m.find()) {
            int month = Integer.parseInt(m.group(1));
            int day = Integer.parseInt(m.group(2));
            if (month >= 1 && month <= 12 && day >= 1 && day <= 31) {
                Calendar target = Calendar.getInstance();
                target.clear();
                target.set(
                        cal.get(Calendar.YEAR),
                        month - 1,
                        day,
                        Integer.parseInt(m.group(3)),
                        Integer.parseInt(m.group(4)),
                        m.group(5) != null ? Integer.parseInt(m.group(5)) : 0);
                if (target.getTimeInMillis() > now) {
                    return formatCountdownBracket(target);
                }
            }
        }
        m = DAMAI_REL_DT.matcher(text);
        if (m.find()) {
            Calendar target = Calendar.getInstance();
            target.setTimeInMillis(now);
            if ("明天".equals(m.group(1))) {
                target.add(Calendar.DAY_OF_MONTH, 1);
            }
            target.set(Calendar.HOUR_OF_DAY, Integer.parseInt(m.group(2)));
            target.set(Calendar.MINUTE, Integer.parseInt(m.group(3)));
            target.set(Calendar.SECOND, m.group(4) != null ? Integer.parseInt(m.group(4)) : 0);
            target.set(Calendar.MILLISECOND, 0);
            if (target.getTimeInMillis() > now) {
                return formatCountdownBracket(target);
            }
        }
        return "";
    }

    private static String formatCountdownBracket(Calendar c) {
        return String.format(Locale.ROOT, "[%04d-%02d-%02d %02d:%02d:%02d, end]",
                c.get(Calendar.YEAR),
                c.get(Calendar.MONTH) + 1,
                c.get(Calendar.DAY_OF_MONTH),
                c.get(Calendar.HOUR_OF_DAY),
                c.get(Calendar.MINUTE),
                c.get(Calendar.SECOND));
    }

    // ------------------------------------------------------------------
    // Shared Delivery / Taxi Extractors
    // ------------------------------------------------------------------
    private static DeliveryParts extractDeliveryParts(FocusData source, FocusData fallback,
                                                      String defaultBrand) {
        int progress = TaobaoSeedlingData.clampProgress(source.progress);
        boolean ended = TaobaoSeedlingData.isEnded(source, progress);
        boolean delivered = !ended && TaobaoSeedlingData.isDelivered(source, progress);
        FocusData fb = (ended || delivered || (fallback != null
                && (TaobaoSeedlingData.isEnded(fallback, fallback.progress)
                || TaobaoSeedlingData.isDelivered(fallback, fallback.progress))))
                ? null : fallback;

        String title = TaobaoSeedlingData.firstNonNoise(source.title, source.content, source.subTitle);
        if (title.isEmpty() && fb != null) {
            title = TaobaoSeedlingData.firstNonNoise(fb.title, fb.content, fb.subTitle);
        }
        title = TaobaoSeedlingData.firstNonEmpty(title, source.cancelled ? "订单已取消" : defaultBrand);
        String subtitle = detailsFor(source, fb, title);

        String status = islandStatus(source);
        Eta eta = (ended || delivered) ? Eta.EMPTY : TaobaoSeedlingData.arrivalTime(source);
        String brandName = TaobaoSeedlingData.firstNonEmpty(source.brandName,
                fb != null ? fb.brandName : "");
        if (fb != null) {
            if (status.isEmpty()) status = islandStatus(fb);
            if (eta == Eta.EMPTY) eta = TaobaoSeedlingData.arrivalTime(fb);
            if (progress < 0) progress = TaobaoSeedlingData.clampProgress(fb.progress);
        }
        if (delivered && progress >= 0 && progress < 100) {
            progress = 100;
        }
        if (ended && !TaobaoSeedlingData.isTerminalText(status)) {
            status = source.cancelled ? "已取消"
                    : TaobaoSeedlingData.isCancelTerminalText(title) ? title : "已结束";
        } else if (delivered && !TaobaoSeedlingData.isDeliveredText(status)) {
            status = TaobaoSeedlingData.isDeliveredText(title) ? title : "已送达";
        }
        boolean genericTitle = title.isEmpty() || defaultBrand.equals(title);
        String mainTitle = (!genericTitle || status.isEmpty()) ? title : status;
        String detail = subtitle.equals(mainTitle) ? "" : subtitle;
        if (detail.isEmpty() && !eta.fullText.isEmpty() && !mainTitle.contains(eta.fullText)) {
            detail = eta.fullText;
        }
        if (detail.isEmpty() && !status.isEmpty() && !mainTitle.contains(status)) {
            detail = status;
        }
        if (!brandName.isEmpty() && !detail.contains(brandName) && !mainTitle.contains(brandName)) {
            detail = detail.isEmpty() ? brandName : (detail + " · " + brandName);
        }
        String capsuleLeft = status.isEmpty() ? mainTitle : status;
        boolean duplicateEta = !eta.shortText.isEmpty()
                && (eta.shortText.equals(capsuleLeft) || capsuleLeft.contains(eta.shortText));
        boolean showCapsuleIcon = eta.shortText.isEmpty() || duplicateEta;
        String capsuleRight = showCapsuleIcon
                ? (duplicateEta ? eta.shortText : capsuleLeft)
                : eta.shortText;
        boolean showProgress = !ended && progress >= 0 && progress <= 100;
        int currentProgress = showProgress ? progress : 0;
        return new DeliveryParts(title, mainTitle, detail, capsuleLeft, capsuleRight,
                showCapsuleIcon, showProgress, currentProgress, ended, delivered, eta);
    }

    static boolean isDidiTripEndedNotice(String title, String body) {
        String s = TaobaoSeedlingData.safe(title) + " " + TaobaoSeedlingData.safe(body);
        return s.contains("本次行程已结束") || s.contains("行程已结束")
                || s.contains("行程结束") || s.contains("订单已取消")
                || s.contains("行程已取消");
    }

    private static TaxiParts extractTaxiParts(FocusData source, FocusData fallback,
                                              AmapSceneData event, String defaultBrand) {
        String rawText = mergedText(source, fallback);
        if (event != null) {
            rawText = rawText + "|" + TaobaoSeedlingData.safe(event.title)
                    + "|" + TaobaoSeedlingData.safe(event.body)
                    + "|" + (event.details != null ? event.details.toString() : "");
        }
        int progress = source != null ? TaobaoSeedlingData.clampProgress(source.progress) : -1;
        if (progress < 0 && event != null) {
            progress = TaobaoSeedlingData.clampProgress(event.percent);
        }

        String plate = extractMatch(PLATE_PATTERN, rawText);
        String cleanPlate = plate.replace(" ", "");

        String dist = extractDistanceText(
                source != null ? source.islandRightText : "",
                source != null ? source.content : "",
                source != null ? source.title : "",
                source != null ? source.desc1 : "",
                rawText);

        int etaMin = extractEtaMin(
                source != null ? source.islandLeftText : "",
                source != null ? source.subTitle : "",
                source != null ? source.content : "",
                source != null ? source.title : "",
                rawText);
        String etaMinText = etaMin >= 0 ? (etaMin + "分钟") : "";

        boolean cancelled = (source != null && source.cancelled)
                || (event != null && event.end)
                || rawText.contains("已取消") || rawText.contains("订单取消")
                || rawText.contains("行程取消") || rawText.contains("无车应答");
        boolean completed = !cancelled && (rawText.contains("已到达目的地")
                || rawText.contains("已到达终点") || rawText.contains("已到终点")
                || rawText.contains("本次行程已结束") || rawText.contains("行程已结束")
                || rawText.contains("行程结束") || rawText.contains("行程完成")
                || rawText.contains("待支付") || rawText.contains("支付车费")
                || progress >= 100);
        boolean calling = !cancelled && !completed && (rawText.contains("正在为您叫车")
                || rawText.contains("正在呼叫") || rawText.contains("呼叫中")
                || rawText.contains("叫车中") || rawText.contains("派单中")
                || rawText.contains("排队中") || rawText.contains("等待接单")
                || rawText.contains("寻找附近车辆") || rawText.contains("同时呼叫")
                || (rawText.contains("呼叫") && rawText.contains("车型")));
        boolean arrived = !cancelled && !completed && !calling && (rawText.contains("已到达")
                || rawText.contains("司机已到") || rawText.contains("车辆已到达")
                || rawText.contains("已到上车点") || rawText.contains("到达上车点")
                || rawText.contains("已上车点") || rawText.contains("已就位")
                || rawText.contains("等待上车") || rawText.contains("等待您上车")
                || rawText.contains("请上车") || rawText.contains("请尽快上车")
                || rawText.contains("请前往上车点") || rawText.contains("司机到达")
                || rawText.contains("免费等待") || rawText.contains("已为您等待"));
        boolean hasPickupHint = rawText.contains("距上车点") || rawText.contains("后接驾")
                || rawText.contains("接驾中");
        boolean inTrip = !cancelled && !completed && !calling && !arrived
                && (rawText.contains("行程中") || rawText.contains("前往目的地")
                || rawText.contains("已上车") || rawText.contains("距目的地")
                || rawText.contains("到达目的地") || rawText.contains("行程已开始")
                || rawText.contains("即将达到终点")
                || progress > 50
                || (((rawText.contains("预计") && rawText.contains("到达"))
                || rawText.contains("即将到达") || rawText.contains("剩余"))
                && !hasPickupHint));

        final String stage;
        final boolean ended;
        final boolean showProgress;
        final int step;
        final int percent;
        if (cancelled || completed) {
            stage = "ended";
            ended = true;
            showProgress = false;
            step = 1;
            percent = 0;
        } else if (calling) {
            stage = "calling";
            ended = false;
            showProgress = false;
            step = 1;
            percent = 0;
        } else if (arrived) {
            stage = "arrived";
            ended = false;
            showProgress = true;
            step = 2;
            percent = 0;
        } else if (inTrip) {
            stage = "in_trip";
            ended = false;
            showProgress = true;
            step = 2;
            percent = progress >= 100 ? 100
                    : (progress >= 50 ? Math.min(99, (progress - 50) * 2)
                    : (progress >= 0 ? Math.min(99, progress) : 50));
        } else {
            stage = "approaching";
            ended = false;
            showProgress = true;
            step = 1;
            percent = progress >= 0
                    ? Math.min(99, progress < 50 ? progress * 2 : progress)
                    : 45;
        }

        String title = "";
        if (source != null) {
            title = TaobaoSeedlingData.firstNonNoise(source.title, source.content, source.subTitle);
        }
        if (title.isEmpty() && event != null) {
            title = TaobaoSeedlingData.firstNonNoise(event.title, event.body);
        }
        if (title.isEmpty() && fallback != null) {
            title = TaobaoSeedlingData.firstNonNoise(fallback.title, fallback.content);
        }
        title = TaobaoSeedlingData.firstNonEmpty(title, cancelled ? "订单已取消" : defaultBrand);

        String mainTitle = title;
        if (source != null && !source.subTitle.isEmpty() && !mainTitle.contains(source.subTitle)) {
            mainTitle = mainTitle + " " + source.subTitle;
        }

        String detail = source != null ? detailsFor(source, fallback, mainTitle) : "";
        if (detail.isEmpty() && event != null) {
            detail = TaobaoSeedlingData.joinDetails(mainTitle, event.body);
        }
        if (detail.isEmpty() && cancelled) detail = "订单已取消";
        if (detail.isEmpty() && completed) detail = "已到达目的地";
        if ("in_trip".equals(stage) && !etaMinText.isEmpty()
                && !mainTitle.contains("分钟") && !detail.contains("分钟")) {
            detail = detail.isEmpty() ? etaMinText : (detail + " · " + etaMinText);
        }

        String capsuleLeft;
        String capsuleRight;
        if ("arrived".equals(stage)) {
            capsuleLeft = "已到达";
            capsuleRight = cleanPlate;
        } else if ("in_trip".equals(stage)) {
            capsuleLeft = !dist.isEmpty() ? dist
                    : (rawText.contains("即将到达") ? "即将到达" : "行程中");
            capsuleRight = !etaMinText.isEmpty() ? etaMinText : extractClockText(rawText);
        } else if ("calling".equals(stage)) {
            capsuleLeft = "叫车中";
            capsuleRight = "";
        } else if ("ended".equals(stage)) {
            capsuleLeft = cancelled ? "已取消" : "行程结束";
            capsuleRight = "";
        } else {
            capsuleLeft = !cleanPlate.isEmpty() ? cleanPlate : "接驾中";
            capsuleRight = !etaMinText.isEmpty() ? etaMinText : dist;
        }
        if (capsuleRight.equals(capsuleLeft)) {
            capsuleRight = "";
        }
        int distMeters = parseDistanceMeters(dist);
        boolean near;
        if ("approaching".equals(stage)) {
            near = rawText.contains("即将到达") || rawText.contains("即将抵达")
                    || rawText.contains("马上到达") || rawText.contains("即将接驾")
                    || (distMeters >= 0 && distMeters <= 150);
        } else if ("in_trip".equals(stage)) {
            near = rawText.contains("即将到达") || rawText.contains("即将抵达")
                    || rawText.contains("马上到达") || rawText.contains("即将达到终点");
        } else {
            near = false;
        }
        boolean showCapsuleIcon = capsuleRight.isEmpty();
        return new TaxiParts(title, mainTitle, detail, capsuleLeft, capsuleRight,
                showCapsuleIcon, showProgress, step, percent, ended, rawText, stage, etaMin, near);
    }

    private static Result wrap(ServiceSpec spec, String dataSourcePkg, String key, long now,
                               JSONObject ui, boolean ended) {
        return wrap(spec, dataSourcePkg, key, now, ui, ended, "", -1, false);
    }

    private static Result wrap(ServiceSpec spec, String dataSourcePkg, String key, long now,
                               JSONObject ui, boolean ended, String taxiStage, int taxiEtaMin) {
        return wrap(spec, dataSourcePkg, key, now, ui, ended, taxiStage, taxiEtaMin, false);
    }

    private static Result wrap(ServiceSpec spec, String dataSourcePkg, String key, long now,
                               JSONObject ui, boolean ended, String taxiStage, int taxiEtaMin,
                               boolean taxiNear) {
        try {
            JSONObject options = new JSONObject();
            options.put("pageId", spec.pageId);
            options.put("isMilestone", true);
            options.put("grade", 4);
            options.put("requestHideStatusBar", false);
            options.put("importance", 4);
            options.put("dataSourcePkgName", dataSourcePkg);
            options.put("remind_type", 0);
            options.put("should_focus", false);
            options.put("focus_timestamp", now);

            JSONObject root = new JSONObject();
            root.put("timestamp", now);
            root.put("options", options);
            root.put("ui_data", ui);

            String fingerprint = spec.serviceId + "|" + dataSourcePkg + "|"
                    + TaobaoSeedlingData.safe(key) + "|" + ui.toString();
            return new Result(spec.serviceId, dataSourcePkg, spec.pageId,
                    root.toString(), fingerprint, ended, taxiStage, taxiEtaMin, taxiNear);
        } catch (Throwable t) {
            return null;
        }
    }

    static Result withAlert(Result base, long now) {
        if (base == null) return null;
        try {
            JSONObject root = new JSONObject(base.json);
            JSONObject options = root.optJSONObject("options");
            if (options == null) {
                options = new JSONObject();
                root.put("options", options);
            }
            options.put("remind_type", 1);
            options.put("should_focus", true);
            options.put("focus_timestamp", now);
            return new Result(base.serviceId, base.dataSourcePkg, base.pageId,
                    root.toString(), base.fingerprint + "|vib=1|" + now,
                    base.ended, base.taxiStage, base.taxiEtaMin, base.taxiNear);
        } catch (Throwable t) {
            return base;
        }
    }

    private static String detailsFor(FocusData source, FocusData fallback, String title) {
        String s = source == null ? "" : TaobaoSeedlingData.joinDetails(title,
                source.subTitle, source.content, source.subContent,
                source.desc1, source.highlightContent, source.highlightTitle);
        if (s.isEmpty() && fallback != null) {
            s = TaobaoSeedlingData.joinDetails(title,
                    fallback.subTitle, fallback.content, fallback.subContent,
                    fallback.desc1, fallback.highlightContent, fallback.highlightTitle);
        }
        return s;
    }

    private static String islandStatus(FocusData data) {
        if (data == null) return "";
        if (!data.islandLeftText.isEmpty()) return data.islandLeftText;
        String text = TaobaoSeedlingData.firstNonEmpty(data.islandText, data.islandRightText);
        if (CLOCK.matcher(text).find() || text.contains("分钟")) return "";
        return text;
    }

    private static String mergedText(FocusData a, FocusData b) {
        StringBuilder sb = new StringBuilder();
        if (a != null) sb.append(TaobaoSeedlingData.allText(a));
        if (b != null) {
            if (sb.length() > 0) sb.append('|');
            sb.append(TaobaoSeedlingData.allText(b));
        }
        return sb.toString();
    }

    private static boolean hasFoodDeliverySignal(String text) {
        return text.contains("外卖") || text.contains("骑手") || text.contains("配送中")
                || text.contains("已接单") || text.contains("取餐") || text.contains("出餐")
                || text.contains("备餐") || text.contains("预计") && text.contains("送达")
                || text.contains("已送达");
    }

    private static boolean isExpressPickupSignal(String text) {
        return text.contains("取件码") || text.contains("快递柜") || text.contains("驿站")
                || text.contains("菜鸟") || text.contains("丰巢") || text.contains("代收点");
    }

    private static boolean isPickupCodeOnly(String text) {
        return text.contains("取件码") || text.contains("快递柜") || text.contains("驿站")
                || ((text.contains("取餐码") || text.contains("取单码")
                || text.contains("排队号") || text.contains("排队码")
                || text.contains("寄存柜"))
                && !text.contains("骑手")
                && !text.contains("配送中")
                && !text.contains("送达"));
    }

    private static boolean isBikeEnded(FocusData source, FocusData fallback, String text) {
        if (source != null && source.cancelled) return true;
        return text.contains("已还车") || text.contains("已关锁")
                || text.contains("骑行结束") || text.contains("已结束");
    }

    private static String extractDistanceText(String... texts) {
        if (texts == null) return "";
        for (String text : texts) {
            if (text == null || text.isEmpty()) continue;
            Matcher m = DISTANCE_PATTERN.matcher(text);
            if (m.find()) {
                String unit = m.group(2);
                if ("千米".equals(unit) || "km".equals(unit) || "KM".equals(unit)) {
                    unit = "公里";
                } else if ("m".equals(unit)) {
                    unit = "米";
                }
                return m.group(1) + unit;
            }
        }
        return "";
    }

    private static int parseDistanceMeters(String distText) {
        if (distText == null || distText.isEmpty()) return -1;
        Matcher m = DISTANCE_PATTERN.matcher(distText);
        if (!m.find()) return -1;
        try {
            double value = Double.parseDouble(m.group(1));
            String unit = m.group(2);
            if ("公里".equals(unit) || "千米".equals(unit) || "km".equals(unit) || "KM".equals(unit)) {
                return (int) Math.round(value * 1000.0);
            }
            return (int) Math.round(value);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static int extractEtaMin(String... texts) {
        if (texts == null) return -1;
        for (String text : texts) {
            if (text == null || text.isEmpty()) continue;
            Matcher m = ETA_MIN_PATTERN.matcher(text);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return -1;
    }

    static final class TaxiVibrateTracker {
        private boolean pickup1MinAlerted;
        private boolean arrivedAlerted;
        private boolean trip3MinAlerted;
        private boolean tripNearDestAlerted;

        void reset() {
            pickup1MinAlerted = false;
            arrivedAlerted = false;
            trip3MinAlerted = false;
            tripNearDestAlerted = false;
        }

        boolean shouldVibrate(String stage, int etaMin) {
            return shouldVibrate(stage, etaMin, false);
        }

        boolean shouldVibrate(String stage, int etaMin, boolean near) {
            if (stage == null || stage.isEmpty() || "calling".equals(stage) || "ended".equals(stage)) {
                reset();
                return false;
            }
            if ("approaching".equals(stage) && ((etaMin >= 0 && etaMin <= 1) || near) && !pickup1MinAlerted) {
                pickup1MinAlerted = true;
                return true;
            }
            if ("arrived".equals(stage) && !arrivedAlerted) {
                arrivedAlerted = true;
                return true;
            }
            if ("in_trip".equals(stage)) {
                boolean isNearDest = near || (etaMin >= 0 && etaMin <= 1);
                if (isNearDest && !tripNearDestAlerted) {
                    tripNearDestAlerted = true;
                    trip3MinAlerted = true;
                    return true;
                }
                if (etaMin >= 0 && etaMin <= 3 && !trip3MinAlerted) {
                    trip3MinAlerted = true;
                    return true;
                }
            }
            return false;
        }
    }

    private static String extractDuration(String text) {
        return extractMatch(DURATION, text);
    }

    private static String extractClockText(String text) {
        Matcher m = CLOCK.matcher(TaobaoSeedlingData.safe(text));
        return m.find() ? m.group(1) + ":" + m.group(2) : "";
    }

    private static String extractMatch(Pattern pattern, String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1).trim() : "";
    }

    static final class ServiceSpec {
        final String serviceId;
        final String primaryPkg;
        final String pageId;
        final int bgColorStart;
        final int bgColorEnd;

        ServiceSpec(String serviceId, String primaryPkg, String pageId,
                    int bgColorStart, int bgColorEnd) {
            this.serviceId = serviceId;
            this.primaryPkg = primaryPkg;
            this.pageId = pageId;
            this.bgColorStart = bgColorStart;
            this.bgColorEnd = bgColorEnd;
        }
    }

    static final class Result {
        final String serviceId;
        final String dataSourcePkg;
        final String pageId;
        final String json;
        final String fingerprint;
        final boolean ended;
        final String taxiStage;
        final int taxiEtaMin;
        final boolean taxiNear;

        Result(String serviceId, String dataSourcePkg, String pageId,
               String json, String fingerprint, boolean ended,
               String taxiStage, int taxiEtaMin) {
            this(serviceId, dataSourcePkg, pageId, json, fingerprint, ended,
                    taxiStage, taxiEtaMin, false);
        }

        Result(String serviceId, String dataSourcePkg, String pageId,
               String json, String fingerprint, boolean ended,
               String taxiStage, int taxiEtaMin, boolean taxiNear) {
            this.serviceId = serviceId;
            this.dataSourcePkg = dataSourcePkg;
            this.pageId = pageId;
            this.json = json;
            this.fingerprint = fingerprint;
            this.ended = ended;
            this.taxiStage = taxiStage == null ? "" : taxiStage;
            this.taxiEtaMin = taxiEtaMin;
            this.taxiNear = taxiNear;
        }
    }

    private static final class DeliveryParts {
        final String title, mainTitle, detail, capsuleLeft, capsuleRight;
        final boolean showCapsuleIcon, showProgress, ended, delivered;
        final int currentProgress;
        final Eta eta;

        DeliveryParts(String title, String mainTitle, String detail,
                      String capsuleLeft, String capsuleRight,
                      boolean showCapsuleIcon, boolean showProgress,
                      int currentProgress, boolean ended, boolean delivered, Eta eta) {
            this.title = title;
            this.mainTitle = mainTitle;
            this.detail = detail;
            this.capsuleLeft = capsuleLeft;
            this.capsuleRight = capsuleRight;
            this.showCapsuleIcon = showCapsuleIcon;
            this.showProgress = showProgress;
            this.currentProgress = currentProgress;
            this.ended = ended;
            this.delivered = delivered;
            this.eta = eta;
        }
    }

    private static final class TaxiParts {
        final String title, mainTitle, detail, capsuleLeft, capsuleRight, rawText, stage;
        final boolean showCapsuleIcon, showProgress, ended, near;
        final int step, percent, etaMin;

        TaxiParts(String title, String mainTitle, String detail,
                  String capsuleLeft, String capsuleRight,
                  boolean showCapsuleIcon, boolean showProgress,
                  int step, int percent, boolean ended, String rawText,
                  String stage, int etaMin, boolean near) {
            this.title = title;
            this.mainTitle = mainTitle;
            this.detail = detail;
            this.capsuleLeft = capsuleLeft;
            this.capsuleRight = capsuleRight;
            this.showCapsuleIcon = showCapsuleIcon;
            this.showProgress = showProgress;
            this.step = step;
            this.percent = percent;
            this.ended = ended;
            this.rawText = rawText;
            this.stage = stage == null ? "" : stage;
            this.etaMin = etaMin;
            this.near = near;
        }
    }
}
