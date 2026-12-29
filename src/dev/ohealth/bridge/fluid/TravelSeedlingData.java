package dev.ohealth.bridge.fluid;

import org.json.JSONObject;

/**
 * 12306 火车/高铁（536877079）与航班（536872751）官方 Seedling 数据构造器。
 *
 * <p>保留原有 {@code custom:travel} 模板全部显示字段与桌面指示窗格式（无 A 图标、A1 应用 Logo、
 * B 检票口/登机口或车次/航班号白色、B0 座位/备用指标或出发时间金色 #FFFFD166）。</p>
 */
final class TravelSeedlingData {

    static final String TRAIN_SERVICE_ID = "536877079";
    static final String FLIGHT_SERVICE_ID = "536872751";
    static final String PAGE_INDEX = "pages/index";
    static final int BG_START = 0xFF0A2F52;
    static final int BG_END = 0xFF061524;

    private TravelSeedlingData() {
    }

    static String serviceIdForSlot(int slot) {
        return slot == 1 ? FLIGHT_SERVICE_ID : TRAIN_SERVICE_ID;
    }

    static final class IndicatorOverride {
        final int slot;
        final String serviceId;
        final String dataSourcePkg;
        final boolean isFlight;
        final String statusTitle;
        final int statusColor;
        final String number;
        final String date;
        final String depStation;
        final String arrStation;
        final String depTime;
        final String arrTime;
        final String headline;
        final String sub1;
        final int sub1Color;
        final String sub2;
        final int sub2Color;
        final byte[] miniIconBytes;
        final String indicatorText;
        final int indicatorColor;
        final String indicatorRightText;
        final int indicatorRightColor;
        final int notifyLevel;
        final int bgColorStart;
        final int bgColorEnd;
        final FluidTemplateSpec spec;
        final String rawTitle;
        final String rawBody;
        final String fingerprint;

        IndicatorOverride(int slot, String serviceId, String dataSourcePkg, boolean isFlight,
                          String statusTitle, int statusColor,
                          String number, String date,
                          String depStation, String arrStation,
                          String depTime, String arrTime,
                          String headline, String sub1, int sub1Color, String sub2, int sub2Color,
                          byte[] miniIconBytes,
                          String indicatorText, int indicatorColor,
                          String indicatorRightText, int indicatorRightColor,
                          int notifyLevel, int bgColorStart, int bgColorEnd,
                          FluidTemplateSpec spec, String rawTitle, String rawBody, String fingerprint) {
            this.slot = slot;
            this.serviceId = safe(serviceId);
            this.dataSourcePkg = safe(dataSourcePkg);
            this.isFlight = isFlight;
            this.statusTitle = safe(statusTitle);
            this.statusColor = statusColor;
            this.number = safe(number);
            this.date = safe(date);
            this.depStation = safe(depStation);
            this.arrStation = safe(arrStation);
            this.depTime = safe(depTime);
            this.arrTime = safe(arrTime);
            this.headline = safe(headline);
            this.sub1 = safe(sub1);
            this.sub1Color = sub1Color;
            this.sub2 = safe(sub2);
            this.sub2Color = sub2Color;
            this.miniIconBytes = miniIconBytes;
            this.indicatorText = safe(indicatorText);
            this.indicatorColor = indicatorColor;
            this.indicatorRightText = safe(indicatorRightText);
            this.indicatorRightColor = indicatorRightColor;
            this.notifyLevel = notifyLevel;
            this.bgColorStart = bgColorStart;
            this.bgColorEnd = bgColorEnd;
            this.spec = spec;
            this.rawTitle = safe(rawTitle);
            this.rawBody = safe(rawBody);
            this.fingerprint = safe(fingerprint);
        }
    }

    static final class Result {
        final String json;
        final String fingerprint;
        final IndicatorOverride override;

        Result(String json, String fingerprint, IndicatorOverride override) {
            this.json = json;
            this.fingerprint = fingerprint;
            this.override = override;
        }
    }

