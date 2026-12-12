package com.mioppo.watchcam.hooks

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.mioppo.watchcam.BridgeLog
import com.mioppo.watchcam.bridge.OppoWatchCameraSession
import com.mioppo.watchcam.proto.WatchAgentProtocol
import com.mioppo.watchcam.util.OafDexResolver
import com.mioppo.watchcam.util.OafResolvedTargets
import io.github.libxposed.api.XposedModule
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Hooks OPPO Health (com.heytap.health) using libxposed API 102 + DexKit:
 * 1. Forces DMProto$RtosCameraSupport$Builder.setSupport(1) (CMD=172) to unlock RTOS watch preview.
 * 2. Spoofs OAF EndpointInfoParams vendorId="OPPO" & productId="PKB110" and CapEx appName="com.oplus.camera"
 *    so OPPO Watch DeviceManager enables camera_assistant_ability=1 automatically.
 * 3. Dynamically registers app:camera.helper.provider:1.0 (channels 104 & 110) into OAF's local SDP DB.
 * 4. Bridges channel 104 control packets + OAF StreamTransfer H.264 stream directly to Xiaomi Camera RCS.
 */
object OppoHealthHook {

    private const val TAG = "MiOppoBridge-OppoHealth"
    private const val HOST_AGENT_IMPL = "com.heytap.health.watch.oaf.ScreenShotAgent"
    private const val PROBE_STR = "__MIOPPO_PROBE__"

    /** 向 OAF SDP 库注册/注销时使用的包名。 */
    private const val CAMERA_PROVIDER_PACKAGE = "com.heytap.health"

