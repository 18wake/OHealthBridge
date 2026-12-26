package dev.ohealth.bridge.fluid;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;

/**
 * 百度地图官方 536879239（百度公共交通导航卡 v1.0.63）Seedling 数据构造器。
 *
 * <p>保留原有全部魔改字段（步行前往车站 2 节点卡、步行伴随公交、换乘文案、地铁出口等），
 * 同时映射官方 UPK 的昼夜实景背景、遮罩、SVG 交通图标、Lottie 动画与进度图标，
 * 并附带 {@link IndicatorOverride} 供 {@link NavigationTransport} 精确锁定桌面指示窗
 * （A / A1 / B / B0）格式不变。</p>
 */
public final class BaiduSeedlingData {

    public static final String SERVICE_ID = "536879239";
    public static final String DATA_SOURCE_PKG = "com.baidu.BaiduMap";

    public static final String PAGE_ON_BUS = "pages/on_bus";
    public static final String PAGE_WALK_AND_BIKE = "pages/walkAndBike";
    public static final String PAGE_NOT_WALK_AND_BIKE = "pages/notWalkAndBike";
    public static final String PAGE_TAXI_PROGRESS = "pages/taxi_progress";

    public static final String ASSET_BAIDU_ICON = "assets/images/baidu_icon_rect.png";
    public static final String ASSET_BUS_SVG = "assets/images/bus.svg";
    public static final String ASSET_SUBWAY_SVG = "assets/images/subway.svg";
    public static final String ASSET_BUS_DAY = "assets/images/bus_station_day.png";
    public static final String ASSET_BUS_NIGHT = "assets/images/bus_station_night.png";
    public static final String ASSET_SUBWAY_DAY = "assets/images/subway_station.png";
    public static final String ASSET_SUBWAY_NIGHT = "assets/images/subway_station_night.png";
    public static final String ASSET_PROGRESS_WALK = "assets/images/progress_walk.png";
    public static final String ASSET_PROGRESS_RIDE = "assets/images/default_ride_icon.png";
    public static final String ASSET_PROGRESS_CAR = "assets/images/car_progress_white.png";
    public static final String ASSET_LOTTIE_GOING = "assets/images/goingToBaiduNavi.json";

    private BaiduSeedlingData() {
    }

    /** 锁定手表桌面指示窗（A / A1 / B / B0）与关键视觉资源的不可变快照。 */
    public static final class IndicatorOverride {
        public final String pageId;
        public final boolean suppressArcIcon;
        public final byte[] arcIconBytes;
        public final boolean arcIconSquare;
        public final byte[] miniIconBytes;
        public final boolean miniIconSquare;
        public final String indicatorText;
        public final int indicatorColor;
        public final String indicatorRightText;
        public final int indicatorRightColor;
        public final int notifyLevel;
        public final int bgColor;
        public final int bgColorStart;
        public final int bgColorEnd;
        public final byte[] d1PngBytes;
        public final boolean d1Square;
        public final boolean hasProcess;
        public final int currentStep;
        public final int progress;
        public final int progressColor;
        public final byte[] d12PngBytes;

        public IndicatorOverride(String pageId, boolean suppressArcIcon,
                                 byte[] arcIconBytes, boolean arcIconSquare,
                                 byte[] miniIconBytes, boolean miniIconSquare,
                                 String indicatorText, int indicatorColor,
                                 String indicatorRightText, int indicatorRightColor,
                                 int notifyLevel, int bgColor, int bgColorStart, int bgColorEnd,
                                 byte[] d1PngBytes, boolean d1Square,
                                 boolean hasProcess, int currentStep, int progress, int progressColor,
                                 byte[] d12PngBytes) {
            this.pageId = pageId == null ? PAGE_WALK_AND_BIKE : pageId;
            this.suppressArcIcon = suppressArcIcon;
            this.arcIconBytes = arcIconBytes;
            this.arcIconSquare = arcIconSquare;
            this.miniIconBytes = miniIconBytes;
            this.miniIconSquare = miniIconSquare;
            this.indicatorText = safe(indicatorText);
            this.indicatorColor = indicatorColor;
            this.indicatorRightText = safe(indicatorRightText);
            this.indicatorRightColor = indicatorRightColor;
            this.notifyLevel = notifyLevel;
            this.bgColor = bgColor;
            this.bgColorStart = bgColorStart;
            this.bgColorEnd = bgColorEnd;
            this.d1PngBytes = d1PngBytes;
            this.d1Square = d1Square;
            this.hasProcess = hasProcess;
            this.currentStep = Math.max(1, currentStep);
            this.progress = Math.max(0, Math.min(100, progress));
            this.progressColor = progressColor;
            this.d12PngBytes = d12PngBytes;
        }
    }

