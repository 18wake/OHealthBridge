/* Adapted from WatchBridge (酷安@无心者眠) for OHealthBridge. */
package dev.ohealth.bridge.watchcard;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;
import android.view.View;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.FieldMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.ClassDataList;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import io.github.libxposed.api.XposedModule;

/**
 * 小米互联服务（{@code com.milink.service}）的 DexKit 全结构/字符串/调用图定位器（带版本缓存）。
 *
 * <p>不硬编码任何混淆类名或方法名，也不按类名字符串匹配；跨版本更新只需清除缓存或等待 APK 时间戳变化自动重扫。
 */
final class MilinkDexResolver {

    private static final String TAG = "OHealthBridge.WatchCard";
    private static final String SCHEMA_VERSION = "6";
    private static final String CACHE_FILE_NAME = "ohealth_bridge_milink_dexkit.properties";
    private static final String DEVICE_AUTHORITY = "com.milink.service.device";

    private static volatile Targets sCachedTargets;

    private MilinkDexResolver() {
    }

    static final class MethodRef {
        final String className;
        final String methodName;

        MethodRef(String className, String methodName) {
            this.className = className == null ? "" : className;
            this.methodName = methodName == null ? "" : methodName;
        }

        boolean valid() {
            return !className.isEmpty() && !methodName.isEmpty();
        }

        String serialize() {
            return className + "#" + methodName;
        }

        static MethodRef parse(String s) {
            if (s == null || s.isEmpty()) {
                return null;
            }
            int idx = s.indexOf('#');
            if (idx <= 0 || idx >= s.length() - 1) {
                return null;
            }
            return new MethodRef(s.substring(0, idx), s.substring(idx + 1));
        }
    }

    static final class Targets {
        String providerClass = "";
        String queryCategoryClass = "";
        String queryCategoryMethod = "";
        String deviceInfoClass = "";

        String sportsClientClass = "";
        String isDeviceConnectedMethod = "isDeviceConnected";
        String checkConnectStatusMethod = "checkDeviceConnectStatus";
        String getDeviceBatteryMethod = "getDeviceBattery";
        final List<String> findDeviceMethods = new ArrayList<>();

        /** (String)->int 连接状态包装方法（从 checkDeviceConnectStatus 调用链反查，不写死类/方法名）。 */
        final List<MethodRef> managerConnectMethods = new ArrayList<>();
        /** (String)->String 与 (deviceInfoClass)->String 电量包装/面板方法（从 getDeviceBattery 调用链反查）。 */
        final List<MethodRef> managerBatteryStringMethods = new ArrayList<>();
        final List<MethodRef> panelBatteryInfoMethods = new ArrayList<>();

        /** (ContentResolver, String)->boolean 删卡方法。 */
        String deviceDeleteClass = "";
        String deviceDeleteMethod = "";

        /** 手表控制卡片 View、点击合成方法及 setMCurStatus(StatusEnum)。 */
        String watchControlViewClass = "";
        String watchClickMethod = "";
        String watchMoreClickMethod = "";
        String watchMoreBridgeMethod = "";
        String setCurStatusMethod = "";
        String getBatteryChargeMethod = "getMBatteryIsCharge";
        String setBatteryChargeMethod = "setMBatteryIsCharge";
        String setBatteryQuantityMethod = "setMBatteryQuantity";
        String mlBatteryViewClass = "";
        String mlSetBatteryMethod = "";
        String jumpMiHealthClass = "";
        String jumpMiHealthMethod = "";

        /** 设备大图图标计算方法 (deviceInfoClass)->int。 */
        String iconHelperClass = "";
        String iconHelperMethod = "";
    }

