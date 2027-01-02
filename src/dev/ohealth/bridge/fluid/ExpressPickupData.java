package dev.ohealth.bridge.fluid;

import org.json.JSONObject;

import java.util.Base64;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;

/**
 * 快递取件码自建 Standard 手表模板（536878933 / expressPickup）的 ui_data 构造器。
 *
 * <p>保留误判终态防护（排除 rvTexts/subContent 按钮与免责提示）与业务边界隔离
 * （绝不劫持取餐码/取单码、淘宝闪购 foodDelivery、打车/导航通知）。</p>
 */
final class ExpressPickupData {
    static final String SERVICE_ID = "536878933";
    static final String DATA_SOURCE_PKG = "com.heytap.health:express";
    static final String PAGE_INDEX = "pages/index";
    static final String SCENE = "expressPickup";
    private static final int MAX_ICON_PNG_BYTES = 65000;
    private static final int MAX_PRODUCT_WEBP_BYTES = 140000;
    private static final int MAX_PRODUCT_PNG_BYTES = 48000;

    private static final String[] STRONG_PICKUP_KEYWORDS = {
            "取件码", "待取件", "取件", "开柜", "丰巢", "驿站", "快递柜", "自提柜", "取件柜",
            "妈妈驿站", "兔喜", "熊猫快收", "驿收发", "近邻宝", "速递易", "蜜蜂箱", "代收点",
            "已放至", "已放入", "已存放", "已投递", "已到驿站", "已到柜", "请凭取件",
            "已取件", "已取出", "已自提", "已签收"
    };

    private static final String[] EXPRESS_KEYWORDS = {
            "快递", "包裹", "顺丰", "中通", "圆通", "申通", "韵达", "极兔",
            "京东快递", "京东物流", "德邦", "邮政", "EMS", "ems", "菜鸟", "丰巢",
            "驿站", "派送", "取件"
    };

    private static final String[] MEAL_OR_TEA_KEYWORDS = {
            "取餐", "取单", "制作中", "已出餐", "请取餐", "等待商家接单", "商家已接单",
            "骑手", "外卖", "堂食", "咖啡", "奶茶", "冰美式", "茶饮",
            "瑞幸", "星巴克", "蜜雪", "霸王茶姬", "喜茶", "奈雪", "茶百道", "古茗",
            "库迪", "麦当劳", "肯德基", "汉堡"
    };

    private static final String[] CABINET_KEYWORDS = {
            "丰巢", "快递柜", "自提柜", "取件柜", "近邻宝", "速递易", "蜜蜂箱", "格口", "开柜"
    };

    private static final String[] ENDED_KEYWORDS = {
            "已签收", "已取件", "已取出", "已自提", "订单已取消", "取消成功", "已关闭"
    };

    private static final String[] HEADLINE_ENDED_KEYWORDS = {
            "已签收", "已取出", "已自提", "包裹已取件", "快件已取件", "快递已取件",
            "订单已取消", "取消成功", "已关闭"
    };

    private static final String[] ACTIVE_PICKUP_SIGNALS = {
            "待取件", "取件码", "开柜码", "取货码", "自提码", "提货码",
            "请凭", "请前往", "请到", "已放至", "已放入", "已存放", "已投递",
            "已到驿站", "已到柜"
    };

    private static final Pattern DISCLAIMER_RE = Pattern.compile(
            "(?:如|若|如果|如您|若您)(?:已|已经)?(?:取件|取出|自提|签收)");

    private static final String STATION_SUFFIX_PATTERN =
            "(?:[·•・]|[ \\t]+(?!取件码|开柜码|取货码|自提码|提货码|请留意|请凭|请到|待取件|已取件|已取出|已自提|已签收|领取|凭码))[^，。；,;、\\n]{1,24}";

    private static final Pattern STATION_RE = Pattern.compile(
            "(?:已(?:放至|放入|存放(?:在|于)?|投递(?:至|到)?|到达|到)|请前往|前往|在|位于)"
                    + "\\s*([^，。；,;、\\n]{2,30}?(?:驿站|快递柜|自提柜|取件柜|丰巢|代收点|生活馆|兔喜|熊猫快收|驿收发|近邻宝|速递易|蜜蜂箱|快递服务中心|快递中心店|快递中心|快递服务站|快递服务点|快递超市|快递站|快递点|收发中心|取件中心|服务站|服务点|收发室|自提点|门卫室|传达室|物业|前台|包裹站|快递屋|小邮局|便民点)(?:[（(][^）)]{1,16}[）)])?(?:"
                    + STATION_SUFFIX_PATTERN + ")?)");

