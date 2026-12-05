package dev.ohealth.bridge.ui;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;

import dev.ohealth.bridge.Xp;

/**
 * 供相机/地图进程读取已保存的功能开关。
 *
 * Android 11+ 的包可见性会拦掉旧的 ContentProvider 通道
 * (Unknown authority)，这里改用 libxposed API 102 官方推荐的
 * remote preferences：由框架托管，任意作用域进程都能只读访问。
 * 框架不支持 remote 能力时，退回"模块 UI 用 root 写目标 App 私有 prefs、
 * hook 侧同 uid 直读"的旧思路（与 {@link dev.ohealth.bridge.Config} 一致）。
 */
public final class CameraSettings {
    /** 模块 App 本地的镜像配置(供界面回显与 remote 同步)。 */
    public static final String PREFS = "applied_camera_settings";
    /** 写入目标 App 私有目录的配置文件名(不含 .xml)。 */
    public static final String CFG_NAME = "ohealth_camera_cfg";
    /** libxposed remote preferences 分组名。 */
    public static final String REMOTE_GROUP = "camera_settings";

    private CameraSettings() {}

    public static boolean isEnabled(Context context, String pkg) {
        Boolean v = read(context, pkg, "enabled");
        return v == null || v;
    }

    public static boolean isFluidEnabled(Context context, String pkg) {
        Boolean v = read(context, pkg, "fluid_enabled");
        return v == null || v;
    }

    /**
     * @return 读到的值；两条通道都不可用时返回 null（调用方按默认启用处理）。
     */
    public static Boolean read(Context context, String pkg, String key) {
        Boolean remote = readFromRemote(key);
        if (remote != null) {
            return remote;
        }
        return readFromFile(cfgFile(pkg), key);
    }

    /** 框架托管的 remote preferences（框架不支持时返回 null）。 */
    public static Boolean readFromRemote(String key) {
        SharedPreferences prefs = Xp.remotePrefs(REMOTE_GROUP);
        if (prefs == null) {
            return null;
        }
        try {
            return prefs.contains(key) ? prefs.getBoolean(key, true) : null;
        } catch (Throwable t) {
            Xp.log("OHealthBridge", "camera setting read failed (remote)", t);
            return null;
        }
    }

    public static File cfgFile(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        return new File("/data/data/" + pkg + "/shared_prefs/" + CFG_NAME + ".xml");
    }

    /** 目标 App 私有 prefs 直读(需 root 写入并 chown 到该 uid)。 */
    public static Boolean readFromFile(File file, String key) {
        if (file == null || !file.canRead()) {
            return null;
        }
        try {
            StringBuilder sb = new StringBuilder();
            BufferedReader r = new BufferedReader(new FileReader(file));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            } finally {
                r.close();
            }
            return parseBool(sb.toString(), key);
        } catch (Throwable t) {
            Xp.log("OHealthBridge", "camera setting read failed (file)", t);
            return null;
        }
    }

    /** SharedPreferences XML: boolean 用 value=".."。 */
    public static Boolean parseBool(String xml, String key) {
        String v = attrValue(xml, key);
        return v == null ? null : "true".equalsIgnoreCase(v);
    }

    private static String attrValue(String xml, String name) {
        int i = xml.indexOf("name=\"" + name + "\"");
        if (i < 0) {
            return null;
        }
        int v = xml.indexOf("value=\"", i);
        if (v < 0) {
            return null;
        }
        int s = v + 7;
        int e = xml.indexOf('"', s);
        return e > s ? xml.substring(s, e) : null;
    }

    /** 目标 App 私有配置文件内容。 */
    public static String xml(boolean enabled, boolean fluidEnabled) {
        return "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"
                + "<map>\n"
                + "    <boolean name=\"enabled\" value=\"" + enabled + "\" />\n"
                + "    <boolean name=\"fluid_enabled\" value=\"" + fluidEnabled + "\" />\n"
                + "</map>\n";
    }

    /* ---------------- 写入侧（只在模块 App 进程调用） ---------------- */

    /**
     * 通过 libxposed framework service 写 remote preferences。
     * @return true = 已交给框架；false = 框架 service 不可用（需走 root 文件兜底）
     */
    public static boolean writeRemote(boolean enabled, boolean fluidEnabled) {
        io.github.libxposed.service.XposedService service = dev.ohealth.bridge.App.service();
        if (service == null) {
            return false;
        }
        try {
            return service.getRemotePreferences(REMOTE_GROUP).edit()
                    .putBoolean("enabled", enabled)
                    .putBoolean("fluid_enabled", fluidEnabled)
                    .commit();
        } catch (Throwable t) {
            Xp.log("OHealthBridge", "remote preferences write failed", t);
            return false;
        }
    }

    /** hook 侧读取用到的目标包名。 */
    public static final String[] TARGET_PKGS = {
            "com.android.camera", "com.autonavi.minimap", "com.baidu.BaiduMap"
    };

    /**
     * 兜底通道：root 把配置写进各目标 App 私有目录，chown 到该 App uid 后由同 uid 直读。
     * @return 失败说明；null = 全部写入成功或目标未安装
     */
    public static String writeTargetFiles(boolean enabled, boolean fluidEnabled) {
        String content = xml(enabled, fluidEnabled);
        StringBuilder errors = new StringBuilder();
        for (String pkg : TARGET_PKGS) {
            String dir = "/data/data/" + pkg;
            String target = dir + "/shared_prefs/" + CFG_NAME + ".xml";
            String script = "set -e\n"
                    + "[ -d '" + dir + "' ] || exit 0\n"
                    + "mkdir -p '" + dir + "/shared_prefs'\n"
                    + "pending=$(mktemp '" + target + ".XXXXXX')\n"
                    + "trap 'rm -f \"$pending\"' EXIT\n"
                    + "cat > \"$pending\" << 'OHEOF'\n" + content + "OHEOF\n"
                    + "chown $(stat -c %u:%g '" + dir + "') \"$pending\"\n"
                    + "chmod 660 \"$pending\"\n"
                    + "restorecon \"$pending\" 2>/dev/null || true\n"
                    + "mv -f \"$pending\" '" + target + "'";
            dev.ohealth.bridge.util.SuShell.Result r =
                    dev.ohealth.bridge.util.SuShell.exec(script, 20L);
            if (!r.success) {
                if (errors.length() > 0) {
                    errors.append('\n');
                }
                errors.append(pkg).append(": ").append(r.output);
            }
        }
        return errors.length() == 0 ? null : errors.toString();
    }
}
