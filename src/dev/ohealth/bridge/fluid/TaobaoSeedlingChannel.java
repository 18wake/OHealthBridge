package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;
import dev.ohealth.bridge.fluid.TaobaoSeedlingData.Result;
import dev.ohealth.bridge.miums.NativeSeedlingClient;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.SeedlingOutputModifier;
import dev.ohealth.bridge.miums.TaobaoStandardTree;
import io.github.libxposed.api.XposedInterface;

/**
 * Android adapter for the direct Taobao flash-buy seedling channel.
 *
 * <p>{@link #handle} returning true means "business owns this notification",
 * including while the native publisher is pending.  It never means the
 * provider already accepted the card.</p>
 */
public final class TaobaoSeedlingChannel {
    private static final String TAG = "OHealthBridge.TaobaoSeedling";
    static final int MAX_PENDING_ATTEMPTS =
            TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS;
    static final long RETRY_DELAY_MS = TaobaoSeedlingPolicy.RETRY_DELAY_MS;
    private static final String PUBLISH_LABEL = "taobao food-delivery";
    private static volatile boolean sRegistered;
    private static volatile boolean sConverterHooked;
    private static volatile boolean sCompatActive;
    private static volatile FluidTemplateSpec sCompatSpec;
    private static long eventEpoch;

    private static final TaobaoSeedlingPolicy<Result> POLICY =
            new TaobaoSeedlingPolicy<Result>(new TaobaoSeedlingPolicy.Publisher<Result>() {
        @Override public int publish(String key, Result data, String fingerprint) {
            if (!NativeSeedlingClient.isReady()) {
                return TaobaoSeedlingPolicy.NOT_READY;
            }
            NativeSeedlingClient client = clientForSlot();
            if (client == null) {
                return TaobaoSeedlingPolicy.NOT_READY;
            }
            // Bind the key before publish: a false return may still have cached
            // this new order as a local pendingWrite for the native pump.
            client.setNotificationKey(key);
            boolean accepted = client.publish(data.json, fingerprint, PUBLISH_LABEL);
            // Provider/bind acceptance is not enough while a queued local write
            // still exists; keep bounded retry ownership until it is truly sent.
            return accepted && !client.hasPendingWrite()
                    ? TaobaoSeedlingPolicy.PUBLISHED
                    : TaobaoSeedlingPolicy.PENDING;
        }

        @Override public void clear() {
            NativeSeedlingClient client = clientForSlot();
            if (client != null) {
                client.clear();
            }
        }
    });

    private TaobaoSeedlingChannel() {
    }

    static boolean handle(Context context, StatusBarNotification sbn) {
        synchronized (TaobaoSeedlingChannel.class) {
            return handleLocked(context, sbn);
        }
    }