    private static final Pattern STATION_DIRECT_RE = Pattern.compile(
            "([^，。；,;、\\s\\n]{0,20}(?:菜鸟驿站|妈妈驿站|丰巢快递柜|丰巢|兔喜生活|兔喜|熊猫快收|驿收发|近邻宝|速递易|蜜蜂箱|快递服务中心|快递中心店|快递中心|快递服务站|快递服务点|快递超市|快递柜|自提柜|取件柜|快递站|快递点|收发中心|取件中心|服务站|服务点|收发室|门卫室|传达室|物业|前台|包裹站|快递屋|小邮局|便民点|驿站|代收点|自提点)(?:[（(][^）)]{1,16}[）)])?(?:[·•・][^，。；,;、\\s\\n]{1,24})?)");

    private static final Pattern STATION_FIELD_RE = Pattern.compile(
            "([^，。；,;、\\s\\n]{0,20}(?:菜鸟驿站|妈妈驿站|丰巢快递柜|丰巢|兔喜生活|兔喜|熊猫快收|驿收发|近邻宝|速递易|蜜蜂箱|快递服务中心|快递中心店|快递中心|快递服务站|快递服务点|快递超市|快递柜|自提柜|取件柜|快递站|快递点|收发中心|取件中心|服务站|服务点|收发室|门卫室|传达室|物业|前台|包裹站|快递屋|小邮局|便民点|驿站|代收点|自提点)(?:[（(][^）)]{1,16}[）)])?(?:"
                    + STATION_SUFFIX_PATTERN + ")?)");

    private static final Pattern PICKUP_CODE_LABELED_RE = Pattern.compile(
            "(?:取件码|开柜码|取货码|自提码|提货码|凭码)[：:\\s#为是]*([A-Za-z0-9]+(?:-[A-Za-z0-9]+){0,4})(?![A-Za-z0-9_-]|[:：][0-9])");

    private ExpressPickupData() {
    }

    static boolean isCandidatePackage(String pkg) {
        return pkg != null && !pkg.isEmpty()
                && !Config.TARGET_PKG.equals(pkg)
                && !Config.MODULE_PKG.equals(pkg)
                && !AmapRouteSource.AMAP_PACKAGE.equals(pkg)
                && !BaiduTransitHook.BAIDU_MAP_PKG.equals(pkg)
                && !"me.ele".equals(pkg)
                && !"com.sankuai.meituan".equals(pkg)
                && !"com.sankuai.meituan.takeoutnew".equals(pkg);
    }

    static boolean isExpressPickup(String pkg, FocusData focus, String title, String text) {
        if (!isCandidatePackage(pkg)) {
            return false;
        }
        if (focus != null && (focus.isFoodDelivery() || focus.isCarHailing()
                || focus.isVerificationCode())) {
            return false;
        }
        if (focus != null && (focus.isMemoryLockerIsland()
                || focus.isMemoryMealIsland()
                || focus.isQueueIsland()
                || focus.isMemoryCalendarIsland())) {
            return false;
        }
        if (focus != null && focus.isMemoryBusiness()) {
            String left = clean(focus.islandLeftText);
            if (left.contains("取餐") || left.contains("取单")
                    || left.contains("排队") || left.contains("排号")
                    || left.contains("寄存") || left.contains("储物")
                    || left.contains("存包") || left.contains("日程")) {
                return false;
            }
        }
        String combined = combineTexts(focus, title, text);
        if (combined.isEmpty()) {
            return false;
        }
        if (focus != null && focus.isMemoryBusiness() && !focus.isMemoryDeliveryIsland()) {
            String left = clean(focus.islandLeftText);
            if (!left.isEmpty() && !left.contains("取件") && !left.contains("开柜")
                    && !left.contains("快递") && !left.contains("取货") && !left.contains("自提")
                    && containsAny(combined, MEAL_OR_TEA_KEYWORDS)) {
                return false;
            }
        }
        if (combined.contains("寄存柜") || combined.contains("储物柜") || combined.contains("存包柜")) {
            return false;
        }
        boolean hasStrong = containsAny(combined, STRONG_PICKUP_KEYWORDS)
                || (focus != null && focus.isMemoryDeliveryIsland());
        if (combined.contains("验证码") && !hasStrong) {
            return false;
        }
        boolean hasExpress = hasStrong || containsAny(combined, EXPRESS_KEYWORDS);
        boolean hasMeal = containsAny(combined, MEAL_OR_TEA_KEYWORDS);
        if (hasMeal && !hasStrong) {
            return false;
        }
        if (!hasExpress) {
            return false;
        }
        if (hasStrong) {
            return true;
        }
        return !extractPickupCode(focus, title, text).isEmpty();
    }

