package dev.ohealth.bridge.chart;

import android.content.pm.ApplicationInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

/** Restores OPPO Health's existing hourly charts without faking device capabilities. */
public final class HourlyChartUnlock {
    private static final String TAG = "OHealthBridge.Charts";
    private static final int CACHE_SCHEMA = 2;
    private static final String STEP_GATE = "stepGate";
    private static final String CALORIE_GATE = "calorieGate";
    private static final String[] STEP_UI = {
            "com.heytap.health.step.detail.ui.stephistory2.",
            "com.heytap.health.main.card.StepCard",
            "com.heytap.health.main.card.DailyConsumptionCard",
            "com.heytap.health.main.viewmodel.StepCardViewModel"
    };
    private static final String[] CALORIE_UI = {
            "com.heytap.health.daily.",
            "com.heytap.health.main.card.DailyConsumptionCard"
    };
    private static volatile boolean installed;

    private HourlyChartUnlock() {
    }

    /** Fail closed: a missing/changed signature leaves the target app untouched. */
    public static synchronized void install(XposedInterface framework, ClassLoader loader,
                               ApplicationInfo appInfo) {
        if (installed) {
            return;
        }
        try {
            diag("install start, apk=" + appInfo.sourceDir);
            loadDexKit(framework);
            diag("dexkit loaded");
            File apk = new File(appInfo.sourceDir);
            String signature = apk.getAbsolutePath() + ':' + apk.length() + ':'
                    + apk.lastModified() + ':' + CACHE_SCHEMA;
            File cache = new File(appInfo.dataDir, "cache/ohealth_hourly_charts.properties");
            try (DexKitBridge bridge = DexKitBridge.create(appInfo.sourceDir)) {
                diag("dexkit bridge ready");
                Properties targets = load(cache, signature);
                MethodData step = null;
                MethodData calorie = null;
                if (targets != null) {
                    try {
                        step = bridge.getMethodData(targets.getProperty(STEP_GATE));
                        calorie = bridge.getMethodData(targets.getProperty(CALORIE_GATE));
                        diag("cache hit: step=" + step + " calorie=" + calorie);
                    } catch (Throwable invalidCache) {
                        diag("cache invalid: " + invalidCache);
                    }
                    if (step == null || calorie == null) {
                        targets = null;
                    }
                }
                if (targets == null) {
                    step = findGate(bridge, "isExtendStepCounterExist : ", "StepUtil");
                    diag("step gate = " + step.getDescriptor());
                    calorie = findGate(bridge, "isExtendStepCounterExist : ", "ExtendStepUtil");
                    diag("calorie gate = " + calorie.getDescriptor());
                    targets = new Properties();
                    targets.setProperty(STEP_GATE, step.getDescriptor());
                    targets.setProperty(CALORIE_GATE, calorie.getDescriptor());
                    targets.setProperty("signature", signature);
                    save(cache, targets);
                }
                Method stepMethod = step.getMethodInstance(loader);
                Method calorieMethod = calorie.getMethodInstance(loader);
                requireBooleanPredicate(stepMethod);
                requireBooleanPredicate(calorieMethod);
                Activation activation = new Activation();
                boolean stepOk = Xp.hookMethod(stepMethod, new UiOnlyHook(activation, "step", STEP_UI));
                boolean calorieOk = Xp.hookMethod(calorieMethod, new UiOnlyHook(activation, "calorie", CALORIE_UI));
                if (!stepOk || !calorieOk) {
                    throw new IllegalStateException("chart hook installation failed step="
                            + stepOk + " calorie=" + calorieOk);
                }
                Diag.record("hourly_charts", "installed; UI calls only");
                diag("hourly chart hooks installed (UI calls only)");
                activation.enabled = true;
                installed = true;
            }
        } catch (Throwable error) {
            Diag.record("hourly_charts", "unavailable, original behavior kept: " + error);
            diag("hourly charts unavailable: " + error);
        }
    }

