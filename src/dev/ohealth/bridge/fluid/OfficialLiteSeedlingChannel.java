package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;
import dev.ohealth.bridge.fluid.OfficialLiteSeedlingData.Result;
import dev.ohealth.bridge.fluid.OfficialLiteSeedlingData.ServiceSpec;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.UmsChannel;
import dev.ohealth.bridge.miums.UmsRenderHook;
import io.github.libxposed.api.XposedInterface;

/**
 * Android adapter for the 9 official signed OPPO WATCH Lite UPK channels.
 *
 * <p>Uses the same bounded-retry and epoch-reconciliation contract as
 * {@link TaobaoSeedlingChannel}, with one {@link TaobaoSeedlingPolicy} per
 * {@code serviceId} so concurrent orders from different apps never collide.</p>
 */
public final class OfficialLiteSeedlingChannel {
    private static final String TAG = "OHealthBridge.OfficialLite";
    static final long RETRY_DELAY_MS = TaobaoSeedlingPolicy.RETRY_DELAY_MS;
    static final String BROADCAST_AMAP_TAXI_KEY = "__broadcast__amap_taxi";

    private static final Map<String, TaobaoSeedlingPolicy<Result>> POLICIES;
    private static final Map<String, String> KEY_OWNER = new HashMap<String, String>();
    private static final Map<String, FluidTemplateSpec> COMPAT_SPECS =
            new ConcurrentHashMap<String, FluidTemplateSpec>();
    private static final Set<String> COMPAT_ACTIVE =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Map<String, OfficialLiteSeedlingData.TaxiVibrateTracker> TAXI_VIBRATE_TRACKERS =
            new HashMap<String, OfficialLiteSeedlingData.TaxiVibrateTracker>();
    private static final Map<String, Boolean> PENDING_VIBRATE =
            new ConcurrentHashMap<String, Boolean>();
    private static final Map<String, String> LAST_TAXI_LOG =
            new ConcurrentHashMap<String, String>();
    private static final Map<String, String> ACTIVE_TAXI_KEY =
            new HashMap<String, String>();
    private static volatile boolean sRegistered;
    private static long eventEpoch;
    private static String lastAmapTaxiKey;

    private static boolean isTaxiService(String serviceId) {
        return OfficialLiteSeedlingData.SID_DIDI.equals(serviceId)
                || OfficialLiteSeedlingData.SID_AMAP_TAXI.equals(serviceId);
    }

    private static OfficialLiteSeedlingData.TaxiVibrateTracker taxiTrackerFor(String serviceId) {
        OfficialLiteSeedlingData.TaxiVibrateTracker tracker = TAXI_VIBRATE_TRACKERS.get(serviceId);
        if (tracker == null) {
            tracker = new OfficialLiteSeedlingData.TaxiVibrateTracker();
            TAXI_VIBRATE_TRACKERS.put(serviceId, tracker);
        }
        return tracker;
    }

    private static void resetTaxiTrackerLocked(String serviceId) {
        if (!isTaxiService(serviceId)) {
            return;
        }
        OfficialLiteSeedlingData.TaxiVibrateTracker tracker = TAXI_VIBRATE_TRACKERS.get(serviceId);
        if (tracker != null) {
            tracker.reset();
        }
        PENDING_VIBRATE.remove(serviceId);
        LAST_TAXI_LOG.remove(serviceId);
        ACTIVE_TAXI_KEY.remove(serviceId);
        UmsChannel.of(serviceId).clearPendingVibrate(0);
    }

    private static void logTaxiDecision(String serviceId, Result data, boolean vibrate) {
        String key = data.taxiStage + "|" + data.taxiEtaMin + "|" + data.taxiNear;
        String prev = LAST_TAXI_LOG.put(serviceId, key);
        if (vibrate || !key.equals(prev)) {
            Xp.log(TAG, "taxi sid=" + serviceId
                    + " stage=" + data.taxiStage
                    + " eta=" + data.taxiEtaMin
                    + " near=" + data.taxiNear
                    + " vibrate=" + vibrate);
        }
    }

