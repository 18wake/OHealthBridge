package dev.ohealth.bridge.miums;

import java.util.Arrays;
import java.util.List;

/** 高德原生卡片的健康侧待移除队列；纯 JVM，不依赖 Android。 */
public final class NativeCleanupQueueTest {
    private static int checks;

    private static void check(boolean value) {
        checks++;
        if (!value) throw new AssertionError("check " + checks + " failed");
    }

    public static void main(String[] args) {
        eligibilityChecks();
        dedupeAndOrderChecks();
        completionAndCancelChecks();
        System.out.println("NativeCleanupQueueTest checks=" + checks);
    }

    private static void eligibilityChecks() {
        NativeCleanupQueue queue = new NativeCleanupQueue();
        check(!queue.enqueue(false, true, 42));
        check(!queue.enqueue(true, false, 42));
        check(!queue.enqueue(true, true, -1));
        check(!queue.hasPending());
        check(queue.snapshot().isEmpty());
        check(queue.enqueue(true, true, 0));
        check(queue.hasPending());
    }

    private static void dedupeAndOrderChecks() {
        NativeCleanupQueue queue = new NativeCleanupQueue();
        check(queue.enqueue(true, true, 92));
        check(!queue.enqueue(true, true, 92));
        check(queue.enqueue(true, true, 93));
        List<Integer> snapshot = queue.snapshot();
        check(snapshot.equals(Arrays.asList(92, 93)));
        // 快照不是队列本身：之后入队不改写已取出的待办。
        check(queue.enqueue(true, true, 94));
        check(snapshot.equals(Arrays.asList(92, 93)));
        snapshot.clear();
        check(queue.hasPending());
        check(queue.snapshot().equals(Arrays.asList(92, 93, 94)));
    }

    private static void completionAndCancelChecks() {
        NativeCleanupQueue queue = new NativeCleanupQueue();
        check(queue.enqueue(true, true, 92));
        check(queue.enqueue(true, true, 93));
        check(!queue.remove(91));
        // 成功移除后即完成；旧的重复回调不能删除下一条待办。
        check(queue.remove(92));
        check(!queue.remove(92));
        check(queue.snapshot().equals(Arrays.asList(93)));
        // 同一 cardId 的下一次到期可以重新入队，不被上一轮已移除状态挡住。
        check(queue.enqueue(true, true, 92));
        check(queue.snapshot().equals(Arrays.asList(93, 92)));
        check(queue.remove(92));
        check(queue.remove(93));
        check(!queue.hasPending());
        check(queue.snapshot().isEmpty());
    }
}
