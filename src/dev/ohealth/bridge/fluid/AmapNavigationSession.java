package dev.ohealth.bridge.fluid;

import org.json.JSONObject;

import static dev.ohealth.bridge.fluid.AmapSceneSource.*;

/**
 * 健康 transport 中唯一的高德导航决策。时间由调用者传入，所有延迟任务只重算当前决策，
 * 不持有旧导航的撤卡指令。独立打车订单走已有的专用模板。
 */
final class AmapNavigationSession {
    static final long INITIAL_WAIT = 1_200L;
    static final long SOURCE_TIMEOUT = 15_000L;
    static final long END_GRACE = 1_500L;
    static final long IDLE_TIMEOUT = 120_000L;
    private static final long REMOVAL_GRACE = 3_000L;
    private static final long NO_TIMER = Long.MAX_VALUE;
    private static final String[] DRIVE_FIELDS = {"trafficLightStatus", "trafficLightDirection",
            "trafficLightRemainSeconds", "isLaneInfo", "directionCount", "iconType"};

    private AmapSceneData active;
    private AmapSceneData pending;
    private String notificationKey;
    private long directAt = -1, lastEvent = -1, lastUpdate, pendingAt, engineAt = -1;
    private long usePendingAt = NO_TIMER, removeAt = NO_TIMER, clearAt = NO_TIMER;
    private long publishAt = NO_TIMER;
    private long ignoreFallbackUntil;
    private int finishedType = -1;
    private long finishedUntil;
    private long round;
    private boolean fallback;
    private long transitToken;
    private long transitClosedToken;
    private long transitYieldedToken;

    static final class Change {
        final AmapSceneData trip;
        final boolean fallback;
        final long round;

        Change(AmapSceneData trip, boolean fallback, long round) {
            this.trip = trip;
            this.fallback = fallback;
            this.round = round;
        }
    }

    private Change changed() {
        publishAt = NO_TIMER;
        return new Change(active, fallback, round);
    }

    // 一次定位会经 JS、设备适配器和厂商格式化器重复到达。每帧都参与状态合成，
    // 窗口从首帧开始，后续消息不可推迟截止时间，结束和清除仍立即下发。
    Change receive(AmapSceneData next, long sent, long now) {
        long due = publishAt;
        long previousRound = round;
        Change update = direct(next, sent, now);
        if (update == null || update.trip.end) return update;
        // 明确重开的首帧立即发布。相同会话的后续刷新仍走 100ms 合并窗口。
        if (round != previousRound && next.type == TRANSIT && transitClosedToken > 0L
                && transitToken > transitClosedToken && next.details != null
                && next.details.optLong(AmapTransitOwnership.DETAIL_SESSION, 0L) == transitToken) {
            return update;
        }
        publishAt = due == NO_TIMER ? now + 100L : due;
        return now >= publishAt ? changed() : null;
    }

