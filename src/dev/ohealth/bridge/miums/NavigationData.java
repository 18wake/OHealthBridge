package dev.ohealth.bridge.miums;

import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;
import dev.ohealth.bridge.fluid.AmapFluidBridge;
import dev.ohealth.bridge.fluid.AmapTransitPhase;

/** 业务显示字段与时钟分开计算，避免时间戳导致重复下发。 */
final class NavigationData {
    private static final Pattern DISTANCE = Pattern.compile(
            "([0-9]+(?:\\.[0-9]+)?)\\s*(公里|千米|米|km|m)", Pattern.CASE_INSENSITIVE);
    final String json;
    final String fingerprint;

    NavigationData(String title, String detail, int meters, int seconds, int progress,
                   int mode, boolean ending, JSONObject fields, byte[] arrow, String stages,
                   int index, String source, long now) throws Exception {
        JSONObject meta = fields == null ? new JSONObject() : fields;
        title = title.trim();
        String right = "";
        Matcher distance = DISTANCE.matcher(title);
        if (mode != 103 && distance.find()) {
            right = distance.group(1) + distance.group(2);
            if (distance.start() == 0) {
                String action = title.substring(distance.end()).trim();
                if (!action.isEmpty()) {
                    if (distance.group(1).matches("0+(\\.0+)?")) {
                        title = action.replaceFirst("^后", "");
                        right = "";
                    } else title = right + (action.startsWith("后") ? "" : "后") + action;
                }
            }
        }
        String icon = meta.optString("icon", "");
        boolean arrived = meta.optBoolean("arrived");
        if (ending) {
            title = "导航结束";
            detail = arrived ? "已到达终点" : "已退出导航";
            right = arrived ? "0米" : "已结束";
            icon = "default_ride_action_end.png";
        } else if (!icon.matches("[a-z0-9_]{1,56}\\.png") || "fnt_default_white.png".equals(icon)) {
            if (mode == 103) icon = "logo.png";
            else if (title.contains("掉头") || title.contains("调头")) icon = "default_ride_action_7.png";
            else if (title.contains("左前")) icon = "fnt_action3.png";
            else if (title.contains("右前")) icon = "fnt_action4.png";
            else if (title.contains("左后")) icon = "fnt_action5.png";
            else if (title.contains("右后")) icon = "fnt_action6.png";
            else if (title.contains("左")) icon = "fnt_action1.png";
            else if (title.contains("右")) icon = "fnt_action2.png";
            else icon = "fnt_action0.png";
        }
        if (title.isEmpty()) throw new IllegalArgumentException("empty navigation instruction");
        String remaining = ending ? "" : AmapFluidBridge.formatRemaining(meters, seconds);
        if (remaining.isEmpty() && !ending && seconds > 0) remaining = "剩余" + ((seconds + 59) / 60) + "分钟";
        if (detail.isEmpty()) detail = remaining.isEmpty() ? "高德导航中" : remaining;
        int stops = mode == 103
                ? AmapTransitPhase.ridingRemainingStations(stages, index, meta.opt("remainStations")) : -1;
        if (right.isEmpty()) right = stops >= 0 ? "剩" + stops + "站" : title;
        JSONObject ui = new JSONObject();
        ui.put("navigation_icon", "assets/images/" + icon);
        ui.put("expand_navigation_icon", "assets/images/" + icon);
        if (!ending && arrow != null && arrow.length > 8 && arrow.length <= 65536
                && arrow[0] == (byte) 137 && arrow[1] == 80 && arrow[2] == 78 && arrow[3] == 71) {
            ui.put("turnPng", Base64.getEncoder().encodeToString(arrow));
        }
        ui.put("primaryInfo", title);
        ui.put("secondaryInfo", detail);
        ui.put("rightInfo", right);
        ui.put("isDoubleLine", true);
        ui.put("showRectangle", true);
        ui.put("showProgress", arrived || (!ending && progress >= 0 && progress <= 100));
        ui.put("percent", arrived ? 100 : Math.max(0, Math.min(100, progress)));
        ui.put("progress_icon", "assets/images/" + (mode == 102 ? "default_ride_icon.png"
                : mode == 101 || mode == 0 ? "progress_walk.png"
                : mode == 111 || mode == 113 ? "nav_drive.png" : "logo.png"));
        JSONArray labels = new JSONArray();
        labels.put(ending ? "起点" : remaining.isEmpty() ? right : remaining);
        labels.put("目的地");
        ui.put("node_labels", labels);
        ui.put("showOverViewOpen", false);
        ui.put("showOverViewClose", false);
        ui.put("showGaodeIcon", true);
        ui.put("mode", mode);
        ui.put("ended", ending);
        if (mode == 103 && !stages.isEmpty()) {
            ui.put("transitNodes", stages);
            ui.put("transitIndex", index);
        }
        if (mode == 103) ui.put("metroValue", transitView(stages, index, title + " " + detail));
        for (String key : new String[]{"trafficLightStatus","trafficLightDirection","trafficLightRemainSeconds",
                "directionCount","iconType","isLaneInfo","gpsSignalStatus","isOverview","remainStations","stepMeters"}) {
            if (!meta.has(key)) continue;
            if ("remainStations".equals(key)) {
                if (stops >= 0) ui.put(key, stops);
            } else {
                ui.put(key, meta.opt(key));
            }
        }
        fingerprint = ui.toString();
        ui.put("messageSource", source);
        JSONObject options = new JSONObject();
        options.put("pageId", "pages/index");
        options.put("isMilestone", true);
        options.put("requestHideStatusBar", false);
        options.put("importance", 4);
        options.put("dataSourcePkgName", "com.autonavi.minimap");
        options.put("remind_type", 0);
        options.put("should_focus", false);
        options.put("focus_timestamp", now);
        JSONObject ext = new JSONObject();
        ext.put("liveAlertService",
                "intent:#Intent;component=com.autonavi.minimap/.immersenavi.AMapImmerseNaviService;end");
        ext.put("immersiveCardType", 1);
        ext.put("requestLockScreenImmersive", 1);
        options.put("extensibleAction", ext);
        json = new JSONObject().put("timestamp", now).put("options", options).put("ui_data", ui).toString();
    }

