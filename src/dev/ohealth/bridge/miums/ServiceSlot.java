package dev.ohealth.bridge.miums;

/**
 * 已登记业务的一个固定卡位。卡位用于本地存储和调度，实例号只在本轮生命周期内有效。
 * 不用外部传入的字符串构造文件名或分配新卡位。
 */
final class ServiceSlot {
    final UmsBusiness business;
    final String serviceId;
    final int index;
    final String storageId;
    final String instancePrefix;

    ServiceSlot(UmsBusiness business, int index) {
        if (index < 0 || index >= business.instanceCount()) throw new IllegalArgumentException("invalid slot");
        this.business = business;
        this.index = index;
        serviceId = business.serviceId();
        storageId = index == 0 ? serviceId : serviceId + "_" + index;
        instancePrefix = business.instancePrefix() + (index == 0 ? "" : index + "-");
    }

    boolean isLegacy() {
        return index == 0 && SeedlingBusinesses.DEFAULT_SERVICE_ID.equals(serviceId);
    }

    String localPrefs() {
        return isLegacy() ? "miums_local_snapshot" : "miums_local_snapshot_" + storageId;
    }

    String instanceId(long time) {
        return instancePrefix + time;
    }

    boolean validDeadline(long deadline, long now) {
        return deadline > now && deadline - now <= business.maxTtlMs() + 5000L;
    }

    /** Provider 不可达时，不能借用旧模板的通道下发新模板的数据。 */
    long localInstance(long previousTime, String previousData, UmsBusiness.Frame next, long now) {
        if (previousTime <= 0L || previousData == null) return now;
        if (business.accept(previousData).variant.equals(next.variant)) return previousTime;
        return Math.max(now, previousTime + 1L);
    }

    /** 先比完整实例号。没有实例号也没有时间戳时，只允许单卡业务沿用旧的回退规则。 */
    boolean matches(String instanceId, long timestamp, long currentTime) {
        if (currentTime <= 0) return false;
        if (instanceId != null && !instanceId.isEmpty()) return instanceId(currentTime).equals(instanceId);
        return timestamp > 0 ? timestamp == currentTime : business.instanceCount() == 1;
    }
}
