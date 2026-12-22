package dev.ohealth.bridge.fluid;

import android.os.Bundle;
import java.util.HashMap;
import java.util.Map;
import dev.ohealth.bridge.fluid.FocusFluidCards.Card;
import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;

/** 在桌面 JVM 上加载编译产物和 android.jar，只调用不依赖系统实现的路径。 */
public final class FluidAuditTest {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("fluid check " + (checks + 1));
        checks++;
    }

    static class Overloads {
        void inject(Object wrong) {}
        void convert(String a, Bundle b, int c) {}
        void convert(String a, String b, int c) {}
        void ambiguous(String a, Bundle b, int c) {}
        void ambiguous(int a, Bundle b, int c) {}
    }

    private static Card card(String key, String scene) {
        return new Card(key, "pkg", "device", 123, new FluidTemplateSpec(scene, "center:common"),
                false, false, false);
    }

    public static void main(String[] args) {
        for (boolean nativeMode : new boolean[]{false, true}) {
            check(FocusFluidCards.acceptsPackage("com.MobileTicket", nativeMode));
            check(FocusFluidCards.acceptsPackage("com.sankuai.meituan.takeoutnew", nativeMode));
            check(FocusFluidCards.acceptsPackage("me.ele", nativeMode));
            check(!FocusFluidCards.acceptsPackage("com.autonavi.minimap", nativeMode));
            check(!FocusFluidCards.acceptsPackage("com.heytap.health", nativeMode));
            check(!FocusFluidCards.acceptsPackage("dev.ohealth.bridge", nativeMode));
            check(FocusFluidCards.acceptsPackage("com.baidu.BaiduMap", nativeMode) == !nativeMode);
        }
        check("123456".equals(FluidTemplateRouter.extractPickupCode("取餐码：123456，请取餐")));
        check("A123456".equals(PickupCardHelper.findCodeInText("取餐码为 A123456")));
        check("1-234-5678".equals(FluidTemplateRouter.extractPickupCode("取件码 1-234-5678")));
        check("B609".equals(FluidTemplateRouter.extractPickupCode("自提码#B609")));
        check(FluidTemplateRouter.extractPickupCode("取餐码 1234567890123").isEmpty());
        check(PickupCardHelper.findCodeInText("取餐码 1234567890123").isEmpty());
        check(FluidTemplateRouter.extractPickupCode("取餐码 A23--55").isEmpty());
        check(FluidTemplateRouter.extractPickupCode("取餐码 order").isEmpty());

        check(PickupCardHelper.findCodeInText("取餐码 12:30").isEmpty());
        check(PickupCardHelper.findCodeInText("取餐码 A123_extra").isEmpty());
        PickupCardHelper.Assets original = new PickupCardHelper.Assets("123456", null);
        original.merchant = "甲";
        original.product = new byte[]{1};
        PickupCardHelper.Assets update = new PickupCardHelper.Assets("123456", original);
        check(update.product == original.product && update.merchant.equals("甲"));
        update.merchant = "乙";
        check(original.merchant.equals("甲"));
        check(new PickupCardHelper.Assets("654321", original).product == null);
        check(new PickupCardHelper.Assets("123456", null).merchant.isEmpty());

        for (String scene : new String[]{"access-code", "travel"}) {
            Map<String, Card> active = new HashMap<>();
            String a = "pkg|Aa", b = "pkg|BB"; // 两个不同 key 故意构造相同的 Java 哈希
            String id = FocusFluidCards.cardId(active, a);
            Card first = card(a, scene);
            active.put(id, first);
            String other = FocusFluidCards.cardId(active, b);
            check(!other.equals(id));
            active.put(other, card(b, scene));
            check(first.matches("pkg", "device", 123));
            check(!first.matches("pkg", "other", 123));
            check(!first.matches("pkg", "device", 124));
            active.remove(id);
            check(other.equals(FocusFluidCards.cardId(active, b)));
            check(active.get(FocusFluidCards.cardId(active, a)) == null);
        }

        FocusData first = new FocusData();
        FocusData next = new FocusData();
        check(first.contentFingerprint() == next.contentFingerprint());
        next.islandRightText = "1分钟";
        check(first.contentFingerprint() != next.contentFingerprint());
        first.islandRightText = next.islandRightText;
        next.islandLeftText = "已到达";
        check(first.contentFingerprint() != next.contentFingerprint());
        first.islandLeftText = next.islandLeftText;
        next.progressIconPng = new byte[]{1, 2};
        check(first.contentFingerprint() != next.contentFingerprint());
        first.progressIconPng = new byte[]{1, 2};
        check(first.contentFingerprint() == next.contentFingerprint());
        next.progressColor = 123;
        check(first.contentFingerprint() != next.contentFingerprint());

        ClassLoader loader = FluidAuditTest.class.getClassLoader();
        DexKitResolver.TargetMethod target = new DexKitResolver.TargetMethod(Overloads.class.getName(), "inject");
        check(DexKitResolver.loadMethod(loader, target, Bundle.class) == null);
        check(DexKitResolver.loadMethod(loader, target) == null);
        check(DexKitResolver.loadMethod(loader, target, Object.class) != null);
        check(OHealthCompat.converter(Overloads.class, "convert").getParameterTypes()[1] == Bundle.class);
        check(OHealthCompat.converter(Overloads.class, "ambiguous") == null);
        System.out.println("FluidAuditTest checks=" + checks);
    }
}