    /** 单次构建输出：供 {@link NativeSeedlingClient#publishBaidu} 与 {@link NavigationTransport} 使用。 */
    public static final class Result {
        public final String pageId;
        public final String json;
        public final String fingerprint;
        public final IndicatorOverride override;

        Result(String pageId, String json, String fingerprint, IndicatorOverride override) {
            this.pageId = pageId;
            this.json = json;
            this.fingerprint = fingerprint;
            this.override = override;
        }
    }

    /** 构造官方 536879239 Seedling 完整载荷与桌面指示窗锁定快照。 */
    public static Result build(
            String pageId,
            String primaryInfo,
            String secondaryInfo,
            String sceneName,
            boolean isSubway,
            String lineName,
            int lineColor,
            boolean hasTransitProcess,
            String[] nodeNames,
            int[] nodeColors,
            boolean[] nodeTransfers,
            int[] nodeTypes,
            int curIndex,
            boolean isCurrent,
            boolean isTransferLine,
            boolean hasProcess,
            int currentStep,
            int percent,
            String[] d13Nodes,
            IndicatorOverride override,
            long now) throws Exception {
        return build(pageId, primaryInfo, secondaryInfo, sceneName, isSubway, lineName, lineColor,
                hasTransitProcess, nodeNames, nodeColors, nodeTransfers, nodeTypes,
                curIndex, isCurrent, isTransferLine, hasProcess, currentStep, percent,
                d13Nodes, override, now, false);
    }

    public static Result build(
            String pageId,
            String primaryInfo,
            String secondaryInfo,
            String sceneName,
            boolean isSubway,
            String lineName,
            int lineColor,
            boolean hasTransitProcess,
            String[] nodeNames,
            int[] nodeColors,
            boolean[] nodeTransfers,
            int[] nodeTypes,
            int curIndex,
            boolean isCurrent,
            boolean isTransferLine,
            boolean hasProcess,
            int currentStep,
            int percent,
            String[] d13Nodes,
            IndicatorOverride override,
            long now,
            boolean ended) throws Exception {
        String resolvedPage = resolvePage(pageId, hasTransitProcess);
        String title = safe(primaryInfo).trim();
        String detail = safe(secondaryInfo).trim();
        if (title.isEmpty()) {
            title = "百度导航中";
        }
        String indText = override != null ? override.indicatorText : "";
        String indRight = override != null ? override.indicatorRightText : "";
        boolean isNight = isNightHour(now);

        JSONObject ui = new JSONObject();
        if (PAGE_ON_BUS.equals(resolvedPage)) {
            buildOnBusUi(ui, title, detail, isSubway, lineName, lineColor,
                    nodeNames, nodeColors, nodeTransfers, nodeTypes,
                    curIndex, isCurrent, isTransferLine,
                    indText, indRight, override, isNight);
        } else if (PAGE_TAXI_PROGRESS.equals(resolvedPage)) {
            buildTaxiProgressUi(ui, title, detail,
                    hasProcess, currentStep, percent, d13Nodes, indText, indRight, ended);
        } else if (PAGE_NOT_WALK_AND_BIKE.equals(resolvedPage)) {
            buildNotWalkAndBikeUi(ui, title, detail, indText, indRight);
        } else {
            buildWalkAndBikeUi(ui, title, detail, sceneName,
                    hasProcess, percent, d13Nodes, indText, indRight, override);
        }

        // 指纹剔除普通时间戳字段，但震动帧带 vib=1 标记避免被去重吞掉
        boolean alert = override != null && override.notifyLevel == 1;
        String fp = resolvedPage + "|" + ui.toString() + (alert ? ("|vib=1|" + now) : "");

        JSONObject options = new JSONObject();
        options.put("pageId", resolvedPage);
        options.put("isMilestone", true);
        options.put("requestHideStatusBar", false);
        options.put("importance", 4);
        options.put("dataSourcePkgName", DATA_SOURCE_PKG);
        options.put("remind_type", alert ? 1 : 0);
        options.put("should_focus", alert);
        options.put("focus_timestamp", now);

        JSONObject root = new JSONObject();
        root.put("timestamp", now);
        root.put("options", options);
        root.put("ui_data", ui);

        return new Result(resolvedPage, root.toString(), fp, override);
    }