    static boolean isEnded(FocusData source, String combinedText) {
        if (source != null && source.cancelled) {
            return true;
        }
        String sanitized = stripDisclaimer(combinedText);
        return containsAny(sanitized, ENDED_KEYWORDS);
    }

    static boolean isEnded(FocusData source, String rawTitle, String rawText, String pickupCode) {
        if (source != null && source.cancelled) {
            return true;
        }
        String primaryStatus = stripDisclaimer(combinePrimaryStatus(source, rawTitle, rawText));
        if (primaryStatus.isEmpty()) {
            return false;
        }
        String headline = stripDisclaimer(combineHeadline(source, rawTitle));
        if (containsAny(headline, HEADLINE_ENDED_KEYWORDS) && !headline.contains("待取件")) {
            return true;
        }
        if (containsAny(primaryStatus, ACTIVE_PICKUP_SIGNALS)
                || (pickupCode != null && !pickupCode.isEmpty())) {
            return false;
        }
        return containsAny(primaryStatus, ENDED_KEYWORDS);
    }

    private static String stripDisclaimer(String text) {
        if (text == null || text.isEmpty()) return "";
        return DISCLAIMER_RE.matcher(text).replaceAll("");
    }

    private static String combinePrimaryStatus(FocusData focus, String title, String text) {
        StringBuilder sb = new StringBuilder();
        append(sb, title);
        append(sb, text);
        if (focus != null) {
            append(sb, focus.title);
            append(sb, focus.subTitle);
            append(sb, focus.content);
            append(sb, focus.islandLeftText);
            append(sb, focus.islandRightText);
            append(sb, focus.islandText);
        }
        return sb.toString();
    }

    private static String combineHeadline(FocusData focus, String title) {
        StringBuilder sb = new StringBuilder();
        append(sb, title);
        if (focus != null) {
            append(sb, focus.title);
            append(sb, focus.islandLeftText);
        }
        return sb.toString();
    }

    static Result build(FocusData focus, String title, String text, String pkg,
                        String notificationKey) {
        return build(focus, title, text, pkg, notificationKey, System.currentTimeMillis(), null);
    }

    static Result build(FocusData focus, String title, String text, String pkg,
                        String notificationKey, long now) {
        return build(focus, title, text, pkg, notificationKey, now, null);
    }

    static Result build(FocusData focus, String title, String text, String pkg,
                        String notificationKey, long now, byte[] islandIconPng) {
        return build(focus, title, text, pkg, notificationKey, now, islandIconPng, null, null);
    }

    static Result build(FocusData focus, String title, String text, String pkg,
                        String notificationKey, long now, byte[] islandIconPng,
                        byte[] productWebp, byte[] productStaticPng) {
        if (!isExpressPickup(pkg, focus, title, text)) {
            return null;
        }
        return buildFrame(focus, null, title, text, pkg, notificationKey, now,
                islandIconPng, productWebp, productStaticPng, null);
    }

    static Result buildWithCardIcon(FocusData focus, String title, String text, String pkg,
                                    String notificationKey, long now,
                                    byte[] islandIconPng, byte[] cardIconPng) {
        if (!isExpressPickup(pkg, focus, title, text)) {
            return null;
        }
        return buildFrame(focus, null, title, text, pkg, notificationKey, now,
                islandIconPng, null, null, cardIconPng);
    }

    static Result buildPrivate(FocusData source, FocusData visible,
                               String title, String text, String pkg,
                               String notificationKey, long now) {
        return buildPrivate(source, visible, title, text, pkg, notificationKey, now,
                null, null, null);
    }