    static Result build(int slot, String dataSourcePkg, String title, String body,
                        FluidTemplateSpec spec, int notifyLevel, long now) throws Exception {
        if (spec == null) {
            throw new IllegalArgumentException("spec is null");
        }
        final String serviceId = serviceIdForSlot(slot);
        final FluidTemplateSpec.TravelMeta m = spec.travelMeta;
        final boolean isFlight = m != null && m.isFlight;
        final String statusTitle = (m != null && !m.statusTitle.isEmpty())
                ? m.statusTitle
                : (!spec.legacyB1.isEmpty() ? spec.legacyB1 : safe(title));
        final int statusColor = (m != null && m.statusColor != 0) ? m.statusColor : 0xFF4DA3FF;
        final String number = m != null ? m.number : "";
        final String date = m != null ? m.date : "";
        final String depStation = m != null ? m.depStation : "";
        final String arrStation = m != null ? m.arrStation : "";
        final String depTime = m != null ? m.depTime : "";
        final String arrTime = m != null ? m.arrTime : "";
        final String gateValue = m != null ? m.gateValue : "";
        final String seatValue = m != null ? m.seatValue : "";

        final String headline = !spec.legacyB1.isEmpty() ? spec.legacyB1
                : (!depStation.isEmpty() && !arrStation.isEmpty()
                ? (depStation + " → " + arrStation) : statusTitle);

        String sub1 = spec.legacyC1;
        String sub2 = spec.legacyC2;
        int sub1Color = 0xCCFFFFFF;
        int sub2Color = 0xFF66C7FF;
        for (FluidTemplateSpec.TextItem item : spec.texts) {
            if (item == null || item.level == null) {
                continue;
            }
            if ("subTitle1".equals(item.level)) {
                sub1 = item.text == null ? "" : item.text.trim();
                if (item.color != 0) sub1Color = item.color;
            } else if ("subTitle2".equals(item.level)) {
                sub2 = item.text == null ? "" : item.text.trim();
                if (item.color != 0) sub2Color = item.color;
            }
        }

        final String indText = safe(spec.indicatorText);
        final String indRight = safe(spec.indicatorRightText);
        final int indRightColor = spec.indicatorRightColor != 0
                ? spec.indicatorRightColor : 0xFFFFD166;

        byte[] miniBytes = null;
        for (FluidTemplateSpec.ImageItem img : spec.images) {
            if (img == null || img.level == null || img.bytes == null || img.bytes.length == 0) {
                continue;
            }
            if ("A1".equals(img.level) || "D1".equals(img.level) || "icon".equals(img.level)) {
                miniBytes = img.bytes;
                if ("A1".equals(img.level)) {
                    break;
                }
            }
        }

        final boolean ended = statusTitle.contains("已到达") || statusTitle.contains("已结束")
                || statusTitle.contains("已取消") || statusTitle.contains("已退票")
                || statusTitle.contains("退票成功") || statusTitle.contains("已降落");

        final String resolvedTitle = statusTitle.isEmpty() ? (isFlight ? "航班提醒" : "行程提醒") : statusTitle;

        final String subLine = sub2.isEmpty() ? sub1 : (sub1 + " " + sub2);
        final JSONObject ui = new JSONObject();
        ui.put("capsuleLeftText", indText);
        ui.put("capsuleRightText", indRight);
        ui.put("cardBgColor", "#FF0A2F52");
        ui.put("statusTitle", resolvedTitle);
        ui.put("headline", headline);
        ui.put("sub1", sub1);
        ui.put("sub2", sub2);
        ui.put("hasSub2", !sub2.isEmpty());
        ui.put("subLine", subLine);
        ui.put("cardIcon", "assets/images/logo.png");
        ui.put("isDoubleLine", !(sub1.isEmpty() && sub2.isEmpty()));
        ui.put("primaryInfo", resolvedTitle);
        ui.put("secondaryInfo", subLine);
        ui.put("title", resolvedTitle);
        ui.put("info", number);
        ui.put("startTime", depTime);
        ui.put("startPlace", depStation);
        ui.put("endTime", arrTime);
        ui.put("arrivePlace", arrStation);
        ui.put("boardingGateValue", gateValue);
        ui.put("seatValue", seatValue);
        ui.put("notificationLine1", resolvedTitle);
        ui.put("notificationLine2", subLine);
        ui.put("serviceId", serviceId);
        if (ended) {
            ui.put("ended", true);
        }

        final boolean alert = notifyLevel == 1;
        final String fp = serviceId + "|" + dataSourcePkg + "|" + ui.toString()
                + "|" + indText + "|" + indRight
                + (alert ? ("|vib=1|" + now) : "");

        final JSONObject options = new JSONObject();
        options.put("pageId", PAGE_INDEX);
        options.put("isMilestone", true);
        options.put("grade", 4);
        options.put("requestHideStatusBar", false);
        options.put("importance", 4);
        options.put("dataSourcePkgName", safe(dataSourcePkg));
        options.put("remind_type", alert ? 1 : 0);
        options.put("should_focus", alert);
        options.put("focus_timestamp", now);

        final JSONObject root = new JSONObject();
        root.put("timestamp", now);
        root.put("options", options);
        root.put("ui_data", ui);

        final IndicatorOverride ov = new IndicatorOverride(
                slot, serviceId, dataSourcePkg, isFlight,
                resolvedTitle, statusColor,
                number, date,
                depStation, arrStation,
                depTime, arrTime,
                headline, sub1, sub1Color, sub2, sub2Color,
                miniBytes,
                indText, 0xFFFFFFFF, indRight, indRightColor,
                notifyLevel, BG_START, BG_END,
                spec, safe(title), safe(body), fp);
        return new Result(root.toString(), fp, ov);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
