package dev.ohealth.bridge.fluid;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * 高德进程内地铁会话的所有权与代际。所有行程广播都必须先经过这里：
 * 独立 WALK 接管后，同一旧地铁的残留 103 与旧 end 都不得再影响卡片；
 * 新页面、真实停止/销毁后的同页明确启动，以及未接管的无页面冷启动/重新开始
 * 才能建立新的地铁会话。
 */
final class AmapTransitOwnership {
    static final String DETAIL_SESSION = "transitSession";
    static final String DETAIL_TAKEOVER = "transitTakeover";
    private static final int RETIRED_PAGES = 4;

    private long session;
    private boolean active;
    private boolean takenByWalk;
    private boolean ended;
    private boolean navigationEnded;
    private boolean pageSeen;
    private WeakReference<Object> framePage = new WeakReference<>(null);
    private WeakReference<Object> resumeFrame = new WeakReference<>(null);
    private WeakReference<Object> navigationPage = new WeakReference<>(null);
    private final ArrayDeque<WeakReference<Object>> retired = new ArrayDeque<>();

    /** “结束导航”是同一页新一段导航的明确开始；普通重绘不制造新代际。 */
    synchronized boolean navigationStarted(Object page) {
        if (page == null) return false;
        if (active && !ended) {
            boolean knownPage = same(navigationPage, page) || same(framePage, page);
            if (takenByWalk) {
                // 接管后旧导航页的 setText 重绘不是新启动；只有真实停止/销毁过才允许同页重开。
                if (knownPage && !navigationEnded) return false;
            } else {
                if (same(navigationPage, page) && !navigationEnded) return false;
                if (navigationPage.get() == null && same(framePage, page) && !navigationEnded) {
                    navigationPage = new WeakReference<>(page);
                    return true;
                }
            }
        }
        begin(null, page);
        return true;
    }

    /** “开始导航”只结束当前页面对的会话，旧页迟到的标签不能撤新卡。 */
    synchronized AmapSceneData navigationStopped(Object page) {
        if (page == null || !active || ended) return null;
        boolean matched = same(navigationPage, page)
                || (navigationPage.get() == null && same(framePage, page));
        if (!matched) return null;
        navigationEnded = true;
        if (takenByWalk) return null;
        return close();
    }

    /** 旧页面销毁只有在它仍是当前页面的身份时才结束当前会话。 */
    synchronized AmapSceneData pageDestroyed(Object page, boolean transitPage) {
        if (same(resumeFrame, page)) resumeFrame.clear();
        if (page == null || !active || ended) return null;
        boolean matched = same(navigationPage, page) || same(framePage, page)
                || (navigationPage.get() == null && framePage.get() == null && transitPage);
        if (!matched) return null;
        navigationEnded = true;
        if (takenByWalk) return null;
        return close();
    }

    /** 由外部来源按它看到的地铁代际结束；不会拿旧代际的结束去关闭新会话。 */
    synchronized AmapSceneData endForSession(long expected) {
        if (expected <= 0L || expected != session || !active || ended || takenByWalk) return null;
        navigationEnded = true;
        return close();
    }

    synchronized long session() {
        return session;
    }

    synchronized AmapSceneData transit(AmapSceneData trip, Object page, boolean pageDestroyed) {
        return transit(trip, page, pageDestroyed, false);
    }

    synchronized AmapSceneData transit(AmapSceneData trip, Object page, boolean pageDestroyed,
                                       boolean businessStart) {
        if (trip == null || trip.type != AmapSceneSource.TRANSIT) return trip;
        if (!trip.end) {
            if (pageDestroyed) return null;
            // bizBeginWithData 可早于界面的“结束导航”标签。只接受明确启动且有内容的首帧，
            // 沿用已知页面对，稍后的同页标签只会被识别为重绘。
            if (businessStart && ended && !takenByWalk && !trip.title.isEmpty()
                    && (same(framePage, page) || same(navigationPage, page))) {
                if (same(navigationPage, page)) begin(null, page);
                else begin(page, navigationPage.get());
            }
            return transitFrame(trip, page);
        }
        if (!active || ended) return null;
        if (takenByWalk) return null;
        if (page == null) {
            // 有明确页面身份后，无页面的 end 无法证明属于新会话，不能误撤新卡。
            if (framePage.get() != null || navigationPage.get() != null) return null;
        } else if (!same(framePage, page) && !same(navigationPage, page)) {
            return null;
        } else if (same(navigationPage, page)) {
            navigationEnded = true;
        }
        return close();
    }