    private static String resolvePage(String requested, boolean hasTransitProcess) {
        if (PAGE_ON_BUS.equals(requested) && hasTransitProcess) {
            return PAGE_ON_BUS;
        }
        if (PAGE_TAXI_PROGRESS.equals(requested)) {
            return PAGE_TAXI_PROGRESS;
        }
        if (PAGE_NOT_WALK_AND_BIKE.equals(requested)) {
            return PAGE_NOT_WALK_AND_BIKE;
        }
        return PAGE_WALK_AND_BIKE;
    }

    private static void buildOnBusUi(
            JSONObject ui, String title, String detail, boolean isSubway,
            String lineName, int lineColor,
            String[] nodeNames, int[] nodeColors, boolean[] nodeTransfers, int[] nodeTypes,
            int curIndex, boolean isCurrent, boolean isTransferLine,
            String indText, String indRight, IndicatorOverride override, boolean isNight) throws Exception {
        String modeSvg = isSubway ? ASSET_SUBWAY_SVG : ASSET_BUS_SVG;
        String landmark = isSubway
                ? (isNight ? ASSET_SUBWAY_NIGHT : ASSET_SUBWAY_DAY)
                : (isNight ? ASSET_BUS_NIGHT : ASSET_BUS_DAY);
        String lineHex = lineColor != 0 ? toHexRgb(lineColor) : (isSubway ? "#00AB39" : "#009DFF");
        String bgHex = (override != null && override.bgColor != 0) ? toHexArgb(override.bgColor) : "#00000000";

        ui.put("capsuleLeftShowIcon", override == null || !override.suppressArcIcon);
        ui.put("capsuleLeftIcon", modeSvg);
        ui.put("capsuleLeftLineBgColor", lineHex);
        ui.put("capsuleLeftTextLine", "");
        ui.put("capsuleLeftTextWhite", indText);
        ui.put("capsuleRightTextLine", "");
        ui.put("capsuleRightTextWhite", indRight);
        ui.put("capsuleRightTextGray", "");

        ui.put("cardPrimaryInfo", title);
        ui.put("cardSecondaryShowIcon", true);
        ui.put("cardSecondaryIcon", modeSvg);
        String cleanLine = safe(lineName).trim();
        String badgeText;
        if (!cleanLine.isEmpty() && !detail.isEmpty()) {
            badgeText = cleanLine + " " + detail;
        } else if (!cleanLine.isEmpty()) {
            badgeText = cleanLine;
        } else {
            badgeText = detail;
        }
        ui.put("cardSecondaryShowText", !badgeText.isEmpty());
        ui.put("cardSecondaryLineName", badgeText);
        ui.put("cardSecondaryLineColor", lineHex);
        ui.put("cardLineNameTextColor", "#FFFFFF");
        ui.put("cardSecondaryInfo", detail);

        ui.put("cardShowIcon", true);
        ui.put("cardIcon", ASSET_BAIDU_ICON);
        ui.put("cardButtonShowSingle", false);
        ui.put("cardButtonShowDouble", false);
        ui.put("cardShowWeakInternet", false);
        ui.put("cardShowStageOverview", false);
        ui.put("cardStageOverview", "");
        ui.put("cardBgColor", bgHex);

        // 官方昼夜实景地标背景（pages/on_bus.json 的 customBgConfig 自动叠加 zhezhao.webp 遮罩）
        ui.put("cardLandmarkIcon", landmark);
        ui.put("cardStaticLandmarkIcon", landmark);

        ui.put("titleInLock", title);
        ui.put("subTitleInLock", detail);

        ui.put("cardStationOverview", buildStationOverview(
                nodeNames, nodeColors, nodeTransfers, nodeTypes,
                curIndex, isCurrent, isTransferLine, isSubway));
    }

