package dev.ohealth.bridge.miums;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * UMS 进程持有的通用订阅账本。
 *
 * <p>账本只认识业务编号、业务实例和宿主通道，不解析导航载荷，也不执行 IPC。
 * 时间由调用方传入，便于 Provider 使用墙钟、单元测试使用确定性时钟。</p>
 */
final class UmsSubscriptionLedger {
    static final int MAX_ATTEMPTS = 8;
    static final long DEFAULT_LEASE_MS = 15000L;

    static final String UNKNOWN = "UNKNOWN";
    static final String CLOSED = "CLOSED";
    static final String WAIT = "WAIT";
    static final String DELIVERY = "DELIVERY";
    static final String CONFIRMED = "CONFIRMED";
    static final String EXHAUSTED = "EXHAUSTED";
    static final String STALE = "STALE";
    static final String AWAITING_ACK = "AWAITING_ACK";
    static final String RETRY = "RETRY";

    static final class Record {
        String token;
        String session;
        String subscriber;
        String serviceId;
        String serviceInstanceId;
        String channelId;
        String nonce;
        long generation = -1L;
        String expectedDigest;
        int attempts;
        boolean confirmed;
        long nextAttemptAt;
        long leaseUntil;
        long lastSeenAt;
        long createdAt;
        long ackedAt;

        Record copy() {
            Record other = new Record();
            other.token = token;
            other.session = session;
            other.subscriber = subscriber;
            other.serviceId = serviceId;
            other.serviceInstanceId = serviceInstanceId;
            other.channelId = channelId;
            other.nonce = nonce;
            other.generation = generation;
            other.expectedDigest = expectedDigest;
            other.attempts = attempts;
            other.confirmed = confirmed;
            other.nextAttemptAt = nextAttemptAt;
            other.leaseUntil = leaseUntil;
            other.lastSeenAt = lastSeenAt;
            other.createdAt = createdAt;
            other.ackedAt = ackedAt;
            return other;
        }
    }

    static final class Poll {
        final String status;
        final Record record;
        final long retryAfterMs;

        Poll(String status, Record record, long retryAfterMs) {
            this.status = status;
            this.record = record;
            this.retryAfterMs = Math.max(0L, retryAfterMs);
        }
    }

    /** 同一把账本锁内取得的版本与记录副本，供持久化避免旧版本覆盖新版本。 */
    static final class Checkpoint {
        final long revision;
        final List<Record> records;

        Checkpoint(long revision, List<Record> records) {
            this.revision = revision;
            this.records = records;
        }
    }

    private final Map<String, Record> records = new LinkedHashMap<>();
    private long revision;

    static long backoffMs(int attempts) {
        int exponent = Math.min(Math.max(attempts, 1) - 1, 3);
        return Math.min(600L, 80L << exponent);
    }

