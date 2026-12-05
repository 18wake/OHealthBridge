package com.mioppo.watchcam

import com.mioppo.watchcam.hooks.OppoHealthHook
import com.mioppo.watchcam.hooks.XiaomiCameraHook
import io.github.libxposed.api.XposedModule
import java.io.File

/** Entry shared with OHealthBridge; upstream implementation: MiCamOppoWatchBridge. */
object CameraEntry {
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
            "com.heytap.health" ->
                OppoHealthHook.init(module, classLoader, processName, apkPath, cacheDir)
        }
    }
}
