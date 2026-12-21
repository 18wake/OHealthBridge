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
        check("剩1站".equals(transferRiding.getString("rightInfo"))
                && transferRiding.getInt("remainStations") == 1
                && transferRiding.getJSONObject("metroValue").getInt("curIndex") == 3,
                "transfer riding kept");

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