    static Result buildPrivate(FocusData source, FocusData visible,
                               String title, String text, String pkg,
                               String notificationKey, long now, byte[] islandIconPng) {
        return buildPrivate(source, visible, title, text, pkg, notificationKey, now,
                islandIconPng, null, null);
    }

    static Result buildPrivate(FocusData source, FocusData visible,
                               String title, String text, String pkg,
                               String notificationKey, long now, byte[] islandIconPng,
                               byte[] productWebp, byte[] productStaticPng) {
        return buildPrivateInternal(source, visible, title, text, pkg, notificationKey, now,
                islandIconPng, productWebp, productStaticPng, null);
    }

    static Result buildPrivateWithCardIcon(FocusData source, FocusData visible,
                                           String title, String text, String pkg,
                                           String notificationKey, long now,
                                           byte[] islandIconPng, byte[] cardIconPng) {
        return buildPrivateInternal(source, visible, title, text, pkg, notificationKey, now,
                islandIconPng, null, null, cardIconPng);
    }

    private static Result buildPrivateInternal(FocusData source, FocusData visible,
                                               String title, String text, String pkg,
                                               String notificationKey, long now,
                                               byte[] islandIconPng, byte[] productWebp,
                                               byte[] productStaticPng, byte[] cardIconPng) {
        boolean srcMatch = source != null && isExpressPickup(pkg, source, title, text);
        boolean visMatch = visible != null && isExpressPickup(pkg, visible, title, text);
        if (!srcMatch && !visMatch) {
            if (isExpressPickup(pkg, null, title, text)) {
                return buildFrame(null, null, title, text, pkg, notificationKey, now,
                        islandIconPng, productWebp, productStaticPng, cardIconPng);
            }
            return null;
        }
        if (source == null) {
            return buildFrame(visible, null, title, text, pkg, notificationKey, now,
                    islandIconPng, productWebp, productStaticPng, cardIconPng);
        }
        if (!srcMatch) {
            return buildFrame(visible, null, title, text, pkg, notificationKey, now,
                    islandIconPng, productWebp, productStaticPng, cardIconPng);
        }
        return buildFrame(source, visMatch ? visible : null, title, text, pkg, notificationKey,
                now, islandIconPng, productWebp, productStaticPng, cardIconPng);
    }

