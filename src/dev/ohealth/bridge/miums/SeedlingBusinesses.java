package dev.ohealth.bridge.miums;

import java.util.Collection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 两个进程各自静态初始化同一份登记表，通道回调无需等待业务 Hook 安装。 */
final class SeedlingBusinesses {
    static final String DEFAULT_SERVICE_ID = NavigationBusiness.INSTANCE.serviceId();
    private static final Map<String, UmsBusiness> BUSINESSES;
    private static final List<ServiceSlot> SLOTS;

    static {
        Map<String, UmsBusiness> entries = new LinkedHashMap<>();
        entries.put(DEFAULT_SERVICE_ID, NavigationBusiness.INSTANCE);
        entries.put(BaiduBusiness.INSTANCE.serviceId(), BaiduBusiness.INSTANCE);
        entries.put(TrainBusiness.INSTANCE.serviceId(), TrainBusiness.INSTANCE);
        entries.put(FlightBusiness.INSTANCE.serviceId(), FlightBusiness.INSTANCE);
        entries.put(TaobaoBusiness.INSTANCE.serviceId(), TaobaoBusiness.INSTANCE);
        entries.put(ExpressPickupBusiness.INSTANCE.serviceId(), ExpressPickupBusiness.INSTANCE);
        entries.put(CompatFluidBusiness.INSTANCE.serviceId(), CompatFluidBusiness.INSTANCE);
        for (LiteSeedlingBusiness biz : LiteSeedlingBusiness.all()) {
            entries.put(biz.serviceId(), biz);
        }
        BUSINESSES = Collections.unmodifiableMap(entries);
        List<ServiceSlot> slots = new ArrayList<>();
        for (UmsBusiness business : all()) {
            for (int i = 0; i < business.instanceCount(); i++) slots.add(new ServiceSlot(business, i));
        }
        SLOTS = Collections.unmodifiableList(slots);
    }

    private SeedlingBusinesses() {}

    static Collection<UmsBusiness> all() {
        return BUSINESSES.values();
    }

    static UmsBusiness forService(String serviceId) {
        return BUSINESSES.get(serviceId);
    }

    static List<ServiceSlot> slots() {
        return SLOTS;
    }

    static ServiceSlot slot(String serviceId, Object index) {
        if (index != null && !(index instanceof Integer) && !(index instanceof Long)) return null;
        long requested = index == null ? 0L : ((Number) index).longValue();
        for (ServiceSlot slot : SLOTS) {
            if (slot.index == requested && slot.serviceId.equals(serviceId)) return slot;
        }
        return null;
    }

    /** 旧调用可省略服务号。类型错误不能回落到默认业务，避免误清或覆盖高德状态。 */
    static String optionalServiceId(Object value) {
        if (value == null) return DEFAULT_SERVICE_ID;
        if (!(value instanceof String)) return null;
        String serviceId = (String) value;
        return serviceId.trim().isEmpty() ? DEFAULT_SERVICE_ID : serviceId;
    }

    static UmsBusiness forCard(String serviceId, int type) {
        if (serviceId != null && !serviceId.isEmpty()) return forService(serviceId);
        for (UmsBusiness business : all()) {
            if (business.acceptsCardType(type)) return business;
        }
        return null;
    }
}
