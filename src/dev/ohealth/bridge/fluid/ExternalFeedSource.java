package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Process;
import android.service.notification.StatusBarNotification;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.feed.FeedDedupPolicy;
import dev.ohealth.bridge.feed.FeedEnvelope;
import dev.ohealth.bridge.feed.FeedProtocolV1;
import dev.ohealth.bridge.feed.LiveCardSink;

/**
 * Pure acquisition adapter converting normalized MiUMS Feed Protocol v1 events into
 * standard {@link StatusBarNotification} or {@link AmapSceneData} inputs for
 * {@link AmapFluidBridge}, without modifying any downstream forwarding channel.
 */
final class ExternalFeedSource implements LiveCardSink {

    private static final String TAG = "OHealthBridge.ExtFeed";
    private static final String AMAP_PKG = OfficialLiteSeedlingData.PKG_AMAP;
    private static final String ROUTE_CHANNEL = "ROUTE_CHANNEL_ID";
    private static final String FOCUS_PARAM = "miui.focus.param";
    private static final String FOCUS_PARAM_CUSTOM = "miui.focus.param.custom";
    private static final String FOCUS_PICS = "miui.focus.pics";
    static final String EXT_TAG_PREFIX = "miums_ext:";
    private static final int MAX_POST_TIME_ENTRIES = 256;

