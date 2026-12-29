package dev.ohealth.bridge.fluid;

/**
 * 将 {@code fluid} 包内的 {@link FluidTemplateSpec} 无损桥接为官方 536879239 Seedling 载荷。
 *
 * <p>隔离包私有类 {@link FluidTemplateSpec}，避免 {@code miums} 包反向依赖 {@code fluid} 包内部实现。</p>
 */
final class BaiduSeedlingAdapter {

    private BaiduSeedlingAdapter() {
    }

    static BaiduSeedlingData.Result build(String title, String body,
                                          FluidTemplateSpec spec, int notifyLevel,
                                          long now) throws Exception {
        if (spec == null) {
            throw new IllegalArgumentException("spec is null");
        }
        String b1 = "";
        String c1 = "";
        String c2 = "";
        int bColor = 0xFFFFFFFF;
        int b0Color = spec.indicatorRightColor;
        String lineName = "";
        String spanLineName = "";
        int lineColor = 0;

        for (FluidTemplateSpec.TextItem item : spec.texts) {
            if (item == null || item.level == null) {
                continue;
            }
            if ("B1".equals(item.level) && b1.isEmpty()) {
                b1 = item.text;
                if (item.spans != null && !item.spans.isEmpty()) {
                    FluidTemplateSpec.SpanItem first = item.spans.get(0);
                    if (first != null && first.bgColor != 0 && first.text != null) {
                        String cand = first.text.trim();
                        if (!cand.isEmpty() && !"换乘".equals(cand)) {
                            spanLineName = cand;
                        }
                    }
                }
            } else if ("C1".equals(item.level) && c1.isEmpty()) {
                c1 = item.text;
            } else if ("C2".equals(item.level) && c2.isEmpty()) {
                c2 = item.text;
            } else if ("B".equals(item.level) && item.color != 0) {
                bColor = item.color;
            } else if ("B0".equals(item.level) && item.color != 0 && b0Color == 0) {
                b0Color = item.color;
            }
        }
        if (b1.isEmpty()) {
            b1 = !spec.legacyB1.isEmpty() ? spec.legacyB1 : (title == null ? "" : title);
        }
        String secondary = !c2.isEmpty() ? c2 : (!c1.isEmpty() ? c1
                : (!spec.legacyC2.isEmpty() ? spec.legacyC2
                : (!spec.legacyC1.isEmpty() ? spec.legacyC1 : (body == null ? "" : body))));

        byte[] arcBytes = null;
        boolean arcSquare = false;
        byte[] miniBytes = null;
        boolean miniSquare = false;
        byte[] d1Bytes = null;
        boolean d1Square = false;
        for (FluidTemplateSpec.ImageItem img : spec.images) {
            if (img == null || img.level == null || img.bytes == null || img.bytes.length == 0) {
                continue;
            }
            if ("A".equals(img.level) && arcBytes == null) {
                arcBytes = img.bytes;
                arcSquare = img.square;
            } else if ("A1".equals(img.level) && miniBytes == null) {
                miniBytes = img.bytes;
                miniSquare = img.square;
            } else if ("D1".equals(img.level) && d1Bytes == null) {
                d1Bytes = img.bytes;
                d1Square = img.square;
            }
        }

        boolean hasTransit = spec.transitProcess != null
                && spec.transitProcess.nodeNames != null
                && spec.transitProcess.nodeNames.length > 0;
        boolean isOnBus = hasTransit && spec.keyTypes != null
                && spec.keyTypes.contains("center:public-transit1");
        boolean isTaxi = "taxi-2step".equals(spec.sceneName);
        String pageId = isOnBus ? BaiduSeedlingData.PAGE_ON_BUS
                : (isTaxi ? BaiduSeedlingData.PAGE_TAXI_PROGRESS : BaiduSeedlingData.PAGE_WALK_AND_BIKE);

        boolean isSubway;
        if (hasTransit && spec.transitProcess.isSubway != null) {
            isSubway = spec.transitProcess.isSubway.booleanValue();
        } else {
            String lineHint = (hasTransit && spec.transitProcess.lineName != null
                    && !spec.transitProcess.lineName.isEmpty())
                    ? spec.transitProcess.lineName
                    : (!spanLineName.isEmpty() ? spanLineName : extractLineName(b1, secondary));
            isSubway = BaiduTransitBridge.isRailLineName(lineHint)
                    || (spec.sceneName != null && spec.sceneName.toLowerCase().contains("subway"));
        }

        if (isOnBus && spec.transitProcess.nodeColors != null) {
            int idx = Math.max(0, Math.min(spec.transitProcess.curIndex,
                    spec.transitProcess.nodeColors.length - 1));
            lineColor = spec.transitProcess.nodeColors[idx];
        }
        if (isOnBus) {
            if (spec.transitProcess.lineName != null && !spec.transitProcess.lineName.isEmpty()) {
                lineName = spec.transitProcess.lineName;
            } else {
                lineName = !spanLineName.isEmpty() ? spanLineName : extractLineName(b1, secondary);
            }
        }
        boolean ended = isTaxi && "ended".equals(spec.taxiStage);

        boolean hasProcess = spec.process != null;
        int currentStep = hasProcess ? spec.process.currentStep : 1;
        int percent = hasProcess ? spec.process.percent : 0;
        String[] d13Nodes = hasProcess ? spec.process.d13Nodes : null;

        byte[] d12Bytes = (isTaxi && hasProcess && spec.process.customD12
                && spec.process.d12Bytes != null && spec.process.d12Bytes.length > 0)
                ? spec.process.d12Bytes : null;

        BaiduSeedlingData.IndicatorOverride override = new BaiduSeedlingData.IndicatorOverride(
                pageId,
                spec.suppressArcIcon,
                arcBytes,
                arcSquare,
                miniBytes,
                miniSquare,
                spec.indicatorText,
                bColor,
                spec.indicatorRightText,
                b0Color,
                notifyLevel,
                spec.bgColor,
                spec.bgColorStart,
                spec.bgColorEnd,
                d1Bytes,
                d1Square,
                hasProcess,
                currentStep,
                percent,
                hasProcess ? spec.process.foreColorInt : 0,
                d12Bytes
        );

        return BaiduSeedlingData.build(
                pageId,
                b1,
                secondary,
                spec.sceneName,
                isSubway,
                lineName,
                lineColor,
                hasTransit,
                hasTransit ? spec.transitProcess.nodeNames : null,
                hasTransit ? spec.transitProcess.nodeColors : null,
                hasTransit ? spec.transitProcess.nodeTransfers : null,
                hasTransit ? spec.transitProcess.nodeTypes : null,
                hasTransit ? spec.transitProcess.curIndex : 0,
                hasTransit && spec.transitProcess.isCurrent,
                hasTransit && spec.transitProcess.isTransferLine,
                hasProcess,
                currentStep,
                percent,
                d13Nodes,
                override,
                now,
                ended
        );
    }