    /** 只有带类型且未结束的独立 WALK 才能接管；普通地铁文案不会被解析成 WALK。 */
    synchronized AmapSceneData walk(AmapSceneData trip) {
        if (trip == null || trip.type != AmapSceneSource.WALK) return trip;
        if (!trip.end && usableWalk(trip) && active && !ended && !takenByWalk) {
            takenByWalk = true;
        }
        if (!takenByWalk || session == 0L) {
            // 新地铁已经建立后，旧 WALK 的结束帧不再交给健康侧，更不能撤掉新地铁。
            if (trip.end && active && !ended) return null;
            return trip;
        }
        return decorate(trip, 0L, session);
    }

    private static boolean usableWalk(AmapSceneData trip) {
        if (trip.details != null && trip.details.optBoolean("unknownFootMode")) return false;
        return trip.end || !trip.title.isEmpty();
    }

    private AmapSceneData transitFrame(AmapSceneData trip, Object page) {
        if (page == null) {
            if (active) {
                if (ended || takenByWalk || navigationEnded) return null;
                return decorate(trip, session, 0L);
            }
            // 未接管的无页面冷启动原本就能单独建卡；正常结束后可以重新开始。
            // 有页面身份的会话结束后，无页面的迟到帧不能借机复活。
            if (ended && (takenByWalk || navigationEnded || pageSeen)) return null;
            return beginFrame(trip, null);
        }
        if (same(framePage, page) || same(navigationPage, page)) {
            if (!active || ended || takenByWalk || navigationEnded) return null;
            return decorate(trip, session, 0L);
        }
        // 只有同一导航页明确重开后，才允许上次的独立帧页凭首帧重新绑定。
        boolean canResume = active && !ended && !takenByWalk && !navigationEnded
                && framePage.get() == null && same(resumeFrame, page);
        if (!canResume && retired(page)) return null;
        if (active && !ended) {
            if (takenByWalk) return beginFrame(trip, page);
            if (framePage.get() == null && !navigationEnded) {
                framePage = new WeakReference<>(page);
                resumeFrame.clear();
                pageSeen = true;
                return decorate(trip, session, 0L);
            }
            // 已有帧页面时，第三个页面不能冒充同一会话的更新。
            return null;
        }
        // 真正结束后的同页/无页 103 仍被上面的身份检查挡住；新页面才可重新进入。
        return beginFrame(trip, page);
    }

    private AmapSceneData beginFrame(AmapSceneData trip, Object page) {
        begin(page, null);
        return decorate(trip, session, 0L);
    }

    private void begin(Object frame, Object navigation) {
        // 高德可能复用也可能重建 103 页面。首帧前只保留候选，防止旧页迟到的结束事件撤掉新卡。
        if (!same(navigationPage, navigation)) {
            resumeFrame.clear();
        } else if (framePage.get() != null && !same(framePage, navigation)) {
            resumeFrame = new WeakReference<>(framePage.get());
        }
        retire(framePage.get());
        retire(navigationPage.get());
        framePage = new WeakReference<>(frame);
        navigationPage = new WeakReference<>(navigation);
        pageSeen = frame != null || navigation != null;
        navigationEnded = false;
        active = true;
        ended = false;
        takenByWalk = false;
        long next = System.nanoTime();
        session = next > session ? next : session + 1L;
    }

    private AmapSceneData close() {
        active = false;
        ended = true;
        return decorate(AmapSceneData.end(AmapSceneSource.TRANSIT), session, 0L);
    }

    private void retire(Object page) {
        if (page == null) return;
        Iterator<WeakReference<Object>> iterator = retired.iterator();
        while (iterator.hasNext()) {
            WeakReference<Object> ref = iterator.next();
            Object old = ref.get();
            if (old == null) iterator.remove();
            else if (old == page) return;
        }
        retired.addLast(new WeakReference<>(page));
        while (retired.size() > RETIRED_PAGES) retired.removeFirst();
    }

    private boolean retired(Object page) {
        boolean found = false;
        Iterator<WeakReference<Object>> iterator = retired.iterator();
        while (iterator.hasNext()) {
            WeakReference<Object> ref = iterator.next();
            Object old = ref.get();
            if (old == null) iterator.remove();
            else if (old == page) found = true;
        }
        return found;
    }

    private static boolean same(WeakReference<Object> ref, Object page) {
        return page != null && ref.get() == page;
    }

    private static AmapSceneData decorate(AmapSceneData trip, long session, long takeover) {
        try {
            JSONObject details = trip.details == null
                    ? new JSONObject() : new JSONObject(trip.details.toString());
            if (session > 0L) details.put(DETAIL_SESSION, session);
            if (takeover > 0L) details.put(DETAIL_TAKEOVER, takeover);
            return trip.withDetails(details);
        } catch (Exception ignored) {
            return trip;
        }
    }
}
