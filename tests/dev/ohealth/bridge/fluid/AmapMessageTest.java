package dev.ohealth.bridge.fluid;

import org.json.JSONObject;
import static dev.ohealth.bridge.fluid.AmapSceneSource.*;

/** JVM / Android 可重放的合成消息，不记录实际路线。 */
public final class AmapMessageTest {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("message check " + (checks + 1));
        checks++;
    }

    private static AmapSceneData parse(int type, String s) {
        return AmapMessageParser.parse(type, s.replace('\'','"'), null);
    }

    public static void main(String[] args) throws Exception {
        AmapSceneData walk = parse(WALK, "{'message':{'status':3,'icon':2,'first_desc':'左转',"
                + "'remain_length':85,'route_total_dist':1000,'route_remain_dist':350,'route_remain_time':400}}");
        check(walk != null && !walk.end && walk.type == WALK && walk.percent == 65);
        check("85米后左转".equals(walk.title));
        check(walk.seconds == 400 && walk.meters == 350);
        check("fnt_action1.png".equals(walk.details.optString("icon")));
        check(parse(WALK, "{'message':{'status':0}}").end);
        check(parse(0, "{'eventType':2,'serviceType':'navigation','eventBody':{'route_type':1}}").end);
        AmapSceneData ride = parse(0, "{'eventBody':{'status':1,'route_type':1,'first_desc':'向右转','icon':'fnt_action2.png'}}");
        check(ride.type == RIDE && !ride.end && "向右转".equals(ride.title));
        check(parse(RIDE, "{'eventBody':{'status':3}}").end);
        check(parse(WALK, "{'eventBody':{'status':2,'isArrived':true}}").details.optBoolean("arrived"));
        check(AmapMessageParser.navigationIcon("assets/images/fnt_stair.png").equals("fnt_stair.png"));
        check(AmapMessageParser.navigationIcon("../x.png").isEmpty());
        check(AmapMessageParser.navigationIcon("29").equals("fnt_crosswalk.png"));
        AmapSceneData drive = parse(DRIVE, "{'dataType':3,'data':{'distance':'1.2','unit':'公里','nextAction':'左转','nextTarget':'测试道路'}}");
        check("1.2公里后左转".equals(drive.title) && drive.body.equals("测试道路"));
        String nested = new JSONObject().put("dataType", 3).put("data",
                new JSONObject().put("distance","55").put("unit","米").put("nextAction","右转").toString()).toString();
        check("55米后右转".equals(AmapMessageParser.parse(DRIVE, nested, null).title));
        check("60米后直行".equals(parse(0, "{'intentEntity':{'mainTitle':'','distance':60,'distanceUnit':'米','operation':'直行'}}").title));
        check(parse(DRIVE, "{'dataType':3,'data':{'nextAction':'左转'}}") == null);
        check(parse(DRIVE_GLASS,"{'eventType':2}").end);
        AmapSceneData signal = parse(TRAFFIC,"{'data':[{'statusInfos':[{'showType':2,'status':4,'mainAction':2,'remainTime':8}]}]}");
        check(signal.seconds == -1 && signal.details.optInt("trafficLightRemainSeconds") == 8);
        check(signal.details.optInt("trafficLightStatus") == 2 && signal.details.optInt("trafficLightDirection") == 1);
        check(parse(TRAFFIC,"{'data':[{'statusInfos':[{'showType':1}]}]}") == null);
        check(parse(DRIVE,"{'dataType':6}").details.optBoolean("resetDrive"));
        check(parse(DRIVE,"{'dataType':2}").details.optBoolean("isLaneInfo"));
        check(parse(DRIVE,"{'dataType':4,'data':[{},{}]}").details.optInt("directionCount") == 2);
        check(parse(DRIVE,"{'dataType':5,'data':{'iconType':8}}").details.optInt("iconType") == 8);
        AmapSceneData bus = parse(TRANSIT, "{'cardData':{'title':'下一站','mainText':'线路一','subText':'站点二',"
                + "'planData':[{'text':'步行'},{'text':'线路一'},{'text':'步行'}],"
                + "'location':{'index':1,'remainStations':3},'pathRemainTime':360,'scheme':'private'}}");
        check(bus.title.contains("下一站") && bus.body.contains("剩3站") && bus.seconds == 360 && bus.transitIndex == 1);
        check(!bus.details.toString().contains("private"));
        check(parse(TRANSIT, "{'cardData':{'arrived':true}}").end);
        check(parse(TRANSIT, "{'cardData':{'userStop':true}}").end);
        check(parse(TRANSIT, "{'cardData':{'planData':[]}}") == null);
        check(parse(TAXI, "{'param':{'title':'司机已到达','orderNotifyId':'private'}}").type == TAXI);
        check(parse(TAXI_V2, "{'param':{'title':'订单已取消'}}").end);
        check(parse(0, "{'title':'随便一条消息'}") == null);
        check(parse(0, "bad") == null && parse(WALK,"{}") == null);
        check(parse(WALK,new String(new char[65537])) == null);

        AmapNavigationSession s = new AmapNavigationSession();
        AmapSceneData backup = new AmapSceneData(0,false,"备用","",10,10,20);
        check(s.direct(signal, 0, 0) == null);
        check(s.notification("a", backup, 1) == null);
        check(s.notification("a", backup, 900) == null && s.nextAt() == 1201);
        check(!s.direct(walk,1000,1000).fallback);
        check(s.tick(1202) == null);
        check(s.notification("a",backup,2000) == null);
        check(s.tick(15999) == null);
        check(s.tick(16000).fallback);
        check(!s.direct(walk,16001,16001).fallback);
        s.removed("other",16002);
        check(s.tick(20000) == null);
        check(s.direct(AmapSceneData.end(RIDE),20001,20001) == null);
        AmapNavigationSession.Change end = s.direct(AmapSceneData.end(WALK),20002,20002);
        check(end.trip.end);
        check(s.direct(walk,19000,20003) == null);
        check(s.direct(walk,20003,20003) == null);
        check(s.notification("a", backup, 20004) == null);
        check(s.direct(ride,20100,20100).round != end.round);
        AmapSceneData anonymous = parse(0, "{'first_desc':'向右转'}");
        check(s.direct(anonymous,20101,20101).trip.type == RIDE);
        check(s.tick(21600) == null);
        check(s.direct(AmapSceneData.end(RIDE),22000,22000).trip.end);
        check(s.tick(23500).trip == null);
        check(s.direct(anonymous,23501,23501) == null);
        check(s.direct(ride,23502,23502) == null);
        check(s.nextAt() == Long.MAX_VALUE);
        check(s.direct(drive,24000,24000).trip == drive);
        check(s.direct(signal,25000,25000).trip.title.equals(drive.title));
        check(s.direct(AmapSceneData.end(DRIVE_GLASS),25001,25001) == null);
        check(s.tick(144000).trip == null);
        check(s.notification("b",backup,146000) == null);
        check(s.tick(147200).fallback);
        s.removed("b",148000);
        check(s.tick(148350).trip == null);
        check(s.direct(walk,150000,150000).trip.percent == 65);
        check(s.direct(anonymous,150001,150001).trip.percent == 65);
        check(s.direct(AmapSceneData.end(WALK),150002,150002).trip.end);
        check(s.tick(151503).trip == null);
        check(s.direct(walk,153003,153003).trip == walk);
        AmapNavigationSession burst = new AmapNavigationSession();
        check(burst.receive(walk,1000,1000) == null);
        for (int i = 1; i < 9; i++) check(burst.receive(anonymous,1000+i*4,1000+i*4) == null);
        check(burst.nextAt() == 1100 && burst.tick(1099) == null);
        AmapSceneData frame = burst.tick(1100).trip;
        check(frame.title.equals(anonymous.title) && frame.percent == walk.percent);
        check(burst.tick(1101) == null);
        check(burst.receive(walk,1200,1200) == null);
        check(burst.receive(AmapSceneData.end(WALK),1201,1201).trip.end);
        check(burst.tick(1300) == null && burst.tick(2701).trip == null);
        check(burst.nextAt() == Long.MAX_VALUE);
        check(burst.receive(drive,3000,3000) == null);
        check(burst.receive(signal,3050,3050) == null);
        check(burst.tick(3100).trip.details.has("trafficLightStatus"));
        NativeStartRetry retry = new NativeStartRetry();
        check(retry.nextDelay(1000) == -1L);
        check(retry.arm(1000) && retry.nextDelay(1000) == 80L);
        check(retry.arm(1080) && retry.nextDelay(3999) == 1L);
        check(!retry.arm(4000) && retry.nextDelay(4000) == -1L);
        retry.reset();
        check(retry.arm(5000) && retry.nextDelay(5000) == 80L);
        retry.reset();
        check(retry.nextDelay(6000) == -1L);
        AmapNavigationSession switching = new AmapNavigationSession();
        check(switching.receive(drive, 7000, 7000) == null);
        check(switching.tick(7100).trip.type == DRIVE);
        AmapNavigationSession.Change reset = switching.reset();
        check(reset.trip == null && switching.nextAt() == Long.MAX_VALUE);
        check(switching.tick(7200) == null);
        check(switching.receive(walk, 7300, 7300) == null);
        check(switching.tick(7400).trip.type == WALK);
        AmapNavigationSession fs = new AmapNavigationSession();
        check(fs.forceStopped(5000) == null);
        AmapSceneData fsTransit = parse(TRANSIT, "{'cardData':{'title':'乘坐 1号线','mainText':'1号线','subText':'五一广场',"
                + "'planData':[{'text':'步行'},{'text':'1号线'},{'text':'2号线'},{'text':'步行'}],"
                + "'location':{'index':2,'remainStations':3},'pathRemainTime':360}}")
                .withDetails(new JSONObject().put(AmapTransitOwnership.DETAIL_SESSION, 10L));
        check(fs.direct(fsTransit, 6000, 6000).trip.type == TRANSIT);
        AmapNavigationSession.Change fsEnd = fs.forceStopped(7000);
        check(fsEnd != null && fsEnd.trip == null && fs.nextAt() == Long.MAX_VALUE);
        check(fs.forceStopped(7001) == null);
        check(fs.direct(fsTransit, 6500, 7100) == null);
        AmapSceneData fsRestarted = fsTransit.withDetails(
                new JSONObject().put(AmapTransitOwnership.DETAIL_SESSION, 11L));
        check(fs.direct(fsRestarted, 7200, 7200).trip.type == TRANSIT);
        fs.removed("amap-10000", false, 7300);
        check(fs.nextAt() == 7200 + AmapNavigationSession.IDLE_TIMEOUT);
        fs.removed("amap-10000", true, 7300);
        check(fs.nextAt() == 10300);
        check(fs.tick(10299) == null);
        check(fs.direct(fsRestarted, 8000, 8000).trip.type == TRANSIT);
        check(fs.nextAt() == 8000 + AmapNavigationSession.IDLE_TIMEOUT);
        fs.removed("amap-10000", true, 8100);
        check(fs.tick(11099) == null);
        check(fs.tick(11100).trip == null);
        System.out.println("AmapMessageTest checks=" + checks);
    }
}
