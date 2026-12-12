/* Scene routing and notification-level handling adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;

/** 管理扩展流体云卡片，支持小米超级岛双通道分拣与去重。 */
final class FocusFluidCards {
    private static final String PROXY = "com.miui.personalassistant";
    private static final String VOICE_ASSIST_PROXY = "com.miui.voiceassist";
    private static final String PREFS = "ohealth_bridge_focus_cards";

    private final boolean enabled;
    private final Object postTarget;
    private final Method post;
    private final Object removeTarget;
    private final Method remove;
    private final Map<String, Card> cards = new HashMap<>();
    private final Map<String, String> lastSig = new HashMap<>();
    private final Map<String, String> keyToCardId = new HashMap<>();
    private final Map<String, String> pickupCodeToCardId = new HashMap<>();
    private final Map<String, String> travelNoToCardId = new HashMap<>();
    private final Map<String, Runnable> expiryTasks = new HashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile Set<String> trackedPackages;

    FocusFluidCards(boolean enabled, Object postTarget, Method post, Object removeTarget, Method remove) {
        this.enabled = enabled;
        this.postTarget = postTarget;
        this.post = post;
        this.removeTarget = removeTarget;
        this.remove = remove;
    }

    boolean accepts(StatusBarNotification sbn) {
        if (!enabled || sbn == null) {
            return false;
        }
        String pkg = sbn.getPackageName();
        return !AmapRouteSource.AMAP_PACKAGE.equals(pkg)
                && !Config.TARGET_PKG.equals(pkg)
                && !Config.MODULE_PKG.equals(pkg);
    }

    boolean needsReplay(Context context) {
        return enabled || !prefs(context).getAll().isEmpty();
    }

    /**
     * 处理非高德应用的新增/更新通知。
     *
     * @return {@code true} 表示已被流体云通道接管（调用方应跳过原普通通知通道，避免双推送）；
     *         {@code false} 表示应放行给 OPPO 健康原生普通通知通道。
     */
    boolean tryHandlePosted(Context context, StatusBarNotification sbn, String connection)
            throws ReflectiveOperationException {
        if (!accepts(sbn) || context == null) {
            return false;
        }
        ClassLoader cl = context.getClassLoader();
        if (cl == null) {
            cl = FocusFluidCards.class.getClassLoader();
        }
        String pkg = sbn.getPackageName();
        if (!isTrackedPackage(cl, pkg)) {
            return false;
        }
        Notification n = sbn.getNotification();
        boolean hasFocus = n != null && (hasFocusParam(n.extras)
                || (VOICE_ASSIST_PROXY.equals(pkg) && HyperOsFocusParser.hasAnyFocusRv(n.extras)));
        if (!hasFocus) {
            withdrawByKeyIfTracked(context, sbn);
            return false;
        }

        if (BaiduTransitHook.BAIDU_MAP_PKG.equals(pkg)) {
            Bundle ex = n.extras;
            String quickTitle = ex != null
                    ? String.valueOf(ex.getCharSequence(Notification.EXTRA_TITLE, "")) : "";
            String quickText = ex != null
                    ? String.valueOf(ex.getCharSequence(Notification.EXTRA_TEXT, "")) : "";
            String quickTicker = n.tickerText != null ? n.tickerText.toString() : "";
            if (!isBaiduTaxi(ex, quickTitle, quickText + " " + quickTicker)) {
                return true;
            }
        }

        if (connection == null) {
            return false;
        }

        String id = effectiveCardId(sbn);
        SharedPreferences prefs = prefs(context);
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || n.visibility == Notification.VISIBILITY_SECRET) {
            withdraw(prefs, id);
            clearSig(sbn.getKey());
            return false;
        }

        boolean voiceAssist = VOICE_ASSIST_PROXY.equals(pkg);
        boolean proxy = PROXY.equals(pkg) || voiceAssist;
        boolean directlyWhitelisted = !proxy && supports(cl, pkg);
        if (!proxy && !directlyWhitelisted) {
            return false;
        }
        if (voiceAssist && isTransientVoiceAssistState(n.extras)) {
            return false;
        }

