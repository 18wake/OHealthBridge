package dev.ohealth.bridge.miums;

import org.json.JSONArray;
import org.json.JSONObject;

/** 验证发给 Lite public-transit1 的 UI 数据：步行/未知不显示剩 1 站，真实乘车保留。 */
public final class TransitLiteStationTest {
    private static int checks;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }

    private static JSONObject ui(String stages, int index, JSONObject fields) throws Exception {
        NavigationData data = new NavigationData("1号线 · 测试站", "开往人民广场方向", -1, -1, -1, 103, false,
                fields, null, stages, index, "wearable", 1234);
        return new JSONObject(data.json).getJSONObject("ui_data");
    }

    private static boolean containsArrayName(JSONArray stations, String name) throws Exception {
        for (int i = 0; i < stations.length(); i++) {
            if (name.equals(stations.getJSONObject(i).getString("name"))) return true;
        }
        return false;
    }

    public static void main(String[] args) throws Exception {
        JSONObject oneStop = new JSONObject().put("remainStations", 1);
        String plan = "步行至测试站|地铁1号线|步行";

        JSONObject walking = ui(plan, 0, oneStop);
        check(!"剩1站".equals(walking.getString("rightInfo")), "walking rightInfo");
        check(!walking.has("remainStations"), "walking remaining leaked");
        JSONObject walkView = walking.getJSONObject("metroValue");
        check(walkView.getInt("curIndex") == 0 && walkView.getJSONArray("stationList").length() == 3,
                "walking plan kept");
        check("1号线 · 测试站".equals(walking.getString("primaryInfo")), "walking primary kept");

        JSONObject unknown = ui(plan, -1, oneStop);
        check(!"剩1站".equals(unknown.getString("rightInfo")) && !unknown.has("remainStations"), "unknown index");
        JSONObject unknownView = unknown.getJSONObject("metroValue");
        check(unknownView.getJSONArray("stationList").length() == 1 && unknownView.getInt("curIndex") == 0,
                "unknown index does not claim a stage");
        check(!containsArrayName(unknownView.getJSONArray("stationList"), "目的地"),
                "unknown index does not invent destination");

        JSONObject noPlan = ui("", -1, oneStop);
        check(!"剩1站".equals(noPlan.getString("rightInfo")) && !noPlan.has("remainStations"), "no plan count");
        JSONObject noPlanView = noPlan.getJSONObject("metroValue");
        check(noPlanView.getJSONArray("stationList").length() == 1
                && !containsArrayName(noPlanView.getJSONArray("stationList"), "目的地"),
                "no plan does not invent two-node trip");

        JSONObject missing = ui(plan, 0, null);
        check(!"剩1站".equals(missing.getString("rightInfo")) && !missing.has("remainStations"), "missing fields");

        JSONObject riding = ui(plan, 1, oneStop);
        check("剩1站".equals(riding.getString("rightInfo")) && riding.getInt("remainStations") == 1,
                "riding one kept");
        JSONObject ridingView = riding.getJSONObject("metroValue");
        check(ridingView.getInt("curIndex") == 1 && ridingView.getJSONArray("stationList").length() == 3,
                "riding view kept");

        JSONObject ridingTwo = ui(plan, 1, new JSONObject().put("remainStations", 2));
        check("剩2站".equals(ridingTwo.getString("rightInfo")) && ridingTwo.getInt("remainStations") == 2,
                "riding two kept");

        JSONObject ridingNoStops = ui(plan, 1, null);
        check("1号线 · 测试站".equals(ridingNoStops.getString("rightInfo"))
                && !ridingNoStops.has("remainStations"), "riding missing stops unknown");

        for (Object bad : new Object[]{JSONObject.NULL, -1, "1", 1000}) {
            JSONObject unknownStops = ui(plan, 1, new JSONObject().put("remainStations", bad));
            check(!unknownStops.has("remainStations")
                    && unknownStops.getString("rightInfo").equals("1号线 · 测试站"),
                    "invalid stops " + bad);
        }

        String transfer = "地铁1号线|步行|换乘步行|地铁2号线|步行";
        JSONObject transferRiding = ui(transfer, 3, oneStop);
        JSONObject transferView = transferRiding.getJSONObject("metroValue");
        JSONArray transferList = transferView.getJSONArray("stationList");
        check("剩1站".equals(transferRiding.getString("rightInfo"))
                && transferRiding.getInt("remainStations") == 1
                && transferView.getInt("curIndex") == 1
                && transferView.getBoolean("isTransferLine")
                && transferList.length() == 3
                && "换乘步行".equals(transferList.getJSONObject(0).getString("name"))
                && "地铁2号线".equals(transferList.getJSONObject(1).getString("name"))
                && "步行".equals(transferList.getJSONObject(2).getString("name"))
                && transferList.getJSONObject(0).getBoolean("isTransfer")
                && !transferList.getJSONObject(1).getBoolean("isTransfer")
                && !transferList.getJSONObject(2).getBoolean("isTransfer")
                && transferList.getJSONObject(2).getBoolean("isTerminal"),
                "transfer riding 3-node window kept");

        String fourStage = "步行15分|1号线|2号线|步行3分";
        String fourColors = "|#CC0000|#52A8C9|";
        JSONObject transferIdx0 = ui(fourStage, 0, new JSONObject().put("transitColors", fourColors));
        JSONObject view0 = transferIdx0.getJSONObject("metroValue");
        JSONArray list0 = view0.getJSONArray("stationList");
        check(view0.getInt("curIndex") == 0 && view0.getBoolean("isTransferLine") && list0.length() == 3
                && "步行15分".equals(list0.getJSONObject(0).getString("name"))
                && "#8E95A2".equals(list0.getJSONObject(0).getString("color"))
                && "1号线".equals(list0.getJSONObject(1).getString("name"))
                && "#CC0000".equals(list0.getJSONObject(1).getString("color"))
                && "2号线".equals(list0.getJSONObject(2).getString("name"))
                && "#52A8C9".equals(list0.getJSONObject(2).getString("color"))
                && list0.getJSONObject(2).getBoolean("isTransfer")
                && list0.getJSONObject(2).getBoolean("isTransferLine")
                && !list0.getJSONObject(2).getBoolean("isTerminal"),
                "4-stage transfer index 0 window and colors");

        JSONObject transferIdx1 = ui(fourStage, 1, new JSONObject().put("transitColors", fourColors));
        JSONObject view1 = transferIdx1.getJSONObject("metroValue");
        JSONArray list1 = view1.getJSONArray("stationList");
        check(view1.getInt("curIndex") == 1 && list1.length() == 3
                && "步行15分".equals(list1.getJSONObject(0).getString("name"))
                && "1号线".equals(list1.getJSONObject(1).getString("name"))
                && "2号线".equals(list1.getJSONObject(2).getString("name")),
                "4-stage transfer index 1 window");

        JSONObject transferIdx2 = ui(fourStage, 2, new JSONObject().put("transitColors", fourColors));
        JSONObject view2 = transferIdx2.getJSONObject("metroValue");
        JSONArray list2 = view2.getJSONArray("stationList");
        check(view2.getInt("curIndex") == 1 && view2.getBoolean("isTransferLine") && list2.length() == 3
                && view2.getBoolean("isCurrent") && view2.getBoolean("isCurStation")
                && "1号线".equals(list2.getJSONObject(0).getString("name"))
                && "#CC0000".equals(list2.getJSONObject(0).getString("color"))
                && list2.getJSONObject(0).getInt("nodeType") == 0
                && !list2.getJSONObject(0).getBoolean("isTerminal")
                && "2号线".equals(list2.getJSONObject(1).getString("name"))
                && "#52A8C9".equals(list2.getJSONObject(1).getString("color"))
                && list2.getJSONObject(1).getBoolean("isTransfer")
                && list2.getJSONObject(1).getBoolean("isTransferLine")
                && list2.getJSONObject(1).getInt("nodeType") == 1
                && "步行3分".equals(list2.getJSONObject(2).getString("name"))
                && "#8E95A2".equals(list2.getJSONObject(2).getString("color"))
                && list2.getJSONObject(2).getInt("nodeType") == 2
                && list2.getJSONObject(2).getBoolean("isTerminal"),
                "4-stage transfer index 2 window, colors, flags");

        JSONObject transferIdx3 = ui(fourStage, 3, new JSONObject().put("transitColors", fourColors));
        JSONObject view3 = transferIdx3.getJSONObject("metroValue");
        JSONArray list3 = view3.getJSONArray("stationList");
        check(view3.getInt("curIndex") == 2 && list3.length() == 3
                && "1号线".equals(list3.getJSONObject(0).getString("name"))
                && "2号线".equals(list3.getJSONObject(1).getString("name"))
                && "步行3分".equals(list3.getJSONObject(2).getString("name"))
                && list3.getJSONObject(2).getBoolean("isTerminal"),
                "4-stage transfer index 3 window");

        JSONObject singleLine = ui("步行|1号线|步行", 1, null);
        JSONObject singleView = singleLine.getJSONObject("metroValue");
        check(singleView.getInt("curIndex") == 1 && !singleView.getBoolean("isTransferLine")
                && singleView.getJSONArray("stationList").length() == 3,
                "3-stage single-line unchanged");

        // 空节点占位说明阶段不完整；不能把后面节点错当当前站，但乘车中的站数仍保留。
        JSONObject sparse = ui("步行||地铁1号线|步行", 2, oneStop);
        check("剩1站".equals(sparse.getString("rightInfo")) && sparse.getInt("remainStations") == 1,
                "sparse plan still riding");
        JSONObject sparseView = sparse.getJSONObject("metroValue");
        check(sparseView.getJSONArray("stationList").length() == 1
                && sparseView.getInt("curIndex") == 0, "sparse plan does not shift current");

        System.out.println("TransitLiteStationTest checks=" + checks);
    }
}
