package dev.ohealth.bridge.feed;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Thread-safe, pure-Java deduplication policy for the non-Xiaomi OS provider-first pipeline.
 *
 * <p>When the external Feed v1 provider is connected, duplicate native SBNs matching an active
 * non-expired external session (CH6 by {@code pkg + notificationId}, or Amap nav/taxi when an
 * external CH2/CH4 session is active) are suppressed. When the provider disconnects or is absent,
 * native notifications immediately resume untouched.</p>
 */
public final class FeedDedupPolicy {

    private static final String AMAP_PKG = "com.autonavi.minimap";

    private boolean mProviderConnected;
    private final Map<String, FeedEnvelope> mActiveExternal = new LinkedHashMap<String, FeedEnvelope>();
    private final Map<String, Set<String>> mExternalByPkgNotif = new LinkedHashMap<String, Set<String>>();

    public synchronized void setProviderConnected(boolean connected) {
        mProviderConnected = connected;
        if (!connected) {
            clearExternalLocked();
        }
    }

    public synchronized boolean isProviderConnected() {
        return mProviderConnected;
    }

    public synchronized void onExternalUpsert(FeedEnvelope env) {
        if (env == null || env.sessionKey.isEmpty()) {
            return;
        }
        if (FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)) {
            removeExternalLocked(env.sessionKey);
            return;
        }
        FeedEnvelope prev = mActiveExternal.put(env.sessionKey, env);
        if (prev != null) {
            unindexLocked(prev);
        }
        indexLocked(env);
    }

    public synchronized void onExternalRemove(String sessionKey) {
        if (sessionKey == null || sessionKey.isEmpty()) {
            return;
        }
        removeExternalLocked(sessionKey);
    }

    public synchronized void onExternalClearAll() {
        clearExternalLocked();
    }

    public synchronized void replaceSnapshot(Iterable<FeedEnvelope> sessions, long nowMs) {
        clearExternalLocked();
        if (sessions == null) {
            return;
        }
        for (FeedEnvelope env : sessions) {
            if (env == null || env.sessionKey.isEmpty()) {
                continue;
            }
            if (FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                    || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)
                    || env.lifecycle.isExpiredAt(nowMs)) {
                continue;
            }
            mActiveExternal.put(env.sessionKey, env);
            indexLocked(env);
        }
    }

    public synchronized boolean shouldSuppressNativeSbn(String pkg, int notifId,
                                                        boolean hasFocusParam,
                                                        boolean isAmapNavOrTaxi,
                                                        long nowMs) {
        if (!mProviderConnected || pkg == null || pkg.isEmpty()) {
            return false;
        }
        pruneExpiredLocked(nowMs);
        if (notifId != 0) {
            Set<String> keys = mExternalByPkgNotif.get(pkg + "#" + notifId);
            if (keys != null && !keys.isEmpty()) {
                return true;
            }
        }
        if (AMAP_PKG.equals(pkg) && isAmapNavOrTaxi) {
            for (FeedEnvelope env : mActiveExternal.values()) {
                if (AMAP_PKG.equals(env.effectivePkg)
                        && !FeedProtocolV1.isCh6Channel(env.sourceChannel)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void removeExternalLocked(String sessionKey) {
        FeedEnvelope prev = mActiveExternal.remove(sessionKey);
        if (prev != null) {
            unindexLocked(prev);
        }
    }

    private void clearExternalLocked() {
        mActiveExternal.clear();
        mExternalByPkgNotif.clear();
    }

    private void pruneExpiredLocked(long nowMs) {
        if (nowMs <= 0L || mActiveExternal.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<String, FeedEnvelope>> it = mActiveExternal.entrySet().iterator();
        while (it.hasNext()) {
            FeedEnvelope env = it.next().getValue();
            if (env.lifecycle.isExpiredAt(nowMs)) {
                it.remove();
                unindexLocked(env);
            }
        }
    }

    private void indexLocked(FeedEnvelope env) {
        if (env.dedupHint.notificationId != 0 && !env.effectivePkg.isEmpty()) {
            String key = env.effectivePkg + "#" + env.dedupHint.notificationId;
            Set<String> set = mExternalByPkgNotif.get(key);
            if (set == null) {
                set = new LinkedHashSet<String>();
                mExternalByPkgNotif.put(key, set);
            }
            set.add(env.sessionKey);
        }
    }

    private void unindexLocked(FeedEnvelope env) {
        if (env.dedupHint.notificationId != 0 && !env.effectivePkg.isEmpty()) {
            String key = env.effectivePkg + "#" + env.dedupHint.notificationId;
            Set<String> set = mExternalByPkgNotif.get(key);
            if (set != null) {
                set.remove(env.sessionKey);
                if (set.isEmpty()) {
                    mExternalByPkgNotif.remove(key);
                }
            }
        }
    }
}
