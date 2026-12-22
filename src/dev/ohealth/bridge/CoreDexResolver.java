package dev.ohealth.bridge;

import android.content.pm.ApplicationInfo;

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
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import io.github.libxposed.api.XposedModule;

/**
 * OPPO 健康（{@code com.heytap.health}）核心 Hook 入口统一 DexKit 定位器（带版本戳磁盘缓存）。
 *
 * <p>单次打开 {@link DexKitBridge} 并行解析 DM 传输层、勿扰（DND）、设备信息握手、
 * 闹钟控制器与流体云核心闸门，避免在版本升级（R8 重混淆）后依赖硬编码短类名/方法名。
 */
public final class CoreDexResolver {

    private static final String TAG = "OHealthBridge.DexKit";
    private static final String SCHEMA_VERSION = "10";
    private static final String CACHE_FILE_NAME = "ohealth_bridge_core_dexkit.properties";

    private static final String DND_PROTO_CLS = "com.heytap.health.protocol.dnd.DNDProto$DoNotDisturb";
    private static final String REQ_PROTO_CLS = "com.heytap.health.protocol.dm.DMProto$DeviceInfoRequesterData";
    private static final String MSG_EVENT_CLS = "com.oplus.wearable.linkservice.sdk.common.MessageEvent";

    private static volatile boolean sNativeLoaded;
    private static volatile Targets sCachedTargets;

    private CoreDexResolver() {
    }

    public static final class Targets {
        public String dmHolderClass = "";

        public String dndManagerClass = "";
        public String dndInitMethod = "";
        public String dndSyncMethod = "";
        public boolean dndSyncIsStatic = false;
        public String dndDeviceChangedMethod = "";
        public boolean dndDeviceChangedNewSig = false;

        public String dndRepoCompanionClass = "";
        public String dndIsPhoneSupportMethod = "";
        public String dndReadPhoneMethod = "";
        public String dndChangePhoneMethod = "";
        public int dndChangePhoneParamCount = 0;
        public String dndReadDeviceMethod = "";

        public String dndMsgProcessorClass = "";

        public String handshakeClass = "";
        public String systemUtilsClass = "";
        public String sysRomVersionMethod = "";
        public String sysLinkageRomMethod = "";
        public String sysOplusRomMethod = "";

        public String alarmControllerClass = "";
        public String clockLinkManagerClass = "";

        public String fluidSupportClass = "";
        public String fluidSupportMethod = "";
        public String fluidSecondSupportClass = "";
        public String fluidSecondSupportMethod = "";
        public String fluidDeviceSupportClass = "";
        public String fluidDeviceSupportMethod = "";
        public final java.util.Properties fluidHooks = new java.util.Properties();
        public String fluidSendClass = "";
        public String fluidConvertClass = "";
        public String fluidSendMethod = "";
        public String fluidConvertMethod = "";
        public String fluidCompatClass = "";
        public String fluidCompatMethod = "";
        public String fluidTravelSupportClass = "";
        public String fluidTravelSupportMethod = "";
        public String fluidGameSupportClass = "";
        public String fluidGameSupportMethod = "";
        public String fluidTransceiverClass = "";
        public String fluidUiDataClass = "";
        public String fluidInstalledItemClass = "";

        public String sleepModeManagerClass = "";
        public String sleepModeMergeMethod = "";
        public String sleepStateProcessorClass = "";
        public String sleepProtoBuilderClass = "";
        public String sleepProtoBuilderMethod = "";
        public String sleepLinkageZenClass = "";
        public String sleepLinkageZenMethod = "";
    }

    static synchronized Targets resolve(XposedModule module, ApplicationInfo appInfo) {
        if (sCachedTargets != null) {
            return sCachedTargets;
        }
        if (appInfo == null || appInfo.sourceDir == null) {
            Xp.log(TAG, "CoreDexKit: ApplicationInfo/sourceDir is null");
            return new Targets();
        }

        File apkFile = new File(appInfo.sourceDir);
        String apkStamp = apkFile.lastModified() + ":" + apkFile.length();
        File cacheFile = getCacheFile(appInfo);

        // 内置插件与健康 APK 独立升级，二者都参与缓存失效。
        if (module != null && module.getModuleApplicationInfo() != null) {
            String path = module.getModuleApplicationInfo().sourceDir;
            if (path != null) {
                File moduleApk = new File(path);
                apkStamp += ":" + moduleApk.lastModified() + ":" + moduleApk.length();
            }
        }
        Targets cached = readCache(cacheFile, apkStamp);
        if (cached != null) {
            Xp.log(TAG, "CoreDexKit cache hit stamp=" + apkStamp
                    + " dm=" + cached.dmHolderClass
                    + " dnd=" + cached.dndManagerClass + "/" + cached.dndRepoCompanionClass
                    + " hs=" + cached.handshakeClass);
            sCachedTargets = cached;
            return cached;
        }

        Targets resolved = runDexKitScan(module, appInfo.sourceDir);
        if (!resolved.dmHolderClass.isEmpty() || !resolved.dndManagerClass.isEmpty()
                || !resolved.handshakeClass.isEmpty()) {
            writeCache(cacheFile, apkStamp, resolved);
            sCachedTargets = resolved;
        }
        return resolved;
    }