    private static Result buildFrame(FocusData source, FocusData fallback,
                                     String rawTitle, String rawText,
                                     String pkg, String key, long now,
                                     byte[] islandIconPng, byte[] productWebp,
                                     byte[] productStaticPng, byte[] cardIconPng) {
        String combinedSource = combineTexts(source, rawTitle, rawText);
        String combinedFallback = fallback == null ? "" : combineTexts(fallback, "", "");
        String combinedAll = combinedFallback.isEmpty()
                ? combinedSource : combinedSource + " " + combinedFallback;

        String pickupCode = extractPickupCode(source, rawTitle, rawText);
        if (pickupCode.isEmpty() && fallback != null) {
            pickupCode = extractPickupCode(fallback, "", "");
        }

        boolean ended = isEnded(source, rawTitle, rawText, pickupCode);
        String endedStatus = ended
                ? endedLabel(source, combinePrimaryStatus(source, rawTitle, rawText)) : "";

        String station = extractStationFromFields(source, fallback, rawTitle, rawText, pickupCode);
        if (station.isEmpty()) {
            station = extractStation(combinedSource);
        }
        if (station.isEmpty() && fallback != null) {
            station = extractStation(combinedFallback);
        }
        if (station.isEmpty() && source != null && source.isMemoryBusiness()) {
            station = extractMemoryStationFallback(source, rawText, pickupCode);
        }

        String carrier = detectCarrier(pkg, source, fallback, combinedAll);
        boolean isCabinet = containsAny(combinedAll, CABINET_KEYWORDS);
        String brandLabel = shortBrandLabel(carrier, isCabinet, station, combinedAll);

        String subtitle = buildSubtitle(carrier, station, isCabinet);
        String title = ended ? endedStatus : (!pickupCode.isEmpty() ? pickupCode : "待取件");
        String detail = ended ? endedStatus : buildDetail(subtitle, station, isCabinet);
        String leftText = ended ? endedStatus : brandLabel;
        String rightText = ended ? "" : (!pickupCode.isEmpty() ? pickupCode : "待取件");
        String carrierName = carrierShortName(carrier);
        String pickupLabel = ended ? endedStatus
                : (!carrierName.isEmpty()
                ? (carrierName + " · " + (isCabinet ? "开柜码" : "取件码"))
                : (isCabinet ? "扫码开柜" : "取件码"));
        String capsuleText = ended ? ""
                : (!pickupCode.isEmpty() ? pickupCode : "待取件");
        String accentColor = resolveAccentColorHex(
                source, fallback, carrier, isCabinet, station, combinedAll);
        String[] stationParts = splitStationDot(subtitle);
        String cardHeader = !stationParts[0].isEmpty() ? stationParts[0] : subtitle;
        String detailPart = stripPickupPointPrefix(stationParts[1]);
        String cardDetail = ended ? endedStatus
                : (!detailPart.isEmpty() ? detailPart : pickupLabel);

        String iconB64 = "";
        if (isPng(islandIconPng) && islandIconPng.length <= MAX_ICON_PNG_BYTES) {
            iconB64 = Base64.getEncoder().encodeToString(islandIconPng);
        }
        String cardIconB64 = "";
        if (isPng(cardIconPng) && cardIconPng.length <= MAX_ICON_PNG_BYTES) {
            cardIconB64 = Base64.getEncoder().encodeToString(cardIconPng);
        }
        String productWebpB64 = "";
        if (isWebp(productWebp) && productWebp.length <= MAX_PRODUCT_WEBP_BYTES) {
            productWebpB64 = Base64.getEncoder().encodeToString(productWebp);
        }
        String productPngB64 = "";
        if (isPng(productStaticPng) && productStaticPng.length <= MAX_PRODUCT_PNG_BYTES) {
            productPngB64 = Base64.getEncoder().encodeToString(productStaticPng);
        }

        try {
            JSONObject ui = new JSONObject();
            ui.put("scene", SCENE);
            ui.put("service_id", SERVICE_ID);
            ui.put("title", title);
            ui.put("subtitle", subtitle);
            ui.put("cardHeader", cardHeader);
            ui.put("cardDetail", cardDetail);
            ui.put("detail", detail);
            ui.put("pickupLabel", pickupLabel);
            ui.put("capsuleText", capsuleText);
            ui.put("accentColor", accentColor);
            ui.put("leftText", leftText);
            ui.put("rightText", rightText);
            ui.put("primaryInfo", title);
            ui.put("secondaryInfo", subtitle);
            ui.put("pickupCode", pickupCode);
            ui.put("carrier", carrier);
            ui.put("station", station);
            ui.put("isCabinet", isCabinet);
            ui.put("ended", ended);
            if (!iconB64.isEmpty()) {
                ui.put("islandIconB64", iconB64);
            }
            if (!cardIconB64.isEmpty()) {
                ui.put("cardIconB64", cardIconB64);
            }
            if (!productWebpB64.isEmpty()) {
                ui.put("productWebpB64", productWebpB64);
            }
            if (!productPngB64.isEmpty()) {
                ui.put("productPngB64", productPngB64);
            }

            // 指纹不包含 timeStamp，确保图标或内容变化时刷新，纯时间戳变化不去重重复发卡。
            String fingerprint = SERVICE_ID + "|" + safe(key) + "|" + ui.toString();

            ui.put("timeStamp", now);

            JSONObject options = new JSONObject();
            options.put("pageId", PAGE_INDEX);
            options.put("dataSourcePkgName", DATA_SOURCE_PKG);
            options.put("importance", 4);

            JSONObject root = new JSONObject();
            root.put("options", options);
            root.put("ui_data", ui);
            return new Result(root.toString(), fingerprint, ended, pickupCode, station, carrier,
                    accentColor, capsuleText);
        } catch (Exception e) {
            return null;
        }
    }

    private static String shortBrandLabel(String carrier, boolean isCabinet,
                                          String station, String combinedAll) {
        String carrierName = carrierShortName(carrier);
        if (!carrierName.isEmpty()) return carrierName;
        if (station.contains("丰巢") || combinedAll.contains("丰巢")) return "丰巢";
        if (station.contains("菜鸟") || combinedAll.contains("菜鸟")) return "菜鸟";
        if (station.contains("兔喜") || combinedAll.contains("兔喜")) return "兔喜";
        if (station.contains("妈妈驿站") || combinedAll.contains("妈妈驿站")) return "妈妈";
        return isCabinet ? "快柜" : "取件";
    }

