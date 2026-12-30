package dev.ohealth.bridge.fluid;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import dev.ohealth.bridge.feed.FeedEnvelope;
import dev.ohealth.bridge.feed.FeedProtocolV1;

/**
 * Converts normalized {@link FeedEnvelope} payloads into OHealthBridge's existing
 * {@link HyperOsFocusParser.FocusData}, {@link AmapSceneData}, and HyperOS
 * {@code miui.focus.param} JSON inputs without touching any forwarding channel.
 *
 * <p>Pure Java 8 (zero Android imports).</p>
 */
final class ExternalFeedConverter {

    private static final String AMAP_PKG = OfficialLiteSeedlingData.PKG_AMAP;
    private static final String BAIDU_PKG = "com.baidu.BaiduMap";
    private static final Pattern TRANSIT_TIME_TEXT_PATTERN = Pattern.compile(
            "(?:分钟|小时|到达|[0-9]+\\s*分(?![钟]))");
    static final String DEFAULT_MAIN_PIC_KEY = "miui.focus.pic_ticker";
    static final String DEFAULT_PROGRESS_PIC_KEY = "miui.focus.pic_forward";
    static final String DEFAULT_PRODUCT_PIC_KEY = "memory_scene_focus_icon";

    private ExternalFeedConverter() {
    }

    static HyperOsFocusParser.FocusData toFocusData(FeedEnvelope env, Map<String, byte[]> assets) {
        HyperOsFocusParser.FocusData f = new HyperOsFocusParser.FocusData();
        if (env == null) {
            return f;
        }
        JSONObject p = env.payload;
        f.cancelled = FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state);
        f.scene = FeedEnvelope.optStr(p, "scene", "");
        f.business = FeedEnvelope.optStr(p, "business", "");
        f.brandName = FeedEnvelope.optStr(p, "brandName", "");
        f.title = FeedEnvelope.optStr(p, "title", "");
        f.subTitle = FeedEnvelope.optStr(p, "subTitle", "");
        f.content = FeedEnvelope.optStr(p, "content", "");
        f.subContent = FeedEnvelope.optStr(p, "subContent", "");
        f.desc1 = FeedEnvelope.optStr(p, "desc1", "");
        f.highlightTitle = FeedEnvelope.optStr(p, "highlightTitle", "");
        f.highlightContent = FeedEnvelope.optStr(p, "highlightContent", "");
        f.islandLeftText = FeedEnvelope.optStr(p, "islandLeft", "");
        f.islandRightText = FeedEnvelope.optStr(p, "islandRight", "");
        f.islandText = FeedEnvelope.optStr(p, "islandShort", "");
        f.progress = p.optInt("progress", -1);
        f.progressPoints = p.optInt("progressPoints", 0);
        f.progressColor = p.optInt("progressColorArgb", 0);
        f.islandTimeoutSec = p.optInt("islandTimeoutSec", 0);

        if (f.title.isEmpty()) {
            f.title = FeedEnvelope.optStr(p, "mainTitle", "");
        }
        if (f.subTitle.isEmpty()) {
            f.subTitle = FeedEnvelope.optStr(p, "roadName", "");
        }
        if (FeedProtocolV1.TPL_FOCUS_ACCESS_CODE.equals(env.templateType)) {
            String code = FeedEnvelope.optStr(p, "code", "");
            if (f.highlightTitle.isEmpty() && !code.isEmpty()) {
                f.highlightTitle = code;
            }
            String store = FeedEnvelope.optStr(p, "storeOrStation", "");
            if (f.brandName.isEmpty() && !store.isEmpty()) {
                f.brandName = store;
            }
        } else if (FeedProtocolV1.TPL_FOCUS_TRAVEL.equals(env.templateType)) {
            String tripNo = FeedEnvelope.optStr(p, "tripNo", "");
            String gate = FeedEnvelope.optStr(p, "gate", "");
            String seat = FeedEnvelope.optStr(p, "seat", "");
            if (!tripNo.isEmpty() && !f.title.contains(tripNo)) {
                f.title = f.title.isEmpty() ? tripNo : (tripNo + " " + f.title);
            }
            if (!gate.isEmpty() && !f.content.contains(gate) && !f.title.contains(gate)) {
                f.content = f.content.isEmpty() ? gate : (f.content + " · " + gate);
            }
            if (!seat.isEmpty() && !f.content.contains(seat) && !f.title.contains(seat)) {
                f.content = f.content.isEmpty() ? seat : (f.content + " · " + seat);
            }
        }

