/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import java.util.ArrayList;
import java.util.List;

/**
 * 一张流体云卡片的完整渲染规格，由 {@link FluidTemplateRouter} 按应用场景生成，
 * 再由 MiUMS 通道（{@link MiumsCompatBridge} / {@link CompatFluidChannel}）序列化发布。
 */
final class FluidTemplateSpec {

    /** 场景标识（仅用于日志诊断）。 */
    final String sceneName;

    /** {@code KEY_TYPES}，决定手表 {@code FluidDetailsView} 选用的原生渲染模板。 */
    final String keyTypes;

    /** {@code fluid_texts} 列表（支持富文本 {@code spans}）。 */
    final List<TextItem> texts = new ArrayList<>();

    /** {@code fluid_images} 列表（{@code D1}/{@code A1}/{@code D12}/{@code D21}/{@code icon} 等）。 */
    final List<ImageItem> images = new ArrayList<>();

    /** 卡片背景渐变色（{@code F1_COLOR} / {@code F1_COLOR_START} / {@code F1_COLOR_END}）；0 表示不写。 */
    int bgColor;
    int bgColorStart;
    int bgColorEnd;

    /** 2 段 / 3 段通用进度条（外卖 / 快递 / 打车 / 骑行）；null 表示不带进度条。 */
    ProcessSpec process;

    /** 公交 / 地铁多站进度条（{@code center:public-transit1/2/3}）；null 表示不带站点进度。 */
    TransitProcessSpec transitProcess;

    /** 桌面流体指示窗文本（同步写入 {@code B} 槽位与旧协议扁平键）。 */
    String indicatorText = "";

    /** 桌面流体指示窗右侧副文本（同步写入 {@code B0} 与 {@code B0_COLOR}）。 */
    String indicatorRightText = "";
    int indicatorRightColor;

    /** 手表原生倒计时目标时间戳（ms，写入 {@code KEY_COUNT_TIME}，让展开态弧形指示窗本地每秒自动跳动）。 */
    long countDownTargetMs;
    boolean countDownStart;

    /**
     * 为 true 时禁止兼容渲染层把 {@code A1}（应用 logo）自动补进 {@code A} 槽位，
     * 使顶部详细弧形视窗不显示应用 logo，仅在收起后的简略视窗里显示 {@code A1} 应用 logo。
     */
    boolean suppressArcIcon;

    /** 旧协议扁平键兜底（兼容走 oldPb 的手表世代）。 */
    String legacyB1 = "";
    String legacyC1 = "";
    String legacyC2 = "";
    String defaultC = "";
    PickupCardHelper.Assets pickupAssets;

    /** 关键节点震动指纹：指纹变化时才触发一次震动（1），否则静默刷新（0）。 */
    int stateFingerprint;

    /**
     * 导航专属震动判定字段（仅 {@code sceneName == "navigation"} 时有效）：
     * 转向变化或距离跳大时静默吸收新路段的初始档位，不直接震动；
     * 仅在同一路段内距离跨入更近档位（0→1 / 1→2 / 2→3）时才震动。
     */
    int navAngle;
    int navMeters = -1;
    int navBucket;
    /** 偏航/重新规划路线标记：由 false 转为 true 时震动提醒一次。 */
    boolean navOffRoute;

    /** 打车专属震动判定字段（仅 {@code sceneName == "taxi-2step"} 时有效）：
     *  "calling" / "approaching" / "arrived" / "in_trip" / "ended"。 */
    String taxiStage = "";
    /** 打车当前剩余分钟数（-1 表示未知）。 */
    int taxiEtaMin = -1;

    /** 火车/高铁与航班结构化元数据（供 536879171 Seedling 模板使用）。 */
    TravelMeta travelMeta;

    FluidTemplateSpec(String sceneName, String keyTypes) {
        this.sceneName = sceneName;
        this.keyTypes = keyTypes;
    }

    FluidTemplateSpec addText(String level, String text, int color, int bgColor) {
        if (level != null && text != null && !text.isEmpty()) {
            texts.add(new TextItem(level, text, color, bgColor, null));
        }
        return this;
    }

    FluidTemplateSpec addText(String level, String text) {
        return addText(level, text, 0xFFFFFFFF, 0);
    }

    FluidTemplateSpec addSpanText(String level, String fallbackText, List<SpanItem> spans) {
        if (level != null && ((fallbackText != null && !fallbackText.isEmpty())
                || (spans != null && !spans.isEmpty()))) {
            texts.add(new TextItem(level, fallbackText == null ? "" : fallbackText,
                    0xFFFFFFFF, 0, spans));
        }
        return this;
    }

    FluidTemplateSpec addImage(String level, byte[] bytes, boolean square) {
        if (level != null && bytes != null && bytes.length > 0) {
            images.add(new ImageItem(level, bytes, square, null, null, 0));
        }
        return this;
    }

    FluidTemplateSpec addWebpImage(String level, byte[] pngBytes, byte[] webpBytes,
                                   String webpMd5, int webpMaxWidth) {
        if (level != null && ((pngBytes != null && pngBytes.length > 0)
                || (webpBytes != null && webpBytes.length > 0))) {
            images.add(new ImageItem(level, pngBytes != null ? pngBytes : webpBytes,
                    false, webpBytes, webpMd5, webpMaxWidth));
        }
        return this;
    }

    FluidTemplateSpec setGradient(int startColor, int endColor) {
        this.bgColorStart = startColor;
        this.bgColorEnd = endColor;
        this.bgColor = startColor;
        return this;
    }

