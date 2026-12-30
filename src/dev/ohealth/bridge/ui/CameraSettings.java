package dev.ohealth.bridge.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 供相机进程读取已保存的相机功能开关。
 *
 * 取值优先级：
 *   1. Xposed 框架的远端 SharedPreferences（getRemotePreferences，hooked 进程内只读）；
 *   2. 仅当远端机制整体不可用时，才回退到旧的 ContentProvider；
 *   3. 都拿不到就按“启用”处理（fail-open）。
 *
 * 两个容易踩的点：
 *
 * - “远端可用但该键不存在” 与 “远端完全不可用” 必须区分。前者表示用户从未保存过设置，
 *   此时直接取默认值即可；如果继续去问 ContentProvider，就会在相机进程里反复刷
 *   `Unknown authority`（目标进程因包可见性限制看不到模块的 Provider）。
 *
 * - 读取失败绝不能当成 false。早期实现用 Boolean.TRUE.equals(...)，读不到即视为关闭，
 *   导致相机 hook 完全不安装、拍照助手整体失效。相机默认开启，读不到就应放行。
 */
public final class CameraSettings {
    public static final String PREFS = "applied_camera_settings";
    public static final Uri URI = Uri.parse("content://dev.ohealth.bridge.camera.settings");

    /** 与模块 UI 侧写入时使用的远端分组名保持一致。 */
    public static final String REMOTE_GROUP = "ohealth_settings";

    private static volatile XposedModule sModule;

    /** 每个 key 的 Provider 失败只记一次，避免每次启动都刷同一行。 */
    private static final Set<String> sProviderFailureLogged =
            Collections.synchronizedSet(new HashSet<String>());

    /** 远端机制不可用的原因只记一次，便于一次定位是缺能力还是缺 service。 */
    private static volatile boolean sRemoteUnavailableLogged;

    private CameraSettings() {}

    /** 由 HookEntry 在模块加载后注入，用于访问远端 SharedPreferences。 */
    public static void attach(XposedModule module) {
        if (module != null) {
            sModule = module;
        }
    }

    public static boolean isEnabled(XposedModule module, Context context) {
        attach(module);
        Boolean value = read(context, "enabled");
        // fail-open：未知即启用
        return value == null || value;
    }

    public static boolean isEnabled(Context context) {
        Boolean value = read(context, "enabled");
        return value == null || value;
    }

    public static boolean isFluidEnabled(XposedModule module, Context context) {
        attach(module);
        Boolean value = read(context, "fluid_enabled");
        return value == null || value;
    }

    public static boolean isFluidEnabled(Context context) {
        Boolean value = read(context, "fluid_enabled");
        return value == null || value;
    }

    /** 原生 Seedling 实验模式；旧版配置没有此键时默认关闭。 */
    public static boolean isNativeSeedlingEnabled(XposedModule module, Context context) {
        attach(module);
        Boolean value = read(context, "native_seedling_enabled");
        return value != null && value;
    }

    /** 非小米系统（MiUMS Feed Protocol v1 外部提供端）；默认关闭（fail-closed）。 */
    public static boolean isNonXiaomiOsEnabled(XposedModule module, Context context) {
        attach(module);
        Boolean value = read(context, "non_xiaomi_os_enabled");
        return value != null && value;
    }

    public static boolean isNonXiaomiOsEnabled(Context context) {
        Boolean value = read(context, "non_xiaomi_os_enabled");
        return value != null && value;
    }

    public static boolean isAudioBridgeEnabled(XposedModule module, Context context) {
        attach(module);
        Boolean value = read(context, "audio_bridge_enabled");
        return value == null || value;
    }

    public static boolean isAudioBridgeEnabled(Context context) {
        Boolean value = read(context, "audio_bridge_enabled");
        return value == null || value;
    }

    public static boolean isAudioPreferPhoneEnabled(XposedModule module, Context context) {
        if (!isAudioBridgeEnabled(module, context)) {
            return false;
        }
        Boolean value = read(context, "audio_prefer_phone_enabled");
        return value == null || value;
    }

    public static boolean isAudioPreferPhoneEnabled(Context context) {
        if (!isAudioBridgeEnabled(context)) {
            return false;
        }
        Boolean value = read(context, "audio_prefer_phone_enabled");
        return value == null || value;
    }

