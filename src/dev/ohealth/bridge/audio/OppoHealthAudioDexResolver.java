package dev.ohealth.bridge.audio;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

import io.github.libxposed.api.XposedModule;

final class OppoHealthAudioDexResolver {

    private static final String SCHEMA_VERSION = "2";
    private static final String CACHE_FILE_NAME = "ohealth_bridge_audio_dexkit.properties";
    private static final String TELECOM_PACKAGE = "com.heytap.health.telecom";

    private static volatile boolean sNativeLoaded;

    private OppoHealthAudioDexResolver() {
    }

    static final class Targets {
        // Fallback defaults verified on OPPO Health 6.11.10
        String supportClass = "com.heytap.health.telecom.m";
        String supportHfpMethod = "c";
        String supportMetaMethod = "b";

        String abilityClass = "com.heytap.health.telecom.n";
        String abilityAudioSwitchMethod = "x1";

        String telecomUtilsClass = "com.heytap.health.telecom.j";
        String sendAudioSwitchMethod = "i";

        String bridgeClass = "com.heytap.health.telecom.d";
        String bridgeSendMethod = "b";

        String companionClass = "com.heytap.health.telecom.q";
        String companionGetApiMethod = "a";

        String telecomOnceStubClass = "com.heytap.health.telecom.TelecomOnceApiProvider$binder$2$1";
    }

