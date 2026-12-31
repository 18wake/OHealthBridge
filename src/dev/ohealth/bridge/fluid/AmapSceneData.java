package dev.ohealth.bridge.fluid;

import org.json.JSONException;
import org.json.JSONObject;

final class AmapSceneData {
    final int type;
    final boolean end;
    final String title;
    final String body;
    final int meters;
    final int seconds;
    final int percent;
    final byte[] arrow;
    final String transitNodes;
    final int transitIndex;
    // 只保存解析器白名单内的业务字段。禁止在此携带上游原文、坐标或订单 ID。
    final JSONObject details;

    AmapSceneData(int type, boolean end, String title, String body, int meters, int seconds, int percent) {
        this(type, end, title, body, meters, seconds, percent, null);
    }

    AmapSceneData(int type, boolean end, String title, String body, int meters, int seconds,
                  int percent, byte[] arrow) {
        this(type, end, title, body, meters, seconds, percent, arrow, "", -1);
    }

    AmapSceneData(int type, boolean end, String title, String body, int meters, int seconds,
                  int percent, byte[] arrow, String transitNodes, int transitIndex) {
        this(type, end, title, body, meters, seconds, percent, arrow, transitNodes, transitIndex, null);
    }

    AmapSceneData(int type, boolean end, String title, String body, int meters, int seconds,
                  int percent, byte[] arrow, String transitNodes, int transitIndex, JSONObject details) {
        this.type = type;
        this.end = end;
        this.title = AmapFluidBridge.clean(title);
        this.body = AmapFluidBridge.clean(body);
        this.meters = meters >= 0 && meters <= 50_000_000 ? meters : -1;
        this.seconds = seconds >= 0 && seconds <= 2_592_000 ? seconds : -1;
        this.percent = percent >= 0 && percent <= 100 ? percent : -1;
        this.arrow = arrow == null || arrow.length == 0 || arrow.length > 65536 ? null : arrow;
        this.transitNodes = transitNodes == null || transitNodes.length() > 640 ? "" : transitNodes;
        this.transitIndex = transitIndex;
        this.details = details;
    }

    AmapSceneData withDetails(JSONObject value) {
        return new AmapSceneData(type, end, title, body, meters, seconds, percent,
                arrow, transitNodes, transitIndex, value);
    }

    static boolean isNavigation(int type) {
        return type == AmapSceneSource.WALK || type == AmapSceneSource.RIDE
                || type == AmapSceneSource.DRIVE || type == AmapSceneSource.DRIVE_GLASS;
    }

    static boolean supports(int type) {
        return type == AmapSceneSource.TRANSIT || isNavigation(type) || isTaxi(type);
    }

    static boolean isTaxi(int type) {
        return type == AmapSceneSource.TAXI || type == AmapSceneSource.TAXI_V2;
    }

    static AmapSceneData end(int type) {
        return new AmapSceneData(type, true, "", "", -1, -1, -1);
    }

    static AmapSceneData fromText(int type, String title, String body) {
        return fromText(type, title, body, -1, -1, -1);
    }

    private static AmapSceneData fromText(int type, String title, String body, int meters,
                                          int seconds, int percent) {
        AmapSceneData event = new AmapSceneData(type, false, title, body, meters, seconds, percent);
        String all = event.title + " " + event.body;
        if (all.trim().isEmpty()) {
            return null;
        }
        if (isTaxi(type) && has(all, "行程已结束", "订单已取消", "订单已完成", "行程已完成", "取消叫车")) {
            return end(type);
        }
        return event;
    }

    static AmapSceneData fromNotification(String title, String body, boolean routeChannel) {
        String all = title + " " + body;
        if (has(all, "司机已接单", "接驾中", "等待接驾", "司机正在", "司机已到达",
                "司机距", "司机距离", "正在派单", "正在叫车", "正在为您叫车", "乘车中",
                "乘客已上车", "已上车前往", "订单已取消", "订单已完成", "行程已结束")
                || (!routeChannel && has(all, "正在呼叫", "正在前往目的地", "行程已开始"))
                || (FluidTemplateRouter.hasRidePlate(all) && has(all, "司机", "接驾", "上车", "打车"))) {
            return fromText(AmapSceneSource.TAXI, title, body);
        }
        if ((has(all, "下一站", "即将到达", "即将到站", "已到站", "到站提醒", "换乘", "站后下车")
                && (routeChannel || FluidTemplateRouter.looksLikePublicTransit(AmapRouteSource.AMAP_PACKAGE, all)))
                || (has(all, "公交导航", "地铁导航") && has(all, "站", "开往"))) {
            return fromText(AmapSceneSource.TRANSIT, title, body);
        }
        if (routeChannel && FluidTemplateRouter.distanceMeters(all, "") >= 0
                && !FluidTemplateRouter.turnLabel(all).isEmpty()) {
            return fromText(AmapSceneSource.DRIVE, title, body);
        }
        return null;
    }

