package dev.ohealth.bridge.miums;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicLong;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.fluid.FluidMethods;
import dev.ohealth.bridge.fluid.OHealthCompat;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;

/**
 * 健康进程内的 Seedling 通道执行端。
 *
 * <p>权威订阅账本在虚拟 UMS Provider：登记、代次、确认和重试都由 UMS 决定。
 * 这里只保存实时通道 owner，按 UMS 返回的投递计划调用健康自己的数据通道，
 * 并把原生接收确认、销毁和重连回报给 UMS。Provider 暂时不可达时，才使用
 * 本地快照对已经登记过的通道做有限降级投递；恢复后重新以 UMS 账本为准。</p>
 */
public final class NativeSeedlingClient {
    private static final String TAG = "OHealthBridge.NativeSeedling";
    private static final Uri STATE_URI =
            Uri.parse("content://com.oplus.pantanal.ums.statictis");
    private static final Uri HEALTH_CHANNEL =
            Uri.parse("content://com.oplus.card.server.health.provider");
    private static final String CLIENT_NAME = "seedling_client_health";
    private static final String CLEANUP_PREFS = "miums_card_cleanup";
    private static final String KEY_LIVE_WATCH_CARDS = "live_watch_cards";
    private static final Object WATCH_CARD_LEDGER_LOCK = new Object();
    private static volatile boolean sOrphanSweepDone = false;
    private static final String SUBSCRIBER = "com.heytap.health";
    private static final long HOT_PROVIDER_SYNC_INTERVAL_MS = 6_000L;
    private static final String SERVER = "provider";
    private static final String LOCAL = "local";

