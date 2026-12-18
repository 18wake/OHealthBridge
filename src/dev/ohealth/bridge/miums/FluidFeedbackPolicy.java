package dev.ohealth.bridge.miums;

/** 高德原生导航只在新卡首次出现时提醒，后续内容和进度静默更新。 */
final class FluidFeedbackPolicy {
    private boolean active;

    synchronized int onStandard(boolean ending) {
        if (ending) {
            active = false;
            return 0;
        }
        if (active) return 0;
        active = true;
        return 1;
    }

    synchronized void reset() {
        active = false;
    }
}