    private const val CAMERA_PROVIDER_XML = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <provider connectionType="BT|BLE|WIFI" impl="$HOST_AGENT_IMPL" limit="ANY" name="com.oplus.camera" timeout="10" urn="app:camera.helper.provider:1.0">
        <channel id="104" priority="low" reliability="disable" />
        <channel id="110" priority="low" reliability="disable" />
    </provider>
</resources>"""

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeSession: OppoWatchCameraSession? = null

    @Volatile
    private var activeCameraSocket: Any? = null

    @Volatile
    private var lastCameraAgent: Any? = null

    @Volatile
    private var lastCameraPeer: Any? = null

    @Volatile
    private var resolvedTargets: OafResolvedTargets? = null

    private val cameraAgentIds = ConcurrentHashMap<String, String>()

    @Volatile
    private var cameraServiceDesc: Any? = null

    @Volatile
    private var cameraSessionActive: Boolean = false

    private val activeStreamAgentId = ThreadLocal<String?>()
    private val inRegistration = ThreadLocal<Boolean>()
    private val registerLock = Any()

    /** 已成功注册相机 profile 的 FrameworkService 实例（服务重建后需重新注册）。 */
    @Volatile
    private var lastRegisteredServiceInstance: Any? = null

    /** 成功注册次数，用于日志区分首次注册与服务重建后的重新注册。 */
    private val profileRegisterCount = java.util.concurrent.atomic.AtomicInteger(0)

    // Cached (mAleRecords field, mNoOfRecords field) per CapEx params class
    private val capexParamsFieldCache = ConcurrentHashMap<Class<*>, Pair<Field, Field?>>()

    fun init(
        module: XposedModule,
        cl: ClassLoader,
        processName: String,
        apkPath: String?,
        cacheDir: File?,
        nativeLibDir: String?
    ) {
        val targets = OafDexResolver.resolve(apkPath, cacheDir, nativeLibDir)
        resolvedTargets = targets

        hookApplicationContext(module)
        hookRtosCameraSupportUnlock(module, cl)
        hookOafAuthenticationBypass(module, cl)
        hookOafEndpointVendorId(module, cl, targets)
        hookOafCapexCameraAppName(module, cl, targets)
        hookOafDynamicCameraProfileRegistration(module, cl)
        hookOafSdpCameraOverride(module, cl, targets)
        hookOafBaseJobAgentAndSocket(module, cl)

        BridgeLog.i(TAG, "OppoHealth hooks ready (process=$processName, dexkitCache=${targets.fromCache})")
    }

    private fun loadClassOrNull(cl: ClassLoader, name: String): Class<*>? {
        return try {
            cl.loadClass(name)
        } catch (_: Throwable) {
            null
        }
    }

    private fun hookApplicationContext(module: XposedModule) {
        try {
            val onCreate = Application::class.java.getDeclaredMethod("onCreate")
            module.hook(onCreate).intercept { chain ->
                val res = chain.proceed()
                appContext = chain.thisObject as? Context
                res
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "Application.onCreate hook failed: ${t.message}")
        }
    }

    private fun hookRtosCameraSupportUnlock(module: XposedModule, cl: ClassLoader) {
        try {
            val builderClass = loadClassOrNull(
                cl,
                "com.heytap.health.protocol.dm.DMProto\$RtosCameraSupport\$Builder"
            ) ?: return
            val setSupport = builderClass.getDeclaredMethod("setSupport", Int::class.javaPrimitiveType)
            module.hook(setSupport).intercept { chain ->
                BridgeLog.d(TAG, "RtosCameraSupport.setSupport(${chain.args[0]}) -> 1")
                chain.proceed(arrayOf<Any>(1))
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "RtosCameraSupport hook failed: ${t.message}")
        }
    }

    private fun hookOafAuthenticationBypass(module: XposedModule, cl: ClassLoader) {
        try {
            val authClass = loadClassOrNull(
                cl,
                "com.heytap.accessory.authcode.AuthenticationManager"
            ) ?: return
            for (m in authClass.declaredMethods) {
                if (m.name == "check" && !Modifier.isAbstract(m.modifiers)) {
                    module.hook(m).intercept { 0 }
                }
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "AuthenticationManager hook failed: ${t.message}")
        }
    }

    /**
     * Spoofs OAF handshake EndpointInfoParams.mVendorId -> "OPPO" and mProductId -> "PKB110".
     * Dynamically locates the two String setters by probing EndpointInfoParams.toString().
     */
    private fun hookOafEndpointVendorId(module: XposedModule, cl: ClassLoader, targets: OafResolvedTargets) {
        try {
            val endpointCls = loadClassOrNull(cl, targets.endpointInfoClass)
            if (endpointCls == null) {
                BridgeLog.e(TAG, "EndpointInfoParams class not found: ${targets.endpointInfoClass}")
                return
            }
            var setVendorId: Method? = null
            var setProductId: Method? = null

            // Probe (String)V setters against toString() so obfuscated setter names never break on updates
            try {
                val ctor = endpointCls.getDeclaredConstructor().apply { isAccessible = true }
                for (m in endpointCls.declaredMethods) {
                    if (Modifier.isStatic(m.modifiers) || Modifier.isAbstract(m.modifiers)) continue
                    if (m.returnType == Void.TYPE && m.parameterTypes.size == 1 && m.parameterTypes[0] == String::class.java) {
                        val probe = ctor.newInstance()
                        m.isAccessible = true
                        m.invoke(probe, PROBE_STR)
                        val str = probe.toString()
                        if (str.contains("mVendorId='$PROBE_STR'")) {
                            setVendorId = m
                        } else if (str.contains("mProductId='$PROBE_STR'")) {
                            setProductId = m
                        }
                    }
                }
            } catch (_: Throwable) {
            }

            // Fallback to known v6.11.10 names if probing failed
            if (setVendorId == null) {
                setVendorId = runCatching { endpointCls.getDeclaredMethod("e", String::class.java) }.getOrNull()
            }
            if (setProductId == null) {
                setProductId = runCatching { endpointCls.getDeclaredMethod("d", String::class.java) }.getOrNull()
            }

            if (setVendorId != null) {
                module.hook(setVendorId).intercept { chain ->
                    val orig = chain.args[0] as? String
                    if (orig != null && !orig.equals("OPPO", ignoreCase = true) && !orig.equals("OPLUS", ignoreCase = true)) {
                        BridgeLog.d(TAG, "EndpointInfoParams.vendorId($orig -> OPPO)")
                        return@intercept chain.proceed(arrayOf<Any>("OPPO"))
                    }
                    chain.proceed()
                }
            } else {
                BridgeLog.e(TAG, "EndpointInfoParams setVendorId method not found in ${endpointCls.name}")
            }

            if (setProductId != null) {
                module.hook(setProductId).intercept { chain ->
                    val orig = chain.args[0] as? String
                    val isWatchValue = orig != null && (
                        orig.equals("PKB110", ignoreCase = true) ||
                            orig.equals("oppo", ignoreCase = true) ||
                            orig.startsWith("OW", ignoreCase = true)
                        )
                    if (!orig.isNullOrEmpty() && !isWatchValue) {
                        BridgeLog.d(TAG, "EndpointInfoParams.productId($orig -> PKB110)")
                        return@intercept chain.proceed(arrayOf<Any>("PKB110"))
                    }
                    chain.proceed()
                }
            } else {
                BridgeLog.e(TAG, "EndpointInfoParams setProductId method not found in ${endpointCls.name}")
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "EndpointInfoParams hook failed: ${t.message}")
        }
    }

    /**
     * Splits app:camera.helper.provider into its own CapEx ALE record with appName="com.oplus.camera"
     * right before CapEx response / incremental update serialization.
     * Matches serializer methods strictly by parameter types (long, long, ParamsClass) — no obfuscated names.
     */
    private fun hookOafCapexCameraAppName(module: XposedModule, cl: ClassLoader, targets: OafResolvedTargets) {
        try {
            val protoD = loadClassOrNull(cl, targets.capexProtoClass)
            if (protoD == null) {
                BridgeLog.e(TAG, "CapEx proto class not found: ${targets.capexProtoClass}; " +
                    "watch will not see com.oplus.camera capability")
                return
            }
            val protoB = loadClassOrNull(cl, targets.capexFullParamsClass)
            val protoC = loadClassOrNull(cl, targets.capexUpdateParamsClass)

            for (m in protoD.declaredMethods) {
                if (Modifier.isAbstract(m.modifiers)) continue
                val pts = m.parameterTypes
                if (pts.size == 3 &&
                    pts[0] == Long::class.javaPrimitiveType &&
                    pts[1] == Long::class.javaPrimitiveType
                ) {
                    if (protoB != null && pts[2] == protoB) {
                        module.hook(m).intercept { chain ->
                            splitCameraRecordForCapex(chain.args[2], protoB)
                            chain.proceed()
                        }
                    } else if (protoC != null && pts[2] == protoC) {
                        module.hook(m).intercept { chain ->
                            splitCameraRecordForCapex(chain.args[2], protoC)
                            chain.proceed()
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "CapEx appName hook failed: ${t.message}", t)
        }
    }

    private fun resolveCapexParamsFields(paramsCls: Class<*>): Pair<Field, Field?>? {
        capexParamsFieldCache[paramsCls]?.let { return it }
        var listField: Field? = null
        var countField: Field? = null

        try {
            val ctor = paramsCls.getDeclaredConstructor().apply { isAccessible = true }
            for (f in paramsCls.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                f.isAccessible = true
                if (List::class.java.isAssignableFrom(f.type)) {
                    val probe = ctor.newInstance()
                    f.set(probe, listOf(PROBE_STR))
                    if (probe.toString().contains("mAleRecords=[$PROBE_STR]")) {
                        listField = f
                    }
                } else if (f.type == Int::class.javaPrimitiveType) {
                    val probe = ctor.newInstance()
                    f.setInt(probe, 13579)
                    if (probe.toString().contains("mNoOfRecords=13579")) {
                        countField = f
                    }
                }
            }
        } catch (_: Throwable) {
        }

        if (listField == null) {
            listField = paramsCls.declaredFields.firstOrNull {
                !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type)
            }?.apply { isAccessible = true }
        }
        val resolved = listField?.let { Pair(it, countField) } ?: return null
        capexParamsFieldCache[paramsCls] = resolved
        return resolved
    }

    @Suppress("UNCHECKED_CAST")
    private fun splitCameraRecordForCapex(paramsObj: Any?, paramsCls: Class<*>) {
        if (paramsObj == null) return
        try {
            val (listField, countField) = resolveCapexParamsFields(paramsCls) ?: return
            val records = listField.get(paramsObj) as? MutableList<Any> ?: return
            if (records.isEmpty()) return

            val toAdd = ArrayList<Any>()
            var alreadyHasCamera = false
            for (rec in records) {
                val recCls = rec.javaClass
                val recFields = recCls.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
                val agentsField = recFields.firstOrNull { List::class.java.isAssignableFrom(it.type) }
                    ?.apply { isAccessible = true } ?: continue
                // 动态注册的记录 appName 常为纯数字（如 "65535"），不能只按包含 '.' 匹配：
                // 优先取含 '.' 的包名字段，否则回退到字段 "a"（protocol.b$a / c$a 的 appName）或首个 String 字段。
                val appNameField = recFields.firstOrNull { f ->
                    if (f.type != String::class.java) return@firstOrNull false
                    f.isAccessible = true
                    val v = f.get(rec) as? String
                    v != null && v.contains('.')
                } ?: recFields.firstOrNull { f ->
                    f.type == String::class.java && f.name == "a"
                }?.apply { isAccessible = true } ?: recFields.firstOrNull { f ->
                    f.type == String::class.java
                }?.apply { isAccessible = true } ?: continue

                val appName = appNameField.get(rec) as? String ?: ""
                if (appName == "65535" || !appName.contains('.')) continue
                val agents = agentsField.get(rec) as? MutableList<Any> ?: continue
                if (appName == "com.oplus.camera" || appName == "com.oppo.camera") {
                    if (agents.any { ag ->
                        ag.javaClass.declaredFields.any { f ->
                            !Modifier.isStatic(f.modifiers) && f.type == String::class.java && runCatching {
                                f.isAccessible = true
                                f.get(ag) == "app:camera.helper.provider"
                            }.getOrDefault(false)
                        }
                    }) {
                        alreadyHasCamera = true
                    }
                    continue
                }

                val camAgents = ArrayList<Any>()
                val iter = agents.iterator()
                while (iter.hasNext()) {
                    val ag = iter.next()
                    val isCameraAgent = ag.javaClass.declaredFields.any { f ->
                        !Modifier.isStatic(f.modifiers) && f.type == String::class.java && runCatching {
                            f.isAccessible = true
                            f.get(ag) == "app:camera.helper.provider"
                        }.getOrDefault(false)
                    }
                    if (isCameraAgent) {
                        camAgents.add(ag)
                        iter.remove()
                    }
                }
                if (camAgents.isNotEmpty()) {
                    val ctor = recCls.getDeclaredConstructor().apply { isAccessible = true }
                    val newRec = ctor.newInstance()
                    for (f in recFields) {
                        f.isAccessible = true
                        f.set(newRec, f.get(rec))
                    }
                    appNameField.set(newRec, "com.oplus.camera")
                    agentsField.set(newRec, camAgents)
                    toAdd.add(newRec)
                }
            }
            if (toAdd.isNotEmpty()) {
                records.addAll(toAdd)
                countField?.setInt(paramsObj, records.size)
                BridgeLog.diag(TAG, "CapEx exposed app:camera.helper.provider as com.oplus.camera (records=${records.size})")
            } else if (alreadyHasCamera) {
                BridgeLog.diag(TAG, "CapEx already contains com.oplus.camera camera record (records=${records.size})")
            } else {
                // 没有可拆分的相机记录：说明 SDP 库里当前没有 app:camera.helper.provider。
                // 手表端将看不到相机能力（不发起连接），打印当前记录概要便于对比排查。
                val summary = records.joinToString("; ") { rec ->
                    val name = runCatching {
                        rec.javaClass.getDeclaredField("a").apply { isAccessible = true }.get(rec)
                    }.getOrNull() ?: rec.toString()
                    name.toString()
                }
                BridgeLog.diag(TAG, "CapEx broadcast WITHOUT camera record (records=${records.size}, apps=[$summary]); " +
                    "watch will not see camera capability")
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "splitCameraRecordForCapex failed: ${t.message}", t)
        }
    }

    /**
     * 动态把 app:camera.helper.provider:1.0 注入 OPPO 健康的 OAF SDP 库。
     *
     * 关键：注册必须跟随 FrameworkService 实例，而不是进程内只做一次。
     * OAF 的框架服务是一个 android.app.Service，会被系统销毁重建（其 static 字段包含
     * sIsFrameworkStarted / sIsRegisterIntentSent）；每次重建后 startRegisteredApps() 都会
     * 在新实例上重新执行，此前注入的 profile 也随之丢失。
     *
     * 早期实现用一个全局 AtomicBoolean 在注册“之前”就永久置位，导致框架服务重建后
     * 再也无法重新注册：CapEx 不再广播 app:camera.helper.provider，手表端看不到相机能力，
     * 于是根本不发起连接（日志表现为 Watch cameraassistant connected 从此消失，且永久不恢复）。
     *
     * 现在改为按“当前 FrameworkService 实例”去重：新实例 = 重新注册。
     */
    private fun hookOafDynamicCameraProfileRegistration(module: XposedModule, cl: ClassLoader) {
        val fwkClass = loadClassOrNull(cl, "com.heytap.accessory.platform.services.FrameworkService")
        if (fwkClass == null) {
            BridgeLog.e(TAG, "FrameworkService not found; camera profile registration DISABLED " +
                "(watch will show no camera capability)")
            return
        }
        val startApps = runCatching {
            fwkClass.getDeclaredMethod("startRegisteredApps", Context::class.java)
        }.getOrNull()
        if (startApps == null) {
            BridgeLog.e(TAG, "FrameworkService.startRegisteredApps(Context) not found; " +
                "camera profile registration DISABLED")
            return
        }
        val registerDynamic = runCatching {
            fwkClass.getDeclaredMethod(
                "registerServiceProfileDynamic",
                String::class.java,
                ByteArray::class.java
            ).apply { isAccessible = true }
        }.getOrNull()
        if (registerDynamic == null) {
            BridgeLog.e(TAG, "registerServiceProfileDynamic(String,byte[]) not found; " +
                "camera profile registration DISABLED")
            return
        }
        // 注意：不要调用 unRegisterServiceProfileDynamic 来“清理旧记录”。
        // 它按包名移除该包下的所有注册（SDP 管理器 e(String) 会整组删），
        // 会把 OPPO 健康自身的截图/音乐等记录一并删掉，而 registerServiceProfileDynamic
        // 只加回相机这一条，导致 CapEx 记录数下降且手表端看不到相机能力。

        module.hook(startApps).intercept { chain ->
            val res = chain.proceed()
            // 以服务实例为粒度去重：同实例保留已有状态，新实例（服务重建）清空旧缓存后重新校验注册。
            val instance = chain.thisObject
            if (instance != null && instance !== lastRegisteredServiceInstance) {
                cameraAgentIds.clear()
                cameraServiceDesc = null
                lastRegisteredServiceInstance = instance
            }
            ensureCameraProfileRegistered(cl, "startRegisteredApps.exit")
            res
        }
        BridgeLog.i(TAG, "Hooked FrameworkService.startRegisteredApps for camera profile injection")

        for (m in fwkClass.declaredMethods) {
            if (m.name == "addLocalServiceRecord" && !Modifier.isAbstract(m.modifiers)) {
                module.hook(m).intercept { chain ->
                    val ret = chain.proceed()
                    extractCameraAgentIdFromDesc(ret)
                    ret
                }
            }
        }
    }

    private fun ensureCameraProfileRegistered(cl: ClassLoader, source: String) {
        if (inRegistration.get() == true) return
        synchronized(registerLock) {
            if (inRegistration.get() == true) return
            inRegistration.set(true)
            try {
                if (refreshCameraAgentIds(cl)) {
                    BridgeLog.d(TAG, "ensureCameraProfileRegistered($source): already in SDP DB ($cameraAgentIds)")
                    return
                }
                val fwkClass = loadClassOrNull(cl, "com.heytap.accessory.platform.services.FrameworkService") ?: return
                val registerDynamic = fwkClass.getDeclaredMethod(
                    "registerServiceProfileDynamic",
                    String::class.java,
                    ByteArray::class.java
                ).apply { isAccessible = true }
                val xmlBytes = CAMERA_PROVIDER_XML.toByteArray(StandardCharsets.UTF_8)
                val ok = registerDynamic.invoke(null, CAMERA_PROVIDER_PACKAGE, xmlBytes)
                val present = refreshCameraAgentIds(cl)
                val count = profileRegisterCount.incrementAndGet()
                BridgeLog.i(
                    TAG,
                    "Registered camera provider profile via $source (ok=$ok, present=$present, agents=$cameraAgentIds, count=$count)"
                )
            } catch (t: Throwable) {
                BridgeLog.e(TAG, "ensureCameraProfileRegistered($source) failed: ${t.message}", t)
            } finally {
                inRegistration.remove()
            }
        }
    }

    private fun extractCameraAgentIdFromDesc(desc: Any?) {
        if (desc == null) return
        val str = desc.toString()
        if (!str.contains("camera.helper", ignoreCase = true)) return

        val regex = Regex("""agentId=([^,}]+).*profileId=([^,}]+)""")
        val match = regex.find(str)
        if (match != null) {
            val agentId = match.groupValues[1].trim()
            val profileId = match.groupValues[2].trim()
            if (agentId.isNotEmpty() && profileId.isNotEmpty()) {
                cameraAgentIds[profileId] = agentId
                cameraServiceDesc = desc
                BridgeLog.diag(TAG, "Captured camera SDP desc: $profileId -> agentId=$agentId")
                return
            }
        }
        try {
            val cls = desc.javaClass
            val agentId = runCatching {
                cls.getDeclaredField("b").apply { isAccessible = true }.get(desc) as? String
            }.getOrNull()
            val profileId = runCatching {
                cls.getDeclaredField("n").apply { isAccessible = true }.get(desc) as? String
            }.getOrNull()
            if (!agentId.isNullOrEmpty() && !profileId.isNullOrEmpty()) {
                cameraAgentIds[profileId] = agentId
                cameraServiceDesc = desc
                BridgeLog.diag(TAG, "Captured camera SDP desc (fields): $profileId -> agentId=$agentId")
            }
        } catch (_: Throwable) {
        }
    }

    private fun refreshCameraAgentIds(cl: ClassLoader): Boolean {
        try {
            val sdpClsName = resolvedTargets?.sdpManagerClass ?: "com.heytap.accessory.sdp.service.b"
            val sdpClass = loadClassOrNull(cl, sdpClsName) ?: return false

            val getInstance = sdpClass.declaredMethods.firstOrNull { m ->
                Modifier.isStatic(m.modifiers) &&
                    m.parameterTypes.isEmpty() &&
                    m.returnType == sdpClass
            }?.apply { isAccessible = true } ?: return false
            val sdpInstance = getInstance.invoke(null) ?: return false

            var allDescs: List<*>? = null
            for (m in sdpClass.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || Modifier.isAbstract(m.modifiers)) continue
                val pts = m.parameterTypes
                if (pts.size == 1 && pts[0] == String::class.java && List::class.java.isAssignableFrom(m.returnType)) {
                    m.isAccessible = true
                    val candidate = runCatching { m.invoke(sdpInstance, CAMERA_PROVIDER_PACKAGE) as? List<*> }.getOrNull()
                    if (!candidate.isNullOrEmpty() && candidate.any { item ->
                            item != null && item !is String &&
                                (item.toString().contains("FrameworkServiceDescription") || item.toString().contains("profileId="))
                        }
                    ) {
                        allDescs = candidate
                        break
                    }
                }
            }

            if (allDescs == null) return cameraAgentIds.isNotEmpty()

            cameraAgentIds.clear()
            for (desc in allDescs) {
                extractCameraAgentIdFromDesc(desc)
            }
            return cameraAgentIds.isNotEmpty()
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "refreshCameraAgentIds failed: ${t.message}")
            return cameraAgentIds.isNotEmpty()
        }
    }

    private fun resolveCameraAgentId(cl: ClassLoader, peer: Any?): String? {
        if (cameraAgentIds.isEmpty()) {
            refreshCameraAgentIds(cl)
        }
        val peerStr = peer?.toString() ?: ""
        if (peerStr.contains("Profile Version:2.0")) {
            cameraAgentIds["app:camera.helper.provider:2.0"]?.let { return it }
        }
        return cameraAgentIds["app:camera.helper.provider:1.0"]
            ?: cameraAgentIds["app:camera.helper.provider:2.0"]
            ?: cameraAgentIds.values.firstOrNull()
    }

    /**
     * Overrides SDP's (pkg, implClass) -> FrameworkServiceDescription lookup during active camera
     * sessions so StreamTransfer resolves our borrowed ScreenShotAgent to the camera agentId.
     */
    private fun hookOafSdpCameraOverride(module: XposedModule, cl: ClassLoader, targets: OafResolvedTargets) {
        try {
            val sdpClass = loadClassOrNull(cl, targets.sdpManagerClass)
            if (sdpClass == null) {
                BridgeLog.e(TAG, "SDP manager class not found: ${targets.sdpManagerClass}")
                return
            }
            val descClass = loadClassOrNull(cl, "com.heytap.accessory.base.bean.FrameworkServiceDescription")
            if (descClass == null) {
                BridgeLog.e(TAG, "FrameworkServiceDescription class not found")
                return
            }

            val lookupMethod = sdpClass.declaredMethods.firstOrNull { m ->
                !Modifier.isStatic(m.modifiers) &&
                    !Modifier.isAbstract(m.modifiers) &&
                    m.parameterTypes.size == 2 &&
                    m.parameterTypes[0] == String::class.java &&
                    m.parameterTypes[1] == String::class.java &&
                    m.returnType == descClass
            }

            if (lookupMethod != null) {
                module.hook(lookupMethod).intercept { chain ->
                    if (cameraSessionActive && chain.args.getOrNull(1) == HOST_AGENT_IMPL) {
                        val camDesc = cameraServiceDesc
                        if (camDesc != null) {
                            BridgeLog.diag(TAG, "SDP lookup overridden with cameraServiceDesc")
                            return@intercept camDesc
                        }
                    }
                    chain.proceed()
                }
            } else {
                BridgeLog.e(TAG, "SDP (String,String)->FrameworkServiceDescription method not found in ${sdpClass.name}")
            }

            // Ensure camera provider profile survives oaf-bg asynchronous SDP rebuilds before CapEx reads it
            for (m in sdpClass.declaredMethods) {
                if (Modifier.isStatic(m.modifiers) || Modifier.isAbstract(m.modifiers)) continue
                val pts = m.parameterTypes
                val isZeroArgList = List::class.java.isAssignableFrom(m.returnType) && pts.isEmpty()
                val isPkgArgList = List::class.java.isAssignableFrom(m.returnType) && pts.size == 1 && pts[0] == String::class.java
                if (isZeroArgList) {
                    module.hook(m).intercept { chain ->
                        if (inRegistration.get() != true) {
                            ensureCameraProfileRegistered(cl, "SdpManager.${m.name}.pre")
                        }
                        chain.proceed()
                    }
                } else if (isPkgArgList) {
                    module.hook(m).intercept { chain ->
                        val ret = chain.proceed() as? List<*>
                        if (inRegistration.get() != true && chain.args.getOrNull(0) == CAMERA_PROVIDER_PACKAGE) {
                            val hasCam = ret?.any { it?.toString()?.contains("camera.helper", ignoreCase = true) == true } == true
                            if (!hasCam && (ret?.size ?: 0) >= 10) {
                                ensureCameraProfileRegistered(cl, "SdpManager.${m.name}.postWipe")
                            }
                        }
                        ret
                    }
                }
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "SDP camera override hook failed: ${t.message}")
        }
    }

    /**
     * Hooks BaseJobAgent connection callbacks & BaseSocket.handleIncomingData / handleConnectionLoss.
     */
    private fun hookOafBaseJobAgentAndSocket(module: XposedModule, cl: ClassLoader) {
        try {
            val agentClass = loadClassOrNull(cl, HOST_AGENT_IMPL)
            if (agentClass != null) {
                for (m in agentClass.methods) {
                    if (m.name == "onServiceConnectionResponse" && !Modifier.isAbstract(m.modifiers)) {
                        module.hook(m).intercept { chain ->
                            val peer = chain.args.getOrNull(0)
                            val result = chain.args.getOrNull(2)
                            if (chain.thisObject != null && peer != null &&
                                peer.toString().contains("cameraassistant", ignoreCase = true)
                            ) {
                                lastCameraAgent = chain.thisObject
                                lastCameraPeer = peer
                                cameraSessionActive = (result == 0)
                                BridgeLog.i(TAG, "Watch cameraassistant connected (res=$result)")
                            }
                            chain.proceed()
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "Host agent hook failed: ${t.message}")
        }

        try {
            val baseSocketClass = loadClassOrNull(cl, "com.heytap.accessory.BaseSocket")
            if (baseSocketClass != null) {
                for (m in baseSocketClass.declaredMethods) {
                    if (m.name == "acceptServiceConnection" &&
                        !Modifier.isAbstract(m.modifiers) &&
                        m.parameterTypes.size >= 2 &&
                        m.parameterTypes[0] == String::class.java
                    ) {
                        module.hook(m).intercept { chain ->
                            val origId = chain.args[0] as? String
                            val peer = chain.args[1]
                            if (peer != null && peer.toString().contains("cameraassistant", ignoreCase = true)) {
                                val camAgentId = resolveCameraAgentId(cl, peer)
                                if (camAgentId != null && camAgentId != origId) {
                                    BridgeLog.diag(TAG, "BaseSocket.acceptServiceConnection($origId -> $camAgentId)")
                                    val newArgs = chain.args.toTypedArray()
                                    newArgs[0] = camAgentId
                                    return@intercept chain.proceed(newArgs)
                                }
                            }
                            chain.proceed()
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "BaseSocket.acceptServiceConnection hook failed: ${t.message}")
        }

        try {
            val baseJobAgentClass = loadClassOrNull(cl, "com.heytap.accessory.BaseJobAgent")
            if (baseJobAgentClass != null) {
                for (m in baseJobAgentClass.declaredMethods) {
                    if (m.name == "getLocalAgentId" && m.parameterTypes.isEmpty() && !Modifier.isAbstract(m.modifiers)) {
                        module.hook(m).intercept { chain ->
                            activeStreamAgentId.get() ?: chain.proceed()
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "BaseJobAgent.getLocalAgentId hook failed: ${t.message}")
        }

        try {
            val baseSocketClass = loadClassOrNull(cl, "com.heytap.accessory.BaseSocket") ?: return

            val handleIncoming = baseSocketClass.getDeclaredMethod(
                "handleIncomingData",
                Int::class.javaPrimitiveType,
                Bundle::class.java
            )
            module.hook(handleIncoming).intercept { chain ->
                val chId = chain.args[0] as? Int ?: -1
                if (chId == WatchAgentProtocol.CHANNEL_CONTROL) {
                    val bundle = chain.args[1] as? Bundle
                    val raw = bundle?.getByteArray("com.heytap.accessory.adapter.extra.READ_BYTES")
                    if (bundle != null && raw != null) {
                        val length = bundle.getInt("com.heytap.accessory.adapter.extra.READ_LENGHT", raw.size)
                        val offset = bundle.getInt("com.heytap.accessory.adapter.extra.READ_OFFSET", 0)
                        if (length > 0 && offset >= 0 && offset + length <= raw.size) {
                            val data = raw.copyOfRange(offset, offset + length)
                            val socketObj = chain.thisObject
                            val ctx = appContext
                            if (socketObj != null && ctx != null) {
                                // 若本次连接更换了 BaseSocket 实例，丢弃旧 session，避免闭包继续向死 socket 写控制包。
                                if (activeCameraSocket != null && activeCameraSocket !== socketObj) {
                                    BridgeLog.diag(TAG, "New camera BaseSocket detected, replacing stale session")
                                    activeSession?.stop(closePhoneCamera = false, releaseOaf = false)
                                    activeSession = null
                                }
                                activeCameraSocket = socketObj
                                val sendMethod = baseSocketClass.getMethod(
                                    "sendUncompressed",
                                    Int::class.javaPrimitiveType,
                                    ByteArray::class.java
                                )
                                val session = activeSession ?: OppoWatchCameraSession(
                                    context = ctx,
                                    hostClassLoader = cl,
                                    sendControlBytes = { outCh, bytes ->
                                        val targetSock = activeCameraSocket ?: socketObj
                                        try {
                                            sendMethod.invoke(targetSock, outCh, bytes)
                                        } catch (t: Throwable) {
                                            BridgeLog.e(TAG, "sendUncompressed failed: ${t.message}")
                                        }
                                    },
                                    openOafStream = { pipeIn: ParcelFileDescriptor.AutoCloseInputStream ->
                                        val agent = lastCameraAgent
                                        val targetSock = activeCameraSocket ?: socketObj
                                        val peer = lastCameraPeer ?: try {
                                            baseSocketClass.getMethod("getConnectedPeerAgent").invoke(targetSock)
                                        } catch (_: Throwable) {
                                            null
                                        }
                                        if (agent != null && peer != null) {
                                            val camAgentId = resolveCameraAgentId(cl, peer)
                                            activeStreamAgentId.set(camAgentId)
                                            try {
                                                activeSession?.invokeOafStreamTransfer(agent, peer, pipeIn)
                                            } finally {
                                                activeStreamAgentId.remove()
                                            }
                                        } else {
                                            BridgeLog.e(TAG, "Cannot start StreamTransfer: agent=$agent peer=$peer")
                                        }
                                    },
                                    cleanupOaf = {
                                        // 调用 OAF 官方清理：BaseJobAgent.cleanup()
                                        // 内部依次 cleanupConnections / cleanupAgent /
                                        // unregisterAgentCallback / unregisterAgent。
                                        // 需通过 activeStreamAgentId 让 getLocalAgentId() 返回相机 agentId，
                                        // 并沿父类链查找 cleanup()（兼容 protected / package-private）。
                                        val agent = lastCameraAgent
                                        val peer = lastCameraPeer
                                        if (agent != null) {
                                            val camAgentId = resolveCameraAgentId(cl, peer)
                                            activeStreamAgentId.set(camAgentId)
                                            val ok = try {
                                                val cleanupMethod = findMethodInHierarchy(agent.javaClass, "cleanup")
                                                    ?: throw NoSuchMethodException("cleanup() not found in ${agent.javaClass.name}")
                                                cleanupMethod.invoke(agent)
                                                true
                                            } catch (t: Throwable) {
                                                BridgeLog.e(TAG, "BaseJobAgent.cleanup failed: ${t.message}", t)
                                                false
                                            } finally {
                                                activeStreamAgentId.remove()
                                            }
                                            BridgeLog.i(TAG, "OAF cleanup invoked (ok=$ok, agentId=$camAgentId) for camera session")
                                        } else {
                                            BridgeLog.diag(TAG, "OAF cleanup skipped: lastCameraAgent is null")
                                        }
                                        lastCameraAgent = null
                                        lastCameraPeer = null
                                        cameraSessionActive = false
                                        activeCameraSocket = null
                                        activeSession = null
                                    }
                                ).also { activeSession = it }
                                session.onWatchControlPacket(chId, data)
                                return@intercept null
                            }
                        }
                    }
                }
                chain.proceed()
            }

            val handleLoss = baseSocketClass.getDeclaredMethod(
                "handleConnectionLoss",
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            module.hook(handleLoss).intercept { chain ->
                val res = chain.proceed()
                if (chain.thisObject != null && chain.thisObject === activeCameraSocket) {
                    BridgeLog.i(TAG, "Camera BaseSocket disconnected, stopping session")
                    cameraSessionActive = false
                    activeCameraSocket = null
                    activeSession?.stop(closePhoneCamera = true, releaseOaf = true)
                    activeSession = null
                }
                res
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "OAF BaseSocket hook failed: ${t.message}", t)
        }
    }

    private fun findMethodInHierarchy(startCls: Class<*>, name: String, vararg paramTypes: Class<*>): Method? {
        var c: Class<*>? = startCls
        while (c != null && c != Any::class.java) {
            val cur = c
            val m = runCatching {
                cur.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true }
            }.getOrNull()
            if (m != null) return m
            c = cur.superclass
        }
        return null
    }
}
