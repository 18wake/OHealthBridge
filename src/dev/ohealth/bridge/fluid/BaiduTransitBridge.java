/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * 百度地图全场景（除打车外）结构化实时引导桥接器（运行在 {@code com.heytap.health} 进程内）。
 *
 * <p>接收 {@link BaiduTransitHook} 从百度地图发出的 {@code com.baidu.baidumaps.xposed.BUS_GUIDE_INFO}
 * 定向广播，直接利用结构化数据渲染手表原生流体云卡片：
 * <ul>
 *   <li><b>公交/地铁（{@code bus}）</b>：{@code center:public-transit1} /
 *       {@code center:realtime_vehicle_arrival} / {@code center:public-transit-arrive}，
 *       区分步行衔接段与乘车段、严格判定下车站到达，剩余 2/1/0 站及换乘精准震动；</li>
 *   <li><b>步行/骑行（{@code walk}）</b>：始终使用 {@code center:common} + 2 段进度条
 *       （白轮廓步行/骑行 {@code D12} 图标 + 左下剩余距离/时间 + 右下「目的地」），
 *       解码真实转向箭头，接入 200/100/20m 路段震动状态机；</li>
 *   <li><b>驾车导航（{@code car} + {@code car_traffic}）</b>：同样使用 {@code center:common} + 2 段进度条
 *       （白轮廓驾车 {@code D12} 图标 + 实时计算行程进度 + 左下剩余里程/到达时间 + 右下「目的地」），
 *       解码真实转向箭头并融合驾车红绿灯倒计时；</li>
 *   <li><b>巡航红绿灯（{@code cruise}）</b>：无主动导航时展示前方路口红绿灯倒计时与路名。</li>
 * </ul>
 */
final class BaiduTransitBridge {

    private static final String TAG = "OHealthBridge.Baidu";

    /** 专用于百度地图公交/地铁结构化引导的卡片 id（与步行/驾车/巡航独立，互不干扰）。 */
    static final int BUS_CARD_ID = 0x54524E53;
    /** 专用于百度地图步行/骑行/驾车/巡航的卡片 id（步行开启时优先展示，公交保留后台下车提醒）。 */
    static final int NAV_CARD_ID = 0x54524E54;
    private static final long ONGOING_REMOVED_GRACE_MS = 1_500L;
    private static final long BUS_ALERT_DISPLAY_MS = 6_000L;
    private static final long CAR_PUSH_COALESCE_MS = 900L;
    private static final long RIDING_PRIORITY_MS = 20_000L;
    private static final long CAR_TRAFFIC_TTL_MS = 15_000L;
    private static final long WALK_TRAFFIC_TTL_MS = 5_000L;
    private static final long WALK_TRAFFIC_FAR_COALESCE_MS = 2_000L;
    private static final long STALE_WALK_TRAFFIC_DROP_MS = 4_000L;
    private static final long STALE_CAR_TRAFFIC_DROP_MS = 4_500L;
    private static final int WALK_CLOSE_RED_DIST_M = 120;
    private static final int WALK_LIGHT_RED = 21;
    private static final int WALK_LIGHT_YELLOW = 22;
    private static final int WALK_LIGHT_GREEN = 23;
    private static final Pattern LEADING_DIST_PREFIX_PATTERN = Pattern.compile(
            "^(?:约\\s*)?\\d+(?:\\.\\d+)?\\s*(?:公里|千米|[kK][mM]|米|[mM])\\s*(?:后|前方)?\\s*");
    private static final long SEEDLING_KEEPALIVE_MS = 10L * 60L * 1000L;
    private static final long BUS_BOARDING_CONFIRM_HOLD_MS = 3_000L;
    private static final long BUS_BOARDING_MAX_FRAME_GAP_MS = 10_000L;

    private static final Pattern CLOCK_TIME_PATTERN = Pattern.compile(
            "(?:^|\\D)([01]?\\d|2[0-3]):([0-5]\\d)(?:\\D|$)");
    private static final Pattern DUR_HOUR_PATTERN = Pattern.compile("(\\d+)\\s*(?:小时|时)");
    private static final Pattern DUR_MIN_PATTERN = Pattern.compile("(\\d+)\\s*(?:分钟|分)");
    private static final Pattern DUR_SEC_PATTERN = Pattern.compile("(\\d+)\\s*秒");
    private static final Pattern STOPS_PATTERN = Pattern.compile("(\\d+)\\s*站");

    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static volatile ClassLoader sClassLoader;
    private static AmapFluidBridge sTransport;
    private static Context sContext;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static Runnable sRemovalGraceTask;
    private static Runnable sReassertWalkTask;
    private static Runnable sCarCoalesceTask;
    private static long sLastCarPushMs = 0L;
    private static Runnable sWalkTrafficExpireTask;
    private static Runnable sWalkTrafficCoalesceTask;
    private static long sLastWalkTrafficPushMs = 0L;
    private static Runnable sDeliveryRetryTask;
    private static int sDeliveryRetryAttempt = 0;

    private static final Object LOCK = new Object();
    private static final Object PENDING_LOCK = new Object();
    private static final java.util.LinkedHashMap<String, PendingFrame> PENDING_LATEST =
            new java.util.LinkedHashMap<String, PendingFrame>();
    private static boolean sDrainScheduled = false;
    private static long sSessionGen = 0L;

    private static final class PendingFrame {
        final String scene;
        final int type;
        final String json;
        final long sentAt;

        PendingFrame(String scene, int type, String json, long sentAt) {
            this.scene = scene;
            this.type = type;
            this.json = json;
            this.sentAt = sentAt;
        }
    }
    private static final TransitSession sBusSession = new TransitSession();
    private static final NavSession sNavSession = new NavSession();
    private static final CruiseSession sCruiseSession = new CruiseSession();

    /** 公交/地铁卡片状态。 */
    private static volatile boolean sBusCardInjected = false;
    private static volatile boolean sBusSuspendedByWalk = false;
    private static volatile long sBusLastActiveMs = 0L;
    private static volatile long sBusLastPushMs = 0L;
    private static volatile long sLastBusAlertMs = 0L;
    private static String sLastBusTitle = "";
    private static String sLastBusBody = "";
    private static FluidTemplateSpec sLastBusSpec = null;

    /** 步行/骑行/驾车/巡航卡片状态（"walk" / "car" / "cruise" / ""）。 */
    private static String sNavActiveScene = "";
    private static volatile boolean sNavCardInjected = false;
    private static volatile long sNavLastActiveMs = 0L;
    private static volatile long sNavLastPushMs = 0L;
    private static String sLastWalkTitle = "";
    private static String sLastWalkBody = "";
    private static FluidTemplateSpec sLastWalkSpec = null;

    static final class StepInfo {
        String lineName = "";
        String direction = "";
        String startName = "";
        String endName = "";
        int stopNum = -1;
        int stepType = -1;
        int durationSec = -1;
        int distanceMeters = -1;
        int lineColor = 0;
        boolean isSubway = false;
        String entrancePort = "";
        String exitPort = "";
    }

    static final class TransitSession {
        final List<StepInfo> steps = new ArrayList<>();
        int stepIndex = -1;
        int stepType = -1;
        int remainStations = -1;
        int maxRemainInStep = -1;
        boolean isStartPoint = false;
        boolean isEndPoint = false;
        boolean isFinalStep = false;
        String startPointName = "";
        String endPointName = "";
        String remainDis = "";
        String totalDis = "";
        String totalDur = "";
        String curStation = "";
        String nextStation = "";
        String bindStatus = "";
        boolean isSubway = false;
        boolean isTransferStation = false;
        int stationIndexInStep = -1;
        boolean isNearStation = false;
        boolean isUnderground = false;
        int hasPassedForBsdl = -1;
        boolean hasPassedConfirmed = false;
        int stepRemainDisMeters = -1;
        boolean boardedConfirmed = false;
        long boardingCandidateSinceMs = 0L;
        long boardingCandidateLastMs = 0L;
        String lastBoardingDiag = "";
        String entrancePort = "";
        String exitPort = "";
        String etaText = "";
        int stepRemainSec = -1;
        String stepArriveClock = "";
        int etaRemainSec = -1;
        boolean inTransfer = false;
        boolean waitingTransfer = false;
        boolean navStarted = false;
        long lastBindMs = 0L;

        // 换乘步行/骑行引导信息（type=9 transferWalkBikeInfo）
        String transferGuideInfo = "";
        String transferDisInfo = "";
        String transferNextDisInfo = "";
        String transferTimeInfo = "";
        String transferIconBase64 = "";
        int transferBwalkFlag = 0;

        // 实时候车信息（type=4）
        boolean rtIsSubway = false;
        String rtLineName = "";
        String rtStationName = "";
        int rtRemainStations = -1;
        int rtRemainSec = -1;
        String rtEtwText = "";
        String rtArriveClock = "";
        int rtArrivalStatus = 0;
        String rtArriveSchedule = "";
        String rtHeadway = "";
        String rtRealtimeText = "";
        String rtDirection = "";
        int rtStepIndex = -1;
        long rtOemUpdatedMs = 0L;

        int lastVibFp = 0;
        final Set<String> vibAlertLatched = new HashSet<String>();
        String lastRenderSig = "";
        int walkInitialMeters = -1;
        int walkProgressStepIndex = -1;

        void reset() {
            steps.clear();
            stepIndex = -1;
            stepType = -1;
            remainStations = -1;
            maxRemainInStep = -1;
            isStartPoint = false;
            isEndPoint = false;
            isFinalStep = false;
            startPointName = "";
            endPointName = "";
            remainDis = "";
            totalDis = "";
            totalDur = "";
            curStation = "";
            nextStation = "";
            bindStatus = "";
            isSubway = false;
            isTransferStation = false;
            stationIndexInStep = -1;
            isNearStation = false;
            isUnderground = false;
            hasPassedForBsdl = -1;
            hasPassedConfirmed = false;
            stepRemainDisMeters = -1;
            boardedConfirmed = false;
            boardingCandidateSinceMs = 0L;
            boardingCandidateLastMs = 0L;
            lastBoardingDiag = "";
            entrancePort = "";
            exitPort = "";
            etaText = "";
            stepRemainSec = -1;
            stepArriveClock = "";
            etaRemainSec = -1;
            inTransfer = false;
            waitingTransfer = false;
            navStarted = false;
            lastBindMs = 0L;
            transferGuideInfo = "";
            transferDisInfo = "";
            transferNextDisInfo = "";
            transferTimeInfo = "";
            transferIconBase64 = "";
            transferBwalkFlag = 0;
            clearRealtime();
            lastVibFp = 0;
            vibAlertLatched.clear();
            lastRenderSig = "";
            walkInitialMeters = -1;
            walkProgressStepIndex = -1;
        }

        void clearRealtime() {
            rtIsSubway = false;
            rtLineName = "";
            rtStationName = "";
            rtRemainStations = -1;
            rtRemainSec = -1;
            rtEtwText = "";
            rtArriveClock = "";
            rtArrivalStatus = 0;
            rtArriveSchedule = "";
            rtHeadway = "";
            rtRealtimeText = "";
            rtDirection = "";
            rtStepIndex = -1;
            rtOemUpdatedMs = 0L;
        }

        StepInfo currentStep() {
            if (stepIndex >= 0 && stepIndex < steps.size()) {
                return steps.get(stepIndex);
            }
            return null;
        }

        StepInfo firstTransitStep() {
            for (StepInfo s : steps) {
                if (!s.lineName.isEmpty()) {
                    return s;
                }
            }
            return null;
        }

        int nextTransitStepIndex() {
            final int start = Math.max(0, stepIndex + 1);
            for (int i = start; i < steps.size(); i++) {
                if (!steps.get(i).lineName.isEmpty()) {
                    return i;
                }
            }
            return -1;
        }

        StepInfo nextTransitStep() {
            final int idx = nextTransitStepIndex();
            return idx >= 0 ? steps.get(idx) : null;
        }

        StepInfo prevTransitStep() {
            final int end = Math.min(steps.size() - 1, stepIndex - 1);
            for (int i = end; i >= 0; i--) {
                if (!steps.get(i).lineName.isEmpty()) {
                    return steps.get(i);
                }
            }
            return null;
        }
    }

    /** 步行/骑行/驾车共用的导航状态与震动状态机。 */
    private static final class NavSession {
        String mode = ""; // "walk" / "bike" / "car"
        boolean hasState = false;
        int lastAngle = 0;
        int lastMeters = -1;
        int lastBucket = 0;
        boolean lastOffRoute = false;
        String lastRenderSig = "";

        // 驾车行程总距离基线（用于计算 0~100% 实时进度条）
        int initialRemainMeters = -1;
        int lastProgress = 0;

        // 驾车实时红绿灯缓存 + 最近一次驾车导航原始 JSON（红绿灯秒数刷新时原地重绘）
        int trafficDir = -1;
        int trafficColor = -1;
        int trafficCountdown = -1;
        long trafficUpdatedMs = 0L;
        // 步行/骑行实时红绿灯缓存（21=红 22=黄 23=绿）
        int walkTrafficStatus = -1;
        int walkTrafficCountDown = -1;
        int walkTrafficDist = -1;
        long walkTrafficUpdatedMs = 0L;
        boolean walkRed6sVibrated = false;
        int walkPrevRedCountDown = -1;
        JSONObject lastCarRoot = null;
        JSONObject lastWalkRoot = null;

        // 缓存最近一次解码的 Base64 图标，避免每帧重复解码
        String lastIconBase64 = "";
        byte[] lastIconPng = null;

        void reset() {
            mode = "";
            hasState = false;
            lastAngle = 0;
            lastMeters = -1;
            lastBucket = 0;
            lastOffRoute = false;
            lastRenderSig = "";
            initialRemainMeters = -1;
            lastProgress = 0;
            trafficDir = -1;
            trafficColor = -1;
            trafficCountdown = -1;
            trafficUpdatedMs = 0L;
            clearWalkTraffic();
            lastCarRoot = null;
            lastWalkRoot = null;
            lastIconBase64 = "";
            lastIconPng = null;
        }

        void clearWalkTraffic() {
            walkTrafficStatus = -1;
            walkTrafficCountDown = -1;
            walkTrafficDist = -1;
            walkTrafficUpdatedMs = 0L;
            walkRed6sVibrated = false;
            walkPrevRedCountDown = -1;
        }

        boolean isWalkTrafficActive(long now) {
            return (walkTrafficStatus == WALK_LIGHT_RED
                    || walkTrafficStatus == WALK_LIGHT_YELLOW
                    || walkTrafficStatus == WALK_LIGHT_GREEN)
                    && walkTrafficUpdatedMs > 0L
                    && (now - walkTrafficUpdatedMs) <= WALK_TRAFFIC_TTL_MS;
        }

        String activeWalkTrafficSummary(long now) {
            if (!isWalkTrafficActive(now)) {
                return "";
            }
            if (walkTrafficStatus == WALK_LIGHT_RED) {
                return walkTrafficCountDown > 0 ? ("红灯:" + walkTrafficCountDown + "秒") : "红灯";
            }
            if (walkTrafficStatus == WALK_LIGHT_YELLOW) {
                return "黄灯";
            }
            if (walkTrafficStatus == WALK_LIGHT_GREEN) {
                return walkTrafficCountDown > 5 ? ("绿灯:" + walkTrafficCountDown + "秒") : "绿灯";
            }
            return "";
        }

        /** dist <= 120m 且红灯有效时返回剩余秒数，否则返回 0。 */
        int activeWalkCloseRedSeconds(long now) {
            if (!isWalkTrafficActive(now)
                    || walkTrafficStatus != WALK_LIGHT_RED
                    || walkTrafficDist < 0
                    || walkTrafficDist > WALK_CLOSE_RED_DIST_M
                    || walkTrafficCountDown <= 0) {
                return 0;
            }
            return walkTrafficCountDown;
        }

        String activeTrafficSummary() {
            if (trafficCountdown <= 0
                    || (System.currentTimeMillis() - trafficUpdatedMs) > CAR_TRAFFIC_TTL_MS) {
                return "";
            }
            final String c = trafficColorLabel(trafficColor);
            if (c.isEmpty()) {
                return "";
            }
            final String d = trafficDirLabel(trafficDir);
            return d + c + "灯" + trafficCountdown + "秒";
        }

        /** 若当前处于有效红灯（color==1）倒计时，返回剩余秒数，否则返回 0。 */
        int activeRedLightSeconds() {
            if (trafficColor != 1 || trafficCountdown <= 0
                    || (System.currentTimeMillis() - trafficUpdatedMs) > CAR_TRAFFIC_TTL_MS) {
                return 0;
            }
            return trafficCountdown;
        }
    }

    private static final class CruiseSession {
        String lastRenderSig = "";
        boolean vibrated = false;

        void reset() {
            lastRenderSig = "";
            vibrated = false;
        }
    }

    private static byte[] appIcon() {
        try {
            return FluidNotificationContent.drawableToPng(
                    sContext.getPackageManager().getApplicationIcon(BaiduTransitHook.BAIDU_MAP_PKG));
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            return null;
        }
    }

    private BaiduTransitBridge() {
    }

