package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.fluid.ExpressPickupData.Result;
import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;
import dev.ohealth.bridge.miums.ExpressPickupStandardTree;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.UmsChannel;
import dev.ohealth.bridge.miums.UmsRenderHook;
import io.github.libxposed.api.XposedInterface;

/**
 * 快递取件码自建 Standard 模板（536878933）的多实例 Android 通道适配器。
 *
 * <p>最多同时维护 4 张独立的取件码卡片（slot 0..3），按通知 key 绑定槽位，
 * 并把超级岛图标（{@code focus.mainIconPng}）经由 {@code ui_data.islandIconB64}
 * 透传给手表端 {@link ExpressPickupStandardTree}。</p>
 */
public final class ExpressPickupChannel {
    private static final String TAG = "OHealthBridge.ExpressPickup";
    private static final String PERSONAL_ASSISTANT_PROXY = "com.miui.personalassistant";
    private static final String VOICE_ASSIST_PROXY = "com.miui.voiceassist";
    static final int SLOT_COUNT = 4;
    static final int MAX_PENDING_ATTEMPTS = TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS;
    static final long RETRY_DELAY_MS = TaobaoSeedlingPolicy.RETRY_DELAY_MS;
    private static final int MAX_RAW_ICON_BYTES = 24000;
    private static final int MAX_ICON_DIM = 70;

    private static volatile boolean sRegistered;
    private static long eventEpoch;

    private static final UmsChannel CHANNEL = UmsChannel.of(ExpressPickupData.SERVICE_ID);
    private static final SlotTable SLOTS = new SlotTable(SLOT_COUNT);
    private static final byte[][] SLOT_ICONS = new byte[SLOT_COUNT][];
    private static final String[] SLOT_CODES = new String[SLOT_COUNT];
    private static final int[] SLOT_QUALITY = new int[SLOT_COUNT];
    @SuppressWarnings("unchecked")
    private static final Set<String>[] SLOT_ALIAS_KEYS = new Set[SLOT_COUNT];
    private static final boolean[] SLOT_PENDING_VIBRATE = new boolean[SLOT_COUNT];
    @SuppressWarnings("unchecked")
    private static final TaobaoSeedlingPolicy<Result>[] POLICIES =
            new TaobaoSeedlingPolicy[SLOT_COUNT];

    static {
        for (int i = 0; i < SLOT_COUNT; i++) {
            final int slot = i;
            SLOT_ALIAS_KEYS[i] = new HashSet<String>();
            POLICIES[i] = new TaobaoSeedlingPolicy<Result>(new TaobaoSeedlingPolicy.Publisher<Result>() {
                @Override public int publish(String key, Result data, String fingerprint) {
                    if (!CHANNEL.isReady(slot)) {
                        return TaobaoSeedlingPolicy.NOT_READY;
                    }
                    CHANNEL.setNotificationKey(slot, key);
                    boolean vibrate = SLOT_PENDING_VIBRATE[slot];
                    SLOT_PENDING_VIBRATE[slot] = false;
                    boolean accepted = CHANNEL.publish(slot,
                            data.json, fingerprint, "express pickup slot=" + slot, vibrate);
                    return accepted && !CHANNEL.hasPendingWrite(slot)
                            ? TaobaoSeedlingPolicy.PUBLISHED
                            : TaobaoSeedlingPolicy.PENDING;
                }

                @Override public void clear() {
                    SLOT_PENDING_VIBRATE[slot] = false;
                    CHANNEL.clear(slot);
                }
            });
        }
    }

    /** Pure-Java multi-slot ownership table (unit-testable on desktop JVM). */
    static final class SlotTable {
        final String[] keys;
        final long[] postTimes;

        SlotTable(int count) {
            keys = new String[count];
            postTimes = new long[count];
        }

        int find(String key) {
            if (key == null || key.isEmpty()) return -1;
            for (int i = 0; i < keys.length; i++) {
                if (key.equals(keys[i])) return i;
            }
            return -1;
        }

