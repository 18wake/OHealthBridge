package dev.ohealth.bridge.fluid;

import android.os.Bundle;

import org.json.JSONObject;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.miums.NavigationTransport;
import dev.ohealth.bridge.miums.StandardTreeBuilder;
import dev.ohealth.bridge.miums.UmsChannel;
import dev.ohealth.bridge.miums.UmsRenderHook;
import dev.ohealth.bridge.miums.VirtualUmsBootstrap;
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

    private static final UmsChannel CHANNEL = UmsChannel.of(SERVICE_ID);
    private static final ExpressPickupChannel.SlotTable SLOTS =
            new ExpressPickupChannel.SlotTable(SLOT_COUNT);
    private static final String[] SLOT_FINGERPRINTS = new String[SLOT_COUNT];
    private static final String[] SLOT_CODES = new String[SLOT_COUNT];
    private static volatile boolean sRegistered;
    private static volatile int sLastSlot = 0;

    private CompatFluidChannel() {
    }

    static boolean isReady() {
        return CHANNEL.isReady();
    }

    static boolean hasActiveCode(String normalizedCode) {
        if (normalizedCode == null || normalizedCode.isEmpty()) {
            return false;
        }
        synchronized (CompatFluidChannel.class) {
            for (int i = 0; i < SLOT_COUNT; i++) {
                if (SLOTS.keys[i] != null && normalizedCode.equals(SLOT_CODES[i])) {
                    return true;
                }
            }
        }
        return false;
    }

    static int tryPublish(String notificationKey, long postTime, String targetPkg,
                          String title, String body, FluidTemplateSpec spec, int alert) {
        if (notificationKey == null || notificationKey.isEmpty() || spec == null || !isReady()) {
            return -1;
        }
        int slot;
        synchronized (CompatFluidChannel.class) {
            slot = SLOTS.allocate(notificationKey, postTime);
            if (slot >= 0) {
                SLOT_CODES[slot] = ("access-code".equals(spec.sceneName) && spec.pickupAssets != null)
                        ? ExpressPickupChannel.normalizeCode(spec.pickupAssets.code) : null;
            }
        }
        if (slot < 0) {
            return -1;
        }
        if (!CHANNEL.isReady(slot)) {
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
            CHANNEL.setNotificationKey(slot, notificationKey);
            boolean accepted = CHANNEL.publish(slot, root.toString(), fp,
                    "compat-fluid slot=" + slot, alert == 1);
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
                SLOT_CODES[slot] = null;
            }
        }
        if (slot < 0) {
            return;
        }
        MiumsCompatBridge.putGenericSlotSpec(slot, null);
        CHANNEL.clear(slot);
    }

    public static synchronized void install(ClassLoader cl, XposedInterface xp) {
        if (!sRegistered) {
            sRegistered = true;
            VirtualUmsBootstrap.registerStandardTreeBuilder(new StandardTreeBuilder() {
                @Override
                public boolean matches(JSONObject root) {
                    return MiumsCompatBridge.isGenericCompatFrame(root);
                }

                @Override
                public boolean attach(Object seedlingUiData, JSONObject ui) {
                    return MiumsCompatBridge.attachGenericCompat(seedlingUiData, ui);
                }
            });
            NavigationTransport.registerHook(
                    SERVICE_ID,
                    DATA_SOURCE_PKG,
                    new UmsRenderHook.Adapter() {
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
                            applyWatchBundle(data);
                        }

                        @Override
                        public void onConvertBundle(Bundle data) {
                            applyWatchBundle(data);
                        }

                        @Override
                        public boolean matchesBundle(Object bean, Bundle data) {
                            return isCompatBundle(bean, data);
                        }
                    }, true);
        }
    }

    private static boolean isCompatBundle(Object bean, Bundle b) {
        if (b == null) return false;
        if (SERVICE_ID.equals(b.getString("KEY_SERVICE_ID", ""))) return true;
        String pkg = b.getString("KEY_DATA_SOURCE_PKG", "");
        if ((pkg == null || pkg.isEmpty()) && bean != null) {
            try {
                final Object pkgObj = bean.getClass().getMethod("getPackageName").invoke(bean);
                if (pkgObj != null) pkg = String.valueOf(pkgObj);
            } catch (Throwable ignored) {
            }
        }
        return DATA_SOURCE_PKG.equals(pkg);
    }

    private static void applyWatchBundle(Bundle data) {
        if (data == null) return;
        FluidTemplateSpec spec = MiumsCompatBridge.findGenericSpecForBundle(data, sLastSlot);
        if (spec != null) {
            MiumsCompatBridge.applyWatchBundle(data, spec);
        }
    }
}
