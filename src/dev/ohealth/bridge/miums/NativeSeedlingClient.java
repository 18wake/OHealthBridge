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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.fluid.AmapFluidBridge;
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
    private static final String LOCAL_PREFS = "miums_local_snapshot";
    private static final String CLEANUP_PREFS = "miums_card_cleanup";
    private static final String SERVICE_ID = "536879184";
    private static final String SUBSCRIBER = "com.heytap.health";
    private static final String SERVER = "provider";
    private static final String LOCAL = "local";

    /** 实时通道只在本进程有效；owner 不跨进程，也绝不写入持久化。 */
    private static final Map<String, Endpoint> LIVE = new LinkedHashMap<>();
    /** 销毁时若 Provider 不可达，保留令牌等待恢复后补报撤销。 */
    private static final List<String> PENDING_UNSUBSCRIBE = new ArrayList<>();
    /** 接收确认可能在健康原生回调线程触发，只入队，由工作线程向 UMS 回报。 */
    private static final List<AckReport> PENDING_ACK = new ArrayList<>();
    private static final AtomicLong NONCE = new AtomicLong();
    private static final Object SESSION_LOCK = new Object();
    private static volatile String sSessionId;

    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(
            new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "MiUMS-navigation");
                    t.setDaemon(true);
                    return t;
                }
            });
    private static final AtomicBoolean QUEUED = new AtomicBoolean();
    private static volatile ClassLoader sAppCl;
    private static volatile boolean sInstalled, channelHook, ackHook;
    private static volatile String fingerprint;
    private static volatile Snapshot local;
    private static volatile long lastSave;
    private static volatile boolean pendingWrite, pendingClear;
    private static volatile long lastProviderFailureLog;
    private static volatile boolean providerDown;
    private static boolean connected;
    private static volatile boolean umsReconnectNeeded;
    /** 已确认清空的旧通道若仍在 LIVE 中，下一次拿到 Provider 状态时改绑到新实例。 */
    private static volatile boolean rebindEndpointsToActive;
    private static volatile int pendingStaleCleanupCardId = -1;
    private static long lastRefresh;

    private NativeSeedlingClient() {
    }

    private static final class Endpoint {
        final String callbackId;
        final Object owner;
        final String nonce;
        String targetInstanceId;
        String token;
        boolean wasRegistered;
        boolean closed;
        long grantGeneration = Long.MIN_VALUE;
        String grantDigest;
        String grantSource;
        String localDigest;
        String localAckDigest;
        long localNextAttemptElapsed;
        int localAttempts;

        Endpoint(String callbackId, Object owner, String nonce, String targetInstanceId) {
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
        NavigationTransport.install(appCl, xp);

        int installed = 0;
        try {
            Class<?> channel = Class.forName("pantanal.internal.datachannel.d", false, appCl);
            for (Method method : channel.getDeclaredMethods()) {
                if (!"b".equals(method.getName()) || method.getParameterCount() != 6) {
                    continue;
                }
                method.setAccessible(true);
                xp.hook(method).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object result = chain.proceed();
                        try {
                            Object cvi = chain.getArg(1);
                            String callbackId = callback(cvi);
                            if (callbackId == null) return result;
                            Snapshot state = readState(currentApplication());
                            if (!matches(cvi, state)) return result;
                            channelReady(callbackId, cvi, state);
                            Diag.record("native_seedling", "channel_ready");
                        } catch (Throwable t) {
                            log("channel parse failed " + t);
                        }
                        return result;
                    }
                });
                installed++;
            }
        } catch (Throwable t) {
            log("channel hook unavailable " + t);
        }
        channelHook = installed > 0;
        log("channel hook=" + channelHook);
        WORKER.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                if (hasOpenEndpoints() || pendingClear || pendingWrite || local != null) pump();
            }
        }, 2, 2, TimeUnit.SECONDS);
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
            Class<?> builder = Class.forName("pantanal.app.seedling.r", false, appCl);
            final Field cardViewInfoField = builder.getDeclaredField("a");
            cardViewInfoField.setAccessible(true);
            for (Method method : builder.getDeclaredMethods()) {
                if (!"b".equals(method.getName()) || method.getParameterCount() != 0) {
                    continue;
                }
                method.setAccessible(true);
                xp.hook(method).intercept(new XposedInterface.Hooker() {
                    @Override
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        String innerUiData = null;
                        try {
                            Object cardInfo = cardViewInfoField.get(chain.getThisObject());
                            if (callback(cardInfo) != null) {
                                Method setUiData = cardInfo.getClass()
                                        .getMethod("setCardUiData", String.class);
                                Context context = currentApplication();
                                Snapshot state = readState(context);
                                String uiData = matches(cardInfo, state) ? state.uiData : null;
                                if (uiData != null && !uiData.isEmpty()) {
                                    JSONObject root = new JSONObject(uiData);
                                    JSONObject inner = root.optJSONObject("ui_data");
                                    if (inner != null) {
                                        innerUiData = inner.toString();
                                        setUiData.invoke(cardInfo, innerUiData);
                                    }
                                    log("initial data attached generation="
                                            + state.generation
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
                                    map.put("pageId", "pages/index");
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
            }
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

    private static String callback(Object info) {
        if (info == null) return null;
        int type = callInt(info, "getType");
        int card = callInt(info, "getCardId");
        int host = callInt(info, "getHostId");
        if (type <= 0 || card < 0 || host < 0) return null;
        try {
            Object sid = info.getClass().getMethod("getServiceId").invoke(info);
            if (sid != null && !sid.toString().isEmpty()) {
                if (!SERVICE_ID.equals(sid.toString())) return null;
            } else if (type != 536879184) return null;
        } catch (Exception e) {
            if (type != 536879184) return null;
        }
        return "card:" + type + "&" + card + "&" + host;
    }

    private static boolean matches(Object info, Snapshot state) {
        if (state == null || !state.active) return false;
        try {
            Object id = info.getClass().getMethod("getServiceInstanceId").invoke(info);
            if (id != null && !id.toString().isEmpty()) return ("nav-" + state.instance).equals(id.toString());
            Object timestamp = info.getClass().getMethod("getTimestamp").invoke(info);
            return !(timestamp instanceof Number) || ((Number) timestamp).longValue() <= 0
                    || ((Number) timestamp).longValue() == state.instance;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void channelReady(String callbackId, Object owner, Snapshot state) {
        Endpoint endpoint;
        String retired = null;
        String targetInstanceId = "nav-" + state.instance;
        synchronized (LIVE) {
            Endpoint previous = LIVE.get(callbackId);
            if (previous != null) {
                synchronized (previous) {
                    boolean reusable = previous.owner == owner && !previous.closed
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
            endpoint = new Endpoint(callbackId, owner, sessionId() + "-" + NONCE.incrementAndGet(),
                    targetInstanceId);
            LIVE.put(callbackId, endpoint);
        }
        if (retired != null) {
            discardPendingAck(retired);
            queueUnsubscribe(retired);
        }
        log("channel ready " + callbackId);
        int cardId = callbackCardId(callbackId);
        if (cardId >= 0) {
            synchronized (NativeSeedlingClient.class) {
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
            Class<?> manager = Class.forName("ig0.n", false, cl);
            Field listener = manager.getDeclaredField("d");
            listener.setAccessible(true);
            if (listener.get(null) == null) return false;
            Object converter = manager.getField("c").get(null);
            Field implementation = converter.getClass().getDeclaredField("a");
            implementation.setAccessible(true);
            return implementation.get(converter) != null;
        } catch (Throwable ignored) {
            // 其他健康版本若混淆名变化，保留原有注入器行为，避免永久卡住清扫。
            return true;
        }
    }

    /**
     * 健康每次重建卡都会拿到新的 cardId；进程被杀或升级安装后旧表项不会再被关闭。
     * 按递增水位补发旧 ID 的逐卡移除，只处理高德包，不碰其他通知。
     * 窗口限制在最近 64 个 ID，避免异常大的计数一次阻塞蓝牙发送队列。
     */
    private static void sweepStaleAmapCards(ClassLoader cl, int currentCardId) {
        Context context = currentApplication();
        if (context == null || cl == null) {
            WORKER.schedule(new Runnable() {
                @Override public void run() { sweepStaleAmapCards(cl, currentCardId); }
            }, 500L, TimeUnit.MILLISECONDS);
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences(CLEANUP_PREFS, Context.MODE_PRIVATE);
        int last = prefs.getInt("amap_card_sweep_through", 63);
        int windowStart = Math.max(64, currentCardId - 64);
        if (last < windowStart - 1) last = windowStart - 1;
        int end = currentCardId - 1;
        if (end <= last) return;
        try {
            Class<?> injector = Class.forName(
                    "com.heytap.health.watch.notification.impl.fluid.external.a", false, cl);
            Object instance = injector.getField("INSTANCE").get(null);
            Method remove = injector.getDeclaredMethod("b", Bundle.class);
            remove.setAccessible(true);
            int firstRemoved = last + 1;
            for (int id = firstRemoved; id <= end; id++) {
                Bundle bundle = new Bundle();
                bundle.putString("sbn_package", dev.ohealth.bridge.fluid.AmapRouteSource.AMAP_PACKAGE);
                bundle.putInt("sbn_id", id);
                remove.invoke(instance, bundle);
            }
            prefs.edit().putInt("amap_card_sweep_through", end).apply();
            log("stale cards removed=" + firstRemoved + ".." + end + " keep=" + currentCardId);
        } catch (Throwable t) {
            log("stale card cleanup unavailable " + t.getClass().getSimpleName());
        }
    }

    private static int hookReceiveAck(ClassLoader cl, XposedInterface xp) {
        try {
            Class<?> impl = Class.forName("pantanal.app.seedling.k", false, cl);
            final Field info = impl.getDeclaredField("c");
            info.setAccessible(true);
            Xp.hookMethod(impl, "onDestroy", new Class<?>[0], new Xp.MethodHook() {
                @Override protected Object before(XposedInterface.Chain c) {
                    try {
                        Object owner = info.get(c.getThisObject());
                        channelDestroyed(callback(owner), owner);
                    } catch (Exception ignored) {}
                    return PROCEED;
                }
            });
            for (Method method : impl.getDeclaredMethods()) {
                if (!"a".equals(method.getName()) || method.getParameterCount() != 2
                        || method.getParameterTypes()[1] != impl) continue;
                ackHook = Xp.hookMethod(method, new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain chain, Object result) {
                        try {
                            Object owner = info.get(chain.getArg(1));
                            String id = callback(owner);
                            Object ui = chain.getArg(0);
                            if (id != null && ui != null) {
                                byte[] data = (byte[]) ui.getClass().getMethod("getData").invoke(ui);
                                if (data != null) handleAck(id, owner, data);
                            }
                        } catch (Exception ignored) {}
                        return result;
                    }
                });
                return ackHook ? 1 : 0;
            }
        } catch (Throwable t) {
            log("ack hook unavailable " + t.getClass().getSimpleName());
        }
        return 0;
    }

    private static void handleAck(String callbackId, Object owner, byte[] payload) {
        Endpoint endpoint;
        synchronized (LIVE) {
            endpoint = LIVE.get(callbackId);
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

    private static void channelDestroyed(String callbackId, Object owner) {
        if (callbackId == null) return;
        String token = null;
        synchronized (LIVE) {
            Endpoint endpoint = LIVE.get(callbackId);
            if (endpoint == null || endpoint.owner != owner) return;
            LIVE.remove(callbackId);
            synchronized (endpoint) {
                endpoint.closed = true;
                token = endpoint.token;
                endpoint.token = null;
            }
        }
        if (token != null) {
            discardPendingAck(token);
            queueUnsubscribe(token);
            schedule(0);
        }
        log("channel destroyed " + callbackId);
    }

    public static synchronized boolean publishNavigation(AmapFluidBridge.NavigationText nav,
            int meters, int seconds, int progress, int mode, boolean ended, JSONObject details,
            byte[] arrow, String stages, int index, String source) {
        if (!channelHook || nav == null) return false;
        try {
            long now = System.currentTimeMillis();
            NavigationData data = new NavigationData(nav.title, nav.detail, meters, seconds,
                    progress, mode, ended, details, arrow, stages, index, source, now);
            boolean same = data.fingerprint.equals(fingerprint) && local != null && local.valid();
            if (same && now - lastSave < 30000 && !pendingWrite) return true;
            String json = same ? local.uiData : data.json;
            long deadline = now + (ended ? 3000L : 120000L);
            boolean recovering = providerDown || pendingWrite;
            // 未送达的清空必须先由 pump 完成，不能在 Provider 仍保留旧实例时直接覆盖。
            Snapshot state = pendingClear ? null : writeProvider(json, deadline);
            if (state == null) {
                // Provider 被冻结时先保存到健康进程本地。已有订阅立即用镜像更新；
                // 首次建卡仍等待 Provider 解冻后写回并触发决策。
                boolean continuing = local != null && local.valid();
                state = new Snapshot(json, continuing ? local.generation + 1 : 1L,
                        continuing ? local.instance : now, deadline, LOCAL);
                pendingWrite = true;
                providerDown = true;
            } else {
                pendingWrite = false;
                providerDown = false;
                if (recovering) umsReconnectNeeded = true;
            }
            remember(state);
            lastSave = now;
            fingerprint = data.fingerprint;
            if (!same) log("snapshot mode=" + mode + " source=" + source + " end=" + ended
                    + " generation=" + state.generation + " provider=" + !pendingWrite);
            schedule(0);
            return true;
        } catch (Throwable t) {
            log("publish failed " + t.getClass().getSimpleName());
            return false;
        }
    }

    public static synchronized void clear() {
        NavigationTransport.resetFeedback();
        pendingWrite = false;
        fingerprint = null;
        remember(null);
        resetLocalFallback(endpoints());
        synchronized (PENDING_ACK) {
            PENDING_ACK.clear();
        }
        Bundle result = call("miumsClear", null);
        pendingClear = result == null;
        providerDown = pendingClear;
        if (!pendingClear) prepareEndpointsForRebind();
        log("cleared pending=" + pendingClear);
    }

    /** 插件创建卡视图时读取当前实例类型；只有活动公共交通快照选择 Lite。 */
    public static boolean activeTransitSnapshot() {
        Bundle state = call("miumsGetState", null);
        if (state == null || !state.getBoolean("active")) return false;
        try {
            String data = state.getString("uiData");
            return data != null && new JSONObject(data).getJSONObject("ui_data").optInt("mode", 0) == 103;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static Bundle call(String method, String arg) {
        return call(method, arg, null);
    }

    private static Bundle call(String method, String arg, Bundle extras) {
        try {
            Context c = currentApplication();
            if (c != null) return c.getContentResolver().call(STATE_URI, method, arg, extras);
        } catch (Exception t) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastProviderFailureLog >= 1000L) {
                lastProviderFailureLog = now;
                log("provider call failed method=" + method + " error=" + t.getClass().getSimpleName());
            }
        }
        return null;
    }

    private static Snapshot writeProvider(String data, long deadline) throws Exception {
        String arg = new JSONObject().put("active", true).put("deadline", deadline)
                .put("uiData", data).toString();
        Bundle b = call("miumsSetState", arg);
        return b != null && b.getBoolean("result", false) && b.getBoolean("active", false)
                ? new Snapshot(b) : null;
    }

    private static final class Snapshot {
        final boolean active;
        final String uiData, source, digest;
        final long generation, instance, deadline;

        Snapshot(Bundle b) {
            this(b.getString("uiData"), b.getLong("generation"), b.getLong("decisionTime"),
                    b.getLong("deadline"), "provider", b.getString("digest", ""));
        }

        Snapshot(String data, long generation, long instance, long deadline, String source) {
            this(data, generation, instance, deadline, source, UmsSubscriptionLedger.digest(data));
        }

        Snapshot(String data, long generation, long instance, long deadline, String source,
                 String digest) {
            this.uiData = data;
            this.generation = generation;
            this.instance = instance;
            this.deadline = deadline;
            this.source = source;
            this.active = valid();
            this.digest = digest == null || digest.isEmpty()
                    ? UmsSubscriptionLedger.digest(data) : digest;
        }

        boolean valid() {
            long ttl = deadline - System.currentTimeMillis();
            return ttl > 0 && ttl <= 125000 && instance > 0 && uiData != null && !uiData.isEmpty();
        }
    }

    private static void remember(Snapshot state) {
        local = state;
        Context context = currentApplication();
        if (context == null) return;
        SharedPreferences.Editor e = context.getSharedPreferences(LOCAL_PREFS, 0).edit().clear();
        if (state != null) e.putString("uiData", state.uiData).putLong("generation", state.generation)
                .putLong("instance", state.instance).putLong("deadline", state.deadline)
                .putString("digest", state.digest);
        e.apply();
    }

    // 只有 Provider 无法访问时才读本地镜像。明确的 inactive 必须覆盖旧镜像。
    private static Snapshot readState(Context context) {
        Snapshot state = local;
        if (!pendingWrite && !pendingClear) {
            Bundle b = call("miumsGetState", null);
            if (b != null) {
                providerDown = false;
                return new Snapshot(b);
            }
            providerDown = true;
        }
        if (state == null && context != null && !pendingClear) {
            SharedPreferences p = context.getSharedPreferences(LOCAL_PREFS, 0);
            state = new Snapshot(p.getString("uiData", null), p.getLong("generation", 0),
                    p.getLong("instance", 0), p.getLong("deadline", 0), LOCAL,
                    p.getString("digest", ""));
        }
        return state != null && state.valid() ? state : new Snapshot(null, 0, 0, 0, "none");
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

    private static List<Endpoint> endpoints() {
        synchronized (LIVE) {
            return new ArrayList<>(LIVE.values());
        }
    }

    private static boolean hasOpenEndpoints() {
        synchronized (LIVE) {
            for (Endpoint endpoint : LIVE.values()) {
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

    private static void flushUnsubscribes() {
        while (true) {
            String token;
            synchronized (PENDING_UNSUBSCRIBE) {
                token = PENDING_UNSUBSCRIBE.isEmpty() ? null : PENDING_UNSUBSCRIBE.get(0);
            }
            if (token == null) return;
            Bundle response = call("miumsUnsubscribe", null, subscriptionExtras(token));
            if (response == null) {
                providerDown = true;
                return;
            }
            synchronized (PENDING_UNSUBSCRIBE) {
                PENDING_UNSUBSCRIBE.remove(token);
            }
        }
    }

    private static void flushAcks() {
        while (true) {
            AckReport report;
            synchronized (PENDING_ACK) {
                report = PENDING_ACK.isEmpty() ? null : PENDING_ACK.get(0);
            }
            if (report == null) return;
            Bundle extras = subscriptionExtras(report.token);
            extras.putLong("generation", report.generation);
            extras.putString("digest", report.digest);
            Bundle response = call("miumsAck", null, extras);
            if (response == null) {
                providerDown = true;
                return;
            }
            synchronized (PENDING_ACK) {
                PENDING_ACK.remove(report);
            }
        }
    }

    private static void register(Endpoint endpoint) {
        boolean eligible;
        synchronized (endpoint) {
            eligible = !endpoint.closed && endpoint.token == null;
        }
        if (!eligible) return;
        Bundle extras = new Bundle();
        extras.putString("session", sessionId());
        extras.putString("subscriber", SUBSCRIBER);
        extras.putString("serviceId", SERVICE_ID);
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
            if (endpoint.closed) return;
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
    private static void prepareEndpointsForRebind() {
        synchronized (LIVE) {
            for (Endpoint endpoint : LIVE.values()) {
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

    private static void closeEndpointsForInactiveState() {
        synchronized (LIVE) {
            for (Endpoint endpoint : LIVE.values()) {
                synchronized (endpoint) {
                    endpoint.closed = true;
                    endpoint.token = null;
                    endpoint.wasRegistered = false;
                    endpoint.grantDigest = null;
                    endpoint.grantSource = null;
                }
            }
        }
        synchronized (PENDING_UNSUBSCRIBE) {
            PENDING_UNSUBSCRIBE.clear();
        }
        synchronized (PENDING_ACK) {
            PENDING_ACK.clear();
        }
        rebindEndpointsToActive = false;
    }

    private static void schedule(long delay) {
        if (!QUEUED.compareAndSet(false, true)) return;
        WORKER.schedule(new Runnable() {
            @Override public void run() {
                QUEUED.set(false);
                pump();
            }
        }, Math.max(0L, delay), TimeUnit.MILLISECONDS);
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
        long scheduleDelay = Long.MAX_VALUE;
        try {
            Context context = currentApplication();
            if (context == null) return;
            Snapshot state;
            boolean providerWasDown = providerDown || pendingWrite;
            synchronized (NativeSeedlingClient.class) {
                if (pendingClear) {
                    Bundle cleared = call("miumsClear", null);
                    if (cleared == null) {
                        providerDown = true;
                    } else {
                        pendingClear = false;
                        providerDown = false;
                        prepareEndpointsForRebind();
                        log("deferred clear delivered");
                    }
                }
                if (!pendingClear && pendingWrite && local != null && local.valid()) {
                    Snapshot back = writeProvider(local.uiData, local.deadline);
                    if (back != null) {
                        remember(back);
                        pendingWrite = false;
                        providerDown = false;
                        umsReconnectNeeded = true;
                        log("provider recovered generation=" + back.generation);
                    } else {
                        providerDown = true;
                    }
                }
                state = readState(context);
                if (!state.valid()) {
                    // 清空尚未送达时保留实时通道，等新导航可继续复用同一原生回调。
                    if (!pendingClear) {
                        closeEndpointsForInactiveState();
                        pendingWrite = false;
                        if (local != null) remember(null);
                        fingerprint = null;
                    }
                    return;
                }
                if (providerWasDown && !providerDown && !pendingWrite) {
                    umsReconnectNeeded = true;
                }
                if (SERVER.equals(state.source) && (local == null
                        || local.generation != state.generation
                        || !state.digest.equals(local.digest)
                        || local.deadline != state.deadline)) {
                    // 健康进程重启后也从 Provider 恢复本地热快照，供暂时失联降级使用。
                    remember(state);
                }
            }

            List<Endpoint> endpoints = endpoints();
            if (rebindEndpointsToActive && SERVER.equals(state.source)
                    && !pendingWrite && !pendingClear && !providerDown) {
                String targetInstanceId = "nav-" + state.instance;
                for (Endpoint endpoint : endpoints) {
                    synchronized (endpoint) {
                        if (endpoint.closed) continue;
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
            boolean online = dev.ohealth.bridge.Targets.isCurrentConnected();
            if (online && !connected) {
                // Provider 失联时也要响应手表重连；先清本地降级确认，当前帧立即补发。
                resetLocalFallback(endpoints);
                umsReconnectNeeded = true;
                log("watch online, local redelivery armed");
            }
            connected = online;
            if (online) {
                boolean ready = watchNotificationReady(sAppCl);
                int keepCardId = -1;
                synchronized (NativeSeedlingClient.class) {
                    if (pendingStaleCleanupCardId >= 0 && ready) {
                        keepCardId = pendingStaleCleanupCardId;
                        pendingStaleCleanupCardId = -1;
                    } else if (pendingStaleCleanupCardId >= 0) {
                        keepCardId = 0;
                    }
                }
                if (keepCardId > 0) {
                    sweepStaleAmapCards(sAppCl, keepCardId);
                } else if (keepCardId == 0) {
                    schedule(500L);
                }
            }
            if (pendingWrite || pendingClear || providerDown) {
                long delay = deliverLocally(context, state, endpoints);
                if (delay != Long.MAX_VALUE) schedule(delay);
                return;
            }

            flushUnsubscribes();
            if (!providerDown) flushAcks();
            if (providerDown) {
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
                Bundle reconnect = call("miumsReconnect", null, subscriptionExtras(null));
                if (reconnect == null) {
                    providerDown = true;
                    long delay = deliverLocally(context, state, endpoints);
                    if (delay != Long.MAX_VALUE) schedule(delay);
                    return;
                }
                umsReconnectNeeded = false;
                resetLocalFallback(endpoints);
                log("watch reconnect redelivery count=" + reconnect.getInt("count", 0));
            }
            if (online && !anyRegisteredEndpoint(endpoints) && elapsed - lastRefresh >= 15000L
                    && System.currentTimeMillis() - state.instance > 5000L) {
                lastRefresh = elapsed;
                Bundle refreshed = call("miumsRefresh", null);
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
                    synchronized (endpoint) {
                        current = !endpoint.closed && token.equals(endpoint.token)
                                && uiData != null && !uiData.isEmpty();
                        if (current) {
                            endpoint.grantGeneration = generation;
                            endpoint.grantDigest = digest;
                            endpoint.grantSource = SERVER;
                        }
                    }
                    if (!current) continue;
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
        } catch (Throwable t) {
            log("inject skipped " + t.getClass().getSimpleName());
        }
    }

    /**
     * Provider 不可达时只服务已经登记过的实时通道，仍执行内容摘要匹配、确认和
     * 同样的退避上限。这里不创建新订阅；恢复后 UMS 账本重新成为唯一依据。
     */
    private static long deliverLocally(Context context, Snapshot state, List<Endpoint> endpoints) {
        long now = SystemClock.elapsedRealtime();
        long nearest = Long.MAX_VALUE;
        for (Endpoint endpoint : endpoints) {
            boolean eligible;
            int attempt;
            synchronized (endpoint) {
                eligible = endpoint.wasRegistered && !endpoint.closed;
            }
            if (!eligible) continue;
            synchronized (endpoint) {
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

    private static void log(String message) {
        Xp.log(TAG, message);
    }
}
