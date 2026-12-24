package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;
import dev.ohealth.bridge.fluid.OfficialLiteSeedlingData.Result;
import dev.ohealth.bridge.fluid.OfficialLiteSeedlingData.ServiceSpec;
import dev.ohealth.bridge.miums.NativeSeedlingClient;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.SeedlingOutputModifier;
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
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static volatile boolean sRegistered;
    private static volatile boolean sConverterHooked;
    private static long eventEpoch;
    private static String lastAmapTaxiKey;

    static {
        Map<String, TaobaoSeedlingPolicy<Result>> map =
                new LinkedHashMap<String, TaobaoSeedlingPolicy<Result>>();
        for (final ServiceSpec spec : OfficialLiteSeedlingData.specsByServiceId().values()) {
            map.put(spec.serviceId,
                    new TaobaoSeedlingPolicy<Result>(new TaobaoSeedlingPolicy.Publisher<Result>() {
                        @Override
                        public int publish(String key, Result data, String fingerprint) {
                            if (!NativeSeedlingClient.isReady()) {
                                return TaobaoSeedlingPolicy.NOT_READY;
                            }
                            NativeSeedlingClient client = clientForSlot(spec.serviceId);
                            if (client == null) {
                                return TaobaoSeedlingPolicy.NOT_READY;
                            }
                            client.setNotificationKey(BROADCAST_AMAP_TAXI_KEY.equals(key) ? null : key);
                            boolean accepted = client.publish(
                                    data.json, fingerprint, "official-lite-" + spec.serviceId);
                            return accepted && !client.hasPendingWrite()
                                    ? TaobaoSeedlingPolicy.PUBLISHED
                                    : TaobaoSeedlingPolicy.PENDING;
                        }

                        @Override
                        public void clear() {
                            NativeSeedlingClient client = clientForSlot(spec.serviceId);
                            if (client != null) {
                                client.clear();
                            }
                        }
                    }));
        }
        POLICIES = Collections.unmodifiableMap(map);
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
        return policy != null && policy.handleLost(key, postTime);
    }

    /**
     * Route Amap taxi updates (native broadcast or focus notification) to the
     * official {@code 536879321} UPK. Returns {@code false} if
     * {@link NativeSeedlingClient} is not ready so {@link AmapFluidBridge} can
     * fall back to its legacy compatibility card.
     */
    static boolean handleAmapTaxiScene(AmapSceneData event, FocusData focus, String key) {
        if (!NativeSeedlingClient.isReady()) {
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
                return true;
            }
            for (TaobaoSeedlingPolicy<Result> policy : POLICIES.values()) {
                policy.remove(key);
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
                NavigationTransport.registerModifier(
                        spec.serviceId,
                        spec.primaryPkg,
                        new SeedlingOutputModifier() {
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
                        });
            }
        }
        if (sConverterHooked || cl == null || xp == null) {
            return;
        }
        try {
            final Method convM = OHealthCompat.resolveConvertFluidNew(cl);
            if (convM == null) {
                Xp.log(TAG, "official lite converter hook unavailable");
                return;
            }
            convM.setAccessible(true);
            xp.hook(convM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object arg1 = chain.getArg(1);
                    if (arg1 instanceof Bundle) {
                        final Bundle b = (Bundle) arg1;
                        ServiceSpec spec = OfficialLiteSeedlingData.specFor(
                                b.getString("KEY_SERVICE_ID", ""));
                        if (spec != null) {
                            applyWatchGradient(b, spec);
                        }
                    }
                    return chain.proceed();
                }
            });
            sConverterHooked = true;
            Xp.log(TAG, "official lite converter hook ready: "
                    + convM.getDeclaringClass().getName() + "#" + convM.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "official lite converter hook failed " + t.getClass().getSimpleName());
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

    private static NativeSeedlingClient clientForSlot(String serviceId) {
        try {
            return NativeSeedlingClient.forSlot(serviceId, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
