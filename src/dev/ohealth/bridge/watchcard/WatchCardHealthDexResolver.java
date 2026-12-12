/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.content.pm.ApplicationInfo;
import android.util.Log;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.List;
import java.util.Properties;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedModule;

/**
 * OPPO 健康手表电量与查找手表链路的 DexKit 结构化解析器（带 APK 版本戳缓存）。
 *
 * <p>完全基于方法结构、字符串与调用图定位，不按类名硬编码匹配。
 */
final class WatchCardHealthDexResolver {

    private static final String TAG = "OHealthBridge.WatchCard";
    private static final String SCHEMA_VERSION = "2";
    private static final String CACHE_FILE_NAME = "ohealth_bridge_watchcard_health_dexkit.properties";

    private static volatile boolean sNativeLoaded;
    private static volatile Targets sCachedTargets;

    private WatchCardHealthDexResolver() {
    }

    static final class Targets {
        String batteryBusinessClass = "";
        String batteryOnMessageMethod = "";

        String eventExtClass = "";
        String isBatteryMethod = "";

        String batteryInfoClass = "";
        String batteryParseFromMethod = "";
        String batteryGetPercentMethod = "";

        String userDeviceInfoClass = "";
        String udiSetCapacityMethod = "";
        String udiGetCapacityMethod = "";

        String dmHeytapClass = "";
        String messageEventClass = "";
        String messageEventGetDataMethod = "";

        String findDeviceProtoClass = "";
        String findWatchInfoProtoClass = "";
        String findMessageEventClass = "";
        String findSenderClass = "";
        String findSenderMethod = "";

        boolean hasBatteryHooks() {
            return (!batteryBusinessClass.isEmpty() && !batteryOnMessageMethod.isEmpty())
                    || !userDeviceInfoClass.isEmpty();
        }
    }

    static synchronized Targets resolve(XposedModule module, ApplicationInfo appInfo) {
        if (sCachedTargets != null) {
            return sCachedTargets;
        }
        if (appInfo == null || appInfo.sourceDir == null) {
            Log.w(TAG, "HealthDexKit: ApplicationInfo/sourceDir is null");
            return new Targets();
        }

        File apkFile = new File(appInfo.sourceDir);
        String apkStamp = apkFile.lastModified() + ":" + apkFile.length();
        File cacheFile = getCacheFile(appInfo);

        Targets cached = readCache(cacheFile, apkStamp);
        if (cached != null) {
            Xp.log(TAG, "HealthDexKit: loaded cached targets stamp=" + apkStamp
                    + " findSender=" + cached.findSenderClass + "#" + cached.findSenderMethod
                    + " findMsg=" + cached.findMessageEventClass);
            sCachedTargets = cached;
            return cached;
        }

        Targets resolved = runDexKitScan(module, appInfo.sourceDir);
        if (resolved.hasBatteryHooks() || !resolved.dmHeytapClass.isEmpty()) {
            writeCache(cacheFile, apkStamp, resolved);
            sCachedTargets = resolved;
        }
        return resolved;
    }

    static boolean ensureNativeLoaded(XposedModule module) {
        if (sNativeLoaded) {
            return true;
        }
        try {
            if (module != null) {
                ApplicationInfo modInfo = module.getModuleApplicationInfo();
                if (modInfo != null && modInfo.nativeLibraryDir != null) {
                    File so = new File(modInfo.nativeLibraryDir, "libdexkit.so");
                    if (so.isFile()) {
                        System.load(so.getAbsolutePath());
                        sNativeLoaded = true;
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            System.loadLibrary("dexkit");
            sNativeLoaded = true;
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "HealthDexKit: loadLibrary(dexkit) failed: " + t.getMessage());
            return false;
        }
    }

    private static Targets runDexKitScan(XposedModule module, String apkPath) {
        Targets targets = new Targets();
        long startMs = System.currentTimeMillis();
        if (!ensureNativeLoaded(module)) {
            return targets;
        }
        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
            if (bridge == null) {
                return targets;
            }

            // 1. DMProto$BatteryInfo (parseFrom(byte[]) + getBatteryPercent():int)
            MethodDataList getPctList = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("getBatteryPercent")
                            .paramCount(0)
                            .returnType(int.class)));
            MethodData batteryGetPct = null;
            if (getPctList != null) {
                for (MethodData md : getPctList) {
                    if (md.getDescriptor() != null && md.getDescriptor().contains("BatteryInfo")) {
                        batteryGetPct = md;
                        break;
                    }
                    MethodDataList callers = md.getCallers();
                    if (callers != null && !callers.isEmpty()) {
                        batteryGetPct = md;
                        break;
                    }
                }
                if (batteryGetPct == null && !getPctList.isEmpty()) {
                    batteryGetPct = getPctList.get(0);
                }
            }
            if (batteryGetPct != null) {
                targets.batteryInfoClass = batteryGetPct.getClassName();
                targets.batteryGetPercentMethod = batteryGetPct.getMethodName();
                MethodData parseFrom = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .declaredClass(targets.batteryInfoClass)
                                .name("parseFrom")
                                .paramTypes(byte[].class))).singleOrNull();
                if (parseFrom != null) {
                    targets.batteryParseFromMethod = parseFrom.getMethodName();
                }

