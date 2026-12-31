package dev.ohealth.bridge.fluid;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import static dev.ohealth.bridge.fluid.AmapSceneSource.*;

/** 将高德的消息与 OPPO 格式化结果收敛为出行事件。这里只处理已知业务字段。 */
final class AmapMessageParser {
    private static final String[] NEXT_STATION_KEYS = {
            "nextStation", "nextStationName", "nextStopName", "nextStop",
            "targetStation", "next_station", "next_stop_name"
    };

    private AmapMessageParser() {}

    /** type=0 仅用于没有业务号的回调，必须能从内容明确识别场景。 */
    static AmapSceneData parse(int type, String raw, JSONObject prepared) {
        if (raw != null && raw.length() > MAX_PAYLOAD) return null;
        try {
            JSONObject root = object(raw);
            if (root == null) root = prepared;
            if (root == null) return null;
            JSONObject message = object(root.opt("message"));
            if (message == null) message = root;
            JSONObject event = object(root.opt("eventBody"));
            JSONObject entity = object((prepared == null ? root : prepared).opt("intentEntity"));
            if (entity == null) entity = object(message.opt("intentEntity"));
            if (event != null) message = event;
            boolean unknownFootMode = false;
            if (type == 0) {
                type = root.optInt("bizType", 0);
                if (type == 0 && message.has("cardData")) type = TRANSIT;
                if (type == 0 && "ridehailing".equals(root.optString("serviceType"))) type = TAXI;
                if (type == 0 && entity != null && (entity.has("operation") || entity.has("distance")
                        || "NotifyDrivingNavigationStatus".equals(entity.optString("entityName")))) type = DRIVE;
                if (type == 0 && (message.has("first_desc") || message.has("second_desc")
                        || (event != null && "navigation".equals(root.optString("serviceType"))))) {
                    unknownFootMode = !message.has("route_type");
                    type = message.optInt("route_type", 0) == 1 ? RIDE : WALK;
                }
            }
            JSONObject info = new JSONObject();
            if (unknownFootMode) info.put("unknownFootMode", true);
            info.put("source", prepared != null || event != null || entity != null ? "oppo" : "wearable");
            if (type == WALK || type == RIDE) {
                // 输入 status=3 是开始，格式化后的 eventBody.status=3 却是结束。
                boolean arrived = flag(message, "isArrived");
                int status = message.optInt("status", -1);
                if (arrived || (event != null ? status == 3 || root.optInt("eventType", -1) == 2
                        : status == 0)) {
                    info.put("arrived", arrived);
                    return AmapSceneData.end(type).withDetails(info);
                }
                String title = text(message, "first_desc");
                String body = text(message, "second_desc");
                int step = message.optInt("remain_length", -1);
                if (title.isEmpty()) {
                    title = body;
                    body = "";
                }
                if (title.isEmpty()) return null;
                if (step > 0 && step < 100000 && !title.matches(".*[0-9].*")
                        && !FluidTemplateRouter.turnLabel(title).isEmpty()) title = step + "米后" + title;
                String icon = text(message, "icon");
                if (!icon.isEmpty()) info.put("icon", navigationIcon(icon));
                if (step >= 0) info.put("stepMeters", step);
                if (message.has("gpsSignalStatus")) info.put("gpsSignalStatus", message.optInt("gpsSignalStatus", -1));
                if (message.has("isOverview")) info.put("isOverview", flag(message, "isOverview"));
                return navigation(type, title, body, message, info);
            }
            if (type == TRANSIT) {
                JSONObject card = object(message.opt("cardData"));
                if (card == null) {
                    JSONObject inner = object(message.opt("data"));
                    if (inner != null) card = object(inner.opt("cardData"));
                }
                if (card == null) return AmapSceneData.fromPayload(type, message.toString());
                if (flag(card, "userStop") || flag(card, "arrived")) {
                    return AmapSceneData.end(type).withDetails(info.put("arrived", flag(card, "arrived")));
                }
                JSONObject location = object(card.opt("location"));
                Object rawStops = location == null ? null : location.opt("remainStations");
                String line = text(card, "mainText");
                String instruction = text(card, "title");
                String station = text(card, "subText");
                String detail = text(card, "remainMessage");
                if (line.isEmpty() || instruction.isEmpty()) return null;
                AmapSceneData parsed = AmapSceneData.fromPayload(type,
                        new JSONObject().put("cardData", card).toString());
                if (parsed == null) return null;
                if (parsed.details != null && parsed.details.has("transitColors")) {
                    String colors = parsed.details.optString("transitColors", "");
                    if (!colors.isEmpty() && colors.length() <= 256) {
                        info.put("transitColors", colors);
                    }
                }
                int stops = AmapTransitPhase.ridingRemainingStations(
                        parsed.transitNodes, parsed.transitIndex, rawStops);
                boolean riding = AmapTransitPhase.isRiding(parsed.transitNodes, parsed.transitIndex);
                if (!riding) detail = AmapTransitPhase.stripStopCount(detail);
                if (stops >= 0) {
                    info.put("remainStations", stops);
                    if (detail.isEmpty()) detail = "剩" + stops + "站";
                }
                boolean offRoute = flag(card, "offRoute");
                if (offRoute) detail = join("已偏航", text(card, "tip"));
                String title = join(line, instruction);
                String stationPart = station;
                String rawDetail = parsed.body.isEmpty() || offRoute ? detail : parsed.body;
                if (riding && !offRoute) {
                    String nextStation = "";
                    JSONObject[] nsSources = {card, location, message, root};
                    for (JSONObject nsSrc : nsSources) {
                        if (nsSrc == null) continue;
                        String cand = text(nsSrc, NEXT_STATION_KEYS);
                        if (!cand.isEmpty()) {
                            nextStation = cand;
                            break;
                        }
                    }
                    String subTextStation = AmapTransitPhase.extractStationFromSubText(station);
                    if (nextStation.isEmpty() && !subTextStation.isEmpty()) {
                        nextStation = subTextStation;
                    }
                    if (nextStation.isEmpty()) {
                        nextStation = AmapTransitPhase.extractNextStationFromText(instruction);
                    }
                    if (nextStation.isEmpty()) {
                        JSONArray subtitles = card.optJSONArray("subTitleItems");
                        if (subtitles != null) {
                            for (int i = 0; i < subtitles.length(); i++) {
                                JSONObject item = subtitles.optJSONObject(i);
                                if (item == null) continue;
                                String cand = AmapTransitPhase.extractNextStationFromText(text(item, "text"));
                                if (!cand.isEmpty()) {
                                    nextStation = cand;
                                    break;
                                }
                            }
                        }
                    }
                    if (nextStation.isEmpty()) {
                        nextStation = AmapTransitPhase.extractNextStationFromText(detail);
                    }
                    if (nextStation.isEmpty()) {
                        nextStation = AmapTransitPhase.extractNextStationFromText(text(card, "tip"));
                    }
                    if (!nextStation.isEmpty()) {
                        String lineHint = line.isEmpty()
                                ? AmapTransitPhase.currentStage(parsed.transitNodes, parsed.transitIndex) : line;
                        String promoted = AmapTransitPhase.applyNextStationTitle(
                                title, lineHint, instruction, nextStation, true, false);
                        if (!promoted.isEmpty() && promoted.contains(nextStation)) {
                            title = promoted;
                            if (station.equals(nextStation)
                                    || (!subTextStation.isEmpty() && subTextStation.equals(nextStation))
                                    || (!stationPart.isEmpty() && title.contains(stationPart))) {
                                stationPart = "";
                            }
                            rawDetail = AmapTransitPhase.stripRedundantNextStation(rawDetail, nextStation);
                            if (rawDetail.isEmpty() && stops >= 0) rawDetail = "剩" + stops + "站";
                        }
                    }
                }
                String body = join(stationPart, rawDetail);
                return new AmapSceneData(type, false, title, body, -1, parsed.seconds, -1,
                        null, parsed.transitNodes, parsed.transitIndex, info);
            }
            if (AmapSceneData.isTaxi(type)) {
                JSONObject params = object(message.opt("param"));
                if (params == null) params = message;
                if (event != null && root.optInt("eventType", -1) == 2) return AmapSceneData.end(type);
                // 只转交可展示文案，不把订单号、行程链接或坐标送给健康。
                AmapSceneData taxi = AmapSceneData.fromPayload(type, params.toString());
                return taxi == null ? null : taxi.withDetails(info);
            }
            if (type != DRIVE && type != DRIVE_GLASS && type != TRAFFIC) return null;
            if (type == DRIVE_GLASS && root.optInt("eventType", -1) == 2) {
                return AmapSceneData.end(type).withDetails(info);
            }
            int part = message.optInt("dataType", -1);
            Object rawData = message.opt("data");
            JSONObject data = object(rawData);
            JSONArray array = array(rawData);
            if (data == null && array != null) data = array.optJSONObject(0);
            if (data == null) data = message;
            if (type == DRIVE_GLASS && data.optInt("eventType", -1) == 2) return AmapSceneData.end(type);
            if (type == TRAFFIC || part == 1) {
                // 独立巡航信号不能创建、延长或结束导航。灯倒计时和行程剩余时间分开。
                JSONObject light = entity == null ? data : entity;
                if (light.has("trafficLightStatus")) {
                    info.put("trafficLightStatus", light.optInt("trafficLightStatus", 0));
                    info.put("trafficLightDirection", light.optInt("trafficLightDirection", 0));
                    info.put("trafficLightRemainSeconds", light.optInt("trafficLightRemainSeconds", -1));
                } else {
                    JSONArray statuses = array(data.opt("statusInfos"));
                    JSONObject item = statuses == null ? null : statuses.optJSONObject(0);
                    if (item == null || item.optInt("showType", -1) != 2) return null;
                    int status = item.optInt("status", -1);
                    int action = item.optInt("mainAction", -1);
                    info.put("trafficLightStatus", status == 2 || status == 3 ? 1
                            : status == 4 || status == 5 ? 2 : status == 8 ? 3 : 0);
                    info.put("trafficLightDirection", action == 1 ? 2 : action == 2 ? 1 : action == 8 ? 3 : 0);
                    info.put("trafficLightRemainSeconds", item.optInt("remainTime", -1));
                }
                return delta(info);
            }
            if (part == 6) return delta(info.put("resetDrive", true));
            if (part == 2 || (prepared != null && flag(prepared, "isLaneInfo"))) {
                return delta(info.put("isLaneInfo", true));
            }
            if (part == 4) {
                if (array == null) return null;
                // 保留车道数，不传递可能很大的 SVG、URL 或颜色脚本。
                return delta(info.put("directionCount", Math.min(array.length(), 32)));
            }
            if (part == 5) {
                int icon = data.optInt("iconType", -1);
                return icon >= 0 && icon < 1000 ? delta(info.put("iconType", icon)) : null;
            }
            if (part >= 0 && part != 3) return null;
            if (entity != null) data = entity;
            String distance = text(data, "distance");
            String unit = text(data, "distanceUnit", "unit");
            String action = text(data, "operation", "nextAction", "mainTitle", "first_desc");
            if (part == 3 && distance.isEmpty()) return null;
            if (distance.matches("[0-9]+(?:\\.[0-9]+)?") && unit.matches("米|公里|千米|km|m")) {
                distance += unit;
            }
            if (distance.isEmpty() && data.optInt("segmentRemainDist", -1) >= 0) {
                distance = data.optInt("segmentRemainDist") + "米";
            }
            String title = action;
            if (!distance.isEmpty() && !action.contains(distance) && !action.isEmpty()) {
                title = distance + (action.startsWith("后") ? "" : "后") + action;
            }
            String road = text(data, "subTitle", "nextTarget", "nextRoadName", "nextRouteName", "second_desc");
            if (title.isEmpty() && !data.has("routeRemainDist") && !data.has("route_remain_dist")
                    && !data.has("routeRemainDis") && !data.has("route_remain_length")) return null;
            if (data.has("trafficLightStatus")) {
                info.put("trafficLightStatus", data.optInt("trafficLightStatus"));
                info.put("trafficLightDirection", data.optInt("trafficLightDirection"));
                info.put("trafficLightRemainSeconds", data.optInt("trafficLightRemainSeconds", -1));
            }
            return navigation(type, title, road, data, info);
        } catch (Exception | StackOverflowError ignored) {
            return null;
        }
    }

