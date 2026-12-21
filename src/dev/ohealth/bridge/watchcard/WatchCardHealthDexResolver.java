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
    private static final String SCHEMA_VERSION = "8";
    private static final String CACHE_FILE_NAME = "ohealth_bridge_watchcard_health_dexkit.properties";

    private static volatile boolean sNativeLoaded;
    private static volatile Targets sCachedTargets;

    private WatchCardHealthDexResolver() {
    }

    static final class Targets {
        String batteryBusinessClass = "";
        String batteryOnMessageMethod = "";
        String batteryRequestMethod = "";
        String batteryQueryClass = "";
        String batteryQueryMethod = "";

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
                    + " findMsg=" + cached.findMessageEventClass
                    + " batQuery=" + cached.batteryQueryClass + "#" + cached.batteryQueryMethod);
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

            // 1. DMProto$BatteryInfo (parseFrom(byte[]) + getBatteryPercent():int，显式排除 $Builder)
            MethodDataList getPctList = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("getBatteryPercent")
                            .paramCount(0)
                            .returnType(int.class)));
            MethodData batteryGetPct = null;
            if (getPctList != null) {
                MethodData bestNamedWithCaller = null;
                MethodData bestNamed = null;
                MethodData bestWithCaller = null;
                MethodData firstNonBuilder = null;
                for (MethodData md : getPctList) {
                    String cls = md.getClassName();
                    if (cls != null && cls.endsWith("$Builder")) {
                        continue;
                    }
                    if (firstNonBuilder == null) {
                        firstNonBuilder = md;
                    }
                    boolean namedBatteryInfo = cls != null && cls.contains("BatteryInfo");
                    MethodDataList callers = md.getCallers();
                    boolean hasCallers = callers != null && !callers.isEmpty();
                    if (namedBatteryInfo && hasCallers) {
                        bestNamedWithCaller = md;
                        break;
                    } else if (namedBatteryInfo && bestNamed == null) {
                        bestNamed = md;
                    } else if (hasCallers && bestWithCaller == null) {
                        bestWithCaller = md;
                    }
                }
                if (bestNamedWithCaller != null) {
                    batteryGetPct = bestNamedWithCaller;
                } else if (bestNamed != null) {
                    batteryGetPct = bestNamed;
                } else if (bestWithCaller != null) {
                    batteryGetPct = bestWithCaller;
                } else if (firstNonBuilder != null) {
                    batteryGetPct = firstNonBuilder;
                } else if (!getPctList.isEmpty()) {
                    batteryGetPct = getPctList.get(0);
                }
            }
            if (batteryGetPct != null) {
                targets.batteryInfoClass = batteryGetPct.getClassName();
                targets.batteryGetPercentMethod = batteryGetPct.getMethodName();
                MethodDataList parseFromList = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .declaredClass(targets.batteryInfoClass)
                                .name("parseFrom")
                                .paramTypes(byte[].class)));
                if (parseFromList != null && !parseFromList.isEmpty()) {
                    targets.batteryParseFromMethod = parseFromList.get(0).getMethodName();
                }
                if (targets.batteryParseFromMethod.isEmpty()) {
                    MethodDataList altParseList = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .declaredClass(targets.batteryInfoClass)
                                    .paramTypes(byte[].class)
                                    .returnType(targets.batteryInfoClass)));
                    if (altParseList != null && !altParseList.isEmpty()) {
                        MethodData chosen = altParseList.get(0);
                        for (MethodData cand : altParseList) {
                            if (java.lang.reflect.Modifier.isStatic(cand.getModifiers())) {
                                chosen = cand;
                                break;
                            }
                        }
                        targets.batteryParseFromMethod = chosen.getMethodName();
                    }
                }

                // 2. 通过 getBatteryPercent 调用方定位真正的 BatteryBusiness.onMessageReceived(String, MessageEvent)
                //    排除 R8 合并的 OTATask 等无关回调，优先匹配 devicemanager/batterybusiness 或含 "batteryinfo:" 的类
                MethodDataList callers = batteryGetPct.getCallers();
                if (callers != null) {
                    MethodData preferredCaller = null;
                    MethodData nonOtaFallback = null;
                    MethodData anyFallback = null;
                    for (MethodData caller : callers) {
                        List<String> pts = caller.getParamTypeNames();
                        if (pts.size() != 2 || !String.class.getName().equals(pts.get(0))) {
                            continue;
                        }
                        if (anyFallback == null) {
                            anyFallback = caller;
                        }
                        String cClsLow = caller.getClassName() != null
                                ? caller.getClassName().toLowerCase(java.util.Locale.US) : "";
                        boolean isOta = false;
                        boolean isBatteryBiz = cClsLow.contains("devicemanager")
                                || cClsLow.contains("batterybusiness");
                        List<String> strs = caller.getUsingStrings();
                        if (strs != null) {
                            for (String s : strs) {
                                if (s == null) {
                                    continue;
                                }
                                String sl = s.toLowerCase(java.util.Locale.US);
                                if (sl.contains("otatask") || sl.contains("ota read batteryinfo")) {
                                    isOta = true;
                                }
                                if (sl.contains("batteryinfo:") || sl.contains("update battery not find")) {
                                    isBatteryBiz = true;
                                }
                            }
                        }
                        if (isBatteryBiz && !isOta) {
                            preferredCaller = caller;
                            break;
                        }
                        if (!isOta && nonOtaFallback == null) {
                            nonOtaFallback = caller;
                        }
                    }
                    MethodData chosenCaller = preferredCaller != null ? preferredCaller
                            : (nonOtaFallback != null ? nonOtaFallback : anyFallback);
                    if (chosenCaller != null) {
                        List<String> pts = chosenCaller.getParamTypeNames();
                        targets.batteryBusinessClass = chosenCaller.getClassName();
                        targets.batteryOnMessageMethod = chosenCaller.getMethodName();
                        targets.messageEventClass = pts.get(1);

                        // 从 onMessageReceived 的调用链定位 isBattery(MessageEvent)->boolean 与 getData()->byte[]
                        MethodDataList invokes = chosenCaller.getInvokes();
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
                        if (targets.isBatteryMethod.isEmpty()) {
                            MethodDataList upCallers = chosenCaller.getCallers();
                            if (upCallers != null) {
                                outerUp:
                                for (MethodData up : upCallers) {
                                    MethodDataList upInvokes = up.getInvokes();
                                    if (upInvokes == null) {
                                        continue;
                                    }
                                    for (MethodData inv : upInvokes) {
                                        List<String> invPts = inv.getParamTypeNames();
                                        if (invPts.size() == 1
                                                && targets.messageEventClass.equals(invPts.get(0))
                                                && "boolean".equals(inv.getReturnTypeName())) {
                                            targets.eventExtClass = inv.getClassName();
                                            targets.isBatteryMethod = inv.getMethodName();
                                            break outerUp;
                                        }
                                    }
                                }
                            }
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

            // 6b. 从 BatteryBusiness 中寻找主动查询电量方法（优先 2 参 (String, callback) 如 g.o(mac, null)，其次 0 参，最后 1 参 (String)）
            if (!targets.batteryBusinessClass.isEmpty()) {
                MethodDataList bizMethods = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .declaredClass(targets.batteryBusinessClass)));
                String bestTwoArg = "";
                String bestZeroArg = "";
                String bestStrArg = "";
                boolean bestZeroSends = false;
                boolean bestStrSends = false;
                if (bizMethods != null) {
                    for (MethodData md : bizMethods) {
                        String mName = md.getMethodName();
                        if ("<init>".equals(mName) || "<clinit>".equals(mName)
                                || mName.equals(targets.batteryOnMessageMethod)) {
                            continue;
                        }
                        if (!"void".equals(md.getReturnTypeName())) {
                            continue;
                        }
                        List<String> pts = md.getParamTypeNames();
                        boolean isTwoArg = pts.size() == 2
                                && String.class.getName().equals(pts.get(0))
                                && !targets.messageEventClass.equals(pts.get(1))
                                && !targets.findMessageEventClass.equals(pts.get(1))
                                && isNonPrimitiveTypeName(pts.get(1));
                        boolean isZero = pts.isEmpty();
                        boolean isOneStr = pts.size() == 1 && String.class.getName().equals(pts.get(0));
                        if (!isTwoArg && !isZero && !isOneStr) {
                            continue;
                        }
                        boolean sendsEvent = invokesMessageSend(md, targets);
                        if (isTwoArg && sendsEvent) {
                            bestTwoArg = mName;
                            break;
                        }
                        boolean mentionsQueryBat = false;
                        boolean mentionsBat = false;
                        if (!sendsEvent) {
                            List<String> strs = md.getUsingStrings();
                            if (strs != null) {
                                for (String s : strs) {
                                    if (s == null) {
                                        continue;
                                    }
                                    String sl = s.toLowerCase(java.util.Locale.US);
                                    if (sl.contains("querybattery")) {
                                        mentionsQueryBat = true;
                                        mentionsBat = true;
                                        break;
                                    }
                                    if (sl.contains("battery")) {
                                        mentionsBat = true;
                                    }
                                }
                            }
                        }
                        if (isZero && (sendsEvent || mentionsQueryBat)) {
                            if (bestZeroArg.isEmpty() || (sendsEvent && !bestZeroSends)) {
                                bestZeroArg = mName;
                                bestZeroSends = sendsEvent;
                            }
                        } else if (isOneStr && (sendsEvent || mentionsBat)) {
                            if (bestStrArg.isEmpty() || (sendsEvent && !bestStrSends)) {
                                bestStrArg = mName;
                                bestStrSends = sendsEvent;
                            }
                        }
                    }
                }
                if (!bestTwoArg.isEmpty()) {
                    targets.batteryRequestMethod = bestTwoArg;
                } else if (!bestZeroArg.isEmpty()) {
                    targets.batteryRequestMethod = bestZeroArg;
                } else {
                    targets.batteryRequestMethod = bestStrArg;
                }
            }

            // 7. 通过 findSender 调用方（以及兜底字符串搜索）定位主动查询手表电量方法
            if (!targets.findSenderClass.isEmpty() && !targets.findSenderMethod.isEmpty()) {
                MethodMatcher senderMatcher = MethodMatcher.create()
                        .declaredClass(targets.findSenderClass)
                        .name(targets.findSenderMethod)
                        .paramCount(1);
                if (!targets.findMessageEventClass.isEmpty()) {
                    senderMatcher.paramTypes(targets.findMessageEventClass);
                }
                MethodDataList senders = bridge.findMethod(FindMethod.create().matcher(senderMatcher));
                if (senders != null && !senders.isEmpty()) {
                    String bestZeroCls = "";
                    String bestZeroM = "";
                    String bestStrCls = "";
                    String bestStrM = "";
                    for (MethodData sm : senders) {
                        MethodDataList callers = sm.getCallers();
                        if (callers == null) {
                            continue;
                        }
                        for (MethodData caller : callers) {
                            String cCls = caller.getClassName();
                            String cName = caller.getMethodName();
                            if ("<init>".equals(cName) || "<clinit>".equals(cName)) {
                                continue;
                            }
                            if (isExcludedQueryClass(cCls)) {
                                continue;
                            }
                            List<String> pts = caller.getParamTypeNames();
                            boolean isZero = pts.isEmpty();
                            boolean isOneStr = pts.size() == 1 && String.class.getName().equals(pts.get(0));
                            if (!isZero && !isOneStr) {
                                continue;
                            }
                            String clsLow = cCls.toLowerCase(java.util.Locale.US);
                            String nameLow = cName.toLowerCase(java.util.Locale.US);
                            if (nameLow.contains("finddevice") || nameLow.contains("findwatch")) {
                                continue;
                            }
                            boolean hit = clsLow.contains("battery") || nameLow.contains("battery")
                                    || nameLow.contains("getbattery") || nameLow.contains("requestbattery")
                                    || nameLow.contains("querybattery");
                            if (!hit) {
                                List<String> strs = caller.getUsingStrings();
                                if (strs != null) {
                                    for (String s : strs) {
                                        if (s == null) continue;
                                        String sl = s.toLowerCase(java.util.Locale.US);
                                        if (sl.contains("finddevice") || sl.contains("findwatch")) {
                                            hit = false;
                                            break;
                                        }
                                        if (sl.contains("battery") || sl.contains("getbattery")
                                                || sl.contains("requestbattery") || sl.contains("querybattery")) {
                                            hit = true;
                                        }
                                    }
                                }
                            }
                            if (hit) {
                                if (isZero && bestZeroCls.isEmpty()) {
                                    bestZeroCls = cCls;
                                    bestZeroM = cName;
                                } else if (isOneStr && bestStrCls.isEmpty()) {
                                    bestStrCls = cCls;
                                    bestStrM = cName;
                                }
                            }
                        }
                    }
                    if (!bestZeroCls.isEmpty()) {
                        targets.batteryQueryClass = bestZeroCls;
                        targets.batteryQueryMethod = bestZeroM;
                    } else if (!bestStrCls.isEmpty()) {
                        targets.batteryQueryClass = bestStrCls;
                        targets.batteryQueryMethod = bestStrM;
                    }
                }
            }
            if (targets.batteryQueryClass.isEmpty()) {
                String[] keys = new String[]{"getBattery", "requestBattery", "queryBattery"};
                outer:
                for (String key : keys) {
                    MethodDataList list = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create().addUsingString(key)));
                    if (list == null) continue;
                    for (MethodData md : list) {
                        String mName = md.getMethodName();
                        if ("<init>".equals(mName) || "<clinit>".equals(mName)) continue;
                        if (isExcludedQueryClass(md.getClassName())) continue;
                        if (!invokesMessageSend(md, targets)) continue;
                        List<String> pts = md.getParamTypeNames();
                        if (pts.isEmpty() || (pts.size() == 1 && String.class.getName().equals(pts.get(0)))) {
                            targets.batteryQueryClass = md.getClassName();
                            targets.batteryQueryMethod = mName;
                            break outer;
                        }
                    }
                }
            }

            long cost = System.currentTimeMillis() - startMs;
            Xp.log(TAG, "HealthDexKit resolved in " + cost + "ms:"
                    + " batteryBiz=" + targets.batteryBusinessClass + "#" + targets.batteryOnMessageMethod
                    + " batReq=" + targets.batteryRequestMethod
                    + " batQuery=" + targets.batteryQueryClass + "#" + targets.batteryQueryMethod
                    + " ext=" + targets.eventExtClass + "#" + targets.isBatteryMethod
                    + " info=" + targets.batteryInfoClass
                    + " parseFrom=" + targets.batteryParseFromMethod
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

    private static boolean isNonPrimitiveTypeName(String typeName) {
        if (typeName == null || typeName.isEmpty()) {
            return false;
        }
        return !"boolean".equals(typeName)
                && !"byte".equals(typeName)
                && !"short".equals(typeName)
                && !"char".equals(typeName)
                && !"int".equals(typeName)
                && !"long".equals(typeName)
                && !"float".equals(typeName)
                && !"double".equals(typeName)
                && !"void".equals(typeName);
    }

    private static boolean isExcludedQueryClass(String clsName) {
        if (clsName == null || clsName.isEmpty()) {
            return true;
        }
        String low = clsName.toLowerCase(java.util.Locale.US);
        return low.contains("schoolmode")
                || low.contains("finddevice")
                || low.contains("findwatch")
                || low.contains("settings.watch.")
                || low.contains(".ui.")
                || low.contains("activity")
                || low.contains("fragment")
                || low.contains("adapter")
                || low.contains("dialog")
                || low.contains("widget");
    }

    private static boolean invokesMessageSend(MethodData md, Targets targets) {
        if (md == null) {
            return false;
        }
        MethodDataList inv = md.getInvokes();
        if (inv == null) {
            return false;
        }
        for (MethodData i : inv) {
            if (i.getParamCount() == 3) {
                List<String> ipts = i.getParamTypeNames();
                if (ipts.size() == 3 && "int".equals(ipts.get(0))
                        && "int".equals(ipts.get(1)) && "byte[]".equals(ipts.get(2))) {
                    return true;
                }
            }
            if (!targets.findSenderClass.isEmpty() && !targets.findSenderMethod.isEmpty()
                    && targets.findSenderClass.equals(i.getClassName())
                    && targets.findSenderMethod.equals(i.getMethodName())) {
                return true;
            }
            List<String> ipts = i.getParamTypeNames();
            if (!targets.messageEventClass.isEmpty()) {
                for (String p : ipts) {
                    if (targets.messageEventClass.equals(p)) {
                        return true;
                    }
                }
            }
            if (!targets.findMessageEventClass.isEmpty()) {
                for (String p : ipts) {
                    if (targets.findMessageEventClass.equals(p)) {
                        return true;
                    }
                }
            }
        }
        return false;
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
        t.batteryRequestMethod = props.getProperty("batteryRequestMethod", "");
        t.batteryQueryClass = props.getProperty("batteryQueryClass", "");
        t.batteryQueryMethod = props.getProperty("batteryQueryMethod", "");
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
            props.setProperty("batteryRequestMethod", t.batteryRequestMethod);
            props.setProperty("batteryQueryClass", t.batteryQueryClass);
            props.setProperty("batteryQueryMethod", t.batteryQueryMethod);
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
