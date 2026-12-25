package dev.ohealth.bridge.miums;

import android.os.IBinder;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 面向业务层的统一 MiUMS 发布门面接口（按 {@code serviceId} 获取实例）。
 *
 * <p>默认实现按 {@code slot} 隔离待震动计数，避免多槽位并发发卡或单槽位撤卡时
 * 误清其他槽位的震动；同时支持通过 {@link #setFactory(Factory)} 在单测中 Mock。</p>
 */
public interface UmsChannel {
    interface Factory {
        UmsChannel create(String serviceId);
    }

    final class Registry {
        private static final Map<String, UmsChannel> CHANNELS =
                new ConcurrentHashMap<String, UmsChannel>();
        private static volatile Factory sFactory = new Factory() {
            @Override
            public UmsChannel create(String serviceId) {
                return new DefaultUmsChannel(serviceId);
            }
        };

        private Registry() {
        }

        static UmsChannel get(String serviceId) {
            if (serviceId == null || serviceId.isEmpty()) {
                throw new IllegalArgumentException("serviceId is empty");
            }
            UmsChannel existing = CHANNELS.get(serviceId);
            if (existing != null) {
                return existing;
            }
            UmsChannel created = sFactory.create(serviceId);
            UmsChannel raced = CHANNELS.putIfAbsent(serviceId, created);
            return raced != null ? raced : created;
        }

        static void setFactory(Factory factory) {
            if (factory == null) {
                throw new IllegalArgumentException("factory is null");
            }
            sFactory = factory;
            CHANNELS.clear();
        }
    }

    static UmsChannel of(String serviceId) {
        return Registry.get(serviceId);
    }

    static void setFactory(Factory factory) {
        Registry.setFactory(factory);
    }

    String serviceId();

    boolean isReady();

    boolean isReady(int slot);

    boolean publish(int slot, String uiDataJson, String fingerprint, String label, boolean vibrate);

    boolean publish(int slot, UmsFrame frame);

    boolean hasPendingWrite(int slot);

    void clear(int slot);

    void setNotificationKey(int slot, String key);

    void bindHostToken(int slot, IBinder token);

    void setNavSessionId(int slot, String navSessionId);

    boolean consumePendingVibrate(int slot);

    boolean consumePendingVibrate();

    void clearPendingVibrate(int slot);

    void clearPendingVibrate();

    /** 默认实现：委托给 {@link NativeSeedlingClient}，震动计数严格按槽位隔离。 */
    final class DefaultUmsChannel implements UmsChannel {
        private final String serviceId;
        private final Map<Integer, AtomicInteger> pendingVibrates =
                new ConcurrentHashMap<Integer, AtomicInteger>();

        DefaultUmsChannel(String serviceId) {
            this.serviceId = serviceId;
        }

        @Override
        public String serviceId() {
            return serviceId;
        }

        @Override
        public boolean isReady() {
            return isReady(0);
        }

        @Override
        public boolean isReady(int slot) {
            return NativeSeedlingClient.isReady() && clientForSlot(slot) != null;
        }

        @Override
        public boolean publish(int slot, String uiDataJson, String fingerprint,
                               String label, boolean vibrate) {
            return publish(slot, UmsFrame.builder(uiDataJson, fingerprint)
                    .label(label)
                    .vibrate(vibrate)
                    .build());
        }

        @Override
        public boolean publish(int slot, UmsFrame frame) {
            if (frame == null) {
                return false;
            }
            NativeSeedlingClient client = clientForSlot(slot);
            if (!NativeSeedlingClient.isReady() || client == null) {
                return false;
            }
            synchronized (client) {
                if (frame.notificationKey != null) {
                    client.setNotificationKey(frame.notificationKey);
                }
                if (frame.hostToken != null) {
                    client.bindHostToken(frame.hostToken);
                }
                if (frame.navSessionId != null) {
                    client.setNavSessionId(frame.navSessionId);
                }
            }
            AtomicInteger slotVib = vibrateCounter(slot);
            if (frame.vibrate) {
                slotVib.incrementAndGet();
            }
            boolean ok = client.publish(frame.uiDataJson, frame.fingerprint, frame.label);
            if (frame.vibrate && !ok) {
                decrementIfPositive(slotVib);
            }
            return ok;
        }

        @Override
        public boolean hasPendingWrite(int slot) {
            NativeSeedlingClient client = clientForSlot(slot);
            return client != null && client.hasPendingWrite();
        }

        @Override
        public void clear(int slot) {
            clearPendingVibrate(slot);
            NativeSeedlingClient client = clientForSlot(slot);
            if (client != null) {
                client.clear();
            }
        }

        @Override
        public void setNotificationKey(int slot, String key) {
            NativeSeedlingClient client = clientForSlot(slot);
            if (client != null) {
                client.setNotificationKey(key);
            }
        }

        @Override
        public void bindHostToken(int slot, IBinder token) {
            NativeSeedlingClient client = clientForSlot(slot);
            if (client != null) {
                client.bindHostToken(token);
            }
        }

        @Override
        public void setNavSessionId(int slot, String navSessionId) {
            NativeSeedlingClient client = clientForSlot(slot);
            if (client != null) {
                client.setNavSessionId(navSessionId);
            }
        }

        @Override
        public boolean consumePendingVibrate(int slot) {
            AtomicInteger counter = pendingVibrates.get(Integer.valueOf(slot));
            return counter != null && decrementIfPositive(counter);
        }

        @Override
        public boolean consumePendingVibrate() {
            for (AtomicInteger counter : pendingVibrates.values()) {
                if (decrementIfPositive(counter)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void clearPendingVibrate(int slot) {
            AtomicInteger counter = pendingVibrates.get(Integer.valueOf(slot));
            if (counter != null) {
                counter.set(0);
            }
        }

        @Override
        public void clearPendingVibrate() {
            for (AtomicInteger counter : pendingVibrates.values()) {
                counter.set(0);
            }
        }

        private AtomicInteger vibrateCounter(int slot) {
            Integer key = Integer.valueOf(slot);
            AtomicInteger existing = pendingVibrates.get(key);
            if (existing != null) {
                return existing;
            }
            AtomicInteger created = new AtomicInteger(0);
            AtomicInteger raced = pendingVibrates.putIfAbsent(key, created);
            return raced != null ? raced : created;
        }

        private static boolean decrementIfPositive(AtomicInteger counter) {
            while (true) {
                int current = counter.get();
                if (current <= 0) {
                    return false;
                }
                if (counter.compareAndSet(current, current - 1)) {
                    return true;
                }
            }
        }

        private NativeSeedlingClient clientForSlot(int slot) {
            try {
                return NativeSeedlingClient.forSlot(serviceId, slot);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
