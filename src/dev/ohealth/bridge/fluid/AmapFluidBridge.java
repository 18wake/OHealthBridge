package dev.ohealth.bridge.fluid;

import android.app.Notification;
import dev.ohealth.bridge.miums.NativeSeedlingClient;
import dev.ohealth.bridge.miums.NavigationDelegate;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONException;
import org.json.JSONObject;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.feed.ExternalFeedClient;
import dev.ohealth.bridge.ui.CameraSettings;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;

/** 将高德的导航与行程数据转发为 OPPO 健康 6.11.10 的流体云卡片。 */
public final class AmapFluidBridge {
    /** 供原生 Standard 卡片复用在 D12 绘制汽车、步行或骑行轮廓。 */
    public static byte[] drawNavigationModeIcon(String mode) {
        return FluidTemplateRouter.drawNavModeIconPng(mode);
    }

    private static final String TAG = "OHealthBridge.Amap";
    private static final String AMAP = "com.autonavi.minimap";
    private static final String TAOBAO = "com.taobao.taobao";
    private static final String ROUTE_CHANNEL = "ROUTE_CHANNEL_ID";
    private static final String FOCUS_PARAM = "miui.focus.param";
    private static final String FOCUS_PICTURES = "miui.focus.pics";
    private static final int TURN_ICON_SIZE = 48;
    private static final String FIXED_TITLE = "高德导航";
    private static final int CARD_ID = 0x4f48424e;
    private static final int TAXI_CARD_ID = CARD_ID + 1;
    private static final int TRANSIT_CARD_ID = CARD_ID + 2;
    private static final String NATIVE_DRIVE_KEY = "amap:drive";
    private static final long DRIVE_TIMEOUT_MS = 120_000L;
    private static final long TRIP_TIMEOUT_MS = 1_800_000L;
    private static final long NATIVE_TRANSIT_TIMEOUT_MS = 90_000L;
    private static final long NATIVE_DRIVE_PRIORITY_MS = 15_000L;
    private static final long FOCUS_FALLBACK_DELAY_MS = 1_200L;
    private static final long TRIP_RECEIVER_RETRY_MS = 250L;
    private static final int TRIP_RECEIVER_RETRY_MAX = 24;
    private static final int PROGRESS_COLOR = 0xff009dff;

    private final Method enqueue;
    private final Object removeTarget;
    private final Method remove;
    private final Class<?> transceiver;
    private final boolean enabled;
    private final boolean nativeMode;
    private final boolean nonXiaomiOs;
    private final FocusFluidCards focusCards;
    private boolean cleanupSubmitted;
    private String activeKey;
    private String lastTitle;
    private String lastDetail;
    private String lastSummary;
    private String lastTrip;
    private int lastProgress = -1;
    private byte[] lastTurnIcon;
    private byte[] appIcon;
    private byte[] progressIcon;
    private byte[] driveProgressIcon;
    private String lastConnectId;
    private boolean watchPending;
    private boolean tripReceiverRegistered;
    private int tripReceiverRetryAttempt;
    private boolean packageStopReceiverRegistered;
    private int packageStopRetryAttempt;
    private final Runnable packageStopRetryTask = new Runnable() {
        @Override public void run() {
            registerPackageStopReceiverWhenReady();
        }
    };
    private boolean firstTransitFrame;
    private long lastFocusAt = -DRIVE_TIMEOUT_MS;
    private long lastNativeDriveAt;
    private int nativeDriveType;
    private String lastFocusKey;
    private Runnable pendingFocusTask;
    private int pendingFocusSeq;
    private final AmapNavigationSession nativeSession = new AmapNavigationSession();
    private final Runnable nativeTimer = new Runnable() {
        @Override public void run() {
            queueFocus(new Runnable() { @Override public void run() { tickNative(); } });
        }
    };
    private final NativeStartRetry nativeRetry = new NativeStartRetry();
    private final Runnable nativeRetryTask = new Runnable() {
        @Override public void run() {
            queueFocus(new Runnable() { @Override public void run() { retryNativePublish(); } });
        }
    };
    private final Runnable tripReceiverRetryTask = new Runnable() {
        @Override public void run() {
            registerTripReceiverWhenReady();
        }
    };
    private static final class BaiduPendingGuide {
        final Context context;
        final int cardId;
        final String title;
        final String body;
        final FluidTemplateSpec spec;
        final int level;

        BaiduPendingGuide(Context context, int cardId, String title, String body,
                          FluidTemplateSpec spec, int level) {
            this.context = context;
            this.cardId = cardId;
            this.title = title;
            this.body = body;
            this.spec = spec;
            this.level = level;
        }
    }

    private final NativeStartRetry baiduNativeRetry = new NativeStartRetry();
    private boolean baiduCompatFallback;
    private boolean baiduSeedlingExternalCleaned;
    private int baiduSeedlingLastCardId;
    private BaiduPendingGuide baiduNativePending;
    private final Runnable baiduNativeRetryTask = new Runnable() {
        @Override public void run() {
            queueFocus(new Runnable() { @Override public void run() { retryBaiduNativePublish(); } });
        }
    };
    private AmapNavigationSession.Change nativePending;
    private long nativeRound;
    private long taxiAt = -1;
    private boolean compatTransitFallback;
    private final Map<Integer, TripCard> tripCards = new HashMap<>();
    private Runnable taobaoSeedlingRetryTask;
    private long taobaoSeedlingRetryVersion;
    private Runnable expressPickupRetryTask;
    private long expressPickupRetryVersion;
    private Runnable officialLiteRetryTask;
    private long officialLiteRetryVersion;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile int listenerGeneration;
    private volatile NotificationListenerService listenerService;
    private ExternalFeedSource externalFeedSource;
    private ExternalFeedClient externalFeedClient;
    private boolean externalFeedStarted;
    private int externalFeedRetryAttempt;
    private final Runnable externalFeedRetryTask = new Runnable() {
        @Override public void run() {
            startExternalFeedWhenReady();
        }
    };

    private AmapFluidBridge(Method enqueue, Object removeTarget, Method remove,
                            Class<?> transceiver, boolean enabled, boolean nativeMode,
                            boolean nonXiaomiOs) {
        this.enqueue = enqueue;
        this.removeTarget = removeTarget;
        this.remove = remove;
        this.transceiver = transceiver;
        this.enabled = enabled;
        this.nativeMode = nativeMode;
        this.nonXiaomiOs = nonXiaomiOs;
        this.focusCards = new FocusFluidCards(enabled, nativeMode, removeTarget, remove);
        if (enabled && nativeMode && nonXiaomiOs) {
            this.externalFeedSource = new ExternalFeedSource(this);
            this.externalFeedClient = new ExternalFeedClient(this.externalFeedSource);
        }
    }

    private static boolean readNonXiaomiOs(Context context) {
        try {
            Boolean remote = CameraSettings.read(context, "non_xiaomi_os_enabled");
            if (remote != null) {
                return remote;
            }
        } catch (Throwable ignored) {
        }
        try {
            return Config.get().nonXiaomiOs;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void install(ClassLoader cl, XposedInterface xp, boolean enabled) {
        install(cl, xp, enabled, true);
    }

    /** 高德原生消息优先，通知仅作备用（统一纯 MiUMS 通道）。 */
    public static void installNative(ClassLoader cl, XposedInterface xp) {
        install(cl, xp, true, true);
    }

    private static void install(ClassLoader cl, XposedInterface xp, boolean enabled,
                                boolean nativeMode) {
        try {
            Object[] removeRes = OHealthCompat.resolveDoRemove(cl);
            Method enqueue = null;
            try {
                Method worker = FluidMethods.resolve(cl, "enqueue",
                        "com.heytap.health.watch.notification.impl.module.k", "b", void.class, Runnable.class);
                if (java.lang.reflect.Modifier.isStatic(worker.getModifiers())) enqueue = worker;
            } catch (Throwable ignored) {
            }
            Class<?> transceiver = null;
            try {
                dev.ohealth.bridge.CoreDexResolver.Targets dex = Targets.coreDex();
                String transceiverName = (dex != null && !dex.fluidTransceiverClass.isEmpty())
                        ? dex.fluidTransceiverClass
                        : "ig0.n";
                transceiver = Xp.findClass(transceiverName);
            } catch (Throwable ignored) {
            }
            boolean nonXiaomiOs = readNonXiaomiOs(Targets.appContext());
            AmapFluidBridge bridge = new AmapFluidBridge(
                    enqueue,
                    removeRes == null ? null : removeRes[0], removeRes == null ? null : (Method) removeRes[1],
                    transceiver, enabled, nativeMode, nonXiaomiOs);
            if (enabled) {
                bridge.registerTripReceiverWhenReady();
                bridge.registerPackageStopReceiverWhenReady();
                if (bridge.externalFeedClient != null) {
                    bridge.startExternalFeedWhenReady();
                }
            }
            Class<?> listener = Xp.findClass(
                    "com.heytap.health.watch.commonnotification.HeytapNotificationListenerService");
            boolean posted = enabled && Xp.hookMethod(listener, "onNotificationPosted",
                    new Class<?>[]{StatusBarNotification.class, NotificationListenerService.RankingMap.class},
                    new Xp.MethodHook() {
                        @Override
                        protected Object before(XposedInterface.Chain chain) {
                            NotificationListenerService service =
                                    (NotificationListenerService) chain.getThisObject();
                            bridge.listenerService = service;
                            StatusBarNotification sbn = (StatusBarNotification) chain.getArg(0);
                            if (sbn == null) {
                                return PROCEED;
                            }
                            if (bridge.externalFeedSource != null
                                    && bridge.externalFeedSource.shouldSuppressNativeSbn(sbn)) {
                                return null;
                            }
                            return bridge.handlePostedSbn(service, sbn);
                        }
                    });
            boolean removed = enabled && bridge.hookRemoved(listener, false);
            if (enabled) {
                bridge.hookRemoved(NotificationListenerService.class, true);
            }
            boolean connected = Xp.hookMethod(listener, "onListenerConnected",
                    new Class<?>[0], new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            NotificationListenerService service =
                                    (NotificationListenerService) chain.getThisObject();
                            bridge.listenerService = service;
                            int generation = ++bridge.listenerGeneration;
                            if (bridge.enabled) {
                                bridge.registerTripReceiver(service.getApplicationContext());
                                bridge.registerPackageStopReceiver(service.getApplicationContext());
                                if (bridge.externalFeedClient != null) {
                                    bridge.startExternalFeed(service.getApplicationContext());
                                    bridge.externalFeedClient.requestFullResync();
                                }
                            }
                            bridge.replayActiveNavigation(service, generation, 0);
                            if (bridge.enabled) {
                                BaiduTransitBridge.install(service, bridge);
                            }
                            if ((bridge.enabled && bridge.nativeMode)
                                    || bridge.focusCards.needsReplay(service)
                                    || bridge.hasBaiduGuide(service)) {
                                bridge.replayFocusCards(service, generation, 0);
                            }
                            return result;
                        }
                    });
            record("hooks posted=" + posted + " removed=" + removed + " connected=" + connected
                    + " non_xiaomi_os=" + nonXiaomiOs);
        } catch (Throwable t) {
            record("hook_failed " + t.getClass().getSimpleName());
        }
    }

