package dev.ohealth.bridge.miums;

import org.json.JSONObject;

import dev.ohealth.bridge.fluid.AmapFluidBridge;
import io.github.libxposed.api.XposedInterface;

/** 健康 transport 进程的导航入口，负责构造高德帧、安装渲染补丁和重置提醒状态。 */
public final class NavigationDelegate {
    private static boolean installed;

    private NavigationDelegate() {}

    public static synchronized void install(ClassLoader appCl, XposedInterface xp) {
        if (installed || appCl == null || xp == null) return;
        installed = true;
        NavigationTransport.install(appCl, xp);
    }

    public static boolean publish(AmapFluidBridge.NavigationText nav,
            int meters, int seconds, int progress, int mode, boolean ended, JSONObject details,
            byte[] arrow, String stages, int index, String source) {
        if (nav == null) return false;
        try {
            NavigationData data = new NavigationData(nav.title, nav.detail, meters, seconds,
                    progress, mode, ended, details, arrow, stages, index, source, System.currentTimeMillis());
            String description = "snapshot mode=" + mode + " source=" + source + " end=" + ended;
            return client().publish(data.json, data.fingerprint, description);
        } catch (Throwable t) {
            NativeSeedlingClient.log("publish failed " + t.getClass().getSimpleName());
            return false;
        }
    }

    public static void clear() {
        NativeSeedlingClient client = client();
        synchronized (client) {
            NavigationTransport.resetFeedback();
            client.clear();
        }
    }

    private static NativeSeedlingClient client() {
        return NativeSeedlingClient.forSlot(NavigationBusiness.INSTANCE.serviceId(), 0);
    }
}