    static AmapSceneData fromDrivingCue(String text) {
        String cue = AmapFluidBridge.clean(text);
        if (FluidTemplateRouter.turnLabel(cue).isEmpty()
                || FluidTemplateRouter.distanceMeters(cue, "") < 0) {
            return null;
        }
        return fromText(AmapSceneSource.DRIVE, cue, "");
    }

    static AmapSceneData fromPayload(int type, String payload) {
        if (!supports(type) || payload == null || payload.length() > AmapSceneSource.MAX_PAYLOAD) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(payload);
            JSONObject source = child(root, "message");
            source = child(source, "data");
            if (type == AmapSceneSource.DRIVE_GLASS
                    && root.optInt("eventType", source.optInt("eventType", -1)) == 2) {
                return end(type);
            }
            if (isTaxi(type)) {
                JSONObject params = child(source, "param");
                String title = first(params, "title", "shortTitle", "ticker");
                String body = first(params, "content");
                String des = first(params, "des", "desc1");
                if (!des.isEmpty() && !body.contains(des)) {
                    body = body.isEmpty() ? des : (body + " · " + des);
                }
                return fromText(type, title, body, -1, -1, params.optInt("progress", -1));
            }
            if (type == AmapSceneSource.TRANSIT) {
                JSONObject card = root.optJSONObject("cardData");
                if (card != null) {
                    String line = first(card, "mainText");
                    String instruction = first(card, "title");
                    String station = first(card, "subText");
                    String remaining = first(card, "remainMessage");
                    if (line.isEmpty() || instruction.isEmpty()) {
                        return null; // planData-only updates are not a complete navigation state.
                    }
                    String direction = "";
                    org.json.JSONArray subtitles = card.optJSONArray("subTitleItems");
                    if (subtitles != null) {
                        for (int i = 0; i < subtitles.length(); i++) {
                            JSONObject item = subtitles.optJSONObject(i);
                            if (item != null) {
                                String text = first(item, "text");
                                if (text.contains("方向")) {
                                    direction = text.replace("(", "").replace(")", "")
                                            .replace("（", "").replace("）", "");
                                    break;
                                }
                            }
                        }
                    }
                    String directionText = direction.isEmpty() ? "" : "开往" + direction;
                    StringBuilder plan = new StringBuilder();
                    StringBuilder planColors = new StringBuilder();
                    boolean anyColor = false;
                    org.json.JSONArray stages = card.optJSONArray("planData");
                    if (stages != null) {
                        for (int i = 0; i < stages.length() && i < 12; i++) {
                            // 保留空节点占位，保证 plan 下标仍与 location.index 对齐。
                            if (i > 0) {
                                plan.append('|');
                                planColors.append('|');
                            }
                            JSONObject stage = stages.optJSONObject(i);
                            if (stage == null) {
                                continue;
                            }
                            String stageText = first(stage, "text");
                            String suffix = first(stage, "subText");
                            if (stageText.isEmpty() && "bus_foot_a".equals(first(stage, "icon"))) {
                                stageText = "步行" + suffix + "分";
                            } else if (stageText.isEmpty()) {
                                stageText = suffix;
                            }
                            plan.append(stageText);
                            String stageColor = AmapTransitPhase.extractPlanStageColor(stage);
                            if (!stageColor.isEmpty()) {
                                planColors.append(stageColor);
                                anyColor = true;
                            }
                        }
                    }
                    JSONObject location = card.optJSONObject("location");
                    int stageIndex = location == null ? -1 : location.optInt("index", -1);
                    if (!AmapTransitPhase.isRiding(plan.toString(), stageIndex)) {
                        remaining = AmapTransitPhase.stripStopCount(remaining);
                    }
                    String detail = join(directionText, remaining);
                    int seconds = card.optInt("pathRemainTime", -1);
                    JSONObject details = (anyColor && planColors.length() <= 256)
                            ? new JSONObject().put("transitColors", planColors.toString()) : null;
                    return new AmapSceneData(type, false, join(line, station), detail,
                            -1, seconds, -1, null, plan.toString(), stageIndex, details);
                }
                JSONObject info = source.optJSONObject("infos");
                if (info != null && info.has("startSecond") && info.has("endSecond")) {
                    return end(type);
                }
                JSONObject details = info == null ? source : info;
                String line = first(details, "lineName", "routeName");
                if (line.isEmpty()) {
                    line = first(source, "lineName", "routeName");
                }
                String title = first(details, "title", "mainTitle");
                if (title.isEmpty()) {
                    title = first(source, "title", "mainTitle");
                }
                String body = first(details, "msg", "content", "subTitle");
                if (body.isEmpty()) {
                    body = first(source, "msg", "content", "subTitle");
                }
                String next = first(details, "nextStation", "nextStopName");
                String current = first(details, "curStation", "currentStation", "curStopName");
                String exit = first(details, "endStation", "alightStation", "getOffStation", "lastStopName");
                String transfer = first(details, "transferLine", "nextLineName");
                int stops = details.optInt("remainStations", details.optInt("leftStationCount",
                        details.optInt("remainStopNum", -1)));
                String eta = first(details, "etaText", "eta");
                int remainingSeconds = details.optInt("route_remain_time", details.optInt("remainTime", -1));
                if (eta.isEmpty() && remainingSeconds >= 0) {
                    eta = (remainingSeconds + 59L) / 60L + " 分钟";
                }
                if (line.isEmpty() && title.isEmpty() && body.isEmpty() && next.isEmpty()
                        && current.isEmpty() && exit.isEmpty() && transfer.isEmpty()
                        && stops < 0 && eta.isEmpty()) {
                    return null;
                }
                String cardTitle = join(line, title);
                if (!next.isEmpty()) {
                    String promoted = AmapTransitPhase.applyNextStationTitle(
                            cardTitle, line, title, next, true, false);
                    if (!promoted.isEmpty() && promoted.contains(next)) {
                        cardTitle = promoted;
                    }
                }
                if (cardTitle.isEmpty()) {
                    cardTitle = current.isEmpty() ? "公交地铁导航" : current;
                }
                return fromText(type, cardTitle, join(body,
                        next.isEmpty() || cardTitle.contains(next) ? "" : "下一站 " + next,
                        current.isEmpty() ? "" : "当前站 " + current,
                        exit.isEmpty() ? "" : "下车站 " + exit, transfer.isEmpty() ? "" : "换乘 " + transfer,
                        stops < 0 ? "" : "剩 " + stops + " 站", eta));
            }
            int remain = source.optInt("route_remain_dist", source.optInt("route_remain_length", -1));
            int total = source.optInt("route_total_dist", source.optInt("route_total_length", -1));
            int seconds = source.optInt("route_remain_time", -1);
            if (type == AmapSceneSource.DRIVE_GLASS) {
                remain = source.optInt("routeRemainDist", source.optInt("routeRemainDis", remain));
                seconds = source.optInt("routeRemainTime", seconds);
            }
            String action = first(source, "nextAction", "operation", "mainTitle", "first_desc");
            String road = first(source, "nextTarget", "nextRoadName", "subTitle", "second_desc");
            String distance = first(source, "distance");
            if (!distance.isEmpty()) {
                distance += first(source, "unit", "distanceUnit");
            }
            return fromText(type, join(distance, action), road, remain, seconds,
                    AmapRouteSource.routeProgress(total, remain));
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static JSONObject child(JSONObject source, String key) throws JSONException {
        JSONObject object = source.optJSONObject(key);
        if (object != null) {
            return object;
        }
        Object raw = source.opt(key);
        return raw instanceof String && ((String) raw).trim().startsWith("{")
                ? new JSONObject((String) raw) : source;
    }

    private static String first(JSONObject object, String... keys) {
        for (String key : keys) {
            Object value = object.opt(key);
            if (value instanceof String || value instanceof Number) {
                String text = AmapFluidBridge.clean(value.toString());
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return "";
    }

    private static boolean has(String text, String... phrases) {
        for (String phrase : phrases) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    private static String join(String... parts) {
        StringBuilder text = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty()) {
                if (text.length() > 0) {
                    text.append(" · ");
                }
                text.append(part);
            }
        }
        return text.toString();
    }
}
