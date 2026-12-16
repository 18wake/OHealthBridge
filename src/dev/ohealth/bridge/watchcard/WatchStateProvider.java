/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Binder;
import android.os.Process;

import java.util.ArrayList;
import java.util.List;

/**
 * 跨进程手表状态存储（集成自 WatchBridge，致谢：酷安@无心者眠）。
 *
 * <p>OPPO 健康（{@code com.heytap.health}）写入真实手表电量与型号、MAC；
 * 小米互联服务（{@code com.milink.service}）读取电量与在线状态并下发「查找手表」指令。
 */
public class WatchStateProvider extends ContentProvider {

    private static final String CLAIMED_FIND_TS = "claimed_find_ts";
    private static final String PREF = "ohealth_watch_card_state";
    private static final String KEY_MACS = "macs";
    private static final String PREFIX = "dev_";
    private static final String SAMPLE_PREFIX = "sample_";
    private static final String CHARGE_PREFIX = "chg_";
    private static final Object LOCK = new Object();

    private SharedPreferences prefs;

    @Override
    public boolean onCreate() {
        Context c = getContext();
        prefs = c == null ? null : c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (prefs != null) {
            // 旧版为每次查找命令写一条永久记录。迁移时保留当前命令的去重状态。
            SharedPreferences.Editor edit = prefs.edit();
            long ts = prefs.getLong("find_ts", 0L);
            for (String key : prefs.getAll().keySet()) {
                if (key.startsWith("claim_findcmd_")) {
                    if (key.equals("claim_findcmd_" + ts)) edit.putLong(CLAIMED_FIND_TS, ts);
                    edit.remove(key);
                }
            }
            edit.apply();
        }
        return true;
    }

