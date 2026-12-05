package com.mioppo.watchcam

import com.mioppo.watchcam.hooks.OppoHealthHook
import com.mioppo.watchcam.hooks.XiaomiCameraHook
import io.github.libxposed.api.XposedModule
import java.io.File

/** Entry shared with OHealthBridge; upstream implementation: MiCamOppoWatchBridge. */
object CameraEntry {
    @JvmStatic
    fun install(module: XposedModule, packageName: String, classLoader: ClassLoader, processName: String) {
        install(module, packageName, classLoader, processName, null, null)
    }

    /**
     * @param apkPath   宿主应用的 APK 路径，供 DexKit 扫描 OAF 混淆类；为空时回退到内置默认类名。
     * @param cacheDir  宿主应用可写的缓存目录，用于缓存 DexKit 解析结果。
     */
    @JvmStatic
    fun install(
        module: XposedModule,
        packageName: String,
        classLoader: ClassLoader,
        processName: String,
        apkPath: String?,
        cacheDir: File?
    ) {
        BridgeLog.module = module
        when (packageName) {
            "com.android.camera" -> XiaomiCameraHook.init(module, classLoader, processName)
            "com.heytap.health" -> OppoHealthHook.init(
                module,
                classLoader,
                processName,
                apkPath,
                cacheDir,
                moduleNativeLibDir(module)
            )
        }
    }

    /** DexKit 的 .so 位于模块 APK 内，目标进程的库搜索路径里没有它，必须按绝对路径加载。 */
    private fun moduleNativeLibDir(module: XposedModule): String? {
        return try {
            module.moduleApplicationInfo?.nativeLibraryDir
        } catch (_: Throwable) {
            null
        }
    }
}