    static String carrierShortName(String carrier) {
        if (carrier == null) return "";
        switch (carrier) {
            case "SF": return "顺丰";
            case "JD": return "京东";
            case "STO": return "申通";
            case "YTO": return "圆通";
            case "ZTO": return "中通";
            case "YD": return "韵达";
            case "JT": return "极兔";
            case "EMS": return "EMS";
            case "POST": return "邮政";
            case "DEPPON": return "德邦";
            default: return "";
        }
    }

    static String resolveAccentColorHex(FocusData source, FocusData fallback,
                                        String carrier, boolean isCabinet,
                                        String station, String combinedAll) {
        int focusColor = source != null ? source.progressColor : 0;
        if (isUsableAccentColor(focusColor)) {
            return formatHex(focusColor);
        }
        int fallbackColor = fallback != null ? fallback.progressColor : 0;
        if (isUsableAccentColor(fallbackColor)) {
            return formatHex(fallbackColor);
        }
        if (carrier != null) {
            switch (carrier) {
                case "STO": return "#FD6802";
                case "YTO": return "#B16AFF";
                case "ZTO": return "#0089FF";
                case "YD": return "#FFB300";
                case "JT": return "#E60012";
                case "SF": return "#E53935";
                case "JD": return "#E1251B";
                case "EMS":
                case "POST": return "#009944";
                case "DEPPON": return "#3B82F6";
                default: break;
            }
        }
        if (station.contains("菜鸟") || combinedAll.contains("菜鸟")) return "#1677FF";
        if (isCabinet || station.contains("丰巢") || combinedAll.contains("丰巢")) return "#FF9800";
        return "#FFD166";
    }

    private static boolean isUsableAccentColor(int color) {
        int rgb = color & 0xFFFFFF;
        return color != 0 && rgb != 0xFFFFFF && rgb != 0x3482FF;
    }

    private static String formatHex(int color) {
        return String.format(Locale.US, "#%06X", color & 0xFFFFFF);
    }

    private static String buildSubtitle(String carrier, String station, boolean isCabinet) {
        if (!station.isEmpty()) {
            return station;
        }
        return isCabinet ? "快递柜" : "取件点";
    }

    private static String buildDetail(String subtitle, String station, boolean isCabinet) {
        if (station.length() > 10) {
            return station;
        }
        return (isCabinet ? "扫码开柜 · " : "待取件 · ") + subtitle;
    }

    static String extractPickupCode(FocusData focus, String title, String text) {
        if (focus != null) {
            String[] direct = {
                    focus.highlightTitle,
                    focus.islandRightText,
                    focus.islandLeftText,
                    title
            };
            for (String candidate : direct) {
                String c = clean(candidate);
                if (PickupCardHelper.looksLikeCode(c) && !isTimeOrShortNumber(c)) {
                    return c;
                }
            }
            if (focus.isMemoryBusiness()) {
                String right = clean(focus.islandRightText);
                if (right.length() >= 2 && right.length() <= 24
                        && right.matches(".*[0-9].*")
                        && !isTimeOrShortNumber(right)
                        && !"取件码".equals(right) && !"待取件".equals(right)
                        && !"已取件".equals(right) && !"已记住".equals(right)
                        && !"记忆中".equals(right)) {
                    return right;
                }
            }
        }
        String combined = combineTexts(focus, title, text);
        Matcher m = PICKUP_CODE_LABELED_RE.matcher(combined);
        while (m.find()) {
            String candidate = m.group(1);
            if (PickupCardHelper.looksLikeCode(candidate) && !isTimeOrShortNumber(candidate)) {
                return candidate;
            }
        }
        String helperLabeled = PickupCardHelper.labeledCode(combined);
        if (!helperLabeled.isEmpty() && !isTimeOrShortNumber(helperLabeled)) {
            return helperLabeled;
        }
        return "";
    }

    private static boolean isTimeOrShortNumber(String token) {
        if (token == null || token.isEmpty()) return true;
        if (token.matches("\\d{1,2}")) return true;
        if (token.matches("\\d{1,2}[:：]\\d{2}")) return true;
        return false;
    }

