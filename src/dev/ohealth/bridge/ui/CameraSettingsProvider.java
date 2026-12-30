package dev.ohealth.bridge.ui;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/** 只公开相机功能的已保存状态，写入仅由模块界面完成。 */
public final class CameraSettingsProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!"get".equals(method)) return null;
        Bundle result = new Bundle();
        result.putBoolean("enabled", getContext().getSharedPreferences(CameraSettings.PREFS, 0)
                .getBoolean("enabled", true));
        result.putBoolean("fluid_enabled", getContext().getSharedPreferences(CameraSettings.PREFS, 0)
                .getBoolean("fluid_enabled", true));
        android.content.SharedPreferences ui = getContext().getSharedPreferences("ui_mirror", 0);
        result.putBoolean("native_seedling_enabled", ui.getBoolean("enabled", true)
                && ui.getBoolean(dev.ohealth.bridge.Config.NATIVE_SEEDLING_KEY, false));
        result.putBoolean("audio_bridge_enabled", getContext().getSharedPreferences(CameraSettings.PREFS, 0)
                .getBoolean("audio_bridge_enabled", true));
        result.putBoolean("audio_prefer_phone_enabled", getContext().getSharedPreferences(CameraSettings.PREFS, 0)
                .getBoolean("audio_prefer_phone_enabled", true));
        result.putBoolean("watch_card_enabled", getContext().getSharedPreferences(CameraSettings.PREFS, 0)
                .getBoolean("watch_card_enabled", true));
        result.putBoolean("non_xiaomi_os_enabled", getContext().getSharedPreferences(CameraSettings.PREFS, 0)
                .getBoolean("non_xiaomi_os_enabled", false));
        return result;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] selectionArgs) { return 0; }
}
