package dev.ohealth.bridge.miums;

import android.os.IBinder;

/**
 * 面向 {@link UmsChannel#publish(int, UmsFrame)} 的不可变帧值对象。
 *
 * <p>把 JSON 载荷、去重指纹、震动标记与元数据（{@code notificationKey} /
 * {@code hostToken} / {@code navSessionId}）打包为一次原子提交，避免分步
 * setter 在多线程下发生竞态。</p>
 */
public final class UmsFrame {
    public final String uiDataJson;
    public final String fingerprint;
    public final String label;
    public final boolean vibrate;
    public final String notificationKey;
    public final IBinder hostToken;
    public final String navSessionId;

    private UmsFrame(Builder b) {
        this.uiDataJson = b.uiDataJson;
        this.fingerprint = b.fingerprint;
        this.label = b.label;
        this.vibrate = b.vibrate;
        this.notificationKey = b.notificationKey;
        this.hostToken = b.hostToken;
        this.navSessionId = b.navSessionId;
    }

    public static Builder builder(String uiDataJson, String fingerprint) {
        return new Builder(uiDataJson, fingerprint);
    }

    public static final class Builder {
        private final String uiDataJson;
        private final String fingerprint;
        private String label = "";
        private boolean vibrate;
        private String notificationKey;
        private IBinder hostToken;
        private String navSessionId;

        private Builder(String uiDataJson, String fingerprint) {
            this.uiDataJson = uiDataJson;
            this.fingerprint = fingerprint;
        }

        public Builder label(String label) {
            this.label = label == null ? "" : label;
            return this;
        }

        public Builder vibrate(boolean vibrate) {
            this.vibrate = vibrate;
            return this;
        }

        public Builder notificationKey(String notificationKey) {
            this.notificationKey = notificationKey;
            return this;
        }

        public Builder hostToken(IBinder hostToken) {
            this.hostToken = hostToken;
            return this;
        }

        public Builder navSessionId(String navSessionId) {
            this.navSessionId = navSessionId;
            return this;
        }

        public UmsFrame build() {
            return new UmsFrame(this);
        }
    }
}