        int allocate(String key, long postTime) {
            int existing = find(key);
            if (existing >= 0) {
                postTimes[existing] = postTime;
                return existing;
            }
            for (int i = 0; i < keys.length; i++) {
                if (keys[i] == null) {
                    keys[i] = key;
                    postTimes[i] = postTime;
                    return i;
                }
            }
            int oldest = 0;
            for (int i = 1; i < keys.length; i++) {
                if (postTimes[i] < postTimes[oldest]) {
                    oldest = i;
                }
            }
            if (postTime < postTimes[oldest]) {
                return -1;
            }
            keys[oldest] = key;
            postTimes[oldest] = postTime;
            return oldest;
        }

        void release(int slot) {
            if (slot < 0 || slot >= keys.length) return;
            keys[slot] = null;
            postTimes[slot] = 0L;
        }

        void touch(int slot, long postTime) {
            if (slot < 0 || slot >= keys.length) return;
            if (postTime > postTimes[slot]) {
                postTimes[slot] = postTime;
            }
        }
    }

    private ExpressPickupChannel() {
    }

    static boolean handle(Context context, StatusBarNotification sbn) {
        synchronized (ExpressPickupChannel.class) {
            return handleLocked(context, sbn, true);
        }
    }

    static boolean isConfirmedExpressPickup(Context context, StatusBarNotification sbn) {
        if (context == null || sbn == null
                || !ExpressPickupData.isCandidatePackage(sbn.getPackageName())) {
            return false;
        }
        final Notification notification;
        try {
            notification = sbn.getNotification();
        } catch (Throwable ignored) {
            return false;
        }
        if (notification == null
                || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || notification.visibility == Notification.VISIBILITY_SECRET) {
            return false;
        }
        if (VOICE_ASSIST_PROXY.equals(sbn.getPackageName())
                && isTransientVoiceAssistState(notification.extras)) {
            return false;
        }
        String[] body = extractText(notification);
        FocusData privateFocus = parseSafely(sbn, context);
        FocusData publicFocus = notification.publicVersion != null
                ? parsePublicSafely(notification.publicVersion, context, sbn.getPackageName())
                : null;
        return ExpressPickupData.isExpressPickup(sbn.getPackageName(), privateFocus, body[0], body[1])
                || (publicFocus != null && ExpressPickupData.isExpressPickup(
                        sbn.getPackageName(), publicFocus, body[0], body[1]));
    }

