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
        check(ridingRaw.body.contains("下一站 人民广场站 · 剩1站"), "riding raw remaining kept");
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

        // 没有 card 的文本报告不走阶段判断，上游给出的站数文案仍应保留。
        AmapSceneData text = AmapMessageParser.parse(TRANSIT,
                new JSONObject().put("infos", new JSONObject().put("remainStations", 1)
                        .put("nextStation", "人民广场")).toString(), null);
        check(text != null && text.body.contains("剩 1 站"), "text report retained");

        System.out.println("AmapTransitStationTest checks=" + checks);
    }
}
