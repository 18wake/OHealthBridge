package dev.ohealth.bridge.miums;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Map;

/** 一个服务的运行状态和持久化格式。由 Provider 的 STATE_LOCK 串行访问。 */
final class ServiceState {
    final ServiceSlot slot;
    final UmsBusiness business;
    // UPK 覆盖由服务共享。服务内的时间戳也要唯一，供没有实例号的旧插件反查卡位。
    final ServiceState primary;
    private long lastStarted;
    final String stateKey;
    final String versionKey;
    final String overrideFile;
    boolean active;
    String uiData;
    String digest;
    long generation;
    long decisionTime;
    long deadline;
    String variant;
    long overrideVersion;
    String notificationKey = "";
    String navSessionId = "";
    long lastTtlMs;
    boolean terminal;

    ServiceState(UmsBusiness business) {
        this(new ServiceSlot(business, 0), null);
    }

    ServiceState(ServiceSlot slot, ServiceState first) {
        this.slot = slot;
        business = slot.business;
        primary = slot.index == 0 ? this : first;
        if (primary == null || primary.business != business || primary.slot.index != 0) {
            throw new IllegalArgumentException("missing primary slot");
        }
        stateKey = "state_" + slot.storageId;
        versionKey = "version_" + business.serviceId();
        overrideFile = business.serviceId() + "_override.upk";
        variant = business.defaultVariant();
    }

    String instanceId() {
        return active ? slot.instanceId(decisionTime) : "";
    }

    long effectiveVersion() {
        return primary.overrideVersion != 0L ? primary.overrideVersion : business.upk(variant).version;
    }

    /** 宿主按服务号和版本查询。缺少版本且活动卡的模板不同时，不能任选第一张。 */
    static ServiceState templateFor(Iterable<ServiceState> states, String serviceId, String version) {
        ServiceState first = null;
        ServiceState selected = null;
        boolean active = false;
        for (ServiceState state : states) {
            if (!state.slot.serviceId.equals(serviceId)) continue;
            if (state.business.instanceCount() == 1) return state;
            if (state.slot.index == 0) first = state;
            if (!state.active) continue;
            active = true;
            if (!state.matchesVersion(version)) continue;
            if (selected == null) {
                selected = state;
            } else if (selected.effectiveVersion() != state.effectiveVersion()
                    || (state.primary.overrideVersion == 0L && !selected.variant.equals(state.variant))) {
                return null;
            }
        }
        if (!active && first != null && first.matchesVersion(version)) return first;
        return selected;
    }

    boolean matchesVersion(String version) {
        return version == null || version.isEmpty() || version.equals(String.valueOf(effectiveVersion()));
    }

    long defaultVersion() {
        return business.upk(business.defaultVariant()).version;
    }

    long nextOverrideVersion() {
        return (primary.overrideVersion != 0L ? primary.overrideVersion : defaultVersion()) + 1L;
    }

    /** 返回是否需要重建决策。相同帧仅续期，切换模板时旧实例必须失效。 */
    boolean update(UmsBusiness.Frame frame, String data, String hash, long now, long requestedDeadline) {
        long limit = Math.min(now + Math.min(frame.ttlMs, business.maxTtlMs()), requestedDeadline);
        if (limit <= now) throw new IllegalArgumentException("expired frame");
        boolean restart = !active || now >= deadline || !frame.variant.equals(variant);
        if (restart) {
            decisionTime = Math.max(now, primary.lastStarted + 1L);
            primary.lastStarted = decisionTime;
        }
        if (restart || !data.equals(uiData)) generation++;
        active = true;
        uiData = data;
        digest = hash;
        variant = frame.variant;
        deadline = limit;
        lastTtlMs = frame.ttlMs;
        terminal = frame.terminal;
        return restart;
    }

    void reset() {
        active = false;
        uiData = digest = null;
        decisionTime = deadline = 0L;
        variant = business.defaultVariant();
        notificationKey = "";
        navSessionId = "";
        lastTtlMs = 0L;
        terminal = false;
        generation++;
    }

    String encode() throws JSONException {
        return new JSONObject().put("active", active).put("uiData", uiData == null ? JSONObject.NULL : uiData)
                .put("generation", generation).put("decisionTime", decisionTime)
                .put("deadline", deadline).put("variant", variant)
                .put("notificationKey", notificationKey == null ? "" : notificationKey)
                .put("navSessionId", navSessionId == null ? "" : navSessionId)
                .put("lastTtlMs", lastTtlMs).put("terminal", terminal).toString();
    }

    /** 旧版 putString(null) 会移除 uiData，已清空的状态也要保留原代次。 */
    boolean restore(Map<String, ?> prefs) throws JSONException {
        boolean legacy = slot.isLegacy() && prefs.containsKey("active");
        JSONObject saved;
        if (prefs.containsKey(stateKey)) {
            saved = new JSONObject((String) prefs.get(stateKey));
        } else if (legacy) {
            saved = new JSONObject(prefs);
        } else {
            saved = new JSONObject();
        }
        String data = saved.isNull("uiData") ? null : saved.optString("uiData", null);
        String template = saved.optString("variant", "");
        if (template.isEmpty()) {
            template = data == null ? business.defaultVariant() : business.accept(data).variant;
        }
        business.upk(template); // 避免损坏的模板名影响其他业务的决策查询。
        active = saved.optBoolean("active", false);
        uiData = data;
        digest = data == null ? null : UmsSubscriptionLedger.digest(data);
        generation = saved.optLong("generation", 0L);
        decisionTime = saved.optLong("decisionTime", 0L);
        if (active) primary.lastStarted = Math.max(primary.lastStarted, decisionTime);
        deadline = saved.optLong("deadline", 0L);
        variant = template;
        notificationKey = saved.optString("notificationKey", "");
        navSessionId = saved.optString("navSessionId", "");
        lastTtlMs = saved.optLong("lastTtlMs", 0L);
        terminal = saved.optBoolean("terminal", false);
        return legacy;
    }

    /** 返回是否需要清理旧键，新键与旧键同时存在时只使用新值。 */
    boolean restoreOverride(Map<String, ?> prefs) {
        boolean legacy = slot.isLegacy() && prefs.containsKey("version");
        Object value = prefs.containsKey(versionKey) ? prefs.get(versionKey) : legacy ? prefs.get("version") : null;
        long version = value instanceof Long ? (Long) value : 0L;
        overrideVersion = version == defaultVersion() ? 0L : version;
        return legacy;
    }
}
