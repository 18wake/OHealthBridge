package dev.ohealth.bridge.fluid;

import org.json.JSONArray;
import org.json.JSONObject;
import static dev.ohealth.bridge.fluid.AmapSceneSource.*;

/** 进站步行/未知阶段的站数不得被当成剩 1 站；真实乘车阶段的站数必须保留。 */
public final class AmapTransitStationTest {
    private static int checks;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }

    private static AmapSceneData card(String[] plan, Integer index, Object stops,
                                      String remainMessage) throws Exception {
        return card("1号线", plan, index, stops, remainMessage);
    }

    private static AmapSceneData card(String line, String[] plan, Integer index, Object stops,
                                      String remainMessage) throws Exception {
        JSONObject card = new JSONObject();
        card.put("mainText", line);
        card.put("title", plan != null && plan.length > 0 ? "步行至人民广场站" : "下一站");
        card.put("subText", "人民广场站");
        JSONArray stages = new JSONArray();
        if (plan != null) {
            for (String item : plan) stages.put(new JSONObject().put("text", item));
        }
        card.put("planData", stages);
        JSONObject location = new JSONObject();
        if (index != null) location.put("index", index);
        if (stops != null) location.put("remainStations", stops);
        card.put("location", location);
        if (remainMessage != null) card.put("remainMessage", remainMessage);
        AmapSceneData parsed = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", card).toString(), null);
        check(parsed != null, "card parse " + card);
        return parsed;
    }

    public static void main(String[] args) throws Exception {
        String[] walkPlan = {"步行至人民广场站", "地铁1号线", "步行"};
        String[] transferWalk = {"地铁1号线", "步行", "换乘步行", "地铁2号线", "步行"};

        AmapSceneData walking = card(walkPlan, 0, 1, null);
        check(!walking.body.contains("剩1站") && !walking.body.contains("剩 1 站"), "walking body");
        check(!walking.details.has("remainStations"), "walking meta");
        check(walking.transitIndex == 0 && "步行至人民广场站|地铁1号线|步行".equals(walking.transitNodes),
                "walking plan kept");

        AmapSceneData transfer = card(transferWalk, 2, 1, null);
        check(!transfer.body.contains("剩1站") && !transfer.details.has("remainStations"), "transfer walking");

        AmapSceneData unknownIndex = card(walkPlan, null, 1, null);
        check(!unknownIndex.body.contains("剩1站") && !unknownIndex.details.has("remainStations"), "missing index");
        AmapSceneData negativeIndex = card(walkPlan, -1, 1, null);
        check(!negativeIndex.body.contains("剩1站") && !negativeIndex.details.has("remainStations"), "index -1");
        AmapSceneData noPlan = card(null, 0, 1, null);
        check(!noPlan.body.contains("剩1站") && !noPlan.details.has("remainStations"), "no plan");
        AmapSceneData outOfPlan = card(walkPlan, 3, 1, null);
        check(!outOfPlan.body.contains("剩1站") && !outOfPlan.details.has("remainStations"), "index beyond plan");

        AmapSceneData riding = card(walkPlan, 1, 1, null);
        check(riding.details.optInt("remainStations", -1) == 1, "riding one meta");
        check(riding.body.contains("剩1站"), "riding one body");
        AmapSceneData ridingTwo = card(walkPlan, 1, 2, null);
        check(ridingTwo.details.optInt("remainStations", -1) == 2 && ridingTwo.body.contains("剩2站"), "riding two");
        AmapSceneData transferRiding = card(transferWalk, 3, 1, null);
        check(transferRiding.details.optInt("remainStations", -1) == 1
                && transferRiding.body.contains("剩1站"), "transfer riding one");

        AmapSceneData missingStops = card(walkPlan, 1, null, null);
        check(!missingStops.details.has("remainStations"), "missing stops meta");
        check(!missingStops.body.contains("剩0站") && !missingStops.body.contains("剩-1站")
                && !missingStops.body.contains("剩1站"), "missing stops body");
        AmapSceneData stringStops = card(walkPlan, 1, "1", null);
        check(!stringStops.details.has("remainStations") && !stringStops.body.contains("剩1站"), "string stops");
        AmapSceneData negativeStops = card(walkPlan, 1, -1, null);
        check(!negativeStops.details.has("remainStations") && !negativeStops.body.contains("剩"), "negative stops");
        AmapSceneData hugeStops = card(walkPlan, 1, 1000, null);
        check(!hugeStops.details.has("remainStations"), "huge stops");

        AmapSceneData walkingRaw = card(walkPlan, 0, 1, "开往人民广场方向 · 剩1站");
        check(!walkingRaw.body.contains("剩") && walkingRaw.body.contains("开往人民广场方向"), "walking raw remaining");
        check(!walkingRaw.details.has("remainStations"), "walking raw meta");
        AmapSceneData ridingRaw = card(walkPlan, 1, 1, "下一站 人民广场站 · 剩1站");
        check("1号线 · 下一站 人民广场站".equals(ridingRaw.title), "riding raw nextStation title");
        check(ridingRaw.body.contains("剩1站"), "riding raw remaining kept");
        check(!ridingRaw.body.contains("下一站 人民广场站"), "riding raw duplicate stripped");
        check(ridingRaw.details.optInt("remainStations", -1) == 1, "riding raw meta");

        check(AmapTransitPhase.stripStopCount("开往人民广场方向 · 剩1站").equals("开往人民广场方向"), "strip suffix");
        check(AmapTransitPhase.stripStopCount("下一站 人民广场站").equals("下一站 人民广场站"), "strip keeps station");
        check(AmapTransitPhase.stripStopCount("下一站 人民广场站 · 航站楼").equals("下一站 人民广场站 · 航站楼"),
                "strip keeps next station and terminal");
        check(AmapTransitPhase.stripStopCount("下一站 航站楼 · 剩1站").equals("下一站 航站楼"),
                "strip only count next to terminal");
        check(AmapTransitPhase.stripStopCount("开往浦东机场航站楼方向 · 剩1站").equals("开往浦东机场航站楼方向"),
                "strip only count after terminal");
        check(!AmapTransitPhase.isRiding("步行||地铁1号线|步行", 1), "empty node is unknown");
        check(AmapTransitPhase.isRiding("步行||地铁1号线|步行", 2), "empty placeholder keeps index");

        String[] nonRidingNodes = {"进站", "前往车站", "候车", "等待上车", "起点", "出站"};
        for (String node : nonRidingNodes) {
            check(!AmapTransitPhase.isRiding(node + "|地铁1号线|公交21路", 0), "non-riding node " + node);
            AmapSceneData beforeBoard = card(new String[]{node, "地铁1号线", "公交21路"}, 0, 1, null);
            check(!beforeBoard.body.contains("剩1站") && !beforeBoard.body.contains("剩 1 站")
                    && !beforeBoard.details.has("remainStations"), "non-riding card " + node);
        }
        check(AmapTransitPhase.isRiding("进站|地铁1号线|公交21路", 1), "metro line riding");
        check(AmapTransitPhase.isRiding("进站|地铁1号线|公交21路", 2), "bus line riding");
        AmapSceneData metro = card("地铁1号线", new String[]{"进站", "地铁1号线", "公交21路"}, 1, 1, null);
        check(metro.title.contains("地铁1号线") && metro.body.contains("剩1站"), "metro shown and count kept");
        AmapSceneData bus = card("公交21路", new String[]{"进站", "地铁1号线", "公交21路"}, 2, 1, null);
        check(bus.title.contains("公交21路") && bus.body.contains("剩1站"), "bus shown and count kept");

        // 没有 card 的文本报告不走阶段判断，上游给出的站数文案仍应保留，并将下一站提升至大标题。
        AmapSceneData text = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("infos", new JSONObject().put("remainStations", 1)
                        .put("nextStation", "人民广场")).toString(), null);
        check(text != null && "下一站 人民广场".equals(text.title), "infos nextStation promoted");
        check(text != null && text.body.contains("剩 1 站") && !text.body.contains("人民广场"),
                "infos remaining kept without duplicate station");

        // 1. 乘车段 subText 为站名时提升至大标题并去重副标题
        JSONObject subTextCard = new JSONObject()
                .put("mainText", "1号线")
                .put("title", "乘坐 地铁1号线")
                .put("subText", "五一广场")
                .put("remainMessage", "剩余30分钟")
                .put("planData", new JSONArray()
                        .put(new JSONObject().put("text", "步行16分"))
                        .put(new JSONObject().put("text", "1号线"))
                        .put(new JSONObject().put("text", "4号线")))
                .put("location", new JSONObject().put("index", 1));
        AmapSceneData subPromoted = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", subTextCard).toString(), null);
        check(subPromoted != null && "1号线 · 下一站 五一广场".equals(subPromoted.title), "subText promoted");
        check(!subPromoted.body.contains("五一广场") && subPromoted.body.contains("剩余30分钟"),
                "subText deduplicated");

        // 2. subText="7站" 不是站名，保持原标题与副标题
        JSONObject stopOnlyCard = new JSONObject()
                .put("mainText", "4号线")
                .put("title", "乘坐 地铁4号线")
                .put("subText", "7站")
                .put("remainMessage", "30分钟·10:58到达")
                .put("pathRemainTime", 1753)
                .put("planData", new JSONArray()
                        .put(new JSONObject().put("text", "步行16分"))
                        .put(new JSONObject().put("text", "1号线"))
                        .put(new JSONObject().put("text", "4号线")))
                .put("location", new JSONObject().put("index", 2));
        AmapSceneData stopOnly = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", stopOnlyCard).toString(), null);
        check(stopOnly != null && "4号线 · 乘坐 地铁4号线".equals(stopOnly.title), "7站 not promoted");
        check("7站 · 30分钟·10:58到达".equals(stopOnly.body), "7站 body preserved");

        // 3. 显式 JSON nextStation 与 subTitleItems 提取
        JSONObject explicitNsCard = new JSONObject(stopOnlyCard.toString()).put("nextStation", "阜埠河");
        AmapSceneData explicitNs = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", explicitNsCard).toString(), null);
        check(explicitNs != null && "4号线 · 下一站 阜埠河".equals(explicitNs.title), "explicit nextStation");
        JSONObject subItemsCard = new JSONObject(stopOnlyCard.toString())
                .put("subTitleItems", new JSONArray().put(new JSONObject().put("text", "下一站 阜埠河")));
        AmapSceneData subItemsNs = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", subItemsCard).toString(), null);
        check(subItemsNs != null && "4号线 · 下一站 阜埠河".equals(subItemsNs.title), "subTitleItems nextStation");

        // 4. "即将到达" 文案生成 "即将到达 <站名>"
        JSONObject arrivingCard = new JSONObject(stopOnlyCard.toString())
                .put("mainText", "1号线")
                .put("title", "即将到达 五一广场");
        AmapSceneData arriving = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", arrivingCard).toString(), null);
        check(arriving != null && "1号线 · 即将到达 五一广场".equals(arriving.title), "arriving wording");

        // 5. 终点站方向文案仍正确提升为 "下一站 五一广场"
        JSONObject terminalCard = new JSONObject(stopOnlyCard.toString())
                .put("mainText", "1号线")
                .put("title", "开往五一广场方向")
                .put("nextStation", "五一广场");
        AmapSceneData terminal = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", terminalCard).toString(), null);
        check(terminal != null && "1号线 · 下一站 五一广场".equals(terminal.title), "terminal direction promoted");

        // 6. 步行、换乘步行、偏航绝不提升 nextStation
        JSONObject walkNsCard = new JSONObject(explicitNsCard.toString())
                .put("location", new JSONObject().put("index", 0));
        AmapSceneData walkNs = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", walkNsCard).toString(), null);
        check(walkNs != null && !walkNs.title.contains("下一站"), "walking never promotes");
        JSONObject transferWalkCard = new JSONObject()
                .put("mainText", "2号线")
                .put("title", "换乘步行至2号线")
                .put("subText", "人民广场")
                .put("nextStation", "人民广场")
                .put("planData", new JSONArray()
                        .put(new JSONObject().put("text", "1号线"))
                        .put(new JSONObject().put("text", "换乘步行"))
                        .put(new JSONObject().put("text", "2号线")))
                .put("location", new JSONObject().put("index", 1));
        AmapSceneData transferWalkNs = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", transferWalkCard).toString(), null);
        check(transferWalkNs != null && !transferWalkNs.title.contains("下一站"), "transfer walk never promotes");
        JSONObject offRouteCard = new JSONObject(explicitNsCard.toString())
                .put("offRoute", true)
                .put("tip", "请重新规划");
        AmapSceneData offRouteNs = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", offRouteCard).toString(), null);
        check(offRouteNs != null && !offRouteNs.title.contains("下一站") && offRouteNs.body.contains("已偏航"),
                "offRoute never promotes");

        // 7. AmapMessageParser.NextStationTracker 跨源缓存、原位增强与生命周期
        AmapMessageParser.NextStationTracker tracker = new AmapMessageParser.NextStationTracker();
        long t0 = 100_000L;
        AmapSceneData richLeg2 = new AmapSceneData(
                stopOnly.type, false, stopOnly.title, stopOnly.body, -1, stopOnly.seconds, -1,
                null, stopOnly.transitNodes, stopOnly.transitIndex,
                new JSONObject().put("remainStations", 7).put(AmapTransitOwnership.DETAIL_SESSION, 1L));
        AmapSceneData out1 = tracker.onTransitFrame(richLeg2, t0);
        check(out1 == richLeg2, "initial rich frame untouched");
        AmapSceneData noticeHint = AmapSceneData.fromText(TRANSIT, "4号线", "下一站 阜埠河 · 剩7站");
        AmapSceneData enriched = tracker.onTransitFrame(noticeHint, t0 + 2_000L);
        check(enriched != null && "4号线 · 下一站 阜埠河".equals(enriched.title), "notice enriches rich in-place");
        check(enriched.transitNodes.equals(stopOnly.transitNodes)
                && enriched.transitIndex == stopOnly.transitIndex
                && enriched.seconds == 1753
                && enriched.details.optInt("remainStations") == 7, "enriched preserves rich fields");
        // 无提示文本通知在主通道保护期内返回 null
        AmapSceneData plainNotice = AmapSceneData.fromText(TRANSIT, "4号线", "乘坐中");
        check(tracker.onTransitFrame(plainNotice, t0 + 10_000L) == null, "plain notice suppressed in guard");
        // 原位增强不刷新 lastRichAtMs，超过 t0 + 15s 后普通通知不再被保护
        check(tracker.onTransitFrame(plainNotice, t0 + 15_500L) == plainNotice,
                "enrichment did not extend primary guard");

        // 预缓存 route_notice -> 30s 内到达的富 103 帧自动增强，超 30s 失效，切段/非乘车/end 清空
        tracker.reset();
        AmapSceneData preHint = AmapSceneData.fromText(TRANSIT, "4号线", "下一站 湖南大学 · 剩2站");
        AmapSceneData fallbackPromoted = tracker.onTransitFrame(preHint, t0);
        check(fallbackPromoted != null && "4号线 · 下一站 湖南大学".equals(fallbackPromoted.title)
                && !fallbackPromoted.body.contains("湖南大学"), "fallback notice promoted and deduped");
        AmapSceneData richWithin30s = tracker.onTransitFrame(richLeg2, t0 + 20_000L);
        check("4号线 · 下一站 湖南大学".equals(richWithin30s.title), "pre-cached enriches within 30s");
        AmapSceneData switchedLeg = new AmapSceneData(
                stopOnly.type, false, "1号线 · 乘坐 地铁1号线", "3站", -1, 600, -1,
                null, stopOnly.transitNodes, 1,
                new JSONObject().put(AmapTransitOwnership.DETAIL_SESSION, 1L));
        AmapSceneData afterSwitch = tracker.onTransitFrame(switchedLeg, t0 + 21_000L);
        check("1号线 · 乘坐 地铁1号线".equals(afterSwitch.title), "leg switch clears cache");

        tracker.reset();
        tracker.onTransitFrame(preHint, t0);
        AmapSceneData afterExpire = tracker.onTransitFrame(richLeg2, t0 + 31_000L);
        check("4号线 · 乘坐 地铁4号线".equals(afterExpire.title), "cache expires after 30s");

        tracker.reset();
        tracker.onTransitFrame(preHint, t0);
        AmapSceneData walkingRich = new AmapSceneData(
                stopOnly.type, false, "步行去地铁站", "500米", -1, 300, -1,
                null, stopOnly.transitNodes, 0,
                new JSONObject().put(AmapTransitOwnership.DETAIL_SESSION, 1L));
        check("步行去地铁站".equals(tracker.onTransitFrame(walkingRich, t0 + 1_000L).title),
                "non-riding does not apply cache");
        check("4号线 · 乘坐 地铁4号线".equals(tracker.onTransitFrame(richLeg2, t0 + 2_000L).title),
                "non-riding clears cache");

        tracker.reset();
        tracker.onTransitFrame(preHint, t0);
        check(tracker.onTransitFrame(AmapSceneData.end(TRANSIT), t0 + 1_000L).end, "end passed through");
        check("4号线 · 乘坐 地铁4号线".equals(tracker.onTransitFrame(richLeg2, t0 + 2_000L).title),
                "end clears cache");

        // 8. planData 颜色提取与下标对齐
        JSONObject colorCard = new JSONObject()
                .put("mainText", "2号线")
                .put("title", "乘坐 地铁2号线")
                .put("subText", "3站")
                .put("planData", new JSONArray()
                        .put(new JSONObject().put("icon", "bus_foot_a").put("subText", "16").put("color", "@Color_Text_L2"))
                        .put(new JSONObject().put("text", "1号线").put("color", "#cc0000"))
                        .put(new JSONObject().put("text", "2号线").put("color", "#FFFFFF").put("bgColor", "#FF52a8c9"))
                        .put(new JSONObject().put("icon", "bus_foot_a").put("subText", "3").put("color", "#00112233")))
                .put("location", new JSONObject().put("index", 2));
        AmapSceneData colorParsed = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("cardData", colorCard).toString(), null);
        check(colorParsed != null && "|#CC0000|#52A8C9|".equals(
                colorParsed.details.optString("transitColors", "")), "planData transitColors aligned");
        check("步行16分|1号线|2号线|步行3分".equals(colorParsed.transitNodes), "planData foot nodes aligned");
        check("#CC0000".equals(AmapTransitPhase.normalizeChromaticHexColor("#ffcc0000")), "8-digit hex");
        check("".equals(AmapTransitPhase.normalizeChromaticHexColor("#00cc0000")), "transparent hex ignored");
        check("".equals(AmapTransitPhase.normalizeChromaticHexColor("#0A0A0A")), "near-black ignored");
        check("".equals(AmapTransitPhase.normalizeChromaticHexColor("#F5F5F5")), "near-white ignored");
        check("".equals(AmapTransitPhase.normalizeChromaticHexColor("@Color_Text_Brand")), "semantic token ignored");
        AmapMessageParser.NextStationTracker colorTracker = new AmapMessageParser.NextStationTracker();
        colorTracker.onTransitFrame(colorParsed, t0);
        AmapSceneData colorEnriched = colorTracker.onTransitFrame(
                AmapSceneData.fromText(TRANSIT, "2号线", "下一站 橘子洲 · 剩3站"), t0 + 1_000L);
        check(colorEnriched != null && "|#CC0000|#52A8C9|".equals(
                colorEnriched.details.optString("transitColors", "")), "tracker preserves transitColors");

        System.out.println("AmapTransitStationTest checks=" + checks);
    }
}
