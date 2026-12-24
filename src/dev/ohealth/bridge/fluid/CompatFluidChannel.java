package dev.ohealth.bridge.fluid;

import android.os.Bundle;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.miums.NativeSeedlingClient;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.SeedlingOutputModifier;
import io.github.libxposed.api.XposedInterface;

/**
 * 4-slot MiUMS channel ({@code 536878999}) for generic compatibility cards that
 * previously went through the legacy {@code doInject} channel in
 * {@link FocusFluidCards}.
 */
public final class CompatFluidChannel {
    private static final String TAG = "OHealthBridge.CompatFluid";
    static final String SERVICE_ID = "536878999";
    static final String DATA_SOURCE_PKG = MiumsCompatBridge.GENERIC_DATA_SOURCE_PKG;
    static final int SLOT_COUNT = 4;

    private static final ExpressPickupChannel.SlotTable SLOTS =
            new ExpressPickupChannel.SlotTable(SLOT_COUNT);
    private static final AtomicInteger PENDING_VIBRATE = new AtomicInteger(0);
    private static final String[] SLOT_FINGERPRINTS = new String[SLOT_COUNT];
    private static volatile boolean sRegistered;
    private static volatile boolean sConverterHooked;
    private static volatile int sLastSlot = 0;

    private CompatFluidChannel() {
    }

    static boolean isReady() {
        return NativeSeedlingClient.isReady()
                && NativeSeedlingClient.forSlot(SERVICE_ID, 0) != null;
    }

    static int tryPublish(String notificationKey, long postTime, String targetPkg,
                          String title, String body, FluidTemplateSpec spec, int alert) {
        if (notificationKey == null || notificationKey.isEmpty() || spec == null || !isReady()) {
            return -1;
        }
        int slot;
        synchronized (CompatFluidChannel.class) {
            slot = SLOTS.allocate(notificationKey, postTime);
        }
        if (slot < 0) {
            return -1;
        }
        NativeSeedlingClient client = clientForSlot(slot);
        if (client == null) {
            return -1;
        }
        try {
            long now = System.currentTimeMillis();
            JSONObject ui = new JSONObject();
            ui.put("scene", MiumsCompatBridge.GENERIC_SCENE);
            ui.put("slot", slot);
            ui.put("targetPkg", targetPkg == null ? "" : targetPkg);
            ui.put("primaryInfo", title == null || title.isEmpty() ? targetPkg : title);
            ui.put("secondaryInfo", body == null ? "" : body);
            ui.put("ended", false);

            JSONObject options = new JSONObject();
            options.put("pageId", "pages/index");
            options.put("dataSourcePkgName", DATA_SOURCE_PKG);
            options.put("isMilestone", true);
            options.put("grade", 4);
            options.put("importance", 4);
            options.put("remind_type", 0);
            options.put("should_focus", false);
            options.put("focus_timestamp", now);

            JSONObject root = new JSONObject();
            root.put("timestamp", now);
            root.put("options", options);
            root.put("ui_data", ui);

            String fp = SERVICE_ID + "|" + slot + "|" + notificationKey + "|"
                    + spec.keyTypes + "|" + title + "|" + body + "|" + spec.stateFingerprint;
            MiumsCompatBridge.putGenericSlotSpec(slot, spec);
            sLastSlot = slot;
            if (alert == 1) {
                PENDING_VIBRATE.incrementAndGet();
            }
            client.setNotificationKey(notificationKey);
            boolean accepted = client.publish(root.toString(), fp, "compat-fluid slot=" + slot);
            if (accepted) {
                SLOT_FINGERPRINTS[slot] = fp;
                return slot;
            }
            return -1;
        } catch (Throwable t) {
            Xp.log(TAG, "compat fluid publish failed " + t.getClass().getSimpleName());
            return -1;
        }
    }

    static void clearByKey(String notificationKey) {
        if (notificationKey == null || notificationKey.isEmpty()) {
            return;
        }
        int slot;
        synchronized (CompatFluidChannel.class) {
            slot = SLOTS.find(notificationKey);
            if (slot >= 0) {
                SLOTS.release(slot);
                SLOT_FINGERPRINTS[slot] = null;
            }
        }
        if (slot < 0) {
            return;
        }
        MiumsCompatBridge.putGenericSlotSpec(slot, null);
        NativeSeedlingClient client = clientForSlot(slot);
        if (client != null) {
            client.clear();
        }
    }

    public static synchronized void install(ClassLoader cl, XposedInterface xp) {
        if (!sRegistered) {
            sRegistered = true;
            NavigationTransport.registerModifier(
                    SERVICE_ID,
                    DATA_SOURCE_PKG,
                    new SeedlingOutputModifier() {
                        @Override
                        public void onSeedlingTree(Object seedlingUiData, boolean isTransit) {
                            if (seedlingUiData != null) {
                                try {
                                    Object existingRoot = seedlingUiData.getClass()
                                            .getMethod("getRootNode").invoke(seedlingUiData);
                                    if (existingRoot != null) {
                                        return;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            FluidTemplateSpec spec = MiumsCompatBridge.getGenericSlotSpec(sLastSlot);
                            if (spec != null) {
                                MiumsCompatBridge.attachToSeedling(seedlingUiData, spec);
                            }
                        }

                        @Override
                        public void onWatchOutput(Bundle data, boolean isTransit) {
                            applyWatchBundle(data, true);
                        }
                    });
        }
        if (sConverterHooked || cl == null || xp == null) {
            return;
        }
        try {
            Method convM = OHealthCompat.resolveConvertFluidNew(cl);
            if (convM == null) {
                return;
            }
            convM.setAccessible(true);
            xp.hook(convM).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object arg1 = chain.getArg(1);
                    if (arg1 instanceof Bundle) {
                        Bundle b = (Bundle) arg1;
                        if (SERVICE_ID.equals(b.getString("KEY_SERVICE_ID", ""))) {
                            applyWatchBundle(b, false);
                        }
                    }
                    return chain.proceed();
                }
            });
            sConverterHooked = true;
            Xp.log(TAG, "compat fluid converter hook ready");
        } catch (Throwable t) {
            Xp.log(TAG, "compat fluid converter hook failed " + t.getClass().getSimpleName());
        }
    }

    private static void applyWatchBundle(Bundle data, boolean fromTransport) {
        if (data == null) return;
        FluidTemplateSpec spec = MiumsCompatBridge.findGenericSpecForBundle(data, sLastSlot);
        if (spec != null) {
            MiumsCompatBridge.applyWatchBundle(data, spec);
        }
        if (fromTransport) {
            data.putInt("KEY_NOTIFY_LEVEL", consumePendingVibrate() ? 1 : 0);
        }
    }

    private static boolean consumePendingVibrate() {
        while (true) {
            int cur = PENDING_VIBRATE.get();
            if (cur <= 0) return false;
            if (PENDING_VIBRATE.compareAndSet(cur, cur - 1)) return true;
        }
    }

    private static NativeSeedlingClient clientForSlot(int slot) {
        try {
            return NativeSeedlingClient.forSlot(SERVICE_ID, slot);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