    /** 公交与地铁共用插件原生 public-transit1 数据。 */
    private static JSONObject transitView(String stages, int index, String label) throws Exception {
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        boolean complete = true;
        if (stages != null) {
            for (String item : stages.split("\\|", -1)) {
                String name = item.trim();
                if (name.isEmpty()) {
                    complete = false;
                } else if (names.size() < 12) {
                    names.add(name);
                } else {
                    complete = false;
                }
            }
        }
        boolean subway = label.contains("地铁") || label.contains("号线") || label.contains("轻轨")
                || stages != null && (stages.contains("地铁") || stages.contains("号线") || stages.contains("轻轨"));
        boolean knownIndex = complete && index >= 0 && index < names.size();
        if (!knownIndex) {
            // 没有阶段或当前节点越界时，不补造"目的地"，也不把第一个节点当作当前站。
            names.clear();
            names.add(label.contains("步行") ? "步行" : "乘车");
            index = 0;
        }
        JSONArray stations = new JSONArray();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            boolean rail = name.contains("地铁") || name.contains("号线") || name.contains("轻轨");
            JSONObject station = new JSONObject();
            station.put("name", name);
            station.put("color", rail || subway ? "#00AB39" : "#009DFF");
            station.put("isTerminal", i == names.size() - 1);
            station.put("lines", new JSONArray());
            stations.put(station);
        }
        return new JSONObject().put("isWarning", 0).put("curIndex", index)
                .put("stationList", stations).put("branchStationList", new JSONArray());
    }
}