    Change direct(AmapSceneData next, long sent, long now) {
        if (next == null || !(AmapSceneData.isNavigation(next.type) || next.type == TRANSIT)
                || sent < lastEvent || sent > now || now - sent > SOURCE_TIMEOUT) return null;
        // 同一次步骑消息还会从未标注模式的厂商适配器返回，不能把骑行切回步行。
        boolean unknown = next.details != null && next.details.optBoolean("unknownFootMode");
        if (unknown && active != null && active.type == RIDE) {
            next = new AmapSceneData(RIDE, next.end, next.title, next.body, next.meters,
                    next.seconds, next.percent, next.arrow, "", -1, next.details);
        } else if (unknown && active != null && active.type == TRANSIT) {
            // 模式未知的步/骑帧不能把已显示的地铁卡当成独立步行接管。
            return null;
        }
        long token = next.details == null ? 0L
                : next.details.optLong(AmapTransitOwnership.DETAIL_SESSION, 0L);
        if (next.type == WALK && next.details != null
                && !unknown && (next.end || !next.title.isEmpty())) {
            long takeover = next.details.optLong(AmapTransitOwnership.DETAIL_TAKEOVER, 0L);
            if (takeover >= transitToken && takeover > transitYieldedToken) {
                transitYieldedToken = takeover;
            }
        }
        if (next.type == TRANSIT) {
            if (token > 0L) {
                // 代际只增不减：旧会话的 103/end（包括新地铁启动后迟到的事件）一律丢弃。
                if (token < transitToken || token <= transitClosedToken
                        || token <= transitYieldedToken) return null;
                if (token > transitToken) transitToken = token;
            } else if (transitYieldedToken > 0L && transitToken <= transitYieldedToken) {
                // 同一版本会给所有地铁帧带代际；无代际的旧帧不能趁 WALK 结束后抢回。
                return null;
            }
        }
        // 实机退出时多个设备通道会先后回放末帧和结束帧，不能再次创建同一业务。
        // 但明确新开的、带更高地铁代际的会话不受上一段结束的回放屏障影响。
        boolean newerTransit = next.type == TRANSIT && token > 0L && token > transitClosedToken;
        if (sent < finishedUntil && !newerTransit && (sameNavigation(finishedType, next.type)
                || (unknown && finishedType == RIDE))) return null;
        boolean same = active != null && sameNavigation(active.type, next.type);
        if (next.end) {
            if (next.type == TRANSIT && token > 0L) {
                // 即使当前没有 Transit 卡，也要封住这个代际，避免同代迟到帧重建。
                if (token > transitClosedToken) transitClosedToken = token;
            }
            if (!same || active.end) return null;
            // 113 眼镜通道可能先于驾车通道关闭，不得提前结束 111 的导航。
            if (next.type == DRIVE_GLASS && active.type == DRIVE) return null;
            lastEvent = sent;
            return finish(next.details != null && next.details.optBoolean("arrived"), now);
        }
        if (next.title.isEmpty()) {
            if (!same || active.end || fallback || !drive(active.type) || now - directAt > SOURCE_TIMEOUT) {
                return null;
            }
            if (next.details != null && next.details.optBoolean("resetDrive")) {
                active = active.withDetails(null);
                return changed();
            }
            active = combine(active, next, true);
            lastEvent = sent;
            // 车道、信号灯等增量不能让已停更的路线永久存活。
            return changed();
        }
        boolean engine = next.details != null && "engine".equals(next.details.optString("source"));
        // 路线通知也标记为 engine。新一程的通知不能被上一程结束画面的等待窗口吞掉。
        if (active != null && active.end && engine && sent < clearAt && !newerTransit) return null;
        if (same && !active.end && !fallback) {
            if (engine) engineAt = now;
            if (!engine && drive(next.type) && engineAt >= 0 && now - engineAt < 5_000L) {
                // 引擎正在逐段更新，不用格式化器缓存的旧路口覆盖它。
                if (next.meters < 0 && next.percent < 0 && next.seconds < 0) return null;
                next = combine(active, next, true);
            } else if (drive(next.type)) {
                next = combine(active, next, false);
            } else if ((next.type == WALK || next.type == RIDE) && now - directAt < SOURCE_TIMEOUT) {
                next = combine(active, next, false);
            }
        } else if (active == null || active.end || !same) {
            round++;
            engineAt = engine ? now : -1;
            if (active != null) notificationKey = null;
        }
        if (engine) engineAt = now;
        active = next;
        fallback = false;
        directAt = lastUpdate = now;
        lastEvent = sent;
        pending = null;
        usePendingAt = removeAt = clearAt = NO_TIMER;
        ignoreFallbackUntil = 0;
        return changed();
    }

    /** 切换到其他业务卡时停止本会话的计时与旧帧，避免稍后重新发布导航。 */
    Change reset() {
        dropNotification();
        if (transitToken > transitClosedToken) transitClosedToken = transitToken;
        active = null;
        pending = null;
        notificationKey = null;
        directAt = lastEvent = lastUpdate = pendingAt = engineAt = -1;
        usePendingAt = removeAt = clearAt = publishAt = NO_TIMER;
        ignoreFallbackUntil = 0;
        finishedType = -1;
        finishedUntil = 0;
        fallback = false;
        round++;
        return changed();
    }

    /** 强停高德后立即撤卡并拒绝早于强停时刻的在途广播，但不影响重启后的新会话。 */
    Change forceStopped(long now) {
        boolean hadState = active != null || pending != null || notificationKey != null
                || publishAt != NO_TIMER || clearAt != NO_TIMER
                || removeAt != NO_TIMER || usePendingAt != NO_TIMER;
        dropNotification();
        if (transitToken > transitClosedToken) transitClosedToken = transitToken;
        active = null;
        pending = null;
        notificationKey = null;
        directAt = lastUpdate = pendingAt = engineAt = -1;
        lastEvent = now;
        usePendingAt = removeAt = clearAt = publishAt = NO_TIMER;
        ignoreFallbackUntil = 0L;
        finishedType = -1;
        finishedUntil = 0L;
        fallback = false;
        if (!hadState) return null;
        round++;
        return changed();
    }