        HyperOsFocusParser.FocusData focus = HyperOsFocusParser.parse(sbn, context);
        if (focus != null && focus.cancelled) {
            withdraw(prefs, id);
            clearSig(sbn.getKey());
            return true;
        }

        String[] body = FluidNotificationContent.text(n, focus);
        String title = body[0].isEmpty() ? pkg : body[0];
        String text = body[1];
        if (title.isEmpty() && text.isEmpty()) {
            withdraw(prefs, id);
            return false;
        }

        String target;
        if (directlyWhitelisted) {
            target = pkg;
        } else if (voiceAssist) {
            if (!isVoiceAssistPickup(title, text, focus)) {
                return false;
            }
            target = supports(cl, "com.heytap.health:pickup")
                    ? "com.heytap.health:pickup" : "com.MobileTicket";
        } else {
            target = targetForProxy(cl, title + " " + text);
        }
        if (target == null) {
            return false;
        }
        if (BaiduTransitHook.BAIDU_MAP_PKG.equals(target)
                && !isBaiduTaxi(n.extras, title, text)
                && (focus == null || !focus.isCarHailing())) {
            withdraw(prefs, id);
            return true;
        }

        if (isDuplicate(sbn, title, text)) {
            return true;
        }

        final byte[] icon = appIcon(context, target.indexOf(':') < 0 ? target : pkg);
        final byte[] picture = focus != null && focus.mainIconPng != null ? focus.mainIconPng
                : FluidNotificationContent.iconPng(context, n.getLargeIcon());
        FluidTemplateSpec spec = FluidTemplateRouter.route(target, title, text, icon, picture, focus);
        if (spec == null) {
            withdrawByKeyIfTracked(context, sbn);
            return false;
        }