    private static void clearServiceLocked(String serviceId) {
        List<String> keysToRemove = new ArrayList<String>();
        for (Map.Entry<String, String> entry : KEY_OWNER.entrySet()) {
            if (serviceId.equals(entry.getValue())) {
                keysToRemove.add(entry.getKey());
            }
        }
        TaobaoSeedlingPolicy<Result> policy = POLICIES.get(serviceId);
        for (String k : keysToRemove) {
            KEY_OWNER.remove(k);
            if (policy != null) {
                policy.remove(k);
            }
        }
        resetTaxiTrackerLocked(serviceId);
    }

    static {
        java.util.Map<String, TaobaoSeedlingPolicy<Result>> map =
                new java.util.LinkedHashMap<String, TaobaoSeedlingPolicy<Result>>();
        for (final ServiceSpec spec : OfficialLiteSeedlingData.specsByServiceId().values()) {
            final UmsChannel channel = UmsChannel.of(spec.serviceId);
            map.put(spec.serviceId,
                    new TaobaoSeedlingPolicy<Result>(new TaobaoSeedlingPolicy.Publisher<Result>() {
                        @Override
                        public int publish(String key, Result data, String fingerprint) {
                            if (!channel.isReady()) {
                                return TaobaoSeedlingPolicy.NOT_READY;
                            }
                            channel.setNotificationKey(0, BROADCAST_AMAP_TAXI_KEY.equals(key) ? null : key);
                            boolean vibrate = Boolean.TRUE.equals(PENDING_VIBRATE.remove(spec.serviceId));
                            boolean accepted = channel.publish(0,
                                    data.json, fingerprint, "official-lite-" + spec.serviceId, vibrate);
                            if (vibrate && !accepted) {
                                PENDING_VIBRATE.put(spec.serviceId, Boolean.TRUE);
                            }
                            return accepted && !channel.hasPendingWrite(0)
                                    ? TaobaoSeedlingPolicy.PUBLISHED
                                    : TaobaoSeedlingPolicy.PENDING;
                        }

                        @Override
                        public void clear() {
                            resetTaxiTrackerLocked(spec.serviceId);
                            channel.clear(0);
                        }
                    }));
        }
        POLICIES = java.util.Collections.unmodifiableMap(map);
    }

    private OfficialLiteSeedlingChannel() {
    }

    static boolean handle(Context context, StatusBarNotification sbn) {
        synchronized (OfficialLiteSeedlingChannel.class) {
            return handleLocked(context, sbn);
        }
    }

    /**
     * Read-only classification for {@link FocusFluidCards} and compatibility replay
     * exclusion. Has no policy, publish, or scheduling side effects.
     */
    static boolean isConfirmedOwned(Context context, StatusBarNotification sbn) {
        if (context == null || sbn == null) {
            return false;
        }
        String pkg = sbn.getPackageName();
        if (!OfficialLiteSeedlingData.isCandidatePackage(pkg)) {
            return false;
        }
        final Notification notification;
        try {
            notification = sbn.getNotification();
        } catch (Throwable ignored) {
            return false;
        }
        if (notification == null
                || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || notification.visibility == Notification.VISIBILITY_SECRET) {
            return false;
        }
        FocusData privateFocus = null;
        FocusData publicFocus = null;
        try {
            privateFocus = HyperOsFocusParser.parse(sbn, context);
        } catch (Throwable ignored) {
        }
        if (notification.publicVersion != null) {
            try {
                publicFocus = HyperOsFocusParser.parse(notification.publicVersion, context, pkg, null);
            } catch (Throwable ignored) {
            }
        }
        return OfficialLiteSeedlingData.matchServiceId(pkg, privateFocus, publicFocus) != null;
    }