    private static String extractMemoryStationFallback(FocusData source, String rawText,
                                                         String pickupCode) {
        String[] candidates = {
                source != null ? source.rvViews.get("memory_scene_focus_subtitle") : null,
                source != null ? source.content : null,
                rawText
        };
        for (String raw : candidates) {
            String cand = PickupCardHelper.merchantFromState(raw);
            if (cand.isEmpty() || cand.length() < 2 || cand.length() > 28) {
                continue;
            }
            if (cand.equals(pickupCode)
                    || "请留意取件".equals(cand)
                    || "取件码".equals(cand)
                    || "待取件".equals(cand)
                    || isEnded(null, cand)) {
                continue;
            }
            return cand;
        }
        return "";
    }

    private static String extractStationFromFields(FocusData source, FocusData fallback,
                                                   String rawTitle, String rawText,
                                                   String pickupCode) {
        String[] fields = {
                source != null ? source.rvViews.get("memory_scene_focus_subtitle") : null,
                source != null ? source.subTitle : null,
                source != null ? source.content : null,
                rawTitle,
                rawText,
                fallback != null ? fallback.subTitle : null,
                fallback != null ? fallback.content : null
        };
        for (String field : fields) {
            if (field == null || field.trim().isEmpty()) {
                continue;
            }
            Matcher m = STATION_RE.matcher(field);
            if (m.find()) {
                String candidate = trimStation(m.group(1), pickupCode);
                if (candidate.length() >= 2) {
                    return candidate;
                }
            }
        }
        String best = "";
        for (String field : fields) {
            if (field == null || field.trim().isEmpty()) {
                continue;
            }
            Matcher f = STATION_FIELD_RE.matcher(field);
            if (f.find()) {
                String candidate = trimStation(f.group(1), pickupCode);
                if (candidate.length() >= 2 && candidate.length() > best.length()) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    static String extractStation(String combined) {
        if (combined == null || combined.isEmpty()) return "";
        Matcher m = STATION_RE.matcher(combined);
        if (m.find()) {
            return trimStation(m.group(1), "");
        }
        Matcher d = STATION_DIRECT_RE.matcher(combined);
        if (d.find()) {
            String candidate = trimStation(d.group(1), "");
            if (candidate.length() >= 2) {
                return candidate;
            }
        }
        return "";
    }

    private static String trimStation(String raw, String pickupCode) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceAll("^(?:您的|你的|包裹|快递(?!(?:柜|中心|服务|超市|站|点))|快件|取件码[：:\\s]*[A-Za-z0-9-]*\\s*)", "").trim();
        s = s.replaceAll("^(?:已|被|由|请到|到|至|在|于)", "").trim();
        s = s.replaceAll("[ \\t]+", " ").trim();
        s = s.replaceAll("\\s+(?:请留意.*|请凭.*|待取件|取件码.*|开柜码.*|领取.*)$", "").trim();
        if (pickupCode != null && !pickupCode.isEmpty() && s.endsWith(" " + pickupCode)) {
            s = s.substring(0, s.length() - pickupCode.length() - 1).trim();
        }
        return s;
    }

    private static String detectCarrier(String pkg, FocusData source, FocusData fallback,
                                        String combinedAll) {
        String lowerPkg = pkg == null ? "" : pkg.toLowerCase(Locale.US);
        String lowerAll = combinedAll.toLowerCase(Locale.US);
        String brand = source != null ? clean(source.brandName) : "";
        if (brand.isEmpty() && fallback != null) brand = clean(fallback.brandName);
        String hint = (brand + " " + lowerAll).toLowerCase(Locale.US);
        if ("com.sf.activity".equals(lowerPkg) || hint.contains("顺丰")
                || hint.contains("sfexpress") || hint.contains("sf-express")) {
            return "SF";
        }
        if (hint.contains("申通") || hint.contains("ic_logo_sto")) {
            return "STO";
        }
        if (hint.contains("圆通") || hint.contains("ic_logo_yto")) {
            return "YTO";
        }
        if (hint.contains("中通") || hint.contains("ic_logo_zto")) {
            return "ZTO";
        }
        if (hint.contains("韵达") || hint.contains("ic_logo_yd") || hint.contains("yundaex")) {
            return "YD";
        }
        if (hint.contains("极兔") || hint.contains("jtexpress") || hint.contains("ic_logo_jt")) {
            return "JT";
        }
        if (hint.contains("德邦") || hint.contains("deppon")) {
            return "DEPPON";
        }
        if (hint.contains("ems")) {
            return "EMS";
        }
        if (hint.contains("中国邮政") || hint.contains("邮政") || hint.contains("11183")) {
            return "POST";
        }
        if (hint.contains("京东快递") || hint.contains("京东物流")
                || hint.contains("jdlogistics") || hint.contains("ic_logo_jdl")
                || (hint.contains("京东") && hint.contains("取件"))) {
            return "JD";
        }
        return "";
    }

    private static String endedLabel(FocusData source, String combined) {
        if (source != null && source.cancelled) return "已取消";
        if (combined.contains("已签收")) return "已签收";
        if (combined.contains("已取件")) return "已取件";
        if (combined.contains("已取出")) return "已取出";
        if (combined.contains("已自提")) return "已自提";
        if (combined.contains("订单已取消") || combined.contains("取消成功")) return "已取消";
        if (combined.contains("已关闭")) return "已关闭";
        return "已结束";
    }

    static String combineTexts(FocusData focus, String title, String text) {
        StringBuilder sb = new StringBuilder();
        append(sb, title);
        append(sb, text);
        if (focus != null) {
            append(sb, focus.title);
            append(sb, focus.subTitle);
            append(sb, focus.content);
            append(sb, focus.subContent);
            append(sb, focus.desc1);
            append(sb, focus.highlightTitle);
            append(sb, focus.highlightContent);
            append(sb, focus.islandText);
            append(sb, focus.islandLeftText);
            append(sb, focus.islandRightText);
            append(sb, focus.brandName);
            for (String rv : focus.rvTexts) {
                append(sb, rv);
            }
        }
        return sb.toString();
    }

    static String stripPickupPointPrefix(String text) {
        if (text == null) return "";
        String trimmed = text.trim();
        if (trimmed.startsWith("取件点:") || trimmed.startsWith("取件点：")) {
            return trimmed.substring(4).trim();
        }
        return trimmed;
    }

    static String[] splitStationDot(String text) {
        if (text == null) return new String[]{"", ""};
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return new String[]{"", ""};
        int idx = -1;
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch == '·' || ch == '•' || ch == '・') {
                idx = i;
                break;
            }
        }
        if (idx > 0 && idx < trimmed.length() - 1) {
            String left = trimmed.substring(0, idx).trim();
            String right = trimmed.substring(idx + 1).trim();
            if (!left.isEmpty() && !right.isEmpty()) {
                return new String[]{left, right};
            }
        }
        return new String[]{trimmed, ""};
    }