    static synchronized Targets resolve(XposedModule module, ApplicationInfo appInfo) {
        if (sCachedTargets != null) {
            return sCachedTargets;
        }
        if (appInfo == null || appInfo.sourceDir == null) {
            Log.w(TAG, "MilinkDexKit: ApplicationInfo/sourceDir is null");
            return new Targets();
        }

        File apkFile = new File(appInfo.sourceDir);
        String apkStamp = apkFile.lastModified() + ":" + apkFile.length();
        File cacheFile = getCacheFile(appInfo);

        Targets cached = readCache(cacheFile, apkStamp);
        if (cached != null) {
            Log.i(TAG, "MilinkDexKit: loaded cached targets stamp=" + apkStamp);
            sCachedTargets = cached;
            return cached;
        }

        Targets resolved = runDexKitScan(module, appInfo.sourceDir);
        if (!resolved.sportsClientClass.isEmpty() || !resolved.providerClass.isEmpty()) {
            writeCache(cacheFile, apkStamp, resolved);
            sCachedTargets = resolved;
        }
        return resolved;
    }

    private static Targets runDexKitScan(XposedModule module, String apkPath) {
        Targets t = new Targets();
        long startMs = System.currentTimeMillis();
        if (!WatchCardHealthDexResolver.ensureNativeLoaded(module)) {
            return t;
        }
        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
            if (bridge == null) {
                return t;
            }

            // 1. DeviceControlProvider（ContentProvider 特性 + authority 字符串，不按类名匹配）
            ClassData providerCls = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addUsingString(DEVICE_AUTHORITY)
                            .addMethod(MethodMatcher.create()
                                    .name("onCreate")
                                    .paramCount(0)
                                    .returnType(boolean.class))
                            .addMethod(MethodMatcher.create()
                                    .name("bulkInsert")
                                    .paramTypes(Uri.class, ContentValues[].class)
                                    .returnType(int.class)))).singleOrNull();
            if (providerCls != null) {
                t.providerClass = providerCls.getName();
            }

            // 2. QueryDeviceMetaListByCategory.query(Uri, String[], String, String[], String)->Cursor
            MethodDataList queryMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .paramTypes(Uri.class, String[].class, String.class, String[].class, String.class)
                            .returnType(Cursor.class)
                            .addUsingString("category")));
            if (queryMethods != null && !queryMethods.isEmpty()) {
                MethodData bestQuery = null;
                for (MethodData qm : queryMethods) {
                    if (!qm.getClassName().equals(t.providerClass)) {
                        List<String> strs = qm.getUsingStrings();
                        if (strs != null && strs.contains("health")) {
                            bestQuery = qm;
                            break;
                        }
                        if (bestQuery == null) {
                            bestQuery = qm;
                        }
                    }
                }
                if (bestQuery != null) {
                    t.queryCategoryClass = bestQuery.getClassName();
                    t.queryCategoryMethod = bestQuery.getMethodName();
                }
            }

            // 3. 设备信息 Bean（含 String 字段 id / deviceType / battery / privateData，不按类名匹配）
            ClassDataList infoCandidates = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addField(FieldMatcher.create().name("id").type(String.class))
                            .addField(FieldMatcher.create().name("deviceType").type(String.class))
                            .addField(FieldMatcher.create().name("battery").type(String.class))
                            .addField(FieldMatcher.create().name("privateData").type(String.class))));
            if (infoCandidates != null && !infoCandidates.isEmpty()) {
                t.deviceInfoClass = infoCandidates.get(0).getName();
            }

            // 4. SportsHealthClient（按 API 方法特征匹配，不按类名匹配）
            ClassDataList sportsClientCandidates = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addMethod(MethodMatcher.create()
                                    .name("isDeviceConnected")
                                    .paramTypes(String.class)
                                    .returnType(boolean.class))
                            .addMethod(MethodMatcher.create()
                                    .name("startFindDevice"))));
            if (sportsClientCandidates != null && !sportsClientCandidates.isEmpty()) {
                ClassData sc = sportsClientCandidates.get(0);
                t.sportsClientClass = sc.getName();

                // 收集查找手表相关方法名
                for (MethodData md : sc.getMethods()) {
                    String mName = md.getMethodName();
                    List<String> pts = md.getParamTypeNames();
                    if (!pts.isEmpty() && String.class.getName().equals(pts.get(0))) {
                        if ("startFindDevice".equals(mName) || "stopFindDevice".equals(mName)
                                || "subscribeFindDevice".equals(mName) || "unsubscribeFindDevice".equals(mName)) {
                            if (!t.findDeviceMethods.contains(mName)) {
                                t.findDeviceMethods.add(mName);
                            }
                        }
                    }
                }

                // 5. 从 checkDeviceConnectStatus(String)->int 反查 Manager 连接态包装链
                MethodData checkConnectMd = sc.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .name("checkDeviceConnectStatus")
                                .paramTypes(String.class)
                                .returnType(int.class))).singleOrNull();
                if (checkConnectMd != null) {
                    t.checkConnectStatusMethod = checkConnectMd.getMethodName();
                    MethodDataList callers = checkConnectMd.getCallers();
                    if (callers != null) {
                        for (MethodData c : callers) {
                            if (!c.getClassName().equals(t.sportsClientClass)
                                    && c.getParamCount() == 1
                                    && String.class.getName().equals(c.getParamTypeNames().get(0))
                                    && "int".equals(c.getReturnTypeName())) {
                                addUniqueRef(t.managerConnectMethods, c.getClassName(), c.getMethodName());
                            }
                        }
                    }
                }

                // 6. 从 getDeviceBattery(String)->String 沿着调用图上溯两层，覆盖 Manager(v) 与 Panel(p)
                MethodData getBatMd = sc.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .name("getDeviceBattery")
                                .paramTypes(String.class)
                                .returnType(String.class))).singleOrNull();
                if (getBatMd != null) {
                    t.getDeviceBatteryMethod = getBatMd.getMethodName();
                    Set<String> visitedBatCallers = new LinkedHashSet<>();
                    collectBatteryCallers(getBatMd, t, visitedBatCallers, 0);
                }
            }

            // 如果某些电量面板直接调 deviceInfo.id 或 sport_health 逻辑而没被上面的两层调用链覆盖，补充结构扫描
            if (t.panelBatteryInfoMethods.isEmpty() && !t.deviceInfoClass.isEmpty()
                    && !t.managerBatteryStringMethods.isEmpty()) {
                for (MethodRef ref : t.managerBatteryStringMethods) {
                    MethodData md = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .declaredClass(ref.className)
                                    .name(ref.methodName)
                                    .paramTypes(String.class)
                                    .returnType(String.class))).singleOrNull();
                    if (md != null && md.getCallers() != null) {
                        for (MethodData c : md.getCallers()) {
                            if (c.getParamCount() == 1
                                    && t.deviceInfoClass.equals(c.getParamTypeNames().get(0))
                                    && String.class.getName().equals(c.getReturnTypeName())) {
                                addUniqueRef(t.panelBatteryInfoMethods, c.getClassName(), c.getMethodName());
                            }
                        }
                    }
                }
            }

            // 7. 设备删除方法：(ContentResolver, String)->boolean，内部调用 ContentResolver.delete
            MethodDataList deleteCandidates = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .paramTypes(ContentResolver.class, String.class)
                            .returnType(boolean.class)
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(ContentResolver.class)
                                    .name("delete"))));
            if (deleteCandidates != null && !deleteCandidates.isEmpty()) {
                MethodData bestDel = null;
                for (MethodData md : deleteCandidates) {
                    if (md.getClassName().contains("device") || md.getUsingStrings().toString().contains("device")) {
                        bestDel = md;
                        break;
                    }
                    if (bestDel == null) {
                        bestDel = md;
                    }
                }
                if (bestDel != null) {
                    t.deviceDeleteClass = bestDel.getClassName();
                    t.deviceDeleteMethod = bestDel.getMethodName();
                }
            }

            // 8. WatchControlView：通过 setMCurStatus 方法特征定位类（若找不到，回退找调用 startFindDevice 的 View 子类）
            MethodData setStatusMd = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("setMCurStatus")
                            .paramCount(1))).singleOrNull();
            if (setStatusMd != null) {
                t.watchControlViewClass = setStatusMd.getClassName();
                t.setCurStatusMethod = setStatusMd.getMethodName();
                ClassData viewCls = setStatusMd.getDeclaredClass();
                if (viewCls != null) {
                    if (infoCandidates != null && !infoCandidates.isEmpty()) {
                        for (FieldData fd : viewCls.getFields()) {
                            String fType = fd.getTypeName();
                            for (ClassData cand : infoCandidates) {
                                if (cand.getName().equals(fType)) {
                                    t.deviceInfoClass = fType;
                                    break;
                                }
                            }
                            if (fType.equals(t.deviceInfoClass)) {
                                break;
                            }
                        }
                    }
                    MethodData getChargeMd = viewCls.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .name("getMBatteryIsCharge")
                                    .paramCount(0)
                                    .returnType(boolean.class))).singleOrNull();
                    if (getChargeMd != null) {
                        t.getBatteryChargeMethod = getChargeMd.getMethodName();
                    }
                    MethodData setChargeMd = viewCls.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .name("setMBatteryIsCharge")
                                    .paramTypes(boolean.class)
                                    .returnType(void.class))).singleOrNull();
                    if (setChargeMd != null) {
                        t.setBatteryChargeMethod = setChargeMd.getMethodName();
                    }
                    MethodData setQtyMd = viewCls.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .name("setMBatteryQuantity")
                                    .paramTypes(int.class)
                                    .returnType(void.class))).singleOrNull();
                    if (setQtyMd != null) {
                        t.setBatteryQuantityMethod = setQtyMd.getMethodName();
                    }
                    MethodDataList clickCandidates = viewCls.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .paramTypes(t.watchControlViewClass, View.class.getName())
                                    .returnType(void.class)));
                    if (clickCandidates != null && !clickCandidates.isEmpty()) {
                        MethodData bestClick = null;
                        for (MethodData cm : clickCandidates) {
                            MethodDataList inv = cm.getInvokes();
                            if (inv != null) {
                                for (MethodData i : inv) {
                                    if ("ordinal".equals(i.getMethodName())) {
                                        bestClick = cm;
                                        break;
                                    }
                                }
                            }
                            if (bestClick != null) {
                                break;
                            }
                        }
                        if (bestClick == null) {
                            bestClick = clickCandidates.get(0);
                        }
                        t.watchClickMethod = bestClick.getMethodName();

                        for (MethodData cm : clickCandidates) {
                            List<String> strs = cm.getUsingStrings();
                            boolean isMore = false;
                            if (strs != null) {
                                for (String s : strs) {
                                    if (s != null && (s.contains("Jump to mi health page") || s.contains("进入运动健康操作"))) {
                                        isMore = true;
                                        break;
                                    }
                                }
                            }
                            if (isMore) {
                                t.watchMoreClickMethod = cm.getMethodName();
                                MethodDataList callers = cm.getCallers();
                                if (callers != null) {
                                    for (MethodData caller : callers) {
                                        if (t.watchControlViewClass.equals(caller.getClassName())
                                                && caller.getParamCount() == 2
                                                && t.watchControlViewClass.equals(caller.getParamTypeNames().get(0))
                                                && View.class.getName().equals(caller.getParamTypeNames().get(1))
                                                && "void".equals(caller.getReturnTypeName())) {
                                            t.watchMoreBridgeMethod = caller.getMethodName();
                                            break;
                                        }
                                    }
                                }
                                MethodDataList inv = cm.getInvokes();
                                if (inv != null) {
                                    for (MethodData i : inv) {
                                        String icls = i.getClassName();
                                        if (!icls.equals(t.watchControlViewClass)
                                                && !icls.startsWith("android.")
                                                && !icls.startsWith("java.")
                                                && i.getParamCount() == 1
                                                && Context.class.getName().equals(i.getParamTypeNames().get(0))
                                                && "void".equals(i.getReturnTypeName())) {
                                            t.jumpMiHealthClass = icls;
                                            t.jumpMiHealthMethod = i.getMethodName();
                                            break;
                                        }
                                    }
                                }
                                break;
                            }
                        }
                    }
                }
            }

            // 8b. MLBatteryView.setBattery(Integer, boolean)->void（PUBLIC 方法，不会被 ART 内联）
            MethodDataList setBatMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("setBattery")
                            .paramTypes(Integer.class, boolean.class)
                            .returnType(void.class)));
            if (setBatMethods != null && !setBatMethods.isEmpty()) {
                MethodData chosenBat = null;
                if (!t.watchControlViewClass.isEmpty()) {
                    for (MethodData bm : setBatMethods) {
                        MethodDataList callers = bm.getCallers();
                        if (callers != null) {
                            for (MethodData c : callers) {
                                if (t.watchControlViewClass.equals(c.getClassName())) {
                                    chosenBat = bm;
                                    break;
                                }
                            }
                        }
                        if (chosenBat != null) {
                            break;
                        }
                    }
                }
                if (chosenBat == null) {
                    chosenBat = setBatMethods.get(0);
                }
                t.mlBatteryViewClass = chosenBat.getClassName();
                t.mlSetBatteryMethod = chosenBat.getMethodName();
            }

            if (t.jumpMiHealthClass.isEmpty() || t.jumpMiHealthMethod.isEmpty()) {
                MethodDataList jumpMethods = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramTypes(Context.class)
                                .returnType(void.class)
                                .addUsingString("jump To MiHealth Page")));
                if (jumpMethods == null || jumpMethods.isEmpty()) {
                    jumpMethods = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .paramTypes(Context.class)
                                    .returnType(void.class)
                                    .addUsingString("mihealth://intent?pageType=devicetab")));
                }
                if (jumpMethods != null && !jumpMethods.isEmpty()) {
                    MethodData jm = jumpMethods.get(0);
                    t.jumpMiHealthClass = jm.getClassName();
                    t.jumpMiHealthMethod = jm.getMethodName();
                }
            }

            // 9. 设备图资源辅助方法：(deviceInfoClass)->int 且使用 "sport_health_width" 字符串（不写死 og.w）
            if (!t.deviceInfoClass.isEmpty()) {
                MethodDataList iconMethods = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramTypes(t.deviceInfoClass)
                                .returnType(int.class)
                                .addUsingString("sport_health_width")));
                if (iconMethods == null || iconMethods.isEmpty()) {
                    iconMethods = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .paramTypes(t.deviceInfoClass)
                                    .returnType(int.class)
                                    .addUsingString("sport_health_radius")));
                }
                if (iconMethods != null && !iconMethods.isEmpty()) {
                    MethodData iconMd = iconMethods.get(0);
                    t.iconHelperClass = iconMd.getClassName();
                    t.iconHelperMethod = iconMd.getMethodName();
                }
            }

            long cost = System.currentTimeMillis() - startMs;
            Log.i(TAG, "MilinkDexKit resolved in " + cost + "ms:"
                    + " provider=" + t.providerClass
                    + " query=" + t.queryCategoryClass + "#" + t.queryCategoryMethod
                    + " devInfo=" + t.deviceInfoClass
                    + " sportsClient=" + t.sportsClientClass
                    + " mgrConnect=" + t.managerConnectMethods.size()
                    + " mgrBatStr=" + t.managerBatteryStringMethods.size()
                    + " panelBat=" + t.panelBatteryInfoMethods.size()
                    + " del=" + t.deviceDeleteClass + "#" + t.deviceDeleteMethod
                    + " view=" + t.watchControlViewClass + "#" + t.watchClickMethod
                    + " mlBat=" + t.mlBatteryViewClass + "#" + t.mlSetBatteryMethod
                    + " more=" + t.watchMoreBridgeMethod + "/" + t.watchMoreClickMethod
                    + " jump=" + t.jumpMiHealthClass + "#" + t.jumpMiHealthMethod
                    + " iconHelper=" + t.iconHelperClass + "#" + t.iconHelperMethod);
        } catch (Throwable err) {
            Log.w(TAG, "MilinkDexKit scan error: " + err.getMessage(), err);
        }
        return t;
    }

    private static void collectBatteryCallers(MethodData md, Targets t, Set<String> visited, int depth) {
        if (depth > 2) {
            return;
        }
        MethodDataList callers = md.getCallers();
        if (callers == null) {
            return;
        }
        for (MethodData c : callers) {
            String key = c.getClassName() + "#" + c.getMethodName() + c.getMethodSign();
            if (!visited.add(key)) {
                continue;
            }
            if (!c.getClassName().equals(t.sportsClientClass)
                    && c.getParamCount() == 1
                    && String.class.getName().equals(c.getReturnTypeName())) {
                String p0 = c.getParamTypeNames().get(0);
                if (String.class.getName().equals(p0)) {
                    addUniqueRef(t.managerBatteryStringMethods, c.getClassName(), c.getMethodName());
                    collectBatteryCallers(c, t, visited, depth + 1);
                } else if (!t.deviceInfoClass.isEmpty() && t.deviceInfoClass.equals(p0)) {
                    addUniqueRef(t.panelBatteryInfoMethods, c.getClassName(), c.getMethodName());
                }
            }
        }
    }

    private static void addUniqueRef(List<MethodRef> list, String cls, String method) {
        for (MethodRef r : list) {
            if (r.className.equals(cls) && r.methodName.equals(method)) {
                return;
            }
        }
        list.add(new MethodRef(cls, method));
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
        t.providerClass = props.getProperty("providerClass", "");
        t.queryCategoryClass = props.getProperty("queryCategoryClass", "");
        t.queryCategoryMethod = props.getProperty("queryCategoryMethod", "");
        t.deviceInfoClass = props.getProperty("deviceInfoClass", "");
        t.sportsClientClass = props.getProperty("sportsClientClass", "");
        t.isDeviceConnectedMethod = props.getProperty("isDeviceConnectedMethod", "isDeviceConnected");
        t.checkConnectStatusMethod = props.getProperty("checkConnectStatusMethod", "checkDeviceConnectStatus");
        t.getDeviceBatteryMethod = props.getProperty("getDeviceBatteryMethod", "getDeviceBattery");
        readList(props.getProperty("findDeviceMethods", ""), t.findDeviceMethods);
        readRefs(props.getProperty("managerConnectMethods", ""), t.managerConnectMethods);
        readRefs(props.getProperty("managerBatteryStringMethods", ""), t.managerBatteryStringMethods);
        readRefs(props.getProperty("panelBatteryInfoMethods", ""), t.panelBatteryInfoMethods);
        t.deviceDeleteClass = props.getProperty("deviceDeleteClass", "");
        t.deviceDeleteMethod = props.getProperty("deviceDeleteMethod", "");
        t.watchControlViewClass = props.getProperty("watchControlViewClass", "");
        t.watchClickMethod = props.getProperty("watchClickMethod", "");
        t.watchMoreClickMethod = props.getProperty("watchMoreClickMethod", "");
        t.watchMoreBridgeMethod = props.getProperty("watchMoreBridgeMethod", "");
        t.setCurStatusMethod = props.getProperty("setCurStatusMethod", "");
        t.getBatteryChargeMethod = props.getProperty("getBatteryChargeMethod", "getMBatteryIsCharge");
        t.setBatteryChargeMethod = props.getProperty("setBatteryChargeMethod", "setMBatteryIsCharge");
        t.setBatteryQuantityMethod = props.getProperty("setBatteryQuantityMethod", "setMBatteryQuantity");
        t.mlBatteryViewClass = props.getProperty("mlBatteryViewClass", "");
        t.mlSetBatteryMethod = props.getProperty("mlSetBatteryMethod", "");
        t.jumpMiHealthClass = props.getProperty("jumpMiHealthClass", "");
        t.jumpMiHealthMethod = props.getProperty("jumpMiHealthMethod", "");
        t.iconHelperClass = props.getProperty("iconHelperClass", "");
        t.iconHelperMethod = props.getProperty("iconHelperMethod", "");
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
            props.setProperty("providerClass", t.providerClass);
            props.setProperty("queryCategoryClass", t.queryCategoryClass);
            props.setProperty("queryCategoryMethod", t.queryCategoryMethod);
            props.setProperty("deviceInfoClass", t.deviceInfoClass);
            props.setProperty("sportsClientClass", t.sportsClientClass);
            props.setProperty("isDeviceConnectedMethod", t.isDeviceConnectedMethod);
            props.setProperty("checkConnectStatusMethod", t.checkConnectStatusMethod);
            props.setProperty("getDeviceBatteryMethod", t.getDeviceBatteryMethod);
            props.setProperty("findDeviceMethods", joinStrings(t.findDeviceMethods));
            props.setProperty("managerConnectMethods", joinRefs(t.managerConnectMethods));
            props.setProperty("managerBatteryStringMethods", joinRefs(t.managerBatteryStringMethods));
            props.setProperty("panelBatteryInfoMethods", joinRefs(t.panelBatteryInfoMethods));
            props.setProperty("deviceDeleteClass", t.deviceDeleteClass);
            props.setProperty("deviceDeleteMethod", t.deviceDeleteMethod);
            props.setProperty("watchControlViewClass", t.watchControlViewClass);
            props.setProperty("watchClickMethod", t.watchClickMethod);
            props.setProperty("watchMoreClickMethod", t.watchMoreClickMethod);
            props.setProperty("watchMoreBridgeMethod", t.watchMoreBridgeMethod);
            props.setProperty("setCurStatusMethod", t.setCurStatusMethod);
            props.setProperty("getBatteryChargeMethod", t.getBatteryChargeMethod);
            props.setProperty("setBatteryChargeMethod", t.setBatteryChargeMethod);
            props.setProperty("setBatteryQuantityMethod", t.setBatteryQuantityMethod);
            props.setProperty("mlBatteryViewClass", t.mlBatteryViewClass);
            props.setProperty("mlSetBatteryMethod", t.mlSetBatteryMethod);
            props.setProperty("jumpMiHealthClass", t.jumpMiHealthClass);
            props.setProperty("jumpMiHealthMethod", t.jumpMiHealthMethod);
            props.setProperty("iconHelperClass", t.iconHelperClass);
            props.setProperty("iconHelperMethod", t.iconHelperMethod);
            try (FileOutputStream fos = new FileOutputStream(cacheFile)) {
                props.store(fos, "OHealthBridge Milink WatchCard DexKit Cache");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void readList(String raw, List<String> out) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        for (String item : raw.split(",")) {
            String s = item.trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
    }

    private static void readRefs(String raw, List<MethodRef> out) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        for (String item : raw.split(",")) {
            MethodRef r = MethodRef.parse(item.trim());
            if (r != null && r.valid()) {
                out.add(r);
            }
        }
    }

    private static String joinStrings(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(s);
        }
        return sb.toString();
    }

    private static String joinRefs(List<MethodRef> list) {
        StringBuilder sb = new StringBuilder();
        for (MethodRef r : list) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(r.serialize());
        }
        return sb.toString();
    }
}
