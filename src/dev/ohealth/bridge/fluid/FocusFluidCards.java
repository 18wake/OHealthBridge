/* Scene routing and notification-level handling adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;

/** 管理扩展流体云卡片，只在 OPPO 健康的通知工作线程上调用。 */
final class FocusFluidCards {
    private static final String PROXY = "com.miui.personalassistant";
    private static final String PREFS = "ohealth_bridge_focus_cards";

    private final boolean enabled;
    private final Method post;
    private final Method remove;
    private final Map<String, Card> cards = new HashMap<>();
    private Method supportApp;

    FocusFluidCards(boolean enabled, Method post, Method remove) {
        this.enabled = enabled;
        this.post = post;
        this.remove = remove;
    }

    boolean accepts(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        return enabled && !"com.autonavi.minimap".equals(pkg) && !"com.heytap.health".equals(pkg)
                && !"dev.ohealth.bridge".equals(pkg);
    }

    boolean needsReplay(Context context) {
        return enabled || !prefs(context).getAll().isEmpty();
    }

    void apply(Context context, StatusBarNotification sbn, boolean removed, String connection)
            throws ReflectiveOperationException {
        if (!accepts(sbn) || connection == null) {
            return;
        }
        String id = cardId(sbn);
        SharedPreferences prefs = prefs(context);
        Notification n = sbn.getNotification();
        String pkg = sbn.getPackageName();
        boolean baidu = BaiduTransitHook.BAIDU_MAP_PKG.equals(pkg);
        if (removed && baidu && n != null && (n.flags & Notification.FLAG_ONGOING_EVENT) != 0
                && n.extras != null && !FluidTemplateRouter.isBaiduTaxiNotification(
                        AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_TITLE)),
                        AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_TEXT)))) {
            BaiduTransitBridge.onBaiduOngoingNotificationRemoved(context.getClassLoader());
        }
        if (removed || n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || n.visibility == Notification.VISIBILITY_SECRET) {
            withdraw(prefs, id);
            return;
        }

        boolean proxy = PROXY.equals(pkg);
        if (!proxy && !supports(pkg)) {
            withdraw(prefs, id);
            return;
        }
        HyperOsFocusParser.FocusData focus = HyperOsFocusParser.parse(sbn, context);
        boolean fromFocus = focus != null;
        boolean ongoingBaidu = baidu && (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
        if ((focus == null && !ongoingBaidu) || (focus != null && focus.cancelled)) {
            withdraw(prefs, id);
            return;
        }
        if (focus == null) {
            focus = FluidNotificationContent.ongoingContent(sbn, context);
        }

        String[] body = FluidNotificationContent.text(n, focus);
        if (baidu && BaiduTransitBridge.isActive()
                && !FluidTemplateRouter.isBaiduTaxiNotification(body[0], body[1])) {
            withdraw(prefs, id);
            return;
        }
        if (body[0].isEmpty() && body[1].isEmpty()) {
            withdraw(prefs, id);
            return;
        }
        String target = proxy ? targetForProxy(body[0] + " " + body[1]) : pkg;
        if (target == null || (proxy && !supports(target))) {
            withdraw(prefs, id);
            return;
        }

        byte[] icon = appIcon(context, target.indexOf(':') < 0 ? target : pkg);
        byte[] picture = focus != null && focus.mainIconPng != null ? focus.mainIconPng
                : FluidNotificationContent.iconPng(context, n.getLargeIcon());
        FluidTemplateSpec spec = FluidTemplateRouter.route(target, body[0], body[1], icon, picture, focus);
        if (spec == null || (!fromFocus && "common".equals(spec.sceneName))) {
            withdraw(prefs, id);
            return;
        }

        int fingerprint = progressFingerprint(focus, body, spec, picture);
        Card previous = cards.get(id);
        if (previous != null && target.equals(previous.pkg) && connection.equals(previous.connection)
                && fingerprint == previous.fingerprint) {
            return;
        }
        String stored = prefs.getString(id, null);
        if (stored != null && !target.equals(stored)) {
            withdraw(prefs, id);
        }
        int alert = shouldAlert(!target.equals(stored), previous, spec) ? 1 : 0;
        post.invoke(null, FluidCardPayload.build(target, body[0], body[1], spec, Integer.parseInt(id), alert));
        cards.put(id, new Card(target, connection, fingerprint, spec));
        prefs.edit().putString(id, target).apply();
        record("sent " + spec.sceneName);
    }

    void removeBaiduNavigationCards(Context context) throws ReflectiveOperationException {
        SharedPreferences prefs = prefs(context);
        for (Map.Entry<String, Card> entry : new HashMap<>(cards).entrySet()) {
            Card card = entry.getValue();
            if (BaiduTransitHook.BAIDU_MAP_PKG.equals(card.pkg) && !"taxi-2step".equals(card.scene)) {
                withdraw(prefs, entry.getKey());
            }
        }
    }

    void replay(Context context, StatusBarNotification[] active, String connection)
            throws ReflectiveOperationException {
        SharedPreferences prefs = prefs(context);
        Set<String> liveIds = new HashSet<>();
        if (enabled) {
            for (StatusBarNotification sbn : active) {
                if (!accepts(sbn)) {
                    continue;
                }
                liveIds.add(cardId(sbn));
                try {
                    apply(context, sbn, false, connection);
                } catch (RuntimeException | ReflectiveOperationException e) {
                    record("replay_card_failed " + e.getClass().getSimpleName());
                }
            }
        }
        for (String id : prefs.getAll().keySet()) {
            if (!liveIds.contains(id)) {
                withdraw(prefs, id);
            }
        }
    }

    private static boolean shouldAlert(boolean first, Card previous, FluidTemplateSpec spec) {
        if (first || previous == null) {
            return first;
        }
        if (!"navigation".equals(spec.sceneName)) {
            return previous.stage != spec.stateFingerprint;
        }
        if (spec.navOffRoute) {
            return !previous.navOffRoute;
        }
        return !previous.navOffRoute && previous.navAngle == spec.navAngle
                && previous.navMeters >= 0 && spec.navMeters >= 0
                && spec.navMeters <= previous.navMeters + 30 && spec.navBucket > previous.navBucket;
    }

    private static String cardId(StatusBarNotification sbn) {
        return String.valueOf(0x60000000 | (sbn.getKey().hashCode() & 0x1fffffff));
    }

    private void withdraw(SharedPreferences prefs, String id) throws ReflectiveOperationException {
        String pkg = prefs.getString(id, null);
        if (pkg == null) {
            return;
        }
        Bundle payload = new Bundle();
        payload.putString("sbn_package", pkg);
        payload.putInt("sbn_id", Integer.parseInt(id));
        remove.invoke(null, payload);
        prefs.edit().remove(id).apply();
        cards.remove(id);
        record("removed");
    }

    private boolean supports(String pkg) throws ReflectiveOperationException {
        if (supportApp == null) {
            Class<?> center = Xp.findClass("com.heytap.health.watch.notification.impl.fluid.j");
            supportApp = Xp.findMethodExact(center, "f", String.class);
        }
        return supportApp.invoke(null, pkg) != null;
    }

    static String targetForProxy(String text) {
        if (!FluidTemplateRouter.extractPickupCode(text).isEmpty()) {
            return "com.heytap.health:pickup";
        }
        if (text.contains("航班") || text.contains("登机口") || text.contains("值机")) {
            return "com.umetrip.android.msky.app";
        }
        if (text.contains("12306") || text.contains("高铁") || text.contains("车厢") || text.contains("检票口")) {
            return "com.MobileTicket";
        }
        if (text.contains("快递") || text.contains("驿站") || text.contains("派送") || text.contains("揽收")) {
            return "com.heytap.health:express";
        }
        if (text.contains("饿了么")) {
            return "me.ele";
        }
        if (text.contains("美团") || text.contains("外卖") || text.contains("骑手")) {
            return "com.sankuai.meituan.takeoutnew";
        }
        if (text.contains("滴滴") || text.contains("网约车") || text.contains("接驾")) {
            return "com.sdu.didi.psnger";
        }
        return null;
    }

    private static byte[] appIcon(Context context, String pkg) {
        try {
            return FluidNotificationContent.drawableToPng(context.getPackageManager().getApplicationIcon(pkg));
        } catch (PackageManager.NameNotFoundException ignored) {
            return null;
        }
    }

    private static int progressFingerprint(HyperOsFocusParser.FocusData focus, String[] body,
                                           FluidTemplateSpec spec, byte[] picture) {
        int progress = focus == null ? -1 : focus.progress;
        int slider = focus == null ? 0 : Arrays.hashCode(focus.progressIconPng);
        return Objects.hash(body[0], body[1], spec.sceneName, spec.stateFingerprint, progress,
                Arrays.hashCode(picture), slider);
    }

    static void hookNotificationLevel() {
        try {
            Method convert = Xp.findMethodExact(Xp.findClass("jg0.f"), "f",
                    Xp.findClass("com.heytap.health.watch.notification.HealthNotificationBean"),
                    Bundle.class, Xp.findClass("com.heytap.health.watch.notification.ParsedNotificationProto$Builder"));
            boolean hooked = Xp.hookMethod(convert, new Xp.MethodHook() {
                @Override
                protected Object before(io.github.libxposed.api.XposedInterface.Chain chain) {
                    Bundle data = (Bundle) chain.getArg(1);
                    if (data != null && data.containsKey(FluidCardPayload.NOTIFY_LEVEL_KEY)) {
                        data.putInt("KEY_NOTIFY_LEVEL", data.getInt(FluidCardPayload.NOTIFY_LEVEL_KEY));
                    }
                    return PROCEED;
                }
            });
            record("notify_level_hook=" + hooked);
        } catch (ReflectiveOperationException e) {
            record("notify_level_hook=false");
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void record(String status) {
        Xp.log("OHealthBridge.Fluid", status);
        Diag.record("focus_fluid", status);
    }

    private static final class Card {
        final String pkg;
        final String connection;
        final int fingerprint;
        final int stage;
        final String scene;
        final int navAngle;
        final int navMeters;
        final int navBucket;
        final boolean navOffRoute;

        Card(String pkg, String connection, int fingerprint, FluidTemplateSpec spec) {
            this.pkg = pkg;
            this.connection = connection;
            this.fingerprint = fingerprint;
            this.stage = spec.stateFingerprint;
            this.scene = spec.sceneName;
            this.navAngle = spec.navAngle;
            this.navMeters = spec.navMeters;
            this.navBucket = spec.navBucket;
            this.navOffRoute = spec.navOffRoute;
        }
    }
}
