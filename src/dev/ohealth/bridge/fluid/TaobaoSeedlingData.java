package dev.ohealth.bridge.fluid;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;

/**
 * Native Taobao flash-buy card payload mapped to the official OPPO Lite UPK
 * ({@code 536878642}, {@code 淘宝闪购履约卡 1.4.17}).
 */
final class TaobaoSeedlingData {
    static final String SERVICE_ID = "536878642";
    static final String PACKAGE_NAME = "com.taobao.taobao";
    static final String PAGE_INDEX = "pages/index";
    private static final Pattern CLOCK = Pattern.compile("(?<!\\d)([01]?\\d|2[0-3])[:：]([0-5]\\d)(?!\\d)");
    private static final Pattern COUNTDOWN_ARRIVAL = Pattern.compile(
            "(\\d{1,3})\\s*分钟\\s*(?:后|之后)?\\s*(?:可)?送达");
    private static final Pattern CLICK_ACTION_NOISE = Pattern.compile(
            "^(?:请)?(?:点击|轻点|点此)?(?:查看|进入|打开)(?:订单)?(?:详情|进度|物流|状态)?[！!。.]*$");

    static boolean isClickActionNoise(String value) {
        final String trimmed = safe(value).trim();
        return !trimmed.isEmpty() && CLICK_ACTION_NOISE.matcher(trimmed).matches();
    }

    private TaobaoSeedlingData() {
    }

    /** 仅用于淘宝外卖双行模板。提示语、地址和取餐信息留在详情中。 */
    static String shopFromSubContent(String value, FocusData focus) {
        if (value.isEmpty() || value.equals(focus.title) || value.equals(focus.content)
                || value.equals(focus.islandLeftText) || value.equals(focus.islandRightText)
                || isTerminalText(value) || CLOCK.matcher(value).find()
                || value.matches("(?s).*(?:请|电话|地址|备注|门口|放在|联系|订单|尾号|取[餐货件]码|验证码|"
                + "骑士|骑手|配送中|已接单|已取货|送达|预计|分钟|剩余|距离|\\d{5,}|[\\r\\n]|://).*")) {
            return "";
        }
        return value;
    }

    static Result build(FocusData focus, String notificationKey) {
        return build(focus, notificationKey, System.currentTimeMillis());
    }

    static Result build(FocusData focus, String notificationKey, long now) {
        return focus == null ? null : buildFrame(focus, null, notificationKey, now);
    }

    /** 原始焦点通知决定订单状态。公开版只为缺失的显示字段提供补充。 */
    static Result buildPrivate(FocusData source, FocusData visible,
                               String notificationKey, long now) {
        if (!privateIsFlash(source, visible)) return null;
        if (source == null) return build(visible, notificationKey, now);
        return buildFrame(source, visible != null && visible.isFoodDelivery() ? visible : null,
                notificationKey, now);
    }

    private static Result buildFrame(FocusData source, FocusData fallback, String key, long now) {
        int progress = clampProgress(source.progress);
        boolean ended = isEnded(source, progress);
        boolean delivered = !ended && isDelivered(source, progress);
        if (ended || delivered || (fallback != null
                && (isEnded(fallback, fallback.progress) || isDelivered(fallback, fallback.progress)))) {
            fallback = null;
        }

        String title = firstNonNoise(source.title, source.content, source.subTitle);
        if (title.isEmpty() && fallback != null) {
            title = firstNonNoise(fallback.title, fallback.content, fallback.subTitle);
        }
        title = firstNonEmpty(title, source.cancelled ? "订单已取消" : "淘宝闪购");
        String subtitle = details(source, title);
        if (subtitle.isEmpty() && fallback != null) subtitle = details(fallback, title);

        String status = islandStatus(source);
        Eta eta = (ended || delivered) ? Eta.EMPTY : arrivalTime(source);
        String brandName = firstNonEmpty(source.brandName,
                fallback != null ? fallback.brandName : "");
        if (fallback != null) {
            if (status.isEmpty()) status = islandStatus(fallback);
            if (eta == Eta.EMPTY) eta = arrivalTime(fallback);
            if (progress < 0) progress = clampProgress(fallback.progress);
        }
        if (delivered && progress >= 0 && progress < 100) {
            progress = 100;
        }
        if (ended && !isTerminalText(status)) {
            status = source.cancelled ? "已取消" : isCancelTerminalText(title) ? title : "已结束";
        } else if (delivered && !isDeliveredText(status)) {
            status = isDeliveredText(title) ? title : "已送达";
        }
        final String detail = (ended || delivered) ? status
                : joinDetails("", status, eta.fullText, progress < 0 ? "" : progress + "%");
        final String secondary = secondaryInfo(eta.fullText, progress,
                firstNonEmpty(subtitle, status, "淘宝闪购"), ended || delivered);
        return result(key, now, title, subtitle, status, eta.shortText, eta.fullText,
                brandName, progress, ended, detail, title, secondary);
    }

