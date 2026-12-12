package dev.ohealth.bridge.battery;

import static android.os.BatteryManager.*;
import static dev.ohealth.bridge.battery.ChargeCycle.IDLE;

/** 只依赖编译期 Android 常量，直接用桌面 JVM 运行。时间单位为毫秒。 */
public final class ChargeCycleTest {
    private static final int CHARGING = BATTERY_STATUS_CHARGING;
    private static final int FULL = BATTERY_STATUS_FULL;
    private static int checks;

    private static void expect(long expected, long actual) {
        checks++;
        if (actual != expected) {
            throw new AssertionError("expected " + expected + ", got " + actual);
        }
    }

    private static long full(ChargeCycle c, long now) {
        return c.sample(now, 1, FULL, 100, 100);
    }

    private static ChargeCycle charging() {
        ChargeCycle c = new ChargeCycle(false);
        expect(IDLE, c.sample(0, 1, CHARGING, 99, 100));
        return c;
    }

    private static ChargeCycle ready() {
        ChargeCycle c = charging();
        expect(3000, full(c, 1000));
        expect(1000, full(c, 3000));
        expect(0, full(c, 4000));
        return c;
    }

    private static void rejectFalseFull() {
        ChargeCycle c = charging();
        expect(IDLE, c.sample(1000, 1, FULL, 80, 100));
        expect(IDLE, c.sample(2000, 1, FULL, 99, 100));
        expect(IDLE, c.sample(3000, 1, FULL, 101, 100));
        expect(IDLE, c.sample(4000, 1, FULL, 0, 0));
        expect(IDLE, c.sample(5000, 1, BATTERY_STATUS_NOT_CHARGING, 100, 100));
        expect(IDLE, c.sample(6000, 1, BATTERY_STATUS_DISCHARGING, 100, 100));
        expect(IDLE, c.sample(7000, -1, FULL, 100, 100));
        expect(3000, full(c, 8000));
        expect(IDLE, c.sample(10999, 1, CHARGING, 99, 100));
        expect(3000, c.sample(11000, 2, CHARGING, 200, 200));
        expect(0, c.sample(14000, 2, CHARGING, 200, 200));
    }

    private static void onePerCharge() {
        ChargeCycle c = ready();
        expect(IDLE, c.result(4000, true));
        expect(IDLE, c.sample(5000, 1, CHARGING, 99, 100));
        expect(IDLE, full(c, 7089)); // 日志中两次成功相距 3089 ms
        expect(10000, c.sample(8000, 0, FULL, 100, 100));
        expect(IDLE, c.sample(8300, 1, CHARGING, 99, 100));
        expect(IDLE, full(c, 12000));
        expect(10000, c.sample(13000, 0, FULL, 100, 100));
        expect(IDLE, c.sample(23000, 0, FULL, 100, 100));
        expect(IDLE, full(c, 24000));
        expect(IDLE, c.sample(25000, 1, CHARGING, 99, 100));
        expect(IDLE, full(c, 26000));
        expect(10000, c.sample(27000, 0, FULL, 100, 100));
        expect(IDLE, c.sample(40000, 1, CHARGING, 98, 100));
        expect(3000, full(c, 41000));
        expect(0, full(c, 44000));
    }

    private static void retryOnlyFresh() {
        ChargeCycle c = ready();
        expect(2000, c.result(4000, false));
        expect(1500, full(c, 4500));
        expect(0, full(c, 6000));
        expect(5000, c.result(6000, false));
        if (!c.reconnect(6500)) throw new AssertionError("reconnect ignored");
        expect(1000, full(c, 6500));
        expect(0, full(c, 7500));
        expect(10000, c.result(7500, false));
        expect(IDLE, c.sample(8000, 1, CHARGING, 99, 100));
        expect(2000, full(c, 119000));
        expect(IDLE, full(c, 121000));
        expect(IDLE, full(c, 319000)); // 旧实现 5 分 15 秒后仍然发送
        if (!c.consumed() || c.reconnect(320000)) throw new AssertionError("stale retry");

        c = ready();
        expect(2000, c.result(4000, false));
        expect(10000, c.sample(6000, 0, FULL, 100, 100));
        expect(IDLE, full(c, 6500));
        c = charging();
        expect(3000, full(c, 1000));
        expect(IDLE, full(c, 200000)); // 休眠导致首次复查严重延迟

        c = ready();
        expect(2000, c.result(4000, false));
        expect(0, full(c, 6000));
        expect(IDLE, c.result(6000, true));
        expect(IDLE, full(c, 16000));
        if (c.reconnect(17000)) throw new AssertionError("retried after acceptance");

        c = ready();
        long now = 4000;
        int attempts = 0;
        while (full(c, now) == 0) {
            if (++attempts > 20) throw new AssertionError("unbounded retries");
            now += c.result(now, false);
        }
        expect(121000, now);
        expect(IDLE, full(c, 319000));
    }

    private static void startup() {
        for (boolean sent : new boolean[]{true, false}) {
            ChargeCycle c = new ChargeCycle(sent);
            expect(IDLE, full(c, 0));
            expect(IDLE, c.sample(1000, 1, CHARGING, 99, 100));
            expect(IDLE, full(c, 5000));
        }
        ChargeCycle c = new ChargeCycle(true);
        expect(IDLE, c.sample(0, 1, CHARGING, 65, 100));
        expect(3000, full(c, 3600000));
    }

    public static void main(String[] args) {
        rejectFalseFull();
        onePerCharge();
        retryOnlyFresh();
        startup();
        System.out.println("ChargeCycleTest passed: " + checks + " checks");
    }
}
