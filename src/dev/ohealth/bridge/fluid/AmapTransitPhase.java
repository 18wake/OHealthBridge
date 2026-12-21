package dev.ohealth.bridge.fluid;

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
}
