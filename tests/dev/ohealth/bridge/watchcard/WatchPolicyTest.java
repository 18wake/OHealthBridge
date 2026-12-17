package dev.ohealth.bridge.watchcard;

import dev.ohealth.bridge.Targets;
import static dev.ohealth.bridge.watchcard.WatchPolicy.*;

/** 桌面 JVM 回归测试，不调用 Android 框架。 */
public final class WatchPolicyTest {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("watch check " + (checks + 1));
        checks++;
    }

    static final class Sender {
        boolean broad(Object value) { return true; }
        int wrong(String value) { return 0; }
        static boolean shared(String value) { return true; }
        boolean sendMessage(String value) { return true; }
    }

    public static void main(String[] args) {
        String id = "ohealth_watch_012345abcdef";
        for (String operation : new String[]{"getBattery", "setBattery", "getBatteryTs", "markOffline", "renewBattery",
                "getFind", "setFind", "toggleFind", "claim", "dump", "ping"}) {
            check(!allows("com.heytap.health.fake", operation, id));
            check(!allows(null, operation, id));
        }
        check(allows(HEALTH, "setBattery", null) && !allows(MILINK, "setBattery", null));
        check(allows(HEALTH, "markOffline", null) && !allows(MILINK, "markOffline", null));
        check(allows(MILINK, "setFind", null) && !allows(HEALTH, "setFind", null));
        check(allows(HEALTH, "getFind", null) && !allows(MILINK, "getFind", null));
        check(allows(HEALTH, "claim", "findcmd_123") && !allows(MILINK, "claim", "findcmd_123"));
        check(allows(MILINK, "claim", id) && !allows(HEALTH, "claim", id));
        check(!allows(HEALTH, "dump", null) && !allows(MILINK, "dump", null));
        check(!allows(MILINK, "unknown", null));

        String mac = normalize("01:23:45:ab:cd:ef");
        check("012345ABCDEF".equals(mac));
        check(normalize("012345abcdef0") == null && normalize(null) == null);
        check(ownsCard(id));
        check(!ownsCard(mac) && !ownsCard("01:23:45:ab:cd:ef"));
        check(!ownsCard(id + "/extra") && !ownsCard("ohealth_watch_") && !ownsCard(null));
        check(!allowQuerySync(true, 10000, 1000, 2000));
        check(!allowQuerySync(false, 2999, 1000, 2000));
        check(allowQuerySync(false, 3000, 1000, 2000));
        check(allows(HEALTH, "renewBattery", null) && !allows(MILINK, "renewBattery", null));
        check(staleCard("ohealth_watch_012345abcdef", "ohealth_watch_abcdef012345"));
        check(!staleCard(id, id) && !staleCard("native", id) && !staleCard(id, null));
        long now = 2000000L;
        // 静置、满电、旧版无 sample 字段、进程休眠后，允许连接端续签。
        long old = now - 30 * 60_000L;
        check(canRenew(mac, mac, 100, old, now));
        check(canRenew("01:23:45:ab:cd:ef", mac, 100, old, now));
        check(!online(mac, mac, 100, old, now));
        check(canRenew(mac, mac, 80, now - ONLINE_MAX_AGE_MS - 1, now));
        check(!canRenew(mac, mac, 80, 0, now));
        check(!canRenew(null, mac, 80, old, now));
        check(!canRenew(mac, "012345ABCDE0", 80, old, now));
        check(!canRenew(mac, mac, -1, old, now));
        check(!canRenew(mac, mac, 101, old, now));
        check(!canRenew(mac, mac, 80, now + 5001, now));
        check(matchesOnlineCard(id, mac, 100, now, now));
        check(!matchesOnlineCard(id, mac, 100, old, now));
        check(!matchesOnlineCard(id, mac, 100, 0, now));
        check(!matchesOnlineCard(id, "012345ABCDE0", 100, now, now));
        check(!matchesOnlineCard(id, null, 100, now, now));
        check(online(mac, mac, 0, now - ONLINE_MAX_AGE_MS, now));
        check(!online(mac, mac, 100, now - ONLINE_MAX_AGE_MS - 1, now));
        check(!online(mac, mac, 50, 0, now));
        check(!online(mac, mac, 50, now + 5001L, now));
        check(!online(mac, "012345ABCDE0", 50, now, now));
        check(!online(null, mac, 50, now, now));
        check(!online(mac, mac, 101, now, now));
        check(canClaimFind("findcmd_101", 101, "start", 100));
        check(!canClaimFind("findcmd_101", 101, "start", 101));
        check(!canClaimFind("findcmd_101", 102, "stop", 100));
        check(!canClaimFind("findcmd_101", 101, "", 100));

        check(Targets.messageSender(Sender.class, "broad", String.class) == null);
        check(Targets.messageSender(Sender.class, "wrong", String.class) == null);
        check(Targets.messageSender(Sender.class, "shared", String.class) == null);
        check(Targets.messageSender(Sender.class, "sendMessage", String.class) != null);
        System.out.println("WatchPolicyTest checks=" + checks);
    }
}
