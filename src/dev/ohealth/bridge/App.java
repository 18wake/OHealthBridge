package dev.ohealth.bridge;

import android.app.Application;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 模块自身进程的 Application：绑定 libxposed framework service。
 *
 * 只有拿到 service 才能通过官方通道写 remote preferences
 * （API 102 推荐的"模块 App ↔ 各 hook 进程"小配置共享方式）。
 * 框架未提供 service（embedded 实现）时保持 null，配置回退到 root 写文件。
 */
public class App extends Application implements XposedServiceHelper.OnServiceListener {

    private static volatile XposedService sService;

    public static XposedService service() {
        return sService;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            XposedServiceHelper.registerListener(this);
        } catch (Throwable t) {
            Xp.log("OHealthBridge", "xposed service listener failed", t);
        }
    }

    @Override
    public void onServiceBind(XposedService service) {
        sService = service;
        Xp.log("OHealthBridge", "xposed service bound: " + service.getFrameworkName());
    }

    @Override
    public void onServiceDied(XposedService service) {
        if (sService == service) {
            sService = null;
        }
    }
}
