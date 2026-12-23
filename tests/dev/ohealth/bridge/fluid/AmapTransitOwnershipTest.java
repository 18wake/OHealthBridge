package dev.ohealth.bridge.fluid;

import org.json.JSONObject;

import static dev.ohealth.bridge.fluid.AmapSceneSource.TRANSIT;
import static dev.ohealth.bridge.fluid.AmapSceneSource.WALK;

/** 地铁被独立步行接管、步行结束及新地铁恢复的 JVM 回归。 */
public final class AmapTransitOwnershipTest {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("transit ownership check " + (checks + 1));
        checks++;
    }

    private static AmapSceneData transit(String title) {
        return new AmapSceneData(TRANSIT, false, title, "下一站", 300, 120, 40);
    }

    private static AmapSceneData walk(String title) {
        return new AmapSceneData(WALK, false, title, "", 20, 8, 10);
    }

    private static long session(AmapSceneData data) {
        return data == null || data.details == null ? 0L
                : data.details.optLong(AmapTransitOwnership.DETAIL_SESSION, 0L);
    }

    private static long takeover(AmapSceneData data) {
        return data == null || data.details == null ? 0L
                : data.details.optLong(AmapTransitOwnership.DETAIL_TAKEOVER, 0L);
    }

    private static AmapSceneData taggedEnd(int type, long session) {
        JSONObject details = new JSONObject();
        details.put(AmapTransitOwnership.DETAIL_SESSION, session);
        return new AmapSceneData(type, true, "", "", -1, -1, -1).withDetails(details);
    }

    private static AmapSceneData taggedWalkEnd(long takeover) {
        JSONObject details = new JSONObject();
        details.put(AmapTransitOwnership.DETAIL_TAKEOVER, takeover);
        return new AmapSceneData(WALK, true, "", "", -1, -1, -1).withDetails(details);
    }

    private static void ordinaryMetroStillEnds() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        Object oldPage = new Object();
        Object newPage = new Object();

        AmapSceneData old = ownership.transit(transit("旧地铁"), oldPage, false);
        long oldSession = session(old);
        check(oldSession > 0L && takeover(old) == 0L);
        check(session(ownership.transit(transit("旧地铁刷新"), oldPage, false)) == oldSession);
        // 同页重复“结束导航”只绑定页面，不新开会话，也不会产生步行接管。
        check(ownership.navigationStarted(oldPage));
        check(session(ownership.transit(transit("旧地铁导航刷新"), oldPage, false)) == oldSession);
        check(takeover(ownership.transit(transit("旧地铁导航刷新2"), oldPage, false)) == 0L);
        check(!ownership.navigationStarted(oldPage));

        AmapSceneData stop = ownership.navigationStopped(oldPage);
        check(stop != null && stop.type == TRANSIT && stop.end && session(stop) == oldSession);
        // 真正结束后，同页/无页 103 不能复活旧会话；新页面可重新进入。
        check(ownership.transit(transit("结束后同页103"), oldPage, false) == null);
        check(ownership.transit(transit("结束后无页103"), null, false) == null);
        check(ownership.navigationStopped(oldPage) == null);
        AmapSceneData reopened = ownership.transit(transit("重新进入地铁"), newPage, false);
        check(session(reopened) > oldSession && takeover(reopened) == 0L);
    }

    private static void walkingAndNewMetro() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        Object oldPage = new Object();
        Object newPage = new Object();
        AmapSceneData old = ownership.transit(transit("旧地铁"), oldPage, false);
        long oldSession = session(old);

        AmapSceneData walking = ownership.walk(walk("开始步行"));
        check(takeover(walking) == oldSession && session(walking) == 0L);

        // 接管期间旧会话的所有被动刷新、结束与取消都不能再改所有权。
        check(ownership.transit(transit("旧地铁无页103"), null, false) == null);
        check(ownership.transit(transit("旧地铁同页103"), oldPage, false) == null);
        check(ownership.transit(AmapSceneData.end(TRANSIT), null, false) == null);
        check(ownership.transit(AmapSceneData.end(TRANSIT), oldPage, false) == null);
        check(ownership.navigationStopped(oldPage) == null);
        check(ownership.pageDestroyed(oldPage, true) == null);
        check(ownership.endForSession(oldSession) == null);

        AmapSceneData walkEnd = ownership.walk(AmapSceneData.end(WALK));
        check(walkEnd.end && takeover(walkEnd) == oldSession);
        // 步行已撤，但同一旧会话仍是 taken，不能靠无代际 103 复活。
        check(ownership.transit(transit("步行后旧103"), null, false) == null);
        check(ownership.transit(transit("步行后旧页103"), oldPage, false) == null);
        check(ownership.endForSession(oldSession) == null);

        AmapSceneData fresh = ownership.transit(transit("新地铁"), newPage, false);
        long newSession = session(fresh);
        check(fresh != null && newSession > oldSession && takeover(fresh) == 0L);
        check(ownership.transit(transit("旧页103"), oldPage, false) == null);
        // 已绑定新页面后，无页面的当前通道刷新只能属于新会话，不能改变代际。
        AmapSceneData freshRefresh = ownership.transit(transit("新地铁无页刷新"), null, false);
        check(freshRefresh != null && session(freshRefresh) == newSession
                && takeover(freshRefresh) == 0L);
        check(ownership.transit(AmapSceneData.end(TRANSIT), oldPage, false) == null);
        check(ownership.endForSession(oldSession) == null);
        check(session(ownership.transit(transit("新地铁刷新"), newPage, false)) == newSession);

        AmapSceneData newEnd = ownership.transit(AmapSceneData.end(TRANSIT), newPage, false);
        check(newEnd != null && newEnd.end && session(newEnd) == newSession);
        check(ownership.transit(transit("旧新页103"), newPage, false) == null);
        AmapSceneData again = ownership.transit(transit("再开地铁"), new Object(), false);
        check(session(again) > newSession && takeover(again) == 0L);
    }

    private static void explicitRestartOnOldPage() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        Object oldPage = new Object();
        Object otherPage = new Object();
        AmapSceneData old = ownership.transit(transit("旧地铁"), oldPage, false);
        long oldSession = session(old);

        AmapSceneData walking = ownership.walk(walk("开始步行"));
        check(takeover(walking) == oldSession);
        // 接管期间同页重复 setText("结束导航") 是重绘，不能解锁旧 103。
        check(!ownership.navigationStarted(oldPage));
        check(ownership.transit(transit("重复标签后的旧103"), oldPage, false) == null);
        // 真正点了“开始导航”后只做内部记录，先撤掉旧地铁不能撤掉步行。
        check(ownership.navigationStopped(oldPage) == null);
        check(takeover(ownership.walk(walk("步行仍继续"))) == oldSession);
        check(ownership.transit(transit("停止后启动前的旧103"), oldPage, false) == null);
        // 真实停止已记录；此后同页明确“结束导航”才开始新一段导航。
        check(ownership.navigationStarted(oldPage));
        AmapSceneData restarted = ownership.transit(transit("同页重新导航"), oldPage, false);
        long restartedSession = session(restarted);
        check(restartedSession > oldSession && takeover(restarted) == 0L);
        // 尚无 103 页面时，另一页面可以补绑为帧页面，但仍属于这个新代际。
        AmapSceneData other = ownership.transit(transit("补绑帧页面"), otherPage, false);
        check(other != null && session(other) == restartedSession);
        check(ownership.transit(transit("第三个页面103"), new Object(), false) == null);
        check(!ownership.navigationStarted(oldPage));
        check(session(ownership.transit(transit("重绘"), oldPage, false)) == restartedSession);
    }

    private static void takeoverRecordsRealStopAndDestroyOnly() {
        Object firstPage = new Object();
        Object unrelatedPage = new Object();
        AmapTransitOwnership stopped = new AmapTransitOwnership();
        long oldStopSession = session(stopped.transit(transit("旧地铁"), firstPage, false));
        check(takeover(stopped.walk(walk("步行接管"))) == oldStopSession);
        check(stopped.navigationStopped(unrelatedPage) == null);
        check(!stopped.navigationStarted(firstPage));
        check(stopped.navigationStopped(firstPage) == null);
        check(stopped.transit(transit("旧103仍被挡"), firstPage, false) == null);
        check(stopped.navigationStarted(firstPage));
        AmapSceneData restarted = stopped.transit(transit("停止后新地铁"), firstPage, false);
        check(session(restarted) > oldStopSession && takeover(restarted) == 0L);

        AmapTransitOwnership destroyed = new AmapTransitOwnership();
        long oldDestroySession = session(destroyed.transit(transit("旧地铁"), firstPage, false));
        check(takeover(destroyed.walk(walk("步行接管"))) == oldDestroySession);
        check(destroyed.pageDestroyed(unrelatedPage, true) == null);
        check(!destroyed.navigationStarted(firstPage));
        check(destroyed.pageDestroyed(firstPage, true) == null);
        check(destroyed.transit(transit("销毁后的旧103"), firstPage, false) == null);
        check(destroyed.navigationStarted(firstPage));
        AmapSceneData reopened = destroyed.transit(transit("销毁后新地铁"), firstPage, false);
        check(session(reopened) > oldDestroySession && takeover(reopened) == 0L);
    }

    private static void sameRouteImmediateRestartKeepsFramePage() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        AmapNavigationSession health = new AmapNavigationSession();
        Object labelPage = new Object();
        Object framePage = new Object();
        // 实机顺序：导航标签先建立会话，随后 103 从另一个 AjxContext 到达首帧。
        check(ownership.navigationStarted(labelPage));
        AmapSceneData old = ownership.transit(transit("旧路线"), framePage, false);
        long oldSession = session(old);
        check(old != null && oldSession > 0L);
        check(health.direct(old, 1000, 1000).trip.type == TRANSIT);

        // 结束帧与首帧来自同一帧页面，旧卡正常撤销。
        AmapSceneData stop = ownership.transit(AmapSceneData.end(TRANSIT), framePage, false);
        check(stop != null && stop.end && session(stop) == oldSession);
        check(health.direct(stop, 1100, 1100).trip.end);
        // 结束后、明确重开前的旧 103 仍不能复活旧卡。
        check(ownership.transit(transit("结束后的旧帧"), framePage, false) == null);

        // 导航页立即重开，新会话的首帧仍由原帧页面发出。
        check(ownership.navigationStarted(labelPage));
        AmapSceneData reopened = ownership.transit(transit("同路线立即重开"), framePage, false);
        long newSession = session(reopened);
        check(reopened != null && newSession > oldSession && takeover(reopened) == 0L);
        // 撤卡后 3 秒内，新代际首帧也必须越过 finishedUntil 立即恢复。
        AmapNavigationSession.Change resumed = health.direct(reopened, 1200, 1200);
        check(resumed != null && "同路线立即重开".equals(resumed.trip.title));
        // 传输延迟的旧结束即使带旧代际晚到，也不能撤掉新卡。
        check(health.direct(taggedEnd(TRANSIT, oldSession), 1300, 1300) == null);
        check(session(ownership.transit(transit("新路线刷新"), framePage, false)) == newSession);

        // 第二次在新会话尚未收到首帧时点击“开始导航”，再立即重开。
        AmapSceneData newEnd = ownership.navigationStopped(labelPage);
        check(newEnd != null && newEnd.end && session(newEnd) == newSession);
        check(ownership.transit(transit("新会话结束后旧帧"), framePage, false) == null);
        check(ownership.navigationStarted(labelPage));
        AmapSceneData reopenedAgain = ownership.transit(
                transit("同路线再次立即重开"), framePage, false);
        long newestSession = session(reopenedAgain);
        check(reopenedAgain != null && newestSession > newSession && takeover(reopenedAgain) == 0L);
        // 与实机一致：新会话已经建立后，上一会话的结束广播才延迟到达健康端。
        AmapNavigationSession.Change delayedEnd = health.direct(newEnd, 1400, 1450);
        check(delayedEnd != null && delayedEnd.trip.end);
        AmapNavigationSession.Change resumedAgain = health.direct(reopenedAgain, 1500, 1500);
        check(resumedAgain != null && "同路线再次立即重开".equals(resumedAgain.trip.title));
        AmapSceneData finalStop = ownership.navigationStopped(labelPage);
        check(finalStop != null && finalStop.end && session(finalStop) == newestSession);
        check(ownership.transit(transit("最终结束后旧帧"), framePage, false) == null);
    }

    private static void restartCanReplaceFramePage() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        Object label = new Object();
        Object previous = new Object();
        Object replacement = new Object();
        check(ownership.navigationStarted(label));
        long first = session(ownership.transit(transit("首次导航"), previous, false));
        check(first > 0 && ownership.navigationStopped(label) != null);
        check(ownership.navigationStarted(label));
        // 重开后的首帧可能改用新页面。旧页迟到的结束和销毁不能关闭新会话。
        check(ownership.transit(AmapSceneData.end(TRANSIT), previous, false) == null);
        check(ownership.pageDestroyed(previous, true) == null);
        long current = session(ownership.transit(transit("重建帧页面"), replacement, false));
        check(current > first);
        check(ownership.transit(transit("旧页面迟到刷新"), previous, false) == null);
        check(session(ownership.transit(transit("新页面刷新"), replacement, false)) == current);
        check(ownership.navigationStopped(label) != null);
        // 旧页尚未销毁时也能接收新页面的首帧，之后不再让旧页重新绑定。
        Object next = new Object();
        check(ownership.navigationStarted(label));
        long replaced = session(ownership.transit(transit("再次更换页面"), next, false));
        check(replaced > current);
        check(ownership.transit(AmapSceneData.end(TRANSIT), replacement, false) == null);
        check(ownership.transit(transit("上个页面迟到刷新"), replacement, false) == null);
        check(session(ownership.navigationStopped(label)) == replaced);
        check(ownership.navigationStarted(new Object()));
        check(ownership.transit(transit("换导航页后旧帧"), next, false) == null);
    }

    private static void pagelessColdStartAndRestart() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        AmapSceneData cold = ownership.transit(transit("无页面冷启动"), null, false);
        long coldSession = session(cold);
        check(cold != null && coldSession > 0L && takeover(cold) == 0L);
        check(session(ownership.transit(transit("无页面刷新"), null, false)) == coldSession);
        AmapSceneData coldEnd = ownership.transit(AmapSceneData.end(TRANSIT), null, false);
        check(coldEnd != null && coldEnd.end && session(coldEnd) == coldSession);
        // 正常无页路线结束以后，下一条无页 103 仍可开启全新的无页会话。
        AmapSceneData restarted = ownership.transit(transit("无页面再次开始"), null, false);
        long restartedSession = session(restarted);
        check(restarted != null && restartedSession > coldSession && takeover(restarted) == 0L);

        Object page = new Object();
        AmapSceneData bound = ownership.transit(transit("补绑页面"), page, false);
        check(bound != null && session(bound) == restartedSession);
        // 一旦页面身份已知，无页结束无法证明属于当前会话，必须由该页面结束。
        check(ownership.transit(AmapSceneData.end(TRANSIT), null, false) == null);
        AmapSceneData pageEnd = ownership.transit(AmapSceneData.end(TRANSIT), page, false);
        check(pageEnd != null && pageEnd.end && session(pageEnd) == restartedSession);
        // 有页面身份的会话结束后，无页迟到 103 不能再冒充新会话。
        check(ownership.transit(transit("页面结束后无页103"), null, false) == null);
        check(ownership.transit(transit("页面结束后同页103"), page, false) == null);
        AmapSceneData nextPage = ownership.transit(transit("新页面再开"), new Object(), false);
        check(session(nextPage) > restartedSession && takeover(nextPage) == 0L);
    }

    private static void invalidWalkAndStaleTail() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        Object oldPage = new Object();
        long oldSession = session(ownership.transit(transit("旧地铁"), oldPage, false));

        JSONObject unknownDetails = new JSONObject().put("unknownFootMode", true);
        AmapSceneData unknown = new AmapSceneData(WALK, false, "模式未知", "", 20, 8, 10,
                null, "", -1, unknownDetails);
        check(takeover(ownership.walk(unknown)) == 0L);
        check(session(ownership.transit(transit("未知模式后地铁刷新"), oldPage, false))
                == oldSession);
        AmapSceneData empty = new AmapSceneData(WALK, false, "", "", 20, 8, 10);
        check(takeover(ownership.walk(empty)) == 0L);
        check(session(ownership.transit(transit("空帧后地铁刷新"), oldPage, false))
                == oldSession);

        // 健康侧也不能让模式未知/空 WALK 覆盖地铁路线；无效帧上的接管字段也不生效。
        AmapNavigationSession health = new AmapNavigationSession();
        check(health.direct(transit("旧地铁"), 1000, 1000).trip.type == TRANSIT);
        check(health.direct(unknown, 1100, 1100) == null);
        check(health.direct(empty, 1200, 1200) == null);
        AmapNavigationSession.Change stillMetro = health.direct(transit("地铁仍在"), 1300, 1300);
        check(stillMetro != null && stillMetro.trip.type == TRANSIT && !stillMetro.trip.end);

        check(takeover(ownership.walk(walk("真实独立步行"))) == oldSession);
        AmapSceneData fresh = ownership.transit(transit("新地铁"), new Object(), false);
        long freshSession = session(fresh);
        check(freshSession > oldSession && takeover(fresh) == 0L);
        // 新地铁重启后，旧 WALK 的结束尾帧不再交给健康侧，且有代际的旧尾帧也不能关新地铁。
        check(ownership.walk(AmapSceneData.end(WALK)) == null);
        AmapNavigationSession freshHealth = new AmapNavigationSession();
        check(freshHealth.direct(fresh, 2000, 2000).trip.type == TRANSIT);
        check(freshHealth.direct(taggedWalkEnd(oldSession), 2100, 2100) == null);
        JSONObject unknownTakeover = new JSONObject()
                .put(AmapTransitOwnership.DETAIL_TAKEOVER, freshSession)
                .put("unknownFootMode", true);
        AmapSceneData badUnknown = new AmapSceneData(WALK, false, "未知模式", "", 20, 8, 10,
                null, "", -1, unknownTakeover);
        JSONObject emptyTakeover = new JSONObject()
                .put(AmapTransitOwnership.DETAIL_TAKEOVER, freshSession);
        AmapSceneData badEmpty = new AmapSceneData(WALK, false, "", "", 20, 8, 10,
                null, "", -1, emptyTakeover);
        check(freshHealth.direct(badUnknown, 2200, 2200) == null);
        check(freshHealth.direct(badEmpty, 2300, 2300) == null);
        AmapNavigationSession.Change alive = freshHealth.direct(transit("新地铁仍存活"), 2400, 2400);
        check(alive != null && !alive.trip.end && "新地铁仍存活".equals(alive.trip.title));
        AmapNavigationSession.Change freshEnd = freshHealth.direct(
                taggedEnd(TRANSIT, freshSession), 2500, 2500);
        check(freshEnd != null && freshEnd.trip.end);
    }

    private static void sessionSequence() {
        AmapTransitOwnership ownership = new AmapTransitOwnership();
        AmapNavigationSession session = new AmapNavigationSession();
        Object oldPage = new Object();
        Object newPage = new Object();

        AmapSceneData old = ownership.transit(transit("旧地铁"), oldPage, false);
        long oldSession = session(old);
        AmapNavigationSession.Change first = session.direct(old, 1000, 1000);
        check(first != null && first.trip.type == TRANSIT && !first.trip.end);

        AmapSceneData walking = ownership.walk(walk("步行去站"));
        AmapNavigationSession.Change walk = session.direct(walking, 1100, 1100);
        check(walk != null && walk.trip.type == WALK && !walk.fallback);

        // 步行期间旧地铁的被动 103 与旧 end 都不能抢回 Lite。
        check(ownership.transit(transit("地铁中旧103"), null, false) == null);
        check(session.direct(taggedEnd(TRANSIT, oldSession), 1200, 1200) == null);
        check(session.direct(transit("无代际旧103"), 1250, 1250) == null);
        check(session.direct(walk("步行更新"), 1300, 1300).trip.type == WALK);

        AmapSceneData walkEnd = ownership.walk(AmapSceneData.end(WALK));
        check(session.direct(walkEnd, 1400, 1400).trip.end);
        // 步行结束正常撤卡；紧接着的旧 103、旧 end 和无代际旧帧都不能重建。
        check(session.direct(taggedEnd(TRANSIT, oldSession), 1450, 1450) == null);
        check(session.direct(transit("步行后旧103"), 1500, 1500) == null);
        check(session.notification("oldMetro", transit("旧路线通知"), 1600) == null);
        check(session.tick(1550) == null);
        AmapNavigationSession.Change walkCleared = session.tick(3000);
        check(walkCleared != null && walkCleared.trip == null);
        check(session.direct(transit("撤卡后旧103"), 3050, 3050) == null);
        check(session.notification("oldMetro", transit("旧路线通知"), 4600) == null);

        AmapSceneData fresh = ownership.transit(transit("新地铁"), newPage, false);
        long newSession = session(fresh);
        check(newSession > oldSession);
        check(session.receive(fresh, 4700, 4700) == null);
        AmapNavigationSession.Change freshChange = session.tick(4800);
        check(freshChange != null && freshChange.trip.type == TRANSIT
                && "新地铁".equals(freshChange.trip.title) && !freshChange.trip.end);

        // 新地铁已显示时，迟到的旧 end 和旧 103 不能撤卡或改写新代际。
        check(session.direct(taggedEnd(TRANSIT, oldSession), 4900, 4900) == null);
        check(session.direct(taggedEnd(TRANSIT, oldSession - 1L), 4910, 4910) == null);
        AmapSceneData freshUpdate = ownership.transit(transit("新地铁更新"), newPage, false);
        AmapNavigationSession.Change stillFresh = session.direct(freshUpdate, 5000, 5000);
        check(stillFresh != null && !stillFresh.trip.end
                && "新地铁更新".equals(stillFresh.trip.title));

        AmapSceneData newEnd = ownership.transit(AmapSceneData.end(TRANSIT), newPage, false);
        check(session.direct(newEnd, 5100, 5100).trip.end);
        // 真正结束后同代 103 不重建；更高的新代际即使迅速重开也可恢复。
        check(session.direct(taggedEnd(TRANSIT, newSession), 5150, 5150) == null);
        check(session.direct(transit("旧代103"), 5200, 5200) == null);
        AmapSceneData reopened = ownership.transit(transit("迅速重开地铁"), new Object(), false);
        long reopenedSession = session(reopened);
        check(reopenedSession > newSession);
        AmapNavigationSession.Change reopenedChange = session.direct(reopened, 5300, 5300);
        check(reopenedChange != null && !reopenedChange.trip.end
                && "迅速重开地铁".equals(reopenedChange.trip.title));
        check(session.direct(taggedEnd(TRANSIT, reopenedSession), 5400, 5400).trip.end);
        // 走完一段新地铁后，旧通知也不能在没有新代际时通过 fallback 再建卡。
        check(session.notification("oldMetroAgain", transit("旧路线通知2"), 7000) == null);
        AmapNavigationSession.Change reopenedCleared = session.tick(7100);
        check(reopenedCleared != null && reopenedCleared.trip == null);
        check(session.tick(7200) == null);
    }

    private static void explicitBeginBeforeLabel() {
        AmapTransitOwnership owner = new AmapTransitOwnership();
        Object label = new Object();
        Object frame = new Object();
        check(owner.navigationStarted(label));
        long first = session(owner.transit(transit("旧行程"), frame, false));
        check(session(owner.navigationStopped(label)) == first);
        check(owner.transit(transit("普通迟到帧"), frame, false) == null);
        check(owner.transit(transit("已销毁"), frame, true, true) == null);
        check(owner.transit(transit(""), frame, false, true) == null);
        check(owner.transit(transit("无页"), null, false, true) == null);
        check(owner.transit(AmapSceneData.end(TRANSIT), frame, false, true) == null);
        long second = session(owner.transit(transit("新行程"), frame, false, true));
        check(second > first);
        check(!owner.navigationStarted(label));
        check(session(owner.transit(transit("重复启动"), frame, false, true)) == second);
        check(owner.endForSession(first) == null);
        check(session(owner.navigationStopped(label)) == second);
        long third = session(owner.transit(transit("标签页启动"), label, false, true));
        check(third > second);
        check(session(owner.transit(transit("补绑帧页"), frame, false)) == third);
        check(takeover(owner.walk(walk("步行"))) == third);
        check(owner.transit(transit("旧页重放"), frame, false, true) == null);
    }

    private static void restartPublishesFirstRouteNotice() {
        AmapTransitOwnership owner = new AmapTransitOwnership();
        AmapNavigationSession health = new AmapNavigationSession();
        Object label = new Object();
        Object frame = new Object();
        check(owner.navigationStarted(label));
        AmapSceneData first = owner.transit(transit("同一路线"), frame, false);
        AmapNavigationSession.Change old = health.direct(first, 1000, 1000);
        check(old != null);
        AmapSceneData stop = owner.navigationStopped(label);
        check(health.receive(stop, 1100, 1100).trip.end);
        check(owner.navigationStarted(label));
        // 路线通知可能是重开后唯一的首帧，不能等下一次位置更新。
        AmapSceneData notice = owner.transit(transit("同一路线")
                .withDetails(new JSONObject().put("source", "engine")), null, false);
        check(session(notice) > session(first));
        AmapNavigationSession.Change start = health.receive(notice, 1120, 1121);
        check(start != null && start.round > old.round && !start.trip.end);
        check(health.receive(stop, 1122, 1122) == null);
        check(health.receive(first, 1123, 1123) == null);
        check(health.tick(1221) == null);
        AmapSceneData update = owner.transit(transit("同一程刷新"), frame, false);
        check(health.receive(update, 1300, 1300) == null);
        check(health.tick(1400).round == start.round);
        check(health.tick(2600) == null);
        check(health.receive(owner.navigationStopped(label), 2700, 2700).trip.end);
        check(health.receive(transit("无代际旧通知").withDetails(
                new JSONObject().put("source", "engine")), 2710, 2710) == null);
        check(owner.navigationStarted(label));
        AmapSceneData third = owner.transit(transit("第三次首帧"), frame, false);
        AmapNavigationSession.Change immediate = health.receive(third, 2720, 2720);
        check(immediate != null && immediate.round > start.round);
    }

    private static void independentAndDrivingUnaffected() {
        AmapNavigationSession session = new AmapNavigationSession();
        AmapNavigationSession.Change walk = session.direct(walk("纯步行"), 1000, 1000);
        check(walk != null && walk.trip.type == WALK);
        check(session.direct(AmapSceneData.end(WALK), 1500, 1500).trip.end);

        AmapSceneData drive = new AmapSceneData(AmapSceneSource.DRIVE, false,
                "100米后左转", "测试路", 100, 10, 20);
        AmapNavigationSession.Change driving = session.direct(drive, 2000, 2000);
        check(driving != null && driving.trip.type == AmapSceneSource.DRIVE);
        AmapSceneData ride = new AmapSceneData(AmapSceneSource.RIDE, false,
                "50米后右转", "", 50, 8, 10);
        check(session.direct(ride, 2100, 2100).trip.type == AmapSceneSource.RIDE);
    }

    public static void main(String[] args) {
        ordinaryMetroStillEnds();
        walkingAndNewMetro();
        explicitRestartOnOldPage();
        takeoverRecordsRealStopAndDestroyOnly();
        sameRouteImmediateRestartKeepsFramePage();
        restartCanReplaceFramePage();
        pagelessColdStartAndRestart();
        invalidWalkAndStaleTail();
        sessionSequence();
        explicitBeginBeforeLabel();
        restartPublishesFirstRouteNotice();
        independentAndDrivingUnaffected();
        System.out.println("AmapTransitOwnershipTest checks=" + checks);
    }
}