    private static JSONObject buildStationOverview(
            String[] nodeNames, int[] nodeColors, boolean[] nodeTransfers, int[] nodeTypes,
            int curIndex, boolean isCurrent, boolean isTransferLine, boolean isSubway) throws Exception {
        JSONArray stationList = new JSONArray();
        int count = nodeNames == null ? 0 : nodeNames.length;
        int defaultColor = isSubway ? 0xFF00AB39 : 0xFF009DFF;
        for (int i = 0; i < count; i++) {
            String name = safe(nodeNames[i]).trim();
            if (name.isEmpty()) {
                continue;
            }
            int color = (nodeColors != null && i < nodeColors.length && nodeColors[i] != 0)
                    ? nodeColors[i] : defaultColor;
            boolean transfer = (nodeTransfers != null && i < nodeTransfers.length)
                    ? nodeTransfers[i] : (i == count - 1);
            int nodeType = (nodeTypes != null && i < nodeTypes.length) ? nodeTypes[i] : 0;
            JSONObject station = new JSONObject();
            station.put("name", name);
            station.put("color", toHexRgb(color));
            station.put("isTerminal", i == count - 1);
            station.put("isTransfer", transfer);
            station.put("nodeType", nodeType);
            station.put("lines", new JSONArray());
            stationList.put(station);
        }
        int safeLen = stationList.length();
        int safeIdx = safeLen == 0 ? 0 : Math.max(0, Math.min(curIndex, safeLen - 1));
        JSONObject cp1 = new JSONObject();
        cp1.put("isWarning", 0);
        cp1.put("curIndex", safeIdx);
        cp1.put("isCurrent", isCurrent);
        cp1.put("isTransferLine", isTransferLine);
        cp1.put("stationList", stationList);
        cp1.put("branchStationList", new JSONArray());
        return cp1;
    }

    private static volatile byte[] sLastTurnPngBytes;
    private static volatile String sLastTurnPngB64 = "";

    private static void buildWalkAndBikeUi(
            JSONObject ui, String title, String detail, String sceneName,
            boolean hasProcess, int percent, String[] d13Nodes,
            String indText, String indRight, IndicatorOverride override) throws Exception {
        String lower = safe(sceneName).toLowerCase();
        String progressIcon = ASSET_PROGRESS_WALK;
        if (lower.contains("car") || lower.contains("drive")) {
            progressIcon = ASSET_PROGRESS_CAR;
        } else if (lower.contains("ride") || lower.contains("bike") || lower.contains("cycl")) {
            progressIcon = ASSET_PROGRESS_RIDE;
        }

        ui.put("capsuleLeftText", indText);
        ui.put("capsuleRightText", indRight);
        ui.put("image", progressIcon);
        if (override != null && override.d1PngBytes != null
                && override.d1PngBytes.length > 8 && override.d1PngBytes.length <= 65536
                && isPng(override.d1PngBytes)) {
            String b64;
            if (override.d1PngBytes == sLastTurnPngBytes && !sLastTurnPngB64.isEmpty()) {
                b64 = sLastTurnPngB64;
            } else {
                b64 = Base64.encodeToString(override.d1PngBytes, Base64.NO_WRAP);
                sLastTurnPngBytes = override.d1PngBytes;
                sLastTurnPngB64 = b64;
            }
            ui.put("turnPng", b64);
        }

        ui.put("primaryInfo", title);
        ui.put("cardPrimaryInfo", title);
        ui.put("cardSecondaryInfo", detail);
        ui.put("cardIsDoubleLine", !detail.isEmpty());
        ui.put("showOverViewOpen", false);
        ui.put("showOverViewClose", false);
        ui.put("showBaiduIcon", true);
        ui.put("iconBaiduPath", ASSET_BAIDU_ICON);
        ui.put("cardShowStageOverview", false);
        ui.put("cardStageOverview", "");
        ui.put("targetPackageName", DATA_SOURCE_PKG);

        ui.put("cardShowProgress", hasProcess);
        ui.put("cardProgressIcon", progressIcon);
        ui.put("cardProgressPercent", String.valueOf(Math.max(0, Math.min(100, percent))));
        JSONArray labels = new JSONArray();
        if (d13Nodes != null && d13Nodes.length > 0) {
            for (String label : d13Nodes) {
                labels.put(safe(label));
            }
        } else {
            labels.put("");
            labels.put("目的地");
        }
        ui.put("cardProgressNodeLabels", labels);
    }