    private static String details(FocusData data, String title) {
        return joinDetails(title, data.subTitle, data.content, data.subContent,
                data.desc1, data.highlightContent, data.highlightTitle);
    }

    private static String islandStatus(FocusData data) {
        if (!data.islandLeftText.isEmpty()) return data.islandLeftText;
        // 通用解析器可能把岛右时间同时写入 islandText，不把时间误当配送阶段。
        String text = firstNonEmpty(data.islandText, data.islandRightText);
        if (CLOCK.matcher(text).find() || text.contains("分钟")) return "";
        return text;
    }

    static boolean privateIsFlash(FocusData privateFocus, FocusData publicFocus) {
        return (privateFocus != null && privateFocus.isFoodDelivery())
                || (publicFocus != null && publicFocus.isFoodDelivery());
    }

    static String allText(FocusData focus) {
        return safe(focus.title) + "|" + safe(focus.subTitle) + "|"
                + safe(focus.content) + "|" + safe(focus.subContent) + "|"
                + safe(focus.desc1) + "|" + safe(focus.highlightTitle) + "|"
                + safe(focus.highlightContent) + "|" + safe(focus.islandText) + "|"
                + safe(focus.islandLeftText) + "|" + safe(focus.islandRightText);
    }

    /** 仅取消、关闭或全额退款才触发 3 秒短终态自动撤卡；已送达跟随手机通知生命周期。 */
    static boolean isEnded(FocusData focus, int progress) {
        if (focus == null) {
            return false;
        }
        if (focus.cancelled) {
            return true;
        }
        final String text = allText(focus);
        if (isCancelTerminalText(text)) {
            return true;
        }
        if (isProtectedLiveText(text)) {
            return false;
        }
        return isRefundTerminalText(text);
    }

    /** 已送达/已完成保留在手表上显示，直到手机超级岛通知消失或划掉（保底 30 分钟）。 */
    static boolean isDelivered(FocusData focus, int progress) {
        if (focus == null || focus.cancelled) {
            return false;
        }
        final String text = allText(focus);
        if (isDeliveredText(text)) {
            return true;
        }
        if (isProtectedLiveText(text)) {
            return false;
        }
        return progress >= 100;
    }

    /**
     * Wording that still belongs to a live after-sales / cancellation request.
     * Even a delivery progress value of 100 must not end these states.
     */
    static boolean isProtectedLiveText(String text) {
        final String value = safe(text);
        return value.contains("部分退款") || value.contains("取消申请")
                || value.contains("退款申请") || value.contains("申请退款");
    }

    /**
     * Only unambiguous terminal wording.  In particular capability/request
     * phrases such as "可取消", "申请退款" and "部分退款" are live orders.
     */
    static boolean isTerminalText(String text) {
        final String value = safe(text);
        if (isCancelTerminalText(value) || isDeliveredText(value)) {
            return true;
        }
        return !isProtectedLiveText(value) && isRefundTerminalText(value);
    }

    static boolean isDeliveredText(String text) {
        final String value = safe(text);
        final boolean conditionalCompletion = value.contains("完成后可")
                || value.contains("完成后才能");
        return value.contains("已送达") || value.contains("已签收")
                || (!conditionalCompletion
                && (value.contains("订单已完成") || value.contains("配送已完成")
                || value.contains("已完成配送") || value.contains("已完成送达")
                || value.contains("配送完成")));
    }

