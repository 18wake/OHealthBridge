package com.mioppo.watchcam.util

import com.mioppo.watchcam.BridgeLog
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

data class OafResolvedTargets(
    val endpointInfoClass: String,
    val sdpManagerClass: String,
    val capexProtoClass: String,
    val capexFullParamsClass: String,
    val capexUpdateParamsClass: String,
    val fromCache: Boolean = false
)

/**
 * Uses DexKit to dynamically locate obfuscated OAF classes inside OPPO Health (com.heytap.health)
 * so the module survives OPPO Health app updates without hardcoded R8 names.
 * Results are cached on disk keyed by APK path, mtime, and size so DexKit only runs once per update.
 */
object OafDexResolver {

    private const val TAG = "MiOppoBridge-DexKit"
    private const val CACHE_FILE_NAME = "mioppo_oaf_dexkit_v1.properties"

    private const val DEFAULT_ENDPOINT_INFO = "com.heytap.accessory.sdp.endpoint.d"
    private const val DEFAULT_SDP_MANAGER = "com.heytap.accessory.sdp.service.b"
    private const val DEFAULT_CAPEX_PROTO = "com.heytap.accessory.sdp.service.protocol.d"
    private const val DEFAULT_CAPEX_FULL_PARAMS = "com.heytap.accessory.sdp.service.protocol.b"
    private const val DEFAULT_CAPEX_UPDATE_PARAMS = "com.heytap.accessory.sdp.service.protocol.c"

    @Volatile
    private var nativeLoaded: Boolean = false

    /**
     * 目标进程的 java.library.path 里没有模块自己的 lib 目录，直接 loadLibrary("dexkit") 会失败。
     * 因此优先用模块 APK 内的绝对路径加载，再退回 loadLibrary。
     */
    private fun ensureNativeLoaded(nativeLibDir: String?): Boolean {
        if (nativeLoaded) return true
        if (!nativeLibDir.isNullOrEmpty()) {
            try {
                System.load(File(nativeLibDir, "libdexkit.so").absolutePath)
                nativeLoaded = true
                return true
            } catch (t: Throwable) {
                BridgeLog.i(TAG, "Direct libdexkit.so load failed (${t.message}), trying loadLibrary")
            }
        }
        return try {
            System.loadLibrary("dexkit")
            nativeLoaded = true
            true
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "Failed to load libdexkit.so: ${t.message}")
            false
        }
    }

    fun resolve(apkPath: String?, cacheDir: File?, nativeLibDir: String? = null): OafResolvedTargets {
        val fallback = OafResolvedTargets(
            endpointInfoClass = DEFAULT_ENDPOINT_INFO,
            sdpManagerClass = DEFAULT_SDP_MANAGER,
            capexProtoClass = DEFAULT_CAPEX_PROTO,
            capexFullParamsClass = DEFAULT_CAPEX_FULL_PARAMS,
            capexUpdateParamsClass = DEFAULT_CAPEX_UPDATE_PARAMS,
            fromCache = false
        )
        if (apkPath.isNullOrEmpty()) return fallback

        val apkFile = File(apkPath)
        val fingerprint = "${apkFile.absolutePath}|${apkFile.lastModified()}|${apkFile.length()}"
        val cacheFile = cacheDir?.let { File(it, CACHE_FILE_NAME) }

        if (cacheFile != null && cacheFile.isFile) {
            loadFromCache(cacheFile, fingerprint)?.let { return it }
        }

        if (!ensureNativeLoaded(nativeLibDir)) return fallback

        val startMs = System.currentTimeMillis()
        return try {
            DexKitBridge.create(apkPath).use { bridge ->
                val endpointInfo = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("EndpointInfoParams{mApduSize=", "', mVendorId='", "', mProductId='")
                    }
                }.singleOrNull()?.name ?: DEFAULT_ENDPOINT_INFO

                val sdpManager = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings(
                            "ServiceDiscoveryMessageParams, localRecords: ",
                            "[Capex] Received empty profileId list!"
                        )
                    }
                }.singleOrNull()?.name ?: DEFAULT_SDP_MANAGER

                val capexProto = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("Error while Parsing Capability Discovery Message params!")
                    }
                }.singleOrNull()?.name ?: DEFAULT_CAPEX_PROTO

                val capexFullParams = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("ServiceDiscoveryMessageParams{mAleRecords=", ", mNoOfRecords=")
                    }
                }.singleOrNull()?.name ?: DEFAULT_CAPEX_FULL_PARAMS

                val capexUpdateParams = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("ServiceDiscoveryUpdateParams{mAleRecords=", ", mNoOfRecords=")
                    }
                }.singleOrNull()?.name ?: DEFAULT_CAPEX_UPDATE_PARAMS

                val resolved = OafResolvedTargets(
                    endpointInfoClass = endpointInfo,
                    sdpManagerClass = sdpManager,
                    capexProtoClass = capexProto,
                    capexFullParamsClass = capexFullParams,
                    capexUpdateParamsClass = capexUpdateParams,
                    fromCache = false
                )
                val costMs = System.currentTimeMillis() - startMs
                BridgeLog.i(
                    TAG,
                    "DexKit resolved OAF targets in ${costMs}ms: " +
                        "endpoint=$endpointInfo, sdp=$sdpManager, proto=$capexProto, " +
                        "full=$capexFullParams, update=$capexUpdateParams"
                )
                if (cacheFile != null) {
                    saveToCache(cacheFile, fingerprint, resolved)
                }
                resolved
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "DexKit scan failed, using defaults: ${t.message}")
            fallback
        }
    }

    private fun loadFromCache(cacheFile: File, expectedFingerprint: String): OafResolvedTargets? {
        return try {
            val props = Properties()
            FileInputStream(cacheFile).use { props.load(it) }
            if (props.getProperty("fingerprint") != expectedFingerprint) return null
            val endpointInfo = props.getProperty("endpointInfoClass") ?: return null
            val sdpManager = props.getProperty("sdpManagerClass") ?: return null
            val capexProto = props.getProperty("capexProtoClass") ?: return null
            val capexFull = props.getProperty("capexFullParamsClass") ?: return null
            val capexUpdate = props.getProperty("capexUpdateParamsClass") ?: return null
            OafResolvedTargets(
                endpointInfoClass = endpointInfo,
                sdpManagerClass = sdpManager,
                capexProtoClass = capexProto,
                capexFullParamsClass = capexFull,
                capexUpdateParamsClass = capexUpdate,
                fromCache = true
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun saveToCache(cacheFile: File, fingerprint: String, targets: OafResolvedTargets) {
        val parent = cacheFile.parentFile
        val tmpFile = File(parent, "${cacheFile.name}.${android.os.Process.myPid()}.tmp")
        try {
            parent?.mkdirs()
            val props = Properties().apply {
                setProperty("fingerprint", fingerprint)
                setProperty("endpointInfoClass", targets.endpointInfoClass)
                setProperty("sdpManagerClass", targets.sdpManagerClass)
                setProperty("capexProtoClass", targets.capexProtoClass)
                setProperty("capexFullParamsClass", targets.capexFullParamsClass)
                setProperty("capexUpdateParamsClass", targets.capexUpdateParamsClass)
            }
            FileOutputStream(tmpFile).use { props.store(it, "MiOppoWatchBridge OAF DexKit cache") }
            if (!tmpFile.renameTo(cacheFile)) {
                if (cacheFile.exists() && cacheFile.delete()) {
                    tmpFile.renameTo(cacheFile)
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
        }
    }
}
