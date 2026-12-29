package dev.ohealth.bridge.ui;

import android.content.SharedPreferences;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.libxposed.service.XposedService;
import io.github.libxposed.service.XposedServiceHelper;

/**
 * 模块 UI 侧对 Xposed 远端 SharedPreferences 的写入口（API 102）。
 *
 * hooked 进程里的 {@code XposedInterface.getRemotePreferences(group)} 是只读的，
 * 写入必须由模块自己经 {@link XposedService} 完成。框架通过
 * {@code <applicationId>.XposedService} 这个 Provider 把 service 送进来，
 * 因此清单里必须声明 {@code io.github.libxposed.service.XposedProvider}。
 *
 * service 绑定是异步的；保存设置又发生在后台线程，所以这里做一次有上限的等待，
 * 拿不到就返回 false，由调用方回退到原有写入方式。
 */
public final class RemoteSettings {
    /** 与 hooked 侧 CameraSettings.REMOTE_GROUP 保持一致。 */
    public static final String GROUP = CameraSettings.REMOTE_GROUP;

    private static final long BIND_WAIT_MS = 1200L;

    private static volatile XposedService sService;
    private static final CountDownLatch BOUND = new CountDownLatch(1);

    private static volatile boolean sListenerInstalled;

    private RemoteSettings() {}

    /** 在 Application.onCreate 中调用一次（越早越好，Provider 初始化时会回调）。 */
    public static void install() {
        if (sListenerInstalled) {
            return;
        }
        synchronized (RemoteSettings.class) {
            if (sListenerInstalled) {
                return;
            }
            sListenerInstalled = true;
        }
        try {
            XposedServiceHelper.registerListener(new XposedServiceHelper.OnServiceListener() {
                @Override
                public void onServiceBind(XposedService service) {
                    sService = service;
                    BOUND.countDown();
                }

                @Override
                public void onServiceDied(XposedService service) {
                    sService = null;
                }
            });
        } catch (Throwable ignored) {
            // 未安装/未启用现代框架时拿不到 service，调用方会回退。
        }
    }

    /** 阻塞至多 {@link #BIND_WAIT_MS} 毫秒等待 service 绑定完成。 */
    public static XposedService awaitService() {
        if (sService != null) {
            return sService;
        }
        try {
            BOUND.await(BIND_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return sService;
    }

    /**
     * 把跨进程功能开关写入远端 SharedPreferences。
     *
     * @return true 表示框架支持远端存储且写入已提交；false 表示需要回退到旧通道。
     */
    public static boolean writeFlags(boolean enabled, boolean fluidEnabled, boolean audioBridgeEnabled) {
        return writeFlags(enabled, fluidEnabled, audioBridgeEnabled, false);
    }

    /**
     * 把跨进程功能开关写入远端 SharedPreferences。
     *
     * @return true 表示框架支持远端存储且写入已提交；false 表示需要回退到旧通道。
     */
    public static boolean writeFlags(boolean enabled, boolean fluidEnabled,
                                     boolean audioBridgeEnabled, boolean audioPreferPhoneEnabled) {
        return writeFlags(enabled, fluidEnabled, audioBridgeEnabled, audioPreferPhoneEnabled, true);
    }

    /**
     * 把跨进程功能开关写入远端 SharedPreferences。
     *
     * @return true 表示框架支持远端存储且写入已提交；false 表示需要回退到旧通道。
     */
    public static boolean writeFlags(boolean enabled, boolean fluidEnabled,
                                     boolean audioBridgeEnabled, boolean audioPreferPhoneEnabled,
                                     boolean watchCardEnabled) {
        return writeFlags(enabled, fluidEnabled, audioBridgeEnabled, audioPreferPhoneEnabled,
                watchCardEnabled, false);
    }

    public static boolean writeFlags(boolean enabled, boolean fluidEnabled,
                                     boolean audioBridgeEnabled, boolean audioPreferPhoneEnabled,
                                     boolean watchCardEnabled, boolean nativeSeedlingEnabled) {
        return writeFlags(enabled, fluidEnabled, audioBridgeEnabled, audioPreferPhoneEnabled,
                watchCardEnabled, nativeSeedlingEnabled, null);
    }

    public static boolean writeFlags(boolean enabled, boolean fluidEnabled,
                                     boolean audioBridgeEnabled, boolean audioPreferPhoneEnabled,
                                     boolean watchCardEnabled, boolean nativeSeedlingEnabled,
                                     String fluidCompatAppsCsv) {
        return writeFlags(enabled, fluidEnabled, audioBridgeEnabled, audioPreferPhoneEnabled,
                watchCardEnabled, nativeSeedlingEnabled, fluidCompatAppsCsv, false);
    }

    public static boolean writeFlags(boolean enabled, boolean fluidEnabled,
                                     boolean audioBridgeEnabled, boolean audioPreferPhoneEnabled,
                                     boolean watchCardEnabled, boolean nativeSeedlingEnabled,
                                     String fluidCompatAppsCsv, boolean nonXiaomiOsEnabled) {
        try {
            XposedService service = awaitService();
            if (service == null) {
                return false;
            }
            if ((service.getFrameworkProperties() & XposedService.PROP_CAP_REMOTE) == 0) {
                return false;
            }
            SharedPreferences prefs = service.getRemotePreferences(GROUP);
            if (prefs == null) {
                return false;
            }
            SharedPreferences.Editor editor = prefs.edit()
                    .putBoolean("enabled", enabled)
                    .putBoolean("fluid_enabled", fluidEnabled)
                    .putBoolean("audio_bridge_enabled", audioBridgeEnabled)
                    .putBoolean("audio_prefer_phone_enabled", audioBridgeEnabled && audioPreferPhoneEnabled)
                    .putBoolean("watch_card_enabled", watchCardEnabled)
                    .putBoolean("native_seedling_enabled", nativeSeedlingEnabled)
                    .putBoolean("non_xiaomi_os_enabled", nonXiaomiOsEnabled);
            if (fluidCompatAppsCsv != null) {
                editor.putString("fluid_compat_apps", fluidCompatAppsCsv);
            }
            return editor.commit();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把相机相关开关写入远端 SharedPreferences。
     *
     * @return true 表示框架支持远端存储且写入已提交；false 表示需要回退到旧通道。
     */
    public static boolean writeCameraFlags(boolean enabled, boolean fluidEnabled) {
        return writeFlags(enabled, fluidEnabled, true);
    }

    /**
     * 返回当前已绑定的 Xposed 框架名称与 API 版本；未绑定时返回通用默认值。
     */
    public static String getFrameworkSummary() {
        try {
            XposedService service = sService;
            if (service != null) {
                String name = service.getFrameworkName();
                int api = service.getApiVersion();
                if (name != null && !name.trim().isEmpty()) {
                    return name + " (API " + api + ")";
                }
                return "libxposed (API " + api + ")";
            }
        } catch (Throwable ignored) {
        }
        return "LSPosed (API 102)";
    }
}
