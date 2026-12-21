/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import dev.ohealth.bridge.Config;

/**
 * 跨进程手表状态客户端（集成自 WatchBridge，致谢：酷安@无心者眠）。
 */
public final class WatchState {

    private static final String TAG = "OHealthBridge.WatchCard";
    public static final String AUTHORITY = "dev.ohealth.bridge.watch.state";
    public static final Uri STATE_URI = Uri.parse("content://" + AUTHORITY + "/state");
    public static final String ACTION_FIND = "dev.ohealth.bridge.FIND_WATCH";
    public static final String ACTION_STATE_CHANGED = "dev.ohealth.bridge.WATCH_STATE_CHANGED";
    public static final String ACTION_REFRESH_BATTERY = "dev.ohealth.bridge.REFRESH_WATCH_BATTERY";

    private static final long CACHE_TTL_MS = 2000L;
    private static volatile BatterySnapshot sCached;
    private static volatile long sCacheTs = 0L;
    private static volatile long sLastCallFailTs = 0L;

    private WatchState() {
    }

    public static final class BatterySnapshot {
        public final String mac;
        public final String model;
        public final int percent;
        public final long ts;
        public final boolean charging;

        BatterySnapshot(String mac, String model, int percent, long ts) {
            this(mac, model, percent, ts, false);
        }

        BatterySnapshot(String mac, String model, int percent, long ts, boolean charging) {
            this.mac = mac == null ? "" : mac;
            this.model = model == null ? "" : model;
            this.percent = percent;
            this.ts = ts;
            this.charging = charging;
        }
    }

    public static Context context() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getDeclaredMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                Context c = ((Context) app).getApplicationContext();
                return c != null ? c : (Context) app;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Bundle call(Context explicitCtx, String method, String arg, Bundle extras) {
        Context ctx = explicitCtx != null ? explicitCtx : context();
        if (ctx == null) {
            return null;
        }
        try {
            ContentResolver cr = ctx.getContentResolver();
            return cr.call(STATE_URI, method, arg, extras);
        } catch (Throwable t) {
            long now = System.currentTimeMillis();
            if (now - sLastCallFailTs > 10000L) {
                sLastCallFailTs = now;
                Log.w(TAG, "call(" + method + ") failed: " + t.getClass().getSimpleName());
            }
            return null;
        }
    }

    public static boolean publishBattery(String mac, int percent, String model) {
        return publishBattery(mac, percent, model, -1);
    }

    public static boolean publishBattery(String mac, int percent, String model, int charging) {
        if (mac == null || percent < 0 || percent > 100) {
            return false;
        }
        Bundle in = new Bundle();
        in.putInt("percent", percent);
        if (model != null) {
            in.putString("model", model);
        }
        if (charging == 0 || charging == 1) {
            in.putInt("charging", charging);
        }
        Bundle out = call(null, "setBattery", mac, in);
        return out != null && out.getBoolean("ok", false);
    }

    public static BatterySnapshot readBatterySnapshot(Context ctx) {
        long now = System.currentTimeMillis();
        BatterySnapshot cached = sCached;
        if (cached != null && now - sCacheTs < CACHE_TTL_MS && cached.percent >= 0) {
            return cached;
        }
        Bundle out = call(ctx, "getBattery", null, null);
        if (out == null) {
            return new BatterySnapshot("", "", -1, -1L, false);
        }
        int pct = out.getInt("percent", -1);
        long ts = out.getLong("ts", -1L);
        String mac = out.getString("mac", "");
        String model = out.getString("model", "");
        boolean charging = out.getBoolean("charging", false);
        BatterySnapshot snap = new BatterySnapshot(mac, model, pct, ts, charging);
        if (pct >= 0 && pct <= 100) {
            sCached = snap;
            sCacheTs = now;
        }
        return snap;
    }

    public static void invalidateCache() {
        sCacheTs = 0L;
        sCached = null;
    }

    static boolean renewBattery(BatterySnapshot snapshot) {
        Bundle in = new Bundle();
        in.putLong("ts", snapshot.ts);
        Bundle out = call(null, "renewBattery", snapshot.mac, in);
        return out != null && out.getBoolean("ok", false);
    }

    static void markOffline(BatterySnapshot snapshot) {
        invalidateCache();
        Bundle in = new Bundle();
        in.putLong("ts", snapshot.ts);
        Bundle out = call(null, "markOffline", snapshot.mac, in);
        if (out != null && out.getBoolean("ok", false)) notifyStateChanged(null);
    }

    public static void notifyStateChanged(Context explicitCtx) {
        try {
            Context c = explicitCtx != null ? explicitCtx : context();
            if (c == null) {
                return;
            }
            Intent i = new Intent(ACTION_STATE_CHANGED);
            i.setPackage(WatchPolicy.MILINK);
            c.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static void requestBatteryRefresh(Context explicitCtx) {
        try {
            Context c = explicitCtx != null ? explicitCtx : context();
            if (c == null) {
                return;
            }
            Intent i = new Intent(ACTION_REFRESH_BATTERY);
            i.setPackage(Config.TARGET_PKG);
            c.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static boolean setFind(Context ctx, String state) {
        Bundle in = new Bundle();
        in.putLong("ts", System.currentTimeMillis());
        Bundle out = call(ctx, "setFind", state, in);
        boolean ok = out != null && out.getBoolean("ok", false);
        if (ok) {
            broadcastFind(ctx, state);
        }
        return ok;
    }

    public static String toggleFind(Context ctx) {
        Bundle out = call(ctx, "toggleFind", null, null);
        if (out == null || !out.getBoolean("ok", false)) return "";
        String state = out.getString("state", "");
        if (!"start".equals(state) && !"stop".equals(state)) return "";
        broadcastFind(ctx, state);
        return state;
    }

    private static void broadcastFind(Context explicitCtx, String state) {
        try {
            Context c = explicitCtx != null ? explicitCtx : context();
            if (c == null) {
                return;
            }
            Intent i = new Intent(ACTION_FIND);
            i.setPackage(Config.TARGET_PKG);
            i.putExtra("state", state);
            c.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static Bundle findCommand(Context ctx) {
        return call(ctx, "getFind", null, null);
    }

    public static boolean claimSeed(Context ctx, String id, long ttlMs) {
        Bundle in = new Bundle();
        in.putLong("ttl", ttlMs);
        Bundle out = call(ctx, "claim", id, in);
        return out != null && out.getBoolean("ok", false);
    }

    public static String formatMac(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String hex = raw.replaceAll("[^0-9A-Fa-f]", "").toUpperCase();
        if (hex.length() != 12) {
            return raw;
        }
        StringBuilder sb = new StringBuilder(17);
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(hex.substring(i, i + 2));
        }
        return sb.toString();
    }
}
