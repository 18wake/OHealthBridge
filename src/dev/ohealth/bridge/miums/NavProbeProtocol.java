package dev.ohealth.bridge.miums;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * 源地图进程与独立 {@code :ums} 进程之间的匿名 Binder 活卡审查协议。
 *
 * <p>复用既有 {@code hostToken}，在 OPPO 健康重启后由 {@code :ums} 直接同步查询
 * 源进程是否仍在导航、以及是否仍是健康被杀前发起的那一次导航会话。</p>
 */
public final class NavProbeProtocol {
    public static final String DESCRIPTOR = "dev.ohealth.bridge.miums.INavProbe";
    public static final int CODE_PROBE_NAV = IBinder.FIRST_CALL_TRANSACTION + 1;
    public static final String ACTION_REQUEST_SYNC =
            "dev.ohealth.bridge.action.NAV_REQUEST_SYNC";

    private NavProbeProtocol() {
    }

    /** 源地图进程侧应答回调：返回命中的 {@code navSessionId}，无匹配或已结束则返回空串/{@code null}。 */
    public interface ProbeHandler {
        String onProbe(String expectedSessionId);
    }

    public static final class ProbeResult {
        public final boolean alive;
        public final boolean active;
        public final String navSessionId;

        public ProbeResult(boolean alive, boolean active, String navSessionId) {
            this.alive = alive;
            this.active = active;
            this.navSessionId = navSessionId == null ? "" : navSessionId;
        }
    }

    public static ProbeResult probe(IBinder token, String expectedSessionId) {
        if (token == null) {
            return new ProbeResult(false, false, "");
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeString(expectedSessionId == null ? "" : expectedSessionId);
            boolean ok = token.transact(CODE_PROBE_NAV, data, reply, 0);
            if (!ok) {
                return new ProbeResult(token.isBinderAlive(), false, "");
            }
            reply.readException();
            boolean active = reply.readInt() != 0;
            String sessionId = reply.readString();
            return new ProbeResult(true, active, sessionId);
        } catch (RemoteException e) {
            return new ProbeResult(false, false, "");
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** 统一处理 {@code CODE_PROBE_NAV} 的 Parcel 编解码，避免各业务手写重复协议代码。 */
    public static boolean dispatchProbeTransact(int code, Parcel data, Parcel reply,
                                                ProbeHandler handler) {
        if (code != CODE_PROBE_NAV || data == null || reply == null || handler == null) {
            return false;
        }
        try {
            data.enforceInterface(DESCRIPTOR);
            String expectedSessionId = data.readString();
            String matched = handler.onProbe(expectedSessionId);
            boolean active = matched != null && !matched.isEmpty();
            reply.writeNoException();
            reply.writeInt(active ? 1 : 0);
            reply.writeString(active ? matched : "");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