    private static boolean handleLocked(Context context, StatusBarNotification sbn,
                                        boolean bumpEpoch) {
        if (context == null || sbn == null
                || !ExpressPickupData.isCandidatePackage(sbn.getPackageName())) {
            return false;
        }
        final String key = sbn.getKey();
        if (key == null || key.isEmpty()) {
            return false;
        }
        final String pkg = sbn.getPackageName();
        final long postTime = sbn.getPostTime();
        final Notification notification;
        try {
            notification = sbn.getNotification();
        } catch (Throwable ignored) {
            return false;
        }
        if (notification == null
                || (notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0
                || notification.visibility == Notification.VISIBILITY_SECRET) {
            return releaseOwnedSlotLocked(key, postTime, bumpEpoch);
        }
        if (VOICE_ASSIST_PROXY.equals(pkg)
                && isTransientVoiceAssistState(notification.extras)) {
            return false;
        }

        String[] body = extractText(notification);
        FocusData focus = parseSafely(sbn, context);
        int existingSlot = SLOTS.find(key);
        byte[] icon = extractIcon(context, pkg, notification, focus,
                existingSlot >= 0 ? SLOT_ICONS[existingSlot] : null);
        byte[] rawProduct = (focus != null && focus.productRawPng != null && focus.productRawPng.length > 0)
                ? focus.productRawPng : null;

        Result data;
        if (notification.visibility == Notification.VISIBILITY_PRIVATE) {
            FocusData publicFocus = notification.publicVersion != null
                    ? parsePublicSafely(notification.publicVersion, context, pkg)
                    : null;
            if (icon == null && publicFocus != null && publicFocus.mainIconPng != null) {
                icon = normalizeIconPng(publicFocus.mainIconPng);
            }
            if (rawProduct == null && publicFocus != null
                    && publicFocus.productRawPng != null && publicFocus.productRawPng.length > 0) {
                rawProduct = publicFocus.productRawPng;
            }
            if (icon == null && rawProduct != null) {
                icon = normalizeIconPng(rawProduct);
            }
            byte[] cardIcon = padIconForMultiTexts(icon);
            data = ExpressPickupData.buildPrivateWithCardIcon(
                    focus, publicFocus, body[0], body[1], pkg, key,
                    System.currentTimeMillis(), icon, cardIcon);
        } else if (focus != null && focus.cancelled) {
            return releaseOwnedSlotLocked(key, postTime, bumpEpoch);
        } else {
            if (icon == null && rawProduct != null) {
                icon = normalizeIconPng(rawProduct);
            }
            byte[] cardIcon = padIconForMultiTexts(icon);
            data = ExpressPickupData.buildWithCardIcon(
                    focus, body[0], body[1], pkg, key, System.currentTimeMillis(),
                    icon, cardIcon);
        }

        if (data == null) {
            return releaseOwnedSlotLocked(key, postTime, bumpEpoch);
        }
        String normCode = normalizeCode(data.pickupCode);
        int quality = computeQuality(focus, icon, rawProduct, data.station);
        if (existingSlot < 0 && !data.ended && !normCode.isEmpty()) {
            int sameCodeSlot = findSlotByCodeLocked(normCode);
            if (sameCodeSlot >= 0) {
                SLOT_ALIAS_KEYS[sameCodeSlot].add(key);
                if (quality < SLOT_QUALITY[sameCodeSlot]) {
                    return true;
                }
                String prevKey = SLOTS.keys[sameCodeSlot];
                if (prevKey != null && !prevKey.isEmpty()) {
                    SLOT_ALIAS_KEYS[sameCodeSlot].add(prevKey);
                }
                long effectivePostTime = Math.max(postTime, SLOTS.postTimes[sameCodeSlot] + 1L);
                SLOTS.keys[sameCodeSlot] = key;
                SLOTS.postTimes[sameCodeSlot] = effectivePostTime;
                if (icon != null && icon.length > 0) {
                    SLOT_ICONS[sameCodeSlot] = icon;
                }
                SLOT_CODES[sameCodeSlot] = data.pickupCode;
                SLOT_QUALITY[sameCodeSlot] = quality;
                if (bumpEpoch) bumpEventEpochLocked();
                return POLICIES[sameCodeSlot].handleFlash(key, effectivePostTime,
                        new TaobaoSeedlingPolicy.Frame<Result>(data, data.fingerprint, data.ended));
            }
        }
        int slot = SLOTS.allocate(key, postTime);
        if (slot < 0) {
            return false;
        }
        if (existingSlot != slot) {
            // Reassigning an evicted slot: clear previous owner icon and code before storing new one.
            SLOT_ICONS[slot] = null;
            SLOT_CODES[slot] = null;
            SLOT_QUALITY[slot] = 0;
            SLOT_ALIAS_KEYS[slot].clear();
        }
        SLOT_ALIAS_KEYS[slot].add(key);
        if (icon != null && icon.length > 0) {
            SLOT_ICONS[slot] = icon;
        }
        boolean newLiveCard = !data.ended
                && (existingSlot != slot || SLOT_CODES[slot] == null
                || !SLOT_CODES[slot].equals(data.pickupCode));
        SLOT_CODES[slot] = data.pickupCode;
        SLOT_QUALITY[slot] = quality;
        if (newLiveCard && !CompatFluidChannel.hasActiveCode(normCode)) {
            SLOT_PENDING_VIBRATE[slot] = true;
        }
        if (newLiveCard) {
            Xp.log(TAG, "slot=" + slot + " icon=" + byteLen(icon) + " d19=off");
        }
        if (bumpEpoch) bumpEventEpochLocked();
        return POLICIES[slot].handleFlash(key, postTime,
                new TaobaoSeedlingPolicy.Frame<Result>(data, data.fingerprint, data.ended));
    }

    private static boolean releaseOwnedSlotLocked(String key, long postTime, boolean bumpEpoch) {
        int slot = SLOTS.find(key);
        if (slot < 0) {
            for (int i = 0; i < SLOT_COUNT; i++) {
                SLOT_ALIAS_KEYS[i].remove(key);
            }
            return false;
        }
        boolean lost = POLICIES[slot].handleLost(key, postTime);
        SLOTS.release(slot);
        clearSlotStateLocked(slot);
        if (bumpEpoch && lost) bumpEventEpochLocked();
        return lost;
    }

    private static void clearSlotStateLocked(int slot) {
        SLOT_ICONS[slot] = null;
        SLOT_CODES[slot] = null;
        SLOT_QUALITY[slot] = 0;
        SLOT_ALIAS_KEYS[slot].clear();
    }

    private static int findSlotByCodeLocked(String normCode) {
        if (normCode == null || normCode.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (SLOTS.keys[i] != null && normCode.equals(normalizeCode(SLOT_CODES[i]))) {
                return i;
            }
        }
        return -1;
    }

    static String normalizeCode(String code) {
        if (code == null) {
            return "";
        }
        String trimmed = code.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        return trimmed.replaceAll("\\s+", "").toUpperCase(java.util.Locale.US);
    }

    static int computeQuality(FocusData focus, byte[] icon, byte[] rawProduct, String station) {
        int score = 0;
        if (focus != null) {
            if (focus.isMemoryBusiness()) {
                score += 4;
            }
            score += 2;
        }
        if (icon != null && icon.length > 0) {
            score += 2;
        }
        if (rawProduct != null && rawProduct.length > 0) {
            score += 1;
        }
        if (station != null && !station.isEmpty()) {
            score += 1;
        }
        return score;
    }

    static boolean hasActiveCode(String normalizedCode) {
        if (normalizedCode == null || normalizedCode.isEmpty()) {
            return false;
        }
        synchronized (ExpressPickupChannel.class) {
            return findSlotByCodeLocked(normalizedCode) >= 0;
        }
    }

    static String activeCodeForKey(String key) {
        if (key == null || key.isEmpty()) {
            return "";
        }
        synchronized (ExpressPickupChannel.class) {
            int slot = SLOTS.find(key);
            if (slot >= 0) {
                return normalizeCode(SLOT_CODES[slot]);
            }
            for (int i = 0; i < SLOT_COUNT; i++) {
                if (SLOTS.keys[i] != null && SLOT_ALIAS_KEYS[i].contains(key)) {
                    return normalizeCode(SLOT_CODES[i]);
                }
            }
        }
        return "";
    }

    static final class ReplayResult {
        final Set<String> handled;
        final Throwable failure;
        final long epoch;

        ReplayResult(Set<String> handled, Throwable failure, long epoch) {
            this.handled = handled;
            this.failure = failure;
            this.epoch = epoch;
        }
    }

    static long pendingVersion() {
        synchronized (ExpressPickupChannel.class) {
            long combined = 0L;
            for (int i = 0; i < SLOT_COUNT; i++) {
                long v = POLICIES[i].pendingVersion();
                if (v != 0L) {
                    combined = combined * 31L + (v + i + 1L);
                }
            }
            return combined;
        }
    }

    static boolean retryPending(long version) {
        boolean anyPending = false;
        synchronized (ExpressPickupChannel.class) {
            for (int i = 0; i < SLOT_COUNT; i++) {
                long sv = POLICIES[i].pendingVersion();
                if (sv != 0L && POLICIES[i].retryPending(sv)) {
                    anyPending = true;
                }
            }
        }
        return anyPending;
    }

    static boolean remove(Context context, String key) {
        synchronized (ExpressPickupChannel.class) {
            int slot = SLOTS.find(key);
            if (slot < 0) {
                boolean removedAlias = false;
                for (int i = 0; i < SLOT_COUNT; i++) {
                    if (SLOT_ALIAS_KEYS[i].remove(key)) {
                        removedAlias = true;
                    }
                }
                return removedAlias;
            }
            bumpEventEpochLocked();
            POLICIES[slot].remove(key);
            SLOTS.release(slot);
            clearSlotStateLocked(slot);
            return true;
        }
    }

    static synchronized long eventEpoch() {
        return eventEpoch;
    }

    static boolean runIfEpochCurrent(long epoch, Runnable work) {
        synchronized (ExpressPickupChannel.class) {
            if (epoch != eventEpoch) {
                return false;
            }
            work.run();
            return true;
        }
    }

    private static void bumpEventEpochLocked() {
        eventEpoch++;
    }

    static ReplayResult replaySnapshot(Context context, StatusBarNotification[] active,
                                       long capturedEpoch) {
        synchronized (ExpressPickupChannel.class) {
            if (capturedEpoch != eventEpoch) {
                return null;
            }
            Set<String> keys = new HashSet<String>();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn != null && sbn.getKey() != null) {
                        keys.add(sbn.getKey());
                    }
                }
            }
            for (int i = 0; i < SLOT_COUNT; i++) {
                POLICIES[i].reconcileReplay(keys);
                if (SLOTS.keys[i] != null && !keys.contains(SLOTS.keys[i])) {
                    SLOTS.release(i);
                    clearSlotStateLocked(i);
                }
            }
            Set<String> handled = new HashSet<String>();
            Throwable failure = null;
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    if (sbn == null || sbn.getKey() == null
                            || !ExpressPickupData.isCandidatePackage(sbn.getPackageName())) {
                        continue;
                    }
                    try {
                        if (handleLocked(context, sbn, false)) {
                            handled.add(sbn.getKey());
                        }
                    } catch (Throwable t) {
                        if (failure == null) {
                            failure = t;
                        }
                    }
                }
            }
            return new ReplayResult(handled, failure, eventEpoch);
        }
    }

    public static synchronized void install(ClassLoader cl, XposedInterface xp) {
        if (!sRegistered) {
            sRegistered = true;
            NavigationTransport.registerHook(
                    ExpressPickupData.SERVICE_ID,
                    ExpressPickupData.DATA_SOURCE_PKG,
                    new UmsRenderHook.Adapter() {
                        @Override public void onSeedlingTree(Object seedlingUIData, boolean isTransit) {
                            captureTreeC2(seedlingUIData);
                        }

                        @Override public void onWatchOutput(Bundle data, boolean isTransit) {
                            applyWatchOutput(data, true);
                        }

                        @Override public void onConvertBundle(Bundle data) {
                            applyWatchOutput(data, false);
                        }

                        @Override public boolean matchesBundle(Object bean, Bundle data) {
                            return isExpressSeedlingBundle(bean, data);
                        }
                    }, true);
        }
    }

    private static boolean isExpressSeedlingBundle(Object bean, Bundle b) {
        if (b == null) return false;
        if (ExpressPickupData.SERVICE_ID.equals(b.getString("KEY_SERVICE_ID", ""))) return true;
        String pkg = b.getString("KEY_DATA_SOURCE_PKG", "");
        if ((pkg == null || pkg.isEmpty()) && bean != null) {
            try {
                final Object pkgObj = bean.getClass().getMethod("getPackageName").invoke(bean);
                if (pkgObj != null) pkg = String.valueOf(pkgObj);
            } catch (Throwable ignored) {
            }
        }
        return ExpressPickupData.DATA_SOURCE_PKG.equals(pkg);
    }

    private static void applyWatchOutput(Bundle data, boolean fromTransport) {
        if (data == null) return;
        data.putString("KEY_TYPES", "center:multi-texts");
        data.putBoolean("KEY_NOTIFY_FORCE_SHOW", true);
        data.putInt("F1_COLOR", ExpressPickupStandardTree.BG_COLOR_START);
        data.putInt("F1_COLOR_START", ExpressPickupStandardTree.BG_COLOR_START);
        data.putInt("F1_COLOR_END", ExpressPickupStandardTree.BG_COLOR_END);
        data.remove("B");
        MiumsCompatBridge.pruneAccessCodeBundle(data);
        ensureMultiTextsBottomRow(data);
    }

    private static void captureTreeC2(Object seedlingUIData) {
        if (seedlingUIData == null) return;
        try {
            Object root = seedlingUIData.getClass().getMethod("getRootNode").invoke(seedlingUIData);
            if (root == null) return;
            Object children = root.getClass().getMethod("getChildren").invoke(root);
            if (!(children instanceof Iterable<?>)) return;
            String b1 = null;
            String c25 = null;
            for (Object node : (Iterable<?>) children) {
                if (node == null) continue;
                Object levelObj = node.getClass().getMethod("getLevel").invoke(node);
                if (levelObj == null) continue;
                String level = String.valueOf(levelObj);
                if (!"B1".equals(level) && !"C25".equals(level)) continue;
                Object props = node.getClass().getMethod("getProps").invoke(node);
                if (!(props instanceof Map<?, ?>)) continue;
                Object textObj = ((Map<?, ?>) props).get("text");
                if (textObj == null) continue;
                if ("B1".equals(level)) b1 = String.valueOf(textObj);
                else if ("C25".equals(level)) c25 = String.valueOf(textObj);
            }
            if (b1 != null && c25 != null) {
                ExpressPickupStandardTree.rememberC2(b1, c25);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 确保 {@code center:multi-texts} 底部全宽行 {@code C25} 显示完整驿站名，
     * 保留 {@code C2}（手表端右上第二行），并移除 {@code C1}/{@code C3}/{@code B4}
     * （防止 OPPO 健康 {@code g0#j} 把 {@code C2} 覆写为 {@code "取件点:" + C1}、
     * 右上多出第三行或把 {@code C25} 压缩为 180px）。
     */
    private static void ensureMultiTextsBottomRow(Bundle data) {
        try {
            ArrayList<Parcelable> texts = data.getParcelableArrayList("KEY_TEXTS");
            if (texts == null || texts.isEmpty()) return;
            String b1Text = null;
            Object b1Item = null;
            int c25Index = -1;
            for (int i = texts.size() - 1; i >= 0; i--) {
                Object item = texts.get(i);
                if (item == null) continue;
                Object lvl = item.getClass().getMethod("getLevel").invoke(item);
                if ("C1".equals(lvl) || "C3".equals(lvl) || "B4".equals(lvl)) {
                    texts.remove(i);
                    continue;
                }
                if ("B1".equals(lvl) && b1Item == null) {
                    b1Item = item;
                    Object txt = item.getClass().getMethod("getText").invoke(item);
                    b1Text = txt == null ? null : String.valueOf(txt);
                }
            }
            for (int i = 0; i < texts.size(); i++) {
                Object item = texts.get(i);
                if (item == null) continue;
                Object lvl = item.getClass().getMethod("getLevel").invoke(item);
                if ("C25".equals(lvl)) {
                    c25Index = i;
                    break;
                }
            }
            String desiredBottom = ExpressPickupStandardTree.lookupC2(b1Text);
            if (desiredBottom == null || desiredBottom.isEmpty() || b1Item == null) return;
            Class<?> cls = b1Item.getClass();
            Constructor<?> ctor = cls.getConstructor(String.class, String.class, int.class,
                    long.class, boolean.class, int.class, int.class, ArrayList.class);
            Object fixed = ctor.newInstance(desiredBottom, "C25",
                    ExpressPickupStandardTree.C2_COLOR, 0L, false,
                    0, 0, new ArrayList<Object>());
            if (fixed instanceof Parcelable) {
                if (c25Index >= 0) {
                    texts.set(c25Index, (Parcelable) fixed);
                } else {
                    texts.add((Parcelable) fixed);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] loadIconPng(Context context, String pkg, Icon icon) {
        if (context == null || icon == null) return null;
        byte[] direct = FluidNotificationContent.iconPng(context, icon);
        if (direct != null && direct.length > 0) return direct;
        if (pkg != null && !pkg.isEmpty()) {
            try {
                Context pkgCtx = context.createPackageContext(pkg, Context.CONTEXT_IGNORE_SECURITY);
                byte[] fromPkg = FluidNotificationContent.iconPng(pkgCtx, icon);
                if (fromPkg != null && fromPkg.length > 0) return fromPkg;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static byte[] extractIcon(Context context, String pkg, Notification notification,
                                      FocusData focus, byte[] cached) {
        if (focus != null && focus.mainIconPng != null && focus.mainIconPng.length > 0) {
            byte[] normalized = normalizeIconPng(focus.mainIconPng);
            if (normalized != null) return normalized;
        }
        if (cached != null && cached.length > 0) {
            return cached;
        }
        if (context != null && notification != null) {
            try {
                byte[] large = loadIconPng(context, pkg, notification.getLargeIcon());
                if (large != null && large.length > 0) {
                    byte[] normalized = normalizeIconPng(large);
                    if (normalized != null) return normalized;
                }
            } catch (Throwable ignored) {
            }
            try {
                byte[] small = loadIconPng(context, pkg, notification.getSmallIcon());
                if (small != null && small.length > 0) {
                    byte[] normalized = normalizeIconPng(small);
                    if (normalized != null) return normalized;
                }
            } catch (Throwable ignored) {
            }
            if (!PERSONAL_ASSISTANT_PROXY.equals(pkg) && !VOICE_ASSIST_PROXY.equals(pkg)) {
                try {
                    byte[] app = FluidNotificationContent.drawableToPng(
                            context.getPackageManager().getApplicationIcon(pkg));
                    if (app != null && app.length > 0) {
                        byte[] normalized = normalizeIconPng(app);
                        if (normalized != null) return normalized;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static int byteLen(byte[] data) {
        return data == null ? 0 : data.length;
    }

    /**
     * 将 D1 卡片图标放入 84×84 透明画布（内部 logo 缩放到 66×66，置于 y=4..70），
     * 底部预留 14px 透明缓冲，防止手表端 res/U0.xml 在上方行高度 75px 时裁切圆形图标下边缘。
     */
    private static byte[] padIconForMultiTexts(byte[] iconPng) {
        if (iconPng == null || iconPng.length == 0) return null;
        final int canvasSize = 84;
        final int logoSize = 66;
        final int topMargin = 4;
        Bitmap src = null;
        Bitmap scaled = null;
        Bitmap canvasBmp = null;
        try {
            src = BitmapFactory.decodeByteArray(iconPng, 0, iconPng.length);
            if (src == null) return iconPng;
            int w = src.getWidth();
            int h = src.getHeight();
            int maxSide = Math.max(w, h);
            if (maxSide <= 0) return iconPng;
            int dw = Math.max(1, w * logoSize / maxSide);
            int dh = Math.max(1, h * logoSize / maxSide);
            scaled = (dw == w && dh == h) ? src : Bitmap.createScaledBitmap(src, dw, dh, true);
            canvasBmp = Bitmap.createBitmap(canvasSize, canvasSize, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(canvasBmp);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            float left = (canvasSize - dw) / 2f;
            float top = topMargin + (logoSize - dh) / 2f;
            canvas.drawBitmap(scaled, left, top, paint);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!canvasBmp.compress(Bitmap.CompressFormat.PNG, 100, out)) return iconPng;
            byte[] bytes = out.toByteArray();
            return bytes.length > 0 ? bytes : iconPng;
        } catch (Throwable ignored) {
            return iconPng;
        } finally {
            if (canvasBmp != null && !canvasBmp.isRecycled()) canvasBmp.recycle();
            if (scaled != null && scaled != src && !scaled.isRecycled()) scaled.recycle();
            if (src != null && !src.isRecycled()) src.recycle();
        }
    }

    private static byte[] normalizeIconPng(byte[] png) {
        if (png == null || png.length == 0) return null;
        Bitmap src = null;
        Bitmap scaled = null;
        try {
            src = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (src == null) return null;
            int w = src.getWidth();
            int h = src.getHeight();
            int maxSide = Math.max(w, h);
            if (maxSide <= 0) return null;
            if (maxSide <= MAX_ICON_DIM && png.length <= MAX_RAW_ICON_BYTES) {
                return png;
            }
            int tw = maxSide > MAX_ICON_DIM ? Math.max(1, w * MAX_ICON_DIM / maxSide) : w;
            int th = maxSide > MAX_ICON_DIM ? Math.max(1, h * MAX_ICON_DIM / maxSide) : h;
            scaled = (tw == w && th == h) ? src : Bitmap.createScaledBitmap(src, tw, th, true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) return null;
            byte[] bytes = out.toByteArray();
            return bytes.length > 0 ? bytes : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (scaled != null && scaled != src && !scaled.isRecycled()) scaled.recycle();
            if (src != null && !src.isRecycled()) src.recycle();
        }
    }

    static boolean isTransientVoiceAssistState(Bundle extras) {
        if (extras == null) {
            return false;
        }
        String param = extras.getString("miui.focus.param");
        String custom = extras.getString("miui.focus.param.custom");
        if (isTransientVoiceAssistRaw(param) || isTransientVoiceAssistRaw(custom)) {
            return true;
        }
        Bundle pics = extras.getBundle("miui.focus.pics");
        if (pics != null && (pics.containsKey("miui.focus.pic_start")
                || pics.containsKey("xiaoai_thinking"))) {
            return true;
        }
        return param != null && !param.trim().isEmpty()
                && (custom == null || custom.trim().isEmpty())
                && param.contains("\"business\":\"memory\"")
                && param.contains("\"param_v2\"");
    }

    static boolean isTransientVoiceAssistRaw(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        return raw.contains("xiaoai_thinking")
                || raw.contains("\"autoplay\":true")
                || raw.contains("\"islandProperty\":0")
                || raw.contains("\"islandTimeout\":10")
                || raw.contains("\"记忆中\"")
                || raw.contains("\"已记住\"")
                || raw.contains("miui.focus.pic_start")
                || raw.contains("miui.focus.action_view")
                || raw.contains("miui.focus.pic_state_recording")
                || raw.contains("miui.focus.pic_state_pausing");
    }

    private static String[] extractText(Notification n) {
        if (n == null || n.extras == null) {
            return new String[]{"", ""};
        }
        String title = AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_TITLE));
        String text = AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_TEXT));
        if (text.isEmpty()) {
            text = AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        }
        if (text.isEmpty() && n.tickerText != null) {
            text = AmapFluidBridge.clean(n.tickerText);
        }
        String subText = AmapFluidBridge.clean(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (!subText.isEmpty() && !text.contains(subText)) {
            text = text.isEmpty() ? subText : (text + " " + subText);
        }
        return new String[]{title, text};
    }

    private static FocusData parseSafely(StatusBarNotification sbn, Context context) {
        try {
            return HyperOsFocusParser.parse(sbn, context);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static FocusData parsePublicSafely(Notification n, Context context, String pkg) {
        try {
            return HyperOsFocusParser.parse(n, context, pkg, null);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
