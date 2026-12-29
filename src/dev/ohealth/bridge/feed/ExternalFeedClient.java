package dev.ohealth.bridge.feed;

import android.content.BroadcastReceiver;
import android.content.ContentProviderClient;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ProviderInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.ohealth.bridge.Xp;

/**
 * Consumer client for MiUMS Feed Protocol v1 ({@code content://dev.miums.provider.feed}).
 *
 * <p>Uses a three-plane hybrid sync model: lightweight {@link ContentObserver} and
 * {@link FeedProtocolV1#ACTION_FEED_CHANGED} wake-ups, ordered delta/snapshot RPC via
 * {@code call()}, and zero-copy read-only asset streams via {@link ExternalAssetCache}.</p>
 */
public final class ExternalFeedClient {

    private static final String TAG = "OHealthBridge.FeedClient";
    private static final Uri SESSIONS_URI = Uri.parse(FeedProtocolV1.URI_SESSIONS);
    private static final long PULL_COALESCE_MS = 50L;
    private static final long TTL_SWEEP_INTERVAL_MS = 30_000L;
    private static final int DELTA_LIMIT = FeedProtocolV1.MAX_EVENT_LOG;

    private final LiveCardSink mSink;
    private final ExternalAssetCache mAssetCache = new ExternalAssetCache();
    private final Object mLifecycleLock = new Object();

    private Context mAppCtx;
    private HandlerThread mThread;
    private Handler mHandler;
    private ContentObserver mObserver;
    private BroadcastReceiver mReceiver;
    private boolean mStarted;
    private volatile boolean mConnected;
    private long mCursorSeq = -1L;
    private final Map<String, FeedEnvelope> mActiveSessions = new LinkedHashMap<String, FeedEnvelope>();

    private final Runnable mPullTask = new Runnable() {
        @Override
        public void run() {
            pullOnWorker();
        }
    };

    private final Runnable mExpiryTask = new Runnable() {
        @Override
        public void run() {
            sweepExpiredOnWorker();
        }
    };

    public ExternalFeedClient(LiveCardSink sink) {
        mSink = sink;
    }

    public boolean isConnected() {
        return mConnected;
    }

    public void start(Context ctx) {
        if (ctx == null) {
            return;
        }
        synchronized (mLifecycleLock) {
            if (mStarted) {
                return;
            }
            Context app = ctx.getApplicationContext();
            mAppCtx = app != null ? app : ctx;
            mThread = new HandlerThread("OHealthBridge-FeedClient");
            mThread.start();
            mHandler = new Handler(mThread.getLooper());
            mStarted = true;
            mCursorSeq = -1L;

            mObserver = new ContentObserver(mHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    schedulePull();
                }

                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    schedulePull();
                }
            };
            try {
                mAppCtx.getContentResolver().registerContentObserver(SESSIONS_URI, true, mObserver);
            } catch (Throwable t) {
                Xp.log(TAG, "registerContentObserver unavailable: " + t.getClass().getSimpleName());
            }

            mReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !FeedProtocolV1.ACTION_FEED_CHANGED.equals(intent.getAction())) {
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        String sender = getSentFromPackage();
                        if (sender != null && !FeedProtocolV1.isAllowedProviderPackage(sender)) {
                            return;
                        }
                    }
                    schedulePull();
                }
            };
            try {
                IntentFilter filter = new IntentFilter(FeedProtocolV1.ACTION_FEED_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) {
                    mAppCtx.registerReceiver(mReceiver, filter, Context.RECEIVER_EXPORTED);
                } else {
                    mAppCtx.registerReceiver(mReceiver, filter);
                }
            } catch (Throwable t) {
                Xp.log(TAG, "registerReceiver unavailable: " + t.getClass().getSimpleName());
            }
            schedulePull();
        }
    }

    public void stop() {
        Context app;
        ContentObserver obs;
        BroadcastReceiver rcv;
        Handler h;
        HandlerThread t;
        synchronized (mLifecycleLock) {
            if (!mStarted) {
                return;
            }
            mStarted = false;
            app = mAppCtx;
            obs = mObserver;
            rcv = mReceiver;
            h = mHandler;
            t = mThread;
            mAppCtx = null;
            mObserver = null;
            mReceiver = null;
            mHandler = null;
            mThread = null;
        }
        if (h != null) {
            h.removeCallbacks(mPullTask);
            h.removeCallbacks(mExpiryTask);
        }
        if (app != null && obs != null) {
            try {
                app.getContentResolver().unregisterContentObserver(obs);
            } catch (Throwable ignored) {
            }
        }
        if (app != null && rcv != null) {
            try {
                app.unregisterReceiver(rcv);
            } catch (Throwable ignored) {
            }
        }
        if (t != null) {
            t.quitSafely();
        }
        mActiveSessions.clear();
        mAssetCache.clear();
        mCursorSeq = -1L;
        updateConnection(false, "stopped");
    }

    public void requestFullResync() {
        Handler h;
        synchronized (mLifecycleLock) {
            if (!mStarted || mHandler == null) {
                return;
            }
            h = mHandler;
        }
        h.post(new Runnable() {
            @Override
            public void run() {
                mCursorSeq = -1L;
                pullOnWorker();
            }
        });
    }

    /**
     * Lightweight capability probe for UI status display.
     * Safe to invoke from a background thread even when the provider app is not installed.
     */
    public static Bundle probeCapabilities(Context ctx) {
        Bundle out = new Bundle();
        out.putBoolean("ok", false);
        if (ctx == null) {
            out.putString("error", "no_context");
            return out;
        }
        String providerPkg = resolveAllowedProviderPackage(ctx);
        if (providerPkg == null) {
            out.putString("error", "provider_missing");
            return out;
        }
        ContentProviderClient client = null;
        try {
            client = ctx.getContentResolver().acquireUnstableContentProviderClient(FeedProtocolV1.AUTHORITY);
            if (client == null) {
                out.putString("error", "provider_unavailable");
                return out;
            }
            Bundle resp = client.call(FeedProtocolV1.METHOD_GET_CAPABILITIES, null, null);
            if (resp != null && resp.getBoolean("ok", false)) {
                resp.putString("resolvedPkg", providerPkg);
                return resp;
            }
            out.putString("error", resp == null ? "null_response" : "rejected");
            return out;
        } catch (Throwable t) {
            out.putString("error", t.getClass().getSimpleName());
            return out;
        } finally {
            closeQuietly(client);
        }
    }

    private void schedulePull() {
        Handler h;
        synchronized (mLifecycleLock) {
            if (!mStarted || mHandler == null) {
                return;
            }
            h = mHandler;
        }
        h.removeCallbacks(mPullTask);
        h.postDelayed(mPullTask, PULL_COALESCE_MS);
    }

    private void scheduleExpiryIfNeeded() {
        Handler h;
        synchronized (mLifecycleLock) {
            if (!mStarted || mHandler == null) {
                return;
            }
            h = mHandler;
        }
        h.removeCallbacks(mExpiryTask);
        if (!mActiveSessions.isEmpty()) {
            h.postDelayed(mExpiryTask, TTL_SWEEP_INTERVAL_MS);
        }
    }

    private void pullOnWorker() {
        Context ctx;
        synchronized (mLifecycleLock) {
            if (!mStarted || mAppCtx == null) {
                return;
            }
            ctx = mAppCtx;
        }
        String providerPkg = resolveAllowedProviderPackage(ctx);
        if (providerPkg == null) {
            handleDisconnect("provider_missing");
            return;
        }
        ContentProviderClient client = null;
        try {
            client = ctx.getContentResolver().acquireUnstableContentProviderClient(FeedProtocolV1.AUTHORITY);
            if (client == null) {
                handleDisconnect("provider_unavailable");
                return;
            }
            if (mCursorSeq < 0L) {
                if (!syncSnapshot(ctx, client, providerPkg)) {
                    handleDisconnect("snapshot_failed");
                }
                return;
            }
            Bundle req = new Bundle();
            req.putLong("sinceSeq", mCursorSeq);
            req.putInt("limit", DELTA_LIMIT);
            Bundle resp = client.call(FeedProtocolV1.METHOD_GET_EVENTS_SINCE, null, req);
            if (resp == null || !resp.getBoolean("ok", false)) {
                if (!syncSnapshot(ctx, client, providerPkg)) {
                    handleDisconnect("delta_failed");
                }
                return;
            }
            int proto = resp.getInt("protocolVersion", 0);
            if (proto != FeedProtocolV1.PROTOCOL_VERSION) {
                handleDisconnect("unsupported_protocol_" + proto);
                return;
            }
            updateConnection(true, providerPkg);
            if (resp.getBoolean("resetRequired", false)) {
                syncSnapshot(ctx, client, providerPkg);
                return;
            }
            long latestSeq = resp.getLong("latestSeq", mCursorSeq);
            String eventsJson = resp.getString("eventsJson", "[]");
            JSONArray arr = new JSONArray(eventsJson);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                FeedEnvelope env = FeedEnvelope.fromJson(obj);
                if (env == null) {
                    continue;
                }
                if (env.eventSeq > mCursorSeq) {
                    mCursorSeq = env.eventSeq;
                }
                dispatchEvent(ctx, env);
            }
            if (latestSeq > mCursorSeq) {
                mCursorSeq = latestSeq;
            }
            scheduleExpiryIfNeeded();
        } catch (Throwable t) {
            Xp.log(TAG, "pull failed: " + t.getClass().getSimpleName());
            handleDisconnect(t.getClass().getSimpleName());
        } finally {
            closeQuietly(client);
        }
    }

    private boolean syncSnapshot(Context ctx, ContentProviderClient client, String providerPkg) {
        try {
            Bundle resp = client.call(FeedProtocolV1.METHOD_LIST_ACTIVE_SESSIONS, null, null);
            if (resp == null || !resp.getBoolean("ok", false)) {
                return false;
            }
            int proto = resp.getInt("protocolVersion", 0);
            if (proto != FeedProtocolV1.PROTOCOL_VERSION) {
                updateConnection(false, "unsupported_protocol_" + proto);
                return false;
            }
            long latestSeq = resp.getLong("latestSeq", 0L);
            String json = resp.getString("sessionsJson", "[]");
            JSONArray arr = new JSONArray(json);
            long now = System.currentTimeMillis();
            List<FeedEnvelope> active = new ArrayList<FeedEnvelope>(arr.length());
            Map<String, Map<String, byte[]>> assetsByKey = new LinkedHashMap<String, Map<String, byte[]>>();
            mActiveSessions.clear();
            for (int i = 0; i < arr.length(); i++) {
                FeedEnvelope env = FeedEnvelope.fromJson(arr.optJSONObject(i));
                if (env == null || env.sessionKey.isEmpty()) {
                    continue;
                }
                if (FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                        || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)
                        || env.lifecycle.isExpiredAt(now)) {
                    continue;
                }
                mActiveSessions.put(env.sessionKey, env);
                active.add(env);
                assetsByKey.put(env.sessionKey, mAssetCache.resolveAssets(ctx, env));
            }
            mCursorSeq = latestSeq;
            updateConnection(true, providerPkg);
            if (mSink != null) {
                mSink.onSnapshotSync(active, assetsByKey);
            }
            scheduleExpiryIfNeeded();
            return true;
        } catch (Throwable t) {
            Xp.log(TAG, "snapshot sync failed: " + t.getClass().getSimpleName());
            return false;
        }
    }

    private void dispatchEvent(Context ctx, FeedEnvelope env) {
        if (FeedProtocolV1.EVENT_CLEAR_ALL.equals(env.eventType)) {
            mActiveSessions.clear();
            mAssetCache.clear();
            if (mSink != null) {
                mSink.onClearAll();
            }
            return;
        }
        if (FeedProtocolV1.EVENT_REMOVE.equals(env.eventType)
                || FeedProtocolV1.STATE_CANCELLED.equals(env.lifecycle.state)) {
            mActiveSessions.remove(env.sessionKey);
            if (mSink != null) {
                mSink.onEnvelopeRemove(env);
            }
            return;
        }
        mActiveSessions.put(env.sessionKey, env);
        Map<String, byte[]> assets = mAssetCache.resolveAssets(ctx, env);
        if (mSink != null) {
            mSink.onEnvelopeUpsert(env, assets);
        }
    }

    private void sweepExpiredOnWorker() {
        long now = System.currentTimeMillis();
        List<FeedEnvelope> expired = new ArrayList<FeedEnvelope>();
        Iterator<Map.Entry<String, FeedEnvelope>> it = mActiveSessions.entrySet().iterator();
        while (it.hasNext()) {
            FeedEnvelope env = it.next().getValue();
            if (env.lifecycle.isExpiredAt(now)) {
                expired.add(env);
                it.remove();
            }
        }
        if (mSink != null) {
            for (FeedEnvelope env : expired) {
                mSink.onEnvelopeRemove(env.asRemoved(now, "consumer_ttl_expired"));
            }
        }
        scheduleExpiryIfNeeded();
    }

    private void handleDisconnect(String detail) {
        mActiveSessions.clear();
        mCursorSeq = -1L;
        updateConnection(false, detail);
    }

    private void updateConnection(boolean connected, String detail) {
        boolean changed = (mConnected != connected);
        mConnected = connected;
        if (changed && mSink != null) {
            mSink.onProviderStateChanged(connected, detail == null ? "" : detail);
        }
    }

    private static String resolveAllowedProviderPackage(Context ctx) {
        try {
            ProviderInfo pi = ctx.getPackageManager().resolveContentProvider(FeedProtocolV1.AUTHORITY, 0);
            if (pi == null || pi.packageName == null) {
                return null;
            }
            return FeedProtocolV1.isAllowedProviderPackage(pi.packageName) ? pi.packageName : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void closeQuietly(ContentProviderClient client) {
        if (client != null) {
            try {
                client.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