    static boolean isCancelTerminalText(String text) {
        final String value = safe(text);
        return value.contains("已结束")
                || value.contains("订单已取消")
                || value.contains("取消成功") || value.contains("已关闭");
    }

    static boolean isRefundTerminalText(String text) {
        final String value = safe(text);
        return value.contains("已全额退款") || value.contains("全额退款成功")
                || value.contains("订单退款成功") || value.contains("退款已完成");
    }

    static int clampProgress(int progress) {
        if (progress < 0) {
            return -1;
        }
        return Math.max(0, Math.min(100, progress));
    }

    private static String secondaryInfo(String etaText, int progress,
                                        String fallback, boolean ended) {
        if (ended) return firstNonEmpty(fallback, "已结束");
        StringBuilder out = new StringBuilder();
        if (etaText != null && !etaText.isEmpty()) out.append(etaText);
        if (progress >= 0) {
            if (out.length() > 0) out.append(" · ");
            out.append("进度 ").append(progress).append('%');
        }
        return out.length() == 0 ? safe(fallback) : out.toString();
    }

    /** 小岛右侧允许纯时钟，正文只接受明确标为送达的时间。 */
    static Eta arrivalTime(FocusData focus) {
        String[] fields = {focus.islandRightText, focus.islandText, focus.title,
                focus.subTitle, focus.content, focus.subContent, focus.desc1, focus.highlightContent};
        for (int i = 0; i < fields.length; i++) {
            String text = safe(fields[i]).trim();
            Matcher clock = CLOCK.matcher(text);
            while (clock.find()) {
                String before = text.substring(0, clock.start()).trim();
                String after = text.substring(clock.end()).trim();
                if (after.matches("^(前|左右|后)?\\s*送达.*")
                        || before.matches(".*送达(时间)?[：:]?$")
                        || (i == 0 && after.isEmpty() && (before.isEmpty() || "预计".equals(before)))) {
                    String time = clock.group(1) + ":" + clock.group(2);
                    return new Eta(time, time + "送达");
                }
            }
            Matcher arrival = COUNTDOWN_ARRIVAL.matcher(text);
            if (arrival.find()) {
                String minutes = arrival.group(1) + "分钟";
                return new Eta(minutes, "预计" + minutes + "后送达");
            }
        }
        return Eta.EMPTY;
    }

