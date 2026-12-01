package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONException;
import org.json.JSONObject;

import dev.ohealth.bridge.Targets;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;

/** 将高德超级岛的可读导航提示映射为 6.11.10 的流体云兼容卡片。 */
public final class AmapFluidBridge {
    private static final String TAG = "OHealthBridge.Amap";
    private static final String AMAP = "com.autonavi.minimap";
    private static final String ROUTE_CHANNEL = "ROUTE_CHANNEL_ID";
    private static final String FOCUS_PARAM = "miui.focus.param";
    private static final String FOCUS_PICTURES = "miui.focus.pics";
    private static final int TURN_ICON_SIZE = 48;
    private static final String FIXED_TITLE = "高德导航";
    private static final int CARD_ID = 0x4f48424e;

    private final Method enqueue;
    private final Method post;
    private final Method remove;
    private final Class<?> transceiver;
    private final boolean enabled;
    private final FocusFluidCards focusCards;
    private boolean cleanupSubmitted;
    private String activeKey;
    private String lastTitle;
    private String lastDetail;
    private String lastSummary;
    private String lastTrip;
    private byte[] lastTurnIcon;
    private byte[] appIcon;
    private String lastConnectId;
    private boolean watchPending;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile int listenerGeneration;

    private AmapFluidBridge(Method enqueue, Method post, Method remove, Class<?> transceiver,
                            boolean enabled, boolean focusEnabled) {
        this.enqueue = enqueue;
        this.post = post;
        this.remove = remove;
        this.transceiver = transceiver;
        this.enabled = enabled;
        this.focusCards = new FocusFluidCards(focusEnabled, post, remove);
    }