    private static AmapSceneData navigation(int type, String title, String body,
                                             JSONObject data, JSONObject info) {
        int meters = data.optInt("route_remain_dist", data.optInt("route_remain_length",
                data.optInt("routeRemainDist", data.optInt("routeRemainDis", -1))));
        int total = data.optInt("route_total_dist", data.optInt("route_total_length",
                data.optInt("routeTotalDist", -1)));
        int seconds = data.optInt("route_remain_time", data.optInt("routeRemainTime", -1));
        return new AmapSceneData(type, false, title, body, meters, seconds,
                AmapRouteSource.routeProgress(total, meters), null, "", -1, info);
    }

    private static AmapSceneData delta(JSONObject info) {
        return new AmapSceneData(DRIVE, false, "", "", -1, -1, -1, null, "", -1, info);
    }

    private static JSONObject object(Object value) throws JSONException {
        if (value instanceof JSONObject) return (JSONObject) value;
        if (!(value instanceof String)) return null;
        String s = ((String) value).trim();
        return s.length() <= MAX_PAYLOAD && s.startsWith("{") ? new JSONObject(s) : null;
    }

    private static JSONArray array(Object value) throws JSONException {
        if (value instanceof JSONArray) return (JSONArray) value;
        if (!(value instanceof String)) return null;
        String s = ((String) value).trim();
        return s.length() <= MAX_PAYLOAD && s.startsWith("[") ? new JSONArray(s) : null;
    }