    private void enforceCaller(String method, String arg) {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) return;
        String pkg = getCallingPackage();
        if (WatchPolicy.allows(pkg, method, arg) && getContext() != null) {
            try {
                if (getContext().getPackageManager().getPackageUid(pkg, 0) == uid) return;
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            }
        }
        throw new SecurityException("Unauthorized watch state operation");
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (method == null) method = "ping";
        enforceCaller(method, arg);
        Bundle out = new Bundle();
        if (prefs == null) {
            out.putBoolean("ok", false);
            out.putString("error", "no prefs");
            return out;
        }
        synchronized (LOCK) {
            if ("ping".equals(method)) {
                out.putBoolean("ok", true);
                out.putString("text", "ohealth-watchcard-state ready");
                return out;
            }
            if ("setBattery".equals(method)) {
                String mac = WatchPolicy.normalize(arg);
                int pct = extras == null ? -1 : extras.getInt("percent", -1);
                String model = extras == null ? null : extras.getString("model", null);
                int charging = extras == null ? -1 : extras.getInt("charging", -1);
                if (mac == null || pct < 0 || pct > 100) {
                    out.putBoolean("ok", false);
                    return out;
                }
                List<String> macs = macList();
                if (!macs.contains(mac)) {
                    macs.add(mac);
                    prefs.edit().putString(KEY_MACS, join(macs)).apply();
                }
                String safeModel = model == null ? "" : model.replace(':', ' ').trim();
                if (safeModel.isEmpty()) {
                    String existing = prefs.getString(PREFIX + mac, "");
                    String[] exParts = existing.split(":", 3);
                    if (exParts.length >= 3 && !exParts[2].isEmpty()) {
                        safeModel = exParts[2];
                    }
                }
                long now = System.currentTimeMillis();
                SharedPreferences.Editor setEd = prefs.edit().putLong(SAMPLE_PREFIX + mac, now)
                        .putString(PREFIX + mac, pct + ":" + now + ":" + safeModel);
                if (charging == 0 || charging == 1) {
                    setEd.putInt(CHARGE_PREFIX + mac, charging);
                }
                setEd.apply();
                out.putBoolean("ok", true);
                return out;
            }
            if ("renewBattery".equals(method)) {
                // 锁内复查最新报文，心跳只续在线时间，不能回写进程缓存的电量或充电状态。
                Bundle current = readBattery(new Bundle(), null);
                long now = System.currentTimeMillis();
                long ts = current.getLong("ts", 0L);
                long sampled = prefs.getLong(SAMPLE_PREFIX + arg, 0L);
                int pct = current.getInt("percent", -1);
                boolean renew = extras != null && extras.getLong("ts", -1L) == ts
                        && WatchPolicy.canRenew(arg, current.getString("mac"), pct, ts, sampled, now);
                if (renew) {
                    long lease = WatchPolicy.renewalTimestamp(sampled, now);
                    if (lease > ts) {
                        prefs.edit().putString(PREFIX + arg, pct + ":" + lease + ":"
                                + current.getString("model", "")).apply();
                    }
                }
                out.putBoolean("ok", renew);
                return out;
            }
            if ("markOffline".equals(method)) {
                // 心跳读取后可能已有新报文，不能清掉另一台表或刚更新的状态。
                Bundle current = readBattery(new Bundle(), null);
                if (extras == null || arg == null || !arg.equals(current.getString("mac"))
                        || extras.getLong("ts", -1L) != current.getLong("ts", 0L)) {
                    out.putBoolean("ok", false);
                    return out;
                }
                SharedPreferences.Editor ed = prefs.edit();
                for (String m : macList()) {
                    String existing = prefs.getString(PREFIX + m, "");
                    String[] exParts = existing.split(":", 3);
                    if (exParts.length >= 1 && !exParts[0].isEmpty()) {
                        String exModel = exParts.length >= 3 ? exParts[2] : "";
                        ed.putString(PREFIX + m, exParts[0] + ":0:" + exModel);
                    }
                    ed.putInt(CHARGE_PREFIX + m, 0);
                }
                ed.putString("find_state", "");
                ed.apply();
                out.putBoolean("ok", true);
                return out;
            }
            if ("getBattery".equals(method) || "getBatteryTs".equals(method)) {
                String mac = WatchPolicy.normalize(arg);
                if (arg != null && mac == null) {
                    out.putBoolean("ok", false);
                    return out;
                }
                readBattery(out, mac);
                if ("getBatteryTs".equals(method)) out.putBoolean("ok", out.getLong("ts", -1L) > 0L);
                return out;
            }
            if ("setFind".equals(method)) {
                long ts = System.currentTimeMillis();
                if (!"start".equals(arg) && !"stop".equals(arg)) {
                    out.putBoolean("ok", false);
                    return out;
                }
                String want = arg;
                String prevState = prefs.getString("find_state", "");
                long prevTs = prefs.getLong("find_ts", 0L);
                if (want.equals(prevState) && ts - prevTs < 800L) {
                    out.putBoolean("ok", true);
                    out.putLong("ts", prevTs);
                    out.putBoolean("dedup", true);
                    return out;
                }
                prefs.edit().putString("find_state", want)
                        .putLong("find_ts", ts).apply();
                out.putBoolean("ok", true);
                out.putLong("ts", ts);
                return out;
            }
            if ("toggleFind".equals(method)) {
                String cur = prefs.getString("find_state", "");
                long now = System.currentTimeMillis();
                long prev = prefs.getLong("find_ts", 0L);
                if (now - prev < 800L) {
                    out.putBoolean("ok", true);
                    out.putString("state", cur.isEmpty() ? "start" : cur);
                    out.putLong("ts", prev);
                    out.putBoolean("dedup", true);
                    return out;
                }
                boolean currentlyRinging = "start".equals(cur) && (now - prev) < 180000L;
                String next = currentlyRinging ? "stop" : "start";
                prefs.edit().putString("find_state", next).putLong("find_ts", now).apply();
                out.putBoolean("ok", true);
                out.putString("state", next);
                out.putLong("ts", now);
                return out;
            }
            if ("getFind".equals(method)) {
                out.putBoolean("ok", true);
                out.putString("state", prefs.getString("find_state", ""));
                out.putLong("ts", prefs.getLong("find_ts", 0L));
                return out;
            }
            if ("claim".equals(method)) {
                if (arg != null && arg.startsWith("findcmd_")) {
                    long ts = prefs.getLong("find_ts", 0L);
                    boolean ok = WatchPolicy.canClaimFind(arg, ts, prefs.getString("find_state", ""),
                            prefs.getLong(CLAIMED_FIND_TS, 0L));
                    if (ok) prefs.edit().putLong(CLAIMED_FIND_TS, ts).apply();
                    out.putBoolean("ok", ok);
                    return out;
                }
                if (!WatchPolicy.ownsCard(arg)) {
                    out.putBoolean("ok", false);
                    return out;
                }
                long ttl = extras == null ? 1500L : extras.getLong("ttl", 1500L);
                long now = System.currentTimeMillis();
                long last = prefs.getLong("claim_" + arg, 0L);
                boolean ok = now - last >= ttl;
                if (ok) {
                    prefs.edit().putLong("claim_" + arg, now).apply();
                }
                out.putBoolean("ok", ok);
                return out;
            }
            if ("dump".equals(method)) {
                StringBuilder sb = new StringBuilder();
                for (String mac : macList()) {
                    if (sb.length() > 0) {
                        sb.append(" | ");
                    }
                    sb.append(mac).append('=').append(prefs.getString(PREFIX + mac, "?"));
                }
                out.putBoolean("ok", true);
                out.putString("text", sb.toString());
                return out;
            }
            out.putBoolean("ok", false);
            out.putString("error", "unknown method " + method);
            return out;
        }
    }

    private Bundle readBattery(Bundle out, String wantedMac) {
        List<String> macs = macList();
        String hit = null;
        if (wantedMac != null && macs.contains(wantedMac)) {
            hit = wantedMac;
        } else if (wantedMac == null && !macs.isEmpty()) {
            // 选取最近上报过的那台设备（避免写死 MAC）
            long latestTs = -1L;
            for (String m : macs) {
                String r = prefs.getString(PREFIX + m, "");
                String[] ps = r.split(":", 3);
                long ts = 0L;
                if (ps.length >= 2) {
                    try {
                        ts = Long.parseLong(ps[1]);
                    } catch (Throwable ignored) {
                    }
                }
                if (hit == null || ts > latestTs) {
                    hit = m;
                    latestTs = ts;
                }
            }
        }
        if (hit == null) {
            out.putBoolean("ok", false);
            out.putInt("percent", -1);
            return out;
        }
        String raw = prefs.getString(PREFIX + hit, "");
        String[] parts = raw.split(":", 3);
        int pct = -1;
        long ts = -1L;
        String model = "";
        try {
            pct = Integer.parseInt(parts[0]);
        } catch (Throwable ignored) {
        }
        if (parts.length >= 2) {
            try {
                ts = Long.parseLong(parts[1]);
            } catch (Throwable ignored) {
            }
        }
        if (parts.length >= 3) {
            model = parts[2];
        }
        out.putBoolean("ok", pct >= 0 && pct <= 100);
        out.putInt("percent", pct);
        out.putLong("ts", ts);
        out.putString("mac", hit);
        out.putString("model", model);
        out.putBoolean("charging", prefs.getInt(CHARGE_PREFIX + hit, 0) == 1);
        out.putString("raw", raw);
        return out;
    }

    private List<String> macList() {
        String raw = prefs.getString(KEY_MACS, "");
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String s : raw.split(",")) {
            if (!s.isEmpty() && !out.contains(s)) {
                out.add(s);
            }
        }
        return out;
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(s);
        }
        return sb.toString();
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}
