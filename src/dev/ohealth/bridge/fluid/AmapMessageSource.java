package dev.ohealth.bridge.fluid;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

import static dev.ohealth.bridge.fluid.AmapSceneSource.*;

/** 仅在已启用 MiUMS 的高德主进程安装。复用 message 分支确认的业务入口，不采集调试日志。 */
final class AmapMessageSource {
    private static final String WEAR = "com.amap.bundle.wearable.";
    private static final String CONNECT = WEAR + "connect.";
    private static final String STORAGE = CONNECT + "third.oppostorage.";
    private static final String DRIVE_FORMAT = CONNECT + "config.drive.DriveLiveViewMsgFormatterForOppo";
    private static final String TAG = "OHealthBridge.AmapMessage";
    private static final Map<String, Integer> SESSIONS = new LinkedHashMap<String, Integer>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Integer> e) { return size() > 8; }
    };

    private AmapMessageSource() {}

    static void install() {
        boolean service = hookService();
        hookSession();
        boolean foot = hook(STORAGE + "OPPOFootRideSharedStorageDevice", "a",
                new Class<?>[]{String.class}, new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain c, Object result) {
                        if (result instanceof String) dispatch(0, (String) result, null);
                        return result;
                    }
                });
        boolean drive = hookFormatter(DRIVE_FORMAT, DRIVE);
        // 高德在 format 内调用 a(JSONObject)，保留这个入口兼容直接构造 intentEntity 的版本。
        hook(DRIVE_FORMAT, "a", new Class<?>[]{JSONObject.class}, new Xp.MethodHook() {
            @Override protected Object after(XposedInterface.Chain c, Object result) {
                if (c.getArg(0) instanceof JSONObject) dispatch(DRIVE, null, (JSONObject) c.getArg(0));
                return result;
            }
        });
        boolean traffic = hookFormatter(CONNECT + "config.car.TrafficLightMsgFormatter", TRAFFIC);
        boolean taxi = hook(STORAGE + "OPPOSharedStorageDevice", "a",
                new Class<?>[]{String.class, JSONObject.class}, new Xp.MethodHook() {
                    @Override protected Object after(XposedInterface.Chain c, Object result) {
                        dispatch(TAXI, (String) c.getArg(0), null);
                        return result;
                    }
                });
        boolean intelligent = hookDeviceSend(CONNECT + "template.oppo.intelligent.LiveCardOppoIntelligentTemplate");
        hookDeviceSend(CONNECT + "third.oppoaod.OPPOAodConnectDevice");
        hook(CONNECT + "third.oppoaod.OPPOAodConnectDevice", "sendNotify",
                new Class<?>[]{String.class, String.class}, new Xp.MethodHook() {
                    @Override protected Object before(XposedInterface.Chain c) {
                        dispatch(0, (String) c.getArg(1), null);
                        return PROCEED;
                    }
                });
        // 只启用已接上消费者的高德设备适配器，不改系统属性。回调不兼容时执行原支持检查。
        if (drive || foot) {
            hook(WEAR + "ajx.NativesModuleWearable", "areActivitiesEnabled", new Class<?>[0],
                    new Xp.MethodHook() {
                        @Override protected Object after(XposedInterface.Chain c, Object result) {
                            return Boolean.TRUE;
                        }
                    });
        }
        if (drive) enableDevice(CONNECT + "third.oppo.OppoDriveLiveViewDevice");
        if (foot) enableDevice(STORAGE + "OPPOFootRideSharedStorageDevice");
        if (traffic) enableDevice(CONNECT + "third.oppo.TrafficLightConnectDevice");
        if (taxi) enableDevice(STORAGE + "OPPOSharedStorageDevice");
        if (intelligent) enableDevice(CONNECT + "template.oppo.intelligent.LiveCardOppoIntelligentTemplate");
        Xp.log(TAG, "installed service=" + service + " foot=" + foot + " drive=" + drive
                + " traffic=" + traffic + " taxi=" + taxi + " intelligent=" + intelligent);
    }

    static void dispatch(int type, String raw, JSONObject prepared) {
        try {
            emit(AmapMessageParser.parse(type, raw, prepared));
        } catch (RuntimeException | LinkageError ignored) {
            // 不影响宿主自身的导航和设备分发。
        }
    }

    private static void emit(AmapSceneData trip) {
        if (trip == null) return;
        try {
            if (trip.type == TRANSIT && !trip.end) markTransitActive();
            send(trip);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
    }

    private static boolean hookFormatter(String cls, int type) {
        return hook(cls, "format", new Class<?>[]{String.class, Object.class}, new Xp.MethodHook() {
            @Override protected Object after(XposedInterface.Chain c, Object result) {
                // 2 / 6 即使返回 false 也带有有效的增量或重置语义。
                JSONObject out = c.getArg(1) instanceof JSONObject ? (JSONObject) c.getArg(1) : null;
                dispatch(type, (String) c.getArg(0), out);
                return result;
            }
        });
    }

    private static boolean hookDeviceSend(String cls) {
        try {
            Class<?> callback = Xp.findClass(CONNECT + "sdk.inter.IDeviceSendCallback");
            return hook(cls, "send", new Class<?>[]{String.class, callback}, new Xp.MethodHook() {
                @Override protected Object before(XposedInterface.Chain c) {
                    dispatch(0, (String) c.getArg(0), null);
                    return PROCEED;
                }
            });
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean hookService() {
        String service = WEAR + "WearableService";
        try {
            Class<?> cb = Xp.findClass(WEAR + "api.IWearableCallback");
            boolean message = hook(service, "sendMessage", new Class<?>[]{int.class, String.class, cb},
                    new Xp.MethodHook() {
                        @Override protected Object before(XposedInterface.Chain c) {
                            int type = (Integer) c.getArg(0);
                            if (AmapSceneData.supports(type) || type == TRAFFIC) {
                                dispatch(type, (String) c.getArg(1), null);
                            }
                            return PROCEED;
                        }
                    });
            hook(service, "sendNotify", new Class<?>[]{int.class, String.class, String.class, cb},
                    new Xp.MethodHook() {
                        @Override protected Object before(XposedInterface.Chain c) {
                            int type = (Integer) c.getArg(0);
                            if (AmapSceneData.supports(type)) {
                                emit(notification(type, (String) c.getArg(1), (String) c.getArg(2)));
                            }
                            return PROCEED;
                        }
                    });
            hook(service, "bizEnd", new Class<?>[]{int.class}, new Xp.MethodHook() {
                @Override protected Object before(XposedInterface.Chain c) {
                    int type = (Integer) c.getArg(0);
                    if (AmapSceneData.supports(type)) emit(AmapSceneData.end(type));
                    return PROCEED;
                }
            });
            return message;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    private static void hookSession() {
        String js = WEAR + "ajx.NativesModuleWearable";
        try {
            Class<?> cb = Xp.findClass("com.autonavi.minimap.ajx3.core.JsFunctionCallback");
            hook(js, "sendMessageWithSessionId", new Class<?>[]{String.class, String.class, cb},
                    new Xp.MethodHook() {
                        @Override protected Object before(XposedInterface.Chain c) {
                            String session = (String) c.getArg(0);
                            if (session == null || session.isEmpty() || session.length() > 128) return PROCEED;
                            int type;
                            synchronized (SESSIONS) { type = SESSIONS.getOrDefault(session, 0); }
                            AmapSceneData trip = AmapMessageParser.parse(type, (String) c.getArg(1), null);
                            if (trip != null) {
                                synchronized (SESSIONS) {
                                    if (trip.end) SESSIONS.remove(session);
                                    else if (!trip.title.isEmpty()) SESSIONS.put(session, trip.type);
                                }
                                emit(trip);
                            }
                            return PROCEED;
                        }
                    });
            hook(js, "bizEndWithSessionId", new Class<?>[]{String.class}, new Xp.MethodHook() {
                @Override protected Object before(XposedInterface.Chain c) {
                    Integer type;
                    synchronized (SESSIONS) { type = SESSIONS.remove(c.getArg(0)); }
                    if (type != null) emit(AmapSceneData.end(type));
                    return PROCEED;
                }
            });
        } catch (ClassNotFoundException | LinkageError ignored) {
        }
    }

    private static void enableDevice(String name) {
        try {
            Class<?> config = Xp.findClass(CONNECT + "config.BizDeviceConfig");
            Class<?> callback = Xp.findClass(CONNECT + "sdk.inter.IDevice$Callback");
            Method report = callback.getMethod("onCallback", boolean.class);
            hook(name, "isSupport", new Class<?>[]{config, callback}, new Xp.MethodHook() {
                @Override protected Object before(XposedInterface.Chain c) {
                    Object listener = c.getArg(1);
                    if (listener == null) return PROCEED;
                    try {
                        report.invoke(listener, Boolean.TRUE);
                        return null;
                    } catch (ReflectiveOperationException | RuntimeException ignored) {
                        return PROCEED;
                    }
                }
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
        }
    }

    private static boolean hook(String name, String fn, Class<?>[] args, Xp.MethodHook hook) {
        try {
            return Xp.hookMethod(Xp.findClass(name), fn, args, hook);
        } catch (ClassNotFoundException | LinkageError | RuntimeException ignored) {
            return false;
        }
    }
}