    public static void install(boolean enabled, boolean focusEnabled) {
        if (Targets.gen() != Targets.GEN_611) {
            record("unsupported_health");
            return;
        }
        try {
            Class<?> injector = Xp.findClass(
                    "com.heytap.health.watch.notification.impl.fluid.external.a");
            Class<?> worker = Xp.findClass("com.heytap.health.watch.notification.impl.module.k");
            AmapFluidBridge bridge = new AmapFluidBridge(
                    Xp.findMethodExact(worker, "b", Runnable.class),
                    Xp.findMethodExact(injector, "a", Bundle.class),
                    Xp.findMethodExact(injector, "b", Bundle.class),
                    Xp.findClass("ig0.n"), enabled, focusEnabled);
            if (focusEnabled) {
                FocusFluidCards.hookNotificationLevel();
            }
            Class<?> listener = Xp.findClass(
                    "com.heytap.health.watch.commonnotification.HeytapNotificationListenerService");
            boolean posted = (enabled || focusEnabled) && Xp.hookMethod(listener, "onNotificationPosted",
                    new Class<?>[]{StatusBarNotification.class, NotificationListenerService.RankingMap.class},
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            bridge.notificationChanged((NotificationListenerService) chain.getThisObject(),
                                    (StatusBarNotification) chain.getArg(0), false);
                            return result;
                        }
                    });
            boolean removed = (enabled || focusEnabled) && Xp.hookMethod(listener, "onNotificationRemoved",
                    new Class<?>[]{StatusBarNotification.class}, new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            bridge.notificationChanged((NotificationListenerService) chain.getThisObject(),
                                    (StatusBarNotification) chain.getArg(0), true);
                            return result;
                        }
                    });
            boolean connected = Xp.hookMethod(listener, "onListenerConnected",
                    new Class<?>[0], new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            NotificationListenerService service =
                                    (NotificationListenerService) chain.getThisObject();
                            int generation = ++bridge.listenerGeneration;
                            bridge.replayActiveNavigation(service, generation, 0);
                            if (bridge.focusCards.needsReplay(service)) {
                                bridge.replayFocusCards(service, generation, 0);
                            }
                            return result;
                        }
                    });
            record("hooks posted=" + posted + " removed=" + removed + " connected=" + connected);
        } catch (Throwable t) {
            record("hook_failed " + t.getClass().getSimpleName());
        }
    }

    private void notificationChanged(Context context, StatusBarNotification sbn, boolean removed) {
        if (sbn == null) {
            return;
        }
        if (AMAP.equals(sbn.getPackageName())) {
            if (enabled) {
                updated(sbn, removed);
            }
        } else if (focusCards.accepts(sbn)) {
            queueFocus(new Runnable() {
                @Override
                public void run() {
                    try {
                        focusCards.apply(context, sbn, removed, readyConnectId());
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        recordFocusFailure(e);
                    }
                }
            });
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
                            String connection = readyConnectId();
                            if (connection == null) {
                                if (attempt < 14) {
                                    replayFocusCards(service, generation, attempt + 1);
                                }
                                return;
                            }
                            StatusBarNotification[] active = service.getActiveNotifications();
                            if (active != null) {
                                focusCards.replay(service, active, connection);
                            }
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            recordFocusFailure(e);
                        }
                    }
                });
            }
        }, 1500L);
    }

    private void queueFocus(Runnable work) {
        try {
            enqueue.invoke(null, work);
        } catch (ReflectiveOperationException e) {
            recordFocusFailure(e);
        }
    }

    private static void recordFocusFailure(Exception error) {
        Xp.log("OHealthBridge.Fluid", "card_failed " + error.getClass().getSimpleName());
        Diag.record("focus_fluid", "card_failed " + error.getClass().getSimpleName());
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
                    active = service.getActiveNotifications();
                } catch (RuntimeException e) {
                    return;
                }
                if (active == null) {
                    return;
                }
                for (StatusBarNotification notification : active) {
                    if (AMAP.equals(notification.getPackageName()) && notification.getNotification() != null
                            && ROUTE_CHANNEL.equals(notification.getNotification().getChannelId())) {
                        if (readyConnectId() != null || attempt == 9) {
                            record("replay_active_navigation");
                            updated(notification, false);
                        } else {
                            replayActiveNavigation(service, generation, attempt + 1);
                        }
                        return;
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
                        remove.invoke(null, cardIdentity());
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
        try {
            enqueue.invoke(null, new Runnable() {
                @Override
                public void run() {
                    try {
                        apply(sbn, removed);
                    } catch (Throwable t) {
                        Throwable cause = t.getCause() == null ? t : t.getCause();
                        record("card_failed " + cause.getClass().getSimpleName());
                    }
                }
            });
        } catch (ReflectiveOperationException t) {
            record("queue_failed " + t.getClass().getSimpleName());
        }
    }

    private void apply(StatusBarNotification sbn, boolean removed) throws Exception {
        String key = sbn.getKey();
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        String focus = extras == null ? null : extras.getString(FOCUS_PARAM);
        NavigationText nav = removed || focus == null ? null
                : NavigationText.read(focus, notification.category, notification.getChannelId(),
                        clean(extras.getCharSequence(Notification.EXTRA_TITLE)),
                        clean(extras.getCharSequence(Notification.EXTRA_TEXT)));
        if (nav == null) {
            if (key.equals(activeKey)) {
                remove.invoke(null, cardIdentity());
                activeKey = null;
                lastTitle = null;
                lastDetail = null;
                lastSummary = null;
                lastTrip = null;
                lastTurnIcon = null;
                record("remove_submitted");
            } else if (!removed && activeKey == null) {
                record(focus == null ? "amap_notification_without_focus"
                        : "focus_not_recognized_as_navigation");
            }
            return;
        }

        String connectId = readyConnectId();
        if (connectId == null) {
            lastConnectId = null;
            if (!watchPending) {
                watchPending = true;
                record("waiting_for_watch_transport");
            }
            return;
        }
        watchPending = false;
        String trip = formatRemaining(extras.getInt(AmapRouteSource.EXTRA_DISTANCE, -1),
                extras.getInt(AmapRouteSource.EXTRA_TIME, -1));
        byte[] turnIcon = readTurnIcon(extras, nav);
        if (connectId.equals(lastConnectId) && key.equals(activeKey)
                && nav.title.equals(lastTitle) && nav.detail.equals(lastDetail)
                && nav.summary.equals(lastSummary) && trip.equals(lastTrip)
                && Arrays.equals(turnIcon, lastTurnIcon)) {
            return;
        }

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
        byte[] logo = readAppIcon();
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
        post.invoke(null, payload);

        boolean first = activeKey == null;
        activeKey = key;
        lastTitle = nav.title;
        lastDetail = nav.detail;
        lastSummary = nav.summary;
        lastTrip = trip;
        lastTurnIcon = turnIcon;
        lastConnectId = connectId;
        record((first ? "post_submitted" : "update_submitted") + " app_icon=" + (logo != null) + " turn_icon=" + (turnIcon != null)
                + " route_metrics=" + !trip.isEmpty());
    }

    private String readyConnectId() {
        if (!Targets.isCurrentConnected()) {
            return null;
        }
        Object id = Xp.callMethod(Targets.managerApi(), "getCurrentConnectId");
        if (!(id instanceof String) || ((String) id).trim().isEmpty()) {
            return null;
        }
        // 6.11.10 的流体云发送器在设备能力初始化前会静默跳过卡片。
        Object converter = Xp.getStaticObjectField(transceiver, "c");
        return converter != null && Xp.getObjectField(converter, "a") != null
                ? (String) id : null;
    }

    static String formatRemaining(int meters, int seconds) {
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
        Bundle payload = new Bundle();
        payload.putString("sbn_package", AMAP);
        payload.putInt("sbn_id", CARD_ID);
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

    static final class NavigationText {
        private static final Pattern DIRECTION = Pattern.compile(
                "向右转|向左转|右转|左转|向右|向左|掉头|调头|直行");
        private static final Pattern DISTANCE = Pattern.compile(
                "[0-9]+(?:\\.[0-9]+)?\\s*(?:公里|千米|米|km|m)", Pattern.CASE_INSENSITIVE);

        final String title;
        final String detail;
        final String summary;
        final String icon;
        final String darkIcon;

        NavigationText(String title, String detail, String summary, String icon, String darkIcon) {
            this.title = title;
            this.detail = detail;
            this.summary = summary;
            this.icon = icon;
            this.darkIcon = darkIcon;
        }

        static NavigationText read(String focus, String category, String channel,
                                   String notificationTitle, String notificationText) {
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
                if (!navigation || title.isEmpty() || text.contains("导航已结束")
                        || text.contains("已结束导航") || text.contains("已退出导航")) {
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
            Matcher direction = DIRECTION.matcher(summary);
            String directionText = summary;
            if (!direction.find()) {
                direction = DIRECTION.matcher(title);
                if (!direction.find()) {
                    return summary;
                }
                directionText = title;
            }

            String label;
            switch (direction.group()) {
                case "向右转":
                case "向右":
                case "右转":
                    label = "右转";
                    break;
                case "向左转":
                case "向左":
                case "左转":
                    label = "左转";
                    break;
                case "掉头":
                case "调头":
                    label = "掉头";
                    break;
                case "直行":
                    label = "直行";
                    break;
                default:
                    return summary;
            }
            Matcher distance = DISTANCE.matcher(directionText);
            return distance.find() ? label + " " + distance.group() : label;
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