    static void install(Context context, AmapFluidBridge bridge) {
        if (context == null || !REGISTERED.compareAndSet(false, true)) {
            return;
        }
        Context app = context.getApplicationContext();
        sContext = app != null ? app : context;
        sClassLoader = sContext.getClassLoader();
        sTransport = bridge;
        try {
            final BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context receiverContext, Intent event) {
                    if (event == null || !BaiduTransitHook.ACTION.equals(event.getAction())) {
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        if (!BaiduTransitHook.BAIDU_MAP_PKG.equals(getSentFromPackage())) {
                            return;
                        }
                        try {
                            int uid = receiverContext.getPackageManager()
                                    .getApplicationInfo(BaiduTransitHook.BAIDU_MAP_PKG, 0).uid;
                            if (uid != getSentFromUid()) {
                                return;
                            }
                        } catch (android.content.pm.PackageManager.NameNotFoundException
                                | RuntimeException ignored) {
                            return;
                        }
                    }
                    try {
                        String scene = event.getStringExtra("scene");
                        int type = event.getIntExtra("type", -1);
                        String json = event.getStringExtra("json");
                        long sentAt = event.getLongExtra("sentAt", 0L);
                        String navSessionId = event.getStringExtra("navSessionId");
                        if (navSessionId != null && !navSessionId.isEmpty()) {
                            BaiduSeedlingChannel.setNavSessionId(navSessionId);
                        }
                        android.os.Bundle hostBundle = event.getBundleExtra("hostBundle");
                        android.os.IBinder hostToken = hostBundle != null ? hostBundle.getBinder("hostToken") : null;
                        if (hostToken != null) {
                            BaiduSeedlingChannel.bindHostToken(hostToken);
                        }
                        if (scene != null && json != null && !json.isEmpty()
                                && json.length() <= BaiduTransitHook.MAX_PAYLOAD) {
                            if (isStaleTrafficFrame(scene, json, sentAt)) {
                                return;
                            }
                            if (BaiduTransitHook.SCENE_END.equals(scene)) {
                                clearPendingForEnd(json);
                                bridge.queueFocus(new Runnable() {
                                    @Override
                                    public void run() {
                                        handleBroadcast(scene, type, json);
                                    }
                                });
                            } else {
                                String slotKey = replaceableSlotKey(scene, type);
                                if (slotKey != null) {
                                    boolean scheduleDrain = false;
                                    synchronized (PENDING_LOCK) {
                                        PENDING_LATEST.put(slotKey,
                                                new PendingFrame(scene, type, json, sentAt));
                                        if (!sDrainScheduled) {
                                            sDrainScheduled = true;
                                            scheduleDrain = true;
                                        }
                                    }
                                    if (scheduleDrain) {
                                        bridge.queueFocus(new Runnable() {
                                            @Override
                                            public void run() {
                                                drainPendingLatest();
                                            }
                                        });
                                    }
                                } else {
                                    bridge.queueFocus(new Runnable() {
                                        @Override
                                        public void run() {
                                            handleBroadcast(scene, type, json);
                                        }
                                    });
                                }
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // 广播数据不可读。
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sContext.registerReceiver(receiver, new IntentFilter(BaiduTransitHook.ACTION),
                        Context.RECEIVER_EXPORTED);
            } else {
                sContext.registerReceiver(receiver, new IntentFilter(BaiduTransitHook.ACTION));
            }
            Log.i(TAG, "navigation listener registered");
        } catch (RuntimeException e) {
            REGISTERED.set(false);
            Log.w(TAG, "listener setup failed " + e.getClass().getSimpleName());
        }
    }

    static boolean isActive() {
        return sBusCardInjected || sBusSuspendedByWalk || sNavCardInjected;
    }

    private static boolean isWalkNavActive() {
        return sNavCardInjected && BaiduTransitHook.SCENE_WALK.equals(sNavActiveScene);
    }

    static boolean isTransitAlertFp(int vibFp) {
        return vibFp == 8104 || vibFp == 8103 || vibFp == 8102 || vibFp == 8101
                || vibFp == 8200 || vibFp >= 8300;
    }

    static String transitVibPhase(String sceneName) {
        return ("public-transit".equals(sceneName) || "transit-arrive".equals(sceneName))
                ? "ride" : "wait";
    }

    static String vibLatchLineKey(TransitSession s, String phase) {
        if ("ride".equals(phase)) {
            StepInfo cur = s.currentStep();
            if (cur != null && !cur.lineName.isEmpty()) {
                return cur.lineName;
            }
            return s.rtLineName == null ? "" : s.rtLineName;
        }
        StepInfo next = s.nextTransitStep();
        if (next != null && !next.lineName.isEmpty()) {
            return next.lineName;
        }
        if (s.rtLineName != null && !s.rtLineName.isEmpty()) {
            return s.rtLineName;
        }
        StepInfo cur = s.currentStep();
        return (cur != null && cur.lineName != null) ? cur.lineName : "";
    }

    static String vibLatchKey(TransitSession s, String phase, int vibFp) {
        return s.stepIndex + "|" + vibLatchLineKey(s, phase) + "|" + phase + "|" + vibFp;
    }

    static boolean isVibLatched(TransitSession s, String phase, int vibFp) {
        return s.vibAlertLatched.contains(vibLatchKey(s, phase, vibFp));
    }

    static void markVibLatched(TransitSession s, String phase, int vibFp) {
        s.vibAlertLatched.add(vibLatchKey(s, phase, vibFp));
        if ("ride".equals(phase)) {
            if (vibFp == 8101) {
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8102));
            } else if (vibFp == 8103) {
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8101));
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8102));
            } else if (vibFp == 8200 || vibFp >= 8300) {
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8103));
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8101));
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8102));
            }
        } else {
            if (vibFp == 8103) {
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8101));
            } else if (vibFp == 8104) {
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8103));
                s.vibAlertLatched.add(vibLatchKey(s, phase, 8101));
            }
        }
    }

    /**
     * 当系统通知栏移除百度地图的常驻/前台导航通知时调用（典型场景：用户在后台划掉或强停百度地图）。
     * 等待短暂宽限期（1.5s），若期间未再收到任何百度地图新广播，则立即撤掉手表流体云卡片，避免残留僵尸卡。
     */
    static void onBaiduOngoingNotificationRemoved(ClassLoader cl) {
        final long removedAt = System.currentTimeMillis();
        synchronized (LOCK) {
            if (!sBusCardInjected && !sBusSuspendedByWalk && !sNavCardInjected) {
                return;
            }
            if (sRemovalGraceTask != null) {
                MAIN_HANDLER.removeCallbacks(sRemovalGraceTask);
            }
            final long gen = sSessionGen;
            final ClassLoader targetCl = cl != null ? cl : sClassLoader;
            sRemovalGraceTask = new Runnable() {
                @Override
                public void run() {
                    sTransport.queueFocus(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (LOCK) {
                                sRemovalGraceTask = null;
                                if (gen != sSessionGen) {
                                    return;
                                }
                                if ((sBusCardInjected || sBusSuspendedByWalk)
                                        && sBusLastActiveMs <= removedAt) {
                                    sBusSession.reset();
                                    removeBusCard(targetCl, "baidu-app-closed");
                                }
                                if (sNavCardInjected && sNavLastActiveMs <= removedAt) {
                                    sNavSession.reset();
                                    sCruiseSession.reset();
                                    removeNavCard(targetCl, "baidu-app-closed");
                                }
                            }
                        }
                    });
                }
            };
            MAIN_HANDLER.postDelayed(sRemovalGraceTask, ONGOING_REMOVED_GRACE_MS);
        }
    }

    private static void cancelRemovalGrace() {
        if (sRemovalGraceTask != null) {
            MAIN_HANDLER.removeCallbacks(sRemovalGraceTask);
            sRemovalGraceTask = null;
        }
    }

    private static void cancelCarCoalesce() {
        if (sCarCoalesceTask != null) {
            MAIN_HANDLER.removeCallbacks(sCarCoalesceTask);
            sCarCoalesceTask = null;
        }
    }

    private static void cancelWalkTrafficExpire() {
        if (sWalkTrafficExpireTask != null) {
            MAIN_HANDLER.removeCallbacks(sWalkTrafficExpireTask);
            sWalkTrafficExpireTask = null;
        }
    }

    private static void cancelWalkTrafficCoalesce() {
        if (sWalkTrafficCoalesceTask != null) {
            MAIN_HANDLER.removeCallbacks(sWalkTrafficCoalesceTask);
            sWalkTrafficCoalesceTask = null;
        }
    }

    private static String replaceableSlotKey(String scene, int type) {
        if (BaiduTransitHook.SCENE_WALK.equals(scene)
                || BaiduTransitHook.SCENE_WALK_TRAFFIC.equals(scene)
                || BaiduTransitHook.SCENE_CAR.equals(scene)
                || BaiduTransitHook.SCENE_CAR_TRAFFIC.equals(scene)
                || BaiduTransitHook.SCENE_CRUISE.equals(scene)) {
            return scene;
        }
        if (BaiduTransitHook.SCENE_BUS.equals(scene) && type == 4) {
            return "bus_rt";
        }
        return null;
    }

    private static boolean isStaleTrafficFrame(String scene, String json, long sentAt) {
        if (sentAt <= 0L || "{}".equals(json)) {
            return false;
        }
        long age = android.os.SystemClock.elapsedRealtime() - sentAt;
        if (BaiduTransitHook.SCENE_WALK_TRAFFIC.equals(scene)) {
            return age > STALE_WALK_TRAFFIC_DROP_MS;
        }
        if (BaiduTransitHook.SCENE_CAR_TRAFFIC.equals(scene)) {
            return age > STALE_CAR_TRAFFIC_DROP_MS;
        }
        return false;
    }

    private static void clearPendingForEnd(String subscribeValue) {
        synchronized (PENDING_LOCK) {
            if (BaiduTransitHook.END_ALL.equals(subscribeValue)) {
                PENDING_LATEST.clear();
            } else if (BaiduTransitHook.SUBSCRIBE_WALK.equals(subscribeValue)) {
                PENDING_LATEST.remove(BaiduTransitHook.SCENE_WALK);
                PENDING_LATEST.remove(BaiduTransitHook.SCENE_WALK_TRAFFIC);
            } else if (BaiduTransitHook.SUBSCRIBE_CAR.equals(subscribeValue)) {
                PENDING_LATEST.remove(BaiduTransitHook.SCENE_CAR);
                PENDING_LATEST.remove(BaiduTransitHook.SCENE_CAR_TRAFFIC);
            } else if (BaiduTransitHook.SUBSCRIBE_CRUISE.equals(subscribeValue)) {
                PENDING_LATEST.remove(BaiduTransitHook.SCENE_CRUISE);
            } else if (BaiduTransitHook.SUBSCRIBE_BUS.equals(subscribeValue)) {
                PENDING_LATEST.remove("bus_rt");
            }
        }
    }

    private static void drainPendingLatest() {
        final List<PendingFrame> batch;
        synchronized (PENDING_LOCK) {
            batch = new ArrayList<PendingFrame>(PENDING_LATEST.values());
            PENDING_LATEST.clear();
            sDrainScheduled = false;
        }
        for (int i = 0; i < batch.size(); i++) {
            final PendingFrame f = batch.get(i);
            if (isStaleTrafficFrame(f.scene, f.json, f.sentAt)) {
                continue;
            }
            handleBroadcast(f.scene, f.type, f.json);
        }
    }

    private static void handleBroadcast(String scene, int type, String json) {
        final ClassLoader cl = sClassLoader;
        if (cl == null) {
            return;
        }
        try {
            synchronized (LOCK) {
                switch (scene) {
                    case BaiduTransitHook.SCENE_END:
                        handleSceneEnd(cl, json);
                        return;
                    case BaiduTransitHook.SCENE_BUS:
                        handleBusBroadcast(cl, type, new JSONObject(json));
                        return;
                    case BaiduTransitHook.SCENE_WALK:
                        handleWalkBikeBroadcast(cl, new JSONObject(json));
                        return;
                    case BaiduTransitHook.SCENE_WALK_TRAFFIC:
                        handleWalkTrafficBroadcast(cl, new JSONObject(json));
                        return;
                    case BaiduTransitHook.SCENE_CAR:
                        handleCarBroadcast(cl, new JSONObject(json));
                        return;
                    case BaiduTransitHook.SCENE_CAR_TRAFFIC:
                        handleCarTrafficBroadcast(cl, new JSONObject(json));
                        return;
                    case BaiduTransitHook.SCENE_CRUISE:
                        handleCruiseBroadcast(cl, new JSONObject(json));
                        return;
                    default:
                        return;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "[BAIDU_GUIDE_BRIDGE] handleBroadcast error (scene=" + scene
                    + ", type=" + type + "): " + t.getClass().getSimpleName());
        }
    }

    // ==================================================================
    // 统一结束处理
    // ==================================================================

    private static void handleSceneEnd(ClassLoader cl, String subscribeValue) {
        sSessionGen++;
        cancelDeliveryRetry();
        if (BaiduTransitHook.END_ALL.equals(subscribeValue)) {
            sBusSession.reset();
            sNavSession.reset();
            sCruiseSession.reset();
            removeBusCard(cl, "service-destroy");
            removeNavCard(cl, "service-destroy");
            return;
        }
        if (BaiduTransitHook.SUBSCRIBE_BUS.equals(subscribeValue)) {
            sBusSession.reset();
            removeBusCard(cl, "end:" + subscribeValue);
            return;
        }
        final String endedScene;
        if (BaiduTransitHook.SUBSCRIBE_WALK.equals(subscribeValue)) {
            endedScene = BaiduTransitHook.SCENE_WALK;
            if ("walk".equals(sNavSession.mode) || "bike".equals(sNavSession.mode)) {
                sNavSession.reset();
            }
        } else if (BaiduTransitHook.SUBSCRIBE_CAR.equals(subscribeValue)) {
            endedScene = BaiduTransitHook.SCENE_CAR;
            if ("car".equals(sNavSession.mode)) {
                sNavSession.reset();
            }
        } else if (BaiduTransitHook.SUBSCRIBE_CRUISE.equals(subscribeValue)) {
            endedScene = BaiduTransitHook.SCENE_CRUISE;
            sCruiseSession.reset();
        } else {
            return;
        }

        if (endedScene.equals(sNavActiveScene)) {
            removeNavCard(cl, "end:" + subscribeValue);
        }
    }

    private static void cancelReassertWalk() {
        if (sReassertWalkTask != null) {
            MAIN_HANDLER.removeCallbacks(sReassertWalkTask);
            sReassertWalkTask = null;
        }
    }

    private static void scheduleReassertWalk(final ClassLoader cl) {
        cancelReassertWalk();
        final long gen = sSessionGen;
        sReassertWalkTask = new Runnable() {
            @Override
            public void run() {
                sTransport.queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        synchronized (LOCK) {
                            sReassertWalkTask = null;
                            if (gen != sSessionGen || !isWalkNavActive()) {
                                return;
                            }
                            suspendBusCardForWalk();
                            reassertWalkSilently();
                        }
                    }
                });
            }
        };
        MAIN_HANDLER.postDelayed(sReassertWalkTask, BUS_ALERT_DISPLAY_MS);
    }

    private static void reassertWalkSilently() {
        if (sLastWalkSpec == null || !isWalkNavActive()) {
            return;
        }
        if (sTransport.postBaiduGuide(sContext, NAV_CARD_ID,
                sLastWalkTitle, sLastWalkBody, sLastWalkSpec, 0)) {
            long now = System.currentTimeMillis();
            sNavLastActiveMs = now;
            sNavLastPushMs = now;
            Log.i(TAG, "reasserted walk card priority after bus alert");
        }
    }

    private static void cancelDeliveryRetry() {
        if (sDeliveryRetryTask != null) {
            MAIN_HANDLER.removeCallbacks(sDeliveryRetryTask);
            sDeliveryRetryTask = null;
        }
        sDeliveryRetryAttempt = 0;
    }

    private static void scheduleDeliveryRetry() {
        if (sDeliveryRetryAttempt >= 5 || sTransport == null || sContext == null) {
            return;
        }
        if (sDeliveryRetryTask != null) {
            MAIN_HANDLER.removeCallbacks(sDeliveryRetryTask);
        }
        final int attempt = sDeliveryRetryAttempt++;
        final long delayMs = 1500L << Math.min(attempt, 3);
        final long gen = sSessionGen;
        sDeliveryRetryTask = new Runnable() {
            @Override
            public void run() {
                sTransport.queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        synchronized (LOCK) {
                            sDeliveryRetryTask = null;
                            if (gen != sSessionGen) {
                                return;
                            }
                        }
                        replayActiveIfNeeded();
                    }
                });
            }
        };
        MAIN_HANDLER.postDelayed(sDeliveryRetryTask, delayMs);
    }

    static void replayActiveIfNeeded() {
        synchronized (LOCK) {
            if (sContext == null || sTransport == null) {
                return;
            }
            if ((isWalkNavActive() || (!sBusCardInjected && sNavLastActiveMs > 0L
                    && (BaiduTransitHook.SCENE_WALK.equals(sNavActiveScene)
                    || sNavActiveScene.isEmpty()))) && sLastWalkSpec != null) {
                if (sTransport.postBaiduGuide(sContext, NAV_CARD_ID,
                        sLastWalkTitle, sLastWalkBody, sLastWalkSpec, 0)) {
                    sNavCardInjected = true;
                    if (sNavActiveScene.isEmpty()) {
                        sNavActiveScene = BaiduTransitHook.SCENE_WALK;
                    }
                    cancelDeliveryRetry();
                    Log.i(TAG, "replayed baidu walk card");
                } else {
                    scheduleDeliveryRetry();
                }
                return;
            }
            if ((sBusCardInjected || sBusLastActiveMs > 0L)
                    && !sBusSuspendedByWalk && sLastBusSpec != null) {
                if (sTransport.postBaiduGuide(sContext, BUS_CARD_ID,
                        sLastBusTitle, sLastBusBody, sLastBusSpec, 0)) {
                    sBusCardInjected = true;
                    cancelDeliveryRetry();
                    Log.i(TAG, "replayed baidu bus card");
                } else {
                    scheduleDeliveryRetry();
                }
            }
        }
    }

    private static void removeBusCard(ClassLoader cl, String reason) {
        sSessionGen++;
        cancelDeliveryRetry();
        cancelRemovalGrace();
        cancelReassertWalk();
        final boolean wasInjected = sBusCardInjected;
        sBusCardInjected = false;
        sBusSuspendedByWalk = false;
        sBusLastActiveMs = 0L;
        sBusLastPushMs = 0L;
        sLastBusAlertMs = 0L;
        sLastBusTitle = "";
        sLastBusBody = "";
        sLastBusSpec = null;
        if (wasInjected && cl != null) {
            boolean sent = sTransport.removeBaiduGuide(sContext, BUS_CARD_ID);
            Log.i(TAG, "remove bus submitted=" + sent + " (" + reason + ")");
        }
        if (!sNavCardInjected) {
            BaiduSeedlingChannel.setNavSessionId("");
        }
    }

    private static void suspendBusCardForWalk() {
        if (!sBusCardInjected) {
            return;
        }
        sTransport.removeBaiduExternalGuide(sContext, BUS_CARD_ID);
        sBusCardInjected = false;
        sBusSuspendedByWalk = true;
        Log.i(TAG, "suspended bus card for walk priority");
    }

    private static void restoreSuspendedBusCardIfNeeded(ClassLoader cl) {
        if (!sBusSuspendedByWalk) {
            return;
        }
        sBusSuspendedByWalk = false;
        if (cl == null || sLastBusSpec == null || sBusLastActiveMs <= 0L) {
            return;
        }
        if (sTransport.postBaiduGuide(sContext, BUS_CARD_ID,
                sLastBusTitle, sLastBusBody, sLastBusSpec, 0)) {
            sBusCardInjected = true;
            sBusLastPushMs = System.currentTimeMillis();
            Log.i(TAG, "restored suspended bus card silently");
        }
    }

    private static void removeNavCard(ClassLoader cl, String reason) {
        sSessionGen++;
        cancelDeliveryRetry();
        cancelRemovalGrace();
        cancelReassertWalk();
        cancelCarCoalesce();
        cancelWalkTrafficExpire();
        cancelWalkTrafficCoalesce();
        sLastCarPushMs = 0L;
        sLastWalkTrafficPushMs = 0L;
        final boolean wasInjected = sNavCardInjected;
        sNavCardInjected = false;
        sNavActiveScene = "";
        sNavLastActiveMs = 0L;
        sNavLastPushMs = 0L;
        sLastWalkTitle = "";
        sLastWalkBody = "";
        sLastWalkSpec = null;
        if (wasInjected && cl != null) {
            boolean sent = sTransport.removeBaiduGuide(sContext, NAV_CARD_ID);
            Log.i(TAG, "remove nav submitted=" + sent + " (" + reason + ")");
        }
        if (!sBusCardInjected && !sBusSuspendedByWalk) {
            BaiduSeedlingChannel.setNavSessionId("");
        }
        if (!reason.startsWith("service-destroy") && !reason.startsWith("baidu-app-closed")) {
            restoreSuspendedBusCardIfNeeded(cl);
        }
    }

    // ==================================================================
    // 场景 1：公交 / 地铁（ExtBusGuideInfo）
    // ==================================================================

    private static void handleBusBroadcast(ClassLoader cl, int type, JSONObject root) {
        if (type == 8 || type == 11 || type == 12) {
            sBusSession.reset();
            removeBusCard(cl, "bus type=" + type);
            return;
        }
        if (type == 4 && !sBusSession.navStarted) {
            return;
        }

        sBusLastActiveMs = System.currentTimeMillis();

        switch (type) {
            case 1: // NAV_START
                sSessionGen++;
                sBusSession.reset();
                sBusSession.navStarted = true;
                if (sTransport != null && sContext != null) {
                    sTransport.clearBaiduFocusCards(sContext);
                }
                return;
            case 2: // OVERVIEW
                parseOverview(root, sBusSession);
                Log.i(TAG, "[BAIDU_GUIDE_BRIDGE] bus overview steps=" + sBusSession.steps.size());
                return;
            case 3: // BIND_DATA（当前所在站 / 剩余站数 / 进出站口）
                parseBindData(root, sBusSession);
                updateBoardingConfirmation(sBusSession);
                sBusSession.navStarted = true;
                sBusSession.lastBindMs = System.currentTimeMillis();
                sBusSession.inTransfer = false;
                final StepInfo curStepBind = sBusSession.currentStep();
                final boolean waitingAtStopBind = isWaitingAtBusBoardingStop(sBusSession);
                final String bDiag = "step=" + sBusSession.stepIndex
                        + " stIdx=" + sBusSession.stationIndexInStep
                        + " stopNum=" + (curStepBind != null ? curStepBind.stopNum : -1)
                        + " rem=" + sBusSession.remainStations
                        + " hasPassed=" + sBusSession.hasPassedForBsdl
                        + " conf=" + sBusSession.hasPassedConfirmed
                        + " bind=" + sBusSession.bindStatus
                        + " boarded=" + sBusSession.boardedConfirmed
                        + " wait=" + waitingAtStopBind;
                if (!bDiag.equals(sBusSession.lastBoardingDiag)) {
                    sBusSession.lastBoardingDiag = bDiag;
                    Log.i(TAG, "[BAIDU_BOARD] " + bDiag);
                }
                boolean atTransferAlighting = false;
                if (curStepBind != null && !curStepBind.lineName.isEmpty()) {
                    atTransferAlighting = sBusSession.waitingTransfer
                            || (sBusSession.remainStations <= 0 && !sBusSession.isStartPoint
                            && sBusSession.nextTransitStep() != null
                            && (sBusSession.isEndPoint || sBusSession.maxRemainInStep > 0
                            || sameStationName(sBusSession.curStation, curStepBind.endName)));
                    if (!atTransferAlighting && !waitingAtStopBind) {
                        sBusSession.clearRealtime();
                    }
                }
                if (isWalkNavActive() && sNavSession.lastWalkRoot != null
                        && (curStepBind == null || curStepBind.lineName.isEmpty()
                        || atTransferAlighting || waitingAtStopBind)) {
                    if (sBusCardInjected) {
                        cancelReassertWalk();
                        suspendBusCardForWalk();
                    }
                    handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true);
                    return;
                }
                pushTransitCard(cl, sBusSession, false);
                return;
            case 4: // REALTIME（实时公交/地铁到站）
                final StepInfo cur = sBusSession.currentStep();
                final boolean walkActiveRt = isWalkNavActive();
                final boolean waitingAtStopRt = isWaitingAtBusBoardingStop(sBusSession);
                final boolean isRidingTransit = !walkActiveRt && !waitingAtStopRt
                        && cur != null && !cur.lineName.isEmpty()
                        && !sBusSession.inTransfer && !sBusSession.waitingTransfer;
                if (isRidingTransit || sBusSession.isFinalStep) {
                    return;
                }
                parseRealtime(root, sBusSession);
                if (walkActiveRt && sNavSession.lastWalkRoot != null) {
                    handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true);
                    return;
                }
                if (sBusSession.lastBindMs <= 0L && !sBusCardInjected) {
                    return;
                }
                if (!sBusSession.steps.isEmpty() && (cur == null || cur.lineName.isEmpty()
                        || sBusSession.inTransfer || sBusSession.waitingTransfer || waitingAtStopRt)) {
                    pushTransitCard(cl, sBusSession, sBusSession.inTransfer);
                } else if (sBusSession.steps.isEmpty()) {
                    pushRealtimeCard(cl, sBusSession);
                }
                return;
            case 5: // ETA
                parseEta(root, sBusSession);
                if ((sBusCardInjected || sBusSuspendedByWalk) && !sBusSession.curStation.isEmpty()) {
                    pushTransitCard(cl, sBusSession, false);
                }
                return;
            case 9: // TRANSFER（换乘提示 + transferWalkBikeInfo 换乘步行/骑行引导）
                sBusSession.navStarted = true;
                sBusSession.inTransfer = true;
                parseBindData(root, sBusSession);
                if (root.has("extRealtimeInfoList") || root.has("oemRealtimeList")) {
                    parseRealtime(root, sBusSession);
                }
                parseTransferWalkBike(root, sBusSession);
                pushTransitCard(cl, sBusSession, true);
                return;
            case 10: // TRANSFER_END
                sBusSession.inTransfer = false;
                sBusSession.transferGuideInfo = "";
                sBusSession.transferDisInfo = "";
                sBusSession.transferNextDisInfo = "";
                sBusSession.transferTimeInfo = "";
                sBusSession.transferIconBase64 = "";
                sBusSession.transferBwalkFlag = 0;
                return;
            default:
                return;
        }
    }

    // ==================================================================
    // 场景 2：步行 / 骑行（ExtGuideInfo）
    // ==================================================================

    private static void handleWalkBikeBroadcast(ClassLoader cl, JSONObject root) {
        handleWalkBikeBroadcast(cl, root, false);
    }

    private static int compensateWalkTrafficCountdown(int status, int rawCd) {
        if ((status == WALK_LIGHT_RED || status == WALK_LIGHT_GREEN) && rawCd > 1) {
            return rawCd - 1;
        }
        return rawCd;
    }

    private static String stripLeadingDistancePrefix(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return LEADING_DIST_PREFIX_PATTERN.matcher(text).replaceFirst("").trim();
    }

    private static void handleWalkTrafficBroadcast(final ClassLoader cl, JSONObject root) {
        final int status = root.optInt("lightStatus", -1);
        final int rawCd = root.optInt("countDown", -1);
        final int displayCd = compensateWalkTrafficCountdown(status, rawCd);
        final int dist = root.optInt("dist", -1);
        final long now = System.currentTimeMillis();

        if (status != WALK_LIGHT_RED && status != WALK_LIGHT_YELLOW && status != WALK_LIGHT_GREEN) {
            cancelWalkTrafficExpire();
            cancelWalkTrafficCoalesce();
            final boolean wasActive = sNavSession.walkTrafficStatus != -1;
            sNavSession.clearWalkTraffic();
            if (wasActive && isWalkNavActive() && sNavSession.lastWalkRoot != null) {
                handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true, false);
            }
            return;
        }

        final boolean wasCloseRed = sNavSession.activeWalkCloseRedSeconds(now) > 0;
        final boolean statusChanged = status != sNavSession.walkTrafficStatus;

        sNavSession.walkTrafficStatus = status;
        sNavSession.walkTrafficCountDown = displayCd;
        sNavSession.walkTrafficDist = dist;
        sNavSession.walkTrafficUpdatedMs = now;

        final boolean isCloseRed = sNavSession.activeWalkCloseRedSeconds(now) > 0;
        final boolean closeRedChanged = wasCloseRed != isCloseRed;

        cancelWalkTrafficExpire();
        final long expireGen = sSessionGen;
        sWalkTrafficExpireTask = new Runnable() {
            @Override
            public void run() {
                sTransport.queueFocus(new Runnable() {
                    @Override
                    public void run() {
                        synchronized (LOCK) {
                            sWalkTrafficExpireTask = null;
                            if (expireGen != sSessionGen) {
                                return;
                            }
                            final long expireNow = System.currentTimeMillis();
                            if (sNavSession.walkTrafficUpdatedMs > 0L
                                    && (expireNow - sNavSession.walkTrafficUpdatedMs) >= WALK_TRAFFIC_TTL_MS) {
                                sNavSession.clearWalkTraffic();
                                if (isWalkNavActive() && sNavSession.lastWalkRoot != null) {
                                    handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true, false);
                                }
                            }
                        }
                    }
                });
            }
        };
        MAIN_HANDLER.postDelayed(sWalkTrafficExpireTask, WALK_TRAFFIC_TTL_MS + 100L);

        if (!isWalkNavActive() || sNavSession.lastWalkRoot == null) {
            return;
        }

        final boolean inCloseRange = dist >= 0 && dist <= WALK_CLOSE_RED_DIST_M;
        boolean triggerRed6sVib = false;
        if (status == WALK_LIGHT_RED) {
            if (displayCd > 10) {
                sNavSession.walkRed6sVibrated = false;
            }
            if (inCloseRange && !sNavSession.walkRed6sVibrated && displayCd > 0
                    && (displayCd == 6 || (sNavSession.walkPrevRedCountDown > 6 && displayCd <= 6))) {
                sNavSession.walkRed6sVibrated = true;
                triggerRed6sVib = true;
            }
            sNavSession.walkPrevRedCountDown = displayCd;
        } else {
            sNavSession.walkRed6sVibrated = false;
            sNavSession.walkPrevRedCountDown = -1;
        }

        if (statusChanged || triggerRed6sVib) {
            Log.i(TAG, "walk_tl status=" + status + " rawCd=" + rawCd
                    + " cd=" + displayCd + " dist=" + dist + " vib6s=" + triggerRed6sVib);
        }

        final boolean urgent = triggerRed6sVib || statusChanged || closeRedChanged
                || isCloseRed || (status == WALK_LIGHT_RED && inCloseRange && displayCd > 0 && displayCd <= 10);
        if (urgent) {
            cancelWalkTrafficCoalesce();
            sLastWalkTrafficPushMs = now;
            handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true, triggerRed6sVib);
            return;
        }
        final long elapsed = now - sLastWalkTrafficPushMs;
        if (sLastWalkTrafficPushMs > 0L && elapsed < WALK_TRAFFIC_FAR_COALESCE_MS) {
            if (sWalkTrafficCoalesceTask == null) {
                final long delay = Math.max(80L, WALK_TRAFFIC_FAR_COALESCE_MS - elapsed);
                final long coalGen = sSessionGen;
                sWalkTrafficCoalesceTask = new Runnable() {
                    @Override
                    public void run() {
                        sTransport.queueFocus(new Runnable() {
                            @Override
                            public void run() {
                                synchronized (LOCK) {
                                    sWalkTrafficCoalesceTask = null;
                                    if (coalGen != sSessionGen) {
                                        return;
                                    }
                                    if (isWalkNavActive() && sNavSession.lastWalkRoot != null) {
                                        sLastWalkTrafficPushMs = System.currentTimeMillis();
                                        handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true, false);
                                    }
                                }
                            }
                        });
                    }
                };
                MAIN_HANDLER.postDelayed(sWalkTrafficCoalesceTask, delay);
            }
            return;
        }
        cancelWalkTrafficCoalesce();
        sLastWalkTrafficPushMs = now;
        handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true, false);
    }

    private static void handleWalkBikeBroadcast(ClassLoader cl, JSONObject root, boolean fromBusRefresh) {
        handleWalkBikeBroadcast(cl, root, fromBusRefresh, false);
    }

    private static void handleWalkBikeBroadcast(ClassLoader cl, JSONObject root,
                                                boolean fromBusRefresh, boolean forceVibrate) {
        final String guideInfo = root.optString("guideInfo", "").trim();
        final String disInfo = root.optString("disInfo", "").trim();
        final String nextDisInfo = root.optString("nextDisInfo", "").trim();
        final String timeInfo = root.optString("timeInfo", "").trim();
        final String iconBase64 = root.optString("icon", "").trim();
        final String jumpLink = root.optString("jumpLink", "").trim();
        final int bwalkFlag = root.optInt("bwalkFlag", 0);
        final double rawPercent = root.optDouble("percent", -1.0);

        if (guideInfo.isEmpty() && nextDisInfo.isEmpty() && disInfo.isEmpty()) {
            return;
        }

        final boolean isBike = bwalkFlag != 0 || jumpLink.contains("bikenavi");
        final String mode = isBike ? "bike" : "walk";
        if (!mode.equals(sNavSession.mode)) {
            sNavSession.reset();
            sNavSession.mode = mode;
        }
        if (!fromBusRefresh) {
            final long walkUpdateNow = System.currentTimeMillis();
            sNavLastActiveMs = walkUpdateNow;
            sNavSession.lastWalkRoot = root;
            cancelWalkTrafficCoalesce();
            sLastWalkTrafficPushMs = walkUpdateNow;
        }

        // 按手表原生导航卡片双行拆分：
        //   B1 = 距离 + 转向动作（如 "23米后左转"）
        //   C1/C2 = 目标道路/补充指引（如 "到马路斜对面"）
        final String[] lines = splitNavTwoLines(nextDisInfo, guideInfo);
        final String line1 = !lines[0].isEmpty() ? lines[0]
                : (!nextDisInfo.isEmpty() ? nextDisInfo : "前方直行");
        final long walkNow = System.currentTimeMillis();
        final String walkTrafficText = sNavSession.activeWalkTrafficSummary(walkNow);
        final String[] transitRtParts = buildWalkTransitRealtimeParts(sBusSession);
        final String transitRtText = transitRtParts[0];
        final String transitRtCompact = transitRtParts[1];

        // 底部进度条左侧文案：剩余距离 + 剩余时间（如 "剩余2km，约9分钟"）
        final String remainSummary = buildRemainSummary(disInfo, timeInfo, isBike ? "骑行导航中" : "步行导航中");

        // 进度条百分比（0~100；百度 percent 固定为 0~100 刻度，不做 <=1.0 *100 放大以免起步跳满再归零）
        int progress = sNavSession.lastProgress;
        if (rawPercent > 0.0 && rawPercent <= 100.0) {
            progress = clampPercent((int) Math.round(rawPercent));
            sNavSession.lastProgress = progress;
        } else {
            // 若 rawPercent 尚未上报或为 0，则按剩余总距离动态估算进度
            final int curRemainMeters = FluidTemplateRouter.distanceMeters(disInfo, "");
            if (curRemainMeters > 0) {
                if (sNavSession.initialRemainMeters <= 0
                        || curRemainMeters > sNavSession.initialRemainMeters) {
                    sNavSession.initialRemainMeters = curRemainMeters;
                }
                if (sNavSession.initialRemainMeters > 0) {
                    progress = clampPercent((int) Math.round(
                            (sNavSession.initialRemainMeters - curRemainMeters) * 100.0
                                    / sNavSession.initialRemainMeters));
                    sNavSession.lastProgress = progress;
                }
            }
        }

        final String allText = line1 + " " + lines[1] + " " + guideInfo;
        final String distText = !nextDisInfo.isEmpty()
                ? nextDisInfo : FluidTemplateRouter.distanceText(line1, guideInfo);
        final int meters = FluidTemplateRouter.distanceMeters(
                !nextDisInfo.isEmpty() ? nextDisInfo : line1, "");
        final int angle = FluidTemplateRouter.turnAngle(guideInfo.isEmpty() ? line1 : guideInfo);
        final boolean offRoute = isOffRouteText(allText);

        final byte[] arrowPng = decodeOrFallbackArrow(iconBase64, guideInfo.isEmpty() ? line1 : guideInfo);
        final byte[] appIcon = appIcon();

        final String strippedLine1 = stripLeadingDistancePrefix(line1);
        final String displayLine1 = !strippedLine1.isEmpty() ? strippedLine1 : line1;
        String line2 = lines[1];
        if (!walkTrafficText.isEmpty()) {
            line2 = line2.isEmpty() ? walkTrafficText : (line2 + "  " + walkTrafficText);
        }
        if (!transitRtText.isEmpty()) {
            line2 = line2.isEmpty() ? transitRtText : (line2 + "  " + transitRtText);
        }

        final FluidTemplateSpec spec = build2NodeNavSpec(
                isBike ? "baidu-bike" : "baidu-walk",
                mode,
                displayLine1,
                line2,
                remainSummary,
                distText,
                allText,
                arrowPng,
                appIcon,
                progress,
                0xFF2B8CFF,
                0
        );
        final int closeRedSec = sNavSession.activeWalkCloseRedSeconds(walkNow);
        if (closeRedSec > 0) {
            final String redStr = String.valueOf(closeRedSec);
            spec.addText("B0", redStr, 0xFFFF4D4F, 0);
            spec.indicatorRightText = redStr;
            spec.indicatorRightColor = 0xFFFF4D4F;
        }
        if (!transitRtCompact.isEmpty()
                && (spec.indicatorRightText == null || spec.indicatorRightText.isEmpty())) {
            final String rtShort = shortStr(transitRtCompact, 6);
            if (!rtShort.isEmpty() && !rtShort.equals(spec.indicatorText)) {
                spec.addText("B0", rtShort, 0xFF7FD4FF, 0);
                spec.indicatorRightText = rtShort;
                spec.indicatorRightColor = 0xFF7FD4FF;
            }
        }
        if (!isNavArrivalText(line1)
                && (spec.indicatorRightText == null || spec.indicatorRightText.isEmpty())) {
            final String remainTime = extractNavRemainTime(timeInfo);
            if (!remainTime.isEmpty() && !remainTime.equals(spec.indicatorText)) {
                spec.addText("B0", remainTime, 0xFF34C759, 0);
                spec.indicatorRightText = remainTime;
                spec.indicatorRightColor = 0xFF34C759;
            }
        }

        final String renderSig = mode + "|" + displayLine1 + "|" + line2 + "|" + remainSummary
                + "|" + progress + "|" + closeRedSec + "|" + spec.indicatorRightText
                + "|" + spec.indicatorRightColor
                + "|" + (iconBase64.isEmpty() ? "" : iconBase64.hashCode());
        pushNavCard(cl, BaiduTransitHook.SCENE_WALK, displayLine1,
                line2.isEmpty() ? remainSummary : line2, spec,
                angle, meters, offRoute, renderSig, forceVibrate);
    }

    // ==================================================================
    // 场景 3：驾车导航（ExtCarGuideInfo + ExtCarTrafficInfo）— 原生 2 段进度条样式
    // ==================================================================

    private static void handleCarTrafficBroadcast(ClassLoader cl, JSONObject root) {
        final int dir = root.optInt("direction", -1);
        final int color = root.optInt("color", -1);
        final int countdown = root.optInt("countdownTime", -1);
        final boolean changed = dir != sNavSession.trafficDir
                || color != sNavSession.trafficColor
                || countdown != sNavSession.trafficCountdown;
        sNavSession.trafficDir = dir;
        sNavSession.trafficColor = color;
        sNavSession.trafficCountdown = countdown;
        sNavSession.trafficUpdatedMs = System.currentTimeMillis();

        // 红绿灯倒计时变化时，若当前正处于驾车导航，合并到驾车推卡节流窗口内重绘，
        // 避免 ExtCarGuideInfo 与 ExtCarTrafficInfo 毫秒级连发压爆手表指示窗刷新队列。
        if (changed && BaiduTransitHook.SCENE_CAR.equals(sNavActiveScene)
                && sNavSession.lastCarRoot != null) {
            handleCarBroadcast(cl, sNavSession.lastCarRoot, false);
        }
    }

    private static void handleCarBroadcast(ClassLoader cl, JSONObject root) {
        handleCarBroadcast(cl, root, false);
    }

    private static void handleCarBroadcast(ClassLoader cl, JSONObject root, boolean fromCoalesce) {
        final String mainNavInfo = root.optString("mainNavInfo", "").trim();
        final String subNavInfo = root.optString("subNavInfo", "").trim();
        final String distance = root.optString("distance", "").trim();
        final String distanceUnit = root.optString("distanceUnit", "").trim();
        final String operation = root.optString("operation", "").trim();
        final String where = root.optString("where", "").trim();
        final String remainDistance = root.optString("remainDistance", "").trim();
        final String remainDistanceUnit = root.optString("remainDistanceUnit", "").trim();
        final String arriveTime = root.optString("arriveTime", "").trim();
        final String turnImage = root.optString("turnImage", "").trim();

        final String nextDist = distance.isEmpty() ? "" : (distance + distanceUnit);

        // 双行拆分：
        //   B1 = 距离 + 转向动作（如 "200米后左转"）
        //   C1/C2 = 目标道路 + 实时红绿灯（如 "进入解放路 · 红灯25秒"）
        final String line1;
        String line2;
        if (!nextDist.isEmpty() && !operation.isEmpty()) {
            final String op = operation.startsWith("后") ? operation : ("后" + operation);
            line1 = nextDist + op;
            line2 = !where.isEmpty() ? where : subNavInfo;
        } else if (!mainNavInfo.isEmpty()) {
            final String[] parts = splitNavTwoLines(nextDist, mainNavInfo);
            line1 = parts[0];
            line2 = !parts[1].isEmpty() ? parts[1] : (!where.isEmpty() ? where : subNavInfo);
        } else if (!nextDist.isEmpty() || !where.isEmpty()) {
            line1 = !nextDist.isEmpty() ? nextDist : where;
            line2 = !nextDist.isEmpty() ? where : subNavInfo;
        } else {
            return;
        }

        if (!"car".equals(sNavSession.mode)) {
            sNavSession.reset();
            sNavSession.mode = "car";
        }
        sNavSession.lastCarRoot = root;
        sNavLastActiveMs = System.currentTimeMillis();

        // 融合驾车红绿灯倒计时到副标题
        final String trafficText = sNavSession.activeTrafficSummary();
        if (!trafficText.isEmpty()) {
            line2 = line2.isEmpty() ? trafficText : (line2 + " · " + trafficText);
        }

        // 底部进度条左侧文案：剩余里程 + 预计到达
        final String remainDisStr = remainDistance.isEmpty()
                ? "" : ("剩余" + remainDistance + remainDistanceUnit);
        final String remainSummary = buildRemainSummary(remainDisStr, arriveTime, "驾车导航中");

        // 根据剩余总里程估算驾车 0~100% 实时进度
        final int curRemainMeters = parseDistanceMeters(remainDistance, remainDistanceUnit, "");
        if (curRemainMeters > 0) {
            if (sNavSession.initialRemainMeters <= 0 || curRemainMeters > sNavSession.initialRemainMeters) {
                sNavSession.initialRemainMeters = curRemainMeters;
            }
            if (sNavSession.initialRemainMeters > 0) {
                final int pct = (int) Math.round(
                        (sNavSession.initialRemainMeters - curRemainMeters) * 100.0
                                / sNavSession.initialRemainMeters);
                sNavSession.lastProgress = clampPercent(pct);
            }
        }

        final String maneuverText = !operation.isEmpty() ? operation : (mainNavInfo + " " + line1);
        final int meters = parseDistanceMeters(distance, distanceUnit, line1);
        final int angle = FluidTemplateRouter.turnAngle(maneuverText);
        final boolean offRoute = isOffRouteText(line1 + " " + line2 + " " + mainNavInfo);

        final byte[] arrowPng = decodeOrFallbackArrow(turnImage, maneuverText);
        final byte[] appIcon = appIcon();

        final String strippedCarLine1 = stripLeadingDistancePrefix(line1);
        final String displayCarLine1 = !strippedCarLine1.isEmpty() ? strippedCarLine1 : line1;
        final int redSec = sNavSession.activeRedLightSeconds();
        final FluidTemplateSpec spec = build2NodeNavSpec(
                "baidu-car",
                "car",
                displayCarLine1,
                line2,
                remainSummary,
                nextDist,
                maneuverText + " " + line1,
                arrowPng,
                appIcon,
                sNavSession.lastProgress,
                0xFF2B8CFF,
                redSec
        );
        if (!isNavArrivalText(line1)
                && (spec.indicatorRightText == null || spec.indicatorRightText.isEmpty())) {
            final String remainTime = extractNavRemainTime(arriveTime);
            if (!remainTime.isEmpty() && !remainTime.equals(spec.indicatorText)) {
                spec.addText("B0", remainTime, 0xFF34C759, 0);
                spec.indicatorRightText = remainTime;
                spec.indicatorRightColor = 0xFF34C759;
            }
        }

        final String renderSig = "car|" + displayCarLine1 + "|" + line2 + "|" + remainSummary
                + "|" + sNavSession.lastProgress + "|" + redSec + "|" + spec.indicatorRightText
                + "|" + (turnImage.isEmpty() ? "" : turnImage.hashCode());

        // 驾车模式下 ExtCarGuideInfo 与 ExtCarTrafficInfo 双流并行，若距上次推卡不足 900ms 且
        // 非首卡/非转向变化/非偏航，则合并到下一拍单次推送，防止高频连发导致手表指示窗刷新堵塞。
        final boolean urgent = !sNavCardInjected
                || !BaiduTransitHook.SCENE_CAR.equals(sNavActiveScene)
                || !sNavSession.hasState
                || angle != sNavSession.lastAngle
                || offRoute;
        final long now = System.currentTimeMillis();
        final long elapsed = now - sLastCarPushMs;
        if (!fromCoalesce && !urgent && sLastCarPushMs > 0L && elapsed < CAR_PUSH_COALESCE_MS) {
            if (sCarCoalesceTask == null) {
                final long delay = Math.max(80L, CAR_PUSH_COALESCE_MS - elapsed);
                sCarCoalesceTask = new Runnable() {
                    @Override
                    public void run() {
                        sTransport.queueFocus(new Runnable() {
                            @Override
                            public void run() {
                                synchronized (LOCK) {
                                    sCarCoalesceTask = null;
                                    if (BaiduTransitHook.SCENE_CAR.equals(sNavActiveScene)
                                            && sNavSession.lastCarRoot != null) {
                                        handleCarBroadcast(cl, sNavSession.lastCarRoot, true);
                                    }
                                }
                            }
                        });
                    }
                };
                MAIN_HANDLER.postDelayed(sCarCoalesceTask, delay);
            }
            return;
        }
        cancelCarCoalesce();
        sLastCarPushMs = now;
        pushNavCard(cl, BaiduTransitHook.SCENE_CAR, line1,
                line2.isEmpty() ? remainSummary : line2, spec,
                angle, meters, offRoute, renderSig);
    }

    /**
     * 构造与手表原生一致的 2 段进度条导航卡片（{@code center:common} + {@code FluidExpandTemplate1}）：
     * 左上转向箭头 {@code D1}、右上双行（{@code B1} + {@code C1/C2}）、中间 2 段进度条 + 白轮廓
     * {@code D12} 出行图标、底部左右节点（剩余距离时间 + 目的地）。
     */
    private static FluidTemplateSpec build2NodeNavSpec(String sceneName, String mode,
                                                       String line1, String line2,
                                                       String remainSummary,
                                                       String distText, String turnSearchText,
                                                       byte[] arrowPng, byte[] appIcon,
                                                       int progress, int accentColor,
                                                       int redLightSeconds) {
        return build2NodeNavSpec(sceneName, mode, line1, line2, remainSummary,
                distText, turnSearchText, arrowPng, appIcon, progress, accentColor,
                redLightSeconds, "目的地");
    }

    private static FluidTemplateSpec build2NodeNavSpec(String sceneName, String mode,
                                                       String line1, String line2,
                                                       String remainSummary,
                                                       String distText, String turnSearchText,
                                                       byte[] arrowPng, byte[] appIcon,
                                                       int progress, int accentColor,
                                                       int redLightSeconds, String rightNodeLabel) {
        final FluidTemplateSpec spec = new FluidTemplateSpec(sceneName, "center:common");
        spec.addText("B1", line1, 0xFFFFFFFF, 0);
        if (!line2.isEmpty()) {
            spec.addText("C1", line2, 0xB3FFFFFF, 0);
            spec.addText("C2", line2, 0xB3FFFFFF, 0);
        }

        final String turnLabel = FluidTemplateRouter.turnLabel(turnSearchText);
        if (isNavArrivalText(line1) || isNavArrivalText(turnSearchText)) {
            spec.indicatorText = "已到达目的地";
        } else {
            spec.indicatorText = !distText.isEmpty() ? shortStr(distText, 8)
                    : (!turnLabel.isEmpty() ? turnLabel : shortStr(line1, 6));
        }
        if (!spec.indicatorText.isEmpty()) {
            spec.addText("B", spec.indicatorText, 0xFFFFFFFF, 0);
        }
        // 红灯倒计时：在手表桌面指示窗详细展开右侧（B0）附加醒目红色纯秒数（如 "6秒"）
        if (redLightSeconds > 0) {
            final String secStr = redLightSeconds + "秒";
            spec.addText("B0", secStr, 0xFFFF4D4F, 0);
            spec.indicatorRightText = secStr;
            spec.indicatorRightColor = 0xFFFF4D4F;
        }

        // 详细弧形视窗与简略视窗优先显示真实转向箭头，不前置应用 logo
        spec.suppressArcIcon = true;
        if (arrowPng != null) {
            spec.addImage("D1", arrowPng, false);
            spec.addImage("A", arrowPng, false);
            spec.addImage("A1", arrowPng, false);
        } else if (appIcon != null) {
            spec.addImage("D1", appIcon, false);
            spec.addImage("A1", appIcon, false);
        }

        // 手表端 Li6/f#v 严格判定：is2Node = (allSteps == 1)！
        // 只有 ALL_STEPS=1 时手表才会：
        //   1) 将转向箭头 D1 放在左侧、双行文字放在右侧；
        //   2) 绘制 2 节点单段进度条（起点 ○ ────── 终点 ○）；
        //   3) 用 percent (0~100) 实时驱动 D12 出行图标沿进度条滑动；
        //   4) 将 KEY_D13_NODES[0] 左对齐、[1] 右对齐。
        final int safePct = clampPercent(progress);
        final byte[] d12 = FluidTemplateRouter.drawNavModeIconPng(mode);
        final String safeRight = (rightNodeLabel != null && !rightNodeLabel.isEmpty())
                ? rightNodeLabel : "目的地";
        spec.process = new FluidTemplateSpec.ProcessSpec(
                1,
                1,
                safePct,
                0x33FFFFFF,
                accentColor,
                d12,
                new String[]{shortStr(remainSummary, 16), safeRight}
        );
        spec.setGradient(0xFF19222C, 0xFF0C1016);
        spec.legacyB1 = line1;
        spec.legacyC1 = !line2.isEmpty() ? line2 : remainSummary;
        spec.defaultC = line1;
        return spec;
    }

    // ==================================================================
    // 场景 4：巡航红绿灯（ExtCruiseTrafficLightInfo）
    // ==================================================================

    private static void handleCruiseBroadcast(ClassLoader cl, JSONObject root) {
        // 有主动导航（公交/步行/骑行/驾车）运行时不让巡航红绿灯抢卡
        if ((sBusCardInjected || (sNavCardInjected && !sNavActiveScene.isEmpty()
                && !BaiduTransitHook.SCENE_CRUISE.equals(sNavActiveScene)))
                && isActive()) {
            return;
        }

        final JSONArray lights = root.optJSONArray("lights");
        if (lights == null || lights.length() == 0) {
            sCruiseSession.reset();
            if (BaiduTransitHook.SCENE_CRUISE.equals(sNavActiveScene)) {
                removeNavCard(cl, "cruise empty lights");
            }
            return;
        }

        final String roadName = root.optString("roadName", "").trim();
        final StringBuilder titleSb = new StringBuilder();
        int primaryColor = -1;
        int primaryCountdown = -1;
        for (int i = 0; i < lights.length() && i < 2; i++) {
            final JSONObject item = lights.optJSONObject(i);
            if (item == null) {
                continue;
            }
            final int dir = item.optInt("direction", -1);
            final int color = item.optInt("color", -1);
            final int cd = item.optInt("countdownTime", -1);
            final String colorStr = trafficColorLabel(color);
            if (colorStr.isEmpty() && cd <= 0) {
                continue;
            }
            if (primaryColor < 0) {
                primaryColor = color;
                primaryCountdown = cd;
            }
            if (titleSb.length() > 0) {
                titleSb.append(" · ");
            }
            final String dirStr = trafficDirLabel(dir);
            if (!dirStr.isEmpty()) {
                titleSb.append(dirStr).append(' ');
            }
            titleSb.append(colorStr).append("灯");
            if (cd > 0) {
                titleSb.append(' ').append(cd).append("秒");
            }
        }
        if (titleSb.length() == 0) {
            return;
        }

        sNavLastActiveMs = System.currentTimeMillis();
        final String mainText = titleSb.toString();
        final String subText = !roadName.isEmpty() ? (roadName + " · 巡航红绿灯") : "巡航红绿灯";
        final String renderSig = "cruise|" + mainText + "|" + subText;
        final boolean sameSig = renderSig.equals(sCruiseSession.lastRenderSig)
                && BaiduTransitHook.SCENE_CRUISE.equals(sNavActiveScene);
        final long now = System.currentTimeMillis();
        if (sameSig && (now - sNavLastPushMs) < SEEDLING_KEEPALIVE_MS) {
            return;
        }

        final int badgeColor = trafficColorArgb(primaryColor);
        final String glyph = trafficColorLabel(primaryColor);
        final byte[] badgePng = FluidTemplateRouter.drawBadgePng(
                glyph.isEmpty() ? "灯" : glyph, badgeColor, 120);

        final FluidTemplateSpec spec = new FluidTemplateSpec("baidu-cruise", "center:compat");
        spec.addText("B1", mainText, 0xFFFFFFFF, 0);
        spec.addText("C2", subText, 0xCCFFFFFF, 0);
        spec.addText("C1", subText, 0xCCFFFFFF, 0);

        final String arc = (glyph.isEmpty() ? "灯" : glyph)
                + (primaryCountdown > 0 ? (primaryCountdown + "s") : "");
        spec.indicatorText = shortStr(arc, 6);
        spec.addText("B", spec.indicatorText, 0xFFFFFFFF, 0);

        spec.suppressArcIcon = true;
        if (badgePng != null) {
            spec.addImage("D1", badgePng, false);
            spec.addImage("A", badgePng, false);
            spec.addImage("A1", badgePng, false);
        }

        spec.setGradient(primaryColor == 1 ? 0xFF471212 : (primaryColor == 3 ? 0xFF083B22 : 0xFF473308),
                0xFF0A1014);
        spec.legacyB1 = mainText;
        spec.legacyC1 = subText;
        spec.defaultC = mainText;

        final boolean first = !sNavCardInjected || !BaiduTransitHook.SCENE_CRUISE.equals(sNavActiveScene);
        final int notifyLevel = (!sameSig && first && !sCruiseSession.vibrated) ? 1 : 0;
        if (sTransport.postBaiduGuide(sContext, NAV_CARD_ID,
                mainText, subText, spec, notifyLevel)) {
            sNavCardInjected = true;
            sNavActiveScene = BaiduTransitHook.SCENE_CRUISE;
            sCruiseSession.lastRenderSig = renderSig;
            sCruiseSession.vibrated = true;
            sNavLastPushMs = System.currentTimeMillis();
            if (!sameSig) {
                Log.i(TAG, "sent cruise");
            }
        }
    }

    // ==================================================================
    // 导航推卡 + 200/100/20m 新路段静默吸收震动状态机
    // ==================================================================

    private static void pushNavCard(ClassLoader cl, String scene,
                                    String title, String body,
                                    FluidTemplateSpec spec,
                                    int angle, int meters, boolean offRoute,
                                    String renderSig) {
        pushNavCard(cl, scene, title, body, spec, angle, meters, offRoute, renderSig, false);
    }

    private static void pushNavCard(ClassLoader cl, String scene,
                                    String title, String body,
                                    FluidTemplateSpec spec,
                                    int angle, int meters, boolean offRoute,
                                    String renderSig, boolean forceVibrate) {
        final boolean sameSig = renderSig.equals(sNavSession.lastRenderSig)
                && sNavCardInjected && scene.equals(sNavActiveScene);
        final long now = System.currentTimeMillis();
        if (sameSig && !forceVibrate && (now - sNavLastPushMs) < SEEDLING_KEEPALIVE_MS) {
            return;
        }
        final boolean first = !sNavCardInjected || !scene.equals(sNavActiveScene);
        if (BaiduTransitHook.SCENE_WALK.equals(scene)) {
            sLastWalkTitle = title;
            sLastWalkBody = body;
            sLastWalkSpec = spec;
            final boolean alertActive = sLastBusAlertMs > 0L
                    && (now - sLastBusAlertMs) < BUS_ALERT_DISPLAY_MS;
            if (sBusCardInjected && (first || !alertActive)) {
                suspendBusCardForWalk();
            }
        }
        final boolean shouldVibrate;
        if (forceVibrate) {
            shouldVibrate = true;
        } else if (sameSig) {
            shouldVibrate = false;
        } else {
            final int bucket = FluidTemplateRouter.navDistanceBucket(meters);
            shouldVibrate = evaluateNavVibration(first, angle, meters, bucket, offRoute);
        }
        final int notifyLevel = shouldVibrate ? 1 : 0;

        if (sTransport.postBaiduGuide(sContext, NAV_CARD_ID,
                title, body, spec, notifyLevel)) {
            sNavCardInjected = true;
            sNavActiveScene = scene;
            sNavSession.lastRenderSig = renderSig;
            sNavLastPushMs = System.currentTimeMillis();
            cancelDeliveryRetry();
            if (!sameSig) {
                Log.i(TAG, "sent scene=" + spec.sceneName + " vibrate=" + shouldVibrate);
            }
        } else {
            scheduleDeliveryRetry();
        }
    }

    private static boolean evaluateNavVibration(boolean first, int angle, int meters,
                                                int bucket, boolean offRoute) {
        if (first || !sNavSession.hasState) {
            sNavSession.hasState = true;
            sNavSession.lastAngle = angle;
            sNavSession.lastMeters = meters;
            sNavSession.lastBucket = bucket;
            sNavSession.lastOffRoute = offRoute;
            return first || offRoute;
        }
        final boolean enteredOffRoute = offRoute && !sNavSession.lastOffRoute;
        sNavSession.lastOffRoute = offRoute;
        if (enteredOffRoute) {
            sNavSession.lastAngle = angle;
            if (meters >= 0) {
                sNavSession.lastMeters = meters;
            }
            sNavSession.lastBucket = bucket;
            return true;
        }

        final boolean angleChanged = angle != sNavSession.lastAngle;
        final boolean distanceJumpedUp = meters >= 0
                && sNavSession.lastMeters >= 0
                && meters > sNavSession.lastMeters + 30;
        if (angleChanged || distanceJumpedUp) {
            // 新路段静默吸收起始档位
            sNavSession.lastAngle = angle;
            if (meters >= 0) {
                sNavSession.lastMeters = meters;
            }
            sNavSession.lastBucket = bucket;
            return false;
        }
        if (meters >= 0) {
            sNavSession.lastMeters = meters;
        }
        if (bucket > sNavSession.lastBucket) {
            sNavSession.lastBucket = bucket;
            return true;
        }
        return false;
    }

    // ==================================================================
    // 公交 / 地铁解析与推卡（修复“一直显示到站”与步行衔接段误判）
    // ==================================================================

    private static void parseOverview(JSONObject root, TransitSession session) {
        final JSONObject overview = root.optJSONObject("overviewInfo");
        if (overview == null) {
            return;
        }
        final JSONObject route = overview.optJSONObject("route");
        if (route == null) {
            return;
        }
        final JSONArray stepsArr = route.optJSONArray("steps");
        if (stepsArr == null) {
            return;
        }
        session.steps.clear();
        for (int i = 0; i < stepsArr.length(); i++) {
            final Object item = stepsArr.opt(i);
            if (item instanceof JSONObject) {
                addStepIfVehicle((JSONObject) item, session.steps);
            } else if (item instanceof JSONArray) {
                // 保持 steps 索引与 extBindDataInfo.step_index 严格 1:1 对齐：
                // 同一步骤的多个备选车次（JSONArray）只取首选车次，避免后续换乘段 step_index 全部错位。
                final JSONArray sub = (JSONArray) item;
                JSONObject chosen = null;
                for (int j = 0; j < sub.length(); j++) {
                    final JSONObject obj = sub.optJSONObject(j);
                    if (obj != null) {
                        if (chosen == null) {
                            chosen = obj;
                        }
                        if (obj.optJSONObject("vehicle") != null) {
                            chosen = obj;
                            break;
                        }
                    }
                }
                if (chosen != null) {
                    addStepIfVehicle(chosen, session.steps);
                } else {
                    session.steps.add(new StepInfo());
                }
            } else {
                session.steps.add(new StepInfo());
            }
        }
    }

    private static void parseTransferWalkBike(JSONObject root, TransitSession session) {
        final JSONObject tw = root.optJSONObject("transferWalkBikeInfo");
        if (tw == null) {
            return;
        }
        session.transferGuideInfo = tw.optString("guideInfo", "").trim();
        session.transferDisInfo = tw.optString("disInfo", "").trim();
        session.transferNextDisInfo = tw.optString("nextDisInfo", "").trim();
        session.transferTimeInfo = tw.optString("timeInfo", "").trim();
        session.transferIconBase64 = tw.optString("icon", "").trim();
        session.transferBwalkFlag = tw.optInt("bwalkFlag", 0);
    }

    private static void addStepIfVehicle(JSONObject stepObj, List<StepInfo> out) {
        final StepInfo info = new StepInfo();
        info.stepType = stepObj.optInt("type", -1);
        info.durationSec = parseDurationSeconds(stepObj.opt("duration"));
        int distMeters = stepObj.has("distance") ? stepObj.optInt("distance", -1) : -1;
        if (distMeters < 0) {
            distMeters = parseDistanceMeters(stepObj.optString("distance", ""));
        }
        info.distanceMeters = distMeters;
        final JSONObject vehicle = stepObj.optJSONObject("vehicle");
        if (vehicle != null) {
            info.lineName = vehicle.optString("name", "").trim();
            info.direction = firstNonEmpty(
                    vehicle.optString("direct_text", ""),
                    stepObj.optString("direct_text", ""));
            info.startName = vehicle.optString("start_name", "").trim();
            info.endName = vehicle.optString("end_name", "").trim();
            info.stopNum = vehicle.optInt("stop_num", -1);
            if (info.durationSec <= 0) {
                info.durationSec = parseDurationSeconds(vehicle.opt("duration"));
            }
            info.lineColor = parseLineColor(vehicle.optString("line_color", ""));
            final int vType = vehicle.optInt("type", -1);
            info.isSubway = vType == 1 || isRailLineName(info.lineName);
            final JSONObject startInfo = stepObj.optJSONObject("start_info");
            info.entrancePort = firstNonEmpty(
                    extractPortName(vehicle, "entrance_port"),
                    extractPortName(stepObj, "entrance_port"),
                    extractPortName(stepObj, "start_port_name"),
                    extractPortName(stepObj, "get_on_entrance"),
                    extractPortName(vehicle, "start_port_name"),
                    extractPortName(vehicle, "get_on_entrance"),
                    startInfo != null ? startInfo.optString("in_name", "") : "",
                    startInfo != null ? startInfo.optString("port_name", "") : ""
            );
            final JSONObject endInfo = stepObj.optJSONObject("end_info");
            info.exitPort = firstNonEmpty(
                    extractPortName(vehicle, "exit_port"),
                    extractPortName(stepObj, "exit_port"),
                    extractPortName(stepObj, "end_port_name"),
                    extractPortName(stepObj, "get_off_entrance"),
                    extractPortName(vehicle, "end_port_name"),
                    extractPortName(vehicle, "get_off_entrance"),
                    endInfo != null ? endInfo.optString("out_name", "") : "",
                    endInfo != null ? endInfo.optString("port_name", "") : ""
            );
        }
        out.add(info);
    }

    private static void parseBindData(JSONObject root, TransitSession session) {
        final JSONObject bind = root.optJSONObject("extBindDataInfo");
        if (bind == null) {
            return;
        }
        final int idx = bind.optInt("step_index", -1);
        if (idx >= 0) {
            if (idx != session.stepIndex) {
                session.stepIndex = idx;
                session.remainStations = -1;
                session.maxRemainInStep = -1;
                session.curStation = "";
                session.nextStation = "";
                session.bindStatus = "";
                session.remainDis = "";
                session.stepRemainSec = -1;
                session.stepArriveClock = "";
                session.isTransferStation = false;
                session.stationIndexInStep = -1;
                session.isNearStation = false;
                session.isUnderground = false;
                session.hasPassedForBsdl = -1;
                session.hasPassedConfirmed = false;
                session.stepRemainDisMeters = -1;
                session.boardedConfirmed = false;
                session.boardingCandidateSinceMs = 0L;
                session.boardingCandidateLastMs = 0L;
                session.isSubway = false;
                session.entrancePort = "";
                session.exitPort = "";
                session.waitingTransfer = false;
                session.lastVibFp = 0;
            }
        }
        session.stepType = bind.optInt("step_type", session.stepType);
        session.isStartPoint = bind.optBoolean("is_start_point", false);
        session.isEndPoint = bind.optBoolean("is_end_point", false);
        session.isFinalStep = bind.optBoolean("is_final_step", false);
        session.startPointName = bind.optString("start_point_name", "").trim();
        session.endPointName = bind.optString("end_point_name", "").trim();
        session.totalDis = bind.optString("distance", "").trim();
        session.totalDur = bind.optString("duration", "").trim();

        for (String secKey : new String[]{
                "remain_time_in_step", "step_remain_time", "remain_dur_in_step", "step_duration"}) {
            final int sec = parseDurationSeconds(bind.opt(secKey));
            if (sec > 0) {
                session.stepRemainSec = sec;
                break;
            }
        }
        for (String arrKey : new String[]{"step_arrive_time", "arrive_time_in_step", "arrive_time"}) {
            final String clk = extractClockTime(bind.optString(arrKey, ""));
            if (!clk.isEmpty()) {
                session.stepArriveClock = clk;
                break;
            }
        }

        if (bind.has("remain_station_num")) {
            final int rem = bind.optInt("remain_station_num", -1);
            session.remainStations = rem;
            if (rem > session.maxRemainInStep) {
                session.maxRemainInStep = rem;
            }
        }
        if (bind.has("is_near_station")) {
            session.isNearStation = bind.optBoolean("is_near_station", false);
        } else if (bind.has("isNearStation")) {
            session.isNearStation = bind.optBoolean("isNearStation", false);
        }
        if (bind.has("has_passed_for_bsdl")) {
            session.hasPassedForBsdl = bind.optBoolean("has_passed_for_bsdl", false) ? 1 : 0;
        }
        if (bind.has("has_passed_confirmed")) {
            session.hasPassedConfirmed = bind.optBoolean("has_passed_confirmed", false);
        } else if (session.hasPassedForBsdl == 0) {
            session.hasPassedConfirmed = false;
        }
        final String dis = bind.optString("remain_dis_in_step", "").trim();
        if (!dis.isEmpty()) {
            session.remainDis = dis;
        }
        final String startPort = extractPortName(bind, "start_port_name");
        if (!startPort.isEmpty()) {
            session.entrancePort = startPort;
        }
        final String endPort = extractPortName(bind, "end_port_name");
        if (!endPort.isEmpty()) {
            session.exitPort = endPort;
        }
        final JSONObject st = bind.optJSONObject("station_info");
        if (st != null) {
            for (String secKey : new String[]{"remainTime", "remain_time"}) {
                final int sec = parseDurationSeconds(st.opt(secKey));
                if (sec > 0) {
                    session.stepRemainSec = sec;
                    break;
                }
            }
            for (String arrKey : new String[]{"arriveTime", "arrive_time", "etaTime"}) {
                final String clk = extractClockTime(st.optString(arrKey, ""));
                if (!clk.isEmpty()) {
                    session.stepArriveClock = clk;
                    break;
                }
            }
            String cur = st.optString("currentStationName", "").trim();
            if (cur.isEmpty()) {
                cur = st.optString("name", "").trim();
            }
            if (!cur.isEmpty()) {
                session.curStation = cur;
            }
            final String next = st.optString("nextStationName", "").trim();
            if (!next.isEmpty()) {
                session.nextStation = next;
            }
            session.bindStatus = st.optString("bindStatus", "").trim();
            if (st.has("isSubway")) {
                session.isSubway = st.optBoolean("isSubway", session.isSubway);
            }
            if (st.has("isUnderground")) {
                session.isUnderground = st.optBoolean("isUnderground", session.isUnderground);
            }
            if (st.has("isTransferStation")) {
                session.isTransferStation = st.optBoolean("isTransferStation", session.isTransferStation);
            }
            if (st.has("stationIndexInStep")) {
                session.stationIndexInStep = st.optInt("stationIndexInStep", session.stationIndexInStep);
            }
            if (st.has("remainDisInStep")) {
                final int remMeters = st.optInt("remainDisInStep", -1);
                if (remMeters > 0) {
                    session.stepRemainDisMeters = remMeters;
                    if (session.remainDis.isEmpty()) {
                        if (remMeters >= 1000) {
                            session.remainDis = String.format(Locale.US, "%.1f公里", remMeters / 1000.0);
                        } else {
                            session.remainDis = remMeters + "米";
                        }
                    }
                }
            }
            final String ep = st.optString("entrancePort", "").trim();
            if (!ep.isEmpty()) {
                session.entrancePort = ep;
            }
            final String xp = st.optString("exitPort", "").trim();
            if (!xp.isEmpty()) {
                session.exitPort = xp;
            }
        }
    }

    private static void parseRealtime(JSONObject root, TransitSession session) {
        final JSONArray oemList = root.optJSONArray("oemRealtimeList");
        final boolean isOem = oemList != null && oemList.length() > 0;
        final JSONArray list = isOem ? oemList : root.optJSONArray("extRealtimeInfoList");
        if (list == null || list.length() == 0) {
            return;
        }
        final StepInfo cur = session.currentStep();
        final int targetStepIdx;
        if (session.stepIndex >= 0) {
            if (cur != null && !cur.lineName.isEmpty()
                    && !session.inTransfer && !session.waitingTransfer) {
                targetStepIdx = session.stepIndex;
            } else {
                targetStepIdx = session.nextTransitStepIndex();
            }
        } else {
            targetStepIdx = -1;
        }
        final StepInfo targetStep = (targetStepIdx >= 0 && targetStepIdx < session.steps.size())
                ? session.steps.get(targetStepIdx) : null;
        final JSONObject item = pickBestRealtimeItem(list, targetStepIdx, targetStep);
        if (item == null) {
            return;
        }
        final String candLine = firstNonEmpty(
                item.optString("line_name", ""),
                item.optString("lineName", ""));
        final String candDir = firstNonEmpty(
                item.optString("lineDirection", ""),
                item.optString("line_direction", ""),
                item.optString("direct_text", ""));
        final boolean hasFreshOem = (System.currentTimeMillis() - session.rtOemUpdatedMs) < 15000L;
        final boolean sameOemTarget = (session.rtStepIndex >= 0 && targetStepIdx >= 0
                && session.rtStepIndex == targetStepIdx)
                || sameLineName(session.rtLineName, candLine);
        if (!isOem && hasFreshOem && sameOemTarget
                && (session.rtRemainStations >= 0 || session.rtRemainSec > 0)) {
            final boolean lineSwitched = !candLine.isEmpty()
                    && !sameLineName(session.rtLineName, candLine);
            if (!candLine.isEmpty()) {
                session.rtLineName = candLine;
            }
            if (!candDir.isEmpty()) {
                session.rtDirection = candDir;
            }
            if (lineSwitched) {
                session.rtRemainStations = -1;
                session.rtRemainSec = -1;
                session.rtArrivalStatus = 0;
            }
            final String rtTextOnly = firstNonEmpty(
                    item.optString("realtimeText", ""),
                    item.optString("etw_text", ""));
            if (!rtTextOnly.isEmpty()) {
                session.rtRealtimeText = rtTextOnly;
                if (isHeadwayOrStatusText(rtTextOnly)) {
                    session.rtRemainSec = -1;
                    session.rtRemainStations = -1;
                    session.rtArrivalStatus = 0;
                } else if (isArrivedVehicleText(rtTextOnly)) {
                    session.rtArrivalStatus = 2;
                    session.rtRemainStations = 0;
                    session.rtRemainSec = 0;
                } else if (isArrivingSoonText(rtTextOnly)) {
                    session.rtArrivalStatus = 1;
                    session.rtRemainStations = 0;
                } else {
                    final int parsedStops = parseRemainStopsFromText(rtTextOnly);
                    if (parsedStops >= 0) {
                        session.rtRemainStations = parsedStops;
                    }
                    final int parsedSec = parseDurationSeconds(rtTextOnly);
                    if (parsedSec > 0) {
                        session.rtRemainSec = parsedSec;
                    }
                    if (session.rtRemainStations >= 2 || session.rtRemainSec > 90) {
                        session.rtArrivalStatus = 0;
                    }
                }
            }
            return;
        }

        session.clearRealtime();
        session.rtDirection = candDir;
        if (isOem) {
            session.rtOemUpdatedMs = System.currentTimeMillis();
        }
        final boolean hasVehicle = !isOem || item.optBoolean("has_vehicle", true);
        final String rawType = firstNonEmpty(
                item.optString("type", ""),
                item.optString("vehicleType", ""));
        final String line = candLine;
        session.rtLineName = line;
        session.rtIsSubway = "SUBWAY".equalsIgnoreCase(rawType) || isRailLineName(line);
        session.rtStationName = firstNonEmpty(
                item.optString("station_name", ""),
                item.optString("stationName", ""));
        final int stepIdx = item.optInt("step_index", -1);
        session.rtStepIndex = stepIdx >= 0 ? stepIdx : targetStepIdx;
        session.rtEtwText = firstNonEmpty(
                item.optString("etw_text", ""),
                item.optString("etwText", ""));
        final String remTimeRaw = item.optString("remain_time", "").trim();
        session.rtArriveClock = extractClockTime(firstNonEmpty(
                item.optString("arrive_time", ""),
                item.optString("arriveTime", "")));
        final int rawArrivalStatus = item.optInt("arrival_status", 0);
        session.rtArriveSchedule = item.optString("arrive_schedule", "").trim();
        session.rtHeadway = item.optString("headway", "").trim();
        session.rtRealtimeText = firstNonEmpty(
                item.optString("realtimeText", ""),
                item.optString("realtime_text", ""));
        final boolean headwayOrStatus = isHeadwayOrStatusText(session.rtRealtimeText)
                || isHeadwayOrStatusText(session.rtEtwText);
        if (headwayOrStatus) {
            session.rtRemainSec = -1;
            session.rtRemainStations = -1;
            session.rtArrivalStatus = 0;
        } else {
            final boolean textArrived = isArrivedVehicleText(remTimeRaw)
                    || isArrivedVehicleText(session.rtRealtimeText)
                    || isArrivedVehicleText(session.rtEtwText);
            final boolean textArrivingSoon = !textArrived && (isArrivingSoonText(remTimeRaw)
                    || isArrivingSoonText(session.rtRealtimeText)
                    || isArrivingSoonText(session.rtEtwText));
            if (rawArrivalStatus == 2 || textArrived) {
                session.rtArrivalStatus = 2;
            } else if (rawArrivalStatus == 1 || textArrivingSoon) {
                session.rtArrivalStatus = 1;
            } else {
                session.rtArrivalStatus = 0;
            }
            if (hasVehicle && !isHeadwayOrStatusText(remTimeRaw)) {
                int rtSec = parseDurationSeconds(item.opt("remain_time"));
                if (rtSec <= 0 && !isHeadwayOrStatusText(session.rtEtwText)) {
                    rtSec = item.optInt("etw_time", -1);
                }
                if (rtSec > 0) {
                    session.rtRemainSec = rtSec;
                }
            }
            if (hasVehicle && session.rtRemainSec <= 0 && !session.rtRealtimeText.isEmpty()) {
                final int parsedSec = parseDurationSeconds(session.rtRealtimeText);
                if (parsedSec > 0) {
                    session.rtRemainSec = parsedSec;
                }
            }
            if (session.rtArrivalStatus >= 1) {
                session.rtRemainStations = 0;
                if (session.rtArrivalStatus == 2) {
                    session.rtRemainSec = 0;
                }
            } else {
                if (hasVehicle && item.has("remain_station_num")) {
                    final int rawStops = item.optInt("remain_station_num", -1);
                    session.rtRemainStations = rawStops >= 0 ? (isOem ? (rawStops + 1) : rawStops) : -1;
                }
                if (hasVehicle && session.rtRemainStations < 0) {
                    final int parsedStops = parseRemainStopsFromText(
                            !session.rtRealtimeText.isEmpty() ? session.rtRealtimeText : session.rtEtwText);
                    if (parsedStops >= 0) {
                        session.rtRemainStations = parsedStops;
                    }
                }
                if (session.rtRemainStations >= 2 || session.rtRemainSec > 90) {
                    session.rtArrivalStatus = 0;
                }
            }
        }
        if (session.rtArriveClock.isEmpty() && !session.rtRealtimeText.isEmpty()) {
            session.rtArriveClock = extractClockTime(session.rtRealtimeText);
        }
        if (isOem && !hasVehicle && session.rtRealtimeText.isEmpty() && session.rtEtwText.isEmpty()) {
            session.rtRealtimeText = "等待首站发车";
        }
        Log.i(TAG, "[BAIDU_RT] oem=" + isOem + " line=" + session.rtLineName
                + " stops=" + session.rtRemainStations + " sec=" + session.rtRemainSec
                + " status=" + session.rtArrivalStatus + " step=" + session.rtStepIndex
                + " rtText=" + session.rtRealtimeText);
    }

    private static boolean isArrivedVehicleText(String text) {
        if (text == null) {
            return false;
        }
        final String t = text.trim();
        if (t.isEmpty()) {
            return false;
        }
        return t.contains("已到站") || t.contains("已进站") || t.contains("已到达")
                || "到站".equals(t) || "进站".equals(t);
    }

    private static boolean isArrivingSoonText(String text) {
        if (text == null) {
            return false;
        }
        final String t = text.trim();
        if (t.isEmpty()) {
            return false;
        }
        return isArrivedVehicleText(t)
                || t.contains("即将到站") || t.contains("即将进站") || t.contains("即将到达")
                || "即将".equals(t)
                || "0分钟".equals(t) || "0分".equals(t)
                || t.contains("小于1分钟") || t.contains("不足1分钟");
    }

    private static boolean isHeadwayOrStatusText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.contains("等待")
                || text.contains("发车")
                || text.contains("一趟")
                || text.contains("一班")
                || text.contains("间隔")
                || text.contains("信号中断")
                || text.contains("停运")
                || text.contains("暂未");
    }

    private static int parseRemainStopsFromText(String text) {
        if (text == null || text.isEmpty()) {
            return -1;
        }
        final Matcher m = STOPS_PATTERN.matcher(text);
        if (!m.find()) {
            return -1;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static JSONObject pickBestRealtimeItem(JSONArray list, int targetStepIdx, StepInfo targetStep) {
        boolean hasAnyStepIndex = false;
        for (int i = 0; i < list.length(); i++) {
            final JSONObject cand = list.optJSONObject(i);
            if (cand != null && cand.optInt("step_index", -1) >= 0) {
                hasAnyStepIndex = true;
                break;
            }
        }
        final boolean targetIsSubway = targetStep != null && targetStep.isSubway;
        JSONObject bestMatched = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < list.length(); i++) {
            final JSONObject cand = list.optJSONObject(i);
            if (cand == null) continue;
            final int candStep = cand.optInt("step_index", -1);
            final String candLine = firstNonEmpty(
                    cand.optString("line_name", ""),
                    cand.optString("lineName", ""));
            final boolean stepMatch = targetStepIdx >= 0 && candStep == targetStepIdx;
            final boolean lineMatch = targetStep != null && !targetStep.lineName.isEmpty()
                    && sameLineName(candLine, targetStep.lineName);
            if (hasAnyStepIndex) {
                if (targetStepIdx >= 0 && candStep >= 0 && candStep != targetStepIdx) continue;
                if (targetIsSubway && !stepMatch && !lineMatch) continue;
            } else {
                if (targetIsSubway && !lineMatch) continue;
            }
            final boolean candHasVehicle = cand.optBoolean("has_vehicle", true);
            final int candArrivalStatus = cand.optInt("arrival_status", 0);
            final String candRemTime = cand.optString("remain_time", "").trim();
            final String candRtText = firstNonEmpty(
                    cand.optString("realtimeText", ""),
                    cand.optString("etw_text", ""));
            final boolean headwayOrStatus = isHeadwayOrStatusText(candRemTime)
                    || isHeadwayOrStatusText(candRtText);
            final boolean candArrived = !headwayOrStatus && (candArrivalStatus == 2
                    || isArrivedVehicleText(candRtText)
                    || isArrivedVehicleText(candRemTime));
            final boolean candArrivingSoon = !headwayOrStatus && !candArrived && (candArrivalStatus == 1
                    || isArrivingSoonText(candRtText)
                    || isArrivingSoonText(candRemTime));
            int score = 0;
            if (candHasVehicle && !headwayOrStatus) {
                score += 200000;
            }
            if (candArrived) {
                score += 100000;
            } else if (candArrivingSoon) {
                score += 80000;
            } else if (!headwayOrStatus) {
                int etaSec = parseDurationSeconds(cand.opt("remain_time"));
                if (etaSec <= 0) {
                    etaSec = cand.optInt("etw_time", -1);
                }
                if (etaSec <= 0 && !candRtText.isEmpty()) {
                    etaSec = parseDurationSeconds(candRtText);
                }
                if (etaSec > 0) {
                    score += 60000 - Math.min(59999, etaSec);
                } else if (!candRemTime.isEmpty() || !candRtText.isEmpty()) {
                    score += 50;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                bestMatched = cand;
            }
        }
        return bestMatched != null ? bestMatched : list.optJSONObject(0);
    }

    private static void parseEta(JSONObject root, TransitSession session) {
        final JSONObject eta = root.optJSONObject("extEtaInfo");
        if (eta == null) {
            return;
        }
        final String stepCur = eta.optString("remainTimeInCurStep", "").trim();
        if (!stepCur.isEmpty()) {
            final int stepSec = parseDurationSeconds(stepCur);
            if (stepSec > 0) {
                session.stepRemainSec = stepSec;
            }
            final String stepClk = extractClockTime(stepCur);
            if (!stepClk.isEmpty()) {
                session.stepArriveClock = stepClk;
            }
        }
        for (String arrKey : new String[]{"step_arrive_time", "arrive_time_in_step"}) {
            final String clk = extractClockTime(eta.optString(arrKey, ""));
            if (!clk.isEmpty()) {
                session.stepArriveClock = clk;
                break;
            }
        }
        for (String secKey : new String[]{"remain_time_in_step", "step_remain_time"}) {
            final int sec = parseDurationSeconds(eta.opt(secKey));
            if (sec > 0) {
                session.stepRemainSec = sec;
                break;
            }
        }
        final String totalDuration = eta.optString("totalDuration", "").trim();
        final String estimatedArrivalTime = eta.optString("estimatedArrivalTime", "").trim();
        final String legacyText = eta.optString("eta_text",
                eta.optString("text", "")).trim();
        int remainSec = parseDurationSeconds(totalDuration);
        if (remainSec <= 0) {
            remainSec = parseDurationSeconds(eta.opt("remain_time"));
        }
        if (remainSec <= 0 && !legacyText.isEmpty()) {
            remainSec = parseDurationSeconds(legacyText);
        }
        if (remainSec > 0) {
            session.etaRemainSec = remainSec;
        }
        final String chosenText = !estimatedArrivalTime.isEmpty()
                ? estimatedArrivalTime
                : (!totalDuration.isEmpty() ? totalDuration : legacyText);
        if (!chosenText.isEmpty()) {
            session.etaText = chosenText;
            return;
        }
        if (remainSec > 0) {
            final int mins = Math.max(1, (remainSec + 30) / 60);
            session.etaText = "预计" + mins + "分钟";
        }
    }

    private static void pushTransitCard(ClassLoader cl, TransitSession s, boolean isTransferEvent) {
        final StepInfo curStep = s.currentStep();
        final StepInfo nextStep = s.nextTransitStep();
        final boolean isTransitStep = curStep != null && !curStep.lineName.isEmpty();

        // 若当前处于公交行程的步行衔接段（如步行去上车站 / 下车后步行去目的地）：
        // 绝不能因 remain_station_num == 0 误判为“公交已到站”！
        if (!isTransferEvent && !isTransitStep && !s.steps.isEmpty()) {
            pushTransitWalkStepCard(cl, s, nextStep);
            return;
        }
        // 站牌/站台候车保护：改用百度原生「正在车上」信号（hasPassedForBSDL，
        // 缺失时地面公交回退 bindStatus == NEXT/NEAR），配合 3 秒防抖。
        if (!isTransferEvent && isTransitStep && isWaitingAtBusBoardingStop(s)) {
            pushTransitWalkStepCard(cl, s, curStep, false, false, true);
            return;
        }

        final StepInfo effectiveStep = isTransitStep ? curStep : s.firstTransitStep();
        final boolean isSubway = s.isSubway || (effectiveStep != null && effectiveStep.isSubway);
        final int fallbackLineColor = isSubway ? 0xFF18C964 : 0xFF009DFF;
        final int lineColor = (effectiveStep != null && effectiveStep.lineColor != 0)
                ? effectiveStep.lineColor : fallbackLineColor;
        final String lineName = (effectiveStep != null && !effectiveStep.lineName.isEmpty())
                ? effectiveStep.lineName : (isSubway ? "地铁" : "公交");
        final String startName = (effectiveStep != null && !effectiveStep.startName.isEmpty())
                ? effectiveStep.startName : s.startPointName;
        final String endName = (effectiveStep != null && !effectiveStep.endName.isEmpty())
                ? effectiveStep.endName
                : (!s.endPointName.isEmpty() ? s.endPointName : (nextStep != null ? "换乘站" : "下车站"));
        final boolean hasTransfer = nextStep != null || (s.steps.isEmpty() && s.isTransferStation);
        final String effectiveExitPort = firstNonEmpty(
                effectiveStep != null ? effectiveStep.exitPort : "",
                s.exitPort);
        final String subwayExitLabel = isSubway ? formatExitPort(effectiveExitPort) : "";
        final boolean isSameStationTransfer = hasTransfer
                && computeSameStationTransfer(s, effectiveStep, nextStep, endName, subwayExitLabel);

        final byte[] appIcon = appIcon();
        final byte[] icon = appIcon != null
                ? appIcon : FluidTemplateRouter.drawBadgePng(isSubway ? "铁" : "公", lineColor, 120);

        // 严格判定是否真正到达本段下车站：
        //   bindStatus == ARRIVE_STATION 仅表示“车辆当前停靠在某站”（含起点站与任意途经站），
        //   绝不能单独据此判为到站下车！必须满足：
        //   1) remainStations <= 0（不能 > 0），且不在起点上车站；
        //   2) is_end_point == true，或当前站名匹配下车站名，或已从 >0 站倒数到 0 站。
        final boolean atDestStation = sameStationName(s.curStation, endName);
        final boolean atStartStation = !atDestStation && sameStationName(s.curStation, startName);
        final boolean isArrived = !isTransferEvent
                && !s.isStartPoint
                && !atStartStation
                && s.remainStations <= 0
                && (s.isEndPoint
                || atDestStation
                || (s.remainStations == 0 && s.maxRemainInStep > 0));

        final FluidTemplateSpec spec;
        final String title;
        final String body;
        final int vibFp;

        if (isTransferEvent) {
            final String nextLine = nextStep != null ? nextStep.lineName : "";
            final String transferMode = s.transferBwalkFlag != 0 ? "bike" : "walk";
            // 若 type=9 附带了 transferWalkBikeInfo（换乘步行/骑行实时转向引导），直接走 2 节点换乘引导卡
            if (!s.transferGuideInfo.isEmpty() || !s.transferNextDisInfo.isEmpty()) {
                final String[] lines = splitNavTwoLines(s.transferNextDisInfo, s.transferGuideInfo);
                final String line1 = !lines[0].isEmpty() ? lines[0]
                        : (!nextLine.isEmpty() ? ("换乘 " + nextLine) : "步行换乘");
                final String line2 = !nextLine.isEmpty()
                        ? ("换乘 " + nextLine + (!s.entrancePort.isEmpty() ? (" · " + s.entrancePort) : ""))
                        : (!lines[1].isEmpty() ? lines[1] : "前往换乘站");
                final String remainSummary = buildRemainSummary(
                        !s.transferDisInfo.isEmpty() ? s.transferDisInfo : s.remainDis,
                        !s.transferTimeInfo.isEmpty() ? s.transferTimeInfo : s.etaText,
                        !nextLine.isEmpty() ? ("换乘 " + nextLine) : "步行换乘");
                final String distInd = !s.transferNextDisInfo.isEmpty()
                        ? s.transferNextDisInfo
                        : (!s.transferDisInfo.isEmpty() ? s.transferDisInfo : "换乘中");
                final byte[] arrowPng = decodeOrFallbackArrow(
                        s.transferIconBase64, s.transferGuideInfo + " " + s.transferNextDisInfo);
                final FluidTemplateSpec walkSpec = build2NodeNavSpec(
                        "transit-transfer-walk",
                        transferMode,
                        line1,
                        line2,
                        remainSummary,
                        distInd,
                        s.transferGuideInfo + " " + s.transferNextDisInfo,
                        arrowPng,
                        appIcon,
                        0,
                        0xFFFF9800,
                        0
                );
                final String etaShort = compactEtaLabel(
                        !s.transferTimeInfo.isEmpty() ? s.transferTimeInfo : s.etaText);
                if (!etaShort.isEmpty() && !etaShort.equals(walkSpec.indicatorText)) {
                    walkSpec.addText("B0", etaShort, 0xFFFFD166, 0);
                    walkSpec.indicatorRightText = etaShort;
                    walkSpec.indicatorRightColor = 0xFFFFD166;
                }
                injectBusIfChanged(cl, s, line1, line2, walkSpec, 8300 + Math.max(0, s.stepIndex));
                return;
            }
            if (nextStep != null) {
                s.waitingTransfer = true;
                pushTransitWalkStepCard(cl, s, nextStep, true, isSameStationTransfer);
                return;
            }

            spec = new FluidTemplateSpec("transit-arrive", "center:public-transit-arrive");
            final String statusText = nextLine.isEmpty() ? "请准备换乘" : ("换乘 " + nextLine);
            final String mainTitle = !s.curStation.isEmpty() ? s.curStation : endName;
            title = mainTitle + " " + statusText;
            final String exitDisp = !subwayExitLabel.isEmpty() ? subwayExitLabel : effectiveExitPort;
            body = !s.entrancePort.isEmpty() ? ("进站口 " + s.entrancePort)
                    : (!exitDisp.isEmpty() ? ("出站口 " + exitDisp) : statusText);

            spec.addSpanText("B1", mainTitle + " 换乘", Arrays.asList(
                    new FluidTemplateSpec.SpanItem(" 换乘 ", 0xFFFFFFFF, 0xFFFF9800),
                    new FluidTemplateSpec.SpanItem(" " + mainTitle, 0xFFFFFFFF, 0)
            ));
            spec.addText("C2", statusText, 0xFFFFD166, 0);
            spec.addText("C1", body, 0xCCFFFFFF, 0);
            spec.indicatorText = "请换乘";
            spec.addText("B", spec.indicatorText, 0xFFFFD166, 0);
            final String transferRight = compactEtaLabel(!s.etaText.isEmpty() ? s.etaText : s.totalDur);
            if (!transferRight.isEmpty()) {
                spec.addText("B0", transferRight, 0xFF66E0A3, 0);
                spec.indicatorRightText = transferRight;
                spec.indicatorRightColor = 0xFF66E0A3;
            } else if (!mainTitle.isEmpty()) {
                final String stRight = shortStr(mainTitle, 6);
                spec.addText("B0", stRight, 0xFFFFFFFF, 0);
                spec.indicatorRightText = stRight;
                spec.indicatorRightColor = 0xFFFFFFFF;
            }
            spec.addImage("D1", icon, false);
            spec.addImage("A1", icon, false);
            spec.setGradient(0xFF472B08, 0xFF1A1105);
            spec.legacyB1 = title;
            spec.legacyC1 = body;
            spec.defaultC = title;
            vibFp = 8300 + Math.max(0, s.stepIndex);
        } else if (isArrived) {
            if (hasTransfer && nextStep != null) {
                s.waitingTransfer = true;
                pushTransitWalkStepCard(cl, s, nextStep, true, isSameStationTransfer);
                return;
            }
            spec = new FluidTemplateSpec("transit-arrive", "center:public-transit-arrive");
            final String mainTitle = !s.curStation.isEmpty() ? s.curStation : endName;
            final String nextLine = nextStep != null ? nextStep.lineName : "";
            final String statusText;
            final String exitSuffix = !subwayExitLabel.isEmpty() && !isSameStationTransfer
                    ? (" · 出口 " + subwayExitLabel)
                    : (!effectiveExitPort.isEmpty() ? (" · " + effectiveExitPort) : "");
            if (hasTransfer && !nextLine.isEmpty()) {
                statusText = "下车换乘 " + nextLine + exitSuffix;
            } else if (hasTransfer) {
                statusText = !exitSuffix.isEmpty() ? ("已到换乘站" + exitSuffix) : "已到换乘站 · 请下车换乘";
            } else {
                statusText = !exitSuffix.isEmpty() ? ("已到站" + exitSuffix) : "已到站 · 请下车";
            }
            title = (hasTransfer ? "换乘 " : (lineName + " ")) + mainTitle;
            body = statusText;

            if (hasTransfer) {
                spec.addSpanText("B1", title, Arrays.asList(
                        new FluidTemplateSpec.SpanItem(" 换乘 ", 0xFFFFFFFF, 0xFFFF9800),
                        new FluidTemplateSpec.SpanItem(" " + mainTitle, 0xFFFFFFFF, 0)
                ));
                spec.addText("C2", statusText, 0xFFFFD166, 0);
                spec.addText("C1", statusText, 0xCCFFFFFF, 0);
                spec.indicatorText = "已到站";
                spec.addText("B", spec.indicatorText, 0xFFFFD166, 0);
                spec.addText("B0", "去换乘", 0xFFFFD166, 0);
                spec.indicatorRightText = "去换乘";
                spec.indicatorRightColor = 0xFFFFD166;
                spec.setGradient(0xFF472B08, 0xFF1A1105);
            } else {
                spec.addSpanText("B1", title, Arrays.asList(
                        new FluidTemplateSpec.SpanItem(" " + lineName + " ", 0xFFFFFFFF, lineColor),
                        new FluidTemplateSpec.SpanItem(" " + mainTitle, 0xFFFFFFFF, 0)
                ));
                spec.addText("C2", statusText, 0xFF66E0A3, 0);
                spec.addText("C1", statusText, 0xCCFFFFFF, 0);
                spec.indicatorText = "已到站";
                spec.addText("B", spec.indicatorText, 0xFF66E0A3, 0);
                if (!mainTitle.isEmpty()) {
                    final String rightSt = shortStr(mainTitle, 6);
                    spec.addText("B0", rightSt, 0xFFFFFFFF, 0);
                    spec.indicatorRightText = rightSt;
                    spec.indicatorRightColor = 0xFFFFFFFF;
                }
                spec.setGradient(isSubway ? 0xFF083B22 : 0xFF072D4A, 0xFF05131E);
            }
            spec.addImage("D1", icon, false);
            spec.addImage("A1", icon, false);
            spec.legacyB1 = title;
            spec.legacyC1 = statusText;
            spec.defaultC = title;
            vibFp = hasTransfer ? (8300 + Math.max(0, s.stepIndex)) : 8200;
        } else {
            s.waitingTransfer = false;
            spec = new FluidTemplateSpec("public-transit", "center:public-transit1");
            final String curNode = !s.curStation.isEmpty()
                    ? s.curStation : (!startName.isEmpty() ? startName : lineName);
            final String midNode = !s.nextStation.isEmpty() ? s.nextStation : endName;
            final int expectedStartRemain = (effectiveStep != null && effectiveStep.stopNum > 1)
                    ? (effectiveStep.stopNum - 1)
                    : (effectiveStep != null ? effectiveStep.stopNum : -1);
            final int displayRemain = s.remainStations > 0
                    ? s.remainStations
                    : (expectedStartRemain > 0 && atStartStation ? expectedStartRemain : -1);
            final String remainLabel = displayRemain > 0 ? ("剩" + displayRemain + "站") : "";
            // bindStatus == ARRIVE_STATION 仅表示停靠任意站点（含途经站），
            // 绝不能在 remainStations > 0 时据此判为“即将到达下车站”，否则每过一站都会把 vibFp 切到 8103 触发震动。
            final boolean isArrivingAtEnd = !atStartStation
                    && (displayRemain == 0
                    || (displayRemain < 0 && (atDestStation
                            || (!s.nextStation.isEmpty() && sameStationName(s.nextStation, endName)))));
            final boolean isArrivingSoon = displayRemain == 1 || isArrivingAtEnd;
            final boolean showSubwayExit = isSubway && !subwayExitLabel.isEmpty() && !isSameStationTransfer;
            final String segArrivalClock = resolveCurrentSegmentArrivalClock(
                    s, effectiveStep, displayRemain, hasTransfer);
            final String segEtaRaw = !segArrivalClock.isEmpty()
                    ? segArrivalClock
                    : compactEtaLabel(!s.etaText.isEmpty() ? s.etaText : s.totalDur);
            final String segEtaSuffix = segEtaRaw.isEmpty() ? ""
                    : (segEtaRaw.contains(":") && !segEtaRaw.endsWith("到") ? (segEtaRaw + "到") : segEtaRaw);
            final String headerRight;
            if (isArrivingSoon && showSubwayExit) {
                headerRight = "即将到站 · " + shortStr(endName, 5) + " " + subwayExitLabel
                        + (segEtaSuffix.isEmpty() ? "" : " " + segEtaSuffix);
            } else if (isSubway && isArrivingSoon) {
                headerRight = "即将到站 · " + shortStr(endName, 6)
                        + (segEtaSuffix.isEmpty() ? "" : " " + segEtaSuffix);
            } else if (!remainLabel.isEmpty()) {
                headerRight = remainLabel
                        + (segEtaSuffix.isEmpty() ? "" : " " + segEtaSuffix)
                        + " · 下站" + shortStr(midNode, 6);
            } else {
                headerRight = "下一站 " + shortStr(midNode, 8)
                        + (segEtaSuffix.isEmpty() ? "" : " · " + segEtaSuffix);
            }
            title = lineName + " " + headerRight;

            final StringBuilder sub = new StringBuilder();
            if (!s.curStation.isEmpty()) {
                sub.append("当前 ").append(s.curStation);
            } else if (!startName.isEmpty()) {
                sub.append("上车站 ").append(startName);
            }
            if (hasTransfer && nextStep != null && !nextStep.lineName.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append("换乘").append(nextStep.lineName);
            }
            if (showSubwayExit && (isArrivingSoon || !hasTransfer)) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append("出口 ").append(subwayExitLabel);
            } else if (!hasTransfer && !effectiveExitPort.isEmpty()) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(effectiveExitPort);
            }
            if (!s.etaText.isEmpty() && sub.indexOf(s.etaText) < 0) {
                if (sub.length() > 0) sub.append(" · ");
                sub.append(s.etaText);
            }
            body = sub.length() > 0 ? sub.toString() : (curNode + " → " + endName);
            final String destCore = !endName.isEmpty() ? endName : "目的地";
            final String segDestText = "→ " + destCore + (showSubwayExit ? " " + subwayExitLabel : "");

            spec.addSpanText("B1", title, Arrays.asList(
                    new FluidTemplateSpec.SpanItem(" " + lineName + " ", 0xFFFFFFFF, lineColor),
                    new FluidTemplateSpec.SpanItem(" " + headerRight, 0xFFFFFFFF, 0)
            ));
            spec.addText("C1", body, 0xCCFFFFFF, 0);
            spec.addText("C2", segDestText, 0xCCFFFFFF, 0);

            // 真实站点进度条：
            // - 若存在换乘：中间换乘节点（⇄）直接展示「同站换乘」或「步行换乘」，末尾接下一段下车站终点，
            //   不再单独切分一段「步行」，跨方式换乘（地铁⇄公交）固定归为「步行换乘」。
            // - 无换乘：当前站 → 下一站 → 下车站。
            final String[] nodes;
            final int[] colors;
            final boolean[] transfers;
            final int[] types;
            if (hasTransfer && nextStep != null) {
                final String nextEnd = !nextStep.endName.isEmpty()
                        ? shortStr(nextStep.endName, 6)
                        : (!nextStep.lineName.isEmpty() ? shortStr(nextStep.lineName, 6) : "目的地");
                final int nextColor = nextStep.lineColor != 0
                        ? nextStep.lineColor : (nextStep.isSubway ? 0xFF18C964 : 0xFF009DFF);
                nodes = new String[]{shortStr(curNode, 6), isSameStationTransfer ? "同站换乘" : "步行换乘", nextEnd};
                colors = new int[]{lineColor, lineColor, nextColor};
                transfers = new boolean[]{false, true, false};
                types = new int[]{0, 1, 2};
            } else if (sameStationName(midNode, endName)) {
                nodes = new String[]{shortStr(curNode, 6), shortStr(endName, 6)};
                colors = new int[]{lineColor, lineColor};
                transfers = new boolean[]{false, false};
                types = new int[]{0, 2};
            } else {
                nodes = new String[]{shortStr(curNode, 6), shortStr(midNode, 6), shortStr(endName, 6)};
                colors = new int[]{lineColor, lineColor, lineColor};
                transfers = new boolean[]{false, false, false};
                types = new int[]{0, 1, 2};
            }
            final boolean isAtStation = s.bindStatus.contains("ARRIVE")
                    || s.bindStatus.contains("停靠");
            spec.transitProcess = new FluidTemplateSpec.TransitProcessSpec(
                    nodes, colors, transfers, types, 0, isAtStation, hasTransfer);
            spec.transitProcess.lineName = lineName;
            spec.transitProcess.isSubway = Boolean.valueOf(isSubway);

            // 桌面指示窗不显示车次/地铁线路名，只保留「剩余几站 + 当前段到达时间/即将到站地铁出口」
            final String rightMetric;
            if (isArrivingSoon && showSubwayExit) {
                rightMetric = subwayExitLabel;
            } else {
                rightMetric = !segArrivalClock.isEmpty()
                        ? segArrivalClock
                        : compactEtaLabel(!s.etaText.isEmpty() ? s.etaText : s.totalDur);
            }
            final String indicatorLeft = (isSubway && isArrivingSoon) ? "即将到站" : remainLabel;
            if (!indicatorLeft.isEmpty()) {
                spec.indicatorText = indicatorLeft;
                spec.addText("B", spec.indicatorText, 0xFFFFFFFF, 0);
                if (!rightMetric.isEmpty() && !rightMetric.equals(spec.indicatorText)) {
                    spec.addText("B0", rightMetric, 0xFF66E0A3, 0);
                    spec.indicatorRightText = rightMetric;
                    spec.indicatorRightColor = 0xFF66E0A3;
                }
            } else if (!rightMetric.isEmpty()) {
                spec.indicatorText = rightMetric;
                spec.addText("B", spec.indicatorText, 0xFF66E0A3, 0);
            } else {
                spec.indicatorText = shortStr(midNode, 6);
                spec.addText("B", spec.indicatorText, 0xFFFFFFFF, 0);
            }

            spec.addImage("D1", icon, false);
            spec.addImage("A1", icon, false);
            spec.setGradient(isSubway ? 0xFF083B22 : 0xFF072D4A, 0xFF05131E);
            spec.legacyB1 = title;
            spec.legacyC1 = body;
            spec.defaultC = title;
            vibFp = isArrivingAtEnd ? 8103
                    : (displayRemain == 1 ? 8101
                    : (displayRemain == 2 ? 8102 : 8100));
        }

        injectBusIfChanged(cl, s, title, body, spec, vibFp);
    }

    private static boolean computeSameStationTransfer(TransitSession s, StepInfo curStep,
                                                      StepInfo nextStep, String endName,
                                                      String subwayExitLabel) {
        if (nextStep == null) {
            return false;
        }
        final boolean isSubway = s.isSubway || (curStep != null && curStep.isSubway);
        if (isSubway != nextStep.isSubway) {
            return false;
        }
        final int nextIdx = s.nextTransitStepIndex();
        final boolean hasWalkBetween = nextIdx > s.stepIndex + 1;
        final boolean sameStation = sameStationName(endName, nextStep.startName);
        if (!hasWalkBetween && nextStep.startName.isEmpty()) {
            return true;
        }
        if (!sameStation) {
            return false;
        }
        if (isSubway) {
            return !hasWalkBetween || subwayExitLabel.isEmpty();
        }
        if (!hasWalkBetween) {
            return true;
        }
        int walkMeters = 0;
        boolean hasDist = false;
        for (int i = s.stepIndex + 1; i < nextIdx && i < s.steps.size(); i++) {
            final int d = s.steps.get(i).distanceMeters;
            if (d >= 0) {
                walkMeters += d;
                hasDist = true;
            }
        }
        return !hasDist || walkMeters <= 60;
    }

    private static boolean isBindStatusDeparted(String bindStatus) {
        if (bindStatus == null || bindStatus.isEmpty()) {
            return false;
        }
        return bindStatus.contains("NEXT") || bindStatus.contains("NEAR");
    }

    private static void updateBoardingConfirmation(TransitSession s) {
        if (s == null || s.boardedConfirmed) {
            return;
        }
        updateBoardingConfirmation(s, android.os.SystemClock.elapsedRealtime());
        if (s.boardedConfirmed) {
            Log.i(TAG, "bus boarding confirmed hasPassed=" + s.hasPassedForBsdl
                    + " bindStatus=" + s.bindStatus
                    + " stationIdx=" + s.stationIndexInStep);
        }
    }

    static void updateBoardingConfirmation(TransitSession s, long nowMs) {
        if (s == null || s.boardedConfirmed) {
            return;
        }
        final StepInfo cur = s.currentStep();
        if (cur == null || cur.lineName.isEmpty()) {
            s.boardingCandidateSinceMs = 0L;
            s.boardingCandidateLastMs = 0L;
            return;
        }
        final String startName = !cur.startName.isEmpty() ? cur.startName : s.startPointName;
        final boolean stationAdvanced;
        if (s.stationIndexInStep >= 0) {
            stationAdvanced = s.stationIndexInStep >= 1;
        } else {
            final int expectedStartRemain = cur.stopNum > 1 ? (cur.stopNum - 1) : cur.stopNum;
            stationAdvanced = (!s.curStation.isEmpty() && !startName.isEmpty()
                    && !sameStationName(s.curStation, startName))
                    || (expectedStartRemain > 0 && s.remainStations >= 0
                    && s.remainStations < expectedStartRemain);
        }
        if (stationAdvanced) {
            s.boardedConfirmed = true;
            s.boardingCandidateSinceMs = 0L;
            s.boardingCandidateLastMs = 0L;
            return;
        }
        if (s.hasPassedForBsdl == 1 && s.hasPassedConfirmed) {
            s.boardedConfirmed = true;
            s.boardingCandidateSinceMs = 0L;
            s.boardingCandidateLastMs = 0L;
            return;
        }
        final boolean baiduOnBoard;
        if (s.hasPassedForBsdl == 1) {
            baiduOnBoard = true;
        } else if (s.hasPassedForBsdl == 0) {
            baiduOnBoard = false;
        } else if (s.isUnderground || cur.isSubway || s.isSubway) {
            s.boardingCandidateSinceMs = 0L;
            s.boardingCandidateLastMs = 0L;
            return;
        } else {
            baiduOnBoard = isBindStatusDeparted(s.bindStatus);
        }
        if (!baiduOnBoard) {
            s.boardingCandidateSinceMs = 0L;
            s.boardingCandidateLastMs = 0L;
            return;
        }
        if (s.boardingCandidateSinceMs <= 0L
                || s.boardingCandidateLastMs <= 0L
                || nowMs < s.boardingCandidateLastMs
                || (nowMs - s.boardingCandidateLastMs) > BUS_BOARDING_MAX_FRAME_GAP_MS) {
            s.boardingCandidateSinceMs = nowMs;
            s.boardingCandidateLastMs = nowMs;
            return;
        }
        s.boardingCandidateLastMs = nowMs;
        if ((nowMs - s.boardingCandidateSinceMs) > BUS_BOARDING_CONFIRM_HOLD_MS) {
            s.boardedConfirmed = true;
            s.boardingCandidateSinceMs = 0L;
            s.boardingCandidateLastMs = 0L;
        }
    }

    private static boolean isWaitingAtBusBoardingStop(TransitSession s) {
        if (s == null || s.boardedConfirmed || s.inTransfer || s.waitingTransfer) {
            return false;
        }
        final StepInfo cur = s.currentStep();
        if (cur == null || cur.lineName.isEmpty()) {
            return false;
        }
        if (s.hasPassedForBsdl < 0 && (s.isUnderground || cur.isSubway || s.isSubway)) {
            return false;
        }
        if (s.stationIndexInStep >= 0) {
            return s.stationIndexInStep == 0;
        }
        final String startName = !cur.startName.isEmpty() ? cur.startName : s.startPointName;
        final boolean atStart = s.isStartPoint
                || (!s.curStation.isEmpty() && !startName.isEmpty()
                && sameStationName(s.curStation, startName));
        final int expectedStartRemain = cur.stopNum > 1 ? (cur.stopNum - 1) : cur.stopNum;
        final boolean noStopPassed = expectedStartRemain <= 0
                || s.remainStations < 0
                || s.remainStations >= expectedStartRemain;
        return atStart && noStopPassed;
    }

    /** 公交/地铁行程中的步行衔接段（含两段乘车之间的「换乘步行」以及起终点步行）。 */
    private static void pushTransitWalkStepCard(ClassLoader cl, TransitSession s, StepInfo nextStep) {
        pushTransitWalkStepCard(cl, s, nextStep, false, false, false);
    }

    private static void pushTransitWalkStepCard(ClassLoader cl, TransitSession s, StepInfo nextStep,
                                                boolean isTransferArrival, boolean isSameStationTransfer) {
        pushTransitWalkStepCard(cl, s, nextStep, isTransferArrival, isSameStationTransfer, false);
    }

    private static void pushTransitWalkStepCard(ClassLoader cl, TransitSession s, StepInfo nextStep,
                                                boolean isTransferArrival, boolean isSameStationTransfer,
                                                boolean waitingAtBoardingStop) {
        final StepInfo prevStep = s.prevTransitStep();
        final boolean isTransferWalk = isTransferArrival
                || (prevStep != null && nextStep != null && !nextStep.lineName.isEmpty());
        final String destName = !s.endPointName.isEmpty()
                ? s.endPointName
                : (nextStep != null && !nextStep.startName.isEmpty() ? nextStep.startName : "目的地");
        final String fullStationLabel;
        if (nextStep != null) {
            String baseStation = !nextStep.startName.isEmpty() ? nextStep.startName : destName;
            if (nextStep.isSubway && !baseStation.isEmpty()
                    && !"目的地".equals(baseStation) && !baseStation.endsWith("站")) {
                baseStation = baseStation + "站";
            }
            final String entranceRaw = isTransferArrival
                    ? firstNonEmpty(nextStep.entrancePort, s.entrancePort)
                    : firstNonEmpty(nextStep.entrancePort, s.exitPort, s.entrancePort);
            final String entranceLabel = nextStep.isSubway ? formatExitPort(entranceRaw) : "";
            fullStationLabel = (!entranceLabel.isEmpty() && !baseStation.contains(entranceLabel))
                    ? (baseStation + "(" + entranceLabel + ")")
                    : baseStation;
        } else {
            fullStationLabel = !destName.isEmpty() ? destName : "目的地";
        }

        final String line1;
        final String line2;
        String nextLabelForInd = "";
        if (s.isFinalStep && s.isEndPoint && !isTransferArrival) {
            line1 = "已到达目的地";
            line2 = "本次行程结束";
        } else if (nextStep != null) {
            final String nextLabel = formatNextVehicleLabel(s, nextStep);
            nextLabelForInd = nextLabel;
            final boolean rtSwitchedLine = !nextLabel.isEmpty() && !s.rtLineName.isEmpty()
                    && !sameLineName(s.rtLineName, nextStep.lineName);
            final String displayLineRaw = (!nextLabel.isEmpty() && !s.rtLineName.isEmpty())
                    ? s.rtLineName : nextStep.lineName;
            final String linePrefix = compactLinePrefix(displayLineRaw);
            if (!nextLabel.isEmpty()) {
                line1 = !linePrefix.isEmpty() ? (nextLabel + " " + linePrefix) : nextLabel;
            } else if (!linePrefix.isEmpty()) {
                line1 = linePrefix;
            } else {
                line1 = isTransferWalk ? "步行换乘" : "候车";
            }
            final String rawDir = rtSwitchedLine
                    ? firstNonEmpty(s.rtDirection, nextStep.direction)
                    : firstNonEmpty(nextStep.direction,
                    isRealtimeMatchingNextStep(s, nextStep) ? s.rtDirection : "");
            final String dirLabel = formatDirectionLabel(rawDir);
            line2 = !dirLabel.isEmpty() ? (fullStationLabel + " →" + dirLabel) : fullStationLabel;
        } else {
            line1 = shortStr(destName, 10);
            line2 = !s.remainDis.isEmpty() ? ("本段剩余 " + s.remainDis) : "步行衔接";
        }

        final String walkDisText;
        final int walkRemainMeters;
        final int walkMins;
        final String remainSummary;
        final StepInfo curWalkStep = s.currentStep();
        if (waitingAtBoardingStop) {
            walkDisText = "";
            walkRemainMeters = -1;
            walkMins = -1;
            remainSummary = (nextStep != null && nextStep.isSubway) ? "站台候车中" : "站牌候车中";
        } else if (isTransferArrival && isSameStationTransfer) {
            walkDisText = "";
            walkRemainMeters = -1;
            walkMins = -1;
            remainSummary = "同站换乘";
        } else if (isTransferArrival && curWalkStep != null && !curWalkStep.lineName.isEmpty()) {
            int stepDist = -1;
            int stepDur = -1;
            final int nextIdx = s.nextTransitStepIndex();
            if (s.stepIndex + 1 < nextIdx && s.stepIndex + 1 < s.steps.size()) {
                final StepInfo walkSeg = s.steps.get(s.stepIndex + 1);
                stepDist = walkSeg.distanceMeters;
                stepDur = walkSeg.durationSec;
            }
            walkRemainMeters = stepDist;
            if (stepDist > 0) {
                walkDisText = stepDist >= 1000
                        ? String.format(Locale.US, "%.1f公里", stepDist / 1000.0)
                        : (stepDist + "米");
            } else {
                walkDisText = "";
            }
            if (stepDur > 0) {
                walkMins = Math.max(1, (stepDur + 30) / 60);
            } else if (stepDist > 0) {
                walkMins = Math.max(1, (int) Math.round(stepDist / 75.0));
            } else {
                walkMins = -1;
            }
            final String walkTimeText = walkMins > 0 ? (walkMins + "分钟") : "";
            remainSummary = buildRemainSummary(
                    !walkDisText.isEmpty() ? ("剩余" + walkDisText) : "",
                    walkTimeText,
                    "步行换乘");
        } else {
            walkDisText = s.remainDis;
            walkRemainMeters = s.stepRemainDisMeters;
            walkMins = resolveWalkRemainMinutes(s, curWalkStep);
            final String walkTimeText = walkMins > 0 ? (walkMins + "分钟") : "";
            remainSummary = buildRemainSummary(
                    !walkDisText.isEmpty() ? ("剩余" + walkDisText) : "",
                    walkTimeText,
                    isTransferWalk ? "步行换乘" : "步行中");
        }

        final boolean isFinalArrival = s.isFinalStep && s.isEndPoint && !isTransferArrival;
        final int walkProgress;
        if (isFinalArrival || waitingAtBoardingStop) {
            walkProgress = 100;
        } else {
            if (s.walkProgressStepIndex != s.stepIndex) {
                s.walkProgressStepIndex = s.stepIndex;
                s.walkInitialMeters = -1;
            }
            final int curRemainMeters = walkRemainMeters > 0
                    ? walkRemainMeters : parseDistanceMeters(walkDisText);
            int totalMeters = -1;
            if (curWalkStep != null && curWalkStep.distanceMeters > 0) {
                totalMeters = curWalkStep.distanceMeters;
            }
            if (curRemainMeters > 0) {
                if (s.walkInitialMeters < curRemainMeters) {
                    s.walkInitialMeters = curRemainMeters;
                }
                if (totalMeters <= 0 || curRemainMeters > totalMeters) {
                    totalMeters = s.walkInitialMeters;
                }
            }
            if (totalMeters > 0 && curRemainMeters >= 0) {
                walkProgress = clampPercent((int) Math.round(
                        (totalMeters - curRemainMeters) * 100.0 / totalMeters));
            } else {
                walkProgress = 0;
            }
        }

        final int accentColor = isTransferWalk ? 0xFFFF9800 : 0xFF2B8CFF;
        final byte[] walkIcon = FluidTemplateRouter.drawNavModeIconPng("walk", 120);
        final byte[] appIcon = appIcon();
        final FluidTemplateSpec spec = build2NodeNavSpec(
                isTransferWalk ? "transit-transfer-walk" : "transit-walk",
                "walk",
                line1,
                line2,
                remainSummary,
                !walkDisText.isEmpty() ? walkDisText : (isTransferWalk ? "换乘中" : ""),
                "直行",
                walkIcon,
                appIcon,
                walkProgress,
                accentColor,
                0,
                "目的地"
        );
        if ((isTransferWalk || waitingAtBoardingStop) && nextStep != null
                && !(s.isFinalStep && s.isEndPoint && !isTransferArrival)) {
            for (int i = spec.images.size() - 1; i >= 0; i--) {
                final String lv = spec.images.get(i).level;
                if ("A".equals(lv) || "A1".equals(lv)) {
                    spec.images.remove(i);
                }
            }
            if (appIcon != null) {
                spec.addImage("A1", appIcon, false);
            }
            for (int i = spec.texts.size() - 1; i >= 0; i--) {
                final String lv = spec.texts.get(i).level;
                if ("B".equals(lv) || "B0".equals(lv)) {
                    spec.texts.remove(i);
                }
            }
            spec.indicatorText = "";
            spec.indicatorRightText = "";
            String rtStops = "";
            String rtTime = "";
            if (isRealtimeMatchingNextStep(s, nextStep)) {
                final boolean rtSubway = nextStep.isSubway || s.rtIsSubway;
                if (s.rtArrivalStatus == 2) {
                    rtStops = "车已到站";
                } else if (s.rtArrivalStatus == 1 || (!rtSubway && s.rtRemainStations == 0)) {
                    rtStops = rtSubway ? "即将到站" : "即将进站";
                } else if (!rtSubway && s.rtRemainStations > 0) {
                    rtStops = "剩" + s.rtRemainStations + "站";
                }
                if (s.rtRemainSec > 0) {
                    rtTime = Math.max(1, (s.rtRemainSec + 30) / 60) + "分";
                } else if (!s.rtArriveClock.isEmpty()) {
                    rtTime = s.rtArriveClock;
                }
            }
            if (!rtStops.isEmpty() || !rtTime.isEmpty()) {
                if (!rtStops.isEmpty() && !rtTime.isEmpty()) {
                    spec.indicatorText = rtStops;
                    spec.addText("B", rtStops, 0xFFFFFFFF, 0);
                    spec.indicatorRightText = rtTime;
                    spec.indicatorRightColor = 0xFF66E0A3;
                    spec.addText("B0", rtTime, 0xFF66E0A3, 0);
                } else if (!rtStops.isEmpty()) {
                    spec.indicatorText = rtStops;
                    spec.addText("B", rtStops, 0xFFFFFFFF, 0);
                } else {
                    spec.indicatorText = rtTime;
                    spec.addText("B", rtTime, 0xFF66E0A3, 0);
                }
            } else if (!nextLabelForInd.isEmpty()) {
                spec.indicatorText = shortStr(nextLabelForInd, 6);
                spec.addText("B", spec.indicatorText, 0xFFFFFFFF, 0);
            } else {
                spec.indicatorText = waitingAtBoardingStop ? "候车中"
                        : (isSameStationTransfer ? "同站换乘" : "去换乘");
                spec.addText("B", spec.indicatorText, 0xFFFFD166, 0);
                final String lineShort = compactLinePrefix(nextStep.lineName);
                if (!lineShort.isEmpty()) {
                    spec.indicatorRightText = lineShort;
                    spec.indicatorRightColor = 0xFFFFFFFF;
                    spec.addText("B0", lineShort, 0xFFFFFFFF, 0);
                }
            }
        } else {
            final String walkTimeShort = walkMins > 0 ? (walkMins + "分") : "";
            if (!walkTimeShort.isEmpty() && !walkTimeShort.equals(spec.indicatorText)) {
                spec.addText("B0", walkTimeShort, isTransferWalk ? 0xFFFFD166 : 0xFF66E0A3, 0);
                spec.indicatorRightText = walkTimeShort;
                spec.indicatorRightColor = isTransferWalk ? 0xFFFFD166 : 0xFF66E0A3;
            }
        }
        final boolean nextArrived = nextStep != null
                && s.rtArrivalStatus == 2
                && isRealtimeMatchingNextStep(s, nextStep);
        final boolean nextArrivingSoon = nextStep != null
                && !nextArrived
                && (s.rtArrivalStatus == 1 || (!nextStep.isSubway && s.rtRemainStations == 0))
                && isRealtimeMatchingNextStep(s, nextStep);
        final boolean nextTwoMin = nextStep != null
                && !nextArrived
                && !nextArrivingSoon
                && s.rtRemainSec > 0 && s.rtRemainSec <= 120
                && isRealtimeMatchingNextStep(s, nextStep);
        final int vibFp = (s.isFinalStep && s.isEndPoint && !isTransferArrival) ? 8200
                : (nextArrived ? 8104
                : (nextArrivingSoon ? 8103
                : (nextTwoMin ? 8101
                : ((isTransferWalk && !waitingAtBoardingStop) ? (8300 + Math.max(0, s.stepIndex)) : 8100))));
        injectBusIfChanged(cl, s, line1, line2, spec, vibFp);
    }

    private static void pushRealtimeCard(ClassLoader cl, TransitSession s) {
        if (s.rtLineName.isEmpty() && s.rtRemainStations < 0 && s.rtRemainSec <= 0
                && s.rtEtwText.isEmpty() && s.rtRealtimeText.isEmpty()) {
            return;
        }
        final boolean isSubway = s.rtIsSubway || isRailLineName(s.rtLineName);
        final int lineColor = isSubway ? 0xFF18C964 : 0xFF009DFF;
        final String routeLabel = !s.rtLineName.isEmpty() ? s.rtLineName : (isSubway ? "实时地铁" : "实时公交");
        final String etaLabel;
        if (s.rtArrivalStatus == 2) {
            etaLabel = "车已到站";
        } else if (s.rtArrivalStatus == 1 || (!isSubway && s.rtRemainStations == 0)) {
            etaLabel = isSubway ? "即将到站" : "即将进站";
        } else if (!isSubway && s.rtRemainStations > 0) {
            final int mins = s.rtRemainSec > 0 ? Math.max(1, (s.rtRemainSec + 30) / 60) : -1;
            etaLabel = s.rtRemainStations + "站" + (mins > 0 ? (" · " + mins + "分") : "");
        } else if (s.rtRemainSec > 0) {
            final int mins = Math.max(1, (s.rtRemainSec + 30) / 60);
            etaLabel = mins + "分钟";
        } else if (!s.rtRealtimeText.isEmpty()) {
            etaLabel = s.rtRealtimeText;
        } else if (!s.rtEtwText.isEmpty()) {
            etaLabel = s.rtEtwText;
        } else if (!s.rtArriveClock.isEmpty()) {
            etaLabel = s.rtArriveClock + "到站";
        } else {
            etaLabel = "候车中";
        }
        final String dirText = !s.rtStationName.isEmpty()
                ? ("候车站 " + s.rtStationName)
                : (!s.rtRealtimeText.isEmpty() ? s.rtRealtimeText
                : (!s.rtEtwText.isEmpty() ? s.rtEtwText : routeLabel));

        final FluidTemplateSpec spec = new FluidTemplateSpec(
                "realtime-vehicle", "center:realtime_vehicle_arrival");
        spec.addSpanText("B1", routeLabel, Arrays.asList(
                new FluidTemplateSpec.SpanItem(" " + routeLabel + " ", 0xFFFFFFFF, lineColor)
        ));
        spec.addText("C2", dirText, 0xCCFFFFFF, 0);
        spec.addText("C4", etaLabel, 0xFF66E0A3, 0);
        spec.addText("C5", !s.rtEtwText.isEmpty() ? s.rtEtwText : dirText, 0xB3FFFFFF, 0);
        spec.addText("G5", "实时", 0xFFFFFFFF, lineColor);
        spec.addText("C1", etaLabel + " " + dirText, 0xCCFFFFFF, 0);

        // 桌面指示窗不显示车次/地铁线路名，只保留「剩余几站 + 到达时间」
        final String rtArrivalClock = !s.rtArriveClock.isEmpty()
                ? s.rtArriveClock
                : (s.rtRemainSec > 0 ? formatArrivalClockFromSec(s.rtRemainSec) : "");
        final String rtCompactEta = !rtArrivalClock.isEmpty()
                ? rtArrivalClock
                : compactEtaLabel(s.rtEtwText);
        final String rtStopsLabel = s.rtArrivalStatus == 2 ? "已到站"
                : (s.rtArrivalStatus == 1 ? (isSubway ? "即将到站" : "即将进站")
                : (s.rtRemainStations == 0 ? (isSubway ? "即将到站" : "即将进站")
                : (s.rtRemainStations > 0 ? ("剩" + s.rtRemainStations + "站") : "")));
        if (!rtStopsLabel.isEmpty()) {
            spec.indicatorText = rtStopsLabel;
            spec.addText("B", spec.indicatorText, 0xFFFFFFFF, 0);
            if (!rtCompactEta.isEmpty() && !rtCompactEta.equals(spec.indicatorText)) {
                spec.addText("B0", rtCompactEta, 0xFF66E0A3, 0);
                spec.indicatorRightText = rtCompactEta;
                spec.indicatorRightColor = 0xFF66E0A3;
            }
        } else if (!rtCompactEta.isEmpty()) {
            spec.indicatorText = rtCompactEta;
            spec.addText("B", spec.indicatorText, 0xFF66E0A3, 0);
        } else {
            spec.indicatorText = shortStr(etaLabel, 6);
            spec.addText("B", spec.indicatorText, 0xFFFFFFFF, 0);
        }

        final byte[] appIcon = appIcon();
        final byte[] icon = appIcon != null
                ? appIcon : FluidTemplateRouter.drawBadgePng(isSubway ? "铁" : "公", lineColor, 120);
        spec.addImage("D1", icon, false);
        spec.addImage("A1", icon, false);
        spec.setGradient(0xFF072D4A, 0xFF05131E);
        spec.legacyB1 = routeLabel + " " + etaLabel;
        spec.legacyC1 = dirText;
        spec.defaultC = spec.legacyB1;

        final int rtVibFp = s.rtArrivalStatus == 2 ? 8104
                : ((s.rtArrivalStatus == 1 || (!isSubway && s.rtRemainStations == 0)) ? 8103
                : ((s.rtRemainSec > 0 && s.rtRemainSec <= 120) ? 8101 : 8100));
        injectBusIfChanged(cl, s, spec.legacyB1, dirText, spec, rtVibFp);
    }

    private static void injectBusIfChanged(ClassLoader cl, TransitSession s,
                                           String title, String body,
                                           FluidTemplateSpec spec, int vibFp) {
        sLastBusTitle = title;
        sLastBusBody = body;
        sLastBusSpec = spec;
        final String renderSig = spec.keyTypes + "|" + title + "|" + body + "|" + spec.indicatorText
                + "|" + spec.indicatorRightText + "|" + s.remainStations + "|" + s.rtRemainStations
                + "|" + s.rtRemainSec + "|" + s.rtArriveClock + "|" + s.rtArrivalStatus
                + "|" + s.rtRealtimeText + "|" + s.rtEtwText + "|" + s.stepIndex;
        final boolean walkActive = isWalkNavActive();
        final String vibPhase = transitVibPhase(spec.sceneName);
        final boolean isAlert = isTransitAlertFp(vibFp);
        final boolean alertLatched = isAlert && isVibLatched(s, vibPhase, vibFp);
        final boolean alertTriggered = isAlert && vibFp != s.lastVibFp && !alertLatched;

        if (walkActive) {
            if (sNavSession.lastWalkRoot != null) {
                if (sBusCardInjected) {
                    cancelReassertWalk();
                    suspendBusCardForWalk();
                }
                if (alertTriggered) {
                    s.lastVibFp = vibFp;
                    markVibLatched(s, vibPhase, vibFp);
                }
                if (!renderSig.equals(s.lastRenderSig) || alertTriggered) {
                    s.lastRenderSig = renderSig;
                    handleWalkBikeBroadcast(cl, sNavSession.lastWalkRoot, true);
                }
                return;
            }
            if (alertTriggered) {
                cancelReassertWalk();
                if (sTransport.postBaiduGuide(sContext, BUS_CARD_ID, title, body, spec, 1)) {
                    long alertNow = System.currentTimeMillis();
                    sBusCardInjected = true;
                    sBusSuspendedByWalk = false;
                    sLastBusAlertMs = alertNow;
                    sBusLastPushMs = alertNow;
                    s.lastVibFp = vibFp;
                    markVibLatched(s, vibPhase, vibFp);
                    s.lastRenderSig = renderSig;
                    cancelDeliveryRetry();
                    scheduleReassertWalk(cl);
                    Log.i(TAG, "sent bus alert during walk scene=" + spec.sceneName + " fp=" + vibFp);
                } else {
                    scheduleDeliveryRetry();
                }
                return;
            }
            final long busNow = System.currentTimeMillis();
            final boolean alertWindow = sLastBusAlertMs > 0L
                    && (busNow - sLastBusAlertMs) < BUS_ALERT_DISPLAY_MS;
            if (sBusSuspendedByWalk || !alertWindow) {
                if (sBusCardInjected) {
                    suspendBusCardForWalk();
                    reassertWalkSilently();
                }
                s.lastRenderSig = renderSig;
                return;
            }
            final boolean sameSilent = renderSig.equals(s.lastRenderSig) && sBusCardInjected;
            if (sameSilent && (busNow - sBusLastPushMs) < SEEDLING_KEEPALIVE_MS) {
                return;
            }
            if (sTransport.postBaiduGuide(sContext, BUS_CARD_ID, title, body, spec, 0)) {
                sBusCardInjected = true;
                s.lastVibFp = vibFp;
                s.lastRenderSig = renderSig;
                sBusLastPushMs = System.currentTimeMillis();
                cancelDeliveryRetry();
                if (!sameSilent) {
                    Log.i(TAG, "sent bus silent during walk scene=" + spec.sceneName);
                }
            } else {
                scheduleDeliveryRetry();
            }
            return;
        }

        final boolean sameBus = renderSig.equals(s.lastRenderSig) && sBusCardInjected;
        if (sameBus && (System.currentTimeMillis() - sBusLastPushMs) < SEEDLING_KEEPALIVE_MS) {
            return;
        }
        final boolean first = !sBusCardInjected;
        final boolean vibChanged = !first && vibFp != s.lastVibFp && vibFp != 8100 && !alertLatched;
        final int notifyLevel = (!sameBus && (first || vibChanged)) ? 1 : 0;

        if (sTransport.postBaiduGuide(sContext, BUS_CARD_ID,
                title, body, spec, notifyLevel)) {
            long sentNow = System.currentTimeMillis();
            sBusCardInjected = true;
            s.lastVibFp = vibFp;
            if (notifyLevel == 1 && isAlert) {
                markVibLatched(s, vibPhase, vibFp);
            }
            s.lastRenderSig = renderSig;
            sBusLastPushMs = sentNow;
            cancelDeliveryRetry();
            if (!sameBus) {
                Log.i(TAG, "sent bus scene=" + spec.sceneName + " vibrate=" + (notifyLevel == 1));
            }
        } else {
            scheduleDeliveryRetry();
        }
    }

    // ==================================================================
    // 文本拆分与图标工具
    // ==================================================================

    /**
     * 把步行/骑行导航文案拆成手表双行（自动清洗百度 {@code ExtGuideInfoUtils#f} 拼入的 {@code #} 分隔符）：
     * 例如 nextDisInfo="23米", guideInfo="左转#到马路斜对面"
     * → ["23米后左转", "到马路斜对面"]；
     * 或 nextDisInfo="12米", guideInfo="#到经七路辅路"
     * → ["12米后", "到经七路辅路"]（绝不残留 #）。
     */
    private static String[] splitNavTwoLines(String nextDisInfo, String guideInfo) {
        final String nd = sanitizeGuideSegment(nextDisInfo);
        final String raw = guideInfo == null ? "" : guideInfo.trim();
        if (raw.isEmpty()) {
            return new String[]{nd, ""};
        }
        // 0) 百度 ExtGuideInfoUtils#f 用 '#' 拼接转向段与道路段，优先按 '#' 拆分并清除所有 '#'
        if (raw.contains("#")) {
            final String[] hashParts = raw.split("#+");
            final List<String> nonEmpty = new ArrayList<>();
            for (String p : hashParts) {
                final String clean = sanitizeGuideSegment(p);
                if (!clean.isEmpty()) {
                    nonEmpty.add(clean);
                }
            }
            if (nonEmpty.size() >= 2) {
                final String first = nonEmpty.get(0);
                final StringBuilder restSb = new StringBuilder();
                for (int i = 1; i < nonEmpty.size(); i++) {
                    if (restSb.length() > 0) restSb.append(' ');
                    restSb.append(nonEmpty.get(i));
                }
                final String rest = restSb.toString();
                String l1;
                final String l2;
                if (isRoadClause(first) && hasManeuverClause(rest)) {
                    l1 = rest;
                    l2 = first;
                } else {
                    l1 = first;
                    l2 = rest;
                }
                if (!nd.isEmpty() && !l1.contains(nd)) {
                    l1 = nd + (l1.startsWith("后") ? "" : "后") + l1;
                }
                return new String[]{l1, l2};
            } else if (nonEmpty.size() == 1) {
                final String only = nonEmpty.get(0);
                if (!nd.isEmpty() && !only.contains(nd)) {
                    // 只有道路段（如 "#到经七路辅路"）时：拆到第二行，第一行显示距离提示
                    for (String kw : new String[]{"进入", "到", "沿", "朝", "往"}) {
                        if (only.startsWith(kw)) {
                            return new String[]{nd + "后前方", only};
                        }
                    }
                    return new String[]{nd + (only.startsWith("后") ? "" : "后") + only, ""};
                }
                return splitPlainGuideInfo(nd, only);
            }
            return new String[]{nd, ""};
        }
        return splitPlainGuideInfo(nd, sanitizeGuideSegment(raw));
    }

    private static String[] splitPlainGuideInfo(String nd, String g) {
        if (g.isEmpty()) {
            return new String[]{nd, ""};
        }
        // 1) 按逗号/换行自然分句
        final String[] sep = g.split("[，,\\n]+", 2);
        if (sep.length == 2 && !sep[0].trim().isEmpty() && !sep[1].trim().isEmpty()) {
            final String first = sep[0].trim();
            final String second = sep[1].trim();
            String l1;
            final String l2;
            if (isRoadClause(first) && hasManeuverClause(second)) {
                l1 = second;
                l2 = first;
            } else {
                l1 = first;
                l2 = second;
            }
            if (!nd.isEmpty() && !l1.contains(nd)) {
                l1 = nd + (l1.startsWith("后") ? "" : "后") + l1;
            }
            return new String[]{l1, l2};
        }
        // 到达终点/目的地时整句保留在主标题，禁止被“到”切成“您已”+“到达终点”
        if (isNavArrivalText(g)) {
            return new String[]{g, ""};
        }
        // 2) 按“进入 / 到 / 沿 / 朝 / 往”拆出目标道路作为第二行
        for (String kw : new String[]{"进入", "到", "沿", "朝", "往"}) {
            final int idx = g.indexOf(kw);
            if ("到".equals(kw) && idx >= 0 && g.startsWith("到达", idx)) {
                continue;
            }
            if (idx > 1 && idx < g.length() - 1) {
                String l1 = g.substring(0, idx).trim();
                final String l2 = g.substring(idx).trim();
                if (!nd.isEmpty() && !l1.contains(nd)) {
                    l1 = nd + (l1.startsWith("后") ? "" : "后") + l1;
                }
                return new String[]{l1, l2};
            }
        }
        // 3) 无法拆出第二行时，若有独立 nextDisInfo 则前置距离
        if (!nd.isEmpty() && !g.contains(nd)) {
            return new String[]{nd + (g.startsWith("后") ? "" : "后") + g, ""};
        }
        return new String[]{g, ""};
    }

    private static boolean isRoadClause(String text) {
        if (text == null || text.isEmpty() || hasManeuverClause(text)) {
            return false;
        }
        for (String prefix : new String[]{"沿", "进入", "到", "在", "经", "从", "向", "往", "朝"}) {
            if (text.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasManeuverClause(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (String kw : new String[]{"左转", "右转", "直行", "掉头", "调头", "靠左", "靠右",
                "环岛", "偏航", "到达", "前方"}) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return !FluidTemplateRouter.turnLabel(text).isEmpty();
    }

    private static boolean isNavArrivalText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.contains("到达终点")
                || text.contains("到达目的地")
                || text.contains("已到达")
                || text.contains("到达附近")
                || text.contains("导航结束");
    }

    private static String sanitizeGuideSegment(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("#", "").trim();
    }

    private static String buildRemainSummary(String dis, String time, String fallback) {
        final String d = dis == null ? "" : dis.trim();
        String t = time == null ? "" : time.trim();
        if (!d.isEmpty() && !t.isEmpty()) {
            String combined = d + "，" + t;
            if (combined.length() > 14) {
                t = t.replace("预计", "").replace("大约", "").trim();
                combined = d + "，" + t;
            }
            return combined;
        }
        if (!d.isEmpty()) {
            return d;
        }
        if (!t.isEmpty()) {
            return t;
        }
        return fallback;
    }

    private static boolean sameStationName(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        final String na = normalizeStationName(a);
        final String nb = normalizeStationName(b);
        if (na.isEmpty() || nb.isEmpty()) {
            return false;
        }
        return na.equals(nb);
    }

    private static String normalizeStationName(String s) {
        String t = s.replaceAll("\\s+", "").trim();
        final String withoutParens = t.replaceAll("\\([^)]*\\)|（[^）]*）", "").trim();
        if (!withoutParens.isEmpty()) {
            t = withoutParens;
        }
        for (String suffix : new String[]{"地铁站", "公交站", "轻轨站", "云巴站", "站"}) {
            if (t.endsWith(suffix) && t.length() - suffix.length() >= 2) {
                t = t.substring(0, t.length() - suffix.length());
                break;
            }
        }
        return t;
    }

    private static int clampPercent(int pct) {
        return Math.max(0, Math.min(100, pct));
    }

    private static byte[] decodeOrFallbackArrow(String base64, String fallbackText) {
        if (base64 != null && !base64.isEmpty()) {
            if (base64.equals(sNavSession.lastIconBase64) && sNavSession.lastIconPng != null) {
                return sNavSession.lastIconPng;
            }
            try {
                final byte[] raw = Base64.decode(base64, Base64.DEFAULT);
                if (raw != null && raw.length > 0) {
                    final Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                    if (bmp != null) {
                        final byte[] png = normalizeIconPng(bmp);
                        bmp.recycle();
                        if (png != null && png.length > 0) {
                            sNavSession.lastIconBase64 = base64;
                            sNavSession.lastIconPng = png;
                            return png;
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "[BAIDU_GUIDE_BRIDGE] decode turn icon failed: " + t.getClass().getSimpleName());
            }
        }
        return FluidTemplateRouter.turnArrowPng(fallbackText);
    }

    private static byte[] normalizeIconPng(Bitmap bmp) {
        final int w = bmp.getWidth();
        final int h = bmp.getHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }
        final Bitmap target;
        if (w > 120 || h > 120) {
            final float scale = 120f / Math.max(w, h);
            target = Bitmap.createScaledBitmap(
                    bmp, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
        } else {
            target = bmp;
        }
        try {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            target.compress(Bitmap.CompressFormat.PNG, 100, out);
            return out.toByteArray();
        } finally {
            if (target != bmp) {
                target.recycle();
            }
        }
    }

    private static int parseDistanceMeters(String distance, String unit, String fallbackText) {
        if (distance != null && !distance.isEmpty()) {
            try {
                final double val = Double.parseDouble(distance.trim());
                final String u = unit == null ? "" : unit.trim();
                if ("公里".equals(u) || "千米".equals(u) || "km".equalsIgnoreCase(u)) {
                    return (int) Math.round(val * 1000.0);
                }
                return (int) Math.round(val);
            } catch (Throwable ignored) {
            }
        }
        return FluidTemplateRouter.distanceMeters(fallbackText, "");
    }

    private static boolean isOffRouteText(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        return text.contains("偏航") || text.contains("偏离")
                || text.contains("重新规划") || text.contains("重新算路");
    }

    /** 百度 ExtCarTrafficInfo#toString() 字节码精确枚举：1=直行, 2=左转, 3=右转, 4=掉头。 */
    private static String trafficDirLabel(int dir) {
        switch (dir) {
            case 1:
                return "直行";
            case 2:
                return "左转";
            case 3:
                return "右转";
            case 4:
                return "掉头";
            default:
                return "";
        }
    }

    /** 百度 ExtCarTrafficInfo#toString() 字节码精确枚举：1=红, 2=黄, 3=绿。 */
    private static String trafficColorLabel(int color) {
        switch (color) {
            case 1:
                return "红";
            case 2:
                return "黄";
            case 3:
                return "绿";
            default:
                return "";
        }
    }

    private static int trafficColorArgb(int color) {
        switch (color) {
            case 1:
                return 0xFFE53935;
            case 2:
                return 0xFFFFB300;
            case 3:
                return 0xFF18C964;
            default:
                return 0xFF009DFF;
        }
    }

    private static int transitVibFp(int remainStations) {
        if (remainStations == 0) {
            return 8103;
        }
        if (remainStations == 1) {
            return 8101;
        }
        if (remainStations == 2) {
            return 8102;
        }
        return 8100;
    }

    private static int parseLineColor(String raw) {
        if (raw == null) {
            return 0;
        }
        String t = raw.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) {
            return 0;
        }
        if (t.startsWith("0x") || t.startsWith("0X")) {
            t = "#" + t.substring(2);
        } else if (!t.startsWith("#")) {
            t = "#" + t;
        }
        try {
            final int c = Color.parseColor(t);
            final int rgb = c & 0x00FFFFFF;
            if (rgb == 0) {
                return 0;
            }
            return 0xFF000000 | rgb;
        } catch (IllegalArgumentException ignored) {
            return 0;
        }
    }

    private static int parseDurationSeconds(Object raw) {
        if (raw == null || raw == JSONObject.NULL) {
            return -1;
        }
        if (raw instanceof Number) {
            final int v = ((Number) raw).intValue();
            return v > 0 ? v : -1;
        }
        final String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) {
            return -1;
        }
        try {
            final int v = Integer.parseInt(s);
            return v > 0 ? v : -1;
        } catch (NumberFormatException ignored) {
        }
        int total = 0;
        boolean matched = false;
        final Matcher hm = DUR_HOUR_PATTERN.matcher(s);
        if (hm.find()) {
            total += Integer.parseInt(hm.group(1)) * 3600;
            matched = true;
        }
        final Matcher mm = DUR_MIN_PATTERN.matcher(s);
        if (mm.find()) {
            total += Integer.parseInt(mm.group(1)) * 60;
            matched = true;
        }
        final Matcher sm = DUR_SEC_PATTERN.matcher(s);
        if (sm.find()) {
            total += Integer.parseInt(sm.group(1));
            matched = true;
        }
        return (matched && total > 0) ? total : -1;
    }

    private static String extractClockTime(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        final Matcher m = CLOCK_TIME_PATTERN.matcher(text);
        if (!m.find()) {
            return "";
        }
        try {
            final int h = Integer.parseInt(m.group(1));
            final int min = Integer.parseInt(m.group(2));
            return String.format(Locale.US, "%02d:%02d", h, min);
        } catch (NumberFormatException ignored) {
            return "";
        }
    }

    private static String formatArrivalClockFromSec(int remainSec) {
        if (remainSec <= 0) {
            return "";
        }
        final Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(System.currentTimeMillis() + remainSec * 1000L);
        return String.format(Locale.US, "%02d:%02d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
    }

    private static String extractNavRemainTime(String timeText) {
        if (timeText == null || timeText.isEmpty()) {
            return "";
        }
        int sec = parseDurationSeconds(timeText);
        if (sec <= 0) {
            final String clock = extractClockTime(timeText);
            if (!clock.isEmpty()) {
                final int colon = clock.indexOf(':');
                if (colon > 0) {
                    try {
                        final int targetH = Integer.parseInt(clock.substring(0, colon));
                        final int targetM = Integer.parseInt(clock.substring(colon + 1));
                        final Calendar now = Calendar.getInstance();
                        final int nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
                        int diffMin = targetH * 60 + targetM - nowMin;
                        if (diffMin < 0) {
                            diffMin += 24 * 60;
                        }
                        if (diffMin > 0 && diffMin <= 12 * 60) {
                            sec = diffMin * 60;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (sec <= 0) {
            return "";
        }
        final int totalMins = Math.max(1, (sec + 30) / 60);
        if (totalMins >= 60) {
            final int h = totalMins / 60;
            final int m = totalMins % 60;
            return m > 0 ? (h + "时" + m + "分") : (h + "小时");
        }
        return totalMins + "分钟";
    }

    private static String resolveCurrentSegmentArrivalClock(TransitSession s, StepInfo effectiveStep,
                                                            int displayRemain, boolean hasTransfer) {
        if (!s.stepArriveClock.isEmpty()) {
            return s.stepArriveClock;
        }
        if (s.stepRemainSec > 0) {
            return formatArrivalClockFromSec(s.stepRemainSec);
        }
        if (effectiveStep != null && effectiveStep.durationSec > 0) {
            if (s.etaRemainSec > 0 && (!hasTransfer || s.etaRemainSec <= effectiveStep.durationSec + 180)) {
                return formatArrivalClockFromSec(s.etaRemainSec);
            }
            if (effectiveStep.stopNum > 0 && displayRemain > 0) {
                final int segSec = Math.max(60, (int) Math.round(
                        effectiveStep.durationSec * Math.min(1.0, (double) displayRemain / effectiveStep.stopNum)));
                return formatArrivalClockFromSec(segSec);
            }
            if (!hasTransfer && s.etaRemainSec > 0) {
                return formatArrivalClockFromSec(s.etaRemainSec);
            }
            return formatArrivalClockFromSec(effectiveStep.durationSec);
        }
        if (s.etaRemainSec > 0) {
            return formatArrivalClockFromSec(s.etaRemainSec);
        }
        final String etaClock = extractClockTime(s.etaText);
        if (!etaClock.isEmpty() && !hasTransfer) {
            return etaClock;
        }
        final int durSec = parseDurationSeconds(s.totalDur);
        if (durSec > 0 && !hasTransfer) {
            return formatArrivalClockFromSec(durSec);
        }
        return "";
    }

    private static String compactEtaLabel(String eta) {
        if (eta == null || eta.isEmpty()) {
            return "";
        }
        return eta.replace("预计", "").replace("大约", "").replace("约", "")
                .replace("剩余", "").replace("剩", "").replace("分钟", "分")
                .replace("小时", "时").replace(" ", "").trim();
    }

    private static String extractPortName(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) {
            return "";
        }
        final JSONObject nested = obj.optJSONObject(key);
        if (nested != null) {
            final String name = nested.optString("name", "").trim();
            return "null".equalsIgnoreCase(name) ? "" : name;
        }
        final String str = obj.optString(key, "").trim();
        return "null".equalsIgnoreCase(str) ? "" : str;
    }

    private static String firstNonEmpty(String... values) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                final String t = values[i].trim();
                if (!t.isEmpty() && !"null".equalsIgnoreCase(t)) {
                    return t;
                }
            }
        }
        return "";
    }

    private static String formatExitPort(String raw) {
        if (raw == null) {
            return "";
        }
        final String t = raw.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t) || "-".equals(t) || "--".equals(t)) {
            return "";
        }
        return t.contains("口") ? t : (t + "口");
    }

    private static boolean isRealtimeMatchingNextStep(TransitSession s, StepInfo nextStep) {
        if (nextStep == null) {
            return false;
        }
        final int nextIdx = s.nextTransitStepIndex();
        return (nextIdx >= 0 && s.rtStepIndex == nextIdx)
                || (s.stepIndex >= 0 && nextStep == s.currentStep() && s.rtStepIndex == s.stepIndex)
                || sameLineName(s.rtLineName, nextStep.lineName)
                || (s.rtLineName.isEmpty() && (s.rtArrivalStatus >= 1
                || s.rtRemainStations >= 0 || s.rtRemainSec > 0
                || !s.rtRealtimeText.isEmpty() || !s.rtEtwText.isEmpty()));
    }

    private static String[] buildWalkTransitRealtimeParts(TransitSession s) {
        if (!s.navStarted || s.isFinalStep) {
            return new String[]{"", ""};
        }
        final StepInfo cur = s.currentStep();
        final boolean walkActive = isWalkNavActive();
        final StepInfo targetStep;
        if (cur != null && !cur.lineName.isEmpty() && !s.inTransfer && !s.waitingTransfer) {
            if (!walkActive) {
                return new String[]{"", ""};
            }
            targetStep = cur;
        } else {
            targetStep = s.nextTransitStep();
        }
        if (targetStep == null) {
            return new String[]{"", ""};
        }
        final String nextLabel = formatNextVehicleLabel(s, targetStep);
        if (nextLabel.isEmpty()) {
            return new String[]{"", ""};
        }
        final String compactLabel = nextLabel.replace(" ", "");
        final String lineRaw = !s.rtLineName.isEmpty() ? s.rtLineName : targetStep.lineName;
        final String linePrefix = compactLinePrefix(lineRaw);
        final String display = !linePrefix.isEmpty() ? (linePrefix + "：" + compactLabel) : compactLabel;
        return new String[]{display, compactLabel};
    }

    private static String formatNextVehicleLabel(TransitSession s, StepInfo nextStep) {
        if (!isRealtimeMatchingNextStep(s, nextStep)) {
            return "";
        }
        final boolean isSubway = nextStep.isSubway || s.rtIsSubway;
        if (s.rtArrivalStatus == 2) {
            return "车已到站";
        }
        if (s.rtArrivalStatus == 1 || (!isSubway && s.rtRemainStations == 0)) {
            return isSubway ? "即将到站" : "即将进站";
        }
        if (!isSubway) {
            final StringBuilder sb = new StringBuilder();
            if (s.rtRemainStations > 0) {
                sb.append(s.rtRemainStations).append("站");
            }
            if (s.rtRemainSec > 0) {
                if (sb.length() > 0) sb.append(" ");
                sb.append(Math.max(1, (s.rtRemainSec + 30) / 60)).append("分");
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
            if (!s.rtRealtimeText.isEmpty()) {
                return s.rtRealtimeText.contains("等待首站发车") ? "等待首站发车" : s.rtRealtimeText;
            }
            if (!s.rtEtwText.isEmpty()) {
                return s.rtEtwText.contains("等待首站发车") ? "等待首站发车" : s.rtEtwText;
            }
            if (!s.rtHeadway.isEmpty()) {
                return "等待首站发车";
            }
            return "";
        }
        if (s.rtRemainSec > 0) {
            return Math.max(1, (s.rtRemainSec + 30) / 60) + "分";
        }
        if (!s.rtArriveClock.isEmpty()) {
            return s.rtArriveClock + "到";
        }
        if (!s.rtArriveSchedule.isEmpty()) {
            return s.rtArriveSchedule;
        }
        if (!s.rtRealtimeText.isEmpty()) {
            return s.rtRealtimeText;
        }
        if (!s.rtEtwText.isEmpty()) {
            return s.rtEtwText;
        }
        return s.rtHeadway;
    }

    private static int resolveWalkRemainMinutes(TransitSession s, StepInfo curStep) {
        if (s.stepRemainSec > 0) {
            return Math.max(1, (s.stepRemainSec + 30) / 60);
        }
        if (curStep != null && curStep.durationSec > 0) {
            return Math.max(1, (curStep.durationSec + 30) / 60);
        }
        final int meters = parseDistanceMeters(s.remainDis);
        if (meters > 0) {
            return Math.max(1, (int) Math.round(meters / 75.0));
        }
        return -1;
    }

    private static int parseDistanceMeters(String dis) {
        if (dis == null || dis.isEmpty()) {
            return -1;
        }
        final Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)").matcher(dis);
        if (!m.find()) {
            return -1;
        }
        try {
            final double val = Double.parseDouble(m.group(1));
            if (dis.contains("公里") || dis.toLowerCase(Locale.US).contains("km")) {
                return (int) Math.round(val * 1000.0);
            }
            return (int) Math.round(val);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static String compactLinePrefix(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) {
            return "";
        }
        final int paren = t.indexOf('(');
        if (paren > 0) {
            t = t.substring(0, paren).trim();
        }
        final int cnParen = t.indexOf('（');
        if (cnParen > 0) {
            t = t.substring(0, cnParen).trim();
        }
        if (t.startsWith("轨道交通") && t.length() > 4) {
            t = t.substring(4).trim();
        } else if (t.startsWith("地铁") && t.length() > 2) {
            t = t.substring(2).trim();
        } else if (t.startsWith("公交") && t.length() > 2) {
            t = t.substring(2).trim();
        }
        return t;
    }

    private static String formatDirectionLabel(String raw) {
        if (raw == null) {
            return "";
        }
        String t = raw.trim();
        if (t.isEmpty() || "null".equalsIgnoreCase(t)) {
            return "";
        }
        for (String prefix : new String[]{"开往", "去往", "往", "->", "→"}) {
            if (t.startsWith(prefix)) {
                t = t.substring(prefix.length()).trim();
            }
        }
        if (t.endsWith("方向") && t.length() > 2) {
            t = t.substring(0, t.length() - 2).trim();
        }
        if (t.isEmpty()) {
            return "";
        }
        return shortStr(t, 20) + "方向";
    }

    private static final Pattern ALLOWED_LINE_SUFFIX = Pattern.compile(
            "(?:路|线|号线|外环|内环|环线|支线|区间|快车|高峰|专线|夜班|接驳)+");

    static boolean isRailLineName(String line) {
        if (line == null || line.isEmpty()) {
            return false;
        }
        return line.contains("地铁")
                || line.contains("号线")
                || line.contains("轻轨")
                || line.contains("云巴")
                || line.contains("有轨电车")
                || line.contains("单轨")
                || line.contains("磁浮")
                || line.contains("APM")
                || line.contains("快轨");
    }

    private static String normalizeLineName(String s) {
        String t = s.replaceAll("\\s+", "").trim();
        final String withoutParens = t.replaceAll("\\([^)]*\\)|（[^）]*）", "").trim();
        if (!withoutParens.isEmpty()) {
            t = withoutParens;
        }
        for (String prefix : new String[]{"轨道交通", "地铁", "公交"}) {
            if (t.startsWith(prefix) && t.length() > prefix.length()) {
                t = t.substring(prefix.length()).trim();
            }
        }
        final int subwayIdx = t.indexOf("地铁");
        if (subwayIdx > 0 && subwayIdx + 2 < t.length()) {
            t = t.substring(subwayIdx + 2).trim();
        }
        return t;
    }

    private static boolean sameLineName(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        final String na = normalizeLineName(a);
        final String nb = normalizeLineName(b);
        if (na.isEmpty() || nb.isEmpty()) {
            return false;
        }
        if (na.equals(nb)) {
            return true;
        }
        final String shorter = na.length() <= nb.length() ? na : nb;
        final String longer = na.length() <= nb.length() ? nb : na;
        if (!longer.startsWith(shorter)) {
            return false;
        }
        final String suffix = longer.substring(shorter.length());
        if (suffix.isEmpty()) {
            return true;
        }
        final char first = suffix.charAt(0);
        if ((first >= '0' && first <= '9')
                || (first >= 'a' && first <= 'z')
                || (first >= 'A' && first <= 'Z')) {
            return false;
        }
        return ALLOWED_LINE_SUFFIX.matcher(suffix).matches();
    }

    private static String shortStr(String s, int maxChars) {
        if (s == null) {
            return "";
        }
        final String t = s.trim();
        return t.length() <= maxChars ? t : t.substring(0, maxChars);
    }
}
