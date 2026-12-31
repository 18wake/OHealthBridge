package dev.ohealth.bridge.fluid;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 高德公交地铁卡片的阶段判断。只相信 planData 与 location.index 的对应关系，
 * 不根据文案猜测当前在步行还是乘车，也不把缺失的站数当成 0/1。
 */
public final class AmapTransitPhase {
    private AmapTransitPhase() {}

    /** 当前阶段的原始文本；缺失、越界或计划为空时返回空串。 */
    public static String currentStage(String plan, int index) {
        if (plan == null || plan.isEmpty() || index < 0) return "";
        String[] stages = plan.split("\\|", -1);
        if (index >= stages.length) return "";
        return stages[index].trim();
    }

    /** 只有当前节点明确是乘车阶段时，上游的"剩余站数"才可作为乘车进度展示。 */
    public static boolean isRiding(String plan, int index) {
        String current = currentStage(plan, index);
        if (current.isEmpty()) return false;
        if (current.contains("步行") || current.contains("换乘")
                || current.contains("进站") || current.contains("前往车站")
                || current.contains("候车") || current.contains("等待上车")
                || current.contains("起点") || current.contains("出站")) return false;
        if (current.equals("目的地") || current.contains("到达目的地") || current.contains("终点")) return false;
        return true;
    }

    /** remainStations 必须是有限的非负整数；字符串、null、NaN、越界值都按未知处理。 */
    public static int knownRemainingStations(Object raw) {
        if (!(raw instanceof Number)) return -1;
        double value = ((Number) raw).doubleValue();
        if (Double.isNaN(value) || Double.isInfinite(value) || value != Math.rint(value)) return -1;
        if (value < 0 || value >= 1000) return -1;
        return (int) value;
    }

    /** 解析层与展示层共用：未知阶段或非乘车阶段不给出站数。 */
    public static int ridingRemainingStations(String plan, int index, Object raw) {
        return isRiding(plan, index) ? knownRemainingStations(raw) : -1;
    }

