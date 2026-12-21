package dev.ohealth.bridge.miums;

/** 纯 JVM 的 UMS 订阅账本检查，不依赖 Android 或目标设备。 */
public final class UmsSubscriptionLedgerTest {
    private static final String SID = "536879184";
    private static final String INST = "nav-1000";
    private static final String SESSION = "health-session";
    private static final long LEASE = 30000L;
    private static int checks;

    private static void check(boolean value) {
        checks++;
        if (!value) throw new AssertionError("check " + checks + " failed");
    }

    private static UmsSubscriptionLedger.Record subscribe(UmsSubscriptionLedger ledger,
            String channel, String nonce, long now) {
        return ledger.subscribe(SESSION, "com.heytap.health", SID, INST, channel, nonce,
                now, LEASE);
    }

    private static UmsSubscriptionLedger.Poll poll(UmsSubscriptionLedger ledger, String token,
            long generation, String digest, long now) {
        return ledger.poll(token, SESSION, true, SID, INST, generation, digest, now, LEASE);
    }

    public static void main(String[] args) {
        digestAndBackoff();
        subscriptionIdentity();
        serviceRouting();
        deliveryAckAndStaleResults();
        backoffAndExhaustion();
        fallbackConfirmation();
        reconnectAndSelectiveUnsubscribe();
        closeAndLease();
        persistenceAndDefensiveCopies();
        pruningAndCheckpoint();
        System.out.println("UmsSubscriptionLedgerTest checks=" + checks);
    }

    private static void digestAndBackoff() {
        String a = UmsSubscriptionLedger.digest("alpha");
        String b = UmsSubscriptionLedger.digest("beta");
        check(a.matches("[0-9a-f]{64}"));
        check(a.equals(UmsSubscriptionLedger.digest("alpha")));
        check(!a.equals(b));
        check(UmsSubscriptionLedger.backoffMs(1) == 80L);
        check(UmsSubscriptionLedger.backoffMs(2) == 160L);
        check(UmsSubscriptionLedger.backoffMs(3) == 320L);
        check(UmsSubscriptionLedger.backoffMs(4) == 600L);
        check(UmsSubscriptionLedger.backoffMs(8) == 600L);
    }

    private static void subscriptionIdentity() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record navA = subscribe(ledger, "card:a", "n1", 0L);
        UmsSubscriptionLedger.Record navB = subscribe(ledger, "card:b", "n2", 0L);
        check(navA != null && navB != null && !navA.token.equals(navB.token));
        check(ledger.subscribe(SESSION, "com.heytap.health", SID, INST, "card:a", "n1",
                10L, LEASE).token.equals(navA.token));
        UmsSubscriptionLedger.Record replaced = subscribe(ledger, "card:a", "n1-new", 20L);
        check(!replaced.token.equals(navA.token));
        check(UmsSubscriptionLedger.UNKNOWN.equals(poll(ledger, navA.token, 1L,
                UmsSubscriptionLedger.digest("x"), 21L).status));
        check(ledger.snapshot().size() == 2);