    private static MethodData findGate(DexKitBridge bridge, String log, String tag) {
        MethodDataList matches = bridge.findMethod(FindMethod.create().matcher(
                MethodMatcher.create().paramCount(0).returnType("boolean")
                        .usingEqStrings(log, tag)));
        diag("findGate " + tag + " matches=" + matches.size());
        if (matches.size() != 1) {
            StringBuilder descriptors = new StringBuilder();
            for (int i = 0; i < matches.size() && i < 5; i++) {
                descriptors.append(' ').append(matches.get(i).getDescriptor());
            }
            throw new IllegalStateException(tag + " gate matches=" + matches.size() + descriptors);
        }
        return matches.get(0);
    }

    private static void diag(String message) {
        Diag.record("chart", message);
        Xp.log(TAG, message);
    }

    private static void requireBooleanPredicate(Method method) {
        if (method.getReturnType() != boolean.class || method.getParameterTypes().length != 0) {
            throw new IllegalStateException("invalid chart gate: " + method);
        }
    }

    // 每轮安装独立开关，重试成功也不会激活之前只安装了一半的 Hook。
    private static final class Activation {
        volatile boolean enabled;
    }

    /** Preserve native true results and change only known chart UI call sites. */
    private static final class UiOnlyHook extends Xp.MethodHook {
        private final String gate;
        private final String[] prefixes;
        private final Set<String> seen = new HashSet<>();

        private final Activation activation;

        UiOnlyHook(Activation activation, String gate, String[] prefixes) {
            this.activation = activation;
            this.gate = gate;
            this.prefixes = prefixes;
        }

        @Override
        protected Object after(XposedInterface.Chain chain, Object result) {
            if (!activation.enabled || Boolean.TRUE.equals(result)) {
                return result;
            }
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            for (StackTraceElement frame : stack) {
                String caller = frame.getClassName();
                for (String prefix : prefixes) {
                    if (caller.startsWith(prefix)) {
                        logOnce("hit:" + caller, gate + " -> true via " + caller);
                        return Boolean.TRUE;
                    }
                }
            }
            StringBuilder chainText = new StringBuilder();
            for (int i = 0; i < stack.length && chainText.length() < 400; i++) {
                String caller = stack[i].getClassName();
                if (caller.startsWith("dev.ohealth.bridge.") || caller.startsWith("java.lang.")
                        || caller.startsWith("android.os.")) {
                    continue;
                }
                chainText.append(caller).append(" < ");
            }
            logOnce("miss:" + chainText, gate + " kept original, callers: " + chainText);
            return result;
        }

        private void logOnce(String key, String message) {
            synchronized (seen) {
                if (seen.size() > 60 || !seen.add(key)) {
                    return;
                }
            }
            diag(message);
        }
    }

    private static void loadDexKit(XposedInterface framework) {
        try {
            System.load(framework.getModuleApplicationInfo().nativeLibraryDir + "/libdexkit.so");
        } catch (Throwable directFailure) {
            diag("direct libdexkit load failed: " + directFailure);
            System.loadLibrary("dexkit");
        }
    }

    private static Properties load(File cache, String signature) {
        Properties properties = new Properties();
        try (FileInputStream input = new FileInputStream(cache)) {
            properties.load(input);
            if (!signature.equals(properties.getProperty("signature"))
                    || empty(properties.getProperty(STEP_GATE))
                    || empty(properties.getProperty(CALORIE_GATE))) {
                diag("cache stale or incomplete");
                return null;
            }
            return properties;
        } catch (IOException ignored) {
            diag("no cache yet");
            return null;
        }
    }

    private static boolean empty(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static void save(File cache, Properties targets) {
        File temporary = new File(cache.getParentFile(),
                cache.getName() + '.' + android.os.Process.myPid() + ".tmp");
        try {
            cache.getParentFile().mkdirs();
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                targets.store(output, "Hourly chart UI-only hook targets");
            }
            if (!temporary.renameTo(cache)) {
                throw new IOException("cache rename failed");
            }
            diag("cache saved");
        } catch (IOException error) {
            diag("chart cache not saved: " + error);
        } finally {
            temporary.delete();
        }
    }
}