    private static String extractLineName(String primary, String secondary) {
        String fromPrimary = findLineToken(primary);
        if (!fromPrimary.isEmpty()) {
            return fromPrimary;
        }
        if (secondary == null || secondary.isEmpty()) {
            return "";
        }
        int arrow = secondary.indexOf('→');
        String head = arrow >= 0 ? secondary.substring(0, arrow) : secondary;
        return findLineToken(head);
    }

    private static String findLineToken(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String[] tokens = text.split("[\\s·,，、]+");
        for (String token : tokens) {
            String t = token.trim();
            if (t.isEmpty() || t.length() > 14) {
                continue;
            }
            if (t.startsWith("下站") || t.startsWith("下一站") || t.startsWith("当前")
                    || t.startsWith("上车站") || t.startsWith("换乘") || t.startsWith("出口")
                    || t.startsWith("→") || t.startsWith("剩")) {
                continue;
            }
            if (t.contains("号线") || t.endsWith("路") || t.endsWith("线")
                    || t.endsWith("外环") || t.endsWith("内环") || t.endsWith("环线")
                    || t.endsWith("支线") || t.endsWith("快线") || t.endsWith("专线")
                    || t.endsWith("快车") || t.endsWith("微巴") || t.endsWith("云巴")
                    || t.endsWith("轻轨") || t.endsWith("电车") || t.endsWith("磁浮")
                    || t.matches("[A-Za-z]{1,4}\\d{1,4}.*")) {
                return t;
            }
        }
        return "";
    }
}
