package dev.ohealth.bridge.alarm;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.text.TextUtils;
import android.widget.Toast;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.Xp;
import dev.ohealth.bridge.util.Diag;
import io.github.libxposed.api.XposedInterface;

/** 将 OPPO 健康的闹钟设置页接到模块的同步设置。 */
public final class AlarmSettingsPage {
    private static final String TAG = "OHealthBridge.AlarmSettings";
    private static final String SWITCH_KEY = "ohealth_bridge_alarm_sync";

    private AlarmSettingsPage() {
    }

    public static void install() {
        try {
            Class<?> fragment = Xp.findClass(
                    "com.heytap.wearable.watch.clock.alarmnotify.AlarmNotifyActivity$AlarmSettingFragment");
            Constructor<?> switchConstructor = Xp.findClass(
                    "com.coui.appcompat.preference.COUISwitchPreference").getConstructor(Context.class);
            Class<?> changeListener = Xp.findClass(
                    "androidx.preference.Preference$OnPreferenceChangeListener");
            boolean installed = Xp.hookMethod(fragment, "onResume", new Class<?>[0],
                    new Xp.MethodHook() {
                        @Override
                        protected Object after(XposedInterface.Chain chain, Object result) {
                            try {
                                bind(chain.getThisObject(), switchConstructor, changeListener);
                            } catch (ReflectiveOperationException | RuntimeException e) {
                                Xp.log(TAG, "Failed to bind alarm sync switch", e);
                            }
                            return result;
                        }
                    });
            Diag.record("hook_alarm_settings_page", installed ? "installed" : "FAILED");
        } catch (ReflectiveOperationException e) {
            Xp.log(TAG, "Alarm settings page unavailable", e);
        }
    }

    private static void bind(Object page, Constructor<?> switchConstructor, Class<?> changeListener)
            throws ReflectiveOperationException {
        Object host = Xp.callMethod(page, "getActivity");
        if (!(host instanceof Activity)) {
            return;
        }
        Activity activity = (Activity) host;
        Object screen = Xp.callMethod(page, "getPreferenceScreen");
        Object nativeSwitch = Xp.callMethod(page, "findPreference", "switch_loading_preference");
        Object warning = Xp.callMethod(page, "findPreference", "jump_preference");
        if (screen == null || nativeSwitch == null || warning == null) {
            return;
        }

        Object bridgeSwitch = Xp.callMethod(page, "findPreference", SWITCH_KEY);
        int titleId = activity.getResources().getIdentifier(
                "settings_alarm_notify_uninstalled_title", "string", Config.TARGET_PKG);
        boolean showBridgeSwitch = titleId != 0
                && Boolean.TRUE.equals(Xp.callMethod(warning, "isVisible"))
                && TextUtils.equals(activity.getText(titleId),
                        (CharSequence) Xp.callMethod(warning, "getTitle"))
                && isXiaomiClockInstalled(activity);
        if (!showBridgeSwitch) {
            if (bridgeSwitch != null) {
                Xp.callMethod(screen, "removePreference", bridgeSwitch);
                Xp.callMethod(nativeSwitch, "setVisible", true);
            }
            return;
        }

        if (bridgeSwitch == null) {
            bridgeSwitch = switchConstructor.newInstance(Xp.callMethod(nativeSwitch, "getContext"));
            boolean chinese = "zh".equals(activity.getResources().getConfiguration()
                    .getLocales().get(0).getLanguage());
            Xp.callMethod(bridgeSwitch, "setKey", SWITCH_KEY);
            Xp.callMethod(bridgeSwitch, "setPersistent", false);
            Xp.callMethod(bridgeSwitch, "setTitle", Xp.callMethod(nativeSwitch, "getTitle"));
            Xp.callMethod(bridgeSwitch, "setSummary", chinese
                    ? "由 OHealthBridge 同步小米时钟的响铃、关闭和贪睡"
                    : "OHealthBridge syncs Xiaomi Clock alarms and watch controls.");
            Xp.callMethod(bridgeSwitch, "setOrder", Xp.callMethod(nativeSwitch, "getOrder"));
            Object listener = Proxy.newProxyInstance(changeListener.getClassLoader(),
                    new Class<?>[]{changeListener}, new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            switch (method.getName()) {
                                case "onPreferenceChange":
                                    return args[1] instanceof Boolean
                                            && save((Boolean) args[1], activity, chinese);
                                case "equals":
                                    return proxy == args[0];
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                default:
                                    return SWITCH_KEY;
                            }
                        }
                    });
            Xp.findMethodExact(bridgeSwitch.getClass(), "setOnPreferenceChangeListener", changeListener)
                    .invoke(bridgeSwitch, listener);
            if (!Boolean.TRUE.equals(Xp.callMethod(screen, "addPreference", bridgeSwitch))) {
                return;
            }
        }
        boolean enabled = Config.isAlarmSyncEnabled();
        Xp.callMethod(bridgeSwitch, "setChecked", enabled);
        Xp.callMethod(nativeSwitch, "setVisible", false);
        Xp.callMethod(warning, "setVisible", false);
        Diag.record("alarm_settings_page", "checked=" + enabled);
    }

    private static boolean isXiaomiClockInstalled(Activity activity) {
        try {
            return activity.getPackageManager().getApplicationInfo("com.android.deskclock", 0).enabled;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    private static boolean save(boolean enabled, Activity activity, boolean chinese) {
        try {
            Config.setAlarmSyncEnabled(enabled);
            Diag.record("alarm_sync_setting", "health_page=" + enabled);
            return true;
        } catch (IOException e) {
            Xp.log(TAG, "Failed to save alarm sync setting", e);
            Toast.makeText(activity, chinese ? "闹钟同步设置保存失败" : "Could not save alarm sync",
                    Toast.LENGTH_SHORT).show();
            return false;
        }
    }
}
