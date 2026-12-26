package dev.ohealth.bridge.miums;

import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 虚拟 UMS Provider 按登记的服务号管理决策、订阅及模板。
 *
 * <p>Provider 运行在模块自身进程，只有实验开关打开时才启用。健康仍通过标准
 * ContentResolver 查询决策、读取 UPK。Provider 持有业务实例和权威订阅账本；
 * 健康进程只执行原生通道投递并回报确认、销毁和重连。</p>
 */
public final class VirtualUmsProvider extends ContentProvider {
    private static final String TAG = "OHealthBridge.VirtualUms";
    private static final String UI_PREFS = "ui_mirror";
    private static final String STATE_PREFS = "virtual_ums_state";
    private static final String SUBSCRIPTION_PREFS = "virtual_ums_subscriptions";
    private static final String NATIVE_KEY = "native_seedling";
    private static final String HEALTH_PACKAGE = "com.heytap.health";

    private static final String AUTHORITY_DECISION = "com.oplus.pantanal.ums.decision";
    private static final String AUTHORITY_SCENE = "com.oplus.pantanal.ums.scenedecision";
    private static final String AUTHORITY_STATS = "com.oplus.pantanal.ums.statictis";

    private static final String UPK_OVERRIDE_PREFS = "virtual_ums_upk_override";
    private static final String DISABLED_MARKER = "ums_disabled";
    private static final long SUBSCRIPTION_LEASE_MS = UmsSubscriptionLedger.DEFAULT_LEASE_MS;

    /** 来自交接包中真实 UMS 决策 Cursor 的完整列集合。 */
    private static final String[] DECISION_COLUMNS = {
            "serviceId", "serviceInstanceId", "cardType", "size", "score",
            "support_entry", "param", "timestamp", "intentSrc", "capabilityID",
            "hostPackage", "versionCode", "name", "url", "subDomain",
            "domain", "available", "isParamsSendToSeedling", "policyName",
            "cannotReduceRecommend", "intentCategory", "expireTime", "createTime",
            "forceRebuildSeedling", "seedlingUiPolicy", "serviceCategory",
            "channelType", "rebootClean", "seedlingType", "useTemplate",
            "sortable", "seedlingCardOptions", "businessData", "intent_params",
            "instanceId", "action", "extInfo", "storeTime", "utrace_context",
            "card_configs", "sgExtraInfo", "encrypt_mark",
            "isSupportMultiInstance", "platformVersion"
    };

    private static final Map<String, String> UPK_HASHES = new ConcurrentHashMap<>();
    // 锁序：STATE_LOCK 在外。持有账本锁或 SUBSCRIPTION_PERSIST_LOCK 时不得反向获取 STATE_LOCK。
    private static final Object STATE_LOCK = new Object();
    private static final Map<ServiceSlot, ServiceState> STATES = new LinkedHashMap<>();
    private static final Map<ServiceSlot, HostDeathLink> HOST_LINKS = new LinkedHashMap<>();
    static {
        for (ServiceSlot slot : SeedlingBusinesses.slots()) {
            STATES.put(slot, new ServiceState(slot, STATES.get(SeedlingBusinesses.slot(slot.serviceId, 0))));
        }
    }

    private static final class HostDeathLink {
        final IBinder binder;
        final IBinder.DeathRecipient recipient;

        HostDeathLink(IBinder binder, IBinder.DeathRecipient recipient) {
            this.binder = binder;
            this.recipient = recipient;
        }
    }

