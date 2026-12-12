package dev.ohealth.bridge.battery;

import android.os.BatteryManager;

/** 仅由主线程驱动。所有时间均来自 elapsedRealtime，休眠不会延长重试窗口。 */
final class ChargeCycle {
    static final long IDLE = -1L;
    private static final long CONFIRM_MS = 3_000L;
    private static final long UNPLUG_MS = 10_000L;
    private static final long WINDOW_MS = 120_000L;

    private boolean consumed;
    private boolean armed;
    private boolean initial = true;
    private long unpluggedAt = IDLE;
    private long fullAt = IDLE;
    private long expiresAt = IDLE;
    private long retryAt;
    private int failures;

    ChargeCycle(boolean consumed) {
        this.consumed = consumed;
    }

    boolean consumed() {
        return consumed;
    }

    // 返回下一次复查间隔。0 允许发送，IDLE 表示等待新的电池广播。
    long sample(long now, int plugged, int status, int level, int scale) {
        if (plugged == 0) {
            if (unpluggedAt == IDLE) unpluggedAt = now;
            if (failures > 0) consumed = true;
            armed = false;
            fullAt = expiresAt = IDLE;
            retryAt = 0;
            failures = 0;
            if (!consumed) return IDLE;
            long remaining = unpluggedAt + UNPLUG_MS - now;
            if (remaining > 0) return remaining;
            consumed = false;
            return IDLE;
        }
        if (plugged < 0 || scale <= 0 || level < 0 || level > scale) {
            fullAt = IDLE;
            return IDLE;
        }
        if (unpluggedAt != IDLE && now - unpluggedAt >= UNPLUG_MS) consumed = false;
        unpluggedAt = IDLE;
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING;
        // 进程离线期间可能经历了拔插。启动时明显低于满电才解除上轮去重。
        if (initial && charging && level * 100L < scale * 99L) consumed = false;
        initial = false;
        // 冷启动或重新插线时就已经满电，不因后续 99% ↔ 100% 波动补发。
        if (!armed && level == scale) consumed = true;
        if (consumed) return IDLE;
        if (expiresAt != IDLE && now >= expiresAt) {
            consumed = true;
            return IDLE;
        }
        if (level < scale || (!charging && status != BatteryManager.BATTERY_STATUS_FULL)) {
            fullAt = IDLE;
            if (charging && level < scale) armed = true;
            return IDLE;
        }
        if (!armed) return IDLE;
        if (fullAt == IDLE) fullAt = now;
        if (now - fullAt >= WINDOW_MS) {
            consumed = true;
            return IDLE;
        }
        long due = Math.max(fullAt + CONFIRM_MS, retryAt);
        if (expiresAt != IDLE) due = Math.min(due, expiresAt);
        return Math.max(0L, due - now);
    }

    long result(long now, boolean accepted) {
        if (accepted) {
            consumed = true;
            return IDLE;
        }
        if (expiresAt == IDLE) expiresAt = fullAt + WINDOW_MS;
        failures++;
        long delay = failures == 1 ? 2_000L : failures == 2 ? 5_000L : 10_000L;
        retryAt = Math.min(now + delay, expiresAt);
        return Math.max(0L, retryAt - now);
    }

    boolean reconnect(long now) {
        if (consumed || failures == 0 || fullAt == IDLE) return false;
        retryAt = Math.min(retryAt, now + 1_000L);
        return true;
    }
}