    Change notification(String key, AmapSceneData next, long now) {
        if (key == null || next == null || now < ignoreFallbackUntil) return null;
        // 独立 WALK 接管后，旧地铁通知不能通过 fallback 再建一张 Lite。
        if (next.type == TRANSIT && transitYieldedToken > 0L
                && (transitToken <= transitYieldedToken
                || transitClosedToken >= transitToken)) return null;
        if (next.end) {
            if (active == null || active.end || (notificationKey != null && !key.equals(notificationKey))) {
                if (key.equals(notificationKey)) dropNotification();
                return null;
            }
            if (!fallback && now - directAt < SOURCE_TIMEOUT) {
                dropNotification();
                removeAt = now + REMOVAL_GRACE;
                return null;
            }
            return finish(next.details != null && next.details.optBoolean("arrived"), now);
        }
        if (next.title.isEmpty()) return null;
        notificationKey = key;
        removeAt = NO_TIMER;
        pending = next;
        pendingAt = now;
        if (active != null && fallback) return useFallback(now);
        // 第一份候选决定等待截止时间，持续刷新的通知不能无限延后首卡。
        if (active == null) {
            if (usePendingAt == NO_TIMER) usePendingAt = now + INITIAL_WAIT;
        } else {
            usePendingAt = directAt + SOURCE_TIMEOUT;
        }
        return tick(now);
    }

    void removed(String key, long now) {
        removed(key, false, now);
    }

    void removed(String key, boolean navNotification, long now) {
        boolean keyMatched = key != null && key.equals(notificationKey);
        if (!keyMatched && !navNotification) return;
        if (keyMatched) dropNotification();
        if (active != null && !active.end) {
            long grace = (keyMatched && fallback) ? 350L : REMOVAL_GRACE;
            long target = now + grace;
            if (target < removeAt) removeAt = target;
        }
    }

    Change tick(long now) {
        if (now >= clearAt || now >= removeAt
                || (active != null && now - lastUpdate >= IDLE_TIMEOUT)) {
            return clear(now);
        }
        if (now >= publishAt) return changed();
        if (now >= usePendingAt && pending != null) {
            if (now - pendingAt > SOURCE_TIMEOUT) {
                pending = null;
                usePendingAt = NO_TIMER;
                return null;
            }
            return useFallback(now);
        }
        return null;
    }

    long nextAt() {
        return Math.min(Math.min(Math.min(clearAt, removeAt), publishAt),
                Math.min(usePendingAt, active == null ? NO_TIMER : lastUpdate + IDLE_TIMEOUT));
    }

    private Change useFallback(long now) {
        if (active == null) round++;
        int type = active != null && pending.type == 0 ? active.type : pending.type;
        active = new AmapSceneData(type, false, pending.title, pending.body, pending.meters,
                pending.seconds, pending.percent, pending.arrow, pending.transitNodes,
                pending.transitIndex, pending.details);
        fallback = true;
        lastUpdate = now;
        pending = null;
        usePendingAt = NO_TIMER;
        return changed();
    }

    private Change finish(boolean arrived, long now) {
        dropNotification();
        finishedType = active.type;
        finishedUntil = now + REMOVAL_GRACE;
        JSONObject details = new JSONObject();
        try { details.put("arrived", arrived); } catch (Exception ignored) {}
        active = AmapSceneData.end(active.type).withDetails(details);
        clearAt = now + END_GRACE;
        lastUpdate = now;
        ignoreFallbackUntil = clearAt;
        return changed();
    }

    private Change clear(long now) {
        dropNotification();
        active = null;
        clearAt = NO_TIMER;
        directAt = engineAt = -1;
        ignoreFallbackUntil = now + END_GRACE;
        return changed();
    }

    private void dropNotification() {
        notificationKey = null;
        pending = null;
        usePendingAt = removeAt = NO_TIMER;
    }

    private static boolean drive(int type) { return type == DRIVE || type == DRIVE_GLASS; }

    private static boolean sameNavigation(int a, int b) {
        return a == 0 || a == b || (drive(a) && drive(b));
    }

    private static AmapSceneData combine(AmapSceneData old, AmapSceneData next, boolean delta) {
        AmapSceneData text = delta ? old : next;
        JSONObject merged = new JSONObject();
        try {
            if (text.details != null) merged = new JSONObject(text.details.toString());
            if (old.title.equals(text.title) && old.details != null) {
                for (String key : DRIVE_FIELDS) {
                    if (!merged.has(key) && old.details.has(key)) merged.put(key, old.details.opt(key));
                }
            }
            if (next.details != null) {
                for (String key : DRIVE_FIELDS) {
                    if (next.details.has(key)) merged.put(key, next.details.opt(key));
                }
            }
        } catch (Exception ignored) {}
        byte[] arrow = next.arrow != null ? next.arrow : (text.title.equals(old.title) ? old.arrow : null);
        return new AmapSceneData(text.type, false, text.title, text.body,
                next.meters >= 0 ? next.meters : old.meters,
                next.seconds >= 0 ? next.seconds : old.seconds,
                next.percent >= 0 ? next.percent : old.percent, arrow, "", -1, merged);
    }
}