    private static boolean handleLocked(Context context, StatusBarNotification sbn) {
        if (context == null || sbn == null) {
            return false;
        }
        String pkg = sbn.getPackageName();
        if (!OfficialLiteSeedlingData.isCandidatePackage(pkg)) {
            return false;
        }
        String key = sbn.getKey();
        if (key == null || key.isEmpty()) {
            return false;
        }
        bumpEventEpochLocked();
        long postTime = sbn.getPostTime();
        final Notification notification;
        try {
            notification = sbn.getNotification();
        } catch (Throwable ignored) {
            return releaseOwnerLocked(key, postTime);
        }
        if (notification != null
                && ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || notification.visibility == Notification.VISIBILITY_SECRET)) {
            return releaseOwnerLocked(key, postTime);
        }
        FocusData privateFocus = null;
        FocusData publicFocus = null;
        try {
            privateFocus = HyperOsFocusParser.parse(sbn, context);
        } catch (Throwable ignored) {
        }
        if (notification != null
                && notification.visibility == Notification.VISIBILITY_PRIVATE
                && notification.publicVersion != null) {
            try {
                publicFocus = HyperOsFocusParser.parse(notification.publicVersion, context, pkg, null);
            } catch (Throwable ignored) {
            }
        }
        String matchedService = OfficialLiteSeedlingData.matchServiceId(pkg, privateFocus, publicFocus);
        if (matchedService == null) {
            if (OfficialLiteSeedlingData.PKG_DIDI.equals(pkg) && notification != null && notification.extras != null) {
                String nTitle = AmapFluidBridge.clean(notification.extras.getCharSequence(Notification.EXTRA_TITLE));
                String nText = AmapFluidBridge.clean(notification.extras.getCharSequence(Notification.EXTRA_TEXT));
                if (OfficialLiteSeedlingData.isDidiTripEndedNotice(nTitle, nText)) {
                    clearServiceLocked(OfficialLiteSeedlingData.SID_DIDI);
                }
            }
            return releaseOwnerLocked(key, postTime);
        }
        Result data = OfficialLiteSeedlingData.buildFromFocus(
                pkg, matchedService, privateFocus, publicFocus, key, System.currentTimeMillis());
        if (data == null) {
            return releaseOwnerLocked(key, postTime);
        }
        String previousService = KEY_OWNER.get(key);
        if (previousService != null && !previousService.equals(matchedService)) {
            TaobaoSeedlingPolicy<Result> prev = POLICIES.get(previousService);
            if (prev != null) {
                prev.handleLost(key, postTime);
            }
            resetTaxiTrackerLocked(previousService);
        }
        KEY_OWNER.put(key, matchedService);
        TaobaoSeedlingPolicy<Result> policy = POLICIES.get(matchedService);
        if (policy == null) {
            return false;
        }
        boolean compat = FluidCardStyleConfig.useCompatCard(context, matchedService);
        if (compat) {
            COMPAT_ACTIVE.add(matchedService);
            FluidTemplateSpec spec = MiumsCompatBridge.buildCompatSpec(
                    context, pkg, matchedService, notification,
                    privateFocus != null ? privateFocus : publicFocus);
            if (spec != null) {
                COMPAT_SPECS.put(matchedService, spec);
            }
        } else {
            COMPAT_ACTIVE.remove(matchedService);
            COMPAT_SPECS.remove(matchedService);
        }
        if (isTaxiService(matchedService)) {
            String prevKey = ACTIVE_TAXI_KEY.get(matchedService);
            if (prevKey != null && !prevKey.equals(key)) {
                resetTaxiTrackerLocked(matchedService);
            }
            ACTIVE_TAXI_KEY.put(matchedService, key);
            boolean vibrate = taxiTrackerFor(matchedService)
                    .shouldVibrate(data.taxiStage, data.taxiEtaMin, data.taxiNear);
            if (vibrate) {
                PENDING_VIBRATE.put(matchedService, Boolean.TRUE);
                data = OfficialLiteSeedlingData.withAlert(data, System.currentTimeMillis());
            }
            logTaxiDecision(matchedService, data, vibrate);
        }
        String fp = data.fingerprint + "|mode=" + (compat ? "compat" : "official");
        return policy.handleFlash(key, postTime,
                new TaobaoSeedlingPolicy.Frame<Result>(data, fp, data.ended));
    }

    private static boolean releaseOwnerLocked(String key, long postTime) {
        String owner = KEY_OWNER.remove(key);
        if (owner == null) {
            return false;
        }
        TaobaoSeedlingPolicy<Result> policy = POLICIES.get(owner);
        boolean handled = policy != null && policy.handleLost(key, postTime);
        if (handled) {
            resetTaxiTrackerLocked(owner);
        }
        return handled;
    }

    /**
     * Route Amap taxi updates (native broadcast or focus notification) to the
     * official {@code 536879321} UPK. Returns {@code false} if
     * {@link NativeSeedlingClient} is not ready so {@link AmapFluidBridge} can
     * fall back to its legacy compatibility card.
     */
    static boolean handleAmapTaxiScene(AmapSceneData event, FocusData focus, String key) {
        if (!UmsChannel.of(OfficialLiteSeedlingData.SID_AMAP_TAXI).isReady()) {
            return false;
        }
        synchronized (OfficialLiteSeedlingChannel.class) {
            bumpEventEpochLocked();
            String effectiveKey = (key != null && !key.isEmpty()) ? key : BROADCAST_AMAP_TAXI_KEY;
            Result data = OfficialLiteSeedlingData.buildAmapTaxiFromScene(
                    event, focus, effectiveKey, System.currentTimeMillis());
            if (data == null) {
                return false;
            }
            TaobaoSeedlingPolicy<Result> policy = POLICIES.get(OfficialLiteSeedlingData.SID_AMAP_TAXI);
            if (policy == null) {
                return false;
            }
            lastAmapTaxiKey = effectiveKey;
            KEY_OWNER.put(effectiveKey, OfficialLiteSeedlingData.SID_AMAP_TAXI);
            boolean compat = FluidCardStyleConfig.useCompatCard(OfficialLiteSeedlingData.SID_AMAP_TAXI);
            if (compat) {
                COMPAT_ACTIVE.add(OfficialLiteSeedlingData.SID_AMAP_TAXI);
                COMPAT_SPECS.put(OfficialLiteSeedlingData.SID_AMAP_TAXI,
                        MiumsCompatBridge.buildAmapTaxiCompatSpec(null, event, focus));
            } else {
                COMPAT_ACTIVE.remove(OfficialLiteSeedlingData.SID_AMAP_TAXI);
                COMPAT_SPECS.remove(OfficialLiteSeedlingData.SID_AMAP_TAXI);
            }
            String prevTaxiKey = ACTIVE_TAXI_KEY.get(OfficialLiteSeedlingData.SID_AMAP_TAXI);
            if (prevTaxiKey != null && !prevTaxiKey.equals(effectiveKey)) {
                resetTaxiTrackerLocked(OfficialLiteSeedlingData.SID_AMAP_TAXI);
            }
            ACTIVE_TAXI_KEY.put(OfficialLiteSeedlingData.SID_AMAP_TAXI, effectiveKey);
            boolean vibrate = taxiTrackerFor(OfficialLiteSeedlingData.SID_AMAP_TAXI)
                    .shouldVibrate(data.taxiStage, data.taxiEtaMin, data.taxiNear);
            if (vibrate) {
                PENDING_VIBRATE.put(OfficialLiteSeedlingData.SID_AMAP_TAXI, Boolean.TRUE);
                data = OfficialLiteSeedlingData.withAlert(data, System.currentTimeMillis());
            }
            logTaxiDecision(OfficialLiteSeedlingData.SID_AMAP_TAXI, data, vibrate);
            String fp = data.fingerprint + "|mode=" + (compat ? "compat" : "official");
            policy.handleFlash(effectiveKey, System.currentTimeMillis(),
                    new TaobaoSeedlingPolicy.Frame<Result>(data, fp, data.ended));
            return true;
        }
    }

    static void clearAmapTaxi(String key) {
        synchronized (OfficialLiteSeedlingChannel.class) {
            if (key == null) {
                if (lastAmapTaxiKey == null) return;
                key = lastAmapTaxiKey;
            } else if (!key.equals(lastAmapTaxiKey)
                    && !OfficialLiteSeedlingData.SID_AMAP_TAXI.equals(KEY_OWNER.get(key))) {
                return;
            }
            bumpEventEpochLocked();
            KEY_OWNER.remove(key);
            if (key.equals(lastAmapTaxiKey)) {
                lastAmapTaxiKey = null;
            }
            TaobaoSeedlingPolicy<Result> policy = POLICIES.get(OfficialLiteSeedlingData.SID_AMAP_TAXI);
            if (policy != null) {
                policy.remove(key);
            }
            resetTaxiTrackerLocked(OfficialLiteSeedlingData.SID_AMAP_TAXI);
        }
    }

    static boolean remove(Context context, String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        synchronized (OfficialLiteSeedlingChannel.class) {
            bumpEventEpochLocked();
            String owner = KEY_OWNER.remove(key);
            if (owner != null) {
                TaobaoSeedlingPolicy<Result> policy = POLICIES.get(owner);
                if (policy != null) {
                    policy.remove(key);
                }
                resetTaxiTrackerLocked(owner);
                return true;
            }
            for (Map.Entry<String, TaobaoSeedlingPolicy<Result>> entry : POLICIES.entrySet()) {
                TaobaoSeedlingPolicy<Result> policy = entry.getValue();
                boolean owned = policy.owns(key);
                policy.remove(key);
                if (owned) {
                    resetTaxiTrackerLocked(entry.getKey());
                    return true;
                }
            }
            return false;
        }
    }

    static synchronized long eventEpoch() {
        return eventEpoch;
    }

    static boolean runIfEpochCurrent(long epoch, Runnable work) {
        synchronized (OfficialLiteSeedlingChannel.class) {
            if (epoch != eventEpoch) {
                return false;
            }
            work.run();
            return true;
        }
    }

    private static void bumpEventEpochLocked() {
        eventEpoch++;
    }

    static long pendingVersion() {
        long max = 0L;
        for (TaobaoSeedlingPolicy<Result> policy : POLICIES.values()) {
            long v = policy.pendingVersion();
            if (v > max) {
                max = v;
            }
        }
        return max;
    }

    static boolean retryPending() {
        boolean anyMore = false;
        for (TaobaoSeedlingPolicy<Result> policy : POLICIES.values()) {
            long v = policy.pendingVersion();
            if (v != 0L && policy.retryPending(v)) {
                anyMore = true;
            }
        }
        return anyMore;
    }

    static final class ReplayResult {
        final Set<String> handled;
        final Throwable failure;
        final long epoch;

        ReplayResult(Set<String> handled, Throwable failure, long epoch) {
            this.handled = handled;
            this.failure = failure;
            this.epoch = epoch;
        }
    }

    static ReplayResult replaySnapshot(Context context, StatusBarNotification[] active,
                                       long capturedEpoch) {
        synchronized (OfficialLiteSeedlingChannel.class) {
            if (capturedEpoch != eventEpoch) {
                return null;
            }
            Set<String> keys = new HashSet<String>();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn != null && sbn.getKey() != null) {
                        keys.add(sbn.getKey());
                    }
                }
            }
            for (TaobaoSeedlingPolicy<Result> policy : POLICIES.values()) {
                policy.reconcileReplay(keys);
            }
            KEY_OWNER.keySet().retainAll(keys);
            if (!KEY_OWNER.containsValue(OfficialLiteSeedlingData.SID_DIDI)) {
                resetTaxiTrackerLocked(OfficialLiteSeedlingData.SID_DIDI);
            }
            if (!KEY_OWNER.containsValue(OfficialLiteSeedlingData.SID_AMAP_TAXI)) {
                resetTaxiTrackerLocked(OfficialLiteSeedlingData.SID_AMAP_TAXI);
            }
            Set<String> handled = new HashSet<String>();
            Throwable failure = null;
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn == null || sbn.getKey() == null
                            || !OfficialLiteSeedlingData.isCandidatePackage(sbn.getPackageName())) {
                        continue;
                    }
                    try {
                        if (handleLocked(context, sbn)) {
                            handled.add(sbn.getKey());
                        }
                    } catch (Throwable t) {
                        if (failure == null) {
                            failure = t;
                        }
                    }
                }
            }
            return new ReplayResult(handled, failure, eventEpoch);
        }
    }

    public static synchronized void install(ClassLoader cl, XposedInterface xp) {
        if (!sRegistered) {
            sRegistered = true;
            for (final ServiceSpec spec : OfficialLiteSeedlingData.specsByServiceId().values()) {
                NavigationTransport.registerHook(
                        spec.serviceId,
                        spec.primaryPkg,
                        new UmsRenderHook.Adapter() {
                            @Override
                            public void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
                                if (COMPAT_ACTIVE.contains(spec.serviceId)) {
                                    FluidTemplateSpec compatSpec = COMPAT_SPECS.get(spec.serviceId);
                                    if (compatSpec != null) {
                                        MiumsCompatBridge.attachToSeedling(seedlingUiData, compatSpec);
                                    }
                                }
                            }

                            @Override
                            public void onWatchOutput(Bundle data, boolean isTransit) {
                                applyWatchGradient(data, spec);
                            }

                            @Override
                            public void onConvertBundle(Bundle data) {
                                applyWatchGradient(data, spec);
                            }

                            @Override
                            public boolean matchesBundle(Object bean, Bundle data) {
                                if (data == null) {
                                    return false;
                                }
                                if (spec.serviceId.equals(data.getString("KEY_SERVICE_ID", ""))) {
                                    return true;
                                }
                                if (OfficialLiteSeedlingData.PKG_AMAP.equals(spec.primaryPkg)) {
                                    return false;
                                }
                                String pkg = data.getString("KEY_DATA_SOURCE_PKG", "");
                                if ((pkg == null || pkg.isEmpty()) && bean != null) {
                                    try {
                                        Object pkgObj = bean.getClass().getMethod("getPackageName").invoke(bean);
                                        if (pkgObj != null) {
                                            pkg = String.valueOf(pkgObj);
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                                return spec.primaryPkg.equals(pkg);
                            }
                        }, isTaxiService(spec.serviceId));
            }
        }
    }

    static boolean shouldApplyWatchGradient(String serviceId, boolean hasCompatNotifyLevel) {
        return !hasCompatNotifyLevel && OfficialLiteSeedlingData.specFor(serviceId) != null;
    }

    private static void applyWatchGradient(Bundle data, ServiceSpec spec) {
        if (data == null || spec == null) {
            return;
        }
        if (COMPAT_ACTIVE.contains(spec.serviceId)) {
            FluidTemplateSpec compatSpec = COMPAT_SPECS.get(spec.serviceId);
            if (compatSpec != null) {
                MiumsCompatBridge.applyWatchBundle(data, compatSpec);
                return;
            }
        }
        data.putInt("F1_COLOR", spec.bgColorStart);
        data.putInt("F1_COLOR_START", spec.bgColorStart);
        data.putInt("F1_COLOR_END", spec.bgColorEnd);
    }
}