    static boolean isWebp(byte[] data) {
        return data != null && data.length > 16
                && data[0] == 'R' && data[1] == 'I'
                && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E'
                && data[10] == 'B' && data[11] == 'P';
    }

    private static boolean isPng(byte[] data) {
        return data != null && data.length > 24
                && data[0] == (byte) 137 && data[1] == 80
                && data[2] == 78 && data[3] == 71
                && data[4] == 13 && data[5] == 10
                && data[6] == 26 && data[7] == 10;
    }

    private static void append(StringBuilder sb, String value) {
        if (value == null) return;
        String t = value.trim();
        if (t.isEmpty()) return;
        if (sb.length() > 0) sb.append(' ');
        sb.append(t);
    }

    private static boolean containsAny(String haystack, String[] needles) {
        if (haystack == null || haystack.isEmpty()) return false;
        for (String needle : needles) {
            if (haystack.contains(needle)) return true;
        }
        return false;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    static final class Result {
        final String json;
        final String fingerprint;
        final boolean ended;
        final String pickupCode;
        final String station;
        final String carrier;
        final String accentColor;
        final String capsuleText;

        Result(String json, String fingerprint, boolean ended,
               String pickupCode, String station, String carrier,
               String accentColor, String capsuleText) {
            this.json = json;
            this.fingerprint = fingerprint;
            this.ended = ended;
            this.pickupCode = pickupCode;
            this.station = station;
            this.carrier = carrier;
            this.accentColor = accentColor;
            this.capsuleText = capsuleText;
        }
    }
}
