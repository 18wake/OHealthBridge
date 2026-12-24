package dev.ohealth.bridge.miums;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

import java.util.concurrent.atomic.AtomicBoolean;

import dev.ohealth.bridge.util.SuShell;

/**
 * Ultra-lightweight service running in the isolated {@code :ums} process so
 * {@link VirtualUmsProvider} stays permanently resident with zero background
 * threads and ~0% idle CPU. Root exemptions are applied from the main UI/boot
 * process rather than inside {@code :ums}.
 */
public final class VirtualUmsKeepAliveService extends Service {
    private static final String PKG = "dev.ohealth.bridge";
    private static final String SERVICE_COMPONENT =
            PKG + "/dev.ohealth.bridge.miums.VirtualUmsKeepAliveService";
    private static final AtomicBoolean sRootApplied = new AtomicBoolean(false);
    private final IBinder binder = new Binder();

    public static String rootKeepAliveShellScript() {
        return "dumpsys deviceidle whitelist +" + PKG + " 2>/dev/null || true\n"
                + "cmd appops set " + PKG + " RUN_IN_BACKGROUND allow 2>/dev/null || true\n"
                + "cmd appops set " + PKG + " RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true\n"
                + "cmd appops set " + PKG + " START_FOREGROUND allow 2>/dev/null || true\n"
                + "cmd appops set " + PKG + " 10008 allow 2>/dev/null || true\n"
                + "cmd appops set " + PKG + " 10021 allow 2>/dev/null || true\n"
                + "am set-standby-bucket " + PKG + " active 2>/dev/null || true\n"
                + "am set-bg-restriction-level --user 0 " + PKG + " unrestricted 2>/dev/null || true\n";
    }

    public static void applyRootKeepAliveAsync() {
        if (!sRootApplied.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SuShell.exec(rootKeepAliveShellScript(), 10L);
                } catch (Throwable ignored) {
                }
            }
        }, "OHealth-RootKeepAlive");
        t.setDaemon(true);
        t.start();
    }

    public static void applyRootKeepAliveAndStartAsync() {
        if (!sRootApplied.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    SuShell.exec(rootKeepAliveShellScript()
                            + "am startservice -n " + SERVICE_COMPONENT + " 2>/dev/null || true\n",
                            10L);
                } catch (Throwable ignored) {
                }
            }
        }, "OHealth-RootKeepAlive");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }
}