    private static final UmsSubscriptionLedger SUBSCRIPTIONS = new UmsSubscriptionLedger();
    private static final Object SUBSCRIPTION_PERSIST_LOCK = new Object();
    private static long sPersistedSubscriptionRevision = -1L;
    // 用状态对象作为消息标记，续期和撤销只移除本卡位的计时消息。
    private static final long EXPIRY_PROBE_GRACE_MS = 10_000L;
    private static final Set<ServiceSlot> PROBING_SLOTS =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<ServiceSlot, Boolean>());
    private static final java.util.concurrent.ExecutorService PROBE_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    new java.util.concurrent.ThreadFactory() {
                        @Override public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "MiUMS-expiry-probe");
                            t.setDaemon(true);
                            return t;
                        }
                    });
    private static final android.os.Handler TIMER = new android.os.Handler(android.os.Looper.getMainLooper()) {
        @Override public void handleMessage(android.os.Message message) {
            expire((ServiceState) message.obj);
        }
    };
    private static Context sContext;

    private static boolean expireLocked(final ServiceState state, long now) {
        if (sContext == null || !state.active) return false;
        long delay = state.deadline - now;
        TIMER.removeMessages(0, state);
        if (state.slot.validDeadline(state.deadline, now)) {
            TIMER.sendMessageDelayed(TIMER.obtainMessage(0, state), delay);
            return false;
        }
        HostDeathLink link = HOST_LINKS.get(state.slot);
        if (link != null && link.binder.isBinderAlive() && !state.terminal
                && state.lastTtlMs > 10000L) {
            if (PROBING_SLOTS.add(state.slot)) {
                final IBinder binder = link.binder;
                final String expectedSession = state.navSessionId == null ? "" : state.navSessionId;
                final long expectedDecisionTime = state.decisionTime;
                final long expectedGeneration = state.generation;
                state.deadline = now + EXPIRY_PROBE_GRACE_MS;
                TIMER.sendMessageDelayed(TIMER.obtainMessage(0, state), EXPIRY_PROBE_GRACE_MS);
                PROBE_EXECUTOR.execute(new Runnable() {
                    @Override public void run() {
                        boolean cleared = false;
                        try {
                            NavProbeProtocol.ProbeResult pr =
                                    NavProbeProtocol.probe(binder, expectedSession);
                            boolean keep = pr.alive && pr.active
                                    && (expectedSession.isEmpty() || expectedSession.equals(pr.navSessionId));
                            synchronized (STATE_LOCK) {
                                if (!state.active
                                        || state.decisionTime != expectedDecisionTime
                                        || state.generation != expectedGeneration
                                        || !expectedSession.equals(state.navSessionId == null ? "" : state.navSessionId)) {
                                    return;
                                }
                                TIMER.removeMessages(0, state);
                                if (keep) {
                                    long doneNow = System.currentTimeMillis();
                                    long newDeadline = doneNow + state.business.maxTtlMs();
                                    state.deadline = newDeadline;
                                    persistState(sContext, state, false);
                                    TIMER.sendMessageDelayed(TIMER.obtainMessage(0, state), newDeadline - doneNow);
                                    Log.i(TAG, "expiry probe kept sid=" + state.slot.serviceId
                                            + " slot=" + state.slot.index
                                            + " session=" + expectedSession);
                                } else {
                                    Log.i(TAG, "expiry probe cleared sid=" + state.slot.serviceId
                                            + " slot=" + state.slot.index
                                            + " alive=" + pr.alive + " active=" + pr.active
                                            + " session=" + expectedSession);
                                    resetState(sContext, state);
                                    cleared = true;
                                }
                            }
                            if (cleared) {
                                notifyDecision(sContext);
                            }
                        } finally {
                            PROBING_SLOTS.remove(state.slot);
                        }
                    }
                });
                return false;
            }
            // Probe already running past the 10s grace window: treat as hung/stale and reset.
        }
        resetState(sContext, state);
        return true;
    }

    private static void expire(ServiceState state) {
        synchronized (STATE_LOCK) {
            if (!expireLocked(state, System.currentTimeMillis())) return;
        }
        notifyDecision(sContext);
    }

    private static void expireAll() {
        expireAll(false);
    }

    /** 查询和轮询只清理过期项，避免每张卡每次轮询都重排所有其他卡的定时消息。 */
    private static void expireAll(boolean restoring) {
        boolean changed = false;
        synchronized (STATE_LOCK) {
            long now = System.currentTimeMillis();
            for (ServiceState state : STATES.values()) {
                if (restoring || !state.slot.validDeadline(state.deadline, now)) changed |= expireLocked(state, now);
            }
        }
        if (changed) notifyDecision(sContext);
    }

    private static void notifyDecision(Context context) {
        try {
            context.getContentResolver().notifyChange(
                    Uri.parse("content://" + AUTHORITY_DECISION + "/services"), null);
        } catch (RuntimeException e) {
            Log.w(TAG, "decision notification unavailable");
        }
    }

    private boolean permitted(boolean admin) {
        int uid = android.os.Binder.getCallingUid();
        if (uid == android.os.Process.myUid() || uid == 0 || uid == 2000) return true;
        if (admin) return false;
        try {
            return HEALTH_PACKAGE.equals(getCallingPackage()) &&
                    getContext().getPackageManager().getPackageUid(HEALTH_PACKAGE, 0) == uid;
        } catch (Exception ignored) { return false; }
    }

    public static void setEnabled(Context context, boolean enabled) {
        if (context == null) {
            return;
        }
        try {
            File marker = new File(context.getFilesDir(), DISABLED_MARKER);
            if (enabled) {
                if (marker.exists()) marker.delete();
            } else {
                File dir = marker.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                marker.createNewFile();
            }
            ComponentName component = new ComponentName(context, VirtualUmsProvider.class);
            int state = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            context.getPackageManager().setComponentEnabledSetting(component, state,
                    PackageManager.DONT_KILL_APP);
            if (!enabled) {
                synchronized (STATE_LOCK) {
                    for (ServiceState service : STATES.values()) resetState(context, service);
                }
            }
            Log.i(TAG, "provider enabled=" + enabled);
        } catch (Throwable t) {
            Log.w(TAG, "set provider enabled failed", t);
        }
    }

    private boolean nativeEnabled() {
        Context context = getContext();
        if (context == null) {
            return false;
        }
        try {
            if (new File(context.getFilesDir(), DISABLED_MARKER).exists()) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    private boolean isDecisionAuthority(Uri uri) {
        return uri != null && (AUTHORITY_DECISION.equals(uri.getAuthority())
                || AUTHORITY_SCENE.equals(uri.getAuthority()));
    }

    @Override
    public boolean onCreate() {
        synchronized (STATE_LOCK) {
            sContext = getContext();
            loadState(sContext);
            loadSubscriptions(sContext);
        }
        expireAll(true);
        Log.i(TAG, "provider created");
        return true;
    }

    private static void loadState(Context context) {
        if (context == null) return;
        Map<String, ?> saved = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).getAll();
        SharedPreferences versions = context.getSharedPreferences(UPK_OVERRIDE_PREFS, Context.MODE_PRIVATE);
        Map<String, ?> overrides = versions.getAll();
        for (ServiceState state : STATES.values()) {
            if (state.slot.index == 0 && state.restoreOverride(overrides)) {
                SharedPreferences.Editor edit = versions.edit().remove("version");
                if (state.overrideVersion != 0L) edit.putLong(state.versionKey, state.overrideVersion);
                edit.commit();
            }
            try {
                if (state.restore(saved)) persistState(context, state, true);
            } catch (Exception | StackOverflowError e) {
                state.reset();
                Log.w(TAG, "state restore failed sid=" + state.business.serviceId(), e);
            }
            Log.i(TAG, "state restored active=" + state.active + " generation=" + state.generation);
        }
    }

    /** 恢复 UMS 侧订阅账本；租约过期的通道不会再被投递。 */
    private static void loadSubscriptions(Context context) {
        java.util.List<UmsSubscriptionLedger.Record> restored = new java.util.ArrayList<>();
        if (context != null) {
            try {
                String raw = context.getSharedPreferences(SUBSCRIPTION_PREFS, Context.MODE_PRIVATE)
                        .getString("records", "[]");
                JSONArray array = new JSONArray(raw == null ? "[]" : raw);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) continue;
                    UmsSubscriptionLedger.Record record = new UmsSubscriptionLedger.Record();
                    record.token = item.optString("token", null);
                    record.session = item.optString("session", null);
                    record.subscriber = item.optString("subscriber", null);
                    record.serviceId = item.optString("serviceId", null);
                    record.serviceInstanceId = item.optString("instance", null);
                    record.channelId = item.optString("channel", null);
                    record.nonce = item.optString("nonce", null);
                    record.generation = item.optLong("generation", -1L);
                    String digest = item.optString("digest", "");
                    record.expectedDigest = digest.isEmpty() ? null : digest;
                    record.attempts = item.optInt("attempts", 0);
                    record.confirmed = item.optBoolean("confirmed", false);
                    record.nextAttemptAt = item.optLong("nextAttemptAt", 0L);
                    record.leaseUntil = item.optLong("leaseUntil", 0L);
                    record.lastSeenAt = item.optLong("lastSeenAt", 0L);
                    record.createdAt = item.optLong("createdAt", 0L);
                    record.ackedAt = item.optLong("ackedAt", 0L);
                    restored.add(record);
                }
            } catch (Throwable t) {
                Log.w(TAG, "subscription restore failed", t);
            }
        }
        SUBSCRIPTIONS.replaceAll(restored);
        sPersistedSubscriptionRevision = SUBSCRIPTIONS.revision();
        long now = System.currentTimeMillis();
        int changed = SUBSCRIPTIONS.pruneExpired(now);
        for (UmsSubscriptionLedger.Record record : restored) {
            if (activeInstance(record.serviceId, record.serviceInstanceId) == null
                    && SUBSCRIPTIONS.unsubscribe(record.token, record.session)) changed++;
        }
        if (changed > 0) persistSubscriptions(context, true);
        Log.i(TAG, "subscriptions restored count=" + SUBSCRIPTIONS.snapshot().size()
                + " expired=" + changed);
    }

    /** 写盘只在账本的可持久状态发生变化时执行，纯租约续期不刷盘。 */
    private static void persistSubscriptions(Context context, boolean force) {
        if (context == null) return;
        synchronized (SUBSCRIPTION_PERSIST_LOCK) {
            // 顺带清掉失联会话留下的过期记录，避免持久化文件无限增长。
            SUBSCRIPTIONS.pruneExpired(System.currentTimeMillis());
            UmsSubscriptionLedger.Checkpoint checkpoint = SUBSCRIPTIONS.checkpoint();
            long revision = checkpoint.revision;
            if (!force && revision == sPersistedSubscriptionRevision) return;
            JSONArray array = new JSONArray();
            try {
                for (UmsSubscriptionLedger.Record record : checkpoint.records) {
                    JSONObject item = new JSONObject();
                    item.put("token", record.token);
                    item.put("session", record.session);
                    item.put("subscriber", record.subscriber);
                    item.put("serviceId", record.serviceId);
                    item.put("instance", record.serviceInstanceId);
                    item.put("channel", record.channelId);
                    item.put("nonce", record.nonce);
                    item.put("generation", record.generation);
                    item.put("digest", record.expectedDigest == null ? "" : record.expectedDigest);
                    item.put("attempts", record.attempts);
                    item.put("confirmed", record.confirmed);
                    item.put("nextAttemptAt", record.nextAttemptAt);
                    item.put("leaseUntil", record.leaseUntil);
                    item.put("lastSeenAt", record.lastSeenAt);
                    item.put("createdAt", record.createdAt);
                    item.put("ackedAt", record.ackedAt);
                    array.put(item);
                }
                boolean saved = context.getSharedPreferences(SUBSCRIPTION_PREFS, Context.MODE_PRIVATE)
                        .edit().putString("records", array.toString()).commit();
                if (saved) sPersistedSubscriptionRevision = revision;
            } catch (Throwable t) {
                Log.w(TAG, "subscription persist failed", t);
            }
        }
    }

    private static void persistState(Context context, ServiceState state, boolean migrate) {
        if (context == null) return;
        try {
            SharedPreferences.Editor edit = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(state.stateKey, state.encode());
            if (migrate) {
                // 在同一次提交中替换旧布局，保留其他服务的快照。
                edit.remove("active").remove("uiData").remove("generation").remove("decisionTime").remove("deadline");
            }
            if (!edit.commit()) Log.w(TAG, "state persist failed sid=" + state.business.serviceId());
        } catch (org.json.JSONException e) {
            Log.w(TAG, "state encode failed sid=" + state.business.serviceId(), e);
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        if (uri == null) {
            return null;
        }
        String authority = uri.getAuthority();

        if (!permitted(false) || !nativeEnabled()) {
            return null;
        }
        if (isDecisionAuthority(uri)) {
            expireAll();
            return decisionCursor();
        }
        if (AUTHORITY_STATS.equals(authority)) {
            return statisticsQuery(uri);
        }
        return null;
    }

    private Cursor decisionCursor() {
        MatrixCursor cursor = new MatrixCursor(DECISION_COLUMNS);
        synchronized (STATE_LOCK) {
            for (ServiceState state : STATES.values()) {
                if (!state.active || state.uiData == null || state.uiData.isEmpty()) continue;
                Object[] row = new Object[DECISION_COLUMNS.length];
                for (int i = 0; i < DECISION_COLUMNS.length; i++) {
                    row[i] = decisionValue(DECISION_COLUMNS[i], state);
                }
                cursor.addRow(row);
                Log.i(TAG, "decision sid=" + state.business.serviceId() + " version=" + state.effectiveVersion()
                        + " cols=" + DECISION_COLUMNS.length + " generation=" + state.generation);
            }
        }
        if (cursor.getCount() == 0) Log.i(TAG, "decision empty, no active snapshot");
        return cursor;
    }

    /** 调用方持有 STATE_LOCK。令牌、订阅和恢复记录都按本轮完整实例号匹配。 */
    private static void unlinkHostLocked(ServiceSlot slot) {
        HostDeathLink old = HOST_LINKS.remove(slot);
        if (old == null) return;
        try {
            old.binder.unlinkToDeath(old.recipient, 0);
        } catch (RuntimeException ignored) {
        }
    }

    private static boolean bindHostTokenLocked(final ServiceState state, IBinder token) {
        if (token == null) return true;
        HostDeathLink existing = HOST_LINKS.get(state.slot);
        if (existing != null && existing.binder == token) {
            return token.isBinderAlive();
        }
        unlinkHostLocked(state.slot);
        final HostDeathLink[] ref = new HostDeathLink[1];
        IBinder.DeathRecipient recipient = new IBinder.DeathRecipient() {
            @Override
            public void binderDied() {
                boolean cleared = false;
                synchronized (STATE_LOCK) {
                    if (HOST_LINKS.get(state.slot) != ref[0]) return;
                    HOST_LINKS.remove(state.slot);
                    if (state.active) {
                        resetState(sContext, state);
                        cleared = true;
                    }
                }
                if (cleared) {
                    Log.i(TAG, "host died sid=" + state.slot.serviceId + " slot=" + state.slot.index);
                    notifyDecision(sContext);
                }
            }
        };
        ref[0] = new HostDeathLink(token, recipient);
        try {
            token.linkToDeath(recipient, 0);
            HOST_LINKS.put(state.slot, ref[0]);
            return true;
        } catch (RemoteException e) {
            Log.i(TAG, "host token already dead sid=" + state.slot.serviceId + " slot=" + state.slot.index);
            return false;
        }
    }

    /** 调用方持有 STATE_LOCK，重置不会删除覆盖模板或改变其他服务。 */
    private static void resetState(Context context, ServiceState state) {
        unlinkHostLocked(state.slot);
        if (state.active) SUBSCRIPTIONS.closeService(state.slot.serviceId, state.instanceId());
        TIMER.removeMessages(0, state);
        state.reset();
        persistState(context, state, false);
        persistSubscriptions(context, false);
    }

    private static ServiceState requestedState(Object serviceId, Object slot) {
        return STATES.get(SeedlingBusinesses.slot(SeedlingBusinesses.optionalServiceId(serviceId), slot));
    }

    /** 调用方持有 STATE_LOCK。令牌、订阅和恢复记录都按本轮完整实例号匹配。 */
    private static ServiceState activeInstance(String serviceId, String instanceId) {
        if (serviceId == null || instanceId == null) return null;
        for (ServiceState state : STATES.values()) {
            if (state.active && state.slot.serviceId.equals(serviceId) && state.instanceId().equals(instanceId)) {
                return state;
            }
        }
        return null;
    }

    private static Bundle rejectedState() {
        Bundle result = new Bundle();
        result.putBoolean("result", false);
        return result;
    }

    private Bundle applyState(String json, Bundle extras) {
        try {
            if (json == null || json.length() > 160000) return rejectedState();
            JSONObject input = new JSONObject(json);
            ServiceState state = requestedState(input.opt("serviceId"), input.opt("slot"));
            if (state == null) return rejectedState();
            if (!input.optBoolean("active", true)) return clearState(state);
            String uiData = input.getString("uiData");
            String nKey = input.optString("notificationKey", "");
            if (nKey == null) nKey = "";
            nKey = nKey.trim();
            String navSessionId = input.optString("navSessionId", "");
            if (navSessionId == null) navSessionId = "";
            navSessionId = navSessionId.trim();
            IBinder hostToken = extras == null ? null : extras.getBinder("hostToken");
            UmsBusiness.Frame frame = state.business.accept(uiData);
            long now = System.currentTimeMillis();
            long deadline = input.optLong("deadline", now + frame.ttlMs);
            String digest = UmsSubscriptionLedger.digest(uiData);
            boolean restart = false;
            boolean hostDead = false;
            boolean hostCleared = false;
            synchronized (STATE_LOCK) {
                if (hostToken != null && !bindHostTokenLocked(state, hostToken)) {
                    hostDead = true;
                    if (state.active) {
                        resetState(getContext(), state);
                        hostCleared = true;
                    }
                } else {
                    if (hostToken == null && !nKey.isEmpty()) {
                        unlinkHostLocked(state.slot);
                    }
                    String previous = state.instanceId();
                    restart = state.update(frame, uiData, digest, now, deadline);
                    state.notificationKey = nKey;
                    if (!navSessionId.isEmpty()) {
                        state.navSessionId = navSessionId;
                    } else if (!nKey.isEmpty()) {
                        state.navSessionId = "";
                    }
                    if (restart && !previous.isEmpty()) SUBSCRIPTIONS.closeService(state.slot.serviceId, previous);
                    persistState(getContext(), state, false);
                }
            }
            if (hostDead) {
                if (hostCleared) notifyDecision(getContext());
                return rejectedState();
            }
            persistSubscriptions(getContext(), false);
            expire(state);
            if (restart) notifyDecision(getContext());
            return stateBundle(state);
        } catch (Exception | StackOverflowError ignored) {
            return rejectedState();
        }
    }

    private Bundle reconcileNotifications(Bundle extras) {
        ArrayList<String> activeKeys = extras == null ? null : extras.getStringArrayList("activeKeys");
        if (activeKeys == null) return rejectedState();
        boolean renew = extras.getBoolean("renew", false);
        Set<String> activeSet = new HashSet<>();
        for (String key : activeKeys) {
            if (key != null && !key.isEmpty()) activeSet.add(key);
        }
        boolean changed = false;
        int renewed = 0;
        ArrayList<String> clearedSlots = new ArrayList<>();
        long now = System.currentTimeMillis();
        synchronized (STATE_LOCK) {
            for (ServiceState state : STATES.values()) {
                if (!state.active || state.notificationKey == null || state.notificationKey.isEmpty()) {
                    continue;
                }
                if (!activeSet.contains(state.notificationKey)) {
                    Log.i(TAG, "notification gone sid=" + state.slot.serviceId
                            + " slot=" + state.slot.index + " key=" + state.notificationKey);
                    resetState(getContext(), state);
                    clearedSlots.add(state.slot.storageId);
                    changed = true;
                } else if (UmsBusiness.canRenew(renew, state.terminal)) {
                    long newDeadline = now + state.business.maxTtlMs();
                    if (newDeadline > state.deadline) {
                        state.deadline = newDeadline;
                        persistState(getContext(), state, false);
                        TIMER.removeMessages(0, state);
                        TIMER.sendMessageDelayed(TIMER.obtainMessage(0, state), newDeadline - now);
                        renewed++;
                    }
                }
            }
        }
        if (changed) notifyDecision(getContext());
        Bundle out = new Bundle();
        out.putBoolean("result", true);
        out.putStringArrayList("clearedSlots", clearedSlots);
        out.putInt("renewed", renewed);
        return out;
    }

    private Bundle clearState(ServiceState state) {
        boolean changed;
        synchronized (STATE_LOCK) {
            changed = state.active;
            if (changed) resetState(getContext(), state);
        }
        if (changed) notifyDecision(getContext());
        return stateBundle(state);
    }

    private static Bundle stateBundle(ServiceState state) {
        Bundle out = new Bundle();
        synchronized (STATE_LOCK) {
            out.putString("serviceId", state.slot.serviceId);
            if (state.business.instanceCount() > 1) out.putInt("slot", state.slot.index);
            out.putBoolean("active", state.active);
            out.putString("uiData", state.uiData);
            out.putLong("generation", state.generation);
            out.putLong("decisionTime", state.decisionTime);
            out.putLong("deadline", state.deadline);
            out.putString("instance", state.instanceId());
            out.putLong("instanceTime", state.active ? state.decisionTime : 0L);
            out.putString("digest", state.digest == null ? "" : state.digest);
        }
        out.putBoolean("result", true);
        return out;
    }

    /** 字段和值与交接包中已跑通手表导航的 44 列决策一致。 */
    private static Object decisionValue(String column, ServiceState state) {
        switch (column) {
            case "serviceId":
                return state.business.serviceId();
            case "serviceInstanceId":
            case "instanceId":
                return state.instanceId();
            case "capabilityID":
            case "name":
            case "url":
            case "policyName":
            case "seedlingUiPolicy":
            case "seedlingCardOptions":
            case "businessData":
            case "intent_params":
            case "extInfo":
            case "utrace_context":
            case "card_configs":
            case "sgExtraInfo":
            case "param":
                return "";
            case "cardType":
            case "intentSrc":
            case "cannotReduceRecommend":
            case "intentCategory":
            case "forceRebuildSeedling":
            case "rebootClean":
            case "seedlingType":
            case "useTemplate":
            case "sortable":
            case "encrypt_mark":
            case "isParamsSendToSeedling":
                return 0;
            case "isSupportMultiInstance":
                return state.business.instanceCount() > 1 ? 1 : 0;
            case "size":
                return 9;
            case "score":
                return "10.1";
            case "support_entry":
                return 2048;
            case "timestamp":
            case "createTime":
            case "storeTime":
                return state.decisionTime;
            case "expireTime":
                return 0L;
            case "hostPackage":
                return HEALTH_PACKAGE;
            case "versionCode":
                return (int) state.effectiveVersion();
            case "subDomain":
            case "domain":
                return state.business.domain();
            case "action":
                return state.business.action();
            case "available":
            case "serviceCategory":
                return 1;
            case "channelType":
                return 2;
            case "platformVersion":
                return 2000000;
            default:
                return "";
        }
    }

    /** 多卡服务按健康请求的 version 选包，回传的文件 URI 同时固定卡位和版本。 */
    private static ServiceState templateState(Uri uri) {
        List<String> segments = uri.getPathSegments();
        String serviceId = segments.get(1);
        String version = uri.getQueryParameter("version");
        if (segments.size() == 3) {
            try {
                ServiceState state = STATES.get(SeedlingBusinesses.slot(serviceId, Integer.valueOf(segments.get(2))));
                return state != null && state.matchesVersion(version) ? state : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return segments.size() == 2 ? ServiceState.templateFor(STATES.values(), serviceId, version) : null;
    }

    private Cursor statisticsQuery(Uri uri) {
        List<String> segments = uri.getPathSegments();
        String first = segments == null || segments.isEmpty() ? "" : segments.get(0);
        if ("engine_version".equals(first)) {
            MatrixCursor cursor = new MatrixCursor(new String[]{"result"});
            cursor.addRow(new Object[]{17020025});
            return cursor;
        }
        if ("type".equals(first)) {
            MatrixCursor cursor = new MatrixCursor(new String[]{"result"});
            cursor.addRow(new Object[]{1});
            return cursor;
        }
        if ("upk".equals(first) && segments.size() > 1) {
            String serviceId = segments.get(1);
            ServiceState state;
            try {
                long version;
                long bytes;
                String hash;
                synchronized (this) {
                    UmsBusiness.Upk template;
                    synchronized (STATE_LOCK) {
                        state = templateState(uri);
                        if (state == null) return null;
                        template = state.business.upk(state.variant);
                        version = state.effectiveVersion();
                    }
                    File upk = ensureUpk(state, template);
                    hash = hashOf(upk);
                    bytes = upk.length();
                }
                Uri.Builder uriBuilder = new Uri.Builder().scheme("content")
                        .authority(AUTHORITY_STATS).appendPath("upkfile").appendPath(serviceId);
                if (state.business.instanceCount() > 1) {
                    uriBuilder.appendPath(String.valueOf(state.slot.index))
                            .appendQueryParameter("version", String.valueOf(version));
                }
                Uri fileUri = uriBuilder.build();
                try {
                    getContext().grantUriPermission(HEALTH_PACKAGE, fileUri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignored) {
                }
                MatrixCursor cursor = new MatrixCursor(new String[]{"uri", "version", "hash"});
                cursor.addRow(new Object[]{fileUri.toString(), version, hash});
                Log.i(TAG, "upk row sid=" + serviceId + " version=" + version
                        + " bytes=" + bytes + " hash=" + hash);
                return cursor;
            } catch (Throwable t) {
                Log.w(TAG, "upk query failed", t);
                return null;
            }
        }
        return null;
    }

    /** 调用方持有 Provider 实例锁，与覆盖包的安装和清除互斥。文件读写不占用 STATE_LOCK。 */
    private File ensureUpk(ServiceState state, UmsBusiness.Upk template) throws Exception {
        Context context = getContext();
        if (context == null) {
            throw new IllegalStateException("no context");
        }
        File directory = new File(context.getFilesDir(), "virtual_ums");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("mkdir failed");
        }
        File override = new File(directory, state.overrideFile);
        if (override.isFile() && override.length() > 0) {
            return override;
        }
        String fileName = template.file;
        String asset = template.asset;
        File target = new File(directory, fileName);
        String known = UPK_HASHES.get(fileName);
        if (target.isFile() && target.length() > 0 && known != null
                && known.equals(hashOf(target))) {
            return target;
        }
        File temporary = new File(directory, fileName + ".tmp");
        try (InputStream input = context.getAssets().open(asset);
             FileOutputStream output = new FileOutputStream(temporary)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) > 0) {
                output.write(buffer, 0, count);
            }
        }
        if (target.exists() && !target.delete()) {
            throw new IllegalStateException("replace failed");
        }
        if (!temporary.renameTo(target)) {
            throw new IllegalStateException("rename failed");
        }
        UPK_HASHES.put(fileName, hashOf(target));
        return target;
    }

    private static String hashOf(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[16384];
            int count;
            while ((count = input.read(buffer)) > 0) {
                digest.update(buffer, 0, count);
            }
        }
        StringBuilder result = new StringBuilder();
        for (byte value : digest.digest()) {
            result.append(String.format("%02x", value));
        }
        return result.toString();
    }

    private static final String KEY_LAST_TRANSPORT_UUID = "last_transport_uuid";
    private static final long RESTART_SYNC_GRACE_MS = 8000L;

    private static final class PendingProbe {
        final ServiceState state;
        final IBinder binder;
        final String expectedSessionId;

        PendingProbe(ServiceState state, IBinder binder, String expectedSessionId) {
            this.state = state;
            this.binder = binder;
            this.expectedSessionId = expectedSessionId;
        }
    }

    private Bundle handleTransportHello(Bundle extras) {
        Bundle out = new Bundle();
        String transportUuid = extras == null ? "" : extras.getString("transportUuid", "");
        if (transportUuid == null || transportUuid.trim().isEmpty()) {
            out.putBoolean("result", false);
            return out;
        }
        transportUuid = transportUuid.trim();
        Context ctx = getContext();
        SharedPreferences prefs = ctx == null ? null
                : ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
        String previousUuid = prefs == null ? "" : prefs.getString(KEY_LAST_TRANSPORT_UUID, "");
        boolean restarted = !previousUuid.isEmpty() && !previousUuid.equals(transportUuid);
        if (prefs != null && !transportUuid.equals(previousUuid)) {
            prefs.edit().putString(KEY_LAST_TRANSPORT_UUID, transportUuid).commit();
        }
        ArrayList<String> clearedSlots = new ArrayList<>();
        ArrayList<String> syncPackages = new ArrayList<>();
        Set<String> syncPkgSet = new HashSet<>();
        boolean changed = false;
        if (restarted) {
            Log.i(TAG, "transport restarted prev=" + previousUuid + " cur=" + transportUuid);
            long now = System.currentTimeMillis();
            ArrayList<PendingProbe> probes = new ArrayList<>();
            // 第 1 段：持锁仅拷贝待探测列表与设置宽限期，绝不在锁内发起跨进程 transact
            synchronized (STATE_LOCK) {
                for (ServiceState state : STATES.values()) {
                    if (!state.active) continue;
                    HostDeathLink link = HOST_LINKS.get(state.slot);
                    if (link != null) {
                        probes.add(new PendingProbe(state, link.binder, state.navSessionId));
                    } else if (state.navSessionId != null && !state.navSessionId.isEmpty()) {
                        String syncPkg = state.business.syncPackage();
                        if (syncPkg != null && !syncPkg.isEmpty() && syncPkgSet.add(syncPkg)) {
                            syncPackages.add(syncPkg);
                        }
                        long graceDeadline = now + RESTART_SYNC_GRACE_MS;
                        if (state.deadline > graceDeadline) {
                            state.deadline = graceDeadline;
                            persistState(ctx, state, false);
                            TIMER.removeMessages(0, state);
                            TIMER.sendMessageDelayed(
                                    TIMER.obtainMessage(0, state), RESTART_SYNC_GRACE_MS);
                        }
                    }
                }
            }
            // 第 2 段：无锁执行跨进程 Binder 活卡审查，防止冻结的目标进程拖死整个 :ums
            ArrayList<PendingProbe> deadProbes = new ArrayList<>();
            for (PendingProbe item : probes) {
                NavProbeProtocol.ProbeResult pr =
                        NavProbeProtocol.probe(item.binder, item.expectedSessionId);
                boolean sessionMismatch = !item.expectedSessionId.isEmpty()
                        && !item.expectedSessionId.equals(pr.navSessionId);
                if (!pr.alive || !pr.active || sessionMismatch) {
                    Log.i(TAG, "probe cleared sid=" + item.state.slot.serviceId
                            + " alive=" + pr.alive + " active=" + pr.active
                            + " mismatch=" + sessionMismatch);
                    deadProbes.add(item);
                } else {
                    Log.i(TAG, "probe kept sid=" + item.state.slot.serviceId
                            + " session=" + item.expectedSessionId);
                }
            }
            // 第 3 段：重新加锁二次校验状态未被新帧接管，再清理失效槽位
            if (!deadProbes.isEmpty()) {
                synchronized (STATE_LOCK) {
                    for (PendingProbe item : deadProbes) {
                        if (!item.state.active) continue;
                        if (!item.expectedSessionId.equals(item.state.navSessionId)) continue;
                        resetState(ctx, item.state);
                        clearedSlots.add(item.state.slot.storageId);
                        changed = true;
                    }
                }
            }
            if (changed) notifyDecision(ctx);
        }
        out.putBoolean("result", true);
        out.putBoolean("restarted", restarted);
        out.putStringArrayList("clearedSlots", clearedSlots);
        out.putStringArrayList("syncPackages", syncPackages);
        return out;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!permitted(false) || !nativeEnabled()) {
            return null;
        }
        if ("miumsTransportHello".equals(method)) return handleTransportHello(extras);
        if ("miumsSetState".equals(method)) return applyState(arg, extras);
        if ("miumsReconcileNotifications".equals(method)) return reconcileNotifications(extras);
        if ("miumsGetState".equals(method) || "miumsClear".equals(method) || "miumsRefresh".equals(method)) {
            ServiceState state = requestedState(extras == null ? null : extras.get("serviceId"),
                    extras == null ? null : extras.get("slot"));
            if (state == null) return rejectedState();
            if ("miumsClear".equals(method)) return clearState(state);
            if ("miumsGetState".equals(method)) expireAll();
            Bundle snapshot = stateBundle(state);
            if ("miumsRefresh".equals(method) && snapshot.getBoolean("active")) notifyDecision(getContext());
            return snapshot;
        }
        Bundle result = new Bundle();
        if ("miumsSubscribe".equals(method)) return subscribeChannel(extras);
        if ("miumsPollDelivery".equals(method)) return pollDelivery(extras);
        if ("miumsDeliveryResult".equals(method)) return deliveryResult(extras);
        if ("miumsAck".equals(method)) return acknowledgeDelivery(extras);
        if ("miumsReconnect".equals(method)) return reconnectChannels(extras);
        if ("miumsUnsubscribe".equals(method)) return unsubscribeChannel(extras);
        if ("miumsListSubscriptions".equals(method)) return listSubscriptions();
        if (("miumsSetUpk".equals(method) || "miumsClearUpk".equals(method)) && !permitted(true)) return null;
        if ("miumsSetUpk".equals(method)) {
            return installUpkOverride(arg);
        }
        if ("miumsClearUpk".equals(method)) {
            ServiceState state = requestedState(extras == null ? null : extras.get("serviceId"), 0);
            return state == null ? rejectedState() : clearUpkOverride(state);
        }
        if ("queryFluidCloud".equals(method)) {
            result.putString("fluidCloudResult", fluidSwitchResult(extras));
            return result;
        }
        if (method != null && (method.toLowerCase().contains("support")
                || method.toLowerCase().contains("fluid"))) {
            result.putBoolean("is_fluid_cloud_support", true);
            result.putBoolean("is_seedling_card_support", true);
            result.putBoolean("is_seedling_intent_support", true);
            result.putBoolean("isSeedlingCardSupport", true);
            result.putBoolean("isSeedlingIntentSupport", true);
            result.putBoolean("result", true);
            return result;
        }
        result.putBoolean("result", false);
        result.putInt("code", 0);
        return result;
    }

    private static boolean deliverable(ServiceState state, long now) {
        return state.active && state.deadline > now && state.digest != null;
    }

    private static String text(Bundle extras, String key) {
        if (extras == null || key == null) return null;
        String value = extras.getString(key);
        return value == null || value.trim().isEmpty() || value.length() > 256 ? null : value;
    }

    private static Bundle rejected(String status) {
        Bundle result = new Bundle();
        result.putBoolean("result", false);
        result.putString("status", status == null ? "INVALID" : status);
        return result;
    }

    private Bundle subscribeChannel(Bundle extras) {
        String session = text(extras, "session");
        String subscriber = text(extras, "subscriber");
        String serviceId = text(extras, "serviceId");
        String instanceId = text(extras, "serviceInstanceId");
        String channelId = text(extras, "channelId");
        String nonce = text(extras, "nonce");
        if (session == null || subscriber == null || serviceId == null || instanceId == null
                || channelId == null || nonce == null) return rejected("INVALID");
        if (SeedlingBusinesses.forService(serviceId) == null) return rejected("UNSUPPORTED_SERVICE");
        expireAll();
        UmsSubscriptionLedger.Record record;
        synchronized (STATE_LOCK) {
            long now = System.currentTimeMillis();
            ServiceState state = activeInstance(serviceId, instanceId);
            if (state == null) {
                for (ServiceState candidate : STATES.values()) {
                    if (candidate.slot.serviceId.equals(serviceId) && deliverable(candidate, now)) {
                        return rejected("STALE_INSTANCE");
                    }
                }
                return rejected("INACTIVE");
            }
            if (!deliverable(state, now)) return rejected("INACTIVE");
            record = SUBSCRIPTIONS.subscribe(session, subscriber, serviceId, instanceId,
                    channelId, nonce, now, SUBSCRIPTION_LEASE_MS);
        }
        if (record == null) return rejected("INVALID");
        persistSubscriptions(getContext(), false);
        Bundle result = new Bundle();
        result.putBoolean("result", true);
        result.putString("status", "ACTIVE");
        result.putString("token", record.token);
        result.putLong("leaseMs", SUBSCRIPTION_LEASE_MS);
        Log.i(TAG, "subscription registered sid=" + record.serviceId + " instance="
                + record.serviceInstanceId + " channel=" + record.channelId);
        return result;
    }

    private Bundle pollDelivery(Bundle extras) {
        String token = text(extras, "token");
        String session = text(extras, "session");
        if (token == null || session == null) return rejected(UmsSubscriptionLedger.UNKNOWN);
        expireAll();
        UmsSubscriptionLedger.Poll poll;
        String uiData;
        synchronized (STATE_LOCK) {
            String serviceId = SUBSCRIPTIONS.serviceIdOf(token, session);
            ServiceState state = activeInstance(serviceId, SUBSCRIPTIONS.instanceIdOf(token, session));
            if (state == null) {
                poll = new UmsSubscriptionLedger.Poll(UmsSubscriptionLedger.UNKNOWN, null, 0L);
                uiData = null;
            } else {
                long now = System.currentTimeMillis();
                boolean active = deliverable(state, now);
                poll = SUBSCRIPTIONS.poll(token, session, active, serviceId, state.instanceId(),
                        state.generation, state.digest, now, SUBSCRIPTION_LEASE_MS);
                uiData = active ? state.uiData : null;
            }
        }
        persistSubscriptions(getContext(), false);
        Bundle result = new Bundle();
        result.putBoolean("result", true);
        result.putString("status", poll.status);
        result.putString("token", token);
        result.putLong("retryAfterMs", poll.retryAfterMs);
        if (poll.record != null) {
            result.putString("serviceId", poll.record.serviceId);
            result.putString("serviceInstanceId", poll.record.serviceInstanceId);
            result.putLong("generation", poll.record.generation);
            result.putString("digest", poll.record.expectedDigest == null
                    ? "" : poll.record.expectedDigest);
            result.putInt("attempts", poll.record.attempts);
        }
        if (UmsSubscriptionLedger.DELIVERY.equals(poll.status)) {
            if (uiData == null) return rejected("INACTIVE");
            result.putString("uiData", uiData);
        }
        return result;
    }

    private Bundle deliveryResult(Bundle extras) {
        String token = text(extras, "token");
        String session = text(extras, "session");
        String digest = text(extras, "digest");
        if (token == null || session == null || digest == null || extras == null) {
            return rejected(UmsSubscriptionLedger.UNKNOWN);
        }
        long generation = extras.getLong("generation", Long.MIN_VALUE);
        int resultCode = extras.getInt("result", -1);
        boolean ackCapable = extras.getBoolean("ackCapable", false);
        long now = System.currentTimeMillis();
        expireAll();
        String status = SUBSCRIPTIONS.deliveryResult(token, session, generation, digest,
                resultCode, ackCapable, now, SUBSCRIPTION_LEASE_MS);
        persistSubscriptions(getContext(), false);
        Bundle result = new Bundle();
        result.putBoolean("result", true);
        result.putString("status", status);
        return result;
    }

    private Bundle acknowledgeDelivery(Bundle extras) {
        String token = text(extras, "token");
        String session = text(extras, "session");
        String digest = text(extras, "digest");
        if (token == null || session == null || digest == null || extras == null) {
            return rejected(UmsSubscriptionLedger.UNKNOWN);
        }
        long generation = extras.getLong("generation", Long.MIN_VALUE);
        long now = System.currentTimeMillis();
        expireAll();
        String status = SUBSCRIPTIONS.acknowledge(token, session, generation, digest,
                now, SUBSCRIPTION_LEASE_MS);
        persistSubscriptions(getContext(), false);
        Bundle result = new Bundle();
        result.putBoolean("result", true);
        result.putString("status", status);
        return result;
    }

    private Bundle reconnectChannels(Bundle extras) {
        String session = text(extras, "session");
        if (session == null) return rejected("INVALID");
        String token = extras == null ? null : extras.getString("token");
        long now = System.currentTimeMillis();
        expireAll();
        int changed = SUBSCRIPTIONS.reconnect(session,
                token == null || token.trim().isEmpty() ? null : token, now, SUBSCRIPTION_LEASE_MS);
        persistSubscriptions(getContext(), false);
        Bundle result = new Bundle();
        result.putBoolean("result", true);
        result.putInt("count", changed);
        return result;
    }

    private Bundle unsubscribeChannel(Bundle extras) {
        String token = text(extras, "token");
        String session = text(extras, "session");
        if (token == null || session == null) return rejected(UmsSubscriptionLedger.UNKNOWN);
        boolean removed = SUBSCRIPTIONS.unsubscribe(token, session);
        persistSubscriptions(getContext(), false);
        Bundle result = new Bundle();
        result.putBoolean("result", true);
        result.putBoolean("removed", removed);
        return result;
    }

    /** 返回脱敏后的订阅快照，供调试与回归脚本核对 UMS 侧状态。 */
    private Bundle listSubscriptions() {
        long now = System.currentTimeMillis();
        expireAll();
        int expired = SUBSCRIPTIONS.pruneExpired(now);
        if (expired > 0) persistSubscriptions(getContext(), false);
        JSONArray array = new JSONArray();
        try {
            for (UmsSubscriptionLedger.Record record : SUBSCRIPTIONS.snapshot()) {
                JSONObject item = new JSONObject();
                item.put("token", record.token);
                item.put("session", record.session);
                item.put("subscriber", record.subscriber);
                item.put("serviceId", record.serviceId);
                item.put("serviceInstanceId", record.serviceInstanceId);
                item.put("channelId", record.channelId);
                item.put("generation", record.generation);
                item.put("digest", record.expectedDigest == null ? "" : record.expectedDigest);
                item.put("attempts", record.attempts);
                item.put("confirmed", record.confirmed);
                item.put("nextAttemptAt", record.nextAttemptAt);
                item.put("leaseUntil", record.leaseUntil);
                item.put("ackedAt", record.ackedAt);
                array.put(item);
            }
        } catch (Throwable t) {
            Log.w(TAG, "subscription list failed", t);
        }
        Bundle result = new Bundle();
        result.putBoolean("result", true);
        result.putString("subscriptions", array.toString());
        result.putLong("revision", SUBSCRIPTIONS.revision());
        return result;
    }

    private static String fluidSwitchResult(Bundle extras) {
        JSONArray array = new JSONArray();
        if (extras != null) {
            Object raw = extras.get("serviceIds");
            if (raw instanceof Iterable<?>) {
                for (Object value : (Iterable<?>) raw) {
                    if (value == null) {
                        continue;
                    }
                    try {
                        JSONObject item = new JSONObject();
                        item.put("serviceId", String.valueOf(value));
                        item.put("serviceSwitch", SeedlingBusinesses.forService(String.valueOf(value)) != null ? 1 : 0);
                        array.put(item);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return array.toString();
    }

    private synchronized Bundle installUpkOverride(String arg) {
        Bundle result = new Bundle();
        try {
            JSONObject input = new JSONObject(arg == null ? "" : arg);
            ServiceState state = requestedState(input.opt("serviceId"), 0);
            if (state == null) throw new IllegalArgumentException("unknown service");
            String encoded = input.optString("data", "");
            if (encoded.isEmpty()) {
                throw new IllegalArgumentException("missing data");
            }
            long version;
            synchronized (STATE_LOCK) {
                version = input.optLong("version", state.nextOverrideVersion());
            }
            if (version <= 0 || version > Integer.MAX_VALUE || version == state.defaultVersion()
                    || encoded.length() > 700000) throw new IllegalArgumentException("invalid version or size");
            byte[] bytes = Base64.decode(encoded, Base64.DEFAULT);
            validateUpk(bytes);
            Context context = getContext();
            if (context == null) {
                throw new IllegalStateException("no context");
            }
            File directory = new File(context.getFilesDir(), "virtual_ums");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new IllegalStateException("mkdir failed");
            }
            File target = new File(directory, state.overrideFile);
            File temporary = new File(directory, state.overrideFile + ".tmp");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
            }
            if (target.exists() && !target.delete()) {
                throw new IllegalStateException("replace failed");
            }
            if (!temporary.renameTo(target)) {
                throw new IllegalStateException("rename failed");
            }
            synchronized (STATE_LOCK) {
                state.overrideVersion = version;
            }
            context.getSharedPreferences(UPK_OVERRIDE_PREFS, Context.MODE_PRIVATE)
                    .edit().putLong(state.versionKey, version).commit();
            result.putBoolean("result", true);
            result.putLong("version", version);
            result.putInt("bytes", bytes.length);
            result.putString("hash", hashOf(target));
            notifyDecision(getContext());
            Log.i(TAG, "upk override installed version=" + version
                    + " bytes=" + bytes.length);
        } catch (Throwable t) {
            result.putBoolean("result", false);
            result.putString("error", String.valueOf(t));
            Log.w(TAG, "upk override failed", t);
        }
        return result;
    }

    private static void validateUpk(byte[] bytes) throws Exception {
        boolean hasPage = false;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            long total = 0L;
            int entries = 0;
            byte[] buf = new byte[8192];
            java.util.Set<String> names = new java.util.HashSet<>();
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (name.startsWith("/") || name.contains("..") || name.contains("\\")
                        || name.contains(":") || !names.add(name) || ++entries > 512)
                    throw new IllegalArgumentException("invalid UPK entry");
                int n;
                while ((n = zip.read(buf)) > 0) {
                    if ((total += n) > 8388608) throw new IllegalArgumentException("UPK too large");
                }
                if (name.startsWith("pages/") && name.endsWith(".json")) {
                    hasPage = !entry.isDirectory() && entry.getSize() > 0;
                }
            }
        }
        if (!hasPage) {
            throw new IllegalArgumentException("upk has no pages/*.json");
        }
    }

    private synchronized Bundle clearUpkOverride(ServiceState state) {
        Bundle result = new Bundle();
        try {
            Context context = getContext();
            if (context != null) {
                File directory = new File(context.getFilesDir(), "virtual_ums");
                File target = new File(directory, state.overrideFile);
                if (target.exists() && !target.delete()) {
                    throw new IllegalStateException("delete failed");
                }
                context.getSharedPreferences(UPK_OVERRIDE_PREFS, Context.MODE_PRIVATE)
                        .edit().remove(state.versionKey).commit();
            }
            synchronized (STATE_LOCK) {
                state.overrideVersion = 0L;
            }
            notifyDecision(getContext());
            result.putBoolean("result", true);
            Log.i(TAG, "upk override cleared");
        } catch (Throwable t) {
            result.putBoolean("result", false);
            result.putString("error", String.valueOf(t));
        }
        return result;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Log.i(TAG, "openFile " + uri + " mode=" + mode);
        if (!permitted(false) || !nativeEnabled() || uri == null || !"r".equals(mode)
                || !AUTHORITY_STATS.equals(uri.getAuthority()) || uri.getPathSegments().size() < 2
                || !"upkfile".equals(uri.getPathSegments().get(0))) {
            throw new FileNotFoundException(String.valueOf(uri));
        }
        ServiceState state;
        try {
            synchronized (this) {
                UmsBusiness.Upk template;
                synchronized (STATE_LOCK) {
                    state = templateState(uri);
                    if (state == null) throw new FileNotFoundException(String.valueOf(uri));
                    template = state.business.upk(state.variant);
                }
                return ParcelFileDescriptor.open(ensureUpk(state, template), ParcelFileDescriptor.MODE_READ_ONLY);
            }
        } catch (Throwable t) {
            FileNotFoundException failure = new FileNotFoundException(String.valueOf(t));
            failure.initCause(t);
            throw failure;
        }
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
