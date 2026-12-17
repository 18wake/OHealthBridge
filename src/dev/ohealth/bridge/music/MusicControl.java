package dev.ohealth.bridge.music;

import android.content.ComponentName;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.text.TextUtils;
import android.view.KeyEvent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import dev.ohealth.bridge.Xp;
import io.github.libxposed.api.XposedInterface;

/** OPPO 健康 6.11.10 音乐控制兼容。 */
public final class MusicControl {
    private static final String TAG = "OHealthBridge.Music";
    private static final Map<MediaSessionManager.OnActiveSessionsChangedListener,
            MediaSessionManager.OnActiveSessionsChangedListener> LISTENER_WRAPPERS =
            Collections.synchronizedMap(
                    new WeakHashMap<MediaSessionManager.OnActiveSessionsChangedListener,
                            MediaSessionManager.OnActiveSessionsChangedListener>());
    private static final Set<String> LOGGED_GHOST_PKGS = ConcurrentHashMap.newKeySet();

    private MusicControl() {
    }


    public static void install(XposedInterface framework, ClassLoader loader,
                               android.content.pm.ApplicationInfo appInfo) {
        installMediaSessionFilter(framework);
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
                        String rawTitle = metadata == null ? null
                                : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
                        String rawArtist = metadata == null ? null
                                : metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
                        if (isBlank(rawTitle) || isBlank(rawArtist)) {
                            String app = (String) args[2];
                            String pkg = (String) args[1];
                            String resolvedTitle = !isBlank(rawTitle) ? rawTitle : extractTitle(metadata);
                            if (isBlank(resolvedTitle)) {
                                resolvedTitle = !isBlank(app) ? app
                                        : (!isBlank(pkg) ? pkg : "未知媒体");
                            }
                            String resolvedArtist = !isBlank(rawArtist) ? rawArtist : extractArtist(metadata);
                            if (isBlank(resolvedArtist)) {
                                resolvedArtist = " ";
                            }
                            MediaMetadata.Builder builder = metadata == null
                                    ? new MediaMetadata.Builder() : new MediaMetadata.Builder(metadata);
                            if (isBlank(rawTitle)) {
                                builder.putString(MediaMetadata.METADATA_KEY_TITLE, resolvedTitle);
                            }
                            if (isBlank(rawArtist)) {
                                builder.putString(MediaMetadata.METADATA_KEY_ARTIST, resolvedArtist);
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

    private static void installMediaSessionFilter(XposedInterface framework) {
        try {
            Method getActive = MediaSessionManager.class.getDeclaredMethod(
                    "getActiveSessions", ComponentName.class);
            framework.hook(getActive).intercept(new XposedInterface.Hooker() {
                @Override
                @SuppressWarnings("unchecked")
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object result = chain.proceed();
                    if (result instanceof List) {
                        return filterGhostSessions((List<MediaController>) result);
                    }
                    return result;
                }
            });

            for (Method m : MediaSessionManager.class.getDeclaredMethods()) {
                String name = m.getName();
                Class<?>[] params = m.getParameterTypes();
                if ("addOnActiveSessionsChangedListener".equals(name)
                        && params.length >= 1
                        && params[0] == MediaSessionManager.OnActiveSessionsChangedListener.class) {
                    framework.hook(m).intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            Object[] args = chain.getArgs().toArray();
                            if (args.length > 0
                                    && args[0] instanceof MediaSessionManager.OnActiveSessionsChangedListener) {
                                args[0] = wrapListener(
                                        (MediaSessionManager.OnActiveSessionsChangedListener) args[0]);
                                return chain.proceed(args);
                            }
                            return chain.proceed();
                        }
                    });
                } else if ("removeOnActiveSessionsChangedListener".equals(name)
                        && params.length == 1
                        && params[0] == MediaSessionManager.OnActiveSessionsChangedListener.class) {
                    framework.hook(m).intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            Object[] args = chain.getArgs().toArray();
                            if (args.length > 0
                                    && args[0] instanceof MediaSessionManager.OnActiveSessionsChangedListener) {
                                MediaSessionManager.OnActiveSessionsChangedListener orig =
                                        (MediaSessionManager.OnActiveSessionsChangedListener) args[0];
                                MediaSessionManager.OnActiveSessionsChangedListener wrapper;
                                synchronized (LISTENER_WRAPPERS) {
                                    wrapper = LISTENER_WRAPPERS.remove(orig);
                                }
                                if (wrapper != null) {
                                    args[0] = wrapper;
                                    return chain.proceed(args);
                                }
                            }
                            return chain.proceed();
                        }
                    });
                }
            }
            Method dispatchBtn = MediaController.class.getDeclaredMethod(
                    "dispatchMediaButtonEvent", KeyEvent.class);
            framework.hook(dispatchBtn).intercept(new XposedInterface.Hooker() {
                @Override
                public Object intercept(XposedInterface.Chain chain) throws Throwable {
                    Object self = chain.getThisObject();
                    Object arg0 = chain.getArg(0);
                    if (self instanceof MediaController && arg0 instanceof KeyEvent) {
                        Boolean handled = tryDispatchViaTransportControls(
                                (MediaController) self, (KeyEvent) arg0);
                        if (handled != null) {
                            return handled;
                        }
                    }
                    return chain.proceed();
                }
            });
            Xp.log(TAG, "media session ghost filter and transport fallback installed");
        } catch (Throwable error) {
            Xp.log(TAG, "media session ghost filter failed", error);
        }
    }

    private static MediaSessionManager.OnActiveSessionsChangedListener wrapListener(
            final MediaSessionManager.OnActiveSessionsChangedListener orig) {
        synchronized (LISTENER_WRAPPERS) {
            MediaSessionManager.OnActiveSessionsChangedListener existing =
                    LISTENER_WRAPPERS.get(orig);
            if (existing != null) {
                return existing;
            }
            MediaSessionManager.OnActiveSessionsChangedListener wrapper =
                    new MediaSessionManager.OnActiveSessionsChangedListener() {
                        @Override
                        public void onActiveSessionsChanged(List<MediaController> controllers) {
                            orig.onActiveSessionsChanged(filterGhostSessions(controllers));
                        }
                    };
            LISTENER_WRAPPERS.put(orig, wrapper);
            return wrapper;
        }
    }

    private static boolean isGhostController(MediaController c) {
        return c != null
                && c.getPlaybackState() == null
                && c.getMetadata() == null
                && (c.getFlags() & 3L) == 0L;
    }

    private static List<MediaController> filterGhostSessions(List<MediaController> controllers) {
        if (controllers == null || controllers.isEmpty()) {
            return controllers;
        }
        List<MediaController> filtered = new ArrayList<MediaController>(controllers.size());
        for (int i = 0; i < controllers.size(); i++) {
            MediaController c = controllers.get(i);
            if (isGhostController(c)) {
                String pkg = c.getPackageName();
                if (pkg != null && LOGGED_GHOST_PKGS.add(pkg)) {
                    Xp.log(TAG, "filtered ghost MediaSession pkg=" + pkg);
                }
                continue;
            }
            filtered.add(c);
        }
        return filtered.size() == controllers.size() ? controllers : filtered;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String extractTitle(MediaMetadata metadata) {
        if (metadata == null) {
            return null;
        }
        String t = metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (!isBlank(t)) {
            return t;
        }
        t = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if (!isBlank(t)) {
            return t;
        }
        MediaDescription desc = metadata.getDescription();
        CharSequence cs = desc == null ? null : desc.getTitle();
        return cs == null ? null : cs.toString();
    }

    private static String extractArtist(MediaMetadata metadata) {
        if (metadata == null) {
            return null;
        }
        String a = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (!isBlank(a)) {
            return a;
        }
        a = metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        if (!isBlank(a)) {
            return a;
        }
        a = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (!isBlank(a)) {
            return a;
        }
        a = metadata.getString(MediaMetadata.METADATA_KEY_AUTHOR);
        if (!isBlank(a)) {
            return a;
        }
        MediaDescription desc = metadata.getDescription();
        CharSequence cs = desc == null ? null : desc.getSubtitle();
        return cs == null ? null : cs.toString();
    }

    private static Boolean tryDispatchViaTransportControls(MediaController controller, KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode != KeyEvent.KEYCODE_MEDIA_PLAY
                && keyCode != KeyEvent.KEYCODE_MEDIA_PAUSE
                && keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                && keyCode != KeyEvent.KEYCODE_MEDIA_NEXT
                && keyCode != KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            return null;
        }
        PlaybackState state = controller.getPlaybackState();
        MediaController.TransportControls tc = controller.getTransportControls();
        if (state == null || tc == null) {
            return null;
        }
        long actions = state.getActions();
        boolean supported = false;
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                supported = (actions & PlaybackState.ACTION_SKIP_TO_NEXT) != 0L;
                break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                supported = (actions & PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L;
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                supported = (actions & (PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE)) != 0L;
                break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                supported = (actions & (PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE)) != 0L;
                break;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                supported = (actions & (PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE)) != 0L;
                break;
            default:
                break;
        }
        if (!supported) {
            return null;
        }
        int action = event.getAction();
        if (action == KeyEvent.ACTION_UP) {
            return Boolean.TRUE;
        }
        if (action != KeyEvent.ACTION_DOWN) {
            return null;
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                tc.skipToNext();
                return Boolean.TRUE;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                tc.skipToPrevious();
                return Boolean.TRUE;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                tc.play();
                return Boolean.TRUE;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                tc.pause();
                return Boolean.TRUE;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                int pbState = state.getState();
                if (pbState == PlaybackState.STATE_PLAYING || pbState == PlaybackState.STATE_BUFFERING) {
                    tc.pause();
                } else {
                    tc.play();
                }
                return Boolean.TRUE;
            default:
                return null;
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
