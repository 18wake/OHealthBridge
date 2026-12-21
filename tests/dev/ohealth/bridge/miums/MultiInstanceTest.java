package dev.ohealth.bridge.miums;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/** 在桌面 JVM 上验证多卡路由、模板选择和令牌隔离。合成业务不进入正式登记表。 */
public final class MultiInstanceTest {
    private static int checks;
    private static final long HOUR = 3600000L;
    private static final UmsBusiness TEST = new TestBusiness();

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("multi-instance check " + (checks + 1));
        checks++;
    }

    private static final class TestBusiness implements UmsBusiness {
        @Override public String serviceId() { return "777"; }
        @Override public String instancePrefix() { return "test-"; }
        @Override public String action() { return "test.action"; }
        @Override public String domain() { return "test"; }
        @Override public boolean acceptsCardType(int type) { return type == 42; }
        @Override public String defaultVariant() { return "standard"; }
        @Override public int instanceCount() { return 2; }
        @Override public long maxTtlMs() { return 8 * HOUR; }
        @Override public Frame accept(String data) {
            return new Frame(maxTtlMs(), data.startsWith("L") ? "lite" : "standard");
        }
        @Override public Upk upk(String variant) {
            return "lite".equals(variant) ? new Upk(2L, "lite.upk", true) : new Upk(1L, "standard.upk");
        }
    }

    public static void main(String[] args) throws Exception {
        routing();
        lifecycle();
        subscriptions();
        System.out.println("MultiInstanceTest checks=" + checks);
    }

    private static class Parent {
        protected final Object D0() { return new Intent(); }
    }

    private static final class Manager extends Parent {}

    public static final class Intent {
        public String getServiceId() { return "777"; }
        public long getTimestamp() { return 101L; }
    }

    private static void routing() throws Exception {
        String nav = SeedlingBusinesses.DEFAULT_SERVICE_ID;
        ServiceSlot legacy = SeedlingBusinesses.slot(nav, null);
        check(legacy == SeedlingBusinesses.slot(nav, 0L));
        check(SeedlingBusinesses.slot(nav, 1) == null);
        check(SeedlingBusinesses.slot(nav, -1) == null);
        check(SeedlingBusinesses.slot(nav, "0") == null);
        check(SeedlingBusinesses.slot(nav, 4294967296L) == null);
        check(SeedlingBusinesses.slot(TEST.serviceId(), 0) == null);
        check(legacy.localPrefs().equals("miums_local_snapshot"));
        check(legacy.instanceId(100).equals("nav-100"));
        check(legacy.matches(null, 0, 100) && legacy.matches("", 100, 100));
        check(!legacy.matches("nav-101", 100, 100));
        check(legacy.validDeadline(125100, 100) && !legacy.validDeadline(125101, 100));
        check(!legacy.validDeadline(100, 100));
        check(!legacy.business.upk("standard").lite && legacy.business.upk("transit").lite);
        check(NavigationBusiness.isNavigationSource(new JSONObject()));
        check(NavigationBusiness.isNavigationSource(new JSONObject().put("dataSourcePkgName", "com.autonavi.minimap")));
        check(!NavigationBusiness.isNavigationSource(new JSONObject().put("dataSourcePkgName", "test.other")));

        ServiceSlot a = new ServiceSlot(TEST, 0);
        ServiceSlot b = new ServiceSlot(TEST, 1);
        check(!a.localPrefs().equals(b.localPrefs()) && !a.localPrefs().equals(legacy.localPrefs()));
        check(!a.instanceId(100).equals(b.instanceId(100)));
        check(!b.matches(null, 0, 100) && !b.matches("", 0, 100));
        check(!b.matches(a.instanceId(100), 100, 100));
        check(b.matches(b.instanceId(100), 101, 100));
        check(b.validDeadline(8 * HOUR + 5000, 0) && !b.validDeadline(8 * HOUR + 5001, 0));
        check(b.localInstance(100L, "Lite", TEST.accept("Lite2"), 110L) == 100L);
        check(b.localInstance(100L, "Lite", TEST.accept("standard"), 110L) == 110L);
        check(b.localInstance(100L, "standard", TEST.accept("Lite"), 100L) == 101L);
        check(b.localInstance(0L, null, TEST.accept("Lite"), 100L) == 100L);
        Object intent = SeedlingCardInfo.intentGetter(Manager.class).invoke(new Manager());
        SeedlingCardInfo card = SeedlingCardInfo.read(intent);
        check(card.serviceId.equals(TEST.serviceId()) && card.instanceId == null && card.timestamp == 101);
        check(!a.matches(card.instanceId, card.timestamp, 100) && b.matches(card.instanceId, card.timestamp, 101));
    }

    private static boolean update(ServiceState state, String data, long now) {
        return state.update(TEST.accept(data), data, UmsSubscriptionLedger.digest(data), now, Long.MAX_VALUE);
    }

    private static void lifecycle() throws Exception {
        ServiceState a = new ServiceState(TEST);
        ServiceState b = new ServiceState(new ServiceSlot(TEST, 1), a);
        List<ServiceState> states = Arrays.asList(a, b);
        String id = TEST.serviceId();
        check(a.stateKey.equals("state_777") && b.stateKey.equals("state_777_1"));
        check(update(a, "standard", 100) && update(b, "Lite", 100));
        check(a.decisionTime == 100 && b.decisionTime == 101);
        check(a.generation == 1 && b.generation == 1 && b.deadline == 100 + 8 * HOUR);
        check(!update(b, "Lite2", 200) && b.generation == 2 && b.decisionTime == 101);
        check(a.generation == 1 && a.deadline == 100 + 8 * HOUR);
        check(ServiceState.templateFor(states, id, null) == null);
        check(ServiceState.templateFor(states, id, "1") == a);
        check(ServiceState.templateFor(states, id, "2") == b);
        check(ServiceState.templateFor(states, id, "3") == null);
        check(ServiceState.templateFor(states, "other", "1") == null);
        check(!a.business.upk(a.variant).lite && b.business.upk(b.variant).lite);
        a.overrideVersion = 9L;
        check(a.effectiveVersion() == 9L && b.effectiveVersion() == 9L && b.nextOverrideVersion() == 10L);
        a.overrideVersion = 0L;
        check(a.effectiveVersion() == 1L && b.effectiveVersion() == 2L);

        Map<String, Object> prefs = new HashMap<>();
        prefs.put(a.stateKey, a.encode());
        prefs.put(b.stateKey, b.encode());
        String idB = b.instanceId();
        a.reset();
        check(!a.active && b.active && b.instanceId().equals(idB));
        check(ServiceState.templateFor(states, id, null) == b);
        check(update(a, "new", 100) && a.decisionTime > b.decisionTime);
        check(!update(a, "new", 102) && a.generation == 3);
        check(update(b, "standard", 300) && b.decisionTime == 300);
        check(ServiceState.templateFor(states, id, null) == a);
        ServiceState first = new ServiceState(TEST);
        ServiceState second = new ServiceState(new ServiceSlot(TEST, 1), first);
        check(!first.restore(prefs) && !second.restore(prefs));
        check(first.decisionTime == 100 && second.instanceId().equals(idB));
        check(second.uiData.equals("Lite2") && second.generation == 2 && second.effectiveVersion() == 2L);
        check(update(first, "Lite", 100) && first.decisionTime > second.decisionTime);
    }

    private static void subscriptions() {
        UmsSubscriptionLedger ledger = new UmsSubscriptionLedger();
        String id = TEST.serviceId();
        String a = ledger.subscribe("s", "health", id, "test-100", "channel", "nonce", 0, 30000).token;
        String b = ledger.subscribe("s", "health", id, "test-1-101", "channel", "nonce", 0, 30000).token;
        check(!a.equals(b) && ledger.snapshot().size() == 2);
        check(ledger.instanceIdOf(a, "s").equals("test-100"));
        check(ledger.instanceIdOf(b, "s").equals("test-1-101"));
        check(ledger.instanceIdOf(b, "other") == null && ledger.instanceIdOf(null, "s") == null);
        for (String token : new String[]{a, b}) {
            check(ledger.poll(token, "s", true, id, ledger.instanceIdOf(token, "s"),
                    1L, "same", 1, 30000).status.equals(UmsSubscriptionLedger.DELIVERY));
            check(ledger.acknowledge(token, "s", 1L, "same", 2, 30000).equals(UmsSubscriptionLedger.CONFIRMED));
        }
        check(ledger.reconnect("s", b, 3, 30000) == 1);
        check(ledger.poll(a, "s", true, id, "test-100", 1L, "same", 4, 30000).status
                .equals(UmsSubscriptionLedger.CONFIRMED));
        check(ledger.poll(b, "s", true, id, "test-1-101", 1L, "same", 4, 30000).status
                .equals(UmsSubscriptionLedger.DELIVERY));
        check(ledger.closeService(id, "test-100") == 1);
        check(ledger.instanceIdOf(a, "s") == null && ledger.instanceIdOf(b, "s").equals("test-1-101"));
        check(ledger.acknowledge(a, "s", 1L, "same", 5, 30000).equals(UmsSubscriptionLedger.UNKNOWN));
        check(ledger.acknowledge(b, "s", 1L, "same", 5, 30000).equals(UmsSubscriptionLedger.CONFIRMED));
    }
}