    static String digest(String data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest((data == null ? "" : data).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) out.append(String.format("%02x", b & 0xff));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    synchronized long revision() {
        return revision;
    }

    /** 只读查找令牌所属业务。租约检查和续期仍由 poll 负责。 */
    synchronized String serviceIdOf(String token, String session) {
        Record record = token == null ? null : records.get(token);
        return record != null && record.session.equals(session) ? record.serviceId : null;
    }

    /** 租约、确认、重试仍只由原有状态机推进，路由查询不改变记录。 */
    synchronized String instanceIdOf(String token, String session) {
        Record record = token == null ? null : records.get(token);
        return record != null && record.session.equals(session) ? record.serviceInstanceId : null;
    }

    synchronized Record subscribe(String session, String subscriber, String serviceId,
                                  String serviceInstanceId, String channelId, String nonce,
                                  long now, long leaseMs) {
        if (blank(session) || blank(subscriber) || blank(serviceId) || blank(serviceInstanceId)
                || blank(channelId) || blank(nonce) || leaseMs <= 0L) return null;
        pruneExpired(now);
        Record existing = null;
        Iterator<Record> iterator = records.values().iterator();
        while (iterator.hasNext()) {
            Record candidate = iterator.next();
            if (!candidate.session.equals(session) || !candidate.serviceId.equals(serviceId)
                    || !serviceInstanceId.equals(candidate.serviceInstanceId)
                    || !candidate.channelId.equals(channelId)) continue;
            if (candidate.nonce.equals(nonce)) {
                existing = candidate;
                break;
            }
            iterator.remove();
            revision++;
        }
        if (existing != null) {
            existing.subscriber = subscriber;
            existing.lastSeenAt = now;
            existing.leaseUntil = now + leaseMs;
            return existing.copy();
        }
        Record record = new Record();
        record.token = UUID.randomUUID().toString();
        record.session = session;
        record.subscriber = subscriber;
        record.serviceId = serviceId;
        record.serviceInstanceId = serviceInstanceId;
        record.channelId = channelId;
        record.nonce = nonce;
        record.createdAt = now;
        record.lastSeenAt = now;
        record.leaseUntil = now + leaseMs;
        records.put(record.token, record);
        revision++;
        return record.copy();
    }

    /** 登记心跳并原子领取一次投递；领取即消耗一次尝试。 */
    synchronized Poll poll(String token, String session, boolean active,
                           String activeServiceId, String activeInstanceId,
                           long activeGeneration, String activeDigest,
                           long now, long leaseMs) {
        Record record = token == null ? null : records.get(token);
        if (record == null || !record.session.equals(session)) return new Poll(UNKNOWN, null, 0L);
        if (now > record.leaseUntil) {
            records.remove(token);
            revision++;
            return new Poll(UNKNOWN, null, 0L);
        }
        record.lastSeenAt = now;
        record.leaseUntil = now + Math.max(1L, leaseMs);
        if (!active || blank(activeDigest) || !record.serviceId.equals(activeServiceId)
                || !record.serviceInstanceId.equals(activeInstanceId)) {
            records.remove(token);
            revision++;
            return new Poll(CLOSED, null, 0L);
        }
        if (record.generation != activeGeneration
                || !activeDigest.equals(record.expectedDigest)) {
            record.generation = activeGeneration;
            record.expectedDigest = activeDigest;
            record.attempts = 0;
            record.confirmed = false;
            record.nextAttemptAt = now;
            record.ackedAt = 0L;
            revision++;
        }
        if (record.confirmed) return new Poll(CONFIRMED, record.copy(), 0L);
        if (record.attempts >= MAX_ATTEMPTS) return new Poll(EXHAUSTED, record.copy(), 0L);
        if (now < record.nextAttemptAt) {
            return new Poll(WAIT, record.copy(), record.nextAttemptAt - now);
        }
        record.attempts++;
        record.nextAttemptAt = now + backoffMs(record.attempts);
        revision++;
        return new Poll(DELIVERY, record.copy(), record.nextAttemptAt - now);
    }

    /** 宿主回调或健康通道结果回报；旧代次、旧内容和其他会话的回报一律不生效。 */
    synchronized String deliveryResult(String token, String session, long generation,
                                       String digest, int result, boolean ackCapable,
                                       long now, long leaseMs) {
        Record record = token == null ? null : records.get(token);
        if (record == null || !record.session.equals(session)) return UNKNOWN;
        if (now > record.leaseUntil) {
            records.remove(token);
            revision++;
            return UNKNOWN;
        }
        record.lastSeenAt = now;
        record.leaseUntil = now + Math.max(1L, leaseMs);
        if (record.generation != generation || record.expectedDigest == null
                || !record.expectedDigest.equals(digest)) return STALE;
        if (record.confirmed) return CONFIRMED;
        if (result != 0) {
            return RETRY;
        }
        // 部分 Standard 路径在 createUIDataChannel 返回后才注册 observe，
        // 没有确认 Hook 时沿用旧策略：第二次成功返回才视为确认。
        if (!ackCapable && record.attempts > 1) {
            record.confirmed = true;
            record.ackedAt = now;
            record.nextAttemptAt = 0L;
            revision++;
            return CONFIRMED;
        }
        return AWAITING_ACK;
    }

    synchronized String acknowledge(String token, String session, long generation,
                                    String digest, long now, long leaseMs) {
        Record record = token == null ? null : records.get(token);
        if (record == null || !record.session.equals(session)) return UNKNOWN;
        if (now > record.leaseUntil) {
            records.remove(token);
            revision++;
            return UNKNOWN;
        }
        record.lastSeenAt = now;
        record.leaseUntil = now + Math.max(1L, leaseMs);
        if (record.generation != generation || record.expectedDigest == null
                || !record.expectedDigest.equals(digest) || record.attempts <= 0) return STALE;
        if (!record.confirmed) {
            record.confirmed = true;
            record.ackedAt = now;
            record.nextAttemptAt = 0L;
            revision++;
        }
        return CONFIRMED;
    }

    synchronized int reconnect(String session, String tokenOrNull, long now, long leaseMs) {
        pruneExpired(now);
        int changed = 0;
        for (Record record : records.values()) {
            if (!record.session.equals(session)
                    || (tokenOrNull != null && !record.token.equals(tokenOrNull))) continue;
            record.lastSeenAt = now;
            record.leaseUntil = now + Math.max(1L, leaseMs);
            record.generation = -1L;
            record.expectedDigest = null;
            record.attempts = 0;
            record.confirmed = false;
            record.nextAttemptAt = now;
            record.ackedAt = 0L;
            changed++;
        }
        if (changed > 0) revision++;
        return changed;
    }

    synchronized boolean unsubscribe(String token, String session) {
        Record record = token == null ? null : records.get(token);
        if (record == null || !record.session.equals(session)) return false;
        records.remove(token);
        revision++;
        return true;
    }

    synchronized int closeService(String serviceId, String serviceInstanceIdOrNull) {
        int removed = 0;
        Iterator<Record> iterator = records.values().iterator();
        while (iterator.hasNext()) {
            Record record = iterator.next();
            if (record.serviceId.equals(serviceId) && (serviceInstanceIdOrNull == null
                    || record.serviceInstanceId.equals(serviceInstanceIdOrNull))) {
                iterator.remove();
                removed++;
            }
        }
        if (removed > 0) revision++;
        return removed;
    }

    synchronized int pruneExpired(long now) {
        int removed = 0;
        Iterator<Record> iterator = records.values().iterator();
        while (iterator.hasNext()) {
            if (now > iterator.next().leaseUntil) {
                iterator.remove();
                removed++;
            }
        }
        if (removed > 0) revision++;
        return removed;
    }

    synchronized List<Record> snapshot() {
        List<Record> result = new ArrayList<>();
        for (Record record : records.values()) result.add(record.copy());
        return result;
    }

    synchronized Checkpoint checkpoint() {
        return new Checkpoint(revision, snapshot());
    }

    synchronized void replaceAll(Collection<Record> restored) {
        records.clear();
        if (restored != null) {
            for (Record record : restored) {
                if (record != null && !blank(record.token) && !blank(record.session)
                        && !blank(record.serviceId) && !blank(record.channelId)) {
                    records.put(record.token, record.copy());
                }
            }
        }
        revision++;
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
