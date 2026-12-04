package dev.ohealth.bridge.music;

import android.media.MediaMetadata;
import android.text.TextUtils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** OPPO 健康 6.11.10 音乐控制兼容。 */
public final class MusicControl {
    private static final String TAG = "OHealthBridge.Music";

    private MusicControl() {
    }


    public static void install(XposedInterface framework, ClassLoader loader,
                               android.content.pm.ApplicationInfo appInfo) {
        try {
            try {
                System.load(framework.getModuleApplicationInfo().nativeLibraryDir + "/libdexkit.so");
            } catch (Throwable loadError) {
                Xp.log(TAG, "dexkit direct load failed, trying loadLibrary");
                System.loadLibrary("dexkit");
            }
            java.io.File apk = new java.io.File(appInfo.sourceDir);
            String signature = apk.length() + ":" + apk.lastModified() + ":2";
            java.io.File cache = new java.io.File(appInfo.dataDir, "cache/ohealth_music_hooks.properties");
            java.util.Properties targets = loadTargets(cache, signature);
            try (org.luckypray.dexkit.DexKitBridge bridge =
                         org.luckypray.dexkit.DexKitBridge.create(appInfo.sourceDir)) {
                if (targets == null) {
                    targets = resolveTargets(bridge);
                    targets.setProperty("signature", signature);
                    saveTargets(cache, targets);
                    Xp.log(TAG, "music targets scanned");
                } else {
                    Xp.log(TAG, "music targets loaded from cache");
                }
                Object[] resolved;
                try {
                    resolved = resolveMembers(bridge, targets, loader);
                } catch (Throwable invalidCache) {
                    Xp.log(TAG, "music cache invalid, rescanning");
                    targets = resolveTargets(bridge);
                    targets.setProperty("signature", signature);
                    resolved = resolveMembers(bridge, targets, loader);
                    saveTargets(cache, targets);
                }
                final Field field = (Field) resolved[0];
                Constructor<?> constructor = (Constructor<?>) resolved[1];
                Method parse = (Method) resolved[2];
                Method isEmpty = (Method) resolved[3];
                Method create = (Method) resolved[4];
                final boolean noArgConstructor = constructor.getParameterTypes().length == 0;

                framework.hook(constructor).intercept(new XposedInterface.Hooker() {
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object result = chain.proceed();
                        clearKnownBlacklist(field.get(chain.getThisObject()), noArgConstructor);
                        return result;
                    }
                });
                framework.hook(parse).intercept(new XposedInterface.Hooker() {
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object value = field.get(chain.getThisObject());
                        if (value instanceof Set) {
                            ((Set<?>) value).clear();
                        }
                        return null;
                    }
                });
                framework.hook(isEmpty).intercept(new XposedInterface.Hooker() {
                    public Object intercept(XposedInterface.Chain chain) {
                        return false;
                    }
                });
                framework.hook(create).intercept(new XposedInterface.Hooker() {
                    public Object intercept(XposedInterface.Chain chain) throws Throwable {
                        Object[] args = chain.getArgs().toArray();
                        MediaMetadata metadata = (MediaMetadata) args[0];
                        String title = metadata == null ? null
                                : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
                        if (TextUtils.isEmpty(title) || title.trim().isEmpty()) {
                            String app = (String) args[2];
                            String pkg = (String) args[1];
                            String fallback = !TextUtils.isEmpty(app) ? app
                                    : (!TextUtils.isEmpty(pkg) ? pkg : "未知媒体");
                            MediaMetadata.Builder builder = metadata == null
                                    ? new MediaMetadata.Builder() : new MediaMetadata.Builder(metadata);
                            builder.putString(MediaMetadata.METADATA_KEY_TITLE, fallback);
                            if (metadata == null || TextUtils.isEmpty(
                                    metadata.getString(MediaMetadata.METADATA_KEY_ARTIST))) {
                                builder.putString(MediaMetadata.METADATA_KEY_ARTIST, " ");
                            }
                            args[0] = builder.build();
                        }
                        return chain.proceed(args);
                    }
                });
                Xp.log(TAG, "music hooks installed");
            }
        } catch (Throwable error) {
            Xp.log(TAG, "music hooks unavailable", error);
        }
    }

    private static Object[] resolveMembers(org.luckypray.dexkit.DexKitBridge bridge,
                                           java.util.Properties targets, ClassLoader loader)
            throws ReflectiveOperationException {
        Field field = bridge.getFieldData(targets.getProperty("field")).getFieldInstance(loader);
        field.setAccessible(true);
        return new Object[]{field,
                bridge.getMethodData(targets.getProperty("constructor")).getConstructorInstance(loader),
                bridge.getMethodData(targets.getProperty("parse")).getMethodInstance(loader),
                bridge.getMethodData(targets.getProperty("empty")).getMethodInstance(loader),
                bridge.getMethodData(targets.getProperty("create")).getMethodInstance(loader)};
    }

    private static java.util.Properties resolveTargets(org.luckypray.dexkit.DexKitBridge bridge) {
        org.luckypray.dexkit.result.MethodData parse = pick(bridge,
                org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                        .usingStrings("MCS_Blacklist", "packageName")
                        .paramTypes("java.lang.String").returnType("void"), "parse");
        if (parse == null) {
            parse = pick(bridge, org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                    .usingStrings("MCS_Blacklist")
                    .paramTypes("java.lang.String").returnType("void"), "parse(loose)");
        }
        if (parse == null) {
            throw new IllegalStateException("blacklist parse method missing");
        }
        org.luckypray.dexkit.result.FieldData field = null;
        for (org.luckypray.dexkit.result.UsingFieldData used : parse.getUsingFields()) {
            org.luckypray.dexkit.result.FieldData candidate = used.getField();
            String type = candidate.getTypeName();
            if (parse.getDeclaredClassName().equals(candidate.getDeclaredClassName())
                    && ("java.lang.Object".equals(type) || "android.util.ArraySet".equals(type)
                    || "java.util.HashSet".equals(type) || "java.util.Set".equals(type))) {
                if (field != null && !field.equals(candidate)) {
                    Xp.log(TAG, "multiple blacklist fields, using first");
                    break;
                }
                field = candidate;
            }
        }
        if (field == null) {
            throw new IllegalStateException("blacklist field missing");
        }
        org.luckypray.dexkit.result.MethodData constructor = pick(bridge,
                org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                        .declaredClass(parse.getDeclaredClassName()).name("<init>")
                        .usingStrings("sp_music_transfer"), "constructor");
        if (constructor == null) {
            constructor = pick(bridge, org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                    .declaredClass(parse.getDeclaredClassName()).name("<init>")
                    .usingStrings("tv.danmaku.bili"), "constructor(fallback)");
        }
        if (constructor == null) {
            throw new IllegalStateException("blacklist constructor missing");
        }
        org.luckypray.dexkit.result.MethodData empty = pick(bridge,
                org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                        .usingStrings("android.media.metadata.TITLE", "android.media.metadata.ARTIST",
                                "android.media.metadata.ALBUM")
                        .paramTypes("android.media.MediaMetadata").returnType("boolean"), "empty");
        if (empty == null) {
            throw new IllegalStateException("empty metadata method missing");
        }
        org.luckypray.dexkit.result.MethodDataList creates = bridge.findMethod(
                org.luckypray.dexkit.query.FindMethod.create().matcher(
                        org.luckypray.dexkit.query.matchers.MethodMatcher.create()
                                .usingStrings("MCS_SendPresenter", "createPlayInfo duration: ",
                                        "android.media.metadata.TITLE")));
        org.luckypray.dexkit.result.MethodData create = null;
        for (int i = 0; i < creates.size(); i++) {
            org.luckypray.dexkit.result.MethodData candidate = creates.get(i);
            java.util.List<String> candidateParams = candidate.getParamTypeNames();
            if (candidateParams.size() >= 3
                    && "android.media.MediaMetadata".equals(candidateParams.get(0))
                    && "java.lang.String".equals(candidateParams.get(1))
                    && "java.lang.String".equals(candidateParams.get(2))) {
                create = candidate;
                break;
            }
        }
        if (create == null) {
            throw new IllegalStateException("music presenter method missing");
        }
        java.util.Properties result = new java.util.Properties();
        result.setProperty("parse", parse.getDescriptor());
        result.setProperty("field", field.getDescriptor());
        result.setProperty("constructor", constructor.getDescriptor());
        result.setProperty("empty", empty.getDescriptor());
        result.setProperty("create", create.getDescriptor());
        return result;
    }

    private static org.luckypray.dexkit.result.MethodData pick(
            org.luckypray.dexkit.DexKitBridge bridge,
            org.luckypray.dexkit.query.matchers.MethodMatcher matcher, String what) {
        org.luckypray.dexkit.result.MethodDataList matches = bridge.findMethod(
                org.luckypray.dexkit.query.FindMethod.create().matcher(matcher));
        if (matches.size() == 0) {
            return null;
        }
        if (matches.size() > 1) {
            Xp.log(TAG, "music " + what + " matches=" + matches.size() + ", using first");
        }
        return matches.get(0);
    }

    private static java.util.Properties loadTargets(java.io.File cache, String signature) {
        java.util.Properties props = new java.util.Properties();
        try (java.io.FileInputStream input = new java.io.FileInputStream(cache)) {
            props.load(input);
            if (!signature.equals(props.getProperty("signature"))) {
                return null;
            }
            for (String key : new String[]{"parse", "field", "constructor", "empty", "create"}) {
                if (TextUtils.isEmpty(props.getProperty(key))) {
                    return null;
                }
            }
            return props;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private static void saveTargets(java.io.File cache, java.util.Properties targets) {
        java.io.File tmp = new java.io.File(cache.getParentFile(),
                cache.getName() + "." + android.os.Process.myPid() + ".tmp");
        try {
            cache.getParentFile().mkdirs();
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(tmp)) {
                targets.store(output, "Music hook targets");
            }
            if (!tmp.renameTo(cache)) {
                Xp.log(TAG, "music cache rename failed");
            }
        } catch (java.io.IOException e) {
            Xp.log(TAG, "music cache write failed");
        } finally {
            tmp.delete();
        }
    }

    private static void clearKnownBlacklist(Object value, boolean noArgConstructor) {
        if (!(value instanceof Set)) {
            return;
        }
        Set<?> set = (Set<?>) value;
        if ((noArgConstructor && !set.isEmpty()) || set.contains("tv.danmaku.bili")
                || set.contains("com.duowan.kiwi") || set.contains("com.bilibili.app.blue")
                || set.contains("com.bilibili.app.in") || set.contains("com.coloros.video")
                || set.contains("com.android.chrome") || set.contains("com.smile.gifmaker")
                || set.contains("com.kuaishou.nebula")) {
            set.clear();
        }
    }
}