    private static void buildNotWalkAndBikeUi(
            JSONObject ui, String title, String detail,
            String indText, String indRight) throws Exception {
        ui.put("cardShowBigImage", true);
        ui.put("capsuleLeftText", indText);
        ui.put("capsuleRightText", indRight);
        ui.put("image", ASSET_BAIDU_ICON);
        ui.put("cardPrimaryInfo", title);
        ui.put("cardSecondaryInfo", detail);
        ui.put("cardSecondaryShowIcon", false);
        ui.put("cardSecondaryIcon", "");
        ui.put("cardButtonText", "开始导航");
        ui.put("cardButtonBgColor", "rgba(255, 255, 255, 0.1)");
        ui.put("cardButtonIcon", ASSET_LOTTIE_GOING);
        ui.put("cardShowStageOverview", true);
        ui.put("titleInLock", title);
        ui.put("subTitleInLock", detail);
    }

    private static void buildTaxiProgressUi(
            JSONObject ui, String title, String detail,
            boolean hasProcess, int currentStep, int percent, String[] d13Nodes,
            String indText, String indRight, boolean ended) throws Exception {
        int clampedPct = Math.max(0, Math.min(100, percent));
        int clampedStep = Math.max(1, Math.min(2, currentStep));
        ui.put("cardIcon", ASSET_BAIDU_ICON);
        ui.put("capsuleLeftShowIcon", false);
        ui.put("capsuleLeftText", indText);
        ui.put("capsuleRightText", indRight);
        ui.put("cardPrimaryInfo", title);
        ui.put("cardSecondaryInfo", detail);
        ui.put("cardButtonText", "");
        ui.put("cardShowButton", false);
        ui.put("cardShowProgress", hasProcess);
        ui.put("cardShowProgressIcon", true);
        ui.put("cardProgressPercent", clampedPct);
        ui.put("cardProgressPercentStep", clampedStep);
        ui.put("cardShowStageOverview", false);
        ui.put("cardStageOverview", "");
        ui.put("voiceLabel", title);
        ui.put("cardJumpLink", "");
        JSONArray tabs = new JSONArray();
        if (d13Nodes != null && d13Nodes.length > 0) {
            for (String label : d13Nodes) {
                tabs.put(safe(label));
            }
        } else {
            tabs.put("接单");
            tabs.put("上车点");
            tabs.put("目的地");
        }
        ui.put("progressTabContent", tabs);
        if (ended || (clampedStep >= 2 && clampedPct >= 100) || title.contains("行程结束")) {
            ui.put("ended", true);
        }
    }

    private static boolean isNightHour(long nowMs) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        return hour >= 19 || hour < 6;
    }

    private static boolean isPng(byte[] bytes) {
        return bytes != null && bytes.length > 8
                && bytes[0] == (byte) 0x89 && bytes[1] == 0x50
                && bytes[2] == 0x4E && bytes[3] == 0x47;
    }

    private static String toHexRgb(int color) {
        return String.format("#%06X", (color & 0xFFFFFF));
    }

    private static String toHexArgb(int color) {
        return String.format("#%08X", color);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