    private static Result result(String notificationKey, long now, String title, String subtitle,
                                 String status, String eta, String etaText, String brandName,
                                 int progress, boolean ended, String detail, String primaryInfo,
                                 String secondaryInfo) {
        try {
            final boolean genericTitle = title.isEmpty() || "淘宝闪购".equals(title);
            final String fluidTitle = (!genericTitle || status.isEmpty()) ? title : status;
            String fluidContent = subtitle.equals(fluidTitle) ? "" : subtitle;
            if (fluidContent.isEmpty() && !etaText.isEmpty() && !fluidTitle.contains(etaText)) {
                fluidContent = etaText;
            }
            if (fluidContent.isEmpty() && !status.isEmpty() && !fluidTitle.contains(status)) {
                fluidContent = status;
            }
            if (!brandName.isEmpty() && !fluidContent.contains(brandName)
                    && !fluidTitle.contains(brandName)) {
                fluidContent = fluidContent.isEmpty()
                        ? brandName : (fluidContent + " · " + brandName);
            }
            final String capsuleTitle = status.isEmpty() ? fluidTitle : status;
            final boolean duplicateEta = !eta.isEmpty()
                    && (eta.equals(capsuleTitle) || capsuleTitle.contains(eta));
            final boolean showCapsuleIcon = eta.isEmpty() || duplicateEta;
            final String capsuleContent = showCapsuleIcon
                    ? (duplicateEta ? eta : capsuleTitle)
                    : eta;
            final boolean showProgress = !ended && progress >= 0 && progress <= 100;
            final int currentProgress = showProgress ? progress : 0;
            final int currentStep = currentProgress >= 50 ? 2 : 1;
            final int fluidProgress = currentProgress >= 50
                    ? (currentProgress - 50) * 2
                    : currentProgress * 2;

            final JSONObject ui = new JSONObject();
            // 保留诊断与兼容字段
            ui.put("title", title);
            ui.put("subtitle", subtitle);
            ui.put("brandName", brandName);
            ui.put("status", status);
            ui.put("eta", eta);
            ui.put("etaText", etaText);
            ui.put("progress", progress);
            ui.put("progressText", progress < 0 ? "" : progress + "%");
            ui.put("ended", ended);
            ui.put("detail", detail);
            ui.put("primaryInfo", primaryInfo);
            ui.put("secondaryInfo", secondaryInfo);
            ui.put("scene", "foodDelivery");
            // 官方 536878642 pages/index.json 与 seedling.js 字段映射
            ui.put("fluidTitle", fluidTitle);
            ui.put("fluidContent", fluidContent);
            ui.put("cardTitle", fluidTitle);
            ui.put("cardContent", fluidContent);
            ui.put("cardStatus", fluidTitle);
            ui.put("cardStatusDesc", fluidContent);
            ui.put("capsuleTitle", capsuleTitle);
            ui.put("capsuleContent", capsuleContent);
            ui.put("showCapsuleIcon", showCapsuleIcon);
            ui.put("isShowFluidProgress", showProgress);
            ui.put("currentProgress", currentProgress);
            ui.put("middleCardProgress", currentProgress);
            ui.put("currentStep", currentStep);
            ui.put("fluidProgress", fluidProgress);
            ui.put("progressTabContent", new JSONArray(Arrays.asList("接单", "取货", "送达")));
            ui.put("isShowFluidButton", false);
            ui.put("goodsImage", "");
            ui.put("buttonText", "");
            ui.put("voiceLabel", "");

            final JSONObject options = new JSONObject();
            options.put("pageId", PAGE_INDEX);
            options.put("isMilestone", true);
            options.put("grade", 4);
            options.put("requestHideStatusBar", false);
            options.put("importance", 4);
            options.put("dataSourcePkgName", PACKAGE_NAME);
            options.put("remind_type", 0);
            options.put("should_focus", false);
            options.put("focus_timestamp", now);

            final JSONObject root = new JSONObject();
            root.put("timestamp", now);
            root.put("options", options);
            root.put("ui_data", ui);

            final String key = safe(notificationKey);
            final String fingerprint = SERVICE_ID + "|" + PACKAGE_NAME + "|"
                    + key + "|" + ui.toString();
            return new Result(root.toString(), fingerprint, ended);
        } catch (Throwable t) {
            return null;
        }
    }

    static String firstNonEmpty(String... values) {
        if (values == null) {
            return "";
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value;
            }
        }
        return "";
    }

    static String firstNonNoise(String... values) {
        if (values == null) {
            return "";
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty() && !isClickActionNoise(value)) {
                return value;
            }
        }
        return "";
    }

    /** Join distinct raw detail fields in priority order, skipping the title. */
    static String joinDetails(String exclude, String... values) {
        if (values == null) {
            return "";
        }
        final String skip = safe(exclude).trim();
        final StringBuilder out = new StringBuilder();
        for (String raw : values) {
            final String value = safe(raw).trim();
            if (value.isEmpty()) {
                continue;
            }
            if (isClickActionNoise(value)) {
                continue;
            }
            if (!skip.isEmpty() && (skip.equals(value) || skip.contains(value))) {
                continue;
            }
            final String current = out.toString();
            if (!current.isEmpty()) {
                if (current.contains(value)) {
                    continue;
                }
                if (value.contains(current)) {
                    out.setLength(0);
                    out.append(value);
                    continue;
                }
                out.append(" · ");
            }
            out.append(value);
        }
        return out.toString();
    }

    static String safe(String value) {
        return value == null ? "" : value;
    }

    static final class Eta {
        final String shortText;
        final String fullText;
        static final Eta EMPTY = new Eta("", "");

        Eta(String shortText, String fullText) {
            this.shortText = shortText;
            this.fullText = fullText;
        }
    }

    static final class Result {
        final String json;
        final String fingerprint;
        final boolean ended;

        Result(String json, String fingerprint, boolean ended) {
            this.json = json;
            this.fingerprint = fingerprint;
            this.ended = ended;
        }
    }
}