        if (assets != null && !assets.isEmpty()) {
            byte[] main = assets.get(FeedProtocolV1.ASSET_MAIN_ICON);
            if (main == null || main.length == 0) {
                main = assets.get(FeedProtocolV1.ASSET_TURN_ICON);
            }
            if (main != null && main.length > 0) {
                f.mainIconPng = main;
            }
            byte[] prog = assets.get(FeedProtocolV1.ASSET_PROGRESS_ICON);
            if (prog != null && prog.length > 0) {
                f.progressIconPng = prog;
            }
            byte[] prod = assets.get(FeedProtocolV1.ASSET_PRODUCT_IMAGE);
            if (prod != null && prod.length > 0) {
                f.productRawPng = prod;
            }
        }
        return f;
    }

    static AmapSceneData toAmapSceneData(FeedEnvelope env, Map<String, byte[]> assets) {
        if (env == null) {
            return null;
        }
        JSONObject p = env.payload;
        int type = resolveAmapSceneType(env);
        if (FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)) {
            AmapSceneData ended = AmapSceneData.end(type);
            if (p != null && p.optBoolean("arrived", false)) {
                JSONObject d = new JSONObject();
                try {
                    d.put("arrived", true);
                } catch (Throwable ignored) {
                }
                ended = ended.withDetails(d);
            }
            return ended;
        }
        String title = FeedEnvelope.optStr(p, "title", "");
        if (title.isEmpty()) {
            title = FeedEnvelope.optStr(p, "mainTitle", "");
        }
        if (title.isEmpty()) {
            String distText = FeedEnvelope.optStr(p, "distanceText", "");
            String distUnit = FeedEnvelope.optStr(p, "distanceUnit", "");
            String op = FeedEnvelope.optStr(p, "operation", "");
            String distCombined = distText.isEmpty() ? "" : (distText + distUnit);
            if (!distCombined.isEmpty() && !op.isEmpty()) {
                title = op.contains(distCombined)
                        ? op
                        : (distCombined + (op.startsWith("后") ? "" : "后") + op);
            } else {
                title = !distCombined.isEmpty() ? distCombined : op;
            }
        }
        int stepMeters = p.optInt("stepMeters", -1);
        if ((type == AmapSceneSource.WALK || type == AmapSceneSource.RIDE)
                && stepMeters > 0 && stepMeters < 100000
                && !title.isEmpty() && !title.matches(".*[0-9].*")
                && !FluidTemplateRouter.turnLabel(title).isEmpty()) {
            title = stepMeters + "米后" + title;
        }
        String body = FeedEnvelope.optStr(p, "subTitle", "");
        if (body.isEmpty()) {
            body = FeedEnvelope.optStr(p, "roadName", "");
        }
        if (isAmapTaxi(env)) {
            if (body.isEmpty()) {
                body = FeedEnvelope.optStr(p, "content", "");
            }
            String des = FeedEnvelope.optStr(p, "desc1", "");
            if (!des.isEmpty() && !body.contains(des)) {
                body = body.isEmpty() ? des : (body + " · " + des);
            }
        }
        // Keep step turn distance (distanceMeters) strictly separate from total route remaining distance.
        int meters = p.optInt("remainMeters", -1);
        int seconds = p.optInt("remainSeconds", -1);
        int percent = p.optInt("progress", -1);
        String transitNodes = FeedEnvelope.optStr(p, "transitNodes", "");
        int transitIndex = p.optInt("transitIndex", -1);
        byte[] arrow = assets == null ? null : assets.get(FeedProtocolV1.ASSET_TURN_ICON);
        if (type == AmapSceneSource.TRANSIT) {
            boolean offRoute = p.optBoolean("offRoute", false);
            String nextStation = FeedEnvelope.optStr(p, "nextStation", "");
            String transitLine = FeedEnvelope.optStr(p, "transitLine", "");
            if (!nextStation.isEmpty()) {
                title = applyTransitNextStationTitle(
                        title, transitLine, transitNodes, transitIndex, nextStation, offRoute);
            }
            if (!offRoute && seconds > 0 && !hasTransitTimeText(body)) {
                String remainText = formatTransitRemainMinutes(seconds);
                body = body.isEmpty() ? remainText : (body + " · " + remainText);
            }
        }

        JSONObject details = new JSONObject();
        try {
            details.put("source", FeedProtocolV1.CH_AMAP_HOOK.equals(env.sourceChannel) ? "wearable" : "oppo");
            String rawIcon = FeedEnvelope.optStr(p, "icon", "");
            if (!rawIcon.isEmpty()) {
                String normIcon = AmapMessageParser.navigationIcon(rawIcon);
                if (!normIcon.isEmpty()) {
                    details.put("icon", normIcon);
                }
            }
            if (stepMeters >= 0) {
                details.put("stepMeters", stepMeters);
            }
            if (p.has("gpsSignalStatus") && !p.isNull("gpsSignalStatus")) {
                details.put("gpsSignalStatus", p.optInt("gpsSignalStatus", -1));
            }
            if (p.has("isOverview") && !p.isNull("isOverview")) {
                details.put("isOverview", p.optBoolean("isOverview", false));
            }
            if (p.optBoolean("unknownFootMode", false)) {
                details.put("unknownFootMode", true);
            }
            int remainStations = p.optInt("remainStations", -1);
            if (remainStations >= 0) {
                details.put("remainStations", remainStations);
            }
            if (p.has("trafficLightStatus") && !p.isNull("trafficLightStatus")) {
                details.put("trafficLightStatus", firstInt(p.opt("trafficLightStatus"), 0));
            }
            if (p.has("trafficLightDirection") && !p.isNull("trafficLightDirection")) {
                details.put("trafficLightDirection", firstInt(p.opt("trafficLightDirection"), 0));
            }
            if (p.has("trafficLightRemainSeconds") && !p.isNull("trafficLightRemainSeconds")) {
                details.put("trafficLightRemainSeconds", firstInt(p.opt("trafficLightRemainSeconds"), -1));
            }
            int dirCount = p.optInt("directionCount", 0);
            if (dirCount > 0) {
                details.put("directionCount", Math.min(dirCount, 32));
            }
            if (p.has("iconType") && !p.isNull("iconType")) {
                int iconType = p.optInt("iconType", -1);
                if (iconType >= 0 && iconType < 1000) {
                    details.put("iconType", iconType);
                }
            }
            if (p.optBoolean("isLaneInfo", false)) {
                details.put("isLaneInfo", true);
            }
            if (p.optBoolean("arrived", false)) {
                details.put("arrived", true);
            }
        } catch (Throwable ignored) {
        }
        return new AmapSceneData(type, false, title, body, meters, seconds, percent,
                arrow, transitNodes, transitIndex, details);
    }

    static int resolveAmapSceneType(FeedEnvelope env) {
        if (env == null) {
            return AmapSceneSource.DRIVE;
        }
        String navMode = FeedEnvelope.optStr(env.payload, "navMode", "");
        String scene = FeedEnvelope.optStr(env.payload, "scene", "");
        if ("walk".equalsIgnoreCase(navMode)) {
            return AmapSceneSource.WALK;
        }
        if ("ride".equalsIgnoreCase(navMode)) {
            return AmapSceneSource.RIDE;
        }
        if ("transit".equalsIgnoreCase(navMode)
                || FeedProtocolV1.TPL_NAVI_TRANSIT.equals(env.templateType)) {
            return AmapSceneSource.TRANSIT;
        }
        if ("taxi".equalsIgnoreCase(navMode)
                || "carHailing".equalsIgnoreCase(scene)
                || "536879321".equals(env.serviceIdHint)
                || "536877203".equals(FeedEnvelope.optStr(env.payload, "serviceId", ""))) {
            return AmapSceneSource.TAXI;
        }
        return AmapSceneSource.DRIVE;
    }

    static boolean isAmapTaxi(FeedEnvelope env) {
        if (env == null) {
            return false;
        }
        String navMode = FeedEnvelope.optStr(env.payload, "navMode", "");
        String scene = FeedEnvelope.optStr(env.payload, "scene", "");
        String sid = FeedEnvelope.optStr(env.payload, "serviceId", "");
        return "taxi".equalsIgnoreCase(navMode)
                || "carHailing".equalsIgnoreCase(scene)
                || "536879321".equals(env.serviceIdHint)
                || "202".equals(sid)
                || "536877203".equals(sid);
    }

    static boolean isAmapDirectScene(FeedEnvelope env) {
        return env != null
                && AMAP_PKG.equals(env.effectivePkg)
                && !FeedProtocolV1.isCh6Channel(env.sourceChannel);
    }

    static boolean isCruiseTraffic(FeedEnvelope env) {
        return env != null
                && "cruise_traffic".equalsIgnoreCase(FeedEnvelope.optStr(env.payload, "navMode", ""));
    }

    static boolean isAmapNavScene(FeedEnvelope env) {
        return isAmapDirectScene(env) && !isCruiseTraffic(env) && !isAmapTaxi(env);
    }

    static boolean hasTransitTimeText(String text) {
        return text != null && !text.isEmpty() && TRANSIT_TIME_TEXT_PATTERN.matcher(text).find();
    }

    static String formatTransitRemainMinutes(int seconds) {
        if (seconds <= 0) {
            return "";
        }
        long min = (seconds + 59L) / 60L;
        if (min >= 60L) {
            long hours = min / 60L;
            long remMin = min % 60L;
            return remMin == 0L ? ("剩余" + hours + "小时") : ("剩余" + hours + "小时" + remMin + "分钟");
        }
        return "剩余" + min + "分钟";
    }

    static String applyTransitNextStationTitle(String title, String transitLine,
                                               String transitNodes, int transitIndex,
                                               String nextStation, boolean offRoute) {
        String safeTitle = title == null ? "" : title.trim();
        if (offRoute || nextStation == null || nextStation.trim().isEmpty()
                || !AmapTransitPhase.isRiding(transitNodes, transitIndex)) {
            return safeTitle;
        }
        String station = nextStation.trim()
                .replaceFirst("^(?:下一站|即将到达|即将到站)[：:\\s·\\-]*", "").trim();
        if (station.isEmpty() || safeTitle.contains(station)) {
            return safeTitle;
        }
        String action = (safeTitle.contains("即将到") || safeTitle.contains("准备下车"))
                ? ("即将到达 " + station)
                : ("下一站 " + station);
        String linePart = transitLine == null ? "" : transitLine.trim();
        if (linePart.isEmpty()) {
            int sep = safeTitle.indexOf(" · ");
            if (sep > 0) {
                String prefix = safeTitle.substring(0, sep).trim();
                if (prefix.contains("号线") || prefix.contains("路") || prefix.contains("地铁")
                        || prefix.contains("公交") || prefix.contains("快线") || prefix.contains("线")) {
                    linePart = prefix;
                }
            }
        }
        return linePart.isEmpty() ? action : (linePart + " · " + action);
    }

    static int stableNotificationId(FeedEnvelope env) {
        if (env == null) {
            return 0;
        }
        if (env.dedupHint.notificationId != 0) {
            return env.dedupHint.notificationId;
        }
        return 0x30000000 | (env.sessionKey.hashCode() & 0x0fffffff);
    }

    static long monotonicPostTime(FeedEnvelope env, long prevPostTime, long nowMs) {
        long candidate = env == null ? nowMs : Math.max(env.lifecycle.updatedAtMs, env.lifecycle.postTimeMs);
        if (candidate <= 0L) {
            candidate = nowMs;
        }
        if (prevPostTime > 0L && candidate < prevPostTime) {
            return prevPostTime;
        }
        return candidate;
    }

    static int extractTrafficLightRemainSeconds(FeedEnvelope env, long nowMs) {
        if (env == null) {
            return -1;
        }
        JSONObject p = env.payload;
        int remainSec = firstInt(p.opt("trafficLightRemainSeconds"), -1);
        if (remainSec < 0) {
            long ts = firstLong(p.opt("countDownTimestamp"), -1L);
            if (ts > nowMs) {
                remainSec = (int) Math.min(999L, (ts - nowMs) / 1000L);
            }
        }
        return remainSec;
    }

    /**
     * Converts a CH2 {@code cruise_traffic} envelope into {@code [title, body]} for card display.
     */
    static String[] formatCruiseTrafficText(FeedEnvelope env, long nowMs) {
        if (env == null) {
            return new String[]{"巡航红绿灯", "高德巡航红绿灯"};
        }
        JSONObject p = env.payload;
        int statusCode = firstInt(p.opt("trafficLightStatus"), 0);
        int remainSec = extractTrafficLightRemainSeconds(env, nowMs);
        String colorLabel;
        if (statusCode == 1) {
            colorLabel = "红灯";
        } else if (statusCode == 2) {
            colorLabel = "绿灯";
        } else if (statusCode == 3) {
            colorLabel = "黄灯";
        } else {
            colorLabel = "信号灯";
        }
        String title = remainSec >= 0
                ? ("前方" + colorLabel + " " + remainSec + "秒")
                : ("前方" + colorLabel);
        String body = FeedEnvelope.optStr(p, "subTitle", "");
        if (body.isEmpty()) {
            body = "高德巡航红绿灯";
        }
        return new String[]{title, body};
    }

    /**
     * Builds the {@code miui.focus.param} JSON string for a synthetic {@code StatusBarNotification}.
     * Prefers verbatim {@code payload.rawFocusParam} when valid JSON, otherwise synthesizes a
     * standard HyperOS {@code param_v2} envelope from the normalized Feed v1 payload.
     */
    static String buildFocusParamJson(FeedEnvelope env, boolean hasMainAsset,
                                      boolean hasProgressAsset, long nowMs) {
        if (env == null) {
            return "";
        }
        String raw = FeedEnvelope.optStr(env.payload, "rawFocusParam", "");
        if (!raw.isEmpty() && raw.trim().startsWith("{")) {
            try {
                new JSONObject(raw);
                return raw;
            } catch (Throwable ignored) {
                // Fall back to synthesized param_v2 JSON.
            }
        }
        JSONObject p = env.payload;
        try {
            JSONObject root = new JSONObject();
            JSONObject v2 = new JSONObject();
            String scene = FeedEnvelope.optStr(p, "scene", "");
            String business = FeedEnvelope.optStr(p, "business", "");
            String brandName = FeedEnvelope.optStr(p, "brandName", "");
            String title = FeedEnvelope.optStr(p, "title", "");
            if (title.isEmpty()) {
                title = FeedEnvelope.optStr(p, "mainTitle", "");
            }
            String subTitle = FeedEnvelope.optStr(p, "subTitle", "");
            if (subTitle.isEmpty()) {
                subTitle = FeedEnvelope.optStr(p, "roadName", "");
            }
            String content = FeedEnvelope.optStr(p, "content", "");
            String subContent = FeedEnvelope.optStr(p, "subContent", "");
            String desc1 = FeedEnvelope.optStr(p, "desc1", "");
            String highlightTitle = FeedEnvelope.optStr(p, "highlightTitle", "");
            String highlightContent = FeedEnvelope.optStr(p, "highlightContent", "");
            String islandLeft = FeedEnvelope.optStr(p, "islandLeft", "");
            String islandRight = FeedEnvelope.optStr(p, "islandRight", "");
            String islandShort = FeedEnvelope.optStr(p, "islandShort", "");
            String islandPicKey = FeedEnvelope.optStr(p, "islandPicKey", "");
            int progress = p.optInt("progress", -1);
            int progressPoints = p.optInt("progressPoints", 0);
            String progressColorHex = FeedEnvelope.optStr(p, "progressColorHex", "");
            int progressColorArgb = p.optInt("progressColorArgb", 0);
            int islandTimeoutSec = p.optInt("islandTimeoutSec", 0);

            if (FeedProtocolV1.TPL_FOCUS_TRAVEL.equals(env.templateType)) {
                String tripNo = FeedEnvelope.optStr(p, "tripNo", "");
                String gate = FeedEnvelope.optStr(p, "gate", "");
                String seat = FeedEnvelope.optStr(p, "seat", "");
                if (!tripNo.isEmpty() && !title.contains(tripNo)) {
                    title = title.isEmpty() ? tripNo : (tripNo + " " + title);
                }
                if (!gate.isEmpty() && !content.contains(gate) && !title.contains(gate)) {
                    content = content.isEmpty() ? gate : (content + " · " + gate);
                }
                if (!seat.isEmpty() && !content.contains(seat) && !title.contains(seat)) {
                    content = content.isEmpty() ? seat : (content + " · " + seat);
                }
            } else if (FeedProtocolV1.TPL_FOCUS_ACCESS_CODE.equals(env.templateType)) {
                String code = FeedEnvelope.optStr(p, "code", "");
                if (highlightTitle.isEmpty() && !code.isEmpty()) {
                    highlightTitle = code;
                }
                String store = FeedEnvelope.optStr(p, "storeOrStation", "");
                if (brandName.isEmpty() && !store.isEmpty()) {
                    brandName = store;
                }
            } else if (isCruiseTraffic(env)) {
                String[] parts = formatCruiseTrafficText(env, nowMs);
                title = parts[0];
                content = parts[1];
                if (islandShort.isEmpty()) {
                    islandShort = parts[0];
                }
            }

            if (!scene.isEmpty()) {
                root.put("scene", scene);
                v2.put("scene", scene);
            }
            if (!business.isEmpty()) {
                v2.put("business", business);
            }
            if (FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                    || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)) {
                root.put("cancel", true);
                v2.put("cancel", true);
            }

            JSONObject baseInfo = new JSONObject();
            putIfNotEmpty(baseInfo, "title", title);
            putIfNotEmpty(baseInfo, "subTitle", subTitle);
            putIfNotEmpty(baseInfo, "content", content);
            putIfNotEmpty(baseInfo, "subContent", subContent);
            putIfNotEmpty(baseInfo, "shopName", brandName);
            if (baseInfo.length() > 0) {
                v2.put("baseInfo", baseInfo);
            }

            putIfNotEmpty(v2, "desc1", desc1);

            if (!highlightTitle.isEmpty() || !highlightContent.isEmpty()) {
                JSONObject hl = new JSONObject();
                putIfNotEmpty(hl, "title", highlightTitle);
                putIfNotEmpty(hl, "content", highlightContent);
                v2.put("highlightInfo", hl);
            }

            if (progress >= 0) {
                JSONObject mp = new JSONObject();
                mp.put("progress", Math.min(100, progress));
                if (progressPoints > 0) {
                    mp.put("points", progressPoints);
                }
                if (!progressColorHex.isEmpty()) {
                    mp.put("color", progressColorHex);
                } else if (progressColorArgb != 0) {
                    mp.put("color", String.format(Locale.ROOT, "#%08X", progressColorArgb));
                }
                if (hasProgressAsset) {
                    mp.put("picForward", DEFAULT_PROGRESS_PIC_KEY);
                }
                v2.put("multiProgressInfo", mp);
            }

            if (hasMainAsset) {
                JSONObject picInfo = new JSONObject();
                picInfo.put("pic", DEFAULT_MAIN_PIC_KEY);
                v2.put("picInfo", picInfo);
            }

            if (islandTimeoutSec > 0 || !islandLeft.isEmpty() || !islandRight.isEmpty() || !islandPicKey.isEmpty()) {
                JSONObject island = new JSONObject();
                if (islandTimeoutSec > 0) {
                    island.put("islandTimeout", islandTimeoutSec);
                }
                JSONObject big = new JSONObject();
                if (!islandLeft.isEmpty()) {
                    JSONObject left = new JSONObject();
                    JSONObject ti = new JSONObject();
                    ti.put("title", islandLeft);
                    left.put("textInfo", ti);
                    big.put("imageTextInfoLeft", left);
                }
                if (!islandRight.isEmpty()) {
                    JSONObject right = new JSONObject();
                    JSONObject ti = new JSONObject();
                    ti.put("title", islandRight);
                    right.put("textInfo", ti);
                    big.put("imageTextInfoRight", right);
                }
                if (big.length() > 0) {
                    island.put("bigIslandArea", big);
                }
                if (!islandPicKey.isEmpty()) {
                    JSONObject small = new JSONObject();
                    JSONObject spi = new JSONObject();
                    spi.put("pic", islandPicKey);
                    small.put("picInfo", spi);
                    island.put("smallIslandArea", small);
                }
                v2.put("param_island", island);
            }

            putIfNotEmpty(v2, "ticker", islandShort);
            root.put("param_v2", v2);
            return root.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * Extracts {@code [mainPicKey, progressPicKey]} from {@code focusParamJson} following
     * {@code HyperOsFocusParser.parsePayload} priority order.
     */
    static String[] extractReferencedPicKeys(String focusParamJson, String effectivePkg) {
        if (focusParamJson == null || focusParamJson.trim().isEmpty()) {
            return new String[]{"", ""};
        }
        try {
            JSONObject root = new JSONObject(focusParamJson);
            JSONObject v2 = root.optJSONObject("param_v2");
            JSONObject src = v2 != null ? v2 : root;

            String scene = firstNonEmpty(optStr(root, "scene"), optStr(src, "scene"));
            String business = firstNonEmpty(optStr(src, "business"), optStr(root, "business"));
            boolean isVerifyCode = "verifyCode".equalsIgnoreCase(scene)
                    || "verificationCode".equalsIgnoreCase(business)
                    || "verify_code".equalsIgnoreCase(business);
            boolean isMapPkg = BAIDU_PKG.equals(effectivePkg) || AMAP_PKG.equals(effectivePkg);

            String progressPicKey = "";
            JSONObject multiProg = src.optJSONObject("multiProgressInfo");
            if (multiProg != null) {
                progressPicKey = firstNonEmpty(optStr(multiProg, "picForward"), optStr(multiProg, "picMiddle"));
            }
            JSONObject prog = src.optJSONObject("progressInfo");
            if (prog != null && progressPicKey.isEmpty()) {
                progressPicKey = firstNonEmpty(optStr(prog, "picForward"), optStr(prog, "picEnd"));
            }

            String islandPicKey = "";
            JSONObject island = src.optJSONObject("param_island");
            if (island == null && v2 != null) {
                island = root.optJSONObject("param_island");
            }
            if (island != null) {
                JSONObject big = island.optJSONObject("bigIslandArea");
                if (big != null) {
                    JSONObject left = big.optJSONObject("imageTextInfoLeft");
                    JSONObject pi = left == null ? null : left.optJSONObject("picInfo");
                    if (pi != null) {
                        islandPicKey = firstNonEmpty(optStr(pi, "pic"), optStr(pi, "picDark"), optStr(pi, "picLight"));
                    }
                }
                if (islandPicKey.isEmpty()) {
                    JSONObject small = island.optJSONObject("smallIslandArea");
                    if (small != null) {
                        JSONObject spi = small.optJSONObject("picInfo");
                        if (spi != null) {
                            islandPicKey = firstNonEmpty(optStr(spi, "pic"), optStr(spi, "picDark"), optStr(spi, "picLight"));
                        }
                        if (islandPicKey.isEmpty()) {
                            JSONObject cpi = small.optJSONObject("combinePicInfo");
                            JSONObject inner = cpi == null ? null : cpi.optJSONObject("picInfo");
                            if (inner != null) {
                                islandPicKey = firstNonEmpty(optStr(inner, "pic"), optStr(inner, "picDark"));
                            }
                        }
                        if (islandPicKey.isEmpty()) {
                            islandPicKey = firstNonEmpty(optStr(small, "pic"), optStr(small, "picDark"), optStr(small, "picLight"));
                        }
                    }
                }
            }

            String mainPicKey = "";
            if ((isMapPkg || isVerifyCode) && !islandPicKey.isEmpty()) {
                mainPicKey = islandPicKey;
            }
            if (mainPicKey.isEmpty()) {
                JSONObject picInfo = src.optJSONObject("picInfo");
                if (picInfo != null) {
                    mainPicKey = firstNonEmpty(optStr(picInfo, "pic"), optStr(picInfo, "picDark"), optStr(picInfo, "picLight"));
                }
            }
            JSONObject hl = src.optJSONObject("highlightInfo");
            if (mainPicKey.isEmpty() && hl != null) {
                mainPicKey = optStr(hl, "picFunction");
            }
            JSONObject chatInfo = src.optJSONObject("chatInfo");
            if (mainPicKey.isEmpty() && chatInfo != null) {
                mainPicKey = optStr(chatInfo, "picProfile");
            }
            JSONObject coverInfo = src.optJSONObject("coverInfo");
            if (mainPicKey.isEmpty() && coverInfo != null) {
                mainPicKey = optStr(coverInfo, "picCover");
            }
            JSONObject iconTextInfo = src.optJSONObject("iconTextInfo");
            if (mainPicKey.isEmpty() && iconTextInfo != null) {
                JSONObject animIconInfo = iconTextInfo.optJSONObject("animIconInfo");
                if (animIconInfo != null) {
                    mainPicKey = optStr(animIconInfo, "src");
                }
            }
            if (mainPicKey.isEmpty()) {
                mainPicKey = firstNonEmpty(islandPicKey, optStr(src, "tickerPic"),
                        optStr(src, "pic"), optStr(root, "pic"));
            }
            return new String[]{mainPicKey, progressPicKey};
        } catch (Throwable ignored) {
            return new String[]{"", ""};
        }
    }

    private static void putIfNotEmpty(JSONObject obj, String key, String value) {
        if (obj == null || key == null || value == null || value.isEmpty()) {
            return;
        }
        try {
            obj.put(key, value);
        } catch (Throwable ignored) {
        }
    }

    private static String optStr(JSONObject obj, String key) {
        return FeedEnvelope.optStr(obj, key, "");
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) {
            return "";
        }
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }

    private static int firstInt(Object raw, int fallback) {
        if (raw == null || raw == JSONObject.NULL) {
            return fallback;
        }
        if (raw instanceof JSONArray) {
            JSONArray arr = (JSONArray) raw;
            return arr.length() > 0 ? firstInt(arr.opt(0), fallback) : fallback;
        }
        if (raw instanceof Number) {
            return ((Number) raw).intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static long firstLong(Object raw, long fallback) {
        if (raw == null || raw == JSONObject.NULL) {
            return fallback;
        }
        if (raw instanceof JSONArray) {
            JSONArray arr = (JSONArray) raw;
            return arr.length() > 0 ? firstLong(arr.opt(0), fallback) : fallback;
        }
        if (raw instanceof Number) {
            return ((Number) raw).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(raw).trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