    private static boolean ensureNativeLoaded(XposedModule module) {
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
            Xp.log(TAG, "CoreDexKit loadLibrary(dexkit) failed", t);
            return false;
        }
    }

    private static Targets runDexKitScan(XposedModule module, String apkPath) {
        Targets t = new Targets();
        long startMs = System.currentTimeMillis();
        if (!ensureNativeLoaded(module)) {
            return t;
        }
        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
            if (bridge == null) {
                return t;
            }

            // 1. DMHeytap 持有人（含静态字段 devicePrimary + managerApi）
            ClassDataList dmCandidates = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addField(FieldMatcher.create().name("devicePrimary"))
                            .addField(FieldMatcher.create().name("managerApi"))));
            if (dmCandidates != null && !dmCandidates.isEmpty()) {
                t.dmHolderClass = dmCandidates.get(0).getName();
            }

            // 2. DoNotDisturbManager
            ClassData dndMgrCls = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().addUsingString("DndSyncMgr"))).singleOrNull();
            if (dndMgrCls == null) {
                MethodDataList initCandidates = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramCount(0)
                                .returnType(void.class)
                                .usingStrings("zen_mode_ext_info", "zen_mode")));
                if (initCandidates != null && !initCandidates.isEmpty()) {
                    dndMgrCls = initCandidates.get(0).getDeclaredClass();
                }
            }
            if (dndMgrCls != null) {
                t.dndManagerClass = dndMgrCls.getName();

                MethodData initMd = dndMgrCls.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramCount(0)
                                .returnType(void.class)
                                .addUsingString("zen_mode"))).singleOrNull();
                if (initMd != null) {
                    t.dndInitMethod = initMd.getMethodName();
                }

                MethodDataList strVoidMethods = dndMgrCls.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramTypes(String.class)
                                .returnType(void.class)));
                if (strVoidMethods != null) {
                    MethodData chosenSync = null;
                    for (MethodData md : strVoidMethods) {
                        if ("syncPhoneAndDeviceDND".equals(md.getMethodName())) {
                            chosenSync = md;
                            break;
                        }
                        List<String> strs = md.getUsingStrings();
                        if (strs == null || !strs.contains("mac")) {
                            chosenSync = md;
                        }
                    }
                    if (chosenSync != null) {
                        t.dndSyncMethod = chosenSync.getMethodName();
                        t.dndSyncIsStatic = Modifier.isStatic(chosenSync.getModifiers());
                    }
                }

                MethodData newChanged = dndMgrCls.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramTypes(int.class, boolean.class, boolean.class)
                                .returnType(void.class))).singleOrNull();
                if (newChanged != null) {
                    t.dndDeviceChangedMethod = newChanged.getMethodName();
                    t.dndDeviceChangedNewSig = true;
                } else {
                    MethodData oldChanged = dndMgrCls.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .paramTypes(boolean.class, int.class, boolean.class)
                                    .returnType(void.class))).singleOrNull();
                    if (oldChanged != null) {
                        t.dndDeviceChangedMethod = oldChanged.getMethodName();
                        t.dndDeviceChangedNewSig = false;
                    }
                }
            }

            // 3. DoNotDisturbRepository$Companion（含 "Change phone zenMode="）
            MethodDataList changePhoneList = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .returnType(void.class)
                            .addUsingString("Change phone zenMode=")));
            if (changePhoneList != null && !changePhoneList.isEmpty()) {
                MethodData changeMd = null;
                for (MethodData md : changePhoneList) {
                    List<String> pts = md.getParamTypeNames();
                    if ((pts.size() == 1 && "boolean".equals(pts.get(0)))
                            || (pts.size() == 2 && "long".equals(pts.get(0)) && "boolean".equals(pts.get(1)))) {
                        changeMd = md;
                        break;
                    }
                }
                if (changeMd != null) {
                    t.dndRepoCompanionClass = changeMd.getClassName();
                    t.dndChangePhoneMethod = changeMd.getMethodName();
                    t.dndChangePhoneParamCount = changeMd.getParamCount();
                    ClassData repoCls = changeMd.getDeclaredClass();
                    if (repoCls != null) {
                        MethodData supMd = repoCls.findMethod(FindMethod.create()
                                .matcher(MethodMatcher.create()
                                        .paramCount(0)
                                        .returnType(boolean.class))).singleOrNull();
                        if (supMd != null) {
                            t.dndIsPhoneSupportMethod = supMd.getMethodName();
                        }
                        MethodData readPhoneMd = repoCls.findMethod(FindMethod.create()
                                .matcher(MethodMatcher.create()
                                        .paramCount(0)
                                        .returnType(DND_PROTO_CLS))).singleOrNull();
                        if (readPhoneMd != null) {
                            t.dndReadPhoneMethod = readPhoneMd.getMethodName();
                        }
                        MethodDataList objMethods = repoCls.findMethod(FindMethod.create()
                                .matcher(MethodMatcher.create()
                                        .paramCount(1)
                                        .returnType(Object.class)));
                        if (objMethods != null) {
                            for (MethodData om : objMethods) {
                                List<String> pts = om.getParamTypeNames();
                                if (pts.size() == 1 && pts.get(0).contains("Continuation")) {
                                    t.dndReadDeviceMethod = om.getMethodName();
                                    break;
                                }
                            }
                        }
                    }
                }
            }

            // 4. DNDMsgProcessor（onMessageReceived 解析 DNDProto$DoNotDisturb）
            MethodDataList dndMsgList = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("onMessageReceived")
                            .paramCount(2)
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(DND_PROTO_CLS)
                                    .name("parseFrom"))));
            if (dndMsgList != null && !dndMsgList.isEmpty()) {
                t.dndMsgProcessorClass = dndMsgList.get(0).getClassName();
            }

            // 5. 握手组包类（DeviceInfoRequesterData）与 SystemUtils
            MethodDataList hsList = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .returnType(MSG_EVENT_CLS)
                            .addInvoke(MethodMatcher.create()
                                    .declaredClass(REQ_PROTO_CLS)
                                    .name("newBuilder"))));
            if (hsList != null && !hsList.isEmpty()) {
                MethodData hsMd = hsList.get(0);
                for (MethodData cand : hsList) {
                    if (Modifier.isStatic(cand.getModifiers())) {
                        hsMd = cand;
                        break;
                    }
                }
                t.handshakeClass = hsMd.getClassName();
                MethodDataList invokes = hsMd.getInvokes();
                if (invokes != null) {
                    for (MethodData inv : invokes) {
                        String icls = inv.getClassName();
                        if (inv.getParamCount() == 0 && "int".equals(inv.getReturnTypeName())
                                && !isFrameworkOrProtoClass(icls)) {
                            t.systemUtilsClass = icls;
                            t.sysRomVersionMethod = inv.getMethodName();
                            break;
                        }
                    }
                    if (!t.systemUtilsClass.isEmpty()) {
                        List<String> boolMethods = new ArrayList<>();
                        for (MethodData inv : invokes) {
                            if (t.systemUtilsClass.equals(inv.getClassName())
                                    && inv.getParamCount() == 0
                                    && "boolean".equals(inv.getReturnTypeName())) {
                                String mn = inv.getMethodName();
                                if (!boolMethods.contains(mn)) {
                                    boolMethods.add(mn);
                                }
                            }
                        }
                        if (boolMethods.size() >= 1) {
                            t.sysLinkageRomMethod = boolMethods.get(0);
                        }
                        if (boolMethods.size() >= 2) {
                            t.sysOplusRomMethod = boolMethods.get(1);
                        }
                    }
                }
            }

            // 6. 闹钟控制器与 ClockLinkManager
            ClassDataList alarmCtrlList = bridge.findClass(FindClass.create()
                    .searchPackages("com.heytap.wearable.watch.clock.manager")
                    .matcher(ClassMatcher.create()
                            .addMethod(MethodMatcher.create().name("alarmClockRing"))));
            if (alarmCtrlList != null && !alarmCtrlList.isEmpty()) {
                t.alarmControllerClass = alarmCtrlList.get(0).getName();
            }
            ClassDataList clmList = bridge.findClass(FindClass.create()
                    .searchPackages("com.heytap.wearable.watch.clock.manager")
                    .matcher(ClassMatcher.create()
                            .addField(FieldMatcher.create().name("INSTANCE"))
                            .addField(FieldMatcher.create().type("kotlin.Lazy"))));
            if (clmList != null && !clmList.isEmpty()) {
                t.clockLinkManagerClass = clmList.get(0).getName();
            }

            // 7. 流体云核心闸门与转换器
            MethodData fluidSupMd = findFirstMethod(bridge, MethodMatcher.create()
                    .paramCount(0).returnType(boolean.class)
                    .addUsingString("isSupportFluid: meta="));
            if (fluidSupMd == null) {
                fluidSupMd = findFirstMethod(bridge, MethodMatcher.create()
                        .paramCount(0).returnType(boolean.class)
                        .addUsingString("isSupportFluid: PantCardTools="));
            }
            if (fluidSupMd != null) {
                t.fluidSupportClass = fluidSupMd.getClassName();
                t.fluidSupportMethod = fluidSupMd.getMethodName();
            }

            MethodData fluidSecMd = findFirstMethod(bridge, MethodMatcher.create()
                    .paramCount(0).returnType(boolean.class)
                    .addUsingString("isSupportSecondFluid: "));
            if (fluidSecMd != null) {
                t.fluidSecondSupportClass = fluidSecMd.getClassName();
                t.fluidSecondSupportMethod = fluidSecMd.getMethodName();
            }

            MethodData fluidDevMd = findFirstMethod(bridge, MethodMatcher.create()
                    .paramCount(0).returnType(int.class)
                    .addUsingString("isDeviceSupportFluid: "));
            if (fluidDevMd != null) {
                t.fluidDeviceSupportClass = fluidDevMd.getClassName();
                t.fluidDeviceSupportMethod = fluidDevMd.getMethodName();
            }

            MethodDataList convList = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .paramCount(3)
                            .usingStrings("ALL_STEPS", "KEY_D12_IMAGE")));
            MethodData convMd = null;
            if (convList != null) {
                for (MethodData md : convList) {
                    List<String> pts = md.getParamTypeNames();
                    if (pts.size() == 3 && "android.os.Bundle".equals(pts.get(1))) {
                        convMd = md;
                        break;
                    }
                }
            }
            if (convMd != null) {
                t.fluidConvertClass = convMd.getClassName();
                t.fluidConvertMethod = convMd.getMethodName();
                MethodDataList convInvokes = convMd.getInvokes();
                if (convInvokes != null) {
                    for (MethodData inv : convInvokes) {
                        if (inv.getParamCount() == 0 && "boolean".equals(inv.getReturnTypeName())
                                && ("o3".equals(inv.getMethodName())
                                || "isNewPbFieldCompat".equals(inv.getMethodName()))) {
                            t.fluidCompatClass = inv.getClassName();
                            t.fluidCompatMethod = inv.getMethodName();
                            break;
                        }
                    }
                }
            }
            if (t.fluidCompatClass.isEmpty()) {
                MethodData compatMd = findFirstMethod(bridge, MethodMatcher.create()
                        .paramCount(0).returnType(boolean.class)
                        .usingStrings("com.coloros.sceneservice", "com.oplus.pantanal.ums"));
                if (compatMd != null) {
                    t.fluidCompatClass = compatMd.getClassName();
                    t.fluidCompatMethod = compatMd.getMethodName();
                }
            }

            MethodData injectMd = findFirstMethod(bridge, MethodMatcher.create()
                    .paramTypes(android.os.Bundle.class)
                    .returnType(void.class)
                    .usingStrings("inject: device not support travel fluid, types=", "KEY_TYPES"));
            if (injectMd != null) {
                MethodDataList injInvokes = injectMd.getInvokes();
                if (injInvokes != null) {
                    List<String> gateKeys = new ArrayList<>();
                    List<String> gateClasses = new ArrayList<>();
                    List<String> gateMethods = new ArrayList<>();
                    for (MethodData inv : injInvokes) {
                        String icls = inv.getClassName();
                        String imethod = inv.getMethodName();
                        if (inv.getParamCount() == 0
                                && "boolean".equals(inv.getReturnTypeName())
                                && !isFrameworkOrProtoClass(icls)
                                && (t.fluidCompatClass.isEmpty() || t.fluidCompatClass.equals(icls))) {
                            String key = icls + "#" + imethod;
                            if (!gateKeys.contains(key)) {
                                gateKeys.add(key);
                                gateClasses.add(icls);
                                gateMethods.add(imethod);
                            }
                        }
                    }
                    if (gateClasses.size() >= 2) {
                        t.fluidGameSupportClass = gateClasses.get(0);
                        t.fluidGameSupportMethod = gateMethods.get(0);
                        t.fluidTravelSupportClass = gateClasses.get(1);
                        t.fluidTravelSupportMethod = gateMethods.get(1);
                    } else if (gateClasses.size() == 1) {
                        t.fluidTravelSupportClass = gateClasses.get(0);
                        t.fluidTravelSupportMethod = gateMethods.get(0);
                    }
                }
            }

            ClassDataList transList = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create()
                            .addUsingString("NTF_EventManager")
                            .addMethod(MethodMatcher.create().name("onNotificationFluid"))));
            if (transList != null && !transList.isEmpty()) {
                t.fluidTransceiverClass = transList.get(0).getName();
            }

            scanFluidHooks(bridge, t);
            scanPlugin(module, t);
            // 末位回调类型也会被混淆，依赖稳定的前四个参数和返回值。
            try {
                MethodData send = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                        .returnType(boolean.class)
                        .addParamType("pantanal.app.bean.CardViewInfo")
                        .addParamType("com.oplus.seedling.sdk.seedling.SeedlingUIData")
                        .addParamType(boolean.class).addParamType(Integer.class)
                        .addParamType(ClassMatcher.create()))).singleOrNull();
                if (send != null) {
                    t.fluidSendClass = send.getClassName();
                    t.fluidSendMethod = send.getMethodName();
                }
            } catch (RuntimeException ignored) {
                // 不影响其余功能解析，发送入口仍可走已知版本。
            }

            // 8. 流体云设置页 UI 数据类（FluidUiData / ui.a0 与 FluidInstalledItem / ui.w）
            ClassDataList itemClsList = bridge.findClass(FindClass.create()
                    .searchPackages("com.heytap.health.watch.notification.impl.ui")
                    .matcher(ClassMatcher.create()
                            .addMethod(MethodMatcher.create()
                                    .name("<init>")
                                    .paramTypes(
                                            "com.heytap.health.watch.notification.impl.ui.BrandItem",
                                            String.class.getName(),
                                            String.class.getName(),
                                            "com.heytap.health.watch.notification.impl.fluid.FluidAppInfo"))));
            if (itemClsList != null && !itemClsList.isEmpty()) {
                t.fluidInstalledItemClass = itemClsList.get(0).getName();
            }

            ClassDataList uiDataList = bridge.findClass(FindClass.create()
                    .searchPackages("com.heytap.health.watch.notification.impl.ui")
                    .matcher(ClassMatcher.create()
                            .addMethod(MethodMatcher.create()
                                    .name("<init>")
                                    .paramTypes(int.class, ArrayList.class, ArrayList.class, boolean.class))));
            if (uiDataList == null || uiDataList.isEmpty()) {
                uiDataList = bridge.findClass(FindClass.create()
                        .searchPackages("com.heytap.health.watch.notification.impl.ui")
                        .matcher(ClassMatcher.create()
                                .addMethod(MethodMatcher.create()
                                        .name("<init>")
                                        .paramTypes(int.class, List.class, ArrayList.class, boolean.class))));
            }
            if (uiDataList != null && !uiDataList.isEmpty()) {
                t.fluidUiDataClass = uiDataList.get(0).getName();
            }

            // 9. 手表睡眠模式联动（SleepModeManager#mergeSleepSetting）
            MethodMatcher sleepMergeMatcher = MethodMatcher.create()
                    .paramTypes("com.heytap.databaseengine.model.SleepModelSettings")
                    .returnType(void.class)
                    .usingStrings("SleepModeManager", "mergeSleepSetting appSetting:")
                    .addInvoke(MethodMatcher.create()
                            .declaredClass("com.heytap.databaseengine.model.SleepModelSettings")
                            .name("isStartNow"));
            MethodData sleepMergeMd = null;
            MethodDataList sleepList = bridge.findMethod(FindMethod.create()
                    .searchPackages("com.heytap.device.sleep")
                    .matcher(sleepMergeMatcher));
            if (sleepList != null && !sleepList.isEmpty()) {
                sleepMergeMd = sleepList.get(0);
            }
            if (sleepMergeMd == null) {
                sleepMergeMd = findFirstMethod(bridge, sleepMergeMatcher);
            }
            if (sleepMergeMd == null) {
                sleepMergeMd = findFirstMethod(bridge, MethodMatcher.create()
                        .paramTypes("com.heytap.databaseengine.model.SleepModelSettings")
                        .returnType(void.class)
                        .usingStrings("SleepModeManager", "Linkage phone zen mode, enable=")
                        .addInvoke(MethodMatcher.create()
                                .declaredClass("com.heytap.databaseengine.model.SleepModelSettings")
                                .name("isStartNow")));
            }
            if (sleepMergeMd != null) {
                t.sleepModeManagerClass = sleepMergeMd.getClassName();
                t.sleepModeMergeMethod = sleepMergeMd.getMethodName();
            }

            MethodData sleepStateMd = findFirstMethod(bridge, MethodMatcher.create()
                    .name("onMessageReceived")
                    .paramCount(2)
                    .usingStrings("Device sleep state changed, state=", "action_broadcast_device_fall_asleep")
                    .addInvoke(MethodMatcher.create()
                            .declaredClass("com.heytap.health.protocol.fitness.FitnessProto$SleepStateChangeNotify")
                            .name("parseFrom")));
            if (sleepStateMd != null) {
                t.sleepStateProcessorClass = sleepStateMd.getClassName();
            }

            MethodData sleepBuilderMd = findFirstMethod(bridge, MethodMatcher.create()
                    .paramTypes("com.heytap.databaseengine.model.SleepModelSettings", "int")
                    .returnType(MSG_EVENT_CLS)
                    .addInvoke(MethodMatcher.create()
                            .declaredClass("com.heytap.health.protocol.fitness.FitnessProto$SleepModelSetting$Builder")
                            .name("setStateSync")));
            if (sleepBuilderMd != null) {
                t.sleepProtoBuilderClass = sleepBuilderMd.getClassName();
                t.sleepProtoBuilderMethod = sleepBuilderMd.getMethodName();
            }

            MethodData sleepZenMd = findFirstMethod(bridge, MethodMatcher.create()
                    .paramTypes(int.class, boolean.class)
                    .returnType(void.class)
                    .usingStrings("SleepModeManager", "Sleep mode linkage phone zen mode，isOpen="));
            if (sleepZenMd == null) {
                sleepZenMd = findFirstMethod(bridge, MethodMatcher.create()
                        .paramTypes(int.class, boolean.class)
                        .returnType(void.class)
                        .addUsingString("Sleep mode linkage phone zen mode"));
            }
            if (sleepZenMd != null) {
                t.sleepLinkageZenClass = sleepZenMd.getClassName();
                t.sleepLinkageZenMethod = sleepZenMd.getMethodName();
            }

            long cost = System.currentTimeMillis() - startMs;
            Xp.log(TAG, "CoreDexKit resolved in " + cost + "ms:"
                    + " dm=" + t.dmHolderClass
                    + " dndMgr=" + t.dndManagerClass
                    + "(init=" + t.dndInitMethod + ",sync=" + t.dndSyncMethod + ",chg=" + t.dndDeviceChangedMethod + ")"
                    + " dndRepo=" + t.dndRepoCompanionClass
                    + "(sup=" + t.dndIsPhoneSupportMethod + ",read=" + t.dndReadPhoneMethod
                    + ",chg=" + t.dndChangePhoneMethod + "/" + t.dndChangePhoneParamCount
                    + ",dev=" + t.dndReadDeviceMethod + ")"
                    + " dndMsg=" + t.dndMsgProcessorClass
                    + " hs=" + t.handshakeClass
                    + " sys=" + t.systemUtilsClass
                    + "(" + t.sysRomVersionMethod + "," + t.sysLinkageRomMethod + "," + t.sysOplusRomMethod + ")"
                    + " alarm=" + t.alarmControllerClass + "/" + t.clockLinkManagerClass
                    + " fluid=(" + t.fluidSupportClass + "#" + t.fluidSupportMethod
                    + "," + t.fluidSecondSupportClass + "#" + t.fluidSecondSupportMethod
                    + "," + t.fluidDeviceSupportClass + "#" + t.fluidDeviceSupportMethod
                    + "," + t.fluidConvertClass + "#" + t.fluidConvertMethod
                    + "," + t.fluidCompatClass + "#" + t.fluidCompatMethod
                    + ",travel=" + t.fluidTravelSupportClass + "#" + t.fluidTravelSupportMethod
                    + ",game=" + t.fluidGameSupportClass + "#" + t.fluidGameSupportMethod
                    + ",trans=" + t.fluidTransceiverClass
                    + ",ui=" + t.fluidUiDataClass + "/" + t.fluidInstalledItemClass + ")"
                    + " sleep=(" + t.sleepModeManagerClass + "#" + t.sleepModeMergeMethod
                    + ",state=" + t.sleepStateProcessorClass
                    + ",bld=" + t.sleepProtoBuilderClass + "#" + t.sleepProtoBuilderMethod
                    + ",zen=" + t.sleepLinkageZenClass + "#" + t.sleepLinkageZenMethod + ")");
        } catch (Throwable err) {
            Xp.log(TAG, "CoreDexKit scan error", err);
        }
        return t;
    }

    /** 内置 Lite、Standard 共享同一 SDK。只在版本缓存未命中时解析其嵌套 DEX。 */
    private static void scanPlugin(XposedModule module, Targets t) {
        if (module == null) return;
        try (java.util.zip.ZipFile apk = new java.util.zip.ZipFile(module.getModuleApplicationInfo().sourceDir);
             java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(apk.getInputStream(
                     apk.getEntry("assets/seedlingsdk_plugin/standard/SeedlingSdk.apk")))) {
            List<byte[]> dex = new ArrayList<>();
            java.util.zip.ZipEntry entry;
            byte[] buffer = new byte[32768];
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.getName().matches("classes[0-9]*[.]dex")) continue;
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                int count;
                while ((count = zip.read(buffer)) != -1) out.write(buffer, 0, count);
                dex.add(out.toByteArray());
            }
            if (dex.isEmpty()) return;
            try (DexKitBridge sdk = DexKitBridge.create(dex.toArray(new byte[0][]))) {
                fluidHook(sdk, t, "systemConfig", MethodMatcher.create()
                        .paramTypes(android.content.Context.class).returnType(String.class)
                        .usingStrings("SystemUtils", "-"));
                fluidHook(sdk, t, "proxy", MethodMatcher.create().paramTypes(String.class)
                        .returnType(void.class).usingStrings("EngineViewProxy", ",parseData error, lite is null, tag:"));
                fluidHook(sdk, t, "update", MethodMatcher.create().paramCount(2)
                        .returnType(void.class).addUsingString("panta:sdp:EngineViewProxy.updateData "));
                fluidHook(sdk, t, "view", MethodMatcher.create().paramTypes(String.class, String.class)
                        .returnType(void.class).usingStrings("ULEView", "update page data: "));
                String proxy = t.fluidHooks.getProperty("hook.proxy", "");
                if (proxy.contains("#")) {
                    fluidHook(sdk, t, "callback", MethodMatcher.create()
                            .declaredClass(proxy.substring(0, proxy.indexOf('#'))).paramCount(1)
                            .returnType(void.class).addUsingString("callBack"));
                }
                ClassData engine = sdk.findClass(FindClass.create().matcher(ClassMatcher.create()
                        .usingStrings("STANDARD", "LITE", "REMOTE_VIEWS"))).singleOrNull();
                if (engine == null) return;
                MethodDataList getters = sdk.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                        .paramCount(0).returnType(engine.getName())));
                List<String> managers = new ArrayList<>();
                for (MethodData m : getters) {
                    if (java.lang.reflect.Modifier.isAbstract(m.getModifiers())
                            || java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                    managers.add(m.getClassName());
                    t.fluidHooks.setProperty("hook.getter." + m.getClassName(), m.getMethodName());
                }
                if (!managers.isEmpty()) {
                    t.fluidHooks.setProperty("hook.managers", android.text.TextUtils.join(",", managers));
                    t.fluidHooks.setProperty("hook.enum", engine.getName());
                }
                Xp.log(TAG, "Plugin DexKit targets=" + t.fluidHooks.stringPropertyNames());
            }
        } catch (Exception | LinkageError e) {
            Xp.log(TAG, "Plugin scan unavailable " + e.getClass().getSimpleName());
        }
    }

    private static void scanFluidHooks(DexKitBridge bridge, Targets t) {
        fluidHook(bridge, t, "settingsLoad", MethodMatcher.create()
                .declaredClass("com.heytap.health.watch.notification.impl.ui.FluidViewModel")
                .paramTypes("androidx.lifecycle.SavedStateHandle", "kotlin.coroutines.Continuation")
                .returnType(Object.class));
        fluidHook(bridge, t, "secure", MethodMatcher.create()
                .paramTypes(android.content.ContentResolver.class, String.class, int.class)
                .returnType(int.class).usingStrings("AppSettings", "Secure getInt has Exception: "));
        fluidHook(bridge, t, "traffic", MethodMatcher.create().paramTypes(String.class, String.class)
                .returnType(boolean.class).usingStrings("com.autonavi.minimap", "536879317", "536879239"));
        fluidHook(bridge, t, "channel", MethodMatcher.create().paramCount(6).returnType(void.class)
                .usingStrings("CardManagerProxy", "cardViewInfo", " createUIDataChannel: callbackId = "));
        fluidHook(bridge, t, "initial", MethodMatcher.create().paramCount(0)
                .returnType("com.oplus.seedling.sdk.seedling.SeedlingIntent")
                .usingStrings("systemInitData", "SeedCardEngine"));
        fluidHook(bridge, t, "ack", MethodMatcher.create().paramCount(2).returnType(void.class)
                .usingStrings("SeedlingCard", ", begin to receiveUIData tag = "));
        fluidHook(bridge, t, "ability", MethodMatcher.create().paramCount(0)
                .returnType(boolean.class).usingStrings("NTF_Ability", "isAboveOS14: "));
        fluidHook(bridge, t, "os14", MethodMatcher.create().paramTypes(boolean.class)
                .returnType(boolean.class).usingStrings("OSUtils", "checkIsAboveOSVersion14, above T, result="));
        fluidHook(bridge, t, "os141", MethodMatcher.create().paramCount(0)
                .returnType(boolean.class).usingStrings("OSUtils", "checkIsAboveOSVersion14.1, above T, result="));
        fluidHook(bridge, t, "enqueue", MethodMatcher.create().paramTypes(Runnable.class)
                .returnType(void.class).usingStrings("NTF_Module", "execute: "));
        fluidHook(bridge, t, "inject", MethodMatcher.create().paramTypes(android.os.Bundle.class)
                .returnType(void.class).usingStrings("NTF_FluidInjector", "inject: fluid_data missing"));
        fluidHook(bridge, t, "remove", MethodMatcher.create().paramTypes(android.os.Bundle.class)
                .returnType(void.class).usingStrings("NTF_FluidInjector", "remove: card id missing"));
        Xp.log(TAG, "Fluid DexKit targets=" + t.fluidHooks.stringPropertyNames());
    }

    private static void fluidHook(DexKitBridge bridge, Targets t, String key, MethodMatcher matcher) {
        try {
            MethodData hit = bridge.findMethod(FindMethod.create().matcher(matcher)).singleOrNull();
            if (hit != null) t.fluidHooks.setProperty("hook." + key,
                    hit.getClassName() + "#" + hit.getMethodName());
        } catch (RuntimeException ignored) {
            // 单个入口无法定位时，其余入口继续扫描。
        }
    }

    private static MethodData findFirstMethod(DexKitBridge bridge, MethodMatcher matcher) {
        MethodDataList list = bridge.findMethod(FindMethod.create().matcher(matcher));
        return (list != null && !list.isEmpty()) ? list.get(0) : null;
    }

    private static boolean isFrameworkOrProtoClass(String cls) {
        return cls == null
                || cls.startsWith("java.")
                || cls.startsWith("android.")
                || cls.startsWith("androidx.")
                || cls.startsWith("kotlin.")
                || cls.startsWith("kotlinx.")
                || cls.startsWith("com.google.")
                || cls.startsWith("com.heytap.health.protocol.")
                || cls.startsWith("com.oplus.");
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
        t.dmHolderClass = props.getProperty("dmHolderClass", "");
        t.dndManagerClass = props.getProperty("dndManagerClass", "");
        t.dndInitMethod = props.getProperty("dndInitMethod", "");
        t.dndSyncMethod = props.getProperty("dndSyncMethod", "");
        t.dndSyncIsStatic = "1".equals(props.getProperty("dndSyncIsStatic", "0"));
        t.dndDeviceChangedMethod = props.getProperty("dndDeviceChangedMethod", "");
        t.dndDeviceChangedNewSig = "1".equals(props.getProperty("dndDeviceChangedNewSig", "0"));
        t.dndRepoCompanionClass = props.getProperty("dndRepoCompanionClass", "");
        t.dndIsPhoneSupportMethod = props.getProperty("dndIsPhoneSupportMethod", "");
        t.dndReadPhoneMethod = props.getProperty("dndReadPhoneMethod", "");
        t.dndChangePhoneMethod = props.getProperty("dndChangePhoneMethod", "");
        t.dndChangePhoneParamCount = parseInt(props.getProperty("dndChangePhoneParamCount", "0"), 0);
        t.dndReadDeviceMethod = props.getProperty("dndReadDeviceMethod", "");
        t.dndMsgProcessorClass = props.getProperty("dndMsgProcessorClass", "");
        t.handshakeClass = props.getProperty("handshakeClass", "");
        t.systemUtilsClass = props.getProperty("systemUtilsClass", "");
        t.sysRomVersionMethod = props.getProperty("sysRomVersionMethod", "");
        t.sysLinkageRomMethod = props.getProperty("sysLinkageRomMethod", "");
        t.sysOplusRomMethod = props.getProperty("sysOplusRomMethod", "");
        t.alarmControllerClass = props.getProperty("alarmControllerClass", "");
        t.clockLinkManagerClass = props.getProperty("clockLinkManagerClass", "");
        t.fluidSupportClass = props.getProperty("fluidSupportClass", "");
        t.fluidSupportMethod = props.getProperty("fluidSupportMethod", "");
        t.fluidSecondSupportClass = props.getProperty("fluidSecondSupportClass", "");
        t.fluidSecondSupportMethod = props.getProperty("fluidSecondSupportMethod", "");
        t.fluidDeviceSupportClass = props.getProperty("fluidDeviceSupportClass", "");
        t.fluidDeviceSupportMethod = props.getProperty("fluidDeviceSupportMethod", "");
        for (String key : props.stringPropertyNames()) {
            if (key.startsWith("hook.")) t.fluidHooks.setProperty(key, props.getProperty(key));
        }
        t.fluidSendClass = props.getProperty("fluidSendClass", "");
        t.fluidConvertClass = props.getProperty("fluidConvertClass", "");
        t.fluidSendMethod = props.getProperty("fluidSendMethod", "");
        t.fluidConvertMethod = props.getProperty("fluidConvertMethod", "");
        t.fluidCompatClass = props.getProperty("fluidCompatClass", "");
        t.fluidCompatMethod = props.getProperty("fluidCompatMethod", "");
        t.fluidTravelSupportClass = props.getProperty("fluidTravelSupportClass", "");
        t.fluidTravelSupportMethod = props.getProperty("fluidTravelSupportMethod", "");
        t.fluidGameSupportClass = props.getProperty("fluidGameSupportClass", "");
        t.fluidGameSupportMethod = props.getProperty("fluidGameSupportMethod", "");
        t.fluidTransceiverClass = props.getProperty("fluidTransceiverClass", "");
        t.fluidUiDataClass = props.getProperty("fluidUiDataClass", "");
        t.fluidInstalledItemClass = props.getProperty("fluidInstalledItemClass", "");
        t.sleepModeManagerClass = props.getProperty("sleepModeManagerClass", "");
        t.sleepModeMergeMethod = props.getProperty("sleepModeMergeMethod", "");
        t.sleepStateProcessorClass = props.getProperty("sleepStateProcessorClass", "");
        t.sleepProtoBuilderClass = props.getProperty("sleepProtoBuilderClass", "");
        t.sleepProtoBuilderMethod = props.getProperty("sleepProtoBuilderMethod", "");
        t.sleepLinkageZenClass = props.getProperty("sleepLinkageZenClass", "");
        t.sleepLinkageZenMethod = props.getProperty("sleepLinkageZenMethod", "");
        return t;
    }

    private static void writeCache(File cacheFile, String apkStamp, Targets t) {
        File parent = cacheFile.getParentFile();
        File tmpFile = new File(parent, cacheFile.getName() + "." + android.os.Process.myPid() + ".tmp");
        try {
            if (parent != null) {
                parent.mkdirs();
            }
            Properties props = new Properties();
            props.setProperty("schemaVersion", SCHEMA_VERSION);
            props.setProperty("apkStamp", apkStamp);
            props.setProperty("dmHolderClass", t.dmHolderClass);
            props.setProperty("dndManagerClass", t.dndManagerClass);
            props.setProperty("dndInitMethod", t.dndInitMethod);
            props.setProperty("dndSyncMethod", t.dndSyncMethod);
            props.setProperty("dndSyncIsStatic", t.dndSyncIsStatic ? "1" : "0");
            props.setProperty("dndDeviceChangedMethod", t.dndDeviceChangedMethod);
            props.setProperty("dndDeviceChangedNewSig", t.dndDeviceChangedNewSig ? "1" : "0");
            props.setProperty("dndRepoCompanionClass", t.dndRepoCompanionClass);
            props.setProperty("dndIsPhoneSupportMethod", t.dndIsPhoneSupportMethod);
            props.setProperty("dndReadPhoneMethod", t.dndReadPhoneMethod);
            props.setProperty("dndChangePhoneMethod", t.dndChangePhoneMethod);
            props.setProperty("dndChangePhoneParamCount", String.valueOf(t.dndChangePhoneParamCount));
            props.setProperty("dndReadDeviceMethod", t.dndReadDeviceMethod);
            props.setProperty("dndMsgProcessorClass", t.dndMsgProcessorClass);
            props.setProperty("handshakeClass", t.handshakeClass);
            props.setProperty("systemUtilsClass", t.systemUtilsClass);
            props.setProperty("sysRomVersionMethod", t.sysRomVersionMethod);
            props.setProperty("sysLinkageRomMethod", t.sysLinkageRomMethod);
            props.setProperty("sysOplusRomMethod", t.sysOplusRomMethod);
            props.setProperty("alarmControllerClass", t.alarmControllerClass);
            props.setProperty("clockLinkManagerClass", t.clockLinkManagerClass);
            props.setProperty("fluidSupportClass", t.fluidSupportClass);
            props.setProperty("fluidSupportMethod", t.fluidSupportMethod);
            props.setProperty("fluidSecondSupportClass", t.fluidSecondSupportClass);
            props.setProperty("fluidSecondSupportMethod", t.fluidSecondSupportMethod);
            props.setProperty("fluidDeviceSupportClass", t.fluidDeviceSupportClass);
            props.setProperty("fluidDeviceSupportMethod", t.fluidDeviceSupportMethod);
            props.putAll(t.fluidHooks);
            props.setProperty("fluidSendClass", t.fluidSendClass);
            props.setProperty("fluidConvertClass", t.fluidConvertClass);
            props.setProperty("fluidSendMethod", t.fluidSendMethod);
            props.setProperty("fluidConvertMethod", t.fluidConvertMethod);
            props.setProperty("fluidCompatClass", t.fluidCompatClass);
            props.setProperty("fluidCompatMethod", t.fluidCompatMethod);
            props.setProperty("fluidTravelSupportClass", t.fluidTravelSupportClass);
            props.setProperty("fluidTravelSupportMethod", t.fluidTravelSupportMethod);
            props.setProperty("fluidGameSupportClass", t.fluidGameSupportClass);
            props.setProperty("fluidGameSupportMethod", t.fluidGameSupportMethod);
            props.setProperty("fluidTransceiverClass", t.fluidTransceiverClass);
            props.setProperty("fluidUiDataClass", t.fluidUiDataClass);
            props.setProperty("fluidInstalledItemClass", t.fluidInstalledItemClass);
            props.setProperty("sleepModeManagerClass", t.sleepModeManagerClass);
            props.setProperty("sleepModeMergeMethod", t.sleepModeMergeMethod);
            props.setProperty("sleepStateProcessorClass", t.sleepStateProcessorClass);
            props.setProperty("sleepProtoBuilderClass", t.sleepProtoBuilderClass);
            props.setProperty("sleepProtoBuilderMethod", t.sleepProtoBuilderMethod);
            props.setProperty("sleepLinkageZenClass", t.sleepLinkageZenClass);
            props.setProperty("sleepLinkageZenMethod", t.sleepLinkageZenMethod);
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                props.store(fos, "OHealthBridge Core DexKit Cache");
            }
            if (!tmpFile.renameTo(cacheFile)) {
                if (cacheFile.exists() && cacheFile.delete()) {
                    tmpFile.renameTo(cacheFile);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (tmpFile.exists()) {
                tmpFile.delete();
            }
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }
}