    public static boolean isWatchCardEnabled(XposedModule module, Context context) {
        attach(module);
        Boolean value = read(context, "watch_card_enabled");
        return value == null || value;
    }

    public static boolean isWatchCardEnabled(Context context) {
        Boolean value = read(context, "watch_card_enabled");
        return value == null || value;
    }

    /**
     * 读取远端 SharedPreferences 中按应用切换兼容卡的 CSV 字符串。
     * 仅在远端不可用或键尚未写入时返回 {@code null}，由调用方回退到 {@code Config.get()}。
     */
    public static String readFluidCompatApps(Context context) {
        XposedModule module = sModule;
        if (module == null) {
            return null;
        }
        try {
            long caps = module.getFrameworkProperties();
            if ((caps & XposedInterface.PROP_CAP_REMOTE) == 0) {
                return null;
            }
            SharedPreferences prefs = module.getRemotePreferences(REMOTE_GROUP);
            if (prefs == null || !prefs.contains("fluid_compat_apps")) {
                return null;
            }
            return prefs.getString("fluid_compat_apps", "");
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 读取失败或字段缺失时返回 null，调用方可据此决定回退策略。 */
    public static Boolean read(Context context, String key) {
        RemoteProbe probe = probeRemote(key);
        if (probe.value != null) {
            return probe.value;
        }
        // 远端本身可用，只是还没人写过这个键：说明用户没改过设置，直接用默认值。
        // 此时若再去问 Provider，只会在相机进程里稳定失败并刷日志。
        if (probe.available) {
            return null;
        }
        return readProvider(context, key);
    }

    /** 远端读取结果：available 表示远端机制是否可用，value 为 null 表示该键未设置。 */
    private static final class RemoteProbe {
        final boolean available;
        final Boolean value;

        RemoteProbe(boolean available, Boolean value) {
            this.available = available;
            this.value = value;
        }
    }

    private static RemoteProbe probeRemote(String key) {
        XposedModule module = sModule;
        if (module == null) {
            logRemoteUnavailable("module instance not attached");
            return new RemoteProbe(false, null);
        }
        try {
            long caps = module.getFrameworkProperties();
            if ((caps & XposedInterface.PROP_CAP_REMOTE) == 0) {
                // 该框架未实现远端存储（PROP_CAP_REMOTE 未置位）
                logRemoteUnavailable("framework lacks PROP_CAP_REMOTE (caps=0x"
                        + Long.toHexString(caps) + ")");
                return new RemoteProbe(false, null);
            }
            SharedPreferences prefs = module.getRemotePreferences(REMOTE_GROUP);
            if (prefs == null) {
                logRemoteUnavailable("getRemotePreferences returned null");
                return new RemoteProbe(false, null);
            }
            // 键不存在时 getBoolean 会返回默认值，必须先 contains 才能区分“未配置”和“已关闭”。
            if (!prefs.contains(key)) {
                return new RemoteProbe(true, null);
            }
            return new RemoteProbe(true, prefs.getBoolean(key, true));
        } catch (UnsupportedOperationException e) {
            // 嵌入式框架不支持远端存储
            logRemoteUnavailable("embedded framework: " + e);
            return new RemoteProbe(false, null);
        } catch (Throwable t) {
            logRemoteUnavailable(String.valueOf(t));
            return new RemoteProbe(false, null);
        }
    }

    private static void logRemoteUnavailable(String reason) {
        if (sRemoteUnavailableLogged) {
            return;
        }
        sRemoteUnavailableLogged = true;
        Xp.log("OHealthBridge", "remote preferences unavailable: " + reason
                + " (falls back to default/legacy provider)");
    }

    private static Boolean readProvider(Context context, String key) {
        if (context == null) {
            return null;
        }
        try {
            Bundle result = context.getContentResolver().call(URI, "get", null, null);
            if (result == null || !result.containsKey(key)) {
                return null;
            }
            return result.getBoolean(key, true);
        } catch (Throwable e) {
            // 目标进程通常因包可见性限制看不到模块的 Provider，会抛
            // IllegalArgumentException: Unknown authority ...
            // 属预期回退路径，每个 key 只记一次，不要刷错误栈。
            if (sProviderFailureLogged.add(key)) {
                Xp.log("OHealthBridge", "legacy camera setting provider unavailable (" + key
                        + "): " + e);
            }
            return null;
        }
    }
}
