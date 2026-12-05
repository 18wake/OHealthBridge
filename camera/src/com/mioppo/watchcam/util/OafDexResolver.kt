package com.mioppo.watchcam.util

import android.content.Context
import android.os.Build
import com.mioppo.watchcam.BridgeLog
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties
import java.util.zip.ZipFile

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
    /** Bump whenever the matcher strings or the cached field set change. */
    private const val CACHE_SCHEMA = 2
    private const val MODULE_PKG = "dev.ohealth.bridge"

    private const val DEFAULT_ENDPOINT_INFO = "com.heytap.accessory.sdp.endpoint.d"
    private const val DEFAULT_SDP_MANAGER = "com.heytap.accessory.sdp.service.b"
    private const val DEFAULT_CAPEX_PROTO = "com.heytap.accessory.sdp.service.protocol.d"
    private const val DEFAULT_CAPEX_FULL_PARAMS = "com.heytap.accessory.sdp.service.protocol.b"
    private const val DEFAULT_CAPEX_UPDATE_PARAMS = "com.heytap.accessory.sdp.service.protocol.c"

    @Volatile
    private var nativeLoaded: Boolean = false

    private fun ensureNativeLoaded(cacheDir: File?): Boolean {
        if (nativeLoaded) return true
        try {
            System.loadLibrary("dexkit")
            nativeLoaded = true
            BridgeLog.i(TAG, "Loaded libdexkit.so via System.loadLibrary")
            return true
        } catch (t: Throwable) {
            BridgeLog.d(TAG, "System.loadLibrary(libdexkit) failed: ${t.message}")
        }
        // The target process' linker search path never contains the module's own lib dir,
        // so load the library by absolute path from the module's extracted native libs.
        moduleNativeLib()?.let { lib ->
            try {
                System.load(lib.absolutePath)
                nativeLoaded = true
                BridgeLog.i(TAG, "Loaded libdexkit.so from module native dir ${lib.absolutePath}")
                return true
            } catch (t: Throwable) {
                BridgeLog.d(TAG, "System.load(${lib.absolutePath}) failed: ${t.message}")
            }
        }
        // aapt packages lib/*/*.so deflated, and some installers skip extraction; pull it
        // out of the module APK into the cache dir and load it from there.
        val extracted = extractBundledLib(cacheDir) ?: return false
        return try {
            System.load(extracted.absolutePath)
            nativeLoaded = true
            BridgeLog.i(TAG, "Loaded libdexkit.so from ${extracted.absolutePath}")
            true
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "Failed to load libdexkit.so from APK: ${t.message}")
            false
        }
    }

    /**
     * Module ApplicationInfo as handed to every hooked process by the framework (API 100+).
     * Unlike PackageManager lookups from a foreign process this is not subject to package
     * visibility, so sourceDir / nativeLibraryDir are always usable.
     */
    private fun moduleInfo(): android.content.pm.ApplicationInfo? {
        try {
            val m = BridgeLog.module ?: return null
            return m.moduleApplicationInfo
        } catch (t: Throwable) {
            BridgeLog.d(TAG, "getModuleApplicationInfo failed: ${t.message}")
            return null
        }
    }

    private fun moduleNativeLib(): File? {
        val dir = try {
            moduleInfo()?.nativeLibraryDir
        } catch (t: Throwable) {
            null
        }
        if (dir.isNullOrEmpty()) return null
        val f = File(dir, "libdexkit.so")
        return if (f.isFile && f.length() > 0L) f else null
    }

    private fun extractBundledLib(cacheDir: File?): File? {
        if (cacheDir == null) {
            BridgeLog.e(TAG, "No cache dir available to extract libdexkit.so")
            return null
        }
        val apkPath = moduleApkPath()
        if (apkPath == null) {
            BridgeLog.e(TAG, "Cannot locate module APK to extract libdexkit.so")
            return null
        }
        val abis = ArrayList<String>()
        Build.SUPPORTED_ABIS?.forEach { abis.add(it) }
        if (abis.isEmpty()) abis.add("arm64-v8a")
        val outFile = File(cacheDir, "libdexkit.so")
        outFile.delete()
        for (abi in abis) {
            val entryName = "lib/$abi/libdexkit.so"
            try {
                var wrote = false
                ZipFile(apkPath).use { zip ->
                    val entry = zip.getEntry(entryName)
                    if (entry != null) {
                        zip.getInputStream(entry).use { input ->
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { output -> input.copyTo(output) }
                        }
                        wrote = true
                    }
                }
                if (wrote && outFile.length() > 0L) return outFile
            } catch (t: Throwable) {
                BridgeLog.d(TAG, "extract $entryName failed: ${t.message}")
            }
        }
        return null
    }

    private fun moduleApkPath(): String? {
        // Primary: the framework tells us where the module APK lives.
        val fromFramework = try {
            moduleInfo()?.sourceDir
        } catch (t: Throwable) {
            null
        }
        if (!fromFramework.isNullOrEmpty()) return fromFramework
        // Fallback for old frameworks: the module classes are loaded straight out of the
        // module APK, so the class loader of any module class reveals that APK's path.
        try {
            val cl = OafDexResolver::class.java.classLoader
            if (cl is dalvik.system.BaseDexClassLoader) {
                val plField = dalvik.system.BaseDexClassLoader::class.java.getDeclaredField("pathList")
                plField.isAccessible = true
                val pathList = plField.get(cl)
                if (pathList != null) {
                    val elField = pathList.javaClass.getDeclaredField("dexElements")
                    elField.isAccessible = true
                    val elements = elField.get(pathList) as? Array<*>
                    if (elements != null) {
                        for (element in elements) {
                            if (element == null) continue
                            val path = readDexElementPath(element)
                            if (!path.isNullOrEmpty() && path.endsWith(".apk")) return path
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            BridgeLog.d(TAG, "moduleApkPath via class loader failed: ${t.message}")
        }
        // Last resort: PackageManager from the current Application, if any.
        try {
            val at = Class.forName("android.app.ActivityThread")
            val context = at.getMethod("currentApplication").invoke(null) as? Context
                ?: return null
            return context.packageManager
                .getApplicationInfo(MODULE_PKG, 0)
                .sourceDir
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "Cannot locate module APK to extract libdexkit.so")
            return null
        }
    }

    private fun readDexElementPath(element: Any): String? {
        for (fieldName in arrayOf("path", "file")) {
            try {
                val f = element.javaClass.getDeclaredField(fieldName)
                f.isAccessible = true
                val v = f.get(element)
                if (v is File) return v.absolutePath
                if (v is String && v.isNotEmpty()) return v
            } catch (_: Throwable) {
            }
        }
        try {
            val f = element.javaClass.getDeclaredField("dexFile")
            f.isAccessible = true
            val v = f.get(element) ?: return null
            val name = v.javaClass.getMethod("getName").invoke(v) as? String
            if (!name.isNullOrEmpty()) return name
        } catch (_: Throwable) {
        }
        return null
    }

    fun resolve(apkPath: String?, cacheDir: File?): OafResolvedTargets {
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
        val fingerprint =
            "${apkFile.absolutePath}|${apkFile.lastModified()}|${apkFile.length()}|$CACHE_SCHEMA"
        val cacheFile = cacheDir?.let { File(it, CACHE_FILE_NAME) }

        if (cacheFile != null && cacheFile.isFile) {
            loadFromCache(cacheFile, fingerprint)?.let { return it }
        }

        if (!ensureNativeLoaded(cacheDir)) return fallback

        val startMs = System.currentTimeMillis()
        return try {
            DexKitBridge.create(apkPath).use { bridge ->
                val endpointInfoFound = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("EndpointInfoParams{mApduSize=", "', mVendorId='", "', mProductId='")
                    }
                }.singleOrNull()?.name

                val sdpManagerFound = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings(
                            "ServiceDiscoveryMessageParams, localRecords: ",
                            "[Capex] Received empty profileId list!"
                        )
                    }
                }.singleOrNull()?.name

                val capexProtoFound = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("Error while Parsing Capability Discovery Message params!")
                    }
                }.singleOrNull()?.name

                val capexFullParamsFound = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("ServiceDiscoveryMessageParams{mAleRecords=", ", mNoOfRecords=")
                    }
                }.singleOrNull()?.name

                val capexUpdateParamsFound = bridge.findClass {
                    searchPackages("com.heytap.accessory")
                    matcher {
                        usingStrings("ServiceDiscoveryUpdateParams{mAleRecords=", ", mNoOfRecords=")
                    }
                }.singleOrNull()?.name

                val endpointInfo = endpointInfoFound ?: DEFAULT_ENDPOINT_INFO
                val sdpManager = sdpManagerFound ?: DEFAULT_SDP_MANAGER
                val capexProto = capexProtoFound ?: DEFAULT_CAPEX_PROTO
                val capexFullParams = capexFullParamsFound ?: DEFAULT_CAPEX_FULL_PARAMS
                val capexUpdateParams = capexUpdateParamsFound ?: DEFAULT_CAPEX_UPDATE_PARAMS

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
                // Track which matchers genuinely returned a class. A successful match may
                // legitimately carry the very name we keep as the default (the defaults were
                // taken from a version where the obfuscation was exactly that), so comparing
                // the resolved name against the default would report a hit as a miss.
                val unmatched = listOf(
                    "endpoint" to endpointInfoFound,
                    "sdp" to sdpManagerFound,
                    "proto" to capexProtoFound,
                    "full" to capexFullParamsFound,
                    "update" to capexUpdateParamsFound
                ).filter { it.second == null }.map { it.first }
                if (unmatched.isNotEmpty()) {
                    BridgeLog.i(
                        TAG,
                        "DexKit matched ${5 - unmatched.size}/5 OAF targets, not caching " +
                            "(unmatched=${unmatched.joinToString(",")}, defaults kept in memory)"
                    )
                } else if (cacheFile != null) {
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
            val cached = props.getProperty("fingerprint")
            if (cached != expectedFingerprint) {
                BridgeLog.i(TAG, "DexKit cache stale ($cached != $expectedFingerprint), rescanning")
                return null
            }
            val keys = arrayOf(
                "endpointInfoClass", "sdpManagerClass", "capexProtoClass",
                "capexFullParamsClass", "capexUpdateParamsClass"
            )
            for (key in keys) {
                if (props.getProperty(key).isNullOrEmpty()) {
                    BridgeLog.i(TAG, "DexKit cache incomplete (missing $key), rescanning")
                    return null
                }
            }
            OafResolvedTargets(
                endpointInfoClass = props.getProperty("endpointInfoClass"),
                sdpManagerClass = props.getProperty("sdpManagerClass"),
                capexProtoClass = props.getProperty("capexProtoClass"),
                capexFullParamsClass = props.getProperty("capexFullParamsClass"),
                capexUpdateParamsClass = props.getProperty("capexUpdateParamsClass"),
                fromCache = true
            )
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "DexKit cache read failed (${cacheFile.absolutePath}): ${t.message}")
            null
        }
    }

    private fun saveToCache(cacheFile: File, fingerprint: String, targets: OafResolvedTargets) {
        // Write to a per-pid temp file first so a crash mid-write cannot leave a torn
        // properties file behind; renaming is atomic on the same filesystem.
        val tmp = File(cacheFile.parentFile, cacheFile.name + "." + android.os.Process.myPid() + ".tmp")
        try {
            cacheFile.parentFile?.mkdirs()
            val props = Properties().apply {
                setProperty("fingerprint", fingerprint)
                setProperty("endpointInfoClass", targets.endpointInfoClass)
                setProperty("sdpManagerClass", targets.sdpManagerClass)
                setProperty("capexProtoClass", targets.capexProtoClass)
                setProperty("capexFullParamsClass", targets.capexFullParamsClass)
                setProperty("capexUpdateParamsClass", targets.capexUpdateParamsClass)
            }
            FileOutputStream(tmp).use { props.store(it, "MiOppoWatchBridge OAF DexKit cache") }
            if (tmp.renameTo(cacheFile)) {
                BridgeLog.i(TAG, "DexKit cache saved: ${cacheFile.absolutePath}")
            } else {
                BridgeLog.e(TAG, "DexKit cache rename failed, writing in place: ${cacheFile.absolutePath}")
                tmp.copyTo(cacheFile, overwrite = true)
            }
        } catch (t: Throwable) {
            BridgeLog.e(TAG, "DexKit cache write failed (${cacheFile.absolutePath}): ${t.message}")
        } finally {
            tmp.delete()
        }
    }
}