        // 取餐码/取件码：按码值合并同一张表端卡片 ID，避免摘要帧与主岛并存造成双卡
        if ("access-code".equals(spec.sceneName) && !spec.pickupCode.isEmpty()) {
            synchronized (cards) {
                String stable = pickupCodeToCardId.get(spec.pickupCode);
                if (stable == null) {
                    stable = String.valueOf(0x61000000 | (spec.pickupCode.hashCode() & 0x1fffffff));
                    pickupCodeToCardId.put(spec.pickupCode, stable);
                }
                id = stable;
                keyToCardId.put(sbn.getKey(), stable);
            }
        } else if ("travel".equals(spec.sceneName) && !spec.travelNo.isEmpty()) {
            synchronized (cards) {
                String stable = travelNoToCardId.get(spec.travelNo);
                if (stable == null) {
                    stable = String.valueOf(0x62000000 | (spec.travelNo.hashCode() & 0x1fffffff));
                    travelNoToCardId.put(spec.travelNo, stable);
                }
                Iterator<Map.Entry<String, String>> it = keyToCardId.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, String> entry = it.next();
                    if (stable.equals(entry.getValue()) && !sbn.getKey().equals(entry.getKey())) {
                        it.remove();
                    }
                }
                id = stable;
                keyToCardId.put(sbn.getKey(), stable);
            }
        }

        final int fingerprint = progressFingerprint(focus, new String[]{title, text}, spec, picture);
        Card previous;
        String stored;
        synchronized (cards) {
            previous = cards.get(id);
            if (previous != null && target.equals(previous.pkg) && connection.equals(previous.connection)
                    && fingerprint == previous.fingerprint) {
                return true;
            }
            stored = prefs.getString(id, null);
        }
        if (stored != null && !target.equals(stored)) {
            withdraw(prefs, id);
        }
        final boolean nextPickup1MinAlerted;
        final boolean nextArrivedAlerted;
        final boolean nextTrip3MinAlerted;
        final int alert;
        if ("taxi-2step".equals(spec.sceneName) && !spec.taxiStage.isEmpty()) {
            boolean reset = previous == null || !"taxi-2step".equals(previous.scene)
                    || "calling".equals(spec.taxiStage);
            boolean p1 = !reset && previous.taxiPickup1MinAlerted;
            boolean arr = !reset && previous.taxiArrivedAlerted;
            boolean t3 = !reset && previous.taxiTrip3MinAlerted;
            boolean fire = false;
            if ("approaching".equals(spec.taxiStage)
                    && spec.taxiEtaMin >= 0 && spec.taxiEtaMin <= 1 && !p1) {
                p1 = true;
                fire = true;
            } else if ("arrived".equals(spec.taxiStage) && !arr) {
                arr = true;
                fire = true;
            } else if ("in_trip".equals(spec.taxiStage)
                    && spec.taxiEtaMin >= 0 && spec.taxiEtaMin <= 3 && !t3) {
                t3 = true;
                fire = true;
            }
            nextPickup1MinAlerted = p1;
            nextArrivedAlerted = arr;
            nextTrip3MinAlerted = t3;
            alert = fire ? 1 : 0;
        } else {
            nextPickup1MinAlerted = false;
            nextArrivedAlerted = false;
            nextTrip3MinAlerted = false;
            alert = shouldAlert(!target.equals(stored), previous, spec) ? 1 : 0;
        }
        final int cardNumId = Integer.parseInt(id);
        post.invoke(postTarget, FluidCardPayload.build(target, title, text, spec, cardNumId, alert));
        synchronized (cards) {
            cards.put(id, new Card(target, connection, fingerprint, spec,
                    nextPickup1MinAlerted, nextArrivedAlerted, nextTrip3MinAlerted));
        }
        prefs.edit().putString(id, target).apply();
        if (focus != null && focus.islandTimeoutSec >= 30) {
            Context appCtx = context.getApplicationContext();
            scheduleExpiry(appCtx != null ? appCtx : context, id, focus.islandTimeoutSec * 1000L);
        } else {
            cancelExpiry(id);
        }
        if (previous == null && "access-code".equals(spec.sceneName)) {
            schedulePickupImageRefresh(target, title, text, icon, picture, focus, id, cardNumId);
        }
        record("sent " + spec.sceneName);
        return true;
    }

    void handleRemoved(Context context, StatusBarNotification sbn) throws ReflectiveOperationException {
        if (!accepts(sbn) || context == null) {
            return;
        }
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();
        if (BaiduTransitHook.BAIDU_MAP_PKG.equals(pkg) && n != null
                && ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                || (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0)) {
            boolean isTaxi = n.extras != null && isBaiduTaxi(
                    n.extras,
                    AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_TITLE)),
                    AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_TEXT)));
            if (!isTaxi && !hasOtherActiveBaiduOngoing(context, sbn.getKey())) {
                BaiduTransitBridge.onBaiduOngoingNotificationRemoved(context.getClassLoader());
            }
        }
        clearSig(sbn.getKey());
        boolean stillReferenced = withdrawByKeyIfTracked(context, sbn);
        if (PROXY.equals(pkg) || VOICE_ASSIST_PROXY.equals(pkg)) {
            Xp.log("OHealthBridge.Fluid", "removed_cb pkg=" + pkg
                    + " id=" + effectiveCardId(sbn) + " stillRef=" + stillReferenced);
        }
    }

    private boolean withdrawByKeyIfTracked(Context context, StatusBarNotification sbn)
            throws ReflectiveOperationException {
        if (context == null || sbn == null) {
            return false;
        }
        String id;
        boolean stillReferenced = false;
        synchronized (cards) {
            String mapped = keyToCardId.remove(sbn.getKey());
            id = mapped != null ? mapped : cardId(sbn);
            if (mapped != null) {
                for (String otherId : keyToCardId.values()) {
                    if (mapped.equals(otherId)) {
                        stillReferenced = true;
                        break;
                    }
                }
                if (!stillReferenced) {
                    while (pickupCodeToCardId.values().remove(mapped)) {
                    }
                    while (travelNoToCardId.values().remove(mapped)) {
                    }
                }
            }
        }
        if (!stillReferenced) {
            withdraw(prefs(context), id);
        }
        return stillReferenced;
    }

    private static boolean hasOtherActiveBaiduOngoing(Context context, String removedKey) {
        if (!(context instanceof android.service.notification.NotificationListenerService)) {
            return false;
        }
        try {
            StatusBarNotification[] active = ((android.service.notification.NotificationListenerService) context)
                    .getActiveNotifications();
            if (active == null) {
                return false;
            }
            for (StatusBarNotification other : active) {
                if (other == null || (removedKey != null && removedKey.equals(other.getKey()))) {
                    continue;
                }
                if (!BaiduTransitHook.BAIDU_MAP_PKG.equals(other.getPackageName())) {
                    continue;
                }
                Notification on = other.getNotification();
                if (on == null) {
                    continue;
                }
                if ((on.flags & Notification.FLAG_ONGOING_EVENT) == 0
                        && (on.flags & Notification.FLAG_FOREGROUND_SERVICE) == 0) {
                    continue;
                }
                boolean isTaxi = on.extras != null && isBaiduTaxi(
                        on.extras,
                        AmapFluidBridge.clean(on.extras.getCharSequence(Notification.EXTRA_TITLE)),
                        AmapFluidBridge.clean(on.extras.getCharSequence(Notification.EXTRA_TEXT)));
                if (!isTaxi) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    void removeBaiduNavigationCards(Context context) throws ReflectiveOperationException {
        if (context == null) {
            return;
        }
        SharedPreferences prefs = prefs(context);
        Map<String, Card> snapshot;
        synchronized (cards) {
            snapshot = new HashMap<>(cards);
        }
        for (Map.Entry<String, Card> entry : snapshot.entrySet()) {
            Card card = entry.getValue();
            if (BaiduTransitHook.BAIDU_MAP_PKG.equals(card.pkg) && !"taxi-2step".equals(card.scene)) {
                withdraw(prefs, entry.getKey());
            }
        }
    }

    void replay(Context context, StatusBarNotification[] active, String connection)
            throws ReflectiveOperationException {
        SharedPreferences prefs = prefs(context);
        Set<String> liveIds = new HashSet<>();
        if (enabled) {
            for (StatusBarNotification sbn : active) {
                if (!accepts(sbn)) {
                    continue;
                }
                String id = effectiveCardId(sbn);
                try {
                    if (tryHandlePosted(context, sbn, connection)) {
                        synchronized (cards) {
                            String mapped = keyToCardId.get(sbn.getKey());
                            if (mapped != null) {
                                id = mapped;
                            }
                        }
                        liveIds.add(id);
                    } else {
                        withdraw(prefs, id);
                    }
                } catch (RuntimeException | ReflectiveOperationException e) {
                    record("replay_card_failed " + e.getClass().getSimpleName());
                }
            }
        }
        for (String id : prefs.getAll().keySet()) {
            if (!liveIds.contains(id)) {
                withdraw(prefs, id);
            }
        }
    }

    private static boolean isTransientVoiceAssistState(Bundle extras) {
        if (extras == null) {
            return false;
        }
        String raw = extras.getString("miui.focus.param");
        if (raw == null || raw.trim().isEmpty()) {
            raw = extras.getString("miui.focus.param.custom");
        }
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        return raw.contains("xiaoai_thinking")
                || raw.contains("\"autoplay\":true")
                || raw.contains("\"islandProperty\":0")
                || raw.contains("\"islandTimeout\":10")
                || raw.contains("\"记忆中\"");
    }

    private static boolean isVoiceAssistPickup(String title, String text,
                                               HyperOsFocusParser.FocusData focus) {
        String all = (title == null ? "" : title) + " " + (text == null ? "" : text);
        if (!FluidTemplateRouter.extractPickupCode(all).isEmpty()) {
            return true;
        }
        if (focus != null && !focus.isFoodDelivery()) {
            String label = PickupCardHelper.extractPickupLabel(
                    focus.islandLeftText, focus.islandText, title, text);
            if (label != null) {
                return PickupCardHelper.looksLikeCode(focus.islandRightText)
                        || PickupCardHelper.looksLikeCode(focus.highlightTitle)
                        || PickupCardHelper.looksLikeCode(title)
                        || !PickupCardHelper.findCodeInText(all).isEmpty();
            }
        }
        return false;
    }

    private static boolean hasFocusParam(Bundle extras) {
        if (extras == null) {
            return false;
        }
        String param = extras.getString("miui.focus.param");
        if (param != null && !param.trim().isEmpty()) {
            return true;
        }
        String custom = extras.getString("miui.focus.param.custom");
        return custom != null && !custom.trim().isEmpty();
    }

    private static boolean isBaiduTaxi(Bundle extras, String title, String text) {
        if (FluidTemplateRouter.isBaiduTaxiNotification(title, text)) {
            return true;
        }
        if (extras == null) {
            return false;
        }
        String raw = extras.getString("miui.focus.param");
        if (raw == null || raw.trim().isEmpty()) {
            raw = extras.getString("miui.focus.param.custom");
        }
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        return raw.contains("\"carHailing\"") || raw.contains("\"business\":\"taxi\"");
    }

    private boolean isTrackedPackage(ClassLoader cl, String pkg) {
        if (pkg == null || pkg.isEmpty() || Config.TARGET_PKG.equals(pkg)) {
            return false;
        }
        Set<String> set = trackedPackages;
        if (set == null) {
            set = buildTrackedPackages(cl);
            trackedPackages = set;
        }
        return set.contains(pkg);
    }

    private static Set<String> buildTrackedPackages(ClassLoader cl) {
        Set<String> set = new HashSet<>();
        set.add(PROXY);
        set.add(VOICE_ASSIST_PROXY);
        try {
            Object def = OHealthCompat.getDefaultApps(cl);
            if (def instanceof Collection) {
                for (Object item : (Collection<?>) def) {
                    if (item instanceof String && !((String) item).isEmpty()) {
                        set.add((String) item);
                    }
                }
            }
            Object map = OHealthCompat.getSupportAppsMap(cl);
            if (map instanceof Map) {
                for (Object k : ((Map<?, ?>) map).keySet()) {
                    if (k instanceof String && !((String) k).isEmpty()) {
                        set.add((String) k);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        String[] fallback = {
                "com.baidu.BaiduMap", "com.autonavi.minimap",
                "com.sdu.didi.psnger", "com.jingyao.easybike",
                "me.ele", "com.sankuai.meituan", "com.sankuai.meituan.takeoutnew",
                "com.MobileTicket", "com.crgt.ilife", "com.umetrip.android.msky.app",
                "com.jingdong.app.mall", "com.taobao.taobao", "com.eg.android.AlipayGphone",
                "com.pupumall.customer", "com.taobao.movie.android", "cn.damai",
        };
        set.addAll(Arrays.asList(fallback));
        set.remove(Config.TARGET_PKG);
        set.remove(AmapRouteSource.AMAP_PACKAGE);
        set.remove(Config.MODULE_PKG);
        return set;
    }

    private boolean isDuplicate(StatusBarNotification sbn, String title, String body) {
        String key = sbn.getKey();
        Bundle extras = sbn.getNotification() != null ? sbn.getNotification().extras : null;
        String focusRaw = extras != null ? extras.getString("miui.focus.param") : null;
        String focusCustom = extras != null ? extras.getString("miui.focus.param.custom") : null;
        String focusTicker = extras != null ? extras.getString("miui.focus.ticker") : null;
        Bundle focusPics = extras != null ? extras.getBundle("miui.focus.pics") : null;
        int picsSig = focusPicsSig(focusPics);
        String sig = title + '\u0001' + body
                + '\u0001' + (focusRaw == null ? "" : focusRaw.hashCode())
                + '\u0001' + (focusCustom == null ? "" : focusCustom.hashCode())
                + '\u0001' + (focusTicker == null ? "" : focusTicker)
                + '\u0001' + picsSig;
        synchronized (lastSig) {
            if (sig.equals(lastSig.get(key))) {
                return true;
            }
            if (lastSig.size() > 256) {
                lastSig.clear();
            }
            lastSig.put(key, sig);
        }
        return false;
    }

    private void clearSig(String key) {
        if (key == null) {
            return;
        }
        synchronized (lastSig) {
            lastSig.remove(key);
        }
    }

    private static int focusPicsSig(Bundle pics) {
        if (pics == null || pics.isEmpty()) {
            return 0;
        }
        int h = 1;
        for (String k : pics.keySet()) {
            Object v = pics.get(k);
            h = 31 * h + (k == null ? 0 : k.hashCode());
            h = 31 * h + (v == null ? 0 : System.identityHashCode(v));
        }
        return h;
    }

    private static boolean shouldAlert(boolean first, Card previous, FluidTemplateSpec spec) {
        if (first || previous == null) {
            return first;
        }
        if (!"navigation".equals(spec.sceneName)) {
            return previous.stage != spec.stateFingerprint;
        }
        if (spec.navOffRoute) {
            return !previous.navOffRoute;
        }
        return !previous.navOffRoute && previous.navAngle == spec.navAngle
                && previous.navMeters >= 0 && spec.navMeters >= 0
                && spec.navMeters <= previous.navMeters + 30 && spec.navBucket > previous.navBucket;
    }

    private void schedulePickupImageRefresh(final String target, final String title,
                                            final String text, final byte[] icon,
                                            final byte[] picture,
                                            final HyperOsFocusParser.FocusData focus,
                                            final String cardIdStr, final int cardNumId) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    synchronized (cards) {
                        if (!cards.containsKey(cardIdStr)) {
                            return;
                        }
                    }
                    FluidTemplateSpec retrySpec = FluidTemplateRouter.route(
                            target, title, text, icon, picture, focus);
                    if (retrySpec != null) {
                        post.invoke(postTarget,
                                FluidCardPayload.build(target, title, text, retrySpec, cardNumId, 0));
                        record("pickup_image_refresh");
                    }
                } catch (Throwable ignored) {
                }
            }
        }, 1500L);
    }

    private String effectiveCardId(StatusBarNotification sbn) {
        synchronized (cards) {
            String mapped = keyToCardId.get(sbn.getKey());
            if (mapped != null) {
                return mapped;
            }
        }
        return cardId(sbn);
    }

    private static String cardId(StatusBarNotification sbn) {
        return String.valueOf(0x60000000 | (sbn.getKey().hashCode() & 0x1fffffff));
    }

    private void scheduleExpiry(final Context appCtx, final String id, long delayMs) {
        if (appCtx == null || id == null || delayMs <= 0L) {
            return;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                synchronized (cards) {
                    expiryTasks.remove(id);
                }
                try {
                    withdraw(prefs(appCtx), id);
                } catch (Throwable ignored) {
                }
            }
        };
        synchronized (cards) {
            Runnable old = expiryTasks.put(id, task);
            if (old != null) {
                mainHandler.removeCallbacks(old);
            }
        }
        mainHandler.postDelayed(task, delayMs);
    }

    private void cancelExpiry(String id) {
        if (id == null) {
            return;
        }
        Runnable old;
        synchronized (cards) {
            old = expiryTasks.remove(id);
        }
        if (old != null) {
            mainHandler.removeCallbacks(old);
        }
    }

    private void withdraw(SharedPreferences prefs, final String id) throws ReflectiveOperationException {
        cancelExpiry(id);
        String pkg = prefs.getString(id, null);
        Card removedCard;
        synchronized (cards) {
            removedCard = cards.remove(id);
            while (pickupCodeToCardId.values().remove(id)) {
            }
            while (travelNoToCardId.values().remove(id)) {
            }
        }
        if (pkg == null && removedCard != null) {
            pkg = removedCard.pkg;
        }
        if (pkg == null) {
            return;
        }
        final Bundle payload = new Bundle();
        payload.putString("sbn_package", pkg);
        payload.putInt("sbn_id", Integer.parseInt(id));
        remove.invoke(removeTarget, payload);
        prefs.edit().remove(id).apply();
        record("removed pkg=" + pkg + " id=" + id);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (cards) {
                    if (cards.containsKey(id)) {
                        return;
                    }
                }
                try {
                    remove.invoke(removeTarget, payload);
                } catch (Throwable ignored) {
                }
            }
        }, 600L);
    }

    private static boolean supports(ClassLoader cl, String pkg) {
        return OHealthCompat.getSupportApp(cl, pkg) != null;
    }

    static String targetForProxy(ClassLoader cl, String text) {
        String candidate;
        if (text.contains("12306") || text.contains("铁路") || text.contains("检票口")
                || text.contains("车厢") || text.contains("高铁") || text.contains("动车")
                || text.contains("火车") || text.contains("乘车码")) {
            candidate = "com.MobileTicket";
        } else if (text.contains("航班") || text.contains("登机口") || text.contains("航站楼")
                || text.contains("值机") || text.contains("起飞") || text.contains("航旅")) {
            candidate = "com.umetrip.android.msky.app";
        } else if (!FluidTemplateRouter.extractPickupCode(text).isEmpty()
                || text.contains("取餐") || text.contains("取单")) {
            candidate = "com.heytap.health:pickup";
        } else if (text.contains("快递") || text.contains("驿站") || text.contains("派送")
                || text.contains("揽收") || text.contains("签收") || text.contains("菜鸟")) {
            candidate = "com.heytap.health:express";
        } else if (text.contains("饿了么")) {
            candidate = "me.ele";
        } else if (text.contains("美团") || text.contains("外卖") || text.contains("骑手")) {
            candidate = "com.sankuai.meituan.takeoutnew";
        } else if (text.contains("滴滴") || text.contains("网约车") || text.contains("快车")
                || text.contains("专车") || text.contains("接驾")) {
            candidate = "com.sdu.didi.psnger";
        } else if (text.contains("电影") || text.contains("影院")) {
            candidate = "com.taobao.movie.android";
        } else if (text.contains("演出") || text.contains("演唱会") || text.contains("大麦")) {
            candidate = "cn.damai";
        } else {
            candidate = "com.MobileTicket";
        }
        return supports(cl, candidate) ? candidate : "com.MobileTicket";
    }

    private static byte[] appIcon(Context context, String pkg) {
        try {
            return FluidNotificationContent.drawableToPng(context.getPackageManager().getApplicationIcon(pkg));
        } catch (PackageManager.NameNotFoundException ignored) {
            return null;
        }
    }

    private static int progressFingerprint(HyperOsFocusParser.FocusData focus, String[] body,
                                           FluidTemplateSpec spec, byte[] picture) {
        int progress = focus == null ? -1 : focus.progress;
        int slider = focus == null ? 0 : Arrays.hashCode(focus.progressIconPng);
        return Objects.hash(body[0], body[1], spec.sceneName, spec.stateFingerprint, progress,
                Arrays.hashCode(picture), slider);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void record(String status) {
        Xp.log("OHealthBridge.Fluid", status);
        Diag.record("focus_fluid", status);
    }

    private static final class Card {
        final String pkg;
        final String connection;
        final int fingerprint;
        final int stage;
        final String scene;
        final int navAngle;
        final int navMeters;
        final int navBucket;
        final boolean navOffRoute;
        final boolean taxiPickup1MinAlerted;
        final boolean taxiArrivedAlerted;
        final boolean taxiTrip3MinAlerted;

        Card(String pkg, String connection, int fingerprint, FluidTemplateSpec spec,
             boolean taxiPickup1MinAlerted, boolean taxiArrivedAlerted, boolean taxiTrip3MinAlerted) {
            this.pkg = pkg;
            this.connection = connection;
            this.fingerprint = fingerprint;
            this.stage = spec.stateFingerprint;
            this.scene = spec.sceneName;
            this.navAngle = spec.navAngle;
            this.navMeters = spec.navMeters;
            this.navBucket = spec.navBucket;
            this.navOffRoute = spec.navOffRoute;
            this.taxiPickup1MinAlerted = taxiPickup1MinAlerted;
            this.taxiArrivedAlerted = taxiArrivedAlerted;
            this.taxiTrip3MinAlerted = taxiTrip3MinAlerted;
        }
    }
}