        // 数据模型不绑定导航；另一个 serviceId 可以独立登记和关闭。
        UmsSubscriptionLedger.Record other = ledger.subscribe(SESSION, "health", "999",
                "other-1", "card:x", "nx", 22L, LEASE);
        check(other != null && !other.token.equals(navB.token));
        check(ledger.closeService("999", null) == 1);
        check(ledger.snapshot().size() == 2);
        check(ledger.subscribe("", "health", SID, INST, "bad", "n", 0L, LEASE) == null);
        check(ledger.subscribe(SESSION, "health", SID, INST, "bad", "n", 0L, 0L) == null);
    }

    private static void serviceRouting() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record nav = subscribe(ledger, "card:a", "n1", 0L);
        UmsSubscriptionLedger.Record other = ledger.subscribe(SESSION, "health", "999",
                "other-1", "card:a", "n1", 0L, LEASE);
        long revision = ledger.revision();
        check(SID.equals(ledger.serviceIdOf(nav.token, SESSION)));
        check("999".equals(ledger.serviceIdOf(other.token, SESSION)));
        check(ledger.serviceIdOf(nav.token, "wrong") == null);
        check(ledger.serviceIdOf(nav.token, null) == null);
        check(ledger.serviceIdOf(null, SESSION) == null);
        check(ledger.serviceIdOf("missing", SESSION) == null);
        check(ledger.revision() == revision);
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, nav.token, 1L, "digest-a", 20L).status));
        UmsSubscriptionLedger.Record untouched = ledger.snapshot().get(1);
        check(untouched.token.equals(other.token) && untouched.generation == -1L && untouched.attempts == 0);
        check(untouched.leaseUntil == other.leaseUntil && untouched.lastSeenAt == other.lastSeenAt);
        check(ledger.unsubscribe(nav.token, SESSION) && ledger.serviceIdOf(nav.token, SESSION) == null);
        check("999".equals(ledger.serviceIdOf(other.token, SESSION)));
        check(UmsSubscriptionLedger.DELIVERY.equals(ledger.poll(other.token, SESSION, true,
                ledger.serviceIdOf(other.token, SESSION), "other-1", 2L, "digest-b", 21L, LEASE).status));
    }

    private static void deliveryAckAndStaleResults() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record record = subscribe(ledger, "card:a", "n1", 100L);
        String d1 = UmsSubscriptionLedger.digest("frame-1");
        String d2 = UmsSubscriptionLedger.digest("frame-2");
        UmsSubscriptionLedger.Poll first = poll(ledger, record.token, 7L, d1, 100L);
        check(UmsSubscriptionLedger.DELIVERY.equals(first.status));
        check(first.record.attempts == 1 && first.retryAfterMs == 80L);
        check(first.record.confirmed == false && d1.equals(first.record.expectedDigest));
        check(UmsSubscriptionLedger.WAIT.equals(poll(ledger, record.token, 7L, d1, 179L).status));
        check(UmsSubscriptionLedger.AWAITING_ACK.equals(ledger.deliveryResult(record.token,
                SESSION, 7L, d1, 0, true, 180L, LEASE)));
        check(UmsSubscriptionLedger.STALE.equals(ledger.acknowledge(record.token, SESSION, 6L,
                d1, 181L, LEASE)));
        check(UmsSubscriptionLedger.STALE.equals(ledger.acknowledge(record.token, SESSION, 7L,
                d2, 182L, LEASE)));
        check(UmsSubscriptionLedger.UNKNOWN.equals(ledger.acknowledge(record.token, "other", 7L,
                d1, 183L, LEASE)));
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.acknowledge(record.token, SESSION, 7L,
                d1, 184L, LEASE)));
        check(UmsSubscriptionLedger.CONFIRMED.equals(poll(ledger, record.token, 7L, d1,
                300L).status));

        // 当前代次的重复确认是幂等的；新内容到来后，上一代确认才变成迟到回报。
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.acknowledge(record.token, SESSION, 7L,
                d1, 301L, LEASE)));
        UmsSubscriptionLedger.Poll next = poll(ledger, record.token, 8L, d2, 400L);
        check(UmsSubscriptionLedger.DELIVERY.equals(next.status));
        check(next.record.attempts == 1 && !next.record.confirmed);
        check(UmsSubscriptionLedger.STALE.equals(ledger.acknowledge(record.token, SESSION, 7L,
                d1, 401L, LEASE)));
        check(UmsSubscriptionLedger.STALE.equals(ledger.deliveryResult(record.token, SESSION, 7L,
                d1, 1, true, 402L, LEASE)));
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.acknowledge(record.token, SESSION, 8L,
                d2, 403L, LEASE)));
        check(ledger.snapshot().get(0).confirmed);
    }

    private static void backoffAndExhaustion() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record record = subscribe(ledger, "card:a", "n1", 0L);
        String digest = UmsSubscriptionLedger.digest("retry-frame");
        long now = 0L;
        long[] delays = {80L, 160L, 320L, 600L, 600L, 600L, 600L, 600L};
        for (int attempt = 1; attempt <= 8; attempt++) {
            UmsSubscriptionLedger.Poll granted = poll(ledger, record.token, 1L, digest, now);
            check(UmsSubscriptionLedger.DELIVERY.equals(granted.status));
            check(granted.record.attempts == attempt);
            check(granted.retryAfterMs == delays[attempt - 1]);
            check(UmsSubscriptionLedger.RETRY.equals(ledger.deliveryResult(record.token, SESSION,
                    1L, digest, -2, true, now + 1L, LEASE)));
            long before = now + delays[attempt - 1] - 1L;
            if (before >= now + 1L) {
                String between = poll(ledger, record.token, 1L, digest, before).status;
                String expected = attempt < 8 ? UmsSubscriptionLedger.WAIT
                        : UmsSubscriptionLedger.EXHAUSTED;
                if (!expected.equals(between)) {
                    throw new AssertionError("attempt " + attempt + " at " + before
                            + " expected " + expected + " but was " + between);
                }
                checks++;
            }
            now += delays[attempt - 1];
        }
        check(UmsSubscriptionLedger.EXHAUSTED.equals(poll(ledger, record.token, 1L, digest,
                now).status));
        // 最后一次已送达的数据迟到确认仍代表宿主确实收下了它。
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.acknowledge(record.token, SESSION, 1L,
                digest, now + 1L, LEASE)));
        check(UmsSubscriptionLedger.CONFIRMED.equals(poll(ledger, record.token, 1L, digest,
                now + 2L).status));

        UmsSubscriptionLedger.Poll afterNew = poll(ledger, record.token, 2L,
                UmsSubscriptionLedger.digest("new-frame"), now + 3L);
        check(UmsSubscriptionLedger.DELIVERY.equals(afterNew.status));
        check(afterNew.record.attempts == 1 && !afterNew.record.confirmed);
    }

    private static void fallbackConfirmation() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record record = subscribe(ledger, "card:a", "n1", 0L);
        String digest = UmsSubscriptionLedger.digest("standard-race");
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, record.token, 1L, digest, 0L).status));
        check(UmsSubscriptionLedger.AWAITING_ACK.equals(ledger.deliveryResult(record.token,
                SESSION, 1L, digest, 0, false, 1L, LEASE)));
        // 模拟 createUIDataChannel 返回时 observe 尚未注册：第一次仅成功返回不算确认。
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, record.token, 1L, digest,
                80L).status));
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.deliveryResult(record.token, SESSION,
                1L, digest, 0, false, 81L, LEASE)));
        check(UmsSubscriptionLedger.CONFIRMED.equals(poll(ledger, record.token, 1L, digest,
                200L).status));

        UmsSubscriptionLedger.Record failed = subscribe(ledger, "card:b", "n2", 0L);
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, failed.token, 1L, digest, 0L).status));
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, failed.token, 1L, digest,
                80L).status));
        check(UmsSubscriptionLedger.RETRY.equals(ledger.deliveryResult(failed.token, SESSION, 1L,
                digest, -1, false, 81L, LEASE)));
        check(!ledger.snapshot().get(1).confirmed);
    }

    private static void reconnectAndSelectiveUnsubscribe() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record a = subscribe(ledger, "card:a", "n1", 0L);
        UmsSubscriptionLedger.Record b = subscribe(ledger, "card:b", "n2", 0L);
        String d1 = UmsSubscriptionLedger.digest("frame-1");
        for (UmsSubscriptionLedger.Record record : new UmsSubscriptionLedger.Record[]{a, b}) {
            check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, record.token, 1L, d1, 0L).status));
            check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.acknowledge(record.token, SESSION,
                    1L, d1, 1L, LEASE)));
        }
        check(ledger.reconnect(SESSION, a.token, 2L, LEASE) == 1);
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, a.token, 1L, d1, 2L).status));
        check(UmsSubscriptionLedger.CONFIRMED.equals(poll(ledger, b.token, 1L, d1, 2L).status));
        check(ledger.reconnect(SESSION, null, 3L, LEASE) == 2);
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, a.token, 1L, d1, 3L).status));
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, b.token, 1L, d1, 3L).status));

        check(!ledger.unsubscribe(a.token, "wrong-session"));
        check(ledger.unsubscribe(a.token, SESSION));
        check(UmsSubscriptionLedger.UNKNOWN.equals(poll(ledger, a.token, 1L, d1, 4L).status));
        check(ledger.snapshot().size() == 1);
        check(UmsSubscriptionLedger.WAIT.equals(poll(ledger, b.token, 1L, d1, 4L).status));
        check(!ledger.unsubscribe(a.token, SESSION));
    }

    private static void closeAndLease() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record a = subscribe(ledger, "card:a", "n1", 0L);
        UmsSubscriptionLedger.Record b = ledger.subscribe(SESSION, "health", "999",
                "other", "card:b", "n2", 0L, LEASE);
        check(UmsSubscriptionLedger.CLOSED.equals(ledger.poll(a.token, SESSION, false, SID, INST,
                1L, "digest", 1L, LEASE).status));
        check(ledger.snapshot().size() == 1 && ledger.snapshot().get(0).token.equals(b.token));
        check(ledger.reconnect("unknown-session", null, 2L, LEASE) == 0);
        check(ledger.pruneExpired(LEASE + 1L) == 1 && ledger.snapshot().isEmpty());
        check(UmsSubscriptionLedger.UNKNOWN.equals(ledger.poll(b.token, SESSION, true, "999",
                "other", 1L, "d", 1L, LEASE).status));

        UmsSubscriptionLedger.Record c = subscribe(ledger, "card:c", "n3", 100000L);
        UmsSubscriptionLedger.Record d = ledger.subscribe(SESSION, "health", SID, "nav-2000",
                "card:d", "n4", 100000L, LEASE);
        check(UmsSubscriptionLedger.CLOSED.equals(ledger.poll(c.token, SESSION, true, SID,
                "nav-2000", 1L, "d", 100001L, LEASE).status));
        check(ledger.snapshot().size() == 1 && ledger.snapshot().get(0).token.equals(d.token));
        // 每次 poll 都是租约心跳；即使长期只返回已确认，也不能被误清理。
        ledger.reconnect(SESSION, null, 100010L, LEASE);
        check(UmsSubscriptionLedger.DELIVERY.equals(ledger.poll(d.token, SESSION, true, SID,
                "nav-2000", 1L, "d", 100010L, LEASE).status));
        check(ledger.snapshot().size() == 1);
        check(UmsSubscriptionLedger.UNKNOWN.equals(ledger.poll(d.token, SESSION, true, SID,
                "nav-2000", 1L, "d", 100010L + LEASE + 1L, LEASE).status));
    }

    private static void persistenceAndDefensiveCopies() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record record = subscribe(ledger, "card:a", "n1", 100L);
        String digest = UmsSubscriptionLedger.digest("persisted");
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(ledger, record.token, 3L, digest, 100L).status));
        check(UmsSubscriptionLedger.CONFIRMED.equals(ledger.acknowledge(record.token, SESSION, 3L,
                digest, 110L, LEASE)));
        record.confirmed = false;
        check(ledger.snapshot().get(0).confirmed);
        UmsSubscriptionLedger restored = new UmsSubscriptionLedger();
        restored.replaceAll(ledger.snapshot());
        check(restored.snapshot().size() == 1);
        check(restored.snapshot().get(0).token.equals(record.token));
        check(UmsSubscriptionLedger.CONFIRMED.equals(poll(restored, record.token, 3L, digest,
                200L).status));
        check(UmsSubscriptionLedger.DELIVERY.equals(poll(restored, record.token, 4L,
                UmsSubscriptionLedger.digest("next"), 201L).status));
    }

    private static void pruningAndCheckpoint() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record stale = ledger.subscribe("old-session", "health", SID, INST,
                "card:old", "old", 0L, 100L);
        UmsSubscriptionLedger.Record fresh = ledger.subscribe("new-session", "health", SID, INST,
                "card:new", "new", 101L, 100L);
        check(stale != null && fresh != null);
        // 新会话登记时顺手清理其他会话的过期租约，记录数不会随健康进程重启持续增长。
        check(ledger.snapshot().size() == 1);
        check(ledger.snapshot().get(0).token.equals(fresh.token));

        UmsSubscriptionLedger.Checkpoint before = ledger.checkpoint();
        check(before.records.size() == 1);
        String digest = UmsSubscriptionLedger.digest("checkpoint");
        UmsSubscriptionLedger.Poll polled = ledger.poll(fresh.token, "new-session", true, SID,
                INST, 1L, digest, 102L, 100L);
        check(UmsSubscriptionLedger.DELIVERY.equals(polled.status));
        check(before.revision < ledger.revision());
        before.records.get(0).confirmed = true;
        check(!ledger.snapshot().get(0).confirmed);

        UmsSubscriptionLedger restart = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Checkpoint saved = ledger.checkpoint();
        restart.replaceAll(saved.records);
        check(restart.snapshot().size() == 1);
        check(UmsSubscriptionLedger.CONFIRMED.equals(restart.acknowledge(fresh.token,
                "new-session", 1L, digest, 103L, 100L)));

        UmsSubscriptionLedger reconnectPrune = new UmsSubscriptionLedger();
        UmsSubscriptionLedger.Record expired = reconnectPrune.subscribe("other", "health", SID,
                INST, "card:expired", "n1", 0L, 50L);
        check(expired != null);
        UmsSubscriptionLedger.Record active = reconnectPrune.subscribe(SESSION, "health", SID,
                INST, "card:active", "n2", 10L, 100L);
        check(active != null && reconnectPrune.snapshot().size() == 2);
        check(reconnectPrune.reconnect(SESSION, null, 55L, 100L) == 1);
        check(reconnectPrune.snapshot().size() == 1);
        check(reconnectPrune.snapshot().get(0).token.equals(active.token));
    }
}
