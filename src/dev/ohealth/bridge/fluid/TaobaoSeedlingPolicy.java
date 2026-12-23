package dev.ohealth.bridge.fluid;

import java.util.Collection;

/**
 * Pure-Java single-slot state machine for Taobao flash-buy notifications.
 * It owns ordering, fingerprint dedup, pending retry and exact-key removal;
 * Android parsing and the native client are supplied by the channel adapter.
 */
final class TaobaoSeedlingPolicy<T> {
    static final int PUBLISHED = 1;
    static final int PENDING = 0;
    /** The native client was never ready, so this frame was never submitted. */
    static final int NOT_READY = -1;
    static final int MAX_PENDING_ATTEMPTS = 5;
    static final long RETRY_DELAY_MS = 1000L;

    interface Publisher<T> {
        /** PUBLISHED only after provider acceptance without a queued write. */
        int publish(String key, T data, String fingerprint);
        void clear();
    }

    static final class Frame<T> {
        final T data;
        final String fingerprint;
        final boolean ended;

        Frame(T data, String fingerprint, boolean ended) {
            this.data = data;
            this.fingerprint = fingerprint;
            this.ended = ended;
        }
    }

    private static final class Pending<T> {
        final String key;
        final Frame<T> frame;
        final long version;
        long postTime;
        int attempts;
        /** True once any publish reached the native client (or may have done so). */
        boolean submitted;

        Pending(String key, Frame<T> frame, long version, long postTime) {
            this.key = key;
            this.frame = frame;
            this.version = version;
            this.postTime = postTime;
        }
    }

    private final Publisher<T> publisher;
    private String activeKey;
    /** High-water mark, retained after removal so an old replay cannot win. */
    private long activePostTime = Long.MIN_VALUE;
    private String activeFingerprint;
    /** Last pending frame that exhausted its bounded retry budget. */
    private String failedKey;
    private String failedFingerprint;
    private boolean failedUnsubmitted;
    private String endedKey;
    private String endedFingerprint;
    private Pending<T> pending;
    private long pendingClock;

    TaobaoSeedlingPolicy(Publisher<T> publisher) {
        this.publisher = publisher;
    }

    /** A flash frame is always consumed, even when it is pending or stale. */
    synchronized boolean handleFlash(String key, long postTime, Frame<T> frame) {
        if (!key.equals(activeKey)) {
            // Equal timestamps are stale after an explicit removal: a removed
            // snapshot must not revive on its next replay.  A real newer frame
            // still has a strictly newer postTime.
            if (postTime < activePostTime
                    || (activeKey == null && postTime == activePostTime)) {
                return true;
            }
            activeKey = key;
            activePostTime = postTime;
            activeFingerprint = null;
            clearFailedLocked();
            clearPendingLocked();
            endedKey = null;
            endedFingerprint = null;
        } else {
            // Older snapshots of the same key (including a delayed cancel or a
            // pre-terminal frame) must not move progress backwards or revive.
            if (postTime < activePostTime) {
                return true;
            }
            if (postTime > activePostTime) {
                activePostTime = postTime;
            }
        }

        if (frame.ended && key.equals(endedKey)
                && frame.fingerprint.equals(endedFingerprint)) {
            return true;
        }
        if (key.equals(failedKey) && frame.fingerprint.equals(failedFingerprint)) {
            // The same submitted frame exhausted its five attempts: ordinary
            // replays must not reopen the budget.  A frame that never reached
            // the native client may probe once after readiness changes; only an
            // actual submission opens one fresh pending window.
            if (!failedUnsubmitted) {
                return true;
            }
            int outcome = publishOutcomeLocked(key, frame);
            if (outcome == NOT_READY) {
                return true;
            }
            if (outcome == PUBLISHED) {
                markPublishedLocked(key, frame);
                return true;
            }
            clearFailedLocked();
            pendingClock++;
            pending = new Pending<T>(key, frame, pendingClock, postTime);
            pending.submitted = true;
            return true;
        }
        if (failedKey != null && !key.equals(failedKey)) {
            clearFailedLocked();
        } else if (failedKey != null && !frame.fingerprint.equals(failedFingerprint)) {
            clearFailedLocked();
        }
        if (frame.fingerprint.equals(activeFingerprint) && pending == null) {
            return true;
        }
        if (pending != null && key.equals(pending.key)
                && frame.fingerprint.equals(pending.frame.fingerprint)) {
            // Duplicate notification/replay of the same queued frame joins the
            // existing attempt budget instead of extending its retry window.
            if (postTime > pending.postTime) {
                pending.postTime = postTime;
            }
            return true;
        }
        attemptPublishLocked(key, postTime, frame);
        return true;
    }

