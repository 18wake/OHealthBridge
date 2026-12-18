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
import android.os.ParcelFileDescriptor;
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
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 虚拟 UMS Provider：只提供已经验证过的高德导航模板决策和 UPK 文件。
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

    private static final String NAV_SERVICE_ID = "536879184";
    private static final long NAV_VERSION = 1000004L;
    static final long TRANSIT_VERSION = 1000010L;
    private static final String NAV_ACTION = "pantanal.intent.prompt.NAVIGATION_PROMPT_V6";
    private static final String NAV_DOMAIN = "navigation";
    private static final String NAV_UPK_ASSET = "miums/upk/536879184_standard_custom.upk";
    private static final String NAV_UPK_FILE = "536879184_standard_custom.upk";
    private static final String TRANSIT_UPK_ASSET = "miums/upk/536879184_transit_lite.upk";
    private static final String TRANSIT_UPK_FILE = "536879184_transit_lite.upk";
    private static final String UPK_OVERRIDE_PREFS = "virtual_ums_upk_override";
    private static final String UPK_OVERRIDE_FILE = "536879184_override.upk";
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

    private static volatile long sUpkVersion = NAV_VERSION;
    private static volatile boolean sTransitMode;
    private static final java.util.Map<String, String> UPK_HASHES = new java.util.HashMap<>();
    private static final Object STATE_LOCK = new Object();
    private static boolean sActive;
    private static String sUiData;
    private static long sGeneration;
    private static long sDecisionTime;
    private static long sDeadline;
    private static String sDigest;
    private static final UmsSubscriptionLedger SUBSCRIPTIONS = new UmsSubscriptionLedger();
    private static final Object SUBSCRIPTION_PERSIST_LOCK = new Object();
    private static long sPersistedSubscriptionRevision = -1L;
    private static final android.os.Handler TIMER = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable EXPIRE = new Runnable() {
        @Override public void run() { expire(); }
    };
    private static Context sContext;

    private static void expire() {
        synchronized (STATE_LOCK) {
            if (sContext == null || !sActive) return;
            long delay = sDeadline - System.currentTimeMillis();
            TIMER.removeCallbacks(EXPIRE);
            if (delay > 0 && delay <= 125000L) {
                TIMER.postDelayed(EXPIRE, delay);
                return;
            }
            resetState(sContext);
        }
        notifyDecision(sContext);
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
            ComponentName component = new ComponentName(context, VirtualUmsProvider.class);
            int state = enabled ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            context.getPackageManager().setComponentEnabledSetting(component, state,
                    PackageManager.DONT_KILL_APP);
            if (!enabled) {
                resetState(context);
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
        SharedPreferences prefs = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE);
        return prefs.getBoolean("enabled", true) && prefs.getBoolean(NATIVE_KEY, false);
    }

    private boolean isDecisionAuthority(Uri uri) {
        return uri != null && (AUTHORITY_DECISION.equals(uri.getAuthority())
                || AUTHORITY_SCENE.equals(uri.getAuthority()));
    }

    @Override
    public boolean onCreate() {
        sContext = getContext();
        loadState();
        loadSubscriptions(sContext);
        expire();
        Log.i(TAG, "provider created");
        return true;
    }

    private void loadState() {
        Context context = getContext();
        if (context == null) {
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
        sUpkVersion = context.getSharedPreferences(UPK_OVERRIDE_PREFS,
                Context.MODE_PRIVATE).getLong("version", NAV_VERSION);
        synchronized (STATE_LOCK) {
            sActive = prefs.getBoolean("active", false);
            sUiData = prefs.getString("uiData", null);
            sTransitMode = isTransitUi(sUiData);
            sGeneration = prefs.getLong("generation", 0L);
            sDecisionTime = prefs.getLong("decisionTime", 0L);
            sDeadline = prefs.getLong("deadline", 0L);
            sDigest = sUiData == null ? null : UmsSubscriptionLedger.digest(sUiData);
        }
        Log.i(TAG, "state restored active=" + sActive + " generation=" + sGeneration);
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
        boolean inactive;
        synchronized (STATE_LOCK) {
            inactive = !sActive;
        }
        if (inactive) changed += SUBSCRIPTIONS.closeService(NAV_SERVICE_ID, null);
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

    private static void persistState(Context context, boolean active, String uiData,
                                     long generation, long decisionTime) {
        if (context == null) {
            return;
        }
        context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).edit()
                .clear().putBoolean("active", active).putString("uiData", uiData)
                .putLong("generation", generation).putLong("decisionTime", decisionTime).putLong("deadline", sDeadline)
                .commit();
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
            expire();
            return navigationDecision();
        }
        if (AUTHORITY_STATS.equals(authority)) {
            return statisticsQuery(uri);
        }
        return null;
    }

    private Cursor navigationDecision() {
        MatrixCursor cursor = new MatrixCursor(DECISION_COLUMNS);
        final boolean active;
        final String uiData;
        final long generation;
        final long decisionTime;
        synchronized (STATE_LOCK) {
            active = sActive;
            uiData = sUiData;
            generation = sGeneration;
            decisionTime = sDecisionTime;
        }
        if (!active || uiData == null || uiData.isEmpty()) {
            Log.i(TAG, "decision empty, no active snapshot");
            return cursor;
        }
        Object[] row = new Object[DECISION_COLUMNS.length];
        for (int i = 0; i < DECISION_COLUMNS.length; i++) {
            row[i] = decisionValue(DECISION_COLUMNS[i], decisionTime);
        }
        cursor.addRow(row);
        Log.i(TAG, "decision sid=" + NAV_SERVICE_ID + " version=" + effectiveVersion()
                + " cols=" + DECISION_COLUMNS.length + " generation=" + generation);
        return cursor;
    }

    private static void resetState(Context context) {
        SUBSCRIPTIONS.closeService(NAV_SERVICE_ID, null);
        synchronized (STATE_LOCK) {
            sActive = false;
            sUiData = null;
            sDigest = null;
            sTransitMode = false;
            sDecisionTime = sDeadline = 0L;
            TIMER.removeCallbacks(EXPIRE);
            sGeneration++;
            persistState(context, false, null, sGeneration, 0L);
        }
        persistSubscriptions(context, false);
    }

    private Bundle applyState(String json) {
        try {
            if (json == null || json.length() > 160000) throw new IllegalArgumentException();
            JSONObject state = new JSONObject(json);
            if (!state.optBoolean("active", true)) return clearState();
            String uiData = state.getString("uiData");
            JSONObject root = new JSONObject(uiData);
            JSONObject ui = root.getJSONObject("ui_data");
            JSONObject options = root.getJSONObject("options");
            if (ui.optString("primaryInfo", "").trim().isEmpty()
                    || !"pages/index".equals(options.optString("pageId"))
                    || !"com.autonavi.minimap".equals(options.optString("dataSourcePkgName", "com.autonavi.minimap"))) {
                throw new IllegalArgumentException();
            }
            long now = System.currentTimeMillis();
            boolean transit = ui.optInt("mode", 0) == 103;
            long ttl = ui.optBoolean("ended") ? 3000L : 120000L;
            long deadline = Math.min(now + ttl, state.optLong("deadline", now + ttl));
            if (deadline <= now) throw new IllegalArgumentException();
            String digest = UmsSubscriptionLedger.digest(uiData);
            boolean transition;
            boolean engineChanged;
            boolean restart;
            synchronized (STATE_LOCK) {
                transition = !sActive || now >= sDeadline;
                engineChanged = sTransitMode != transit;
                restart = transition || engineChanged;
                if (restart) SUBSCRIPTIONS.closeService(NAV_SERVICE_ID, null);
                if (restart) sDecisionTime = now;
                if (restart || !uiData.equals(sUiData)) sGeneration++;
                sActive = true;
                sUiData = uiData;
                sDigest = digest;
                sTransitMode = transit;
                sDeadline = deadline;
                persistState(getContext(), true, sUiData, sGeneration, sDecisionTime);
            }
            persistSubscriptions(getContext(), false);
            expire();
            if (restart) notifyDecision(getContext());
            return stateBundle();
        } catch (Exception | StackOverflowError ignored) {
            Bundle rejected = new Bundle();
            rejected.putBoolean("result", false);
            return rejected;
        }
    }

    private Bundle clearState() {
        boolean changed;
        synchronized (STATE_LOCK) {
            changed = sActive;
            if (changed) resetState(getContext());
        }
        if (changed) notifyDecision(getContext());
        return stateBundle();
    }

    private Bundle stateBundle() {
        Bundle out = new Bundle();
        synchronized (STATE_LOCK) {
            out.putBoolean("active", sActive);
            out.putString("uiData", sUiData);
            out.putLong("generation", sGeneration);
            out.putLong("decisionTime", sDecisionTime);
            out.putLong("deadline", sDeadline);
            out.putString("instance", sActive ? "nav-" + sDecisionTime : "");
            out.putLong("instanceTime", sActive ? sDecisionTime : 0L);
            out.putString("digest", sDigest == null ? "" : sDigest);
        }
        out.putBoolean("result", true);
        return out;
    }

    /** 字段和值与交接包中已跑通手表导航的 44 列决策一致。 */
    private static Object decisionValue(String column, long now) {
        switch (column) {
            case "serviceId":
                return NAV_SERVICE_ID;
            case "serviceInstanceId":
            case "instanceId":
                return "nav-" + now;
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
            case "isSupportMultiInstance":
            case "isParamsSendToSeedling":
                return 0;
            case "size":
                return 9;
            case "score":
                return "10.1";
            case "support_entry":
                return 2048;
            case "timestamp":
            case "createTime":
            case "storeTime":
                return now;
            case "expireTime":
                return 0L;
            case "hostPackage":
                return HEALTH_PACKAGE;
            case "versionCode":
                return (int) effectiveVersion();
            case "subDomain":
            case "domain":
                return NAV_DOMAIN;
            case "action":
                return NAV_ACTION;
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
        if ("upk".equals(first) && segments.size() > 1
                && NAV_SERVICE_ID.equals(segments.get(1))) {
            try {
                File upk = ensureNavigationUpk();
                String hash = hashOf(upk);
                long version = effectiveVersion();
                Uri fileUri = new Uri.Builder().scheme("content")
                        .authority(AUTHORITY_STATS).appendPath("upkfile")
                        .appendPath(NAV_SERVICE_ID).build();
                try {
                    getContext().grantUriPermission(HEALTH_PACKAGE, fileUri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignored) {
                }
                MatrixCursor cursor = new MatrixCursor(new String[]{"uri", "version", "hash"});
                cursor.addRow(new Object[]{fileUri.toString(), version, hash});
                Log.i(TAG, "upk row sid=" + NAV_SERVICE_ID + " version=" + version
                        + " bytes=" + upk.length() + " hash=" + hash);
                return cursor;
            } catch (Throwable t) {
                Log.w(TAG, "upk query failed", t);
                return null;
            }
        }
        return null;
    }

    private synchronized File ensureNavigationUpk() throws Exception {
        Context context = getContext();
        if (context == null) {
            throw new IllegalStateException("no context");
        }
        File directory = new File(context.getFilesDir(), "virtual_ums");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("mkdir failed");
        }
        File override = new File(directory, UPK_OVERRIDE_FILE);
        if (override.isFile() && override.length() > 0) {
            return override;
        }
        boolean transit = sTransitMode;
        String fileName = transit ? TRANSIT_UPK_FILE : NAV_UPK_FILE;
        String asset = transit ? TRANSIT_UPK_ASSET : NAV_UPK_ASSET;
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

    private static long effectiveVersion() {
        return sUpkVersion != NAV_VERSION ? sUpkVersion
                : sTransitMode ? TRANSIT_VERSION : NAV_VERSION;
    }

    private static boolean isTransitUi(String uiData) {
        try {
            return new JSONObject(uiData).getJSONObject("ui_data").optInt("mode", 0) == 103;
        } catch (Exception ignored) {
            return false;
        }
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

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!permitted(false) || !nativeEnabled()) {
            return null;
        }
        if ("miumsGetState".equals(method)) {
            synchronized (STATE_LOCK) {
                if (sActive && sDeadline <= System.currentTimeMillis()) expire();
            }
            return stateBundle();
        }
        Bundle result = new Bundle();
        if ("miumsSetState".equals(method)) return applyState(arg);
        if ("miumsClear".equals(method)) return clearState();
        if ("miumsRefresh".equals(method)) {
            if (sActive) notifyDecision(getContext());
            return stateBundle();
        }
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
            return clearUpkOverride();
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

    private static final class NavigationTarget {
        final boolean active;
        final String instanceId;
        final long generation;
        final String digest;
        final String uiData;

        NavigationTarget(boolean active, String instanceId, long generation, String digest,
                         String uiData) {
            this.active = active;
            this.instanceId = instanceId;
            this.generation = generation;
            this.digest = digest;
            this.uiData = uiData;
        }
    }

    /** 订阅接口只暴露通用参数；目前唯一注册的业务是导航。 */
    private static NavigationTarget navigationTarget(long now) {
        synchronized (STATE_LOCK) {
            boolean active = sActive && sDeadline > now && sDigest != null;
            return new NavigationTarget(active, active ? "nav-" + sDecisionTime : "",
                    active ? sGeneration : -1L, active ? sDigest : "", active ? sUiData : null);
        }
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
        if (!NAV_SERVICE_ID.equals(serviceId)) return rejected("UNSUPPORTED_SERVICE");
        long now = System.currentTimeMillis();
        expire();
        NavigationTarget target = navigationTarget(now);
        if (!target.active || !target.instanceId.equals(instanceId)) {
            return rejected(target.active ? "STALE_INSTANCE" : "INACTIVE");
        }
        UmsSubscriptionLedger.Record record = SUBSCRIPTIONS.subscribe(session, subscriber,
                serviceId, instanceId, channelId, nonce, now, SUBSCRIPTION_LEASE_MS);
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
        long now = System.currentTimeMillis();
        expire();
        NavigationTarget target = navigationTarget(now);
        UmsSubscriptionLedger.Poll poll = SUBSCRIPTIONS.poll(token, session, target.active,
                NAV_SERVICE_ID, target.instanceId, target.generation, target.digest,
                now, SUBSCRIPTION_LEASE_MS);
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
            if (!target.active || target.uiData == null) return rejected("INACTIVE");
            result.putString("uiData", target.uiData);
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
        expire();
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
        expire();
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
        expire();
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
        expire();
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
                        item.put("serviceSwitch", NAV_SERVICE_ID.equals(String.valueOf(value)) ? 1 : 0);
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
            String encoded = input.optString("data", "");
            if (encoded.isEmpty()) {
                throw new IllegalArgumentException("missing data");
            }
            long version = input.optLong("version", sUpkVersion + 1L);
            if (version <= 0 || version > Integer.MAX_VALUE || version == NAV_VERSION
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
            File target = new File(directory, UPK_OVERRIDE_FILE);
            File temporary = new File(directory, UPK_OVERRIDE_FILE + ".tmp");
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(bytes);
            }
            if (target.exists() && !target.delete()) {
                throw new IllegalStateException("replace failed");
            }
            if (!temporary.renameTo(target)) {
                throw new IllegalStateException("rename failed");
            }
            sUpkVersion = version;
            context.getSharedPreferences(UPK_OVERRIDE_PREFS, Context.MODE_PRIVATE)
                    .edit().putLong("version", version).commit();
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
                if ("pages/index.json".equals(entry.getName())) {
                    hasPage = !entry.isDirectory() && entry.getSize() > 0;
                }
            }
        }
        if (!hasPage) {
            throw new IllegalArgumentException("upk has no pages/index.json");
        }
    }

    private synchronized Bundle clearUpkOverride() {
        Bundle result = new Bundle();
        try {
            Context context = getContext();
            if (context != null) {
                File directory = new File(context.getFilesDir(), "virtual_ums");
                File target = new File(directory, UPK_OVERRIDE_FILE);
                if (target.exists() && !target.delete()) {
                    throw new IllegalStateException("delete failed");
                }
                context.getSharedPreferences(UPK_OVERRIDE_PREFS, Context.MODE_PRIVATE)
                        .edit().remove("version").commit();
            }
            sUpkVersion = NAV_VERSION;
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
                || !AUTHORITY_STATS.equals(uri.getAuthority()) || uri.getPathSegments().size() != 2
                || !"upkfile".equals(uri.getPathSegments().get(0))
                || !NAV_SERVICE_ID.equals(uri.getPathSegments().get(1))) {
            throw new FileNotFoundException(String.valueOf(uri));
        }
        try {
            return ParcelFileDescriptor.open(ensureNavigationUpk(),
                    ParcelFileDescriptor.MODE_READ_ONLY);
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
