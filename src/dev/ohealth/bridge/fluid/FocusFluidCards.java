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
    private static final String MMS_PKG = "com.android.mms";
    private static final long VERIFY_CODE_EXPIRY_MS = 300_000L;
    private static final String PREFS = "ohealth_bridge_focus_cards";

    private final boolean enabled;
    private final boolean nativeMode;
    private final Object removeTarget;
    private final Method remove;
    private final Map<String, Card> cards = new HashMap<>();
    private final Map<String, Runnable> expiryTasks = new HashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile Set<String> trackedPackages;

    FocusFluidCards(boolean enabled, boolean nativeMode,
                    Object removeTarget, Method remove) {
        this.enabled = enabled;
        this.nativeMode = nativeMode;
        this.removeTarget = removeTarget;
        this.remove = remove;
    }

    boolean accepts(StatusBarNotification sbn) {
        if (!enabled || sbn == null) {
            return false;
        }
        String pkg = sbn.getPackageName();
        return acceptsPackage(pkg, nativeMode);
    }

    static boolean acceptsPackage(String pkg, boolean nativeMode) {
        return pkg != null
                && !AmapRouteSource.AMAP_PACKAGE.equals(pkg)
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
    synchronized boolean tryHandlePosted(Context context, StatusBarNotification sbn, String connection)
            throws ReflectiveOperationException {
        if (!accepts(sbn) || context == null) {
            return false;
        }
        if (nativeMode && TaobaoSeedlingData.PACKAGE_NAME.equals(sbn.getPackageName())
                && TaobaoSeedlingChannel.isConfirmedFlash(context, sbn)) {
            // Native Taobao flash owns this notification even when it arrived
            // after the replay's first snapshot or the same key changed from
            // ordinary logistics.  Withdraw any legacy compatibility card for
            // this key and never route the original/private payload through it.
            withdraw(prefs(context), cardId(sbn.getKey()));
            return true;
        }
        if (nativeMode && ExpressPickupChannel.isConfirmedExpressPickup(context, sbn)) {
            withdraw(prefs(context), cardId(sbn.getKey()));
            return true;
        }
        if (nativeMode && OfficialLiteSeedlingChannel.isConfirmedOwned(context, sbn)) {
            withdraw(prefs(context), cardId(sbn.getKey()));
            return true;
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
            withdraw(prefs(context), cardId(sbn.getKey()));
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

        String id = cardId(sbn.getKey());
        SharedPreferences prefs = prefs(context);
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || n.visibility == Notification.VISIBILITY_SECRET) {
            withdraw(prefs, id);
            return false;
        }

        boolean voiceAssist = VOICE_ASSIST_PROXY.equals(pkg);
        boolean mms = MMS_PKG.equals(pkg);
        boolean proxy = PROXY.equals(pkg) || voiceAssist || mms;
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
            if (focus != null && focus.isMemoryCalendarIsland()) {
                target = "com.heytap.health:calendar";
            } else {
                if (!isVoiceAssistPickup(title, text, focus)) {
                    return false;
                }
                target = supports(cl, "com.heytap.health:pickup")
                        ? "com.heytap.health:pickup" : "com.MobileTicket";
            }
        } else if (mms) {
            if (focus == null || !focus.isVerificationCode()) {
                return false;
            }
            target = "com.heytap.health:verify_code";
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

        // 只有成功发送的卡片参与去重。撤卡同时丢弃指纹和该通知的取餐图片。
        Card previous = cards.get(id);
        String stored = prefs.getString(id, null);
        if (stored != null && !target.equals(stored)) {
            withdraw(prefs, id);
            previous = null;
        }
        final byte[] picture = focus != null && focus.mainIconPng != null ? focus.mainIconPng
                : FluidNotificationContent.iconPng(context, n.getLargeIcon());
        int fingerprint = Objects.hash(title, text, focus == null ? 0 : focus.contentFingerprint(),
                Arrays.hashCode(picture));
        if (previous != null && previous.matches(target, connection, fingerprint)) {
            return true;
        }
        final byte[] icon = appIcon(context, target.indexOf(':') < 0 ? target : pkg);
        FluidTemplateSpec spec = FluidTemplateRouter.route(target, title, text, icon, picture, focus,
                previous == null ? null : previous.pickupAssets);
        if (spec == null) {
            withdraw(prefs, id);
            return false;
        }
        if (nativeMode && !Config.get().fluidSync && !"travel".equals(spec.sceneName)) {
            return false;
        }

        final String accessCode;
        final int accessCodeQuality;
        boolean upgradedFromDuplicate = false;
        if ("access-code".equals(spec.sceneName)) {
            accessCode = ExpressPickupChannel.normalizeCode(
                    spec.pickupAssets != null ? spec.pickupAssets.code : "");
            accessCodeQuality = computeAccessCodeQuality(focus);
            if (!accessCode.isEmpty()) {
                if (nativeMode && ExpressPickupChannel.hasActiveCode(accessCode)) {
                    withdraw(prefs, id);
                    return true;
                }
                Map<String, Card> snapshot = new HashMap<>(cards);
                for (Map.Entry<String, Card> entry : snapshot.entrySet()) {
                    if (id.equals(entry.getKey())) {
                        continue;
                    }
                    Card other = entry.getValue();
                    if ("access-code".equals(other.scene) && accessCode.equals(other.accessCode)) {
                        if (accessCodeQuality <= other.accessCodeQuality) {
                            return true;
                        }
                        withdraw(prefs, entry.getKey());
                        upgradedFromDuplicate = true;
                    }
                }
            }
        } else {
            accessCode = "";
            accessCodeQuality = 0;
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
            alert = !upgradedFromDuplicate
                    && shouldAlert(!target.equals(stored), previous, spec) ? 1 : 0;
        }
        final int cardNumId = Integer.parseInt(id);
        final boolean isBaiduTaxi = BaiduTransitHook.BAIDU_MAP_PKG.equals(target)
                && "taxi-2step".equals(spec.sceneName);
        final int seedlingKind;
        final int seedlingSlot;
        final String sentTag;
        final boolean baiduTaxiCanUseSeedling = isBaiduTaxi && BaiduSeedlingChannel.isReady();
        if (baiduTaxiCanUseSeedling) {
            BaiduSeedlingChannel.setNotificationKey(sbn.getKey());
        }
        if (baiduTaxiCanUseSeedling
                && BaiduSeedlingChannel.tryPublish(title, text, spec, alert)
                == BaiduSeedlingChannel.PublishResult.DELIVERED) {
            if (stored != null && remove != null) {
                final Bundle stalePayload = new Bundle();
                stalePayload.putString("sbn_package", stored);
                stalePayload.putInt("sbn_id", cardNumId);
                remove.invoke(removeTarget, stalePayload);
                prefs.edit().remove(id).apply();
            }
            seedlingKind = 1;
            seedlingSlot = 0;
            sentTag = "sent taxi-2step (seedling)";
        } else if (nativeMode && CompatFluidChannel.isReady()) {
            int compatSlot = CompatFluidChannel.tryPublish(
                    sbn.getKey(), sbn.getPostTime(), target, title, text, spec, alert);
            if (compatSlot >= 0) {
                if (stored != null && remove != null) {
                    final Bundle stalePayload = new Bundle();
                    stalePayload.putString("sbn_package", stored);
                    stalePayload.putInt("sbn_id", cardNumId);
                    remove.invoke(removeTarget, stalePayload);
                    prefs.edit().remove(id).apply();
                }
                seedlingKind = 3;
                seedlingSlot = compatSlot;
                sentTag = "sent " + spec.sceneName + " (miums-compat slot=" + compatSlot + ")";
            } else {
                return false;
            }
        } else {
            return false;
        }
        Card sent = new Card(sbn.getKey(), target, connection, fingerprint, spec,
                nextPickup1MinAlerted, nextArrivedAlerted, nextTrip3MinAlerted,
                seedlingKind, seedlingSlot, accessCode, accessCodeQuality);
        cards.put(id, sent);
        if ("verify-code".equals(spec.sceneName)) {
            Context appCtx = context.getApplicationContext();
            scheduleExpiry(appCtx != null ? appCtx : context, id, VERIFY_CODE_EXPIRY_MS);
        } else if (focus != null && focus.islandTimeoutSec >= 30) {
            Context appCtx = context.getApplicationContext();
            scheduleExpiry(appCtx != null ? appCtx : context, id, focus.islandTimeoutSec * 1000L);
        } else {
            cancelExpiry(id);
        }
        if (previous == null && sent.seedlingKind == 3
                && ("access-code".equals(spec.sceneName) || "verify-code".equals(spec.sceneName))) {
            schedulePickupImageRefresh(target, title, text, icon, picture, focus, id, cardNumId, sent);
        }
        record(sentTag);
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
        synchronized (this) {
            withdraw(prefs(context), cardId(sbn.getKey()));
        }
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

    synchronized void removeBaiduNavigationCards(Context context) throws ReflectiveOperationException {
        if (context == null) {
            return;
        }
        SharedPreferences prefs = prefs(context);
        Map<String, Card> snapshot = new HashMap<>(cards);
        for (Map.Entry<String, Card> entry : snapshot.entrySet()) {
            Card card = entry.getValue();
            if (BaiduTransitHook.BAIDU_MAP_PKG.equals(card.pkg) && !"taxi-2step".equals(card.scene)) {
                withdraw(prefs, entry.getKey());
            }
        }
    }

    synchronized void replay(Context context, StatusBarNotification[] active, String connection)
            throws ReflectiveOperationException {
        SharedPreferences prefs = prefs(context);
        Set<String> liveIds = new HashSet<>();
        if (enabled) {
            for (StatusBarNotification sbn : active) {
                if (!accepts(sbn)) {
                    continue;
                }
                String id = cardId(sbn.getKey());
                try {
                    if (tryHandlePosted(context, sbn, connection)) {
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

    synchronized void withdrawByKeyAndCode(Context context, String key, String normCode)
            throws ReflectiveOperationException {
        if (context == null) {
            return;
        }
        SharedPreferences prefs = prefs(context);
        if (key != null && !key.isEmpty()) {
            withdraw(prefs, cardId(key));
        }
        if (normCode != null && !normCode.isEmpty()) {
            Map<String, Card> snapshot = new HashMap<>(cards);
            for (Map.Entry<String, Card> entry : snapshot.entrySet()) {
                Card card = entry.getValue();
                if ("access-code".equals(card.scene) && normCode.equals(card.accessCode)) {
                    withdraw(prefs, entry.getKey());
                }
            }
        }
    }

    private static int computeAccessCodeQuality(HyperOsFocusParser.FocusData focus) {
        if (focus == null) {
            return 0;
        }
        int score = 0;
        if (focus.isMemoryBusiness()) {
            score += 4;
        }
        if (focus.mainIconPng != null && focus.mainIconPng.length > 0) {
            score += 2;
        }
        if (focus.productRawPng != null && focus.productRawPng.length > 0) {
            score += 1;
        }
        if (!focus.brandName.isEmpty()) {
            score += 1;
        }
        return score;
    }

    private static boolean isTransientVoiceAssistState(Bundle extras) {
        return ExpressPickupChannel.isTransientVoiceAssistState(extras);
    }

    private static boolean isVoiceAssistPickup(String title, String text,
                                               HyperOsFocusParser.FocusData focus) {
        if (focus != null && focus.isMemoryCalendarIsland()) {
            return false;
        }
        String all = (title == null ? "" : title) + " " + (text == null ? "" : text);
        if (!FluidTemplateRouter.extractPickupCode(all).isEmpty()) {
            return true;
        }
        if (focus != null && !focus.isFoodDelivery() && !focus.isCarHailing()) {
            if (focus.isMemoryCodeIsland()) {
                return !focus.islandRightText.isEmpty()
                        || PickupCardHelper.looksLikeCode(focus.highlightTitle)
                        || PickupCardHelper.looksLikeCode(title)
                        || !PickupCardHelper.findCodeInText(all).isEmpty();
            }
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

    static boolean isBaiduTaxi(Bundle extras, String title, String text) {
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
        set.add(MMS_PKG);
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
                "com.cainiao.wireless", "com.fcbox.hivebox", "com.sf.activity",
        };
        set.addAll(Arrays.asList(fallback));
        set.remove(Config.TARGET_PKG);
        set.remove(AmapRouteSource.AMAP_PACKAGE);
        set.remove(Config.MODULE_PKG);
        return set;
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
                                            final String cardIdStr, final int cardNumId, final Card expected) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    synchronized (FocusFluidCards.this) {
                        if (cards.get(cardIdStr) != expected) return;
                        FluidTemplateSpec retrySpec = FluidTemplateRouter.route(
                                target, title, text, icon, picture, focus, expected.pickupAssets);
                        if (retrySpec != null && expected.seedlingKind == 3) {
                            CompatFluidChannel.tryPublish(expected.key,
                                    System.currentTimeMillis(), target, title, text, retrySpec, 0);
                            record("pickup_image_refresh (miums-compat)");
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }, 1500L);
    }

    // 通知 key 含用户、来源包、通知 ID 和 tag。同码或同车次不能证明属于同一订单。
    private String cardId(String key) {
        return cardId(cards, key);
    }

    static String cardId(Map<String, Card> cards, String key) {
        for (Map.Entry<String, Card> entry : cards.entrySet()) {
            if (key.equals(entry.getValue().key)) return entry.getKey();
        }
        int hash = key.hashCode();
        String id;
        do {
            id = String.valueOf(0x60000000 | (hash++ & 0x1fffffff));
        } while (cards.containsKey(id));
        return id;
    }

    private void scheduleExpiry(final Context appCtx, final String id, long delayMs) {
        if (appCtx == null || id == null || delayMs <= 0L) {
            return;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                synchronized (FocusFluidCards.this) {
                    if (expiryTasks.get(id) != this) return;
                    try {
                        withdraw(prefs(appCtx), id);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        cancelExpiry(id);
        expiryTasks.put(id, task);
        mainHandler.postDelayed(task, delayMs);
    }

    private void cancelExpiry(String id) {
        Runnable old = expiryTasks.remove(id);
        if (old != null) mainHandler.removeCallbacks(old);
    }

    private void withdraw(SharedPreferences prefs, final String id) throws ReflectiveOperationException {
        cancelExpiry(id);
        String storedPkg = prefs.getString(id, null);
        Card removedCard = cards.remove(id);
        if (removedCard != null && removedCard.seedlingKind == 1) {
            BaiduSeedlingChannel.clearIfPage(BaiduSeedlingData.PAGE_TAXI_PROGRESS);
            record("removed baidu-taxi-seedling id=" + id);
        } else if (removedCard != null && removedCard.seedlingKind == 2) {
            TravelSeedlingChannel.clearSlot(removedCard.seedlingSlot);
            record("removed travel-seedling slot=" + removedCard.seedlingSlot + " id=" + id);
        } else if (removedCard != null && removedCard.seedlingKind == 3) {
            CompatFluidChannel.clearByKey(removedCard.key);
            record("removed miums-compat slot=" + removedCard.seedlingSlot + " id=" + id);
        }
        if (storedPkg == null && removedCard != null && removedCard.seedlingKind == 0) {
            storedPkg = removedCard.pkg;
        }
        if (storedPkg == null || remove == null) {
            return;
        }
        final Bundle payload = new Bundle();
        payload.putString("sbn_package", storedPkg);
        payload.putInt("sbn_id", Integer.parseInt(id));
        remove.invoke(removeTarget, payload);
        prefs.edit().remove(id).apply();
        record("removed pkg=" + storedPkg + " id=" + id);
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (FocusFluidCards.this) {
                    if (cards.containsKey(id)) return;
                    try {
                        remove.invoke(removeTarget, payload);
                    } catch (Throwable ignored) {
                    }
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
                || text.contains("取餐") || text.contains("取单")
                || text.contains("排队号") || text.contains("排队码")
                || text.contains("寄存柜") || text.contains("储物柜") || text.contains("寄存码")) {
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

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void record(String status) {
        Xp.log("OHealthBridge.Fluid", status);
        Diag.record("focus_fluid", status);
    }

    static final class Card {
        final String key;
        final PickupCardHelper.Assets pickupAssets;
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
        final int seedlingKind;
        final int seedlingSlot;
        final String accessCode;
        final int accessCodeQuality;

        boolean matches(String target, String currentConnection, int content) {
            return pkg.equals(target) && connection.equals(currentConnection) && fingerprint == content;
        }

        Card(String key, String pkg, String connection, int fingerprint, FluidTemplateSpec spec,
             boolean taxiPickup1MinAlerted, boolean taxiArrivedAlerted, boolean taxiTrip3MinAlerted) {
            this(key, pkg, connection, fingerprint, spec,
                    taxiPickup1MinAlerted, taxiArrivedAlerted, taxiTrip3MinAlerted, 0, 0, "", 0);
        }

        Card(String key, String pkg, String connection, int fingerprint, FluidTemplateSpec spec,
             boolean taxiPickup1MinAlerted, boolean taxiArrivedAlerted, boolean taxiTrip3MinAlerted,
             int seedlingKind, int seedlingSlot, String accessCode, int accessCodeQuality) {
            this.key = key;
            this.pickupAssets = spec.pickupAssets;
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
            this.seedlingKind = seedlingKind;
            this.seedlingSlot = seedlingSlot;
            this.accessCode = accessCode == null ? "" : accessCode;
            this.accessCodeQuality = accessCodeQuality;
        }
    }
}
