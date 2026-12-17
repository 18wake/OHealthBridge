package dev.ohealth.bridge.watchcard;

import java.util.Locale;
import java.util.regex.Pattern;

/** 仅允许两个宿主执行各自的操作。模块本身由 Provider 按 UID 识别。 */
final class WatchPolicy {
    static final String HEALTH = "com.heytap.health";
    static final String MILINK = "com.milink.service";
    static final String CARD_PREFIX = "ohealth_watch_";
    static final long ONLINE_MAX_AGE_MS = 120000L;
    private static final Pattern CARD_ID = Pattern.compile(CARD_PREFIX + "[0-9a-f]{12}");
    private static final Pattern MAC = Pattern.compile("[0-9a-fA-F]{12}");

    private WatchPolicy() {}

    static boolean allows(String pkg, String method, String arg) {
        boolean health = HEALTH.equals(pkg);
        boolean milink = MILINK.equals(pkg);
        if (!health && !milink) return false;
        switch (method) {
            case "ping":
            case "getBattery":
            case "getBatteryTs":
                return true;
            case "setBattery":
            case "renewBattery":
            case "markOffline":
            case "getFind":
                return health;
            case "setFind":
            case "toggleFind":
                return milink;
            case "claim":
                return health ? arg != null && arg.startsWith("findcmd_") : ownsCard(arg);
            default:
                return false;
        }
    }

    static String normalize(String raw) {
        if (raw == null) return null;
        String mac = raw.trim().replace(":", "").replace("-", "");
        return MAC.matcher(mac).matches() ? mac.toUpperCase(Locale.US) : null;
    }

    static boolean ownsCard(String id) {
        return id != null && CARD_ID.matcher(id).matches();
    }

    static boolean staleCard(String id, String active) {
        return ownsCard(active) && ownsCard(id) && !active.equals(id);
    }

    // 连接仍在时允许从进程休眠中恢复。明确断开的记录 (ts=0) 必须等新报文。
    static boolean canRenew(String current, String mac, int percent, long ts, long now) {
        String normalizedCurrent = normalize(current);
        return normalizedCurrent != null && normalizedCurrent.equals(normalize(mac))
                && percent >= 0 && percent <= 100
                && ts > 0 && ts <= now + 5000L;
    }

    static boolean matchesOnlineCard(String id, String mac, int percent, long ts, long now) {
        String normalized = normalize(mac);
        return online(normalized, mac, percent, ts, now)
                && (CARD_PREFIX + normalized.toLowerCase(Locale.US)).equals(id);
    }

    static boolean allowQuerySync(boolean readingHealth, long now, long lastSync, long interval) {
        return !readingHealth && (lastSync == 0L || now - lastSync >= interval);
    }

    static boolean online(String currentMac, String sampleMac, int percent, long ts, long now) {
        return canRenew(currentMac, sampleMac, percent, ts, now) && ts >= now - ONLINE_MAX_AGE_MS;
    }

    static boolean canClaimFind(String arg, long current, String state, long claimed) {
        return current > 0L && ("start".equals(state) || "stop".equals(state))
                && current != claimed && ("findcmd_" + current).equals(arg);
    }
}