    private static final Pattern STOP_COUNT = Pattern.compile(
            "(?:(?:距离|距|目的地|终点|剩余|还剩|还有|还需|需要|剩|还差|再坐|再乘|约|大约)"
                    + "\\s*(?:目的地|终点|下车|到站)?\\s*(?:还有|还剩|剩余|剩|余)?\\s*"
                    + "(?:[0-9]{1,2}|[一二两三四五六七八九十])|[0-9]{1,2})"
                    + "\\s*站(?:左右|路程)?(?:后)?(?:下车|到达)?");
    private static final Pattern STOP_ONLY_PATTERN = Pattern.compile(
            "^(?:剩|剩余|共|约|还有|还剩|大约)?\\s*(?:[0-9]{1,2}|[一二两三四五六七八九十])"
                    + "\\s*站(?:左右|路程)?(?:后)?(?:下车|换乘|到达)?$");
    private static final Pattern NEXT_STATION_PATTERN = Pattern.compile(
            "(?:下一站|即将到达|即将到站)[：:\\s·\\-]*([\\u4e00-\\u9fa5A-Za-z0-9()（）]{2,18})");
    private static final Pattern DIGIT_UNIT_PATTERN = Pattern.compile(
            ".*[0-9]+(?:\\.[0-9]+)?\\s*(?:站|分|分钟|小时|秒|米|公里|千米|km|m).*",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOCK_PATTERN = Pattern.compile(".*\\d{1,2}:\\d{2}.*");
    private static final String[] NON_STATION_KEYWORDS = {
            "方向", "开往", "步行", "换乘", "进站", "出站", "候车", "等待",
            "偏航", "导航", "乘坐", "预计", "约", "剩", "共", "还有", "还剩",
            "到达", "下车", "上车", "出发", "目的地", "起点", "出口", "入口",
            "号线", "公交", "地铁"
    };

    /**
     * 上游 remainMessage 在步行/未知阶段可能仍带"剩 N 站"。这类进度不适用于当前阶段，
     * 去掉站数断言，保留"开往 XX"等仍然有效的信息。
     */
    public static String stripStopCount(String text) {
        if (text == null || text.isEmpty()) return "";
        String cleaned = STOP_COUNT.matcher(text).replaceAll("");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        cleaned = cleaned.replaceAll("^[·,，、;；/|\\-]+\\s*|\\s*[·,，、;；/|\\-]+$", "").trim();
        return cleaned;
    }

    /** 从文案中提取"下一站/即将到达/即将到站"后的站名，去掉尾部冗余提示。 */
    public static String extractNextStationFromText(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = NEXT_STATION_PATTERN.matcher(text);
        if (!m.find()) return "";
        String raw = m.group(1);
        if (raw == null) return "";
        String cleaned = raw.trim()
                .replaceFirst("(?:剩余|还剩|还有|剩|约).*$", "")
                .replaceFirst("(?:下车|换乘|方向)$", "")
                .trim();
        return cleaned.length() >= 2 ? cleaned : "";
    }

    /** 从 cardData.subText 提取纯站名，排除"7站"、时长、时刻及非站名文案。 */
    public static String extractStationFromSubText(String subText) {
        if (subText == null) return "";
        String s = subText.trim();
        if (s.isEmpty()) return "";
        String fromPrefix = extractNextStationFromText(s);
        if (!fromPrefix.isEmpty()) return fromPrefix;
        if (s.length() < 2 || s.length() > 20) return "";
        if (STOP_ONLY_PATTERN.matcher(s).matches()) return "";
        if (s.indexOf('·') >= 0 || s.indexOf('|') >= 0 || s.indexOf('，') >= 0
                || s.indexOf(',') >= 0 || s.indexOf('；') >= 0 || s.indexOf(';') >= 0) {
            return "";
        }
        if (DIGIT_UNIT_PATTERN.matcher(s).matches() || CLOCK_PATTERN.matcher(s).matches()) {
            return "";
        }
        for (String kw : NON_STATION_KEYWORDS) {
            if (s.contains(kw)) return "";
        }
        return s;
    }

    /** 去掉副标题中与大标题重复的"下一站/即将到达/即将到站 <站名>"片段。 */
    public static String stripRedundantNextStation(String text, String nextStation) {
        if (text == null || text.isEmpty() || nextStation == null || nextStation.trim().isEmpty()) {
            return text == null ? "" : text.trim();
        }
        String st = Pattern.quote(nextStation.trim());
        String cleaned = text.replaceAll("(?:下一站|即将到达|即将到站)[：:\\s·\\-]*" + st, "");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        cleaned = cleaned.replaceAll("^[·,，、;；/|\\-]+\\s*|\\s*[·,，、;；/|\\-]+$", "").trim();
        return cleaned;
    }

    /**
     * 乘车且未偏航时，将下一站提升到大标题（"<线路> · 下一站 <站名>" 或 "<线路> · 即将到达 <站名>"）。
     * 幂等检查仅匹配完整前缀+"站名"，避免终点站方向文案误判为已提升。
     */
    public static String applyNextStationTitle(String currentTitle, String line,
                                               String instruction, String nextStation,
                                               boolean riding, boolean offRoute) {
        String safeTitle = currentTitle == null ? "" : currentTitle.trim();
        if (!riding || offRoute || nextStation == null || nextStation.trim().isEmpty()) {
            return safeTitle;
        }
        String station = nextStation.trim()
                .replaceFirst("^(?:下一站|即将到达|即将到站)[：:\\s·\\-]*", "").trim();
        if (station.isEmpty()) return safeTitle;
        if (safeTitle.contains("下一站 " + station) || safeTitle.contains("下一站" + station)
                || safeTitle.contains("即将到达 " + station) || safeTitle.contains("即将到达" + station)
                || safeTitle.contains("即将到站 " + station) || safeTitle.contains("即将到站" + station)) {
            return safeTitle;
        }
        String safeInstr = instruction == null ? "" : instruction;
        String action = (safeInstr.contains("即将到") || safeInstr.contains("准备下车"))
                ? ("即将到达 " + station)
                : ("下一站 " + station);
        String linePart = line == null ? "" : line.trim();
        if (linePart.isEmpty()) {
            int sep = safeTitle.indexOf(" · ");
            String prefix = sep > 0 ? safeTitle.substring(0, sep).trim() : safeTitle;
            if (!prefix.isEmpty() && prefix.length() <= 16
                    && (prefix.contains("号线") || prefix.contains("路") || prefix.contains("地铁")
                    || prefix.contains("公交") || prefix.contains("快线") || prefix.contains("线"))) {
                linePart = prefix;
            }
        }
        return linePart.isEmpty() ? action : (linePart + " · " + action);
    }

    private static final String[] PLAN_COLOR_KEYS = {"color", "bgColor", "borderColor", "lineColor"};

    /** 归一化高德分段胶囊的色值为大写 #RRGGBB；忽略语义色(@...)、透明色及近白/近黑。 */
    public static String normalizeChromaticHexColor(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || s.startsWith("@")) return "";
        if (s.startsWith("#")) s = s.substring(1);
        if (s.length() == 8) {
            if (s.substring(0, 2).equalsIgnoreCase("00")) return "";
            s = s.substring(2);
        }
        if (s.length() != 6) return "";
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return "";
        }
        String upper = s.toUpperCase(java.util.Locale.US);
        int r = Integer.parseInt(upper.substring(0, 2), 16);
        int g = Integer.parseInt(upper.substring(2, 4), 16);
        int b = Integer.parseInt(upper.substring(4, 6), 16);
        if (r >= 0xF0 && g >= 0xF0 && b >= 0xF0) return "";
        if (r <= 0x10 && g <= 0x10 && b <= 0x10) return "";
        return "#" + upper;
    }

    /** 按优先级从高德 planData 单项中提取有效的线路彩色值（#RRGGBB），缺失返回空串。 */
    public static String extractPlanStageColor(org.json.JSONObject stage) {
        if (stage == null) return "";
        for (String key : PLAN_COLOR_KEYS) {
            Object value = stage.opt(key);
            if (value instanceof String) {
                String normalized = normalizeChromaticHexColor((String) value);
                if (!normalized.isEmpty()) return normalized;
            }
        }
        return "";
    }
}
