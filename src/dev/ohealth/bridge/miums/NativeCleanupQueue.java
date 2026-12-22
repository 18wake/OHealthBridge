package dev.ohealth.bridge.miums;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 健康进程待主动移除的高德原生卡片。
 *
 * <p>队列只保存 cardId，不依附实时通道：Provider 失联时端点可能先被关闭或替换，
 * 但已经显示过的旧卡仍需保留到健康侧移除成功为止。</p>
 */
final class NativeCleanupQueue {
    private final LinkedHashSet<Integer> pending = new LinkedHashSet<>();

    synchronized boolean enqueue(boolean navigationBusiness, boolean endpointOpen, int cardId) {
        if (!navigationBusiness || !endpointOpen || cardId < 0) return false;
        return pending.add(cardId);
    }

    synchronized List<Integer> snapshot() {
        return new ArrayList<>(pending);
    }

    synchronized boolean remove(int cardId) {
        return pending.remove(cardId);
    }

    synchronized boolean hasPending() {
        return !pending.isEmpty();
    }
}