    // 一个卡位一个执行端，静态登记完成后只读。工作线程、宿主会话及令牌回报队列共用。
    private static final Map<ServiceSlot, NativeSeedlingClient> CLIENTS = new LinkedHashMap<>();
    static {
        for (ServiceSlot slot : SeedlingBusinesses.slots()) CLIENTS.put(slot, new NativeSeedlingClient(slot));
    }
    /** 销毁时若 Provider 不可达，保留令牌等待恢复后补报撤销。 */
    private static final List<String> PENDING_UNSUBSCRIBE = new ArrayList<>();
    /** 接收确认可能在健康原生回调线程触发，只入队，由工作线程向 UMS 回报。 */
    private static final List<AckReport> PENDING_ACK = new ArrayList<>();
    /** Provider 不可达时仍需由健康进程自己撤掉的旧高德卡；跨端点生命周期。 */
    private static final NativeCleanupQueue NATIVE_CLEANUP = new NativeCleanupQueue();
    private static final AtomicLong NONCE = new AtomicLong();
    private static final Object SESSION_LOCK = new Object();
    private static volatile String sSessionId;
    private static volatile android.content.ContentProviderClient sKeepAliveProviderClient;
    private static volatile boolean sKeepAliveBound;
    private static volatile long sBindCooldownUntil;
    private static volatile int sBindFailCount;
    private static volatile long sProviderCooldownUntil;
    private static volatile int sReconnectAttempt;
    private static final java.util.concurrent.atomic.AtomicBoolean sKeepAliveReconnectQueued =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final long[] BIND_BACKOFF_MS = {60_000L, 300_000L, 1_800_000L};
    private static final long[] RECONNECT_BACKOFF_MS = {5_000L, 30_000L, 120_000L};
    private static final long PROVIDER_BACKOFF_MS = 30_000L;
    private static final android.content.ServiceConnection KEEP_ALIVE_CONN =
            new android.content.ServiceConnection() {
                @Override
                public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {
                    sKeepAliveBound = true;
                    sBindFailCount = 0;
                    sBindCooldownUntil = 0L;
                    sReconnectAttempt = 0;
                    log("provider keep-alive service connected");
                }

                @Override
                public void onServiceDisconnected(android.content.ComponentName name) {
                    sKeepAliveBound = false;
                    sKeepAliveProviderClient = null;
                    scheduleKeepAliveReconnect();
                }

                @Override
                public void onBindingDied(android.content.ComponentName name) {
                    sKeepAliveBound = false;
                    sKeepAliveProviderClient = null;
                    scheduleKeepAliveReconnect();
                }

                @Override
                public void onNullBinding(android.content.ComponentName name) {
                    sKeepAliveBound = false;
                }
            };

    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(
            new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "MiUMS-navigation");
                    t.setDaemon(true);
                    return t;
                }
            });
    private static final Object SCHEDULE_LOCK = new Object();
    private static ScheduledFuture<?> queued;
    private static long queuedAt;
    private static volatile ClassLoader sAppCl;
    private static volatile boolean sInstalled, channelHook, ackHook;
    private static volatile long lastProviderFailureLog;
    private static volatile long lastNativeRemovalFailureLog;
    private static boolean connected;

    private final ServiceSlot slot;
    /** 实时通道只在本进程有效，owner 不跨进程，也不写入持久化。 */
    private final Map<String, Endpoint> live = new LinkedHashMap<>();
    private String fingerprint;
    private volatile Snapshot local;
    private long lastSave;
    private long lastPrefsSave;
    private long lastProviderSyncAt;
    private long lastLocalHotUpdateAt;
    private volatile boolean pendingWrite, hotProviderSyncPending, pendingClear;
    private final java.util.concurrent.atomic.AtomicBoolean fastInjectQueued =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    // 同一 Provider 的某个请求失败，不代表其他卡位也丢失了确认或需要重投。
    private volatile boolean providerDown;
    private volatile boolean umsReconnectNeeded;
    private volatile boolean rebindEndpointsToActive;
    private int pendingStaleCleanupCardId = -1;
    private long lastRefresh;
    private final NativePublishPolicy.TransitRefresh transitRefresh = new NativePublishPolicy.TransitRefresh();
    private android.os.IBinder hostToken;
    private String notificationKey;
    private String navSessionId = "";
    private static final java.util.concurrent.atomic.AtomicBoolean sTransportHelloSent =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private NativeSeedlingClient(ServiceSlot slot) {
        this.slot = slot;
    }

    /** 记录源地图进程的导航会话 ID，供健康重启后 {@code :ums} 审查是否为同一次导航。 */
    public synchronized void setNavSessionId(String id) {
        this.navSessionId = id == null ? "" : id.trim();
    }

    /** 绑定源业务进程的匿名 Binder 令牌，供独立 UMS 进程通过 linkToDeath 监听进程存活。 */
    public synchronized void bindHostToken(android.os.IBinder token) {
        this.hostToken = token;
        if (token != null) {
            this.notificationKey = null;
        }
    }

    /** 绑定关联的系统通知 key，供独立 UMS 进程在重启对账与低频巡检时清理失效卡并自动续期。 */
    public synchronized void setNotificationKey(String key) {
        String normalized = (key == null || key.trim().isEmpty()) ? null : key.trim();
        this.notificationKey = normalized;
        if (normalized != null) {
            this.hostToken = null;
        }
    }

    /** 将当前系统通知栏活跃 key 集合同步给独立 UMS 进程，自动清理缺失槽位并可按需静默续期。 */
    public static void reconcileActiveNotifications(java.util.Collection<String> activeKeys, boolean renew) {
        if (activeKeys == null) return;
        Bundle extras = new Bundle();
        extras.putStringArrayList("activeKeys", new ArrayList<String>(activeKeys));
        extras.putBoolean("renew", renew);
        Bundle result = call("miumsReconcileNotifications", null, extras);
        if (result == null || !result.getBoolean("result", false)) return;
        ArrayList<String> clearedSlots = result.getStringArrayList("clearedSlots");
        if (clearedSlots == null || clearedSlots.isEmpty()) return;
        for (NativeSeedlingClient client : CLIENTS.values()) {
            if (!clearedSlots.contains(client.slot.storageId)) continue;
            synchronized (client) {
                client.pendingWrite = false;
                client.fingerprint = null;
                client.notificationKey = null;
                client.remember(null);
            }
            client.log("cleared by notification reconcile");
        }
    }

    /** 提取 UIData options.dataSourcePkgName 供通用孤儿卡账本使用。 */
    private static String extractDataSourcePkg(String uiData) {
        if (uiData == null || uiData.isEmpty()) return "";
        try {
            JSONObject root = new JSONObject(uiData);
            JSONObject options = root.optJSONObject("options");
            if (options == null) return "";
            String pkg = options.optString("dataSourcePkgName", "");
            return pkg == null ? "" : pkg.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 记录当前进程已在手表侧激活的卡片 (pkg, cardId)，强杀重启后据此自动清理孤儿卡。 */
    public static void recordActiveWatchCard(String pkg, int cardId) {
        if (pkg == null) return;
        String cleanPkg = pkg.trim();
        if (cleanPkg.isEmpty() || cardId < 0) return;
        Context context = currentApplication();
        if (context == null) return;
        String prefix = cleanPkg + "|" + cardId + "|";
        String entry = prefix + sessionId();
        synchronized (WATCH_CARD_LEDGER_LOCK) {
            SharedPreferences prefs = context.getSharedPreferences(CLEANUP_PREFS, Context.MODE_PRIVATE);
            java.util.Set<String> stored = prefs.getStringSet(KEY_LIVE_WATCH_CARDS, null);
            java.util.Set<String> updated = new java.util.HashSet<String>();
            if (stored != null) {
                for (String existing : stored) {
                    if (existing != null && !existing.startsWith(prefix)) {
                        updated.add(existing);
                    }
                }
            }
            if (stored != null && stored.contains(entry) && updated.size() + 1 == stored.size()) {
                return;
            }
            updated.add(entry);
            prefs.edit().putStringSet(KEY_LIVE_WATCH_CARDS, updated).commit();
        }
    }

    /** 卡片正常销毁或撤销后，从通用孤儿卡账本中注销。 */
    public static void forgetActiveWatchCard(String pkg, int cardId) {
        if (pkg == null) return;
        String cleanPkg = pkg.trim();
        if (cleanPkg.isEmpty() || cardId < 0) return;
        Context context = currentApplication();
        if (context == null) return;
        String prefix = cleanPkg + "|" + cardId + "|";
        synchronized (WATCH_CARD_LEDGER_LOCK) {
            SharedPreferences prefs = context.getSharedPreferences(CLEANUP_PREFS, Context.MODE_PRIVATE);
            java.util.Set<String> stored = prefs.getStringSet(KEY_LIVE_WATCH_CARDS, null);
            if (stored == null || stored.isEmpty()) return;
            java.util.Set<String> updated = new java.util.HashSet<String>();
            boolean removed = false;
            for (String existing : stored) {
                if (existing != null && existing.startsWith(prefix)) {
                    removed = true;
                } else if (existing != null) {
                    updated.add(existing);
                }
            }
            if (removed) {
                prefs.edit().putStringSet(KEY_LIVE_WATCH_CARDS, updated).apply();
            }
        }
    }

    private static boolean hasLiveEndpointForWatchCard(String pkg, int cardId) {
        for (NativeSeedlingClient client : CLIENTS.values()) {
            for (Endpoint endpoint : client.endpoints()) {
                synchronized (endpoint) {
                    if (!endpoint.closed && pkg.equals(endpoint.dataSourcePkg)
                            && callbackCardId(endpoint.callbackId) == cardId) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 重启连表且原生通知转换器就绪后，统一向手表补发上一进程遗留的所有孤儿卡移除指令。 */
    private static void flushOrphanWatchCards(Context context, boolean online) {
        if (sOrphanSweepDone || !online || context == null || sAppCl == null) return;
        if (!watchNotificationReady(sAppCl)) return;
        String currentSession = sessionId();
        List<String> orphans = new ArrayList<String>();
        synchronized (WATCH_CARD_LEDGER_LOCK) {
            SharedPreferences prefs = context.getSharedPreferences(CLEANUP_PREFS, Context.MODE_PRIVATE);
            java.util.Set<String> stored = prefs.getStringSet(KEY_LIVE_WATCH_CARDS, null);
            if (stored == null || stored.isEmpty()) {
                sOrphanSweepDone = true;
                return;
            }
            for (String entry : stored) {
                if (entry == null) continue;
                int first = entry.indexOf('|');
                int second = entry.indexOf('|', first + 1);
                if (first <= 0 || second <= first + 1) {
                    orphans.add(entry);
                    continue;
                }
                String entrySession = entry.substring(second + 1);
                if (!currentSession.equals(entrySession)) {
                    orphans.add(entry);
                }
            }
        }
        if (orphans.isEmpty()) {
            sOrphanSweepDone = true;
            return;
        }
        int swept = 0;
        try {
            Object[] target = OHealthCompat.resolveDoRemove(sAppCl);
            if (target == null || !(target[1] instanceof Method)) {
                return;
            }
            Object instance = target[0];
            Method remove = (Method) target[1];
            remove.setAccessible(true);
            for (String entry : orphans) {
                int first = entry.indexOf('|');
                int second = entry.indexOf('|', first + 1);
                if (first <= 0 || second <= first + 1) continue;
                String pkg = entry.substring(0, first);
                int cardId;
                try {
                    cardId = Integer.parseInt(entry.substring(first + 1, second));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (hasLiveEndpointForWatchCard(pkg, cardId)) continue;
                Bundle bundle = new Bundle();
                bundle.putString("sbn_package", pkg);
                bundle.putInt("sbn_id", cardId);
                remove.invoke(instance, bundle);
                swept++;
            }
        } catch (Throwable t) {
            log("orphan watch card sweep unavailable " + t.getClass().getSimpleName());
            return;
        }
        synchronized (WATCH_CARD_LEDGER_LOCK) {
            SharedPreferences prefs = context.getSharedPreferences(CLEANUP_PREFS, Context.MODE_PRIVATE);
            java.util.Set<String> stored = prefs.getStringSet(KEY_LIVE_WATCH_CARDS, null);
            java.util.Set<String> updated = new java.util.HashSet<String>();
            if (stored != null) {
                for (String existing : stored) {
                    if (existing != null && !orphans.contains(existing)) {
                        updated.add(existing);
                    }
                }
            }
            prefs.edit().putStringSet(KEY_LIVE_WATCH_CARDS, updated).apply();
        }
        sOrphanSweepDone = true;
        if (swept > 0) {
            log("orphan watch cards swept count=" + swept);
        }
    }

    public static NativeSeedlingClient forSlot(String serviceId, int index) {
        return CLIENTS.get(SeedlingBusinesses.slot(serviceId, index));
    }

    public static boolean isReady() {
        return channelHook;
    }

    /** True while this slot still has a local write queued for the native pump. */
    public synchronized boolean hasPendingWrite() {
        return pendingWrite;
    }

    static int findSlotByCardId(String serviceId, int cardId) {
        if (serviceId == null || cardId < 0) return -1;
        for (NativeSeedlingClient client : CLIENTS.values()) {
            if (!client.slot.serviceId.equals(serviceId)) continue;
            for (Endpoint endpoint : client.endpoints()) {
                synchronized (endpoint) {
                    if (!endpoint.closed && callbackCardId(endpoint.callbackId) == cardId) {
                        return client.slot.index;
                    }
                }
            }
        }
        return -1;
    }

    public boolean hasActiveEndpoint() {
        for (Endpoint endpoint : endpoints()) {
            synchronized (endpoint) {
                if (!endpoint.closed) return true;
            }
        }
        return false;
    }

    private static final class Callback {
        final String id;
        final String serviceId;

        final SeedlingCardInfo card;

        Callback(String id, String serviceId, SeedlingCardInfo card) {
            this.id = id;
            this.serviceId = serviceId;
            this.card = card;
        }
    }

    private static final class Endpoint {
        final String serviceId;
        final String callbackId;
        final Object owner;
        final String nonce;
        String targetInstanceId;
        String token;
        String dataSourcePkg;
        boolean wasRegistered;
        boolean closed;
        long grantGeneration = Long.MIN_VALUE;
        String grantDigest;
        String grantSource;
        String localDigest;
        String localAckDigest;
        long localNextAttemptElapsed;
        int localAttempts;

        Endpoint(String serviceId, String callbackId, Object owner, String nonce, String targetInstanceId) {
            this.serviceId = serviceId;
            this.callbackId = callbackId;
            this.owner = owner;
            this.nonce = nonce;
            this.targetInstanceId = targetInstanceId;
        }
    }

    private static final class AckReport {
        final String token;
        final long generation;
        final String digest;

        AckReport(String token, long generation, String digest) {
            this.token = token;
            this.generation = generation;
            this.digest = digest;
        }
    }

    public static void install(ClassLoader appCl, XposedInterface xp) {
        if (sInstalled || appCl == null || xp == null) {
            return;
        }
        sInstalled = true;
        sAppCl = appCl;

        int installed = 0;
        try {
            Method method = FluidMethods.resolve(appCl, "channel", "pantanal.internal.datachannel.d",
                    "b", void.class, null, Class.forName("pantanal.app.bean.CardViewInfo", false, appCl),
                    JSONObject.class, null, String.class, boolean.class);
            xp.hook(method).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    try {
                        Object cvi = chain.getArg(1);
                        Callback callback = callback(cvi);
                        if (callback == null) return result;
                        Snapshot state = findSnapshot(callback.serviceId, callback.card);
                        if (state == null) return result;
                        CLIENTS.get(state.slot).channelReady(callback.id, cvi, state);
                        Diag.record("native_seedling", "channel_ready");
                    } catch (Throwable t) {
                        log("channel parse failed " + t);
                    }
                    return result;
                }
            });
            installed++;
        } catch (Throwable t) {
            log("channel hook unavailable " + t);
        }
        channelHook = installed > 0;
        log("channel hook=" + channelHook);
        WORKER.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                ensureProviderKeepAlive(currentApplication());
                pump();
            }
        }, 2, 2, TimeUnit.SECONDS);
        ensureProviderKeepAlive(currentApplication());
        installed += hookInitialData(appCl, xp);
        installed += hookReceiveAck(appCl, xp);
        log("initial-data hook installed=" + installed);
        Diag.record("native_seedling", "client_installed=" + installed);
    }

    /**
     * 标准版 Flutter/MAML 在创建视图的第一次 loadPage 就要求 pageId 和 ui_data，
     * 不会等待 Lite 使用的外置回调。宿主 SeedCardEngine 从 CardViewInfo.cardUiData
     * 构造 extraData.systemInitData；在原方法执行前填入当前快照，让标准引擎首次加载
     * 就能运行 pages/index.json。
     */
    private static int hookInitialData(ClassLoader appCl, final XposedInterface xp) {
        try {
            Method method = FluidMethods.resolve(appCl, "initial", "pantanal.app.seedling.r", "b",
                    Class.forName("com.oplus.seedling.sdk.seedling.SeedlingIntent", false, appCl));
            final Field cardViewInfoField = FluidMethods.uniqueField(method.getDeclaringClass(),
                    Class.forName("pantanal.app.bean.CardViewInfo", false, appCl), false);
            xp.hook(method).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    String innerUiData = null;
                    String pageId = "pages/index";
                    try {
                        Object cardInfo = cardViewInfoField.get(chain.getThisObject());
                        Callback callback = callback(cardInfo);
                        if (callback != null) {
                            Method setUiData = cardInfo.getClass()
                                    .getMethod("setCardUiData", String.class);
                            Snapshot state = findSnapshot(callback.serviceId, callback.card);
                            String uiData = state == null ? null : state.uiData;
                            if (uiData != null && !uiData.isEmpty()) {
                                JSONObject root = new JSONObject(uiData);
                                JSONObject options = root.optJSONObject("options");
                                if (options != null) {
                                    String configured = options.optString("pageId", "");
                                    if (!configured.isEmpty()) pageId = configured;
                                }
                                JSONObject inner = root.optJSONObject("ui_data");
                                if (inner != null) {
                                    innerUiData = inner.toString();
                                    setUiData.invoke(cardInfo, innerUiData);
                                }
                                log("initial data attached sid=" + callback.serviceId
                                        + " page=" + pageId
                                        + " generation=" + state.generation
                                        + " source=" + state.source
                                        + " bytes=" + (innerUiData == null ? 0 : innerUiData.length()));
                            }
                        }
                    } catch (Throwable t) {
                        log("initial data attach failed " + t.getClass().getSimpleName());
                    }
                    Object intent = chain.proceed();
                    if (innerUiData != null && intent != null) {
                        try {
                            Object extra = intent.getClass().getMethod("getExtraData")
                                    .invoke(intent);
                            if (extra instanceof Map<?, ?>) {
                                @SuppressWarnings("unchecked")
                                Map<Object, Object> map = (Map<Object, Object>) extra;
                                map.put("pageId", pageId);
                                map.put("systemInitData", "{\"initData\":" + innerUiData + "}");
                            }
                        } catch (Throwable t) {
                            log("initial extraData attach failed " + t);
                        }
                    }
                    return intent;
                }
            });
            log("SeedCardIntent initial data hooked");
            return 1;
        } catch (Throwable t) {
            log("initial data hook unavailable " + t);
        }
        return 0;
    }

    private static int callInt(Object target, String getter) {
        try {
            Object value = target.getClass().getMethod(getter).invoke(target);
            return value instanceof Number ? ((Number) value).intValue() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static Callback callback(Object info) {
        if (info == null) return null;
        int type = callInt(info, "getType");
        int card = callInt(info, "getCardId");
        int host = callInt(info, "getHostId");
        if (type <= 0 || card < 0 || host < 0) return null;
        SeedlingCardInfo infoKey = SeedlingCardInfo.read(info);
        UmsBusiness business = SeedlingBusinesses.forCard(infoKey.serviceId, type);
        if (business == null) return null;
        return new Callback("card:" + type + "&" + card + "&" + host, business.serviceId(), infoKey);
    }

    /** 实例号优先，插件只有时间戳时必须唯一匹配，不在两个业务间猜测。 */
    private static Snapshot findSnapshot(String serviceId, SeedlingCardInfo card) {
        if (SeedlingBusinesses.forService(serviceId) == null) return null;
        Context context = currentApplication();
        Snapshot found = null;
        for (NativeSeedlingClient client : CLIENTS.values()) {
            if (!client.slot.serviceId.equals(serviceId)) continue;
            Snapshot state = client.readState(context);
            if (state == null || !state.valid()
                    || !client.slot.matches(card.instanceId, card.timestamp, state.instance)) continue;
            if (found != null) return null;
            found = state;
        }
        return found;
    }

    static boolean useLite(SeedlingCardInfo card) {
        if (card == null) return false;
        Snapshot state = findSnapshot(card.serviceId, card);
        if (state != null) {
            UmsBusiness business = state.slot.business;
            return business.upk(business.accept(state.uiData).variant).lite;
        }
        UmsBusiness business = SeedlingBusinesses.forService(card.serviceId);
        return business != null && business.upk(business.defaultVariant()).lite;
    }

    private void channelReady(String callbackId, Object owner, Snapshot state) {
        Endpoint endpoint;
        String retired = null;
        String targetInstanceId = state.instanceId();
        int cardId = callbackCardId(callbackId);
        // 同一卡号重新走 channelReady 代表一张新的活卡，不能继续执行上一轮的超时撤卡。
        if (slot.business == NavigationBusiness.INSTANCE && cardId >= 0) {
            NATIVE_CLEANUP.remove(cardId);
        }
        synchronized (live) {
            Endpoint previous = live.get(callbackId);
            if (previous != null) {
                synchronized (previous) {
                    boolean reusable = previous.owner == owner && !previous.closed
                            && state.serviceId.equals(previous.serviceId)
                            && targetInstanceId.equals(previous.targetInstanceId);
                    if (reusable) {
                        schedule(0);
                        return;
                    }
                    if (!previous.closed) {
                        previous.closed = true;
                        retired = previous.token;
                        previous.token = null;
                    }
                }
            }
            endpoint = new Endpoint(state.serviceId, callbackId, owner,
                    sessionId() + "-" + NONCE.incrementAndGet(), targetInstanceId);
            live.put(callbackId, endpoint);
        }
        String pkg = extractDataSourcePkg(state.uiData);
        endpoint.dataSourcePkg = pkg;
        if (retired != null) {
            discardPendingAck(retired);
            queueUnsubscribe(retired);
        }
        if (!pkg.isEmpty() && cardId >= 0) {
            recordActiveWatchCard(pkg, cardId);
        }
        log("channel ready " + callbackId);
        if ((slot.business == NavigationBusiness.INSTANCE
                || slot.business == BaiduBusiness.INSTANCE) && cardId >= 0) {
            synchronized (this) {
                if (cardId > pendingStaleCleanupCardId) pendingStaleCleanupCardId = cardId;
            }
        }
        schedule(0);
    }

    private static int callbackCardId(String callbackId) {
        try {
            int first = callbackId.indexOf('&');
            int second = callbackId.indexOf('&', first + 1);
            return Integer.parseInt(callbackId.substring(first + 1, second));
        } catch (RuntimeException ignored) {
            return -1;
        }
    }

    /** 监听服务和事件转换器都就绪后，d0.i 才能把历史卡转换为移除消息。 */
    private static boolean watchNotificationReady(ClassLoader cl) {
        if (cl == null) return false;
        try {
            String resolved = Targets.coreDex() == null ? "" : Targets.coreDex().fluidTransceiverClass;
            Class<?> manager = Class.forName(resolved.isEmpty() ? "ig0.n" : resolved, false, cl);
            Field listener;
            try {
                listener = FluidMethods.uniqueField(manager, Class.forName(
                        "com.heytap.health.watch.commonnotification.HeytapNotificationListenerService",
                        false, cl), true);
            } catch (ReflectiveOperationException missing) {
                listener = manager.getDeclaredField("d");
                listener.setAccessible(true);
            }
            return listener.get(null) != null && FluidMethods.converterReady(manager);
        } catch (Throwable ignored) {
            // 其他健康版本若混淆名变化，保留原有注入器行为，避免永久卡住清扫。
            return true;
        }
    }

    /**
     * 健康每次重建卡（如切换 UPK 页面/变体）都会拿到新的 cardId；进程被杀、升级或页面切换后
     * 旧表项可能残留在手表上。按递增水位补发旧 ID 的逐卡移除，只处理对应地图包，不碰其他通知。
     * 窗口限制在最近 64 个 ID，避免异常大的计数一次阻塞蓝牙发送队列。
     */
    private static void sweepStaleWatchCards(final ClassLoader cl, final String pkg,
                                             final String prefKey, final int currentCardId) {
        Context context = currentApplication();
        if (context == null || cl == null) {
            WORKER.schedule(new Runnable() {
                @Override public void run() {
                    sweepStaleWatchCards(cl, pkg, prefKey, currentCardId);
                }
            }, 500L, TimeUnit.MILLISECONDS);
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences(CLEANUP_PREFS, Context.MODE_PRIVATE);
        int last = prefs.getInt(prefKey, 63);
        int windowStart = Math.max(64, currentCardId - 64);
        if (last < windowStart - 1) last = windowStart - 1;
        int end = currentCardId - 1;
        if (end <= last) return;
        try {
            Object[] target = OHealthCompat.resolveDoRemove(cl);
            if (target == null) throw new NoSuchMethodException("remove");
            Object instance = target[0];
            Method remove = (Method) target[1];
            remove.setAccessible(true);
            int firstRemoved = last + 1;
            for (int id = firstRemoved; id <= end; id++) {
                Bundle bundle = new Bundle();
                bundle.putString("sbn_package", pkg);
                bundle.putInt("sbn_id", id);
                remove.invoke(instance, bundle);
                forgetActiveWatchCard(pkg, id);
            }
            prefs.edit().putInt(prefKey, end).apply();
            log("stale cards removed pkg=" + pkg + " range=" + firstRemoved + ".." + end
                    + " keep=" + currentCardId);
        } catch (Throwable t) {
            log("stale card cleanup unavailable " + t.getClass().getSimpleName());
        }
    }

    /** 本轮仍有活跃 UI 要显示时，取消上一轮还没有发出的超时撤卡。 */
    private void cancelNativeCleanupForOpenEndpoints() {
        if (slot.business != NavigationBusiness.INSTANCE) return;
        for (Endpoint endpoint : endpoints()) {
            synchronized (endpoint) {
                if (!endpoint.closed) NATIVE_CLEANUP.remove(callbackCardId(endpoint.callbackId));
            }
        }
    }

    /**
     * Provider 的到期通知无法保证送达健康进程；丢掉实时通道前把当前卡片记入
     * 健康侧待撤队列，由独立工作线程按 cardId 直调原生通知移除。
     */
    private boolean enqueueNativeCleanupForOpenEndpoints() {
        boolean queued = false;
        boolean navigation = slot.business == NavigationBusiness.INSTANCE;
        for (Endpoint endpoint : endpoints()) {
            synchronized (endpoint) {
                queued |= NATIVE_CLEANUP.enqueue(navigation, !endpoint.closed,
                        callbackCardId(endpoint.callbackId));
            }
        }
        if (queued) log("native cleanup queued");
        return queued;
    }

    /** 只在手表在线且原生通知转换器就绪时撤卡；失败保留队列，下一轮继续。 */
    private static void flushNativeCleanup(boolean online) {
        if (!online || sAppCl == null || !NATIVE_CLEANUP.hasPending()) return;
        if (!watchNotificationReady(sAppCl)) return;
        for (Integer cardId : NATIVE_CLEANUP.snapshot()) {
            if (removeNativeAmapCard(sAppCl, cardId)) {
                NATIVE_CLEANUP.remove(cardId);
                log("native card removed id=" + cardId);
            }
        }
    }

    private static boolean removeNativeAmapCard(ClassLoader cl, int cardId) {
        try {
            Object[] target = OHealthCompat.resolveDoRemove(cl);
            if (target == null) throw new NoSuchMethodException("remove");
            Object instance = target[0];
            Method remove = (Method) target[1];
            remove.setAccessible(true);
            Bundle bundle = new Bundle();
            bundle.putString("sbn_package", dev.ohealth.bridge.fluid.AmapRouteSource.AMAP_PACKAGE);
            bundle.putInt("sbn_id", cardId);
            remove.invoke(instance, bundle);
            return true;
        } catch (Throwable t) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastNativeRemovalFailureLog >= 1000L) {
                lastNativeRemovalFailureLog = now;
                log("native card remove failed id=" + cardId + " error=" + t.getClass().getSimpleName());
            }
            return false;
        }
    }

    private static int hookReceiveAck(ClassLoader cl, XposedInterface xp) {
        try {
            Method method = FluidMethods.resolve(cl, "ack", "pantanal.app.seedling.k", "a",
                    void.class, Class.forName("pantanal.app.bean.PantanalUIData", false, cl), null);
            Class<?> impl = method.getDeclaringClass();
            if (method.getParameterTypes()[1] != impl) return 0;
            final Field info = FluidMethods.uniqueField(impl,
                    Class.forName("pantanal.app.bean.CardViewInfo", false, cl), false);
            Xp.hookMethod(impl, "onDestroy", new Class<?>[0], new Xp.MethodHook() {
                @Override protected Object before(XposedInterface.Chain c) {
                    try {
                        Object owner = info.get(c.getThisObject());
                        Callback callback = callback(owner);
                        NativeSeedlingClient client = ownerClient(callback, owner);
                        if (client != null) client.channelDestroyed(callback.id, owner);
                    } catch (Exception ignored) {}
                    return PROCEED;
                }
            });
            ackHook = Xp.hookMethod(method, new Xp.MethodHook() {
                @Override protected Object after(XposedInterface.Chain chain, Object result) {
                    try {
                        Object owner = info.get(chain.getArg(1));
                        Callback callback = callback(owner);
                        Object ui = chain.getArg(0);
                        NativeSeedlingClient client = ownerClient(callback, owner);
                        if (client != null && ui != null) {
                            byte[] data = (byte[]) ui.getClass().getMethod("getData").invoke(ui);
                            if (data != null) client.handleAck(callback.id, owner, data);
                        }
                    } catch (Exception ignored) {}
                    return result;
                }
            });
            return ackHook ? 1 : 0;
        } catch (Throwable t) {
            log("ack hook unavailable " + t.getClass().getSimpleName());
        }
        return 0;
    }

    private static NativeSeedlingClient ownerClient(Callback callback, Object owner) {
        if (callback == null) return null;
        for (NativeSeedlingClient client : CLIENTS.values()) {
            if (!client.slot.serviceId.equals(callback.serviceId)) continue;
            synchronized (client.live) {
                Endpoint endpoint = client.live.get(callback.id);
                if (endpoint != null && endpoint.owner == owner) return client;
            }
        }
        return null;
    }

    private void handleAck(String callbackId, Object owner, byte[] payload) {
        Endpoint endpoint;
        synchronized (live) {
            endpoint = live.get(callbackId);
        }
        if (endpoint == null || endpoint.owner != owner) return;
        String digest = UmsSubscriptionLedger.digest(
                new String(payload, java.nio.charset.StandardCharsets.UTF_8));
        String token = null;
        long generation = Long.MIN_VALUE;
        synchronized (endpoint) {
            if (endpoint.closed || endpoint.grantDigest == null
                    || !endpoint.grantDigest.equals(digest)) return;
            endpoint.localAckDigest = digest;
            if (SERVER.equals(endpoint.grantSource) && endpoint.token != null) {
                token = endpoint.token;
                generation = endpoint.grantGeneration;
            }
        }
        if (token == null) return;
        synchronized (PENDING_ACK) {
            for (AckReport queued : PENDING_ACK) {
                if (queued.token.equals(token) && queued.generation == generation
                        && queued.digest.equals(digest)) return;
            }
            PENDING_ACK.add(new AckReport(token, generation, digest));
            while (PENDING_ACK.size() > 64) PENDING_ACK.remove(0);
        }
        schedule(0);
    }

    private void channelDestroyed(String callbackId, Object owner) {
        if (callbackId == null) return;
        String token = null;
        String pkg = null;
        synchronized (live) {
            Endpoint endpoint = live.get(callbackId);
            if (endpoint == null || endpoint.owner != owner) return;
            live.remove(callbackId);
            synchronized (endpoint) {
                endpoint.closed = true;
                token = endpoint.token;
                pkg = endpoint.dataSourcePkg;
                endpoint.token = null;
            }
        }
        if (pkg != null && !pkg.isEmpty()) {
            forgetActiveWatchCard(pkg, callbackCardId(callbackId));
        }
        if (token != null) {
            discardPendingAck(token);
            queueUnsubscribe(token);
            schedule(0);
        }
        log("channel destroyed " + callbackId);
    }

    /**
     * 每个卡位独立去重和续期，不共享本地镜像、延迟清空或重绑标记。
     * 返回 true 表示 Provider 已受理，或已有登记通道能从本地镜像继续投递；
     * Provider 不可达且没有这种通道（典型为首次建卡）时返回 false，交还调用方重试。
     */
    public synchronized boolean publish(String uiData, String frameFingerprint, String description) {
        if (!channelHook || uiData == null || uiData.isEmpty() || frameFingerprint == null) return false;
        try {
            long now = System.currentTimeMillis();
            boolean continuing = local != null && local.valid();
            boolean same = continuing && frameFingerprint.equals(fingerprint);
            if (same && now - lastSave < 30000L && !pendingWrite) return true;
            String json = same ? local.uiData : uiData;
            UmsBusiness.Frame frame = slot.business.accept(json);
            if (frame.ttlMs <= 0L) return false;
            long deadline = now + Math.min(frame.ttlMs, slot.business.maxTtlMs());
            boolean recovering = pendingWrite;
            long elapsed = SystemClock.elapsedRealtime();
            boolean localHotEligible = continuing && local != null && !frame.terminal
                    && !pendingClear && !pendingWrite && !providerDown
                    && !rebindEndpointsToActive && !umsReconnectNeeded
                    && slot.localInstance(local.instance, local.uiData, frame, now) == local.instance
                    && hasRegisteredEndpoint(local.instanceId())
                    && lastProviderSyncAt > 0L
                    && (elapsed - lastProviderSyncAt) < HOT_PROVIDER_SYNC_INTERVAL_MS;
            if (localHotEligible) {
                Snapshot hot = new Snapshot(slot, json, local.generation + 1L,
                        local.instance, deadline, LOCAL, null);
                lastLocalHotUpdateAt = elapsed;
                hotProviderSyncPending = true;
                remember(hot, false);
                cancelNativeCleanupForOpenEndpoints();
                lastSave = now;
                fingerprint = frameFingerprint;
                if (tryFastInject(hot)) {
                    return true;
                }
            }
            // 未送达的清空必须先由 pump 完成，不能在 Provider 仍保留旧实例时直接覆盖。
            Snapshot state = pendingClear ? null : writeProvider(json, deadline);
            boolean providerAccepted = state != null;
            if (!providerAccepted) {
                // Provider 被冻结时先保存到健康进程本地。已有订阅立即用镜像更新；
                // 首次建卡没有通道，最终返回 false，交还高德侧的有限重试。
                long instance = continuing ? slot.localInstance(local.instance, local.uiData, frame, now) : now;
                state = new Snapshot(slot, json, continuing ? local.generation + 1 : 1L,
                        instance, deadline, LOCAL, null);
                pendingWrite = true;
                hotProviderSyncPending = false;
                providerDown = true;
            } else {
                pendingWrite = false;
                hotProviderSyncPending = false;
                providerDown = false;
                lastProviderSyncAt = SystemClock.elapsedRealtime();
                if (slot.business == NavigationBusiness.INSTANCE) {
                    transitRefresh.published(state.instance, frame, SystemClock.elapsedRealtime());
                }
                if (recovering) umsReconnectNeeded = true;
            }
            boolean sameInstance = continuing && local != null && state != null
                    && local.instance == state.instance;
            boolean fastPath = providerAccepted && sameInstance && !pendingClear
                    && !providerDown && !rebindEndpointsToActive
                    && !umsReconnectNeeded && !recovering;
            if (fastPath) {
                remember(state, false);
                cancelNativeCleanupForOpenEndpoints();
                lastSave = now;
                fingerprint = frameFingerprint;
                if (tryFastInject(state)) {
                    return true;
                }
            }
            remember(state);
            cancelNativeCleanupForOpenEndpoints();
            lastSave = now;
            fingerprint = frameFingerprint;
            if (!same) log(description + " generation=" + state.generation + " provider=" + !pendingWrite);
            schedule(0);
            return NativePublishPolicy.accepted(providerAccepted, hasLocalDeliveryChannel(state));
        } catch (Throwable t) {
            log("publish failed " + t.getClass().getSimpleName());
            return false;
        }
    }

    public synchronized void clear() {
        transitRefresh.cancel();
        pendingWrite = false;
        hotProviderSyncPending = false;
        fingerprint = null;
        hostToken = null;
        notificationKey = null;
        navSessionId = "";
        lastProviderSyncAt = 0L;
        lastLocalHotUpdateAt = 0L;
        remember(null);
        List<Endpoint> current = endpoints();
        resetLocalFallback(current);
        for (Endpoint endpoint : current) {
            synchronized (endpoint) {
                if (endpoint.token != null) discardPendingAck(endpoint.token);
            }
        }
        Bundle result = stateCall("miumsClear");
        pendingClear = result == null;
        providerDown = pendingClear;
        if (!pendingClear) prepareEndpointsForRebind();
        log("cleared pending=" + pendingClear);
    }

    private Bundle stateCall(String method) {
        Bundle extras = null;
        if (!slot.isLegacy()) {
            extras = new Bundle();
            extras.putString("serviceId", slot.serviceId);
            extras.putInt("slot", slot.index);
        }
        return call(method, null, extras);
    }

    private static void scheduleKeepAliveReconnect() {
        int attempt = sReconnectAttempt;
        if (attempt >= RECONNECT_BACKOFF_MS.length) {
            return;
        }
        if (!sKeepAliveReconnectQueued.compareAndSet(false, true)) {
            return;
        }
        sReconnectAttempt = attempt + 1;
        long delay = RECONNECT_BACKOFF_MS[attempt];
        WORKER.schedule(new Runnable() {
            @Override public void run() {
                sKeepAliveReconnectQueued.set(false);
                ensureProviderKeepAlive(currentApplication());
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private static synchronized void ensureProviderKeepAlive(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        if (appCtx == null) appCtx = context;
        long now = SystemClock.elapsedRealtime();

        if (sKeepAliveProviderClient == null && now >= sProviderCooldownUntil) {
            try {
                android.content.ContentProviderClient client = appCtx.getContentResolver()
                        .acquireContentProviderClient(STATE_URI);
                if (client != null) {
                    sKeepAliveProviderClient = client;
                    sProviderCooldownUntil = 0L;
                } else {
                    sProviderCooldownUntil = now + PROVIDER_BACKOFF_MS;
                }
            } catch (Throwable ignored) {
                sProviderCooldownUntil = now + PROVIDER_BACKOFF_MS;
            }
        }

        if (!sKeepAliveBound && sBindFailCount < BIND_BACKOFF_MS.length && now >= sBindCooldownUntil) {
            try {
                android.content.Intent intent = new android.content.Intent();
                intent.setClassName("dev.ohealth.bridge",
                        "dev.ohealth.bridge.miums.VirtualUmsKeepAliveService");
                boolean ok = appCtx.bindService(intent, KEEP_ALIVE_CONN,
                        Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
                if (ok) {
                    sKeepAliveBound = true;
                } else {
                    long backoff = BIND_BACKOFF_MS[Math.min(sBindFailCount, BIND_BACKOFF_MS.length - 1)];
                    sBindFailCount++;
                    sBindCooldownUntil = now + backoff;
                }
            } catch (Throwable ignored) {
                long backoff = BIND_BACKOFF_MS[Math.min(sBindFailCount, BIND_BACKOFF_MS.length - 1)];
                sBindFailCount++;
                sBindCooldownUntil = now + backoff;
            }
        }
    }

    private static Bundle call(String method, String arg, Bundle extras) {
        try {
            Context c = currentApplication();
            if (c != null) {
                ensureProviderKeepAlive(c);
                android.content.ContentProviderClient client = sKeepAliveProviderClient;
                if (client != null) {
                    return client.call(method, arg, extras);
                }
                return c.getContentResolver().call(STATE_URI, method, arg, extras);
            }
        } catch (Exception t) {
            android.content.ContentProviderClient stale = sKeepAliveProviderClient;
            sKeepAliveProviderClient = null;
            if (stale != null) {
                try {
                    stale.close();
                } catch (Throwable ignored) {
                }
            }
            sProviderCooldownUntil = SystemClock.elapsedRealtime() + PROVIDER_BACKOFF_MS;
            scheduleKeepAliveReconnect();
            long now = SystemClock.elapsedRealtime();
            if (now - lastProviderFailureLog >= 1000L) {
                lastProviderFailureLog = now;
                log("provider call failed method=" + method + " error=" + t.getClass().getSimpleName());
            }
        }
        return null;
    }

    private Snapshot writeProvider(String data, long deadline) throws Exception {
        JSONObject input = new JSONObject().put("active", true).put("deadline", deadline).put("uiData", data);
        if (!slot.isLegacy()) input.put("serviceId", slot.serviceId).put("slot", slot.index);
        if (notificationKey != null && !notificationKey.isEmpty()) {
            input.put("notificationKey", notificationKey);
        }
        if (navSessionId != null && !navSessionId.isEmpty()) {
            input.put("navSessionId", navSessionId);
        }
        Bundle extras = null;
        if (hostToken != null) {
            extras = new Bundle();
            extras.putBinder("hostToken", hostToken);
        }
        Bundle b = call("miumsSetState", input.toString(), extras);
        if (b == null) return null;
        Snapshot result = providerSnapshot(b);
        if (result == null) throw new IllegalArgumentException("snapshot rejected");
        return result;
    }

    private Snapshot providerSnapshot(Bundle b) {
        if (!b.getBoolean("result") || !b.getBoolean("active")) return null;
        String serviceId = SeedlingBusinesses.optionalServiceId(b.get("serviceId"));
        if (SeedlingBusinesses.slot(serviceId, b.get("slot")) != slot) {
            log("unknown service " + serviceId);
            return null;
        }
        Snapshot state = new Snapshot(slot, b.getString("uiData"), b.getLong("generation"),
                b.getLong("decisionTime"), b.getLong("deadline"), SERVER, b.getString("digest", ""));
        return state.valid() ? state : null;
    }

    private static final class Snapshot {
        final ServiceSlot slot;
        final String serviceId;
        final String uiData, source, digest;
        final long generation, instance, deadline;

        Snapshot(ServiceSlot slot, String data, long generation, long instance, long deadline, String source,
                 String digest) {
            this.slot = slot;
            this.serviceId = slot.serviceId;
            this.uiData = data;
            this.generation = generation;
            this.instance = instance;
            this.deadline = deadline;
            this.source = source;
            this.digest = digest == null || digest.isEmpty() ? UmsSubscriptionLedger.digest(data) : digest;
        }

        String instanceId() {
            return slot.instanceId(instance);
        }

        boolean valid() {
            return instance > 0 && uiData != null && !uiData.isEmpty()
                    && slot.validDeadline(deadline, System.currentTimeMillis());
        }
    }

    private boolean hasRegisteredEndpoint(String targetInstanceId) {
        if (targetInstanceId == null || targetInstanceId.isEmpty()) {
            return false;
        }
        for (Endpoint endpoint : endpoints()) {
            synchronized (endpoint) {
                if (!endpoint.closed && endpoint.wasRegistered
                        && targetInstanceId.equals(endpoint.targetInstanceId)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean tryFastInject(final Snapshot state) {
        final String checkInstanceId = state.instanceId();
        if (!hasRegisteredEndpoint(checkInstanceId)) {
            return false;
        }
        if (!fastInjectQueued.compareAndSet(false, true)) {
            return true;
        }
        WORKER.execute(new Runnable() {
            @Override
            public void run() {
                fastInjectQueued.set(false);
                Snapshot current = local;
                if (current == null || !current.valid() || pendingClear || providerDown) {
                    return;
                }
                Context context = currentApplication();
                if (context == null) {
                    return;
                }
                String targetInstanceId = current.instanceId();
                boolean fallback = false;
                for (Endpoint endpoint : endpoints()) {
                    String callbackId;
                    synchronized (endpoint) {
                        if (endpoint.closed || !endpoint.wasRegistered
                                || !targetInstanceId.equals(endpoint.targetInstanceId)) {
                            continue;
                        }
                        endpoint.grantGeneration = current.generation;
                        endpoint.grantDigest = current.digest;
                        endpoint.grantSource = LOCAL;
                        callbackId = endpoint.callbackId;
                    }
                    try {
                        int result = inject(context, callbackId, current.uiData);
                        if (result != 0) {
                            fallback = true;
                        }
                    } catch (Throwable ignored) {
                        fallback = true;
                    }
                }
                if (fallback) {
                    schedule(0);
                }
            }
        });
        return true;
    }

    private void remember(Snapshot state) {
        remember(state, true);
    }

    private void remember(Snapshot state, boolean forcePrefs) {
        local = state;
        long elapsed = SystemClock.elapsedRealtime();
        if (!forcePrefs && state != null && (elapsed - lastPrefsSave) < 10_000L) {
            return;
        }
        Context context = currentApplication();
        if (context == null) return;
        lastPrefsSave = elapsed;
        SharedPreferences.Editor e = context.getSharedPreferences(slot.localPrefs(), 0).edit().clear();
        if (state != null) e.putString("uiData", state.uiData).putLong("generation", state.generation)
                .putLong("instance", state.instance).putLong("deadline", state.deadline)
                .putString("digest", state.digest);
        e.apply();
    }

    // 只有 Provider 无法访问时才读本卡位的镜像。明确的 inactive 必须覆盖旧镜像。
    private Snapshot readState(Context context) {
        Snapshot state = local;
        if (!pendingWrite && !hotProviderSyncPending && !pendingClear) {
            Bundle b = stateCall("miumsGetState");
            if (b != null) {
                providerDown = false;
                return providerSnapshot(b);
            }
            providerDown = true;
        }
        if (state == null && context != null && !pendingClear) {
            SharedPreferences p = context.getSharedPreferences(slot.localPrefs(), 0);
            state = new Snapshot(slot, p.getString("uiData", null), p.getLong("generation", 0),
                    p.getLong("instance", 0), p.getLong("deadline", 0), LOCAL, p.getString("digest", ""));
        }
        return state != null && state.valid() ? state : null;
    }

    private static String sessionId() {
        String current = sSessionId;
        if (current == null) {
            synchronized (SESSION_LOCK) {
                current = sSessionId;
                if (current == null) {
                    current = "health-" + android.os.Process.myPid() + "-"
                            + Long.toHexString(SystemClock.elapsedRealtime()) + "-"
                            + Long.toHexString(System.nanoTime());
                    sSessionId = current;
                }
            }
        }
        return current;
    }

    private static Bundle subscriptionExtras(String token) {
        Bundle extras = new Bundle();
        extras.putString("session", sessionId());
        extras.putString("token", token);
        return extras;
    }

    private List<Endpoint> endpoints() {
        synchronized (live) {
            return new ArrayList<>(live.values());
        }
    }

    /**
     * 本地镜像只有在已有登记且实例匹配的实时通道上才能继续投递。
     * 首次建卡没有 Endpoint，不能把“已排队”当作已送达；已有卡仍返回 true。
     */
    private boolean hasLocalDeliveryChannel(Snapshot state) {
        for (Endpoint endpoint : endpoints()) {
            synchronized (endpoint) {
                if (NativePublishPolicy.localChannelCanDeliver(pendingClear,
                        endpoint.wasRegistered, endpoint.closed,
                        endpoint.targetInstanceId, state.instanceId())) return true;
            }
        }
        return false;
    }

    private boolean hasOpenEndpoints() {
        synchronized (live) {
            for (Endpoint endpoint : live.values()) {
                synchronized (endpoint) {
                    if (!endpoint.closed) return true;
                }
            }
        }
        return false;
    }

    private static boolean anyRegisteredEndpoint(List<Endpoint> endpoints) {
        for (Endpoint endpoint : endpoints) {
            synchronized (endpoint) {
                if (!endpoint.closed && endpoint.token != null) return true;
            }
        }
        return false;
    }

    private static void queueUnsubscribe(String token) {
        if (token == null) return;
        synchronized (PENDING_UNSUBSCRIBE) {
            if (!PENDING_UNSUBSCRIBE.contains(token)) PENDING_UNSUBSCRIBE.add(token);
        }
    }

    private static void discardPendingAck(String token) {
        synchronized (PENDING_ACK) {
            for (int i = PENDING_ACK.size() - 1; i >= 0; i--) {
                if (token.equals(PENDING_ACK.get(i).token)) PENDING_ACK.remove(i);
            }
        }
    }

    // 每轮每个令牌至多尝试一次。某个回报暂时失败时，其他卡位仍能完成确认和撤销。
    private static void flushUnsubscribes() {
        List<String> pending;
        synchronized (PENDING_UNSUBSCRIBE) {
            if (PENDING_UNSUBSCRIBE.isEmpty()) return;
            pending = new ArrayList<>(PENDING_UNSUBSCRIBE);
        }
        for (String token : pending) {
            if (call("miumsUnsubscribe", null, subscriptionExtras(token)) == null) continue;
            synchronized (PENDING_UNSUBSCRIBE) {
                PENDING_UNSUBSCRIBE.remove(token);
            }
        }
    }

    private static void flushAcks() {
        List<AckReport> pending;
        synchronized (PENDING_ACK) {
            if (PENDING_ACK.isEmpty()) return;
            pending = new ArrayList<>(PENDING_ACK);
        }
        for (AckReport report : pending) {
            Bundle extras = subscriptionExtras(report.token);
            extras.putLong("generation", report.generation);
            extras.putString("digest", report.digest);
            if (call("miumsAck", null, extras) == null) continue;
            synchronized (PENDING_ACK) {
                PENDING_ACK.remove(report);
            }
        }
    }

    private void register(Endpoint endpoint) {
        boolean eligible;
        synchronized (endpoint) {
            eligible = !endpoint.closed && endpoint.token == null;
        }
        if (!eligible) return;
        Bundle extras = new Bundle();
        extras.putString("session", sessionId());
        extras.putString("subscriber", SUBSCRIBER);
        extras.putString("serviceId", endpoint.serviceId);
        extras.putString("serviceInstanceId", endpoint.targetInstanceId);
        extras.putString("channelId", endpoint.callbackId);
        extras.putString("nonce", endpoint.nonce);
        Bundle response = call("miumsSubscribe", null, extras);
        if (response == null) {
            providerDown = true;
            return;
        }
        String status = response.getString("status", "");
        if (!response.getBoolean("result", false)) {
            if ("STALE_INSTANCE".equals(status) || "INACTIVE".equals(status)
                    || "UNSUPPORTED_SERVICE".equals(status)) {
                synchronized (endpoint) {
                    endpoint.closed = true;
                    endpoint.token = null;
                }
            }
            log("subscribe rejected " + endpoint.callbackId + " status=" + status);
            return;
        }
        String token = response.getString("token");
        if (token == null || token.isEmpty()) return;
        synchronized (endpoint) {
            if (endpoint.closed) {
                queueUnsubscribe(token);
                return;
            }
            endpoint.token = token;
            endpoint.wasRegistered = true;
        }
        log("subscribed " + endpoint.callbackId + " token=" + token);
    }

    private static void resetLocalFallback(List<Endpoint> endpoints) {
        for (Endpoint endpoint : endpoints) {
            synchronized (endpoint) {
                endpoint.localDigest = null;
                endpoint.localAckDigest = null;
                endpoint.localAttempts = 0;
                endpoint.localNextAttemptElapsed = 0L;
                endpoint.grantDigest = null;
                endpoint.grantSource = null;
            }
        }
    }

    /** Provider 已清空时旧令牌全部失效，但原生通道可能仍活着并复用于下一轮导航。 */
    private void prepareEndpointsForRebind() {
        synchronized (live) {
            for (Endpoint endpoint : live.values()) {
                synchronized (endpoint) {
                    if (endpoint.closed) continue;
                    endpoint.token = null;
                    endpoint.wasRegistered = false;
                    endpoint.grantDigest = null;
                    endpoint.grantSource = null;
                }
            }
        }
        rebindEndpointsToActive = true;
    }

    private void closeEndpointsForInactiveState() {
        synchronized (live) {
            for (Endpoint endpoint : live.values()) {
                synchronized (endpoint) {
                    endpoint.closed = true;
                    endpoint.token = null;
                    endpoint.wasRegistered = false;
                    endpoint.grantDigest = null;
                    endpoint.grantSource = null;
                }
            }
        }
        rebindEndpointsToActive = false;
    }

    // 后到的首帧或结束帧可以抢先唤醒调度，不必等待其他卡位的退避计时。
    private static void schedule(long delay) {
        synchronized (SCHEDULE_LOCK) {
            long due = SystemClock.elapsedRealtime() + Math.max(0L, delay);
            if (queued != null && !queued.isDone()) {
                if (queuedAt <= due) return;
                queued.cancel(false);
            }
            queuedAt = due;
            queued = WORKER.schedule(new Runnable() {
                @Override public void run() {
                    synchronized (SCHEDULE_LOCK) {
                        if (queuedAt != due) return;
                        queued = null;
                    }
                    pump();
                }
            }, Math.max(0L, delay), TimeUnit.MILLISECONDS);
        }
    }

    private static boolean hasWork() {
        if (!sOrphanSweepDone) return true;
        synchronized (PENDING_UNSUBSCRIBE) {
            if (!PENDING_UNSUBSCRIBE.isEmpty()) return true;
        }
        synchronized (PENDING_ACK) {
            if (!PENDING_ACK.isEmpty()) return true;
        }
        if (NATIVE_CLEANUP.hasPending()) return true;
        for (NativeSeedlingClient client : CLIENTS.values()) {
            if (client.needsPump()) return true;
        }
        return false;
    }

    private boolean needsPump() {
        return pendingClear || pendingWrite || local != null || hasOpenEndpoints();
    }

    private static int inject(Context context, String callbackId, String json) throws Exception {
        byte[] payload = encodeProto(context, callbackId, json);
        Bundle extras = new Bundle();
        extras.putString("RESULT_CALLBACK_ID", callbackId);
        extras.putByteArray("RESULT_CALLBACK_DATA", payload);
        Bundle response = context.getContentResolver().call(
                HEALTH_CHANNEL, "callback", CLIENT_NAME, extras);
        return response == null ? -2 : response.getInt("call_result", -1);
    }

    private static void pump() {
        try {
            pumpAll();
        } catch (Throwable t) {
            // 不能让宿主的一次异常取消整个定时任务。
            log("inject skipped " + t.getClass().getSimpleName());
        }
    }

    private static void sendTransportHelloIfNeeded(Context context) {
        if (sTransportHelloSent.get() || context == null) {
            return;
        }
        Bundle extras = new Bundle();
        extras.putString("transportUuid", sessionId());
        Bundle reply = call("miumsTransportHello", null, extras);
        if (reply == null || !reply.getBoolean("result", false)) {
            return;
        }
        sTransportHelloSent.set(true);
        boolean restarted = reply.getBoolean("restarted", false);
        ArrayList<String> syncPackages = reply.getStringArrayList("syncPackages");
        log("transport hello ok restarted=" + restarted
                + " syncPackages=" + (syncPackages == null ? 0 : syncPackages.size()));
        if (syncPackages != null) {
            for (String pkg : syncPackages) {
                if (pkg == null || pkg.isEmpty()) continue;
                try {
                    android.content.Intent sync = new android.content.Intent(
                            NavProbeProtocol.ACTION_REQUEST_SYNC);
                    sync.setPackage(pkg);
                    sync.addFlags(android.content.Intent.FLAG_RECEIVER_FOREGROUND);
                    context.sendBroadcast(sync);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void pumpAll() {
        Context context = currentApplication();
        if (context == null) return;
        sendTransportHelloIfNeeded(context);
        if (!hasWork()) return;
        boolean online = dev.ohealth.bridge.Targets.isCurrentConnected();
        boolean reconnected = online && !connected;
        connected = online;
        // 两个队列只持有全局唯一的令牌。最后一张卡撤销之后也要补报，不依赖某个卡位活跃。
        flushUnsubscribes();
        flushAcks();
        flushNativeCleanup(online);
        flushOrphanWatchCards(context, online);
        for (NativeSeedlingClient client : CLIENTS.values()) {
            if (!client.needsPump()) continue;
            try {
                client.pumpSlot(context, online, reconnected);
            } catch (Throwable t) {
                log("inject skipped " + t.getClass().getSimpleName());
            }
        }
    }

    private void pumpSlot(Context context, boolean online, boolean reconnected) throws Exception {
        Snapshot hotLocal = local;
        if (online && !reconnected && !pendingClear && !pendingWrite && !providerDown
                && !umsReconnectNeeded && !rebindEndpointsToActive
                && hotLocal != null && hotLocal.valid() && LOCAL.equals(hotLocal.source)
                && lastProviderSyncAt > 0L
                && (SystemClock.elapsedRealtime() - lastProviderSyncAt) < HOT_PROVIDER_SYNC_INTERVAL_MS
                && hasRegisteredEndpoint(hotLocal.instanceId())) {
            return;
        }
        long scheduleDelay = Long.MAX_VALUE;
        Snapshot state;
        boolean providerWasDown = providerDown || pendingWrite;
        boolean invalidState = false;
        boolean queuedNativeCleanup = false;
        synchronized (this) {
            if (pendingClear) {
                Bundle cleared = stateCall("miumsClear");
                if (cleared == null) {
                    providerDown = true;
                } else {
                    pendingClear = false;
                    providerDown = false;
                    prepareEndpointsForRebind();
                    log("deferred clear delivered");
                }
            }
            if (!pendingClear && (pendingWrite || hotProviderSyncPending) && local != null && local.valid()) {
                boolean wasPendingWrite = pendingWrite;
                Snapshot back = writeProvider(local.uiData, local.deadline);
                if (back != null) {
                    remember(back);
                    pendingWrite = false;
                    hotProviderSyncPending = false;
                    providerDown = false;
                    lastProviderSyncAt = SystemClock.elapsedRealtime();
                    if (wasPendingWrite) {
                        umsReconnectNeeded = true;
                        log("provider recovered generation=" + back.generation);
                    }
                } else {
                    pendingWrite = true;
                    hotProviderSyncPending = false;
                    providerDown = true;
                }
            }
            state = readState(context);
            invalidState = state == null || !state.valid();
            if (invalidState) {
                // Provider 主线程的到期通知不是可靠的生命周期回调；健康进程自己
                // 在关闭本地通道前把还显示着的卡交给直接移除队列。
                queuedNativeCleanup = enqueueNativeCleanupForOpenEndpoints();
                // 清空尚未送达时保留实时通道，等新导航可继续复用同一原生回调。
                if (!pendingClear) {
                    closeEndpointsForInactiveState();
                    pendingWrite = false;
                    hotProviderSyncPending = false;
                    if (local != null) remember(null);
                    fingerprint = null;
                }
            } else {
                if (providerWasDown && !providerDown && !pendingWrite) {
                    umsReconnectNeeded = true;
                }
                if (SERVER.equals(state.source) && (local == null
                        || local.instance != state.instance || local.generation != state.generation
                        || !state.digest.equals(local.digest)
                        || local.deadline != state.deadline)) {
                    // 健康进程重启后也从 Provider 恢复本地热快照，供暂时失联降级使用。
                    remember(state);
                }
            }
        }
        if (invalidState) {
            if (queuedNativeCleanup) flushNativeCleanup(online);
            return;
        }

        List<Endpoint> endpoints = endpoints();
        if (rebindEndpointsToActive && SERVER.equals(state.source)
                && !pendingWrite && !pendingClear && !providerDown) {
            String targetInstanceId = state.instanceId();
            for (Endpoint endpoint : endpoints) {
                synchronized (endpoint) {
                    if (endpoint.closed || !state.serviceId.equals(endpoint.serviceId)) continue;
                    endpoint.targetInstanceId = targetInstanceId;
                    endpoint.token = null;
                    endpoint.wasRegistered = false;
                    endpoint.grantDigest = null;
                    endpoint.grantSource = null;
                }
            }
            rebindEndpointsToActive = false;
        }
        long elapsed = SystemClock.elapsedRealtime();
        if (reconnected) {
            // Provider 失联时也要响应手表重连；先清本地降级确认，当前帧立即补发。
            resetLocalFallback(endpoints);
            umsReconnectNeeded = true;
            log("watch online, local redelivery armed");
        }
        if (online && (slot.business == NavigationBusiness.INSTANCE
                || slot.business == BaiduBusiness.INSTANCE)) {
            boolean ready = watchNotificationReady(sAppCl);
            int keepCardId = -1;
            synchronized (this) {
                if (pendingStaleCleanupCardId >= 0 && ready) {
                    keepCardId = pendingStaleCleanupCardId;
                    pendingStaleCleanupCardId = -1;
                } else if (pendingStaleCleanupCardId >= 0) {
                    keepCardId = 0;
                }
            }
            if (keepCardId > 0) {
                boolean isBaidu = slot.business == BaiduBusiness.INSTANCE;
                String pkg = isBaidu
                        ? dev.ohealth.bridge.fluid.BaiduTransitHook.BAIDU_MAP_PKG
                        : dev.ohealth.bridge.fluid.AmapRouteSource.AMAP_PACKAGE;
                String prefKey = isBaidu ? "baidu_card_sweep_through" : "amap_card_sweep_through";
                sweepStaleWatchCards(sAppCl, pkg, prefKey, keepCardId);
            } else if (keepCardId == 0) {
                schedule(500L);
            }
        }
        if (pendingWrite || pendingClear || providerDown) {
            long delay = deliverLocally(context, state, endpoints);
            if (delay != Long.MAX_VALUE) schedule(delay);
            return;
        }

        boolean reregister = false;
        for (Endpoint endpoint : endpoints) {
            register(endpoint);
            if (providerDown) break;
        }
        if (providerDown) {
            long delay = deliverLocally(context, state, endpoints);
            if (delay != Long.MAX_VALUE) schedule(delay);
            return;
        }

        if (online && umsReconnectNeeded) {
            int changed = 0;
            for (Endpoint endpoint : endpoints) {
                String token;
                synchronized (endpoint) {
                    token = endpoint.closed ? null : endpoint.token;
                }
                if (token == null) continue;
                Bundle reconnect = call("miumsReconnect", null, subscriptionExtras(token));
                if (reconnect == null) {
                    providerDown = true;
                    long delay = deliverLocally(context, state, endpoints);
                    if (delay != Long.MAX_VALUE) schedule(delay);
                    return;
                }
                changed += reconnect.getInt("count", 0);
            }
            umsReconnectNeeded = false;
            resetLocalFallback(endpoints);
            log("watch reconnect redelivery count=" + changed);
        }
        boolean subscribed = anyRegisteredEndpoint(endpoints);
        long retryDecision = online && slot.business == NavigationBusiness.INSTANCE
                ? transitRefresh.poll(state.instance, subscribed, elapsed) : Long.MAX_VALUE;
        if (retryDecision > 0L && retryDecision != Long.MAX_VALUE) schedule(retryDecision);
        boolean normalRefresh = online && !subscribed && elapsed - lastRefresh >= 15000L
                && System.currentTimeMillis() - state.instance > 5000L;
        if (retryDecision == 0L || normalRefresh) {
            if (normalRefresh) lastRefresh = elapsed;
            if (retryDecision == 0L) log("transit_restart_refresh no_subscription");
            Bundle refreshed = stateCall("miumsRefresh");
            if (refreshed == null) {
                providerDown = true;
                long delay = deliverLocally(context, state, endpoints);
                if (delay != Long.MAX_VALUE) schedule(delay);
                return;
            }
        }

        for (Endpoint endpoint : endpoints) {
            if (providerDown) break;
            String token;
            synchronized (endpoint) {
                if (endpoint.closed) continue;
                token = endpoint.token;
            }
            if (token == null) continue;
            Bundle response = call("miumsPollDelivery", null, subscriptionExtras(token));
            if (response == null) {
                providerDown = true;
                break;
            }
            String status = response.getString("status", UmsSubscriptionLedger.UNKNOWN);
            if (UmsSubscriptionLedger.DELIVERY.equals(status)) {
                long generation = response.getLong("generation", Long.MIN_VALUE);
                String digest = response.getString("digest", "");
                int attempt = response.getInt("attempts", 0);
                String uiData = response.getString("uiData");
                boolean current;
                boolean alreadyAckedLocally = false;
                synchronized (endpoint) {
                    current = !endpoint.closed && token.equals(endpoint.token)
                            && endpoint.serviceId.equals(response.getString("serviceId"))
                            && endpoint.targetInstanceId.equals(response.getString("serviceInstanceId"))
                            && uiData != null && !uiData.isEmpty();
                    if (current) {
                        endpoint.grantGeneration = generation;
                        endpoint.grantDigest = digest;
                        endpoint.grantSource = SERVER;
                        alreadyAckedLocally = ackHook && digest != null && !digest.isEmpty()
                                && digest.equals(endpoint.localAckDigest);
                    }
                }
                if (!current) continue;
                if (alreadyAckedLocally) {
                    Bundle ackExtras = subscriptionExtras(token);
                    ackExtras.putLong("generation", generation);
                    ackExtras.putString("digest", digest);
                    if (call("miumsAck", null, ackExtras) == null) {
                        providerDown = true;
                    }
                    continue;
                }
                int result = -3;
                try {
                    result = inject(context, endpoint.callbackId, uiData);
                } catch (Throwable t) {
                    log("inject failed " + endpoint.callbackId + " error="
                            + t.getClass().getSimpleName());
                }
                Bundle outcome = subscriptionExtras(token);
                outcome.putLong("generation", generation);
                outcome.putString("digest", digest);
                outcome.putInt("result", result);
                outcome.putBoolean("ackCapable", ackHook);
                Bundle reported = call("miumsDeliveryResult", null, outcome);
                if (reported == null) providerDown = true;
                if (result == 0 && !ackHook && attempt > 1) {
                    synchronized (endpoint) {
                        if (digest.equals(endpoint.grantDigest)) {
                            endpoint.localAckDigest = digest;
                        }
                    }
                }
                long retry = response.getLong("retryAfterMs", 0L);
                if (retry > 0L) scheduleDelay = Math.min(scheduleDelay, retry);
                log("inject " + endpoint.callbackId + " generation=" + generation
                        + " attempt=" + attempt + " result=" + result + " governor=ums");
            } else if (UmsSubscriptionLedger.WAIT.equals(status)) {
                long retry = response.getLong("retryAfterMs", 0L);
                if (retry > 0L) scheduleDelay = Math.min(scheduleDelay, retry);
            } else if (UmsSubscriptionLedger.UNKNOWN.equals(status)) {
                synchronized (endpoint) {
                    if (token.equals(endpoint.token)) endpoint.token = null;
                }
                reregister = true;
                log("subscription unknown, reregister " + endpoint.callbackId);
            } else if (UmsSubscriptionLedger.CLOSED.equals(status)) {
                synchronized (endpoint) {
                    endpoint.closed = true;
                    endpoint.token = null;
                }
                log("subscription closed " + endpoint.callbackId);
            } else if (UmsSubscriptionLedger.EXHAUSTED.equals(status)) {
                log("subscription delivery exhausted " + endpoint.callbackId);
            }
        }

        if (reregister) scheduleDelay = 0L;

        if (providerDown || pendingWrite) {
            long delay = deliverLocally(context, state, endpoints);
            scheduleDelay = Math.min(scheduleDelay, delay);
        }
        if (scheduleDelay != Long.MAX_VALUE) schedule(scheduleDelay);
    }

    /**
     * Provider 不可达时只服务已经登记过的实时通道，仍执行内容摘要匹配、确认和
     * 同样的退避上限。这里不创建新订阅；恢复后 UMS 账本重新成为唯一依据。
     */
    private long deliverLocally(Context context, Snapshot state, List<Endpoint> endpoints) {
        long now = SystemClock.elapsedRealtime();
        long nearest = Long.MAX_VALUE;
        for (Endpoint endpoint : endpoints) {
            int attempt;
            synchronized (endpoint) {
                if (pendingClear || !endpoint.wasRegistered || endpoint.closed
                        || !endpoint.targetInstanceId.equals(state.instanceId())) continue;
                if (!state.digest.equals(endpoint.localDigest)) {
                    endpoint.localDigest = state.digest;
                    endpoint.localAttempts = 0;
                    endpoint.localNextAttemptElapsed = 0L;
                }
                if (state.digest.equals(endpoint.localAckDigest)) continue;
                if (endpoint.localAttempts >= UmsSubscriptionLedger.MAX_ATTEMPTS) continue;
                if (now < endpoint.localNextAttemptElapsed) {
                    nearest = Math.min(nearest, endpoint.localNextAttemptElapsed - now);
                    continue;
                }
                endpoint.localAttempts++;
                attempt = endpoint.localAttempts;
                endpoint.localNextAttemptElapsed = now
                        + UmsSubscriptionLedger.backoffMs(attempt);
                endpoint.grantGeneration = state.generation;
                endpoint.grantDigest = state.digest;
                endpoint.grantSource = LOCAL;
                // 只有真的降级投递过才需与账本重同步。读失败本身不重置已确认的卡。
                umsReconnectNeeded = true;
            }
            int result = -3;
            try {
                result = inject(context, endpoint.callbackId, state.uiData);
            } catch (Throwable t) {
                log("local inject failed " + endpoint.callbackId + " error="
                        + t.getClass().getSimpleName());
            }
            synchronized (endpoint) {
                if (result == 0 && !ackHook && attempt > 1 && state.digest.equals(endpoint.grantDigest)) {
                    endpoint.localAckDigest = state.digest;
                }
                if (!state.digest.equals(endpoint.localAckDigest)
                        && endpoint.localAttempts < UmsSubscriptionLedger.MAX_ATTEMPTS) {
                    nearest = Math.min(nearest,
                            Math.max(0L, endpoint.localNextAttemptElapsed - SystemClock.elapsedRealtime()));
                }
            }
            log("inject " + endpoint.callbackId + " generation=" + state.generation
                    + " attempt=" + attempt + " result=" + result + " governor=local");
        }
        return nearest;
    }

    private static byte[] encodeProto(Context context, String callbackId, String json)
            throws Exception {
        ClassLoader cl = sAppCl == null ? context.getClassLoader() : sAppCl;
        try {
            Class<?> protoClass = Class.forName("pantanal.app.nano.UIDataProto", false, cl);
            Object proto = protoClass.getConstructor().newInstance();
            protoClass.getField("data").set(proto, json.getBytes("UTF-8"));
            protoClass.getField("cardId").setInt(proto, 0);
            protoClass.getField("version").setLong(proto, 1L);
            protoClass.getField("name").set(proto, "");
            protoClass.getField("layoutName").set(proto, "");
            protoClass.getField("extraMsg").set(proto, "");
            protoClass.getField("themeId").setInt(proto, 0);
            protoClass.getField("value").set(proto, new byte[0]);
            protoClass.getField("forceChangeCardUI").setBoolean(proto, false);
            protoClass.getField("idMaps").set(proto, null);
            Class<?> nano = Class.forName("com.google.protobuf.nano.MessageNano", false, cl);
            return (byte[]) nano.getMethod("toByteArray", nano).invoke(null, proto);
        } catch (Throwable t) {
            throw new IllegalStateException("UIDataProto unavailable", t);
        }
    }

    private static Context currentApplication() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method current = activityThread.getDeclaredMethod("currentApplication");
            current.setAccessible(true);
            Object value = current.invoke(null);
            return value instanceof Context ? (Context) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void log(String message) {
        Xp.log(TAG, message);
    }
}