    private static String text(JSONObject obj, String... keys) {
        for (String k : keys) {
            Object value = obj.opt(k);
            if (value instanceof String || value instanceof Number) {
                String s = AmapFluidBridge.clean(value.toString());
                if (!s.isEmpty() && !"null".equals(s) && !s.startsWith("{") && !s.startsWith("[")) return s;
            }
        }
        return "";
    }

    private static boolean flag(JSONObject data, String key) {
        return data.optBoolean(key, false) || data.optInt(key, 0) == 1;
    }

    private static String join(String first, String second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty() || first.contains(second)) return first;
        return first + " · " + second;
    }

    private static final String[] FOOT_ICONS = {"crosswalk","flyover","underpass","square",
            "park","escalator","lift","cableway","airpassage","passage","crosswalk","cruises",
            "sightseeingbus","slip","stair","slope","flyover","cruises","underpass","door",
            "door","lift","underpass","escalator"};
    private static final String[] SPECIAL_ICONS = {"fnt_flyover_down","fnt_underpass_out","fnt_stair",
            "maneuver_icon_turn_left_diagonal","maneuver_icon_turn_right_diagonal",
            "maneuver_icon_turn_left_across","maneuver_icon_turn_right_across",
            "maneuver_icon_across_turn_left","maneuver_icon_across_turn_right"};

    // 高德 17.03 步骑 formatter 使用的资源名，和驾车的 iconType 编码相互独立。
    static String navigationIcon(String name) {
        if (name == null) return "";
        if (name.startsWith("assets/images/")) name = name.substring(14);
        if (name.matches("[a-z0-9_]{1,56}\\.png")) return name;
        if (!name.matches("-?[0-9]{1,3}")) return "";
        int n = Integer.parseInt(name);
        if (n >= 2 && n <= 7) return "fnt_action" + (n - 1) + ".png";
        if (n >= 29 && n <= 52) return "fnt_" + FOOT_ICONS[n - 29] + ".png";
        if (n >= 56 && n <= 64) return SPECIAL_ICONS[n - 56] + ".png";
        switch (n) {
            case 8: return "default_ride_action_7.png";
            case 9: return "fnt_action0.png";
            case 16: return "navi_passby.png";
            case 19: return "default_ride_action_8.png";
            case -11: return "subway_exit_light.png";
            case -7: return "default_ride_icon.png";
            case -6: case -4: return "default_ride_action_end.png";
            case -5: return "foot_tab_start.png";
            case -3: return "default_ride_action_start.png";
            default: return "";
        }
    }

    /**
     * 纯 Java 的公交/地铁下一站跨源缓存：允许 route_notice / sendNotify(103)
     * 在 15s 主通道保护期内原位补全活跃 cardData 的大标题（不刷新主通道保活时间），
     * 并为 30s 内到达的乘车帧提供下一站缓存；切段、非乘车或结束时清空。
     */
    static final class NextStationTracker {
        static final long CACHE_TTL_MS = 30_000L;
        static final long PRIMARY_GUARD_MS = 15_000L;

        private String cachedStation = "";
        private long cachedAtMs = 0L;
        private AmapSceneData lastRichTrip = null;
        private long lastRichAtMs = 0L;
        private int lastRichIndex = -1;
        private long lastSession = 0L;

        synchronized void reset() {
            cachedStation = "";
            cachedAtMs = 0L;
            lastRichTrip = null;
            lastRichAtMs = 0L;
            lastRichIndex = -1;
            lastSession = 0L;
        }

        synchronized AmapSceneData onTransitFrame(AmapSceneData trip, long nowMs) {
            if (trip == null || trip.type != TRANSIT) return trip;
            if (trip.end) {
                reset();
                return trip;
            }
            long session = trip.details == null ? 0L
                    : trip.details.optLong(AmapTransitOwnership.DETAIL_SESSION, 0L);
            boolean rich = !trip.transitNodes.isEmpty() && trip.transitIndex >= 0;
            if (rich) {
                boolean riding = AmapTransitPhase.isRiding(trip.transitNodes, trip.transitIndex);
                boolean offRoute = trip.body.contains("已偏航");
                String ownNext = AmapTransitPhase.extractNextStationFromText(trip.title);
                if ((session > 0L && lastSession > 0L && session != lastSession)
                        || !riding
                        || (lastRichIndex >= 0 && lastRichIndex != trip.transitIndex)) {
                    if (ownNext.isEmpty()) {
                        cachedStation = "";
                        cachedAtMs = 0L;
                    }
                }
                lastRichIndex = trip.transitIndex;
                if (session > 0L) lastSession = session;
                AmapSceneData result = trip;
                if (!ownNext.isEmpty()) {
                    cachedStation = ownNext;
                    cachedAtMs = nowMs;
                } else if (riding && !offRoute && !cachedStation.isEmpty()
                        && (nowMs - cachedAtMs) <= CACHE_TTL_MS) {
                    result = enrichWithStation(trip, cachedStation, true);
                }
                lastRichTrip = result;
                lastRichAtMs = nowMs;
                return result;
            }

            String hint = AmapTransitPhase.extractNextStationFromText(trip.title + " " + trip.body);
            if (!hint.isEmpty()) {
                cachedStation = hint;
                cachedAtMs = nowMs;
            }
            boolean sameSession = session == 0L || lastSession == 0L || session == lastSession;
            if (lastRichTrip != null && sameSession && (nowMs - lastRichAtMs) <= PRIMARY_GUARD_MS) {
                if (!hint.isEmpty()
                        && AmapTransitPhase.isRiding(lastRichTrip.transitNodes, lastRichTrip.transitIndex)
                        && !lastRichTrip.body.contains("已偏航")) {
                    AmapSceneData enriched = enrichWithStation(lastRichTrip, hint, false);
                    if (!enriched.title.equals(lastRichTrip.title)
                            || !enriched.body.equals(lastRichTrip.body)) {
                        // Do not refresh lastRichAtMs so text notices cannot keep stale rich frames alive.
                        lastRichTrip = enriched;
                        return enriched;
                    }
                }
                return null;
            }
            if (!hint.isEmpty()) {
                return enrichWithStation(trip, hint, false);
            }
            return trip;
        }

        private static AmapSceneData enrichWithStation(AmapSceneData trip, String station,
                                                       boolean useStageLine) {
            String lineHint = useStageLine
                    ? AmapTransitPhase.currentStage(trip.transitNodes, trip.transitIndex) : "";
            String newTitle = AmapTransitPhase.applyNextStationTitle(
                    trip.title, lineHint, trip.title + " " + trip.body, station, true, false);
            if (newTitle.isEmpty() || !newTitle.contains(station)) return trip;
            String newBody = AmapTransitPhase.stripRedundantNextStation(trip.body, station);
            if (newBody.isEmpty() && trip.details != null
                    && trip.details.optInt("remainStations", -1) >= 0) {
                newBody = "剩" + trip.details.optInt("remainStations") + "站";
            }
            return new AmapSceneData(trip.type, trip.end, newTitle, newBody,
                    trip.meters, trip.seconds, trip.percent, trip.arrow,
                    trip.transitNodes, trip.transitIndex, trip.details);
        }
    }
}