    /**
     * Current-notification classification for the compatibility path.  Native
     * ownership must not be inferred from an earlier replay's key set: a new
     * private flash notification, or the same key changing from logistics to
     * flash, has to be recognised from this notification (or its publicVersion).
     * Parsing here has no policy, publish or scheduling side effects.
     */
    static boolean isConfirmedFlash(Context context, StatusBarNotification sbn) {
        if (context == null || sbn == null
                || !TaobaoSeedlingData.PACKAGE_NAME.equals(sbn.getPackageName())) {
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
                publicFocus = HyperOsFocusParser.parse(notification.publicVersion, context,
                        sbn.getPackageName(), null);
            } catch (Throwable ignored) {
            }
        }
        return TaobaoSeedlingData.privateIsFlash(privateFocus, publicFocus);
    }

    private static boolean handleLocked(Context context, StatusBarNotification sbn) {
        if (context == null || sbn == null
                || !TaobaoSeedlingData.PACKAGE_NAME.equals(sbn.getPackageName())) {
            return false;
        }
        final String key = sbn.getKey();
        if (key == null || key.isEmpty()) {
            return false;
        }
        // Epoch bump and policy update are one critical section.  A replay
        // snapshot captured before this event can therefore never validate
        // its epoch and then overwrite state produced by this event.
        bumpEventEpochLocked();
        final long postTime = sbn.getPostTime();
        final Notification notification;
        try {
            notification = sbn.getNotification();
        } catch (Throwable ignored) {
            return POLICY.handleLost(key, postTime);
        }
        if (notification != null
                && ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || notification.visibility == Notification.VISIBILITY_SECRET)) {
            // Secret/summary content is never parsed or exposed.  Only an
            // existing slot owner is consumed and cleared.
            return POLICY.handleLost(key, postTime);
        }
        if (notification != null
                && notification.visibility == Notification.VISIBILITY_PRIVATE) {
            // Lock-screen redaction is not group/secret suppression.  On the
            // owner's phone a confirmed flash order keeps native ownership and
            // uses the original focus details, with publicVersion only for
            // fields the original lacks.
            FocusData privateFocus = null;
            FocusData publicFocus = null;
            try {
                privateFocus = HyperOsFocusParser.parse(sbn, context);
            } catch (Throwable ignored) {
            }
            if (notification.publicVersion != null) {
                try {
                    publicFocus = HyperOsFocusParser.parse(notification.publicVersion, context,
                            sbn.getPackageName(), null);
                } catch (Throwable ignored) {
                }
            }
            if (!TaobaoSeedlingData.privateIsFlash(privateFocus, publicFocus)) {
                return POLICY.handleLost(key, postTime);
            }
            final Result privateData = TaobaoSeedlingData.buildPrivate(
                    privateFocus, publicFocus, key, System.currentTimeMillis());
            if (privateData == null) {
                return POLICY.handleLost(key, postTime);
            }
            boolean compat = FluidCardStyleConfig.useCompatCard(context, TaobaoSeedlingData.SERVICE_ID);
            sCompatActive = compat;
            sCompatSpec = compat
                    ? MiumsCompatBridge.buildCompatSpec(context, TaobaoSeedlingData.PACKAGE_NAME,
                            TaobaoSeedlingData.SERVICE_ID, notification,
                            privateFocus != null ? privateFocus : publicFocus)
                    : null;
            String fp = privateData.fingerprint + "|mode=" + (compat ? "compat" : "official");
            return POLICY.handleFlash(key, postTime,
                    new TaobaoSeedlingPolicy.Frame<Result>(privateData, fp, privateData.ended));
        }

        final FocusData focus;
        try {
            focus = HyperOsFocusParser.parse(sbn, context);
        } catch (Throwable t) {
            return POLICY.handleLost(key, postTime);
        }
        if (focus == null || !focus.isFoodDelivery()) {
            // Cancel without a scene and lost focus clear only the card owned
            // by this exact key.  Non-flash Taobao uses the ordinary path.
            return POLICY.handleLost(key, postTime);
        }

        final Result data = TaobaoSeedlingData.build(focus, key);
        if (data == null) {
            return POLICY.handleLost(key, postTime);
        }
        boolean compat = FluidCardStyleConfig.useCompatCard(context, TaobaoSeedlingData.SERVICE_ID);
        sCompatActive = compat;
        sCompatSpec = compat
                ? MiumsCompatBridge.buildCompatSpec(context, TaobaoSeedlingData.PACKAGE_NAME,
                        TaobaoSeedlingData.SERVICE_ID, notification, focus)
                : null;
        String fp = data.fingerprint + "|mode=" + (compat ? "compat" : "official");
        return POLICY.handleFlash(key, postTime,
                new TaobaoSeedlingPolicy.Frame<Result>(data, fp, data.ended));
    }

    /** Outcome of one captured active-notification snapshot. */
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

    static long pendingVersion() {
        return POLICY.pendingVersion();
    }

    static boolean retryPending(long version) {
        return POLICY.retryPending(version);
    }

    static void remove(Context context, String key) {
        synchronized (TaobaoSeedlingChannel.class) {
            bumpEventEpochLocked();
            POLICY.remove(key);
        }
    }

    static synchronized long eventEpoch() {
        return eventEpoch;
    }

    /**
     * Run non-Taobao reconciliation only if no real Taobao notification arrived
     * after the replay result was produced.  The caller's old snapshot must not
     * clear a live card created in that window.
     */
    static boolean runIfEpochCurrent(long epoch, Runnable work) {
        synchronized (TaobaoSeedlingChannel.class) {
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

    /**
     * Validate, reconcile and replay one snapshot under a single lock.  A
     * concurrent real notification bumps the epoch and makes this whole pass
     * return null; no entry of the stale list is handled in that case.
     */
    static ReplayResult replaySnapshot(Context context, StatusBarNotification[] active,
                                      long capturedEpoch) {
        synchronized (TaobaoSeedlingChannel.class) {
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
            POLICY.reconcileReplay(keys);
            Set<String> handled = new HashSet<String>();
            Throwable failure = null;
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn == null || !TaobaoSeedlingData.PACKAGE_NAME.equals(sbn.getPackageName())) {
                        continue;
                    }
                    if (sbn.getKey() == null) {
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
            NavigationTransport.registerModifier(
                    TaobaoSeedlingData.SERVICE_ID,
                    TaobaoSeedlingData.PACKAGE_NAME,
                    new SeedlingOutputModifier() {
                        @Override public void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
                            FluidTemplateSpec compat = sCompatSpec;
                            if (sCompatActive && compat != null) {
                                MiumsCompatBridge.attachToSeedling(seedlingUiData, compat);
                            }
                        }

                        @Override public void onWatchOutput(Bundle data, boolean isTransit) {
                            applyWatchGradient(data, true);
                        }
                    });
        }
        if (sConverterHooked || cl == null || xp == null) {
            return;
        }
        try {
            final Method convM = OHealthCompat.resolveConvertFluidNew(cl);
            if (convM == null) {
                Xp.log(TAG, "taobao converter hook unavailable");
                return;
            }
            convM.setAccessible(true);
            xp.hook(convM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    final Object arg1 = chain.getArg(1);
                    if (arg1 instanceof Bundle) {
                        final Bundle b = (Bundle) arg1;
                        if (isTaobaoSeedlingBundle(chain.getArg(0), b)) {
                            applyWatchGradient(b, false);
                        }
                    }
                    return chain.proceed();
                }
            });
            sConverterHooked = true;
            Xp.log(TAG, "taobao converter hook ready: "
                    + convM.getDeclaringClass().getName() + "#" + convM.getName());
        } catch (Throwable t) {
            Xp.log(TAG, "taobao converter hook failed " + t.getClass().getSimpleName());
        }
    }

    static boolean shouldApplyWatchGradient(String serviceId, String pkg, String types,
                                            boolean hasProgressKeys,
                                            boolean hasCompatNotifyLevel) {
        if (hasCompatNotifyLevel) return false;
        if (TaobaoSeedlingData.SERVICE_ID.equals(serviceId)) return true;
        if (!TaobaoSeedlingData.PACKAGE_NAME.equals(pkg)) return false;
        String safeTypes = types == null ? "" : types;
        return safeTypes.contains("center:common") || hasProgressKeys;
    }

    private static boolean isTaobaoSeedlingBundle(Object bean, Bundle b) {
        if (b == null) return false;
        String serviceId = b.getString("KEY_SERVICE_ID", "");
        String pkg = b.getString("KEY_DATA_SOURCE_PKG", "");
        if ((pkg == null || pkg.isEmpty()) && bean != null) {
            try {
                final Object pkgObj = bean.getClass().getMethod("getPackageName").invoke(bean);
                if (pkgObj != null) pkg = String.valueOf(pkgObj);
            } catch (Throwable ignored) {
            }
        }
        String types = b.getString("KEY_TYPES", "");
        boolean hasProgressKeys = b.containsKey("KEY_D13_NODES") || b.containsKey("PERCENT");
        boolean hasCompatNotifyLevel = false;
        return shouldApplyWatchGradient(serviceId, pkg, types, hasProgressKeys, hasCompatNotifyLevel);
    }

    private static void applyWatchGradient(Bundle data, boolean fromTransport) {
        if (data == null) return;
        FluidTemplateSpec compat = sCompatSpec;
        if (sCompatActive && compat != null) {
            MiumsCompatBridge.applyWatchBundle(data, compat);
            return;
        }
        data.putInt("F1_COLOR", TaobaoStandardTree.BG_COLOR_START);
        data.putInt("F1_COLOR_START", TaobaoStandardTree.BG_COLOR_START);
        data.putInt("F1_COLOR_END", TaobaoStandardTree.BG_COLOR_END);
    }

    private static NativeSeedlingClient clientForSlot() {
        try {
            return NativeSeedlingClient.forSlot(TaobaoSeedlingData.SERVICE_ID, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

}