    private final AmapFluidBridge mBridge;
    private final FeedDedupPolicy mDedupPolicy = new FeedDedupPolicy();
    private final Object mStateLock = new Object();
    private final Map<String, StatusBarNotification> mActiveSbns =
            new LinkedHashMap<String, StatusBarNotification>();
    private final Map<String, Long> mLastPostTimes =
            new LinkedHashMap<String, Long>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_POST_TIME_ENTRIES;
                }
            };
    private final Map<String, Integer> mActiveAmapScenes =
            new LinkedHashMap<String, Integer>();
    private final Set<String> mCruiseTrafficKeys = new HashSet<String>();
    private String mActiveAmapNavKey = null;
    private long mActiveAmapNavUpdatedMs = 0L;
    private int mActiveAmapNavType = 0;

    ExternalFeedSource(AmapFluidBridge bridge) {
        mBridge = bridge;
    }

    boolean shouldSuppressNativeSbn(StatusBarNotification sbn) {
        if (sbn == null) {
            return false;
        }
        String tag = sbn.getTag();
        if (tag != null && tag.startsWith(EXT_TAG_PREFIX)) {
            return false;
        }
        String pkg = sbn.getPackageName();
        Notification n = sbn.getNotification();
        boolean hasFocus = n != null && n.extras != null && n.extras.containsKey(FOCUS_PARAM);
        boolean isAmapNavOrTaxi = false;
        if (AMAP_PKG.equals(pkg) && n != null) {
            isAmapNavOrTaxi = hasFocus
                    || Notification.CATEGORY_NAVIGATION.equals(n.category)
                    || ROUTE_CHANNEL.equals(n.getChannelId());
        }
        return mDedupPolicy.shouldSuppressNativeSbn(
                pkg, sbn.getId(), hasFocus, isAmapNavOrTaxi, System.currentTimeMillis());
    }

    StatusBarNotification[] mergeActiveNotifications(StatusBarNotification[] nativeActive) {
        List<StatusBarNotification> externalCopy;
        synchronized (mStateLock) {
            if (mActiveSbns.isEmpty()) {
                externalCopy = Collections.emptyList();
            } else {
                externalCopy = new ArrayList<StatusBarNotification>(mActiveSbns.values());
            }
        }
        if ((nativeActive == null || nativeActive.length == 0) && externalCopy.isEmpty()) {
            return nativeActive;
        }
        List<StatusBarNotification> merged = new ArrayList<StatusBarNotification>(
                (nativeActive == null ? 0 : nativeActive.length) + externalCopy.size());
        if (nativeActive != null) {
            for (StatusBarNotification sbn : nativeActive) {
                if (sbn != null && !shouldSuppressNativeSbn(sbn)) {
                    merged.add(sbn);
                }
            }
        }
        merged.addAll(externalCopy);
        return merged.toArray(new StatusBarNotification[0]);
    }

    @Override
    public void onProviderStateChanged(final boolean connected, final String detail) {
        mDedupPolicy.setProviderConnected(connected);
        Xp.log(TAG, "provider connected=" + connected + " detail=" + detail);
        if (!connected) {
            mBridge.queueFocus(new Runnable() {
                @Override
                public void run() {
                    clearAllOnWorker();
                }
            });
        }
    }

    @Override
    public void onClearAll() {
        mDedupPolicy.onExternalClearAll();
        mBridge.queueFocus(new Runnable() {
            @Override
            public void run() {
                clearAllOnWorker();
            }
        });
    }

    @Override
    public void onEnvelopeRemove(final FeedEnvelope envelope) {
        if (envelope == null || envelope.sessionKey.isEmpty()) {
            return;
        }
        mDedupPolicy.onExternalRemove(envelope.sessionKey);
        final String sessionKey = envelope.sessionKey;
        final boolean arrived = envelope.payload != null && envelope.payload.optBoolean("arrived", false);
        mBridge.queueFocus(new Runnable() {
            @Override
            public void run() {
                removeSessionOnWorker(sessionKey, arrived);
            }
        });
    }

    @Override
    public void onEnvelopeUpsert(final FeedEnvelope envelope, final Map<String, byte[]> resolvedAssets) {
        if (envelope == null || envelope.sessionKey.isEmpty()) {
            return;
        }
        mDedupPolicy.onExternalUpsert(envelope);
        mBridge.queueFocus(new Runnable() {
            @Override
            public void run() {
                try {
                    upsertSessionOnWorker(envelope, resolvedAssets);
                } catch (Throwable t) {
                    Xp.log(TAG, "external upsert failed: " + t.getClass().getSimpleName());
                }
            }
        });
    }

    @Override
    public void onSnapshotSync(final List<FeedEnvelope> activeSessions,
                               final Map<String, Map<String, byte[]>> resolvedAssets) {
        final long now = System.currentTimeMillis();
        mDedupPolicy.replaceSnapshot(activeSessions, now);
        mBridge.queueFocus(new Runnable() {
            @Override
            public void run() {
                Set<String> nextKeys = new HashSet<String>();
                if (activeSessions != null) {
                    for (FeedEnvelope env : activeSessions) {
                        if (env != null && !env.sessionKey.isEmpty()) {
                            nextKeys.add(env.sessionKey);
                        }
                    }
                }
                List<String> stale = new ArrayList<String>();
                synchronized (mStateLock) {
                    for (String k : mActiveSbns.keySet()) {
                        if (!nextKeys.contains(k)) {
                            stale.add(k);
                        }
                    }
                    for (String k : mActiveAmapScenes.keySet()) {
                        if (!nextKeys.contains(k) && !stale.contains(k)) {
                            stale.add(k);
                        }
                    }
                }
                for (String key : stale) {
                    removeSessionOnWorker(key, false);
                }
                String winnerNavKey = selectWinningAmapNavKey(activeSessions);
                if (activeSessions != null) {
                    for (FeedEnvelope env : activeSessions) {
                        if (env == null || env.sessionKey.isEmpty()) {
                            continue;
                        }
                        if (ExternalFeedConverter.isAmapNavScene(env)
                                && winnerNavKey != null
                                && !winnerNavKey.equals(env.sessionKey)) {
                            continue;
                        }
                        try {
                            Map<String, byte[]> assets = resolvedAssets == null
                                    ? Collections.<String, byte[]>emptyMap()
                                    : resolvedAssets.get(env.sessionKey);
                            upsertSessionOnWorker(env, assets);
                        } catch (Throwable t) {
                            Xp.log(TAG, "snapshot upsert failed: " + t.getClass().getSimpleName());
                        }
                    }
                }
            }
        });
    }

    static String selectWinningAmapNavKey(List<FeedEnvelope> sessions) {
        if (sessions == null || sessions.isEmpty()) {
            return null;
        }
        String winnerKey = null;
        long winnerTs = Long.MIN_VALUE;
        int winnerType = 0;
        for (FeedEnvelope env : sessions) {
            if (env == null || env.sessionKey.isEmpty()
                    || FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                    || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)
                    || !ExternalFeedConverter.isAmapNavScene(env)) {
                continue;
            }
            long ts = envelopeTimestampMs(env);
            int type = ExternalFeedConverter.resolveAmapSceneType(env);
            boolean better = winnerKey == null
                    || ts > winnerTs
                    || (ts == winnerTs && type == AmapSceneSource.TRANSIT
                    && winnerType != AmapSceneSource.TRANSIT);
            if (better) {
                winnerKey = env.sessionKey;
                winnerTs = ts;
                winnerType = type;
            }
        }
        return winnerKey;
    }

    static long envelopeTimestampMs(FeedEnvelope env) {
        if (env == null) {
            return 0L;
        }
        return Math.max(env.lifecycle.updatedAtMs, env.lifecycle.postTimeMs);
    }

    private void upsertSessionOnWorker(FeedEnvelope env, Map<String, byte[]> assets) {
        if (FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)) {
            boolean arrived = env.payload != null && env.payload.optBoolean("arrived", false);
            removeSessionOnWorker(env.sessionKey, arrived);
            return;
        }
        long now = System.currentTimeMillis();
        if (ExternalFeedConverter.isAmapDirectScene(env)) {
            StatusBarNotification staleSbn;
            synchronized (mStateLock) {
                staleSbn = mActiveSbns.remove(env.sessionKey);
            }
            if (staleSbn != null) {
                mBridge.onExternalNotificationRemoved(staleSbn);
            }
            if (ExternalFeedConverter.isCruiseTraffic(env)) {
                boolean hasActiveNav = false;
                synchronized (mStateLock) {
                    for (Map.Entry<String, Integer> entry : mActiveAmapScenes.entrySet()) {
                        if (!mCruiseTrafficKeys.contains(entry.getKey())
                                && entry.getValue() != null
                                && (AmapSceneData.isNavigation(entry.getValue())
                                || entry.getValue() == AmapSceneSource.TRANSIT)) {
                            hasActiveNav = true;
                            break;
                        }
                    }
                }
                if (hasActiveNav) {
                    return;
                }
                String[] parts = ExternalFeedConverter.formatCruiseTrafficText(env, now);
                int remainSec = ExternalFeedConverter.extractTrafficLightRemainSeconds(env, now);
                JSONObject tlDetails = new JSONObject();
                try {
                    tlDetails.put("source", "oppo");
                    if (env.payload != null && env.payload.has("trafficLightStatus")) {
                        tlDetails.put("trafficLightStatus", env.payload.opt("trafficLightStatus"));
                    }
                    if (env.payload != null && env.payload.has("trafficLightDirection")) {
                        tlDetails.put("trafficLightDirection", env.payload.opt("trafficLightDirection"));
                    }
                    if (remainSec >= 0) {
                        tlDetails.put("trafficLightRemainSeconds", remainSec);
                    }
                } catch (Throwable ignored) {
                }
                // Do NOT pass traffic light countdown as route ETA seconds.
                AmapSceneData scene = new AmapSceneData(
                        AmapSceneSource.DRIVE, false, parts[0], parts[1], -1, -1, -1, null, "", -1, tlDetails);
                synchronized (mStateLock) {
                    mActiveAmapScenes.put(env.sessionKey, scene.type);
                    mCruiseTrafficKeys.add(env.sessionKey);
                }
                mBridge.onExternalAmapScene(scene);
                return;
            }
            Map<String, byte[]> safeAssets = normalizeTurnIconToPng(assets);
            AmapSceneData scene = ExternalFeedConverter.toAmapSceneData(env, safeAssets);
            if (scene != null) {
                boolean isNav = AmapSceneData.isNavigation(scene.type)
                        || scene.type == AmapSceneSource.TRANSIT;
                if (isNav) {
                    long envTs = envelopeTimestampMs(env);
                    synchronized (mStateLock) {
                        if (mActiveAmapNavKey != null
                                && !mActiveAmapNavKey.equals(env.sessionKey)
                                && envTs > 0L
                                && mActiveAmapNavUpdatedMs > 0L
                                && envTs < mActiveAmapNavUpdatedMs) {
                            return;
                        }
                        mActiveAmapNavKey = env.sessionKey;
                        mActiveAmapNavUpdatedMs = envTs > 0L ? envTs : now;
                        mActiveAmapNavType = scene.type;
                        mActiveAmapScenes.put(env.sessionKey, scene.type);
                        mCruiseTrafficKeys.remove(env.sessionKey);
                    }
                } else {
                    synchronized (mStateLock) {
                        mActiveAmapScenes.put(env.sessionKey, scene.type);
                        mCruiseTrafficKeys.remove(env.sessionKey);
                    }
                }
                mBridge.onExternalAmapScene(scene);
            }
            return;
        }

        // Switching from Amap direct scene to SBN (rare) — close previous scene first.
        Integer prevSceneType;
        long postTime;
        synchronized (mStateLock) {
            prevSceneType = mActiveAmapScenes.remove(env.sessionKey);
            mCruiseTrafficKeys.remove(env.sessionKey);
            if (env.sessionKey.equals(mActiveAmapNavKey)) {
                mActiveAmapNavKey = null;
                mActiveAmapNavUpdatedMs = 0L;
                mActiveAmapNavType = 0;
            }
            Long prevPostTime = mLastPostTimes.get(env.sessionKey);
            postTime = ExternalFeedConverter.monotonicPostTime(
                    env, prevPostTime == null ? 0L : prevPostTime, now);
            mLastPostTimes.put(env.sessionKey, postTime);
        }
        if (prevSceneType != null && prevSceneType > 0) {
            mBridge.onExternalAmapScene(AmapSceneData.end(prevSceneType));
        }
        StatusBarNotification sbn = buildSyntheticSbn(env, assets, postTime, now);
        if (sbn == null) {
            return;
        }
        synchronized (mStateLock) {
            mActiveSbns.put(env.sessionKey, sbn);
        }
        mBridge.onExternalNotificationPosted(sbn);
    }

    private void removeSessionOnWorker(String sessionKey, boolean arrived) {
        StatusBarNotification sbn;
        Integer sceneType;
        boolean emitSceneEnd = false;
        synchronized (mStateLock) {
            sbn = mActiveSbns.remove(sessionKey);
            sceneType = mActiveAmapScenes.remove(sessionKey);
            mCruiseTrafficKeys.remove(sessionKey);
            boolean wasActiveNavOwner = sessionKey.equals(mActiveAmapNavKey);
            if (wasActiveNavOwner) {
                mActiveAmapNavKey = null;
                mActiveAmapNavUpdatedMs = 0L;
                mActiveAmapNavType = 0;
            }
            if (sceneType != null && sceneType > 0) {
                boolean isNav = AmapSceneData.isNavigation(sceneType)
                        || sceneType == AmapSceneSource.TRANSIT;
                emitSceneEnd = !isNav || mActiveAmapNavKey == null || wasActiveNavOwner;
            }
        }
        if (sbn != null) {
            mBridge.onExternalNotificationRemoved(sbn);
        }
        if (emitSceneEnd && sceneType != null && sceneType > 0) {
            AmapSceneData ended = AmapSceneData.end(sceneType);
            if (arrived) {
                JSONObject d = new JSONObject();
                try {
                    d.put("arrived", true);
                } catch (Throwable ignored) {
                }
                ended = ended.withDetails(d);
            }
            mBridge.onExternalAmapScene(ended);
        }
    }

    private static Map<String, byte[]> normalizeTurnIconToPng(Map<String, byte[]> assets) {
        if (assets == null || assets.isEmpty()) {
            return assets;
        }
        byte[] raw = assets.get(FeedProtocolV1.ASSET_TURN_ICON);
        if (raw == null || raw.length < 4) {
            return assets;
        }
        if ((raw[0] & 0xFF) == 0x89 && raw[1] == 'P' && raw[2] == 'N' && raw[3] == 'G') {
            return assets;
        }
        Bitmap bmp = decodeBitmap(raw);
        if (bmp == null) {
            return assets;
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            if (bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)) {
                byte[] png = bos.toByteArray();
                if (png.length > 0 && png.length <= 65536) {
                    Map<String, byte[]> copy = new LinkedHashMap<String, byte[]>(assets);
                    copy.put(FeedProtocolV1.ASSET_TURN_ICON, png);
                    return copy;
                }
            }
        } catch (Throwable ignored) {
        }
        return assets;
    }

    private void clearAllOnWorker() {
        List<StatusBarNotification> sbns;
        List<Integer> scenes;
        synchronized (mStateLock) {
            sbns = new ArrayList<StatusBarNotification>(mActiveSbns.values());
            scenes = new ArrayList<Integer>(mActiveAmapScenes.values());
            mActiveSbns.clear();
            mActiveAmapScenes.clear();
            mCruiseTrafficKeys.clear();
            mActiveAmapNavKey = null;
            mActiveAmapNavUpdatedMs = 0L;
            mActiveAmapNavType = 0;
        }
        for (StatusBarNotification sbn : sbns) {
            mBridge.onExternalNotificationRemoved(sbn);
        }
        for (Integer sceneType : scenes) {
            if (sceneType != null && sceneType > 0) {
                mBridge.onExternalAmapScene(AmapSceneData.end(sceneType));
            }
        }
    }

    void clearPackageOnForceStop(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        List<String> clearedKeys = new ArrayList<String>();
        List<StatusBarNotification> removedSbns = new ArrayList<StatusBarNotification>();
        synchronized (mStateLock) {
            java.util.Iterator<Map.Entry<String, StatusBarNotification>> it = mActiveSbns.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, StatusBarNotification> entry = it.next();
                StatusBarNotification sbn = entry.getValue();
                if (sbn != null && pkg.equals(sbn.getPackageName())) {
                    clearedKeys.add(entry.getKey());
                    removedSbns.add(sbn);
                    it.remove();
                }
            }
            if (AMAP_PKG.equals(pkg)) {
                for (String key : mActiveAmapScenes.keySet()) {
                    if (!clearedKeys.contains(key)) {
                        clearedKeys.add(key);
                    }
                }
                mActiveAmapScenes.clear();
                mCruiseTrafficKeys.clear();
                mActiveAmapNavKey = null;
                mActiveAmapNavUpdatedMs = 0L;
                mActiveAmapNavType = 0;
            }
        }
        for (String key : clearedKeys) {
            mDedupPolicy.onExternalRemove(key);
        }
        for (StatusBarNotification sbn : removedSbns) {
            mBridge.onExternalNotificationRemoved(sbn);
        }
    }

    private static StatusBarNotification buildSyntheticSbn(FeedEnvelope env,
                                                           Map<String, byte[]> assets,
                                                           long postTime,
                                                           long nowMs) {
        String pkg = env.effectivePkg;
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        Map<String, byte[]> safeAssets = assets == null
                ? Collections.<String, byte[]>emptyMap()
                : assets;
        byte[] mainBytes = safeAssets.get(FeedProtocolV1.ASSET_MAIN_ICON);
        if (mainBytes == null || mainBytes.length == 0) {
            mainBytes = safeAssets.get(FeedProtocolV1.ASSET_TURN_ICON);
        }
        byte[] progressBytes = safeAssets.get(FeedProtocolV1.ASSET_PROGRESS_ICON);
        byte[] productBytes = safeAssets.get(FeedProtocolV1.ASSET_PRODUCT_IMAGE);

        boolean hasMain = mainBytes != null && mainBytes.length > 0;
        boolean hasProgress = progressBytes != null && progressBytes.length > 0;
        String focusParamJson = ExternalFeedConverter.buildFocusParamJson(env, hasMain, hasProgress, nowMs);
        String rawCustom = FeedEnvelope.optStr(env.payload, "rawFocusCustom", "");

        String title = FeedEnvelope.optStr(env.payload, "title", "");
        if (title.isEmpty()) {
            title = FeedEnvelope.optStr(env.payload, "mainTitle", "");
        }
        String content = FeedEnvelope.optStr(env.payload, "content", "");
        if (content.isEmpty()) {
            content = FeedEnvelope.optStr(env.payload, "subTitle", "");
        }
        if (ExternalFeedConverter.isCruiseTraffic(env)) {
            String[] parts = ExternalFeedConverter.formatCruiseTrafficText(env, nowMs);
            title = parts[0];
            content = parts[1];
        }

        Notification n = new Notification();
        Bundle extras = new Bundle();
        if (!title.isEmpty()) {
            extras.putCharSequence(Notification.EXTRA_TITLE, title);
        }
        if (!content.isEmpty()) {
            extras.putCharSequence(Notification.EXTRA_TEXT, content);
        }
        if (!focusParamJson.isEmpty()) {
            extras.putString(FOCUS_PARAM, focusParamJson);
        }
        if (!rawCustom.isEmpty()) {
            extras.putString(FOCUS_PARAM_CUSTOM, rawCustom);
        }

        Bundle pics = new Bundle();
        String[] picKeys = ExternalFeedConverter.extractReferencedPicKeys(focusParamJson, pkg);
        String mainPicKey = picKeys[0];
        String progressPicKey = picKeys[1];
        if (hasMain) {
            Bitmap bmp = decodeBitmap(mainBytes);
            if (bmp != null) {
                pics.putParcelable(ExternalFeedConverter.DEFAULT_MAIN_PIC_KEY, bmp);
                if (!mainPicKey.isEmpty()
                        && !ExternalFeedConverter.DEFAULT_MAIN_PIC_KEY.equals(mainPicKey)) {
                    pics.putParcelable(mainPicKey, bmp);
                }
            }
        }
        if (hasProgress) {
            Bitmap bmp = decodeBitmap(progressBytes);
            if (bmp != null) {
                pics.putParcelable(ExternalFeedConverter.DEFAULT_PROGRESS_PIC_KEY, bmp);
                if (!progressPicKey.isEmpty()
                        && !ExternalFeedConverter.DEFAULT_PROGRESS_PIC_KEY.equals(progressPicKey)) {
                    pics.putParcelable(progressPicKey, bmp);
                }
            }
        }
        if (productBytes != null && productBytes.length > 0) {
            Bitmap bmp = decodeBitmap(productBytes);
            if (bmp != null) {
                pics.putParcelable(ExternalFeedConverter.DEFAULT_PRODUCT_PIC_KEY, bmp);
            }
        }
        if (!pics.isEmpty()) {
            extras.putBundle(FOCUS_PICS, pics);
        }

        n.extras = extras;
        n.visibility = Notification.VISIBILITY_PUBLIC;
        boolean terminal = FeedProtocolV1.STATE_TERMINAL.equals(env.lifecycle.state)
                || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state);
        if (!terminal) {
            n.flags |= Notification.FLAG_ONGOING_EVENT;
        }
        return new StatusBarNotification(
                pkg,
                pkg,
                ExternalFeedConverter.stableNotificationId(env),
                EXT_TAG_PREFIX + env.sessionKey,
                0,
                0,
                0,
                n,
                Process.myUserHandle(),
                postTime);
    }

    private static Bitmap decodeBitmap(byte[] png) {
        if (png == null || png.length == 0) {
            return null;
        }
        try {
            return BitmapFactory.decodeByteArray(png, 0, png.length);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