    private Object handlePostedSbn(Context context, StatusBarNotification sbn) {
        if (nativeMode && TAOBAO.equals(sbn.getPackageName())) {
            try {
                if (TaobaoSeedlingChannel.handle(context, sbn)) {
                    scheduleTaobaoSeedlingRetry();
                    return null;
                }
            } catch (Throwable t) {
                recordTaobaoFailure(t);
            }
        }
        if (AMAP.equals(sbn.getPackageName())) {
            updated(sbn, false);
            return hasAmapFocusParam(sbn)
                    || (nativeMode && isNativeHandledAmap(sbn))
                    ? null : Xp.MethodHook.PROCEED;
        }
        if (nativeMode && "com.miui.voiceassist".equals(sbn.getPackageName())) {
            Notification vn = sbn.getNotification();
            if (vn != null && ExpressPickupChannel.isTransientVoiceAssistState(vn.extras)) {
                return null;
            }
        }
        if (nativeMode && ExpressPickupData.isCandidatePackage(sbn.getPackageName())) {
            try {
                if (ExpressPickupChannel.handle(context, sbn)) {
                    try {
                        focusCards.withdrawByKeyAndCode(
                                context, sbn.getKey(),
                                ExpressPickupChannel.activeCodeForKey(sbn.getKey()));
                    } catch (Throwable ignored) {
                    }
                    scheduleExpressPickupRetry();
                    return null;
                }
            } catch (Throwable t) {
                recordExpressPickupFailure(t);
            }
        }
        if (nativeMode && OfficialLiteSeedlingData.isCandidatePackage(sbn.getPackageName())) {
            try {
                if (OfficialLiteSeedlingChannel.handle(context, sbn)) {
                    scheduleOfficialLiteRetry();
                    return null;
                }
            } catch (Throwable t) {
                recordOfficialLiteFailure(t);
            }
        }
        if (focusCards.accepts(sbn)) {
            try {
                if (focusCards.tryHandlePosted(
                        context, sbn, readyConnectId())) {
                    return null;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                recordFocusFailure(e);
            }
        }
        return Xp.MethodHook.PROCEED;
    }

    private synchronized void startExternalFeedWhenReady() {
        if (!enabled || !nativeMode || !nonXiaomiOs || externalFeedStarted || externalFeedClient == null) {
            return;
        }
        Context context = Targets.appContext();
        if (context != null) {
            startExternalFeed(context);
            if (externalFeedStarted) {
                externalFeedRetryAttempt = 0;
                return;
            }
        }
        if (externalFeedRetryAttempt >= TRIP_RECEIVER_RETRY_MAX) {
            record("external_feed_unavailable");
            return;
        }
        externalFeedRetryAttempt++;
        mainHandler.removeCallbacks(externalFeedRetryTask);
        mainHandler.postDelayed(externalFeedRetryTask, TRIP_RECEIVER_RETRY_MS);
    }

    private synchronized void startExternalFeed(Context context) {
        if (externalFeedStarted || context == null || externalFeedClient == null) {
            return;
        }
        externalFeedClient.start(context);
        externalFeedStarted = true;
        mainHandler.removeCallbacks(externalFeedRetryTask);
        record("external_feed_started");
    }

    void onExternalNotificationPosted(StatusBarNotification sbn) {
        if (!enabled || sbn == null) {
            return;
        }
        Context ctx = listenerService != null ? listenerService : Targets.appContext();
        if (ctx != null) {
            handlePostedSbn(ctx, sbn);
        }
    }

    void onExternalNotificationRemoved(StatusBarNotification sbn) {
        if (!enabled || sbn == null) {
            return;
        }
        Context ctx = listenerService != null ? listenerService : Targets.appContext();
        if (ctx != null) {
            bridgeRemoved(ctx, listenerService, sbn);
        }
    }

    void onExternalAmapScene(AmapSceneData scene) {
        if (enabled && nativeMode && scene != null) {
            directNative(scene, SystemClock.elapsedRealtime());
        }
    }

    private StatusBarNotification[] activeNotifications(NotificationListenerService service) {
        StatusBarNotification[] active = service.getActiveNotifications();
        if (externalFeedSource == null) {
            return active;
        }
        return externalFeedSource.mergeActiveNotifications(active);
    }

    private boolean hookRemoved(Class<?> listenerClass, boolean restricted) {
        boolean any = false;
        Class<?>[][] sigs = {
                new Class<?>[]{StatusBarNotification.class},
                new Class<?>[]{StatusBarNotification.class, NotificationListenerService.RankingMap.class},
                new Class<?>[]{StatusBarNotification.class, NotificationListenerService.RankingMap.class, int.class},
        };
        for (Class<?>[] sig : sigs) {
            boolean ok = Xp.hookMethod(listenerClass, "onNotificationRemoved", sig, new Xp.MethodHook() {
                @Override
                protected Object after(XposedInterface.Chain chain, Object result) {
                    Object self = chain.getThisObject();
                    if (restricted && (self == null
                            || !self.getClass().getName().startsWith("com.heytap.health"))) {
                        return result;
                    }
                    if (self instanceof NotificationListenerService) {
                        bridgeRemoved((NotificationListenerService) self,
                                (StatusBarNotification) chain.getArg(0));
                    }
                    return result;
                }
            });
            if (ok) {
                any = true;
            }
        }
        return any;
    }

    private void bridgeRemoved(NotificationListenerService service, StatusBarNotification sbn) {
        bridgeRemoved(service, service, sbn);
    }

    private void bridgeRemoved(Context context, NotificationListenerService nls, StatusBarNotification sbn) {
        if (sbn == null || !enabled) {
            return;
        }
        if (AMAP.equals(sbn.getPackageName())) {
            updated(sbn, true);
        } else {
            if (nativeMode && TAOBAO.equals(sbn.getPackageName())) {
                try {
                    TaobaoSeedlingChannel.remove(context, sbn.getKey());
                } catch (Throwable t) {
                    recordTaobaoFailure(t);
                }
            }
            if (nativeMode && ExpressPickupData.isCandidatePackage(sbn.getPackageName())) {
                try {
                    if (!ExpressPickupChannel.remove(context, sbn.getKey())) {
                        scheduleRemovedReconcile(nls != null ? nls : listenerService);
                    }
                } catch (Throwable t) {
                    recordExpressPickupFailure(t);
                }
            }
            if (nativeMode && OfficialLiteSeedlingData.isCandidatePackage(sbn.getPackageName())) {
                try {
                    if (!OfficialLiteSeedlingChannel.remove(context, sbn.getKey())) {
                        scheduleRemovedReconcile(nls != null ? nls : listenerService);
                    }
                } catch (Throwable t) {
                    recordOfficialLiteFailure(t);
                }
            }
            if (focusCards.accepts(sbn)) {
                queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            focusCards.handleRemoved(context, sbn);
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            recordFocusFailure(e);
                        }
                    }
                });
            }
        }
    }

    private synchronized void registerTripReceiverWhenReady() {
        if (!enabled || tripReceiverRegistered || Build.VERSION.SDK_INT < 34) {
            return;
        }
        Context context = Targets.appContext();
        if (context != null) {
            registerTripReceiver(context);
            if (tripReceiverRegistered) {
                tripReceiverRetryAttempt = 0;
                return;
            }
        }
        if (tripReceiverRetryAttempt >= TRIP_RECEIVER_RETRY_MAX) {
            record("trip_receiver_unavailable");
            return;
        }
        tripReceiverRetryAttempt++;
        mainHandler.removeCallbacks(tripReceiverRetryTask);
        mainHandler.postDelayed(tripReceiverRetryTask, TRIP_RECEIVER_RETRY_MS);
    }

    private synchronized void registerTripReceiver(Context context) {
        if (tripReceiverRegistered || context == null || Build.VERSION.SDK_INT < 34) {
            return;
        }
        try {
            context.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context receiverContext, Intent intent) {
                    if (!AmapSceneSource.ACTION.equals(intent.getAction()) || !AMAP.equals(getSentFromPackage())) {
                        return;
                    }
                    try {
                        if (getSentFromUid() != receiverContext.getPackageManager().getPackageUid(AMAP, 0)) {
                            return;
                        }
                    } catch (PackageManager.NameNotFoundException e) {
                        return;
                    }
                    int type = intent.getIntExtra("type", -1);
                    if (!AmapSceneData.supports(type)) {
                        return;
                    }
                    long sent = intent.getLongExtra("sent_at", SystemClock.elapsedRealtime());
                    JSONObject details = null;
                    String meta = intent.getStringExtra("details");
                    if (meta != null) {
                        if (meta.length() > 2048) return;
                        try { details = new JSONObject(meta); } catch (JSONException ignored) { return; }
                    }
                    AmapSceneData event = new AmapSceneData(type, intent.getBooleanExtra("end", false),
                            intent.getStringExtra("title"), intent.getStringExtra("body"),
                            intent.getIntExtra("meters", -1), intent.getIntExtra("seconds", -1),
                            intent.getIntExtra("percent", -1), intent.getByteArrayExtra("arrow"),
                            intent.getStringExtra("transit_nodes"), intent.getIntExtra("transit_index", -1), details);
                    noteFirstTransitFrame(event);
                    if (event.end) {
                        record("amap_trip_end type=" + type);
                    }
                    queueFocus(new Runnable() {
                        @Override
                        public void run() {
                            if (nativeMode) directNative(event, sent);
                            else if (type != AmapSceneSource.WALK && type != AmapSceneSource.RIDE) applyNativeTrip(event);
                        }
                    });
                }
            }, new IntentFilter(AmapSceneSource.ACTION), Context.RECEIVER_EXPORTED);
            tripReceiverRegistered = true;
            mainHandler.removeCallbacks(tripReceiverRetryTask);
            record("trip_receiver_ready");
        } catch (RuntimeException e) {
            recordFocusFailure(e);
        }
    }

    private synchronized void noteFirstTransitFrame(AmapSceneData event) {
        if (firstTransitFrame || event.type != AmapSceneSource.TRANSIT) {
            return;
        }
        firstTransitFrame = true;
        record("amap_transit_first type=" + event.type + " end=" + event.end);
    }

    private synchronized void directNative(AmapSceneData event, long sent) {
        long now = SystemClock.elapsedRealtime();
        if (AmapSceneData.isTaxi(event.type)) {
            if (now - sent > AmapNavigationSession.SOURCE_TIMEOUT || sent < taxiAt) return;
            taxiAt = sent;
            try {
                if (OfficialLiteSeedlingChannel.handleAmapTaxiScene(event, null, null)) {
                    if (tripCards.containsKey(TAXI_CARD_ID)) {
                        withdrawTrip(TAXI_CARD_ID, true);
                    }
                    scheduleOfficialLiteRetry();
                }
            } catch (ReflectiveOperationException | RuntimeException e) { recordFocusFailure(e); }
            return;
        }
        AmapNavigationSession.Change change = nativeSession.receive(event, sent, now);
        boolean startingTransit = event.type == AmapSceneSource.TRANSIT && !event.end
                && change != null && change.round != nativeRound;
        publishNative(change);
        if (startingTransit) {
            record("amap_transit_start queue_ms=" + (now - sent)
                    + " publish_ms=" + (SystemClock.elapsedRealtime() - now)
                    + " retry=" + (nativePending != null));
        }
    }

    private synchronized void tickNative() {
        publishNative(nativeSession.tick(SystemClock.elapsedRealtime()));
    }

    private synchronized void nativeNotice(String key, AmapSceneData candidate) {
        nativeNotice(key, candidate, false);
    }

    private synchronized void nativeNotice(String key, AmapSceneData candidate, boolean navNotification) {
        long now = SystemClock.elapsedRealtime();
        if (candidate == null) {
            nativeSession.removed(key, navNotification, now);
            publishNative(null);
        } else {
            publishNative(nativeSession.notification(key, candidate, now));
        }
    }

    private synchronized void retryNativePublish() {
        AmapNavigationSession.Change pending = nativePending;
        if (pending != null) publishNative(pending);
    }

    private void cancelNativeRetry() {
        nativePending = null;
        nativeRetry.reset();
        mainHandler.removeCallbacks(nativeRetryTask);
    }

    private synchronized void publishNative(AmapNavigationSession.Change change) {
        long now = SystemClock.elapsedRealtime();
        mainHandler.removeCallbacks(nativeTimer);
        long due = nativeSession.nextAt();
        if (due != Long.MAX_VALUE) mainHandler.postDelayed(nativeTimer,
                Math.max(1L, due - now));
        if (change == null) return;
        AmapSceneData t = change.trip;
        if (t == null || nativeRound != change.round) {
            cancelNativeRetry();
            if (nativeRound != 0) NavigationDelegate.clear();
            nativeRound = t == null ? 0L : change.round;
            if (t == null) return;
        }
        NavigationText nav = new NavigationText(t.title, t.body,
                NavigationText.compactSummary(t.title, t.body), "", "");
        String source = change.fallback ? "focus" : t.details == null ? "wearable"
                : t.details.optString("source", "wearable");
        if (NavigationDelegate.publish(nav, t.meters, t.seconds, t.percent,
                t.type, t.end, t.details, t.arrow, t.transitNodes, t.transitIndex, source)) {
            boolean recovered = nativePending != null;
            cancelNativeRetry();
            if (recovered) Xp.log(TAG, "native_start_recovered");
            return;
        }
        // Provider 被冻结时保留原生会话并投递最新帧；结束/撤销帧绝不进入启动重试。
        boolean firstFailure = nativePending == null;
        if (!t.end) {
            nativePending = change;
            if (nativeRetry.arm(now)) {
                if (firstFailure) Xp.log(TAG, "native_start_retry");
                mainHandler.removeCallbacks(nativeRetryTask);
                long delay = nativeRetry.nextDelay(now);
                if (delay >= 0L) mainHandler.postDelayed(nativeRetryTask, delay);
                return;
            }
        }
        cancelNativeRetry();
    }

    private void applyNativeTrip(AmapSceneData event) {
        if (AmapSceneData.isTaxi(event.type)) {
            if (OfficialLiteSeedlingChannel.handleAmapTaxiScene(event, null, null)) {
                scheduleOfficialLiteRetry();
            }
        }
    }

    private synchronized void registerPackageStopReceiverWhenReady() {
        if (!enabled || packageStopReceiverRegistered) {
            return;
        }
        Context context = Targets.appContext();
        if (context != null) {
            registerPackageStopReceiver(context);
            if (packageStopReceiverRegistered) {
                packageStopRetryAttempt = 0;
                return;
            }
        }
        if (packageStopRetryAttempt >= TRIP_RECEIVER_RETRY_MAX) {
            record("package_stop_receiver_unavailable");
            return;
        }
        packageStopRetryAttempt++;
        mainHandler.removeCallbacks(packageStopRetryTask);
        mainHandler.postDelayed(packageStopRetryTask, TRIP_RECEIVER_RETRY_MS);
    }

    private synchronized void registerPackageStopReceiver(Context context) {
        if (packageStopReceiverRegistered || context == null) {
            return;
        }
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_RESTARTED);
            filter.addDataScheme("package");
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context receiverContext, Intent intent) {
                    if (intent == null || !Intent.ACTION_PACKAGE_RESTARTED.equals(intent.getAction())) {
                        return;
                    }
                    Uri data = intent.getData();
                    String pkg = data == null ? null : data.getSchemeSpecificPart();
                    if (!AMAP.equals(pkg)) {
                        return;
                    }
                    record("amap_package_restarted");
                    queueFocus(new Runnable() {
                        @Override
                        public void run() {
                            handleAmapForceStopped();
                        }
                    });
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                context.registerReceiver(receiver, filter);
            }
            packageStopReceiverRegistered = true;
            mainHandler.removeCallbacks(packageStopRetryTask);
            record("package_stop_receiver_ready");
        } catch (RuntimeException e) {
            recordFocusFailure(e);
        }
    }

    private synchronized void handleAmapForceStopped() {
        if (externalFeedSource != null) {
            externalFeedSource.clearPackageOnForceStop(AMAP);
        }
        if (nativeMode) {
            cancelNativeRetry();
            publishNative(nativeSession.forceStopped(SystemClock.elapsedRealtime()));
            OfficialLiteSeedlingChannel.clearAmapTaxi(null);
            return;
        }
        cancelPendingFocus();
        lastFocusKey = null;
        try {
            if (NATIVE_DRIVE_KEY.equals(activeKey)) {
                withdrawNavigation(NATIVE_DRIVE_KEY);
            }
            if (tripCards.containsKey(TRANSIT_CARD_ID)) {
                withdrawTrip(TRANSIT_CARD_ID, true);
            }
            if (tripCards.containsKey(TAXI_CARD_ID)) {
                withdrawTrip(TAXI_CARD_ID, true);
            }
        } catch (ReflectiveOperationException e) {
            recordFocusFailure(e);
        }
    }

    private void expireNativeDrive() {
        if (!NATIVE_DRIVE_KEY.equals(activeKey)) {
            return;
        }
        long remaining = DRIVE_TIMEOUT_MS - (SystemClock.elapsedRealtime() - lastNativeDriveAt);
        if (remaining > 0) {
            scheduleTripExpiry(CARD_ID, remaining);
            return;
        }
        try {
            withdrawNavigation(NATIVE_DRIVE_KEY);
        } catch (ReflectiveOperationException e) {
            recordFocusFailure(e);
        }
    }

    private void expireTrip(int id) {
        TripCard card = tripCards.get(id);
        if (card == null) {
            return;
        }
        long remaining = tripTimeoutMs(id) - (SystemClock.elapsedRealtime() - card.updated);
        if (remaining > 0) {
            scheduleTripExpiry(id, remaining);
            return;
        }
        try {
            withdrawTrip(id);
        } catch (ReflectiveOperationException e) {
            recordFocusFailure(e);
        }
    }

    private long tripTimeoutMs(int id) {
        return nativeMode && id == TRANSIT_CARD_ID ? NATIVE_TRANSIT_TIMEOUT_MS : TRIP_TIMEOUT_MS;
    }

    private void withdrawTrip(int id) throws ReflectiveOperationException {
        withdrawTrip(id, false);
    }

    private void withdrawTrip(int id, boolean forceRemove) throws ReflectiveOperationException {
        if (tripCards.containsKey(id)) {
            remove.invoke(removeTarget, cardIdentity(id));
            tripCards.remove(id);
            record(id == TRANSIT_CARD_ID ? "transit_withdrawn" : "taxi_withdrawn");
        } else if (forceRemove && readyConnectId() != null) {
            remove.invoke(removeTarget, cardIdentity(id));
            record(id == TRANSIT_CARD_ID ? "transit_withdrawn_forced" : "taxi_withdrawn_forced");
        }
    }

    private void scheduleTripExpiry(int id, long delay) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        if (id == CARD_ID) {
                            expireNativeDrive();
                        } else {
                            expireTrip(id);
                        }
                    }
                });
            }
        }, delay);
    }

    private static final class TripCard {
        final AmapSceneData trip;
        final String connection;
        String notificationKey;
        long updated;
        final boolean taxiPickup1MinAlerted;
        final boolean taxiArrivedAlerted;
        final boolean taxiTrip3MinAlerted;

        final int focusFingerprint;

        TripCard(AmapSceneData trip, String notificationKey, String connection, long updated,
                 int focusFingerprint, boolean taxiPickup1MinAlerted, boolean taxiArrivedAlerted,
                 boolean taxiTrip3MinAlerted) {
            this.focusFingerprint = focusFingerprint;
            this.trip = trip;
            this.notificationKey = notificationKey;
            this.connection = connection;
            this.updated = updated;
            this.taxiPickup1MinAlerted = taxiPickup1MinAlerted;
            this.taxiArrivedAlerted = taxiArrivedAlerted;
            this.taxiTrip3MinAlerted = taxiTrip3MinAlerted;
        }
    }

    private void replayFocusCards(NotificationListenerService service, int generation, int attempt) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (generation != listenerGeneration) {
                    return;
                }
                queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        if (generation != listenerGeneration) {
                            return;
                        }
                        try {
                            StatusBarNotification[] active = null;
                            Set<String> taobaoHandled = Collections.emptySet();
                            long taobaoEpochAfter = 0L;
                            long expressEpochAfter = 0L;
                            long officialEpochAfter = 0L;
                            if (nativeMode) {
                                long taobaoEpoch = TaobaoSeedlingChannel.eventEpoch();
                                long expressEpoch = ExpressPickupChannel.eventEpoch();
                                long officialEpoch = OfficialLiteSeedlingChannel.eventEpoch();
                                active = activeNotifications(service);
                                if (active == null) {
                                    if (attempt < 14) {
                                        replayFocusCards(service, generation, attempt + 1);
                                    }
                                    return;
                                }
                                TaobaoSeedlingChannel.ReplayResult replay =
                                        replayTaobaoSeedlings(service, active, taobaoEpoch);
                                if (replay == null) {
                                    // A real notification arrived after the epoch was
                                    // captured: this snapshot is stale.  Drop the whole
                                    // pass instead of replaying old keys over newer state.
                                    if (attempt < 14) {
                                        replayFocusCards(service, generation, attempt + 1);
                                    }
                                    return;
                                }
                                ExpressPickupChannel.ReplayResult expressReplay =
                                        replayExpressPickups(service, active, expressEpoch);
                                if (expressReplay == null) {
                                    if (attempt < 14) {
                                        replayFocusCards(service, generation, attempt + 1);
                                    }
                                    return;
                                }
                                OfficialLiteSeedlingChannel.ReplayResult officialReplay =
                                        replayOfficialLites(service, active, officialEpoch);
                                if (officialReplay == null) {
                                    if (attempt < 14) {
                                        replayFocusCards(service, generation, attempt + 1);
                                    }
                                    return;
                                }
                                Set<String> combined = new HashSet<String>(replay.handled);
                                combined.addAll(expressReplay.handled);
                                combined.addAll(officialReplay.handled);
                                taobaoHandled = combined;
                                taobaoEpochAfter = replay.epoch;
                                expressEpochAfter = expressReplay.epoch;
                                officialEpochAfter = officialReplay.epoch;
                            }
                            String connection = readyConnectId();
                            if (connection == null && !nativeMode) {
                                if (attempt < 14) {
                                    replayFocusCards(service, generation, attempt + 1);
                                }
                                return;
                            }
                            if (active == null) {
                                active = activeNotifications(service);
                            }
                            if (connection != null
                                    && hasBaiduGuide(service) && !BaiduTransitBridge.isActive()) {
                                if (nativeMode && BaiduSeedlingChannel.isReady()) {
                                    if (active != null && hasActiveBaiduNavNotification(active)) {
                                        Xp.log(TAG, "baidu nav notification still active on restart, keep seedling state");
                                    } else {
                                        BaiduSeedlingChannel.clearIfNotPage(BaiduSeedlingData.PAGE_TAXI_PROGRESS);
                                        clearLegacyBaiduGuideState(service);
                                    }
                                } else {
                                    removeAllBaiduGuides(service);
                                }
                            } else if (connection != null && BaiduTransitBridge.isActive()) {
                                BaiduTransitBridge.replayActiveIfNeeded();
                            }
                            if (active != null) {
                                if (connection != null) {
                                    focusCards.replay(service,
                                            excludeTaobaoSeedlings(service, nativeMode,
                                                    active, taobaoHandled), connection);
                                }
                                if (nativeMode) {
                                    final StatusBarNotification[] reconcileSnapshot = active;
                                    final long reconcileEpoch = taobaoEpochAfter;
                                    final long reconcileExpressEpoch = expressEpochAfter;
                                    final long reconcileOfficialEpoch = officialEpochAfter;
                                    final boolean[] reconciled = new boolean[1];
                                    if (!TaobaoSeedlingChannel.runIfEpochCurrent(reconcileEpoch,
                                            new Runnable() {
                                                @Override
                                                public void run() {
                                                    ExpressPickupChannel.runIfEpochCurrent(
                                                            reconcileExpressEpoch,
                                                            new Runnable() {
                                                                @Override
                                                                public void run() {
                                                                    reconciled[0] = OfficialLiteSeedlingChannel.runIfEpochCurrent(
                                                                            reconcileOfficialEpoch,
                                                                            new Runnable() {
                                                                                @Override
                                                                                public void run() {
                                                                                    reconcileSeedlingNotifications(
                                                                                            reconcileSnapshot, true);
                                                                                }
                                                                            });
                                                                }
                                                            });
                                                }
                                            }) || !reconciled[0]) {
                                        if (attempt < 14) {
                                            replayFocusCards(service, generation, attempt + 1);
                                        }
                                        return;
                                    }
                                } else {
                                    reconcileSeedlingNotifications(active, true);
                                }
                            }
                            if (active != null || nativeMode) {
                                // Native renewal must not depend on a compatibility
                                // connection.  This is the only scheduling point for
                                // this pass, so it cannot install duplicate tasks.
                                scheduleNotificationKeepalive(service, generation);
                            }
                            if (shouldRetryCompatibilityReplay(
                                    nativeMode, connection, attempt)) {
                                // Native replay above already ran and the single
                                // keepalive was scheduled.  Retry only the other
                                // businesses' compatibility replay when the watch
                                // connection becomes ready; never republish or
                                // reschedule the native seedlings in this chain.
                                retryCompatibilityReplay(service, generation,
                                        attempt + 1, taobaoHandled);
                            }
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            recordFocusFailure(e);
                        }
                    }
                });
            }
        }, 1500L);
    }

    private static final long NOTIFICATION_KEEPALIVE_MS = 10L * 60L * 1000L;
    private Runnable notificationKeepaliveTask;

    private static void reconcileSeedlingNotifications(StatusBarNotification[] active, boolean renew) {
        if (active == null) {
            return;
        }
        ArrayList<String> keys = new ArrayList<String>(active.length);
        for (StatusBarNotification sbn : active) {
            if (sbn != null && sbn.getKey() != null && !sbn.getKey().isEmpty()) {
                keys.add(sbn.getKey());
            }
        }
        NativeSeedlingClient.reconcileActiveNotifications(keys, renew);
    }

    static boolean shouldRetryCompatibilityReplay(boolean nativeMode,
                                                  String connection, int attempt) {
        return nativeMode && connection == null && attempt < 14;
    }

    static boolean runKeepaliveReconcile(long capturedEpoch, boolean nativeMode,
                                         Runnable reconcile) {
        if (!nativeMode) {
            reconcile.run();
            return true;
        }
        return TaobaoSeedlingChannel.runIfEpochCurrent(capturedEpoch, reconcile);
    }

    private void retryCompatibilityReplay(final NotificationListenerService service,
                                          final int generation, final int attempt,
                                          final Set<String> taobaoHandled) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (generation != listenerGeneration) {
                    return;
                }
                queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        if (generation != listenerGeneration) {
                            return;
                        }
                        try {
                            String connection = readyConnectId();
                            if (connection == null) {
                                if (shouldRetryCompatibilityReplay(
                                        nativeMode, connection, attempt)) {
                                    retryCompatibilityReplay(service, generation,
                                            attempt + 1, taobaoHandled);
                                }
                                return;
                            }
                            StatusBarNotification[] active = activeNotifications(service);
                            if (active != null) {
                                focusCards.replay(service,
                                        excludeTaobaoSeedlings(service, nativeMode,
                                                active, taobaoHandled),
                                        connection);
                            } else if (attempt < 14) {
                                retryCompatibilityReplay(service, generation,
                                        attempt + 1, taobaoHandled);
                            }
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            recordFocusFailure(e);
                        }
                    }
                });
            }
        }, 1500L);
    }

    private void scheduleRemovedReconcile(final NotificationListenerService service) {
        if (!nativeMode || service == null) {
            return;
        }
        queueFocus(new Runnable() {
            @Override
            public void run() {
                if (!nativeMode) {
                    return;
                }
                try {
                    final long capturedEpoch = TaobaoSeedlingChannel.eventEpoch();
                    final long capturedExpressEpoch = ExpressPickupChannel.eventEpoch();
                    final long capturedOfficialEpoch = OfficialLiteSeedlingChannel.eventEpoch();
                    final StatusBarNotification[] active = activeNotifications(service);
                    if (active == null) {
                        return;
                    }
                    runKeepaliveReconcile(capturedEpoch, nativeMode, new Runnable() {
                        @Override
                        public void run() {
                            ExpressPickupChannel.runIfEpochCurrent(
                                    capturedExpressEpoch,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            OfficialLiteSeedlingChannel.runIfEpochCurrent(
                                                    capturedOfficialEpoch,
                                                    new Runnable() {
                                                        @Override
                                                        public void run() {
                                                            reconcileSeedlingNotifications(active, false);
                                                        }
                                                    });
                                        }
                                    });
                        }
                    });
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private void scheduleNotificationKeepalive(final NotificationListenerService service, final int generation) {
        if (notificationKeepaliveTask != null) {
            mainHandler.removeCallbacks(notificationKeepaliveTask);
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                if (generation != listenerGeneration) {
                    return;
                }
                queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        if (generation != listenerGeneration) {
                            return;
                        }
                        try {
                            final long capturedEpoch = nativeMode
                                    ? TaobaoSeedlingChannel.eventEpoch() : 0L;
                            final long capturedExpressEpoch = nativeMode
                                    ? ExpressPickupChannel.eventEpoch() : 0L;
                            final long capturedOfficialEpoch = nativeMode
                                    ? OfficialLiteSeedlingChannel.eventEpoch() : 0L;
                            StatusBarNotification[] active = activeNotifications(service);
                            if (active != null) {
                                final StatusBarNotification[] reconcileActive = active;
                                final boolean[] ranExpress = new boolean[1];
                                if (runKeepaliveReconcile(capturedEpoch, nativeMode,
                                        new Runnable() {
                                            @Override
                                            public void run() {
                                                if (nativeMode) {
                                                    ExpressPickupChannel.runIfEpochCurrent(
                                                            capturedExpressEpoch,
                                                            new Runnable() {
                                                                @Override
                                                                public void run() {
                                                                    ranExpress[0] = OfficialLiteSeedlingChannel.runIfEpochCurrent(
                                                                            capturedOfficialEpoch,
                                                                            new Runnable() {
                                                                                @Override
                                                                                public void run() {
                                                                                    reconcileSeedlingNotifications(
                                                                                            reconcileActive, true);
                                                                                }
                                                                            });
                                                                }
                                                            });
                                                } else {
                                                    ranExpress[0] = true;
                                                    reconcileSeedlingNotifications(
                                                            reconcileActive, true);
                                                }
                                            }
                                        }) && ranExpress[0]) {
                                    if (nativeMode && BaiduSeedlingChannel.isReady()
                                            && !BaiduTransitBridge.isActive()
                                            && !hasActiveBaiduNavNotification(active)) {
                                        BaiduSeedlingChannel.clearIfNotPage(BaiduSeedlingData.PAGE_TAXI_PROGRESS);
                                    }
                                }
                            }
                        } catch (RuntimeException ignored) {
                        } finally {
                            if (generation == listenerGeneration) {
                                scheduleNotificationKeepalive(service, generation);
                            }
                        }
                    }
                });
            }
        };
        notificationKeepaliveTask = task;
        mainHandler.postDelayed(task, NOTIFICATION_KEEPALIVE_MS);
    }

    void queueFocus(Runnable work) {
        if (enqueue == null) {
            mainHandler.post(work);
            return;
        }
        try {
            enqueue.invoke(null, work);
        } catch (ReflectiveOperationException e) {
            recordFocusFailure(e);
        }
    }

    void clearBaiduFocusCards(Context context) {
        try {
            focusCards.removeBaiduNavigationCards(context);
        } catch (ReflectiveOperationException e) {
            recordFocusFailure(e);
        }
    }

    private void cancelBaiduNativeRetry() {
        baiduNativePending = null;
        baiduNativeRetry.reset();
        mainHandler.removeCallbacks(baiduNativeRetryTask);
    }

    private void retryBaiduNativePublish() {
        BaiduPendingGuide pending = baiduNativePending;
        if (pending != null) {
            postBaiduGuide(pending.context, pending.cardId,
                    pending.title, pending.body, pending.spec, pending.level);
        }
    }

    boolean postBaiduGuide(Context context, int cardId, String title, String body,
                           FluidTemplateSpec spec, int level) {
        if (!enabled) {
            return false;
        }
        if (readyConnectId() == null) {
            Xp.log(TAG, "baidu_guide skipped: watch not ready cardId=" + cardId);
            return false;
        }
        if (nativeMode && BaiduSeedlingChannel.isReady() && !baiduCompatFallback) {
            if (BaiduSeedlingChannel.isTaxiPriorityActive()) {
                cancelBaiduNativeRetry();
            } else {
                BaiduSeedlingChannel.PublishResult res =
                        BaiduSeedlingChannel.tryPublish(title, body, spec, level);
                if (res == BaiduSeedlingChannel.PublishResult.DELIVERED) {
                    boolean recovered = baiduNativePending != null;
                    cancelBaiduNativeRetry();
                    if (recovered) {
                        Xp.log(TAG, "baidu_guide seedling recovered");
                    }
                    Xp.log(TAG, "baidu_guide seedling posted cardId=" + cardId
                            + " type=" + spec.keyTypes + " level=" + level);
                    if (!baiduSeedlingExternalCleaned || baiduSeedlingLastCardId != cardId) {
                        if (remove != null && removeTarget != null) {
                            int[] staleIds = new int[]{BaiduTransitBridge.BUS_CARD_ID, BaiduTransitBridge.NAV_CARD_ID};
                            for (int staleId : staleIds) {
                                try {
                                    Bundle cleanup = new Bundle();
                                    cleanup.putString("sbn_package", BaiduTransitHook.BAIDU_MAP_PKG);
                                    cleanup.putInt("sbn_id", staleId);
                                    remove.invoke(removeTarget, cleanup);
                                } catch (ReflectiveOperationException ignored) {
                                }
                            }
                        }
                        context.getSharedPreferences("ohealth_bridge_baidu", Context.MODE_PRIVATE)
                                .edit().putBoolean("card_active_" + cardId, true).apply();
                        try {
                            focusCards.removeBaiduNavigationCards(context);
                        } catch (ReflectiveOperationException e) {
                            recordFocusFailure(e);
                        }
                        baiduSeedlingExternalCleaned = true;
                        baiduSeedlingLastCardId = cardId;
                    }
                    return true;
                }
                long now = SystemClock.elapsedRealtime();
                boolean firstFailure = baiduNativePending == null;
                Context appCtx = context.getApplicationContext();
                baiduNativePending = new BaiduPendingGuide(
                        appCtx != null ? appCtx : context, cardId, title, body, spec, level);
                if (baiduNativeRetry.arm(now)) {
                    if (firstFailure) {
                        Xp.log(TAG, "baidu_guide seedling retry armed");
                    }
                    mainHandler.removeCallbacks(baiduNativeRetryTask);
                    long delay = baiduNativeRetry.nextDelay(now);
                    if (delay >= 0L) {
                        mainHandler.postDelayed(baiduNativeRetryTask, delay);
                    }
                    return true;
                }
                cancelBaiduNativeRetry();
                BaiduSeedlingChannel.clearIfNotPage(BaiduSeedlingData.PAGE_TAXI_PROGRESS);
                Xp.log(TAG, "baidu_guide seedling retries exhausted (no legacy injector fallback)");
                return false;
            }
        }
        return false;
    }

    boolean removeBaiduExternalGuide(Context context, int cardId) {
        if (context == null) {
            return false;
        }
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("ohealth_bridge_baidu", Context.MODE_PRIVATE);
        String key = "card_active_" + cardId;
        boolean legacyBus = cardId == BaiduTransitBridge.BUS_CARD_ID && prefs.getBoolean("card_active", false);
        boolean active = prefs.getBoolean(key, false) || legacyBus;
        if (!active) {
            return false;
        }
        boolean handled = false;
        if (readyConnectId() != null && remove != null && removeTarget != null) {
            try {
                Bundle payload = new Bundle();
                payload.putString("sbn_package", BaiduTransitHook.BAIDU_MAP_PKG);
                payload.putInt("sbn_id", cardId);
                remove.invoke(removeTarget, payload);
                handled = true;
            } catch (ReflectiveOperationException e) {
                recordFocusFailure(e);
            }
        }
        android.content.SharedPreferences.Editor ed = prefs.edit().remove(key);
        if (cardId == BaiduTransitBridge.BUS_CARD_ID) {
            ed.remove("card_active");
        }
        ed.apply();
        return handled;
    }

    boolean removeBaiduGuide(Context context, int cardId) {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("ohealth_bridge_baidu", Context.MODE_PRIVATE);
        String key = "card_active_" + cardId;
        boolean legacyBus = cardId == BaiduTransitBridge.BUS_CARD_ID && prefs.getBoolean("card_active", false);
        boolean active = prefs.getBoolean(key, false) || legacyBus;
        if (!active && !(nativeMode && BaiduSeedlingChannel.isReady())) {
            return false;
        }
        boolean handled = false;
        if (!BaiduTransitBridge.isActive()) {
            cancelBaiduNativeRetry();
            baiduCompatFallback = false;
            baiduSeedlingExternalCleaned = false;
            baiduSeedlingLastCardId = 0;
            if (nativeMode) {
                BaiduSeedlingChannel.clearIfNotPage(BaiduSeedlingData.PAGE_TAXI_PROGRESS);
                handled = true;
            }
        }
        if (active && readyConnectId() != null && remove != null && removeTarget != null) {
            try {
                Bundle payload = new Bundle();
                payload.putString("sbn_package", BaiduTransitHook.BAIDU_MAP_PKG);
                payload.putInt("sbn_id", cardId);
                remove.invoke(removeTarget, payload);
                handled = true;
            } catch (ReflectiveOperationException e) {
                recordFocusFailure(e);
            }
        }
        if (handled || active) {
            android.content.SharedPreferences.Editor ed = prefs.edit().remove(key);
            if (cardId == BaiduTransitBridge.BUS_CARD_ID) {
                ed.remove("card_active");
            }
            ed.apply();
        }
        return handled;
    }

    private static boolean hasActiveBaiduNavNotification(StatusBarNotification[] active) {
        if (active == null) {
            return false;
        }
        for (StatusBarNotification sbn : active) {
            if (sbn == null || !BaiduTransitHook.BAIDU_MAP_PKG.equals(sbn.getPackageName())) {
                continue;
            }
            Notification n = sbn.getNotification();
            if (n == null) {
                continue;
            }
            if ((n.flags & Notification.FLAG_ONGOING_EVENT) == 0
                    && (n.flags & Notification.FLAG_FOREGROUND_SERVICE) == 0) {
                continue;
            }
            String title = n.extras == null ? "" : clean(n.extras.getCharSequence(Notification.EXTRA_TITLE));
            String text = n.extras == null ? "" : clean(n.extras.getCharSequence(Notification.EXTRA_TEXT));
            if (!FocusFluidCards.isBaiduTaxi(n.extras, title, text)) {
                return true;
            }
        }
        return false;
    }

    private void clearLegacyBaiduGuideState(Context context) {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("ohealth_bridge_baidu", Context.MODE_PRIVATE);
        int[] ids = new int[]{BaiduTransitBridge.BUS_CARD_ID, BaiduTransitBridge.NAV_CARD_ID};
        android.content.SharedPreferences.Editor ed = prefs.edit();
        for (int cardId : ids) {
            String key = "card_active_" + cardId;
            boolean legacyBus = cardId == BaiduTransitBridge.BUS_CARD_ID && prefs.getBoolean("card_active", false);
            boolean active = prefs.getBoolean(key, false) || legacyBus;
            if (active && readyConnectId() != null && remove != null && removeTarget != null) {
                try {
                    Bundle payload = new Bundle();
                    payload.putString("sbn_package", BaiduTransitHook.BAIDU_MAP_PKG);
                    payload.putInt("sbn_id", cardId);
                    remove.invoke(removeTarget, payload);
                } catch (ReflectiveOperationException e) {
                    recordFocusFailure(e);
                }
            }
            ed.remove(key);
        }
        ed.remove("card_active").apply();
    }

    private void removeAllBaiduGuides(Context context) {
        removeBaiduGuide(context, BaiduTransitBridge.BUS_CARD_ID);
        removeBaiduGuide(context, BaiduTransitBridge.NAV_CARD_ID);
    }

    private boolean hasBaiduGuide(Context context) {
        android.content.SharedPreferences prefs =
                context.getSharedPreferences("ohealth_bridge_baidu", Context.MODE_PRIVATE);
        return prefs.getBoolean("card_active", false)
                || prefs.getBoolean("card_active_" + BaiduTransitBridge.BUS_CARD_ID, false)
                || prefs.getBoolean("card_active_" + BaiduTransitBridge.NAV_CARD_ID, false);
    }

    private static void recordFocusFailure(Exception error) {
        Xp.log("OHealthBridge.Fluid", "card_failed " + error.getClass().getSimpleName());
        Diag.record("focus_fluid", "card_failed " + error.getClass().getSimpleName());
    }

    /**
     * Schedule a bounded retry only while the channel still owns a pending
     * frame.  Its version changes on every newer snapshot, order switch,
     * cancellation or removal, so stale timers become harmless no-ops.
     */
    private synchronized void scheduleTaobaoSeedlingRetry() {
        scheduleTaobaoSeedlingRetry(false);
    }

    private synchronized void scheduleTaobaoSeedlingRetry(boolean afterAttempt) {
        final long version = TaobaoSeedlingChannel.pendingVersion();
        if (version == 0L) {
            return;
        }
        if (!afterAttempt && taobaoSeedlingRetryTask != null
                && taobaoSeedlingRetryVersion == version) {
            return;
        }
        if (taobaoSeedlingRetryTask != null) {
            mainHandler.removeCallbacks(taobaoSeedlingRetryTask);
        }
        final Runnable task = new Runnable() {
            @Override public void run() {
                queueFocus(new Runnable() {
                    @Override public void run() {
                        if (!nativeMode) {
                            return;
                        }
                        if (TaobaoSeedlingChannel.retryPending(version)) {
                            scheduleTaobaoSeedlingRetry(true);
                        }
                    }
                });
            }
        };
        taobaoSeedlingRetryTask = task;
        taobaoSeedlingRetryVersion = version;
        mainHandler.postDelayed(task, TaobaoSeedlingChannel.RETRY_DELAY_MS);
    }

    /**
     * 重放淘宝闪购通知，不依赖兼容连接；返回需要从 focusCards.replay 排除的 key。
     * 每次重连都把当前有效通知交给通道按最新指纹重新判定，不能仅凭历史 key 缓存跳过。
     */
    private TaobaoSeedlingChannel.ReplayResult replayTaobaoSeedlings(
            NotificationListenerService service, StatusBarNotification[] active,
            long capturedEpoch) {
        if (!nativeMode || active == null) {
            return null;
        }
        TaobaoSeedlingChannel.ReplayResult result =
                TaobaoSeedlingChannel.replaySnapshot(service, active, capturedEpoch);
        if (result == null) {
            // The active list was captured before a concurrent real event.
            // Returning null tells the caller to abandon this entire snapshot.
            return null;
        }
        if (result.failure != null) {
            recordTaobaoFailure(result.failure);
        }
        scheduleTaobaoSeedlingRetry();
        return result;
    }

    private synchronized void scheduleExpressPickupRetry() {
        scheduleExpressPickupRetry(false);
    }

    private synchronized void scheduleExpressPickupRetry(boolean afterAttempt) {
        final long version = ExpressPickupChannel.pendingVersion();
        if (version == 0L) {
            return;
        }
        if (!afterAttempt && expressPickupRetryTask != null
                && expressPickupRetryVersion == version) {
            return;
        }
        if (expressPickupRetryTask != null) {
            mainHandler.removeCallbacks(expressPickupRetryTask);
        }
        final Runnable task = new Runnable() {
            @Override public void run() {
                queueFocus(new Runnable() {
                    @Override public void run() {
                        if (!nativeMode) {
                            return;
                        }
                        if (ExpressPickupChannel.retryPending(version)) {
                            scheduleExpressPickupRetry(true);
                        }
                    }
                });
            }
        };
        expressPickupRetryTask = task;
        expressPickupRetryVersion = version;
        mainHandler.postDelayed(task, ExpressPickupChannel.RETRY_DELAY_MS);
    }

    private ExpressPickupChannel.ReplayResult replayExpressPickups(
            NotificationListenerService service, StatusBarNotification[] active,
            long capturedEpoch) {
        if (!nativeMode || active == null) {
            return null;
        }
        ExpressPickupChannel.ReplayResult result =
                ExpressPickupChannel.replaySnapshot(service, active, capturedEpoch);
        if (result == null) {
            return null;
        }
        if (result.failure != null) {
            recordExpressPickupFailure(result.failure);
        }
        scheduleExpressPickupRetry();
        return result;
    }

    private static void recordExpressPickupFailure(Throwable error) {
        try {
            record("express_pickup_failed " + error.getClass().getSimpleName());
        } catch (Throwable ignored) {
        }
    }

    private synchronized void scheduleOfficialLiteRetry() {
        scheduleOfficialLiteRetry(false);
    }

    private synchronized void scheduleOfficialLiteRetry(boolean afterAttempt) {
        final long version = OfficialLiteSeedlingChannel.pendingVersion();
        if (version == 0L) {
            return;
        }
        if (!afterAttempt && officialLiteRetryTask != null
                && officialLiteRetryVersion == version) {
            return;
        }
        if (officialLiteRetryTask != null) {
            mainHandler.removeCallbacks(officialLiteRetryTask);
        }
        final Runnable task = new Runnable() {
            @Override public void run() {
                queueFocus(new Runnable() {
                    @Override public void run() {
                        if (!nativeMode) {
                            return;
                        }
                        if (OfficialLiteSeedlingChannel.retryPending()) {
                            scheduleOfficialLiteRetry(true);
                        }
                    }
                });
            }
        };
        officialLiteRetryTask = task;
        officialLiteRetryVersion = version;
        mainHandler.postDelayed(task, OfficialLiteSeedlingChannel.RETRY_DELAY_MS);
    }

    private OfficialLiteSeedlingChannel.ReplayResult replayOfficialLites(
            NotificationListenerService service, StatusBarNotification[] active,
            long capturedEpoch) {
        if (!nativeMode || active == null) {
            return null;
        }
        OfficialLiteSeedlingChannel.ReplayResult result =
                OfficialLiteSeedlingChannel.replaySnapshot(service, active, capturedEpoch);
        if (result == null) {
            return null;
        }
        if (result.failure != null) {
            recordOfficialLiteFailure(result.failure);
        }
        scheduleOfficialLiteRetry();
        return result;
    }

    private static void recordOfficialLiteFailure(Throwable error) {
        try {
            record("official_lite_failed " + error.getClass().getSimpleName());
        } catch (Throwable ignored) {
        }
    }

    static boolean excludeFromCompatibilityReplay(boolean nativeMode,
                                                  boolean previouslyHandled,
                                                  boolean currentNotificationFlash) {
        return nativeMode && (previouslyHandled || currentNotificationFlash);
    }

    private static StatusBarNotification[] excludeTaobaoSeedlings(
            Context context, boolean nativeMode, StatusBarNotification[] active,
            Set<String> handled) {
        if (!nativeMode && (handled == null || handled.isEmpty())) {
            return active;
        }
        ArrayList<StatusBarNotification> remaining = new ArrayList<>(active.length);
        for (StatusBarNotification sbn : active) {
            boolean previouslyHandled = sbn != null && handled != null
                    && handled.contains(sbn.getKey());
            boolean currentNotificationFlash = nativeMode && sbn != null
                    && TaobaoSeedlingChannel.isConfirmedFlash(context, sbn);
            boolean currentExpressPickup = nativeMode && sbn != null
                    && ExpressPickupChannel.isConfirmedExpressPickup(context, sbn);
            boolean currentOfficialLite = nativeMode && sbn != null
                    && OfficialLiteSeedlingChannel.isConfirmedOwned(context, sbn);
            if (excludeFromCompatibilityReplay(nativeMode, previouslyHandled,
                    currentNotificationFlash)
                    || (nativeMode && (currentExpressPickup || currentOfficialLite))) {
                continue;
            }
            remaining.add(sbn);
        }
        return remaining.toArray(new StatusBarNotification[0]);
    }

    private static void recordTaobaoFailure(Throwable error) {
        try {
            record("taobao_seedling_failed " + error.getClass().getSimpleName());
        } catch (Throwable ignored) {
        }
    }

    private void replayActiveNavigation(NotificationListenerService service, int generation,
                                        int attempt) {
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (generation != listenerGeneration) {
                    return;
                }
                if (!enabled) {
                    if (readyConnectId() != null) {
                        withdrawPreviousCard();
                    } else if (attempt < 14) {
                        replayActiveNavigation(service, generation, attempt + 1);
                    }
                    return;
                }

                StatusBarNotification[] active;
                try {
                    active = activeNotifications(service);
                } catch (RuntimeException e) {
                    return;
                }
                if (active == null) {
                    return;
                }
                if (!nativeMode && readyConnectId() == null && attempt < 9) {
                    replayActiveNavigation(service, generation, attempt + 1);
                    return;
                }
                for (StatusBarNotification notification : active) {
                    if (AMAP.equals(notification.getPackageName())) {
                        updated(notification, false);
                    }
                }
            }
        }, 1500L);
    }

    private void withdrawPreviousCard() {
        try {
            enqueue.invoke(null, new Runnable() {
                @Override
                public void run() {
                    if (cleanupSubmitted) {
                        return;
                    }
                    try {
                        remove.invoke(removeTarget, cardIdentity());
                        remove.invoke(removeTarget, cardIdentity(TAXI_CARD_ID));
                        remove.invoke(removeTarget, cardIdentity(TRANSIT_CARD_ID));
                        cleanupSubmitted = true;
                        record("disabled_card_remove_submitted");
                    } catch (ReflectiveOperationException e) {
                        record("disabled_card_remove_failed " + e.getClass().getSimpleName());
                    }
                }
            });
        } catch (ReflectiveOperationException e) {
            record("disabled_card_queue_failed " + e.getClass().getSimpleName());
        }
    }

    private void updated(StatusBarNotification sbn, boolean removed) {
        if (sbn == null || !AMAP.equals(sbn.getPackageName())) {
            return;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    apply(sbn, removed);
                } catch (Throwable t) {
                    Throwable cause = t.getCause() == null ? t : t.getCause();
                    record("card_failed " + cause.getClass().getSimpleName());
                }
            }
        };
        if (enqueue == null) {
            mainHandler.post(task);
            return;
        }
        try {
            enqueue.invoke(null, task);
        } catch (ReflectiveOperationException t) {
            record("queue_failed " + t.getClass().getSimpleName());
        }
    }

    private void apply(StatusBarNotification sbn, boolean removed) throws Exception {
        String key = sbn.getKey();
        if (removed && nativeMode) {
            nativeNotice(key, null, isAmapPrimaryNavNotification(sbn));
            OfficialLiteSeedlingChannel.clearAmapTaxi(key);
            withdrawNotificationTrips(key);
            return;
        }
        if (removed) {
            cancelPendingFocus();
            withdrawNavigation(key);
            withdrawNotificationTrips(key);
            if (key.equals(lastFocusKey) || isAmapNavNotification(sbn)) {
                lastFocusKey = null;
                if (tripCards.containsKey(TRANSIT_CARD_ID)) {
                    withdrawTrip(TRANSIT_CARD_ID, true);
                }
                if (NATIVE_DRIVE_KEY.equals(activeKey)) {
                    withdrawNavigation(NATIVE_DRIVE_KEY);
                }
            }
            return;
        }
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        if (extras == null) {
            return;
        }
        String title = clean(extras.getCharSequence(Notification.EXTRA_TITLE));
        String body = clean(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty()) {
            body = clean(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        }
        if (extras.containsKey(FOCUS_PARAM)) {
            HyperOsFocusParser.FocusData focusData = HyperOsFocusParser.parse(sbn, null);
            if (focusData != null && focusData.isCarHailing()) {
                if (nativeMode && (taxiAt >= 0
                        && SystemClock.elapsedRealtime() - taxiAt < NATIVE_DRIVE_PRIORITY_MS)) return;
                if (!nativeMode) {
                    cancelPendingFocus();
                    withdrawNavigation(key);
                }
                if (focusData.cancelled) {
                    if (nativeMode) OfficialLiteSeedlingChannel.clearAmapTaxi(key);
                    withdrawTrip(TAXI_CARD_ID, true);
                    return;
                }
                String taxiTitle = focusData.title.isEmpty() ? title : focusData.title;
                String taxiBody = focusData.content.isEmpty() ? body : focusData.content;
                if (!focusData.desc1.isEmpty() && !taxiBody.contains(focusData.desc1)) {
                    taxiBody = taxiBody.isEmpty() ? focusData.desc1 : (taxiBody + " · " + focusData.desc1);
                }
                AmapSceneData taxiTrip = new AmapSceneData(
                        AmapSceneSource.TAXI, false, taxiTitle, taxiBody, -1, -1, focusData.progress);
                if (nativeMode && OfficialLiteSeedlingChannel.handleAmapTaxiScene(taxiTrip, focusData, key)) {
                    if (tripCards.containsKey(TAXI_CARD_ID)) {
                        withdrawTrip(TAXI_CARD_ID, true);
                    }
                    scheduleOfficialLiteRetry();
                }
                return;
            }
        }
        String channel = notification.getChannelId();
        AmapSceneData ordinary = AmapSceneData.fromNotification(title, body,
                ROUTE_CHANNEL.equals(channel) || Notification.CATEGORY_NAVIGATION.equals(notification.category));
        if (ordinary != null && ordinary.type != AmapSceneSource.DRIVE) {
            if (nativeMode) {
                if (AmapSceneData.isTaxi(ordinary.type)) {
                    if (taxiAt < 0 || SystemClock.elapsedRealtime()
                            - taxiAt >= NATIVE_DRIVE_PRIORITY_MS) {
                        if (OfficialLiteSeedlingChannel.handleAmapTaxiScene(ordinary, null, key)) {
                            if (tripCards.containsKey(TAXI_CARD_ID)) {
                                withdrawTrip(TAXI_CARD_ID, true);
                            }
                            scheduleOfficialLiteRetry();
                        }
                    }
                } else nativeNotice(key, ordinary);
                return;
            }
            cancelPendingFocus();
            withdrawNavigation(key);
            return;
        }
        int meters = extras.getInt(AmapRouteSource.EXTRA_DISTANCE, -1);
        int seconds = extras.getInt(AmapRouteSource.EXTRA_TIME, -1);
        int progress = extras.getInt(AmapRouteSource.EXTRA_PROGRESS, -1);
        String focus = extras.getString(FOCUS_PARAM);
        NavigationText nav = NavigationText.read(focus, notification.category, channel,
                title, body, nativeMode);
        byte[] turnIcon = null;
        if (nav != null) {
            lastFocusAt = SystemClock.elapsedRealtime();
            if (!nativeMode) turnIcon = readTurnIcon(extras, nav);
        } else if (ordinary != null) {
            String summary = title.isEmpty() ? body : title;
            nav = new NavigationText(summary, body, NavigationText.compactSummary(title, body), "", "");
            if (!nativeMode) turnIcon = FluidTemplateRouter.turnArrowPng(title + " " + body);
        }
        if (nativeMode) {
            if (nav == null) {
                if (isAmapNavNotification(sbn)) nativeNotice(key, null);
                return;
            }
            String label = nav.title + " " + nav.detail;
            boolean arrived = label.contains("已到达终点") || label.contains("已到终点");
            boolean ended = arrived || label.contains("导航结束") || label.contains("结束导航")
                    || label.contains("导航已结束") || label.contains("已退出导航");
            nativeNotice(key, new AmapSceneData(0, ended, nav.title, nav.detail, meters,
                    seconds, progress, null, "", -1, new JSONObject().put("arrived", arrived)));
            return;
        }
        if (nav == null) {
            cancelPendingFocus();
            withdrawNavigation(key);
            return;
        }
        lastFocusKey = key;
        lastFocusAt = SystemClock.elapsedRealtime();
    }

    private synchronized void cancelPendingFocus() {
        pendingFocusSeq++;
        if (pendingFocusTask != null) {
            mainHandler.removeCallbacks(pendingFocusTask);
            pendingFocusTask = null;
        }
    }

    private synchronized void scheduleFocusFallback(String key, NavigationText nav,
                                                    int meters, int seconds,
                                                    int progress, byte[] turnIcon) {
        if (pendingFocusTask != null) {
            mainHandler.removeCallbacks(pendingFocusTask);
        }
        final int seq = ++pendingFocusSeq;
        pendingFocusTask = new Runnable() {
            @Override
            public void run() {
                queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        synchronized (AmapFluidBridge.this) {
                            if (seq != pendingFocusSeq) {
                                return;
                            }
                            pendingFocusTask = null;
                        }
                        if (activeKey != null || tripCards.containsKey(TRANSIT_CARD_ID)
                                || (lastNativeDriveAt > 0L
                                && SystemClock.elapsedRealtime() - lastNativeDriveAt < NATIVE_DRIVE_PRIORITY_MS)) {
                            return;
                        }
                    }
                });
            }
        };
        mainHandler.postDelayed(pendingFocusTask, FOCUS_FALLBACK_DELAY_MS);
    }

    private static boolean hasAmapFocusParam(StatusBarNotification sbn) {
        Notification n = sbn == null ? null : sbn.getNotification();
        Bundle ex = n == null ? null : n.extras;
        if (ex == null) {
            return false;
        }
        String p = ex.getString(FOCUS_PARAM);
        return p != null && !p.trim().isEmpty();
    }

    /** native 模式由 MiUMS 原生卡接管的通知不能再交给健康旧通道，否则会先发旧卡再发新卡。 */
    private static boolean isNativeHandledAmap(StatusBarNotification sbn) {
        Notification n = sbn == null ? null : sbn.getNotification();
        Bundle ex = n == null ? null : n.extras;
        if (ex == null) return false;
        String title = clean(ex.getCharSequence(Notification.EXTRA_TITLE));
        String body = clean(ex.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty()) body = clean(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
        String channel = n.getChannelId();
        boolean route = ROUTE_CHANNEL.equals(channel)
                || Notification.CATEGORY_NAVIGATION.equals(n.category);
        if (AmapSceneData.fromNotification(title, body, route) != null) return true;
        String focus = ex.getString(FOCUS_PARAM);
        return NavigationText.read(focus, n.category, channel, title, body, true) != null;
    }

    private static boolean isAmapNavNotification(StatusBarNotification sbn) {
        Notification n = sbn == null ? null : sbn.getNotification();
        if (n == null) {
            return false;
        }
        if (ROUTE_CHANNEL.equals(n.getChannelId())
                || Notification.CATEGORY_NAVIGATION.equals(n.category)
                || (n.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_FOREGROUND_SERVICE)) != 0) {
            return true;
        }
        return n.extras != null && n.extras.containsKey(FOCUS_PARAM);
    }

    private static boolean isAmapPrimaryNavNotification(StatusBarNotification sbn) {
        if (sbn == null) {
            return false;
        }
        if (sbn.getId() == 10000) {
            return true;
        }
        Notification n = sbn.getNotification();
        if (n == null) {
            return false;
        }
        return ROUTE_CHANNEL.equals(n.getChannelId())
                || Notification.CATEGORY_NAVIGATION.equals(n.category)
                || hasAmapFocusParam(sbn);
    }

    private void withdrawNotificationTrips(String key) throws ReflectiveOperationException {
        for (int id : new int[]{TAXI_CARD_ID, TRANSIT_CARD_ID}) {
            TripCard card = tripCards.get(id);
            if (card != null && key.equals(card.notificationKey)) {
                withdrawTrip(id);
            }
        }
    }

    private void withdrawNavigation(String key) throws ReflectiveOperationException {
        if (!key.equals(activeKey)) {
            return;
        }
        if (NATIVE_DRIVE_KEY.equals(key)) {
            lastNativeDriveAt = 0L;
        }
        remove.invoke(removeTarget, cardIdentity());
        activeKey = null;
        lastFocusAt = -DRIVE_TIMEOUT_MS;
        lastTitle = null;
        lastDetail = null;
        lastSummary = null;
        lastTrip = null;
        lastProgress = -1;
        lastTurnIcon = null;
        record("remove_submitted");
    }

    private static Bundle buildCompatCard(NavigationText nav, String trip, byte[] logo, byte[] turnIcon) {
        // Watch X3 的兼容卡片会显示第二行，第三行在实机上不可见。
        String visibleDetail = trip.isEmpty() ? nav.detail : trip;
        String extraDetail = trip.isEmpty() ? "" : nav.detail;
        Bundle payload = cardIdentity();
        payload.putString("sbn_title", nav.summary);
        payload.putString("sbn_text", visibleDetail.isEmpty() ? nav.title : visibleDetail);

        Bundle data = new Bundle();
        data.putString("DEFAULT_C", nav.title);
        data.putString("B", nav.summary);
        data.putString("B1", nav.title);
        data.putString("C1", nav.title);
        data.putString("C2", visibleDetail);
        if (!extraDetail.isEmpty()) {
            data.putString("C3", extraDetail);
            data.putInt("C3_COLOR", 0xffffffff);
        }
        data.putInt("B_COLOR", 0xffffffff);
        data.putInt("B1_COLOR", 0xffffffff);
        data.putInt("C1_COLOR", 0xffffffff);
        data.putInt("C2_COLOR", 0xffffffff);
        data.putInt("BG_COLOR", 0xff25334a);
        data.putString("KEY_DATA_SOURCE_PKG", AMAP);
        data.putString("KEY_TYPES", "center:compat");
        ArrayList<Bundle> texts = new ArrayList<>();
        texts.add(text("B", nav.summary));
        texts.add(text("B1", nav.title));
        texts.add(text("C1", nav.title));
        if (!visibleDetail.isEmpty()) {
            texts.add(text("C2", visibleDetail));
        }
        if (!extraDetail.isEmpty()) {
            texts.add(text("C3", extraDetail));
        }
        data.putParcelableArrayList("fluid_texts", texts);
        ArrayList<Bundle> images = new ArrayList<>();
        if (logo != null) {
            images.add(image("A1", logo));
        }
        if (turnIcon != null) {
            images.add(image("A", turnIcon));
            images.add(image("D1", turnIcon));
        }
        if (!images.isEmpty()) {
            data.putParcelableArrayList("fluid_images", images);
        }
        payload.putBundle("fluid_data", data);
        return payload;
    }

    private String readyConnectId() {
        if (!Targets.isCurrentConnected()) {
            return null;
        }
        Object id = Xp.callMethod(Targets.managerApi(), "getCurrentConnectId");
        if (!(id instanceof String) || ((String) id).trim().isEmpty()) {
            return null;
        }
        if (transceiver == null) {
            return (String) id;
        }
        // 6.11.10 的流体云发送器在设备能力初始化前会静默跳过卡片。
        return FluidMethods.converterReady(transceiver) ? (String) id : null;
    }

    public static String formatRemaining(int meters, int seconds) {
        if (meters < 0 || seconds < 0) {
            return "";
        }
        String distance = meters >= 1000
                ? String.format(Locale.ROOT, "%.1f 公里", meters / 1000.0)
                : meters + " 米";
        long minutes = (seconds + 59L) / 60L;
        String time = minutes >= 60 ? minutes / 60 + " 小时 " + minutes % 60 + " 分钟"
                : minutes + " 分钟";
        return "剩余 " + distance + " · " + time;
    }

    private static Bundle cardIdentity() {
        return cardIdentity(CARD_ID);
    }

    private static Bundle cardIdentity(int cardId) {
        Bundle payload = new Bundle();
        payload.putString("sbn_package", AMAP);
        payload.putInt("sbn_id", cardId);
        return payload;
    }

    private static Bundle image(String level, byte[] bytes) {
        Bundle part = new Bundle();
        part.putString("level", level);
        part.putByteArray("bytes", bytes);
        return part;
    }

    private byte[] readAppIcon() {
        if (appIcon != null) {
            return appIcon;
        }
        Context context = Targets.appContext();
        if (context == null) {
            return null;
        }
        try {
            Drawable logo = context.getPackageManager().getApplicationIcon(AMAP);
            appIcon = renderIcon(logo, false);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            // 资源读取失败时，仍保留导航文字和可用的转向图。
        }
        return appIcon;
    }

    private static byte[] readTurnIcon(Bundle extras, NavigationText nav) {
        try {
            Bundle pictures = extras.getBundle(FOCUS_PICTURES);
            Context context = Targets.appContext();
            if (pictures == null || context == null) {
                return null;
            }
            for (String key : new String[]{nav.darkIcon, nav.icon}) {
                if (!key.startsWith("miui.focus.")) {
                    continue;
                }
                Object value = pictures.get(key);
                Drawable drawable = null;
                if (value instanceof Icon) {
                    Icon icon = (Icon) value;
                    // 只读取通知随附的位图或高德自己的资源。
                    int type = icon.getType();
                    if (type == Icon.TYPE_BITMAP || type == Icon.TYPE_ADAPTIVE_BITMAP
                            || type == Icon.TYPE_RESOURCE && AMAP.equals(icon.getResPackage())) {
                        drawable = icon.loadDrawable(context);
                    }
                } else if (value instanceof Bitmap) {
                    drawable = new BitmapDrawable(context.getResources(), (Bitmap) value);
                }
                if (drawable == null) {
                    continue;
                }
                byte[] bytes = renderIcon(drawable, true);
                if (bytes != null) {
                    return bytes;
                }
            }
        } catch (RuntimeException ignored) {
            // 资源不可用时继续提交文字导航提示。
        }
        return null;
    }

    private static byte[] renderIcon(Drawable drawable, boolean white) {
        Bitmap output = Bitmap.createBitmap(TURN_ICON_SIZE, TURN_ICON_SIZE, Bitmap.Config.ARGB_8888);
        try {
            int width = Math.max(1, drawable.getIntrinsicWidth());
            int height = Math.max(1, drawable.getIntrinsicHeight());
            float scale = (TURN_ICON_SIZE - 4f) / Math.max(width, height);
            int w = Math.max(1, Math.round(width * scale));
            int h = Math.max(1, Math.round(height * scale));
            int left = (TURN_ICON_SIZE - w) / 2;
            int top = (TURN_ICON_SIZE - h) / 2;
            drawable.setBounds(left, top, left + w, top + h);
            Canvas canvas = new Canvas(output);
            drawable.draw(canvas);
            if (white) {
                canvas.drawColor(Color.WHITE, PorterDuff.Mode.SRC_IN);
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            return output.compress(Bitmap.CompressFormat.PNG, 100, bytes) ? bytes.toByteArray() : null;
        } finally {
            output.recycle();
        }
    }

    private static Bundle text(String level, String text) {
        Bundle part = new Bundle();
        part.putString("level", level);
        part.putString("text", text);
        part.putInt("color", 0xffffffff);
        return part;
    }

    static String clean(CharSequence value) {
        if (value == null) {
            return "";
        }
        String text = value.toString().replace('\n', ' ').replace('\r', ' ').trim();
        if (text.length() <= 120) {
            return text;
        }
        return text.substring(0, Character.isHighSurrogate(text.charAt(119)) ? 119 : 120);
    }

    private static void record(String status) {
        Xp.log(TAG, status);
        Diag.record("amap_fluid", status);
    }

    public static final class NavigationText {
        private static final Pattern DIRECTION = Pattern.compile(
                "向右转|向左转|右转|左转|向右|向左|掉头|调头|直行");
        private static final Pattern DISTANCE = Pattern.compile(
                "[0-9]+(?:\\.[0-9]+)?\\s*(?:公里|千米|米|km|m)", Pattern.CASE_INSENSITIVE);

        public final String title;
        public final String detail;
        public final String summary;
        public final String icon;
        public final String darkIcon;

        NavigationText(String title, String detail, String summary, String icon, String darkIcon) {
            this.title = title;
            this.detail = detail;
            this.summary = summary;
            this.icon = icon;
            this.darkIcon = darkIcon;
        }

        static NavigationText read(String focus, String category, String channel,
                                   String notificationTitle, String notificationText,
                                   boolean preserveEnding) {
            if (focus == null || focus.length() > 65536) {
                return null;
            }
            try {
                JSONObject root = new JSONObject(focus);
                boolean route = ROUTE_CHANNEL.equals(channel);
                JSONObject params = root.optJSONObject("param_v2");
                if (params == null && route
                        && "templateRevertProgressScene".equals(root.optString("scene"))) {
                    // 高德 17.03 在小米实机上使用顶层焦点通知字段。
                    params = root;
                }
                if (params == null || root.optBoolean("cancel") || params.optBoolean("cancel")) {
                    return null;
                }
                JSONObject base = params == root ? root : params.optJSONObject("baseInfo");
                String title = field(base, "title");
                String detail = field(base, "content");
                String ticker = field(params, "ticker");
                JSONObject island = params.optJSONObject("param_island");
                JSONObject big = child(island, "bigIslandArea");
                JSONObject left = child(big, "imageTextInfoLeft");
                JSONObject islandText = child(left, "textInfo");
                if (title.isEmpty()) {
                    title = field(islandText, "title");
                }
                if (title.isEmpty()) {
                    title = ticker.isEmpty() ? notificationTitle : ticker;
                }
                if (detail.isEmpty()) {
                    detail = field(islandText, "content");
                }
                if (detail.isEmpty()) {
                    detail = notificationText;
                }
                if (title.isEmpty()) {
                    title = detail;
                }
                String business = field(params, "business").toLowerCase(Locale.ROOT);
                String text = title + " " + detail + " " + ticker;
                boolean navigation = route || "navigation".equals(category)
                        || business.contains("nav")
                        || text.contains("导航") || text.contains("左转") || text.contains("右转")
                        || text.contains("直行") || text.contains("掉头");
                boolean ending = text.contains("导航已结束") || text.contains("已结束导航")
                        || text.contains("已退出导航") || text.contains("导航结束")
                        || text.contains("到达终点") || text.contains("已到达")
                        || text.contains("已到终点");
                if (!navigation || title.isEmpty() || (!preserveEnding && ending)) {
                    return null;
                }
                String summary = compactSummary(ticker, title);
                String icon = field(params, "tickerPic");
                if (icon.isEmpty()) {
                    icon = field(params, "aodPic");
                }
                return new NavigationText(title, title.equals(detail) ? "" : detail,
                        summary, icon, field(params, "tickerPicDark"));
            } catch (JSONException ignored) {
                return null;
            }
        }

        static String compactSummary(String ticker, String title) {
            String summary = ticker.isEmpty() || "高德地图".equals(ticker) ? title : ticker;
            Matcher distance = DISTANCE.matcher(summary);
            if (distance.find()) {
                return distance.group().replace(" ", "");
            }
            distance = DISTANCE.matcher(title);
            if (distance.find()) {
                return distance.group().replace(" ", "");
            }
            Matcher direction = DIRECTION.matcher(summary);
            if (!direction.find()) {
                direction = DIRECTION.matcher(title);
                if (!direction.find()) {
                    return summary;
                }
            }

            switch (direction.group()) {
                case "向右转":
                case "向右":
                case "右转":
                    return "右转";
                case "向左转":
                case "向左":
                case "左转":
                    return "左转";
                case "掉头":
                case "调头":
                    return "掉头";
                case "直行":
                    return "直行";
                default:
                    return summary;
            }
        }

        private static JSONObject child(JSONObject parent, String key) {
            return parent == null ? null : parent.optJSONObject(key);
        }

        private static String field(JSONObject object, String name) {
            Object value = object == null ? null : object.opt(name);
            return value instanceof String ? clean((String) value) : "";
        }
    }
}