    static Targets resolve(XposedModule module, ApplicationInfo appInfo) {
        if (appInfo == null || appInfo.sourceDir == null) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "DexKit: ApplicationInfo/sourceDir is null, using fallback");
            return new Targets();
        }

        File apkFile = new File(appInfo.sourceDir);
        String apkStamp = apkFile.lastModified() + ":" + apkFile.length();
        File cacheFile = getCacheFile(appInfo);

        Targets cached = readCache(cacheFile, apkStamp);
        if (cached != null) {
            module.log(Log.INFO, AudioBridgeConstants.TAG, "DexKit: loaded cached targets for stamp=" + apkStamp);
            return cached;
        }

        Targets resolved = runDexKitScan(module, appInfo.sourceDir);
        writeCache(module, cacheFile, apkStamp, resolved);
        return resolved;
    }

    private static boolean ensureNativeLoaded(XposedModule module) {
        if (sNativeLoaded) {
            return true;
        }
        try {
            ApplicationInfo modInfo = module.getModuleApplicationInfo();
            if (modInfo != null && modInfo.nativeLibraryDir != null) {
                File so = new File(modInfo.nativeLibraryDir, "libdexkit.so");
                if (so.isFile()) {
                    try {
                        System.load(so.getAbsolutePath());
                        sNativeLoaded = true;
                        return true;
                    } catch (Throwable t) {
                        module.log(Log.WARN, AudioBridgeConstants.TAG,
                                "DexKit: System.load failed, trying loadLibrary", t);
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
            module.log(Log.WARN, AudioBridgeConstants.TAG,
                    "DexKit: System.loadLibrary failed, using fallback", t);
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
                module.log(Log.WARN, AudioBridgeConstants.TAG, "DexKit: bridge is null, using fallback");
                return targets;
            }

            // 1. PhoneTelecomSupport.supportHFPExtend (m.c) & metaData check (m.b)
            MethodData supportHfp = findUniqueMethod(bridge,
                    MethodMatcher.create()
                            .returnType(boolean.class)
                            .paramCount(0)
                            .addEqString("supportHFPExtend: is not LinkageColorOsRom"));
            if (supportHfp != null) {
                targets.supportClass = supportHfp.getClassName();
                targets.supportHfpMethod = supportHfp.getMethodName();

                MethodData supportMeta = findUniqueMethod(bridge,
                        MethodMatcher.create()
                                .declaredClass(targets.supportClass)
                                .returnType(boolean.class)
                                .paramTypes(Context.class, String.class, String.class));
                if (supportMeta == null) {
                    supportMeta = findUniqueMethod(bridge,
                            MethodMatcher.create()
                                    .declaredClass(targets.supportClass)
                                    .returnType(boolean.class)
                                    .paramTypes(ContextWrapper.class, String.class, String.class));
                }
                if (supportMeta != null) {
                    targets.supportMetaMethod = supportMeta.getMethodName();
                }
            }

            // 2. Watch ability audio switch flag (n.x1)
            MethodData ability = findUniqueMethod(bridge,
                    MethodMatcher.create()
                            .returnType(boolean.class)
                            .paramCount(0)
                            .addEqString(" not is "));
            if (ability != null) {
                targets.abilityClass = ability.getClassName();
                targets.abilityAudioSwitchMethod = ability.getMethodName();
            }

            // 3. sendWatchAudioSupport (j.i)
            MethodData sendAudioSwitch = findUniqueMethod(bridge,
                    MethodMatcher.create()
                            .returnType(void.class)
                            .paramCount(1)
                            .addEqString("sendWatchAudioSupport-> isSupportWatchAudioSwitch: "));
            if (sendAudioSwitch != null) {
                targets.telecomUtilsClass = sendAudioSwitch.getClassName();
                targets.sendAudioSwitchMethod = sendAudioSwitch.getMethodName();
            }

            // 4. PhoneTelecomBridge.sendBundle (d.b)
            MethodData bridgeSend = findUniqueMethod(bridge,
                    MethodMatcher.create()
                            .returnType(void.class)
                            .paramCount(2)
                            .addEqString("bindServiceIfNeeded failed"));
            if (bridgeSend != null) {
                targets.bridgeClass = bridgeSend.getClassName();
                targets.bridgeSendMethod = bridgeSend.getMethodName();
            }

            // 5. TelecomOnceApiProvider Companion.getApi (q.a)
            MethodData companionApi = findUniqueMethod(bridge,
                    MethodMatcher.create()
                            .returnType("com.heytap.health.telecom.aidl.ITelecomSyncOnce")
                            .addEqString("api_provider_telecom_once"));
            if (companionApi != null) {
                targets.companionClass = companionApi.getClassName();
                targets.companionGetApiMethod = companionApi.getMethodName();
            }

            // 6. TelecomOnceApiProvider$binder$2$1
            MethodData stubSendAudio = findUniqueMethod(bridge,
                    MethodMatcher.create()
                            .name("sendCallAudioState")
                            .addEqString("sendCallAudioState messageEvent -> name = "));
            if (stubSendAudio != null) {
                targets.telecomOnceStubClass = stubSendAudio.getClassName();
            }

            long cost = System.currentTimeMillis() - startMs;
            module.log(Log.INFO, AudioBridgeConstants.TAG,
                    "DexKit resolved in " + cost + "ms: support=" + targets.supportClass
                            + "{" + targets.supportHfpMethod + "," + targets.supportMetaMethod + "}"
                            + ", ability=" + targets.abilityClass + "." + targets.abilityAudioSwitchMethod
                            + ", utils=" + targets.telecomUtilsClass + "." + targets.sendAudioSwitchMethod
                            + ", bridge=" + targets.bridgeClass + "." + targets.bridgeSendMethod
                            + ", companion=" + targets.companionClass + "." + targets.companionGetApiMethod
                            + ", stub=" + targets.telecomOnceStubClass);
        } catch (Throwable t) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "DexKit scan error, falling back for unresolved targets", t);
        }
        return targets;
    }

    private static MethodData findUniqueMethod(DexKitBridge bridge, MethodMatcher matcher) {
        FindMethod query = FindMethod.create()
                .searchPackages(TELECOM_PACKAGE)
                .matcher(matcher);
        MethodDataList list = bridge.findMethod(query);
        if (list == null || list.isEmpty()) {
            return null;
        }
        return list.get(0);
    }

    private static File getCacheFile(ApplicationInfo appInfo) {
        File cacheDir = new File(appInfo.dataDir, "cache");
        return new File(cacheDir, CACHE_FILE_NAME);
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
        t.supportClass = props.getProperty("supportClass", t.supportClass);
        t.supportHfpMethod = props.getProperty("supportHfpMethod", t.supportHfpMethod);
        t.supportMetaMethod = props.getProperty("supportMetaMethod", t.supportMetaMethod);
        t.abilityClass = props.getProperty("abilityClass", t.abilityClass);
        t.abilityAudioSwitchMethod = props.getProperty("abilityAudioSwitchMethod", t.abilityAudioSwitchMethod);
        t.telecomUtilsClass = props.getProperty("telecomUtilsClass", t.telecomUtilsClass);
        t.sendAudioSwitchMethod = props.getProperty("sendAudioSwitchMethod", t.sendAudioSwitchMethod);
        t.bridgeClass = props.getProperty("bridgeClass", t.bridgeClass);
        t.bridgeSendMethod = props.getProperty("bridgeSendMethod", t.bridgeSendMethod);
        t.companionClass = props.getProperty("companionClass", t.companionClass);
        t.companionGetApiMethod = props.getProperty("companionGetApiMethod", t.companionGetApiMethod);
        t.telecomOnceStubClass = props.getProperty("telecomOnceStubClass", t.telecomOnceStubClass);
        return t;
    }

    private static void writeCache(
            XposedModule module, File cacheFile, String apkStamp, Targets t) {
        try {
            File parent = cacheFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return;
            }
            Properties props = new Properties();
            props.setProperty("schemaVersion", SCHEMA_VERSION);
            props.setProperty("apkStamp", apkStamp);
            props.setProperty("supportClass", t.supportClass);
            props.setProperty("supportHfpMethod", t.supportHfpMethod);
            props.setProperty("supportMetaMethod", t.supportMetaMethod);
            props.setProperty("abilityClass", t.abilityClass);
            props.setProperty("abilityAudioSwitchMethod", t.abilityAudioSwitchMethod);
            props.setProperty("telecomUtilsClass", t.telecomUtilsClass);
            props.setProperty("sendAudioSwitchMethod", t.sendAudioSwitchMethod);
            props.setProperty("bridgeClass", t.bridgeClass);
            props.setProperty("bridgeSendMethod", t.bridgeSendMethod);
            props.setProperty("companionClass", t.companionClass);
            props.setProperty("companionGetApiMethod", t.companionGetApiMethod);
            props.setProperty("telecomOnceStubClass", t.telecomOnceStubClass);

            File tmpFile = new File(parent, CACHE_FILE_NAME + ".tmp." + android.os.Process.myPid());
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                props.store(fos, "OHealthBridge Audio DexKit cache");
            }
            if (!tmpFile.renameTo(cacheFile)) {
                tmpFile.delete();
            }
        } catch (Throwable e) {
            module.log(Log.WARN, AudioBridgeConstants.TAG, "DexKit: failed to write cache", e);
        }
    }
}