    /**
     * Lost scene, cancel without a scene, secret content or a group summary.
     * Only the notification that owns the slot is consumed and cleared.
     */
    synchronized boolean handleLost(String key, long postTime) {
        boolean owned = key.equals(activeKey) || key.equals(endedKey);
        if (owned) {
            if (postTime < activePostTime) {
                // A stale cancel/private snapshot cannot clear a newer frame.
                return true;
            }
            removeLocked(key);
        }
        return owned;
    }

    synchronized long pendingVersion() {
        return pending == null ? 0L : pending.version;
    }

    synchronized boolean retryPending(long version) {
        final Pending<T> current = pending;
        if (current == null || current.version != version
                || !current.key.equals(activeKey)) {
            return false;
        }
        if (current.attempts >= MAX_PENDING_ATTEMPTS) {
            failPendingLocked(current, !current.submitted);
            clearPendingLocked();
            return false;
        }
        current.attempts++;
        int outcome = publishOutcomeLocked(current.key, current.frame);
        if (outcome == PUBLISHED) {
            markPublishedLocked(current.key, current.frame);
            return false;
        }
        if (outcome == PENDING) {
            current.submitted = true;
        }
        if (current.attempts >= MAX_PENDING_ATTEMPTS) {
            failPendingLocked(current, !current.submitted);
            clearPendingLocked();
            return false;
        }
        return true;
    }

    synchronized void remove(String key) {
        if (key != null && !key.isEmpty()) {
            removeLocked(key);
        }
    }

    synchronized boolean owns(String key) {
        return key != null && (key.equals(activeKey) || key.equals(endedKey));
    }

    /**
     * Reconnect replay knows the current active notification keys.  If this
     * slot's owner disappeared, cancel its pending write and reset the ordering
     * floor so a still-active older order can be selected again.
     */
    synchronized void reconcileReplay(Collection<String> activeKeys) {
        if (activeKey == null || !activeKeys.contains(activeKey)) {
            final boolean hadOwner = activeKey != null;
            clearPendingLocked();
            activeKey = null;
            activePostTime = Long.MIN_VALUE;
            activeFingerprint = null;
            clearFailedLocked();
            endedKey = null;
            endedFingerprint = null;
            if (hadOwner) {
                try {
                    publisher.clear();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    synchronized String activeKeyForTests() {
        return activeKey;
    }

    private void attemptPublishLocked(String key, long postTime, Frame<T> frame) {
        int outcome = publishOutcomeLocked(key, frame);
        if (outcome == PUBLISHED) {
            markPublishedLocked(key, frame);
            return;
        }
        pendingClock++;
        pending = new Pending<T>(key, frame, pendingClock, postTime);
        pending.submitted = outcome != NOT_READY;
    }

    private int publishOutcomeLocked(String key, Frame<T> frame) {
        try {
            return publisher.publish(key, frame.data, frame.fingerprint);
        } catch (Throwable ignored) {
            // An exception may have happened after a local queued write was
            // cached; treat it as submitted so ordinary replays stay bounded.
            return PENDING;
        }
    }

    private void markPublishedLocked(String key, Frame<T> frame) {
        pending = null;
        pendingClock++;
        activeFingerprint = frame.fingerprint;
        if (key.equals(failedKey)) {
            clearFailedLocked();
        }
        if (frame.ended) {
            endedKey = key;
            endedFingerprint = frame.fingerprint;
        } else if (key.equals(endedKey)) {
            endedKey = null;
            endedFingerprint = null;
        }
    }

    private void clearPendingLocked() {
        if (pending != null) {
            pending = null;
            pendingClock++;
        }
    }

    private void failPendingLocked(Pending<T> current, boolean neverSubmitted) {
        failedKey = current.key;
        failedFingerprint = current.frame.fingerprint;
        failedUnsubmitted = neverSubmitted;
        if (current.key.equals(activeKey)) {
            // The publisher may have cached this failed frame as a local queued
            // write.  The previous successful frame is no longer the native
            // mirror, so a newer replay of it must not be deduplicated.
            activeFingerprint = null;
            if (current.key.equals(endedKey)) {
                endedKey = null;
                endedFingerprint = null;
            }
        }
    }

    private void removeLocked(String key) {
        if (key.equals(endedKey)) {
            endedKey = null;
            endedFingerprint = null;
        }
        if (pending != null && key.equals(pending.key)) {
            clearPendingLocked();
        }
        if (!key.equals(activeKey)) {
            return;
        }
        activeKey = null;
        activeFingerprint = null;
        if (key.equals(failedKey)) {
            clearFailedLocked();
        }
        try {
            publisher.clear();
        } catch (Throwable ignored) {
        }
    }

    private void clearFailedLocked() {
        failedKey = null;
        failedFingerprint = null;
        failedUnsubmitted = false;
    }
}
