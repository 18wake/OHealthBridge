package dev.ohealth.bridge.fluid;

public final class FluidMethodsTest {
    static final class Old {
        boolean h(String key) { return false; }
        int wrong(String key) { return 1; }
    }
    static final class Current {
        private String card;
        private Integer one, two;
        private static String listener;
        private boolean x(String key) { return true; }
        private boolean x(int key) { return false; }
        private boolean y(String arg) { return true; }
        private boolean y(Object arg) { return false; }
    }
    private static int checks;
    private static void check(boolean value) {
        if (!value) throw new AssertionError("check " + checks);
        checks++;
    }
    public static void main(String[] args) throws Exception {
        ClassLoader cl = Current.class.getClassLoader();
        String old = Old.class.getName();
        String hit = Current.class.getName() + "#x";
        check(FluidMethods.select(cl, hit, old, "h", boolean.class, String.class)
                .invoke(new Current(), "test").equals(true));
        for (String invalid : new String[]{null, "", "malformed", "missing.Class#h",
                old + "#wrong", old + "#gone"}) {
            check(FluidMethods.select(cl, invalid, old, "h", boolean.class, String.class)
                    .getDeclaringClass() == Old.class);
        }
        check(FluidMethods.select(cl, hit, old, "h", boolean.class, (Class<?>) null)
                .getParameterTypes()[0] == String.class);
        check(FluidMethods.select(cl, Current.class.getName() + "#y", old, "h",
                boolean.class, (Class<?>) null).getDeclaringClass() == Old.class);
        try {
            FluidMethods.select(cl, null, old, "wrong", boolean.class, String.class);
            throw new AssertionError("wrong return type");
        } catch (NoSuchMethodException expected) { checks++; }
        check("card".equals(FluidMethods.uniqueField(Current.class, String.class, false).getName()));
        check("listener".equals(FluidMethods.uniqueField(Current.class, String.class, true).getName()));
        for (Class<?> type : new Class<?>[]{Integer.class, Double.class}) {
            try {
                FluidMethods.uniqueField(Current.class, type, false);
                throw new AssertionError("ambiguous or absent field");
            } catch (NoSuchFieldException expected) { checks++; }
        }
        System.out.println("FluidMethodsTest checks=" + checks);
    }
}
