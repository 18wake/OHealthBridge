package dev.ohealth.bridge.ui;

import android.app.Application;
import android.os.Build;

import java.io.BufferedReader;
import java.io.FileReader;

/**
 * 模块自身的 Application。
 *
 * 现代 libxposed 框架通过 {@code <applicationId>.XposedService} 这个 ContentProvider
 * 把 {@code XposedService} 的 Binder 送进模块进程，模块侧用它写入远端 SharedPreferences。
 * 监听器注册得越早越好，否则保存设置时可能还拿不到 service。
 *
 * 独立的 {@code :ums} 保活进程跳过全部主进程初始化，仅承载 VirtualUmsProvider，
 * 保持极低内存与空闲 0% CPU。
 */
public class BridgeApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        String proc = currentProcessName();
        if (proc != null && proc.endsWith(":ums")) {
            return;
        }
        RemoteSettings.install();
    }

    private static String currentProcessName() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return Application.getProcessName();
            } catch (Throwable ignored) {
            }
        }
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/cmdline"))) {
            String line = br.readLine();
            if (line != null) {
                int nul = line.indexOf('\0');
                return (nul >= 0 ? line.substring(0, nul) : line).trim();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
