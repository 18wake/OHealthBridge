package dev.ohealth.bridge.ui;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

import dev.ohealth.bridge.Xp;

/** 供相机进程读取已保存的相机功能开关。 */
public final class CameraSettings {
    public static final String PREFS = "applied_camera_settings";
    public static final Uri URI = Uri.parse("content://dev.ohealth.bridge.camera.settings");

    private CameraSettings() {}

    public static boolean isEnabled(Context context) {
        return Boolean.TRUE.equals(read(context, "enabled"));
    }

    public static boolean isFluidEnabled(Context context) {
        return Boolean.TRUE.equals(read(context, "fluid_enabled"));
    }

    /** 读取失败或字段缺失时返回 null，调用方可据此提示配置未生效。 */
    public static Boolean read(Context context, String key) {
        try {
            Bundle result = context.getContentResolver().call(URI, "get", null, null);
            return result != null && result.containsKey(key) ? result.getBoolean(key, false) : null;
        } catch (RuntimeException e) {
            Xp.log("OHealthBridge", "camera setting read failed", e);
            return null;
        }
    }
}