    static final class SpanItem {
        final String text;
        final int color;
        final int bgColor;

        SpanItem(String text, int color, int bgColor) {
            this.text = text == null ? "" : text;
            this.color = color;
            this.bgColor = bgColor;
        }
    }

    static final class TextItem {
        final String level;
        final String text;
        final int color;
        final int bgColor;
        final List<SpanItem> spans;

        TextItem(String level, String text, int color, int bgColor, List<SpanItem> spans) {
            this.level = level;
            this.text = text;
            this.color = color;
            this.bgColor = bgColor;
            this.spans = spans;
        }
    }

    static final class ImageItem {
        final String level;
        final byte[] bytes;
        final boolean square;
        final byte[] webpBytes;
        final String webpMd5;
        final int webpMaxWidth;

        ImageItem(String level, byte[] bytes, boolean square) {
            this(level, bytes, square, null, null, 0);
        }

        ImageItem(String level, byte[] bytes, boolean square,
                  byte[] webpBytes, String webpMd5, int webpMaxWidth) {
            this.level = level;
            this.bytes = bytes;
            this.square = square;
            this.webpBytes = webpBytes;
            this.webpMd5 = webpMd5;
            this.webpMaxWidth = webpMaxWidth;
        }
    }

    /**
     * 对应 {@code ConverterWorker} 读取的通用进度条键：
     * {@code ALL_STEPS}, {@code CURRENT_STEP}, {@code PERCENT},
     * {@code BG_COLOR}, {@code F_COLOR}, {@code KEY_D12_IMAGE}, {@code KEY_D13_NODES}。
     *
     * <p>注意：{@code ConverterWorker (jg0.f)} 对 {@code BG_COLOR} 与 {@code F_COLOR}
     * 调用的是 {@code Integer.parseInt(String)}（十进制有符号 ARGB 整数字符串），
     * 而不是 {@code Color.parseColor("#...")}！
     */
    static final class ProcessSpec {
        final int allSteps;       // 2（打车/骑行）或 3（外卖/快递）
        final int currentStep;    // 1..allSteps
        final int percent;        // 0..100
        final int bgColorInt;     // 例如 0x33FFFFFF
        final int foreColorInt;   // 例如 0xFFFFD100
        final byte[] d12Bytes;    // 进度条小图标（同时写入 fluid_images 的 D12 层）
        final String[] d13Nodes;  // 3 段进度节点文案，如 ["接单", "取货", "送达"]
        boolean customD12;        // true 表示携带自定义/彩色进度滑块图（如打车彩色小车）

        ProcessSpec(int allSteps, int currentStep, int percent,
                    int bgColorInt, int foreColorInt,
                    byte[] d12Bytes, String[] d13Nodes) {
            this.allSteps = allSteps;
            this.currentStep = currentStep;
            this.percent = percent;
            this.bgColorInt = bgColorInt;
            this.foreColorInt = foreColorInt;
            this.d12Bytes = d12Bytes;
            this.d13Nodes = d13Nodes;
        }
    }

    /**
     * 对应 {@code ConverterWorker} 读取的公交/地铁多站进度键：
     * {@code key_process_transit_node_names/colors/transfer/types/cur_index/is_current/is_transfer_line}。
     */
    static final class TransitProcessSpec {
        final String[] nodeNames;
        final int[] nodeColors;
        final boolean[] nodeTransfers;
        final int[] nodeTypes;
        final int curIndex;
        final boolean isCurrent;
        final boolean isTransferLine;
        String lineName = "";
        Boolean isSubway;

        TransitProcessSpec(String[] nodeNames, int[] nodeColors, boolean[] nodeTransfers,
                           int[] nodeTypes, int curIndex, boolean isCurrent,
                           boolean isTransferLine) {
            this.nodeNames = nodeNames;
            this.nodeColors = nodeColors;
            this.nodeTransfers = nodeTransfers;
            this.nodeTypes = nodeTypes;
            this.curIndex = curIndex;
            this.isCurrent = isCurrent;
            this.isTransferLine = isTransferLine;
        }
    }

    /** 火车/高铁与航班结构化字段快照。 */
    static final class TravelMeta {
        final boolean isFlight;
        final String statusTitle;
        final int statusColor;
        final String number;
        final String date;
        final String depStation;
        final String arrStation;
        final String depTime;
        final String arrTime;
        final String gateLabel;
        final String gateValue;
        final String seatLabel;
        final String seatValue;

        TravelMeta(boolean isFlight, String statusTitle, int statusColor,
                   String number, String date, String depStation, String arrStation,
                   String depTime, String arrTime, String gateLabel, String gateValue,
                   String seatLabel, String seatValue) {
            this.isFlight = isFlight;
            this.statusTitle = statusTitle == null ? "" : statusTitle;
            this.statusColor = statusColor;
            this.number = number == null ? "" : number;
            this.date = date == null ? "" : date;
            this.depStation = depStation == null ? "" : depStation;
            this.arrStation = arrStation == null ? "" : arrStation;
            this.depTime = depTime == null ? "" : depTime;
            this.arrTime = arrTime == null ? "" : arrTime;
            this.gateLabel = gateLabel == null ? "" : gateLabel;
            this.gateValue = gateValue == null ? "" : gateValue;
            this.seatLabel = seatLabel == null ? "" : seatLabel;
            this.seatValue = seatValue == null ? "" : seatValue;
        }
    }
}
