package dev.ohealth.bridge.miums;

import org.json.JSONObject;
import org.json.JSONArray;

public final class MiUmsTest {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("MiUMS check " + (checks + 1));
        checks++;
    }
    public static void main(String[] args) throws Exception {
        FluidFeedbackPolicy feedback = new FluidFeedbackPolicy();
        check(feedback.onStandard(false) == 1);
        check(feedback.onStandard(false) == 0);
        check(feedback.onStandard(false) == 0);
        check(feedback.onStandard(true) == 0);
        check(feedback.onStandard(false) == 1);
        feedback.reset();
        check(feedback.onStandard(false) == 1);
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        String sid = "536879184", inst = "nav-10";
        UmsSubscriptionLedger.Record a = ledger.subscribe("s", "health", sid, inst,
                "card:a", "n1", 0L, 30000L);
        UmsSubscriptionLedger.Record b = ledger.subscribe("s", "health", sid, inst,
                "card:b", "n2", 0L, 30000L);
        check(ledger.snapshot().size() == 2);
        String dg1 = UmsSubscriptionLedger.digest("data1"), dg2 = UmsSubscriptionLedger.digest("data2");
        UmsSubscriptionLedger.Poll p1 = ledger.poll(a.token, "s", true, sid, inst, 1L, dg1,
                0L, 30000L);
        check(UmsSubscriptionLedger.DELIVERY.equals(p1.status) && p1.retryAfterMs == 80L);
        check(UmsSubscriptionLedger.WAIT.equals(ledger.poll(a.token, "s", true, sid, inst,
                1L, dg1, 79L, 30000L).status));
        check(UmsSubscriptionLedger.AWAITING_ACK.equals(ledger.deliveryResult(a.token, "s",
                1L, dg1, 0, true, 10L, 30000L)));
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.acknowledge(a.token, "s", 1L, dg1,
                20L, 30000L)));
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.poll(a.token, "s", true, sid, inst,
                1L, dg1, 21L, 30000L).status));
        check(UmsSubscriptionLedger.DELIVERY.equals(ledger.poll(b.token, "s", true, sid, inst,
                1L, dg1, 22L, 30000L).status));
        UmsSubscriptionLedger.Poll next = ledger.poll(a.token, "s", true, sid, inst,
                2L, dg2, 23L, 30000L);
        check(UmsSubscriptionLedger.DELIVERY.equals(next.status) && next.record.attempts == 1);
        check(UmsSubscriptionLedger.STALE.equals(ledger.acknowledge(a.token, "s", 1L, dg1,
                24L, 30000L)));
        ledger.reconnect("s", null, 30L, 30000L);
        check(UmsSubscriptionLedger.DELIVERY.equals(ledger.poll(a.token, "s", true, sid, inst,
                2L, dg2, 31L, 30000L).status));
        check(ledger.unsubscribe(a.token, "s") && ledger.snapshot().size() == 1);
        check(ledger.closeService(sid, null) == 1 && ledger.snapshot().isEmpty());
        NavigationData d1 = new NavigationData("1.5公里右转","测试道路",4000,300,44,111,false,
                null,null,"",-1,"engine",1234);
        NavigationData d2 = new NavigationData("1.5公里右转","测试道路",4000,300,44,111,false,
                null,null,"",-1,"engine",2234);
        check(d1.fingerprint.equals(d2.fingerprint) && !d1.json.equals(d2.json));
        JSONObject ui = new JSONObject(d1.json).getJSONObject("ui_data");
        check(ui.getString("progress_icon").equals("assets/images/nav_drive.png"));
        check(ui.getString("primaryInfo").equals("1.5公里后右转"));
        check(ui.getString("rightInfo").equals("1.5公里"));
        check(ui.getString("navigation_icon").endsWith("fnt_action2.png"));
        check(ui.getInt("percent") == 44 && ui.getBoolean("showProgress"));
        NavigationData glass = new NavigationData("直行","测试道路",1000,60,30,113,false,null,null,"",-1,"engine",1234);
        check(new JSONObject(glass.json).getJSONObject("ui_data").getString("progress_icon")
                .equals("assets/images/nav_drive.png"));
        NavigationData walk = new NavigationData("直行","测试道路",1000,60,30,101,false,null,null,"",-1,"wearable",1234);
        check(new JSONObject(walk.json).getJSONObject("ui_data").getString("progress_icon")
                .equals("assets/images/progress_walk.png"));
        NavigationData ride = new NavigationData("直行","测试道路",1000,60,30,102,false,null,null,"",-1,"wearable",1234);
        check(new JSONObject(ride.json).getJSONObject("ui_data").getString("progress_icon")
                .equals("assets/images/default_ride_icon.png"));
        NavigationData transit = new NavigationData("1号线 · 测试站","开往终点 · 剩2站",-1,180,-1,103,false,
                null,null,"步行|1号线|步行",1,"wearable",1234);
        JSONObject transitUi = new JSONObject(transit.json).getJSONObject("ui_data");
        JSONObject transitView = transitUi.getJSONObject("metroValue");
        JSONArray stations = transitView.getJSONArray("stationList");
        check(transitUi.getInt("mode") == 103);
        check(stations.length() == 3 && "1号线".equals(stations.getJSONObject(1).getString("name")));
        check(transitView.getInt("curIndex") == 1);
        check(stations.getJSONObject(1).getString("color").equals("#00AB39"));
        NavigationData bus = new NavigationData("公交1路","下一站 测试站",-1,-1,-1,103,false,
                null,null,"步行",-1,"wearable",1234);
        JSONObject busView = new JSONObject(bus.json).getJSONObject("ui_data").getJSONObject("metroValue");
        check(busView.getJSONArray("stationList").length() == 2 && busView.getInt("curIndex") == 0);
        check(busView.getJSONArray("stationList").getJSONObject(0).getString("color").equals("#009DFF"));
        NavigationData end = new NavigationData("","",-1,-1,-1,101,true,null,null,"",-1,"wearable",3234);
        check(end.json.contains("已退出导航") && !end.json.contains("已到达终点"));
        NavigationData arrived = new NavigationData("","",-1,-1,-1,102,true,
                new JSONObject().put("arrived",true),null,"",-1,"oppo",4234);
        check(arrived.json.contains("已到达终点") && arrived.json.contains("default_ride_action_end"));
        System.out.println("MiUmsTest checks=" + checks);
    }
}