                // 2. 通过 getBatteryPercent 调用方定位 BatteryBusiness.onMessageReceived(String, MessageEvent)
                MethodDataList callers = batteryGetPct.getCallers();
                if (callers != null) {
                    for (MethodData caller : callers) {
                        List<String> pts = caller.getParamTypeNames();
                        if (pts.size() == 2 && String.class.getName().equals(pts.get(0))) {
                            targets.batteryBusinessClass = caller.getClassName();
                            targets.batteryOnMessageMethod = caller.getMethodName();
                            targets.messageEventClass = pts.get(1);

                            // 从 onMessageReceived 的调用链定位 isBattery(MessageEvent)->boolean 与 getData()->byte[]
                            MethodDataList invokes = caller.getInvokes();
                            if (invokes != null) {
                                for (MethodData inv : invokes) {
                                    List<String> invPts = inv.getParamTypeNames();
                                    if (invPts.size() == 1
                                            && targets.messageEventClass.equals(invPts.get(0))
                                            && "boolean".equals(inv.getReturnTypeName())) {
                                        targets.eventExtClass = inv.getClassName();
                                        targets.isBatteryMethod = inv.getMethodName();
                                    } else if (invPts.isEmpty()
                                            && targets.messageEventClass.equals(inv.getClassName())
                                            && "byte[]".equals(inv.getReturnTypeName())) {
                                        targets.messageEventGetDataMethod = inv.getMethodName();
                                    }
                                }
                            }
                            break;
                        }
                    }
                }
            }

            // 3. UserDeviceInfo (含 setCapacityPercent(int) 与 getCapacityPercent():int)
            ClassDataList udiCandidates = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addMethod(MethodMatcher.create()
                                    .name("setCapacityPercent")
                                    .paramTypes(int.class))
                            .addMethod(MethodMatcher.create()
                                    .name("getCapacityPercent")
                                    .paramCount(0)
                                    .returnType(int.class))));
            if (udiCandidates != null && !udiCandidates.isEmpty()) {
                targets.userDeviceInfoClass = udiCandidates.get(0).getName();
                targets.udiSetCapacityMethod = "setCapacityPercent";
                targets.udiGetCapacityMethod = "getCapacityPercent";
            }

            // 4. DMHeytap (字段 structure: devicePrimary + managerApi，不按类名匹配)
            ClassDataList dmCandidates = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addField(FieldMatcher.create().name("devicePrimary"))
                            .addField(FieldMatcher.create().name("managerApi"))));
            if (dmCandidates != null && !dmCandidates.isEmpty()) {
                targets.dmHeytapClass = dmCandidates.get(0).getName();
            }

            // 5. MessageEvent 兜底（若上面未从 BatteryBusiness 参数拿到）
            if (targets.messageEventClass.isEmpty()) {
                ClassDataList meCandidates = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .addMethod(MethodMatcher.create()
                                        .name("getServiceId")
                                        .paramCount(0)
                                        .returnType(int.class))
                                .addMethod(MethodMatcher.create()
                                        .name("getCommandId")
                                        .paramCount(0)
                                        .returnType(int.class))
                                .addMethod(MethodMatcher.create()
                                        .name("getData")
                                        .paramCount(0)
                                        .returnType(byte[].class))));
                if (meCandidates != null && !meCandidates.isEmpty()) {
                    targets.messageEventClass = meCandidates.get(0).getName();
                    targets.messageEventGetDataMethod = "getData";
                }
            } else if (targets.messageEventGetDataMethod.isEmpty()) {
                MethodData getData = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .declaredClass(targets.messageEventClass)
                                .paramCount(0)
                                .returnType(byte[].class)
                                .name("getData"))).singleOrNull();
                if (getData != null) {
                    targets.messageEventGetDataMethod = getData.getMethodName();
                }
            }

            // 6. 找手表完整链路（FindWatchPresenter -> FindDeviceProto / MessageEvent / sender）
            MethodData sendFindMsg = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .paramTypes(int.class)
                            .returnType(boolean.class)
                            .addUsingString("sendFindDeviceMsg() status: "))).singleOrNull();
            if (sendFindMsg == null) {
                sendFindMsg = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramTypes(int.class)
                                .returnType(boolean.class)
                                .addUsingString("sendFindDeviceMsg"))).singleOrNull();
            }
            if (sendFindMsg != null) {
                MethodDataList inv = sendFindMsg.getInvokes();
                if (inv != null) {
                    for (MethodData i : inv) {
                        if ("<init>".equals(i.getMethodName()) && i.getParamCount() == 3) {
                            List<String> pts = i.getParamTypeNames();
                            if (pts.size() == 3 && "int".equals(pts.get(0))
                                    && "int".equals(pts.get(1)) && "byte[]".equals(pts.get(2))) {
                                targets.findMessageEventClass = i.getClassName();
                            }
                        } else if ("newBuilder".equals(i.getMethodName()) && i.getParamCount() == 0) {
                            targets.findDeviceProtoClass = i.getClassName();
                        }
                    }
                    for (MethodData i : inv) {
                        if (i.getParamCount() == 1 && "boolean".equals(i.getReturnTypeName())) {
                            List<String> pts = i.getParamTypeNames();
                            if (pts.size() == 1) {
                                String p0 = pts.get(0);
                                if ((!targets.findMessageEventClass.isEmpty()
                                        && targets.findMessageEventClass.equals(p0))
                                        || (targets.findMessageEventClass.isEmpty()
                                        && p0.endsWith(".MessageEvent"))) {
                                    targets.findSenderClass = i.getClassName();
                                    targets.findSenderMethod = i.getMethodName();
                                    if (targets.findMessageEventClass.isEmpty()) {
                                        targets.findMessageEventClass = p0;
                                    }
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            if (targets.findDeviceProtoClass.isEmpty()) {
                MethodData findStatusBuilder = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .name("setStatus")
                                .paramTypes(int.class)
                                .addCaller(MethodMatcher.create()
                                        .addUsingString("sendFindDeviceMsg")))).singleOrNull();
                if (findStatusBuilder != null) {
                    MethodDataList buildCallers = findStatusBuilder.getCallers();
                    if (buildCallers != null) {
                        for (MethodData c : buildCallers) {
                            MethodDataList inv = c.getInvokes();
                            if (inv != null) {
                                for (MethodData i : inv) {
                                    if ("newBuilder".equals(i.getMethodName()) && i.getParamCount() == 0) {
                                        targets.findDeviceProtoClass = i.getClassName();
                                        break;
                                    }
                                }
                            }
                            if (!targets.findDeviceProtoClass.isEmpty()) {
                                break;
                            }
                        }
                    }
                }
            }

            MethodData findActionBuilder = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("setAction")
                            .paramTypes(int.class)
                            .addCaller(MethodMatcher.create()
                                    .paramCount(0)
                                    .addUsingString("FindWatch")))).singleOrNull();
            if (findActionBuilder != null) {
                MethodDataList buildCallers = findActionBuilder.getCallers();
                if (buildCallers != null) {
                    for (MethodData c : buildCallers) {
                        MethodDataList inv = c.getInvokes();
                        if (inv != null) {
                            for (MethodData i : inv) {
                                if ("newBuilder".equals(i.getMethodName()) && i.getParamCount() == 0) {
                                    targets.findWatchInfoProtoClass = i.getClassName();
                                    break;
                                }
                            }
                        }
                        if (!targets.findWatchInfoProtoClass.isEmpty()) {
                            break;
                        }
                    }
                }
            }

            long cost = System.currentTimeMillis() - startMs;
            Xp.log(TAG, "HealthDexKit resolved in " + cost + "ms:"
                    + " batteryBiz=" + targets.batteryBusinessClass + "#" + targets.batteryOnMessageMethod
                    + " ext=" + targets.eventExtClass + "#" + targets.isBatteryMethod
                    + " info=" + targets.batteryInfoClass
                    + " udi=" + targets.userDeviceInfoClass
                    + " dm=" + targets.dmHeytapClass
                    + " msg=" + targets.messageEventClass
                    + " findSender=" + targets.findSenderClass + "#" + targets.findSenderMethod
                    + " findMsg=" + targets.findMessageEventClass
                    + " findProto=" + targets.findDeviceProtoClass);
        } catch (Throwable t) {
            Log.w(TAG, "HealthDexKit scan error: " + t.getMessage(), t);
        }
        return targets;
    }

    private static File getCacheFile(ApplicationInfo appInfo) {
        return new File(new File(appInfo.dataDir, "cache"), CACHE_FILE_NAME);
    }

    private static Targets readCache(File cacheFile, String expectedStamp) {
        if (!cacheFile.isFile()) {
            return null;
        }
        Properties props = new Properties();
        try (FileInputStream fis = new FileInputStream(cacheFile)) {
            props.load(fis);
        } catch (Throwable ignored) {
            return null;
        }
        if (!SCHEMA_VERSION.equals(props.getProperty("schemaVersion"))
                || !expectedStamp.equals(props.getProperty("apkStamp"))) {
            return null;
        }
        Targets t = new Targets();
        t.batteryBusinessClass = props.getProperty("batteryBusinessClass", "");
        t.batteryOnMessageMethod = props.getProperty("batteryOnMessageMethod", "");
        t.eventExtClass = props.getProperty("eventExtClass", "");
        t.isBatteryMethod = props.getProperty("isBatteryMethod", "");
        t.batteryInfoClass = props.getProperty("batteryInfoClass", "");
        t.batteryParseFromMethod = props.getProperty("batteryParseFromMethod", "");
        t.batteryGetPercentMethod = props.getProperty("batteryGetPercentMethod", "");
        t.userDeviceInfoClass = props.getProperty("userDeviceInfoClass", "");
        t.udiSetCapacityMethod = props.getProperty("udiSetCapacityMethod", "");
        t.udiGetCapacityMethod = props.getProperty("udiGetCapacityMethod", "");
        t.dmHeytapClass = props.getProperty("dmHeytapClass", "");
        t.messageEventClass = props.getProperty("messageEventClass", "");
        t.messageEventGetDataMethod = props.getProperty("messageEventGetDataMethod", "");
        t.findDeviceProtoClass = props.getProperty("findDeviceProtoClass", "");
        t.findWatchInfoProtoClass = props.getProperty("findWatchInfoProtoClass", "");
        t.findMessageEventClass = props.getProperty("findMessageEventClass", "");
        t.findSenderClass = props.getProperty("findSenderClass", "");
        t.findSenderMethod = props.getProperty("findSenderMethod", "");
        return t;
    }

    private static void writeCache(File cacheFile, String apkStamp, Targets t) {
        try {
            File parent = cacheFile.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            Properties props = new Properties();
            props.setProperty("schemaVersion", SCHEMA_VERSION);
            props.setProperty("apkStamp", apkStamp);
            props.setProperty("batteryBusinessClass", t.batteryBusinessClass);
            props.setProperty("batteryOnMessageMethod", t.batteryOnMessageMethod);
            props.setProperty("eventExtClass", t.eventExtClass);
            props.setProperty("isBatteryMethod", t.isBatteryMethod);
            props.setProperty("batteryInfoClass", t.batteryInfoClass);
            props.setProperty("batteryParseFromMethod", t.batteryParseFromMethod);
            props.setProperty("batteryGetPercentMethod", t.batteryGetPercentMethod);
            props.setProperty("userDeviceInfoClass", t.userDeviceInfoClass);
            props.setProperty("udiSetCapacityMethod", t.udiSetCapacityMethod);
            props.setProperty("udiGetCapacityMethod", t.udiGetCapacityMethod);
            props.setProperty("dmHeytapClass", t.dmHeytapClass);
            props.setProperty("messageEventClass", t.messageEventClass);
            props.setProperty("messageEventGetDataMethod", t.messageEventGetDataMethod);
            props.setProperty("findDeviceProtoClass", t.findDeviceProtoClass);
            props.setProperty("findWatchInfoProtoClass", t.findWatchInfoProtoClass);
            props.setProperty("findMessageEventClass", t.findMessageEventClass);
            props.setProperty("findSenderClass", t.findSenderClass);
            props.setProperty("findSenderMethod", t.findSenderMethod);
            try (FileOutputStream fos = new FileOutputStream(cacheFile)) {
                props.store(fos, "OHealthBridge WatchCard Health DexKit Cache");
            }
        } catch (Throwable ignored) {
        }
    }
}
