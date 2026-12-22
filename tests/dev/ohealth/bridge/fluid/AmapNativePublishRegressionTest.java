package dev.ohealth.bridge.fluid;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** 核对原生发布失败/公交兼容回退的关键分支；纯 JVM，不加载宿主。 */
public final class AmapNativePublishRegressionTest {
    private static int checks;

    private static void check(boolean ok, String name) {
        checks++;
        if (!ok) throw new AssertionError("check " + checks + " " + name);
    }

    private static String section(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        if (from < 0 || to < 0) throw new AssertionError("missing section " + start);
        return source.substring(from, to);
    }

    private static String braceBlock(String source, String marker) {
        int markerAt = source.indexOf(marker);
        int open = source.indexOf('{', markerAt);
        if (markerAt < 0 || open < 0) throw new AssertionError("missing block " + marker);
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            if (source.charAt(i) == '{') depth++;
            else if (source.charAt(i) == '}' && --depth == 0) return source.substring(open + 1, i);
        }
        throw new AssertionError("unclosed block " + marker);
    }

    public static void main(String[] args) throws Exception {
        String source = new String(Files.readAllBytes(Paths.get(
                "src/dev/ohealth/bridge/fluid/AmapFluidBridge.java")), StandardCharsets.UTF_8);
        String publish = section(source, "private synchronized void publishNative(",
                "private void applyNativeTrip(");
        String install = section(source,
                "private static void install(ClassLoader cl, XposedInterface xp, boolean enabled,",
                "private boolean hookRemoved(");
        String receiverReady = section(source,
                "private synchronized void registerTripReceiverWhenReady() {",
                "private synchronized void registerTripReceiver(Context context) {");
        String receiver = section(source,
                "private synchronized void registerTripReceiver(Context context) {",
                "private synchronized void noteFirstTransitFrame(");
        String firstTransit = section(source,
                "private synchronized void noteFirstTransitFrame(",
                "private synchronized void directNative(");

        // transport 安装完成即主动注册，不等待 listener 回调；enabled 才注册。
        int bridgeCreated = install.indexOf("AmapFluidBridge bridge = new AmapFluidBridge(");
        int autoRegister = install.indexOf("bridge.registerTripReceiverWhenReady();");
        int listenerLookup = install.indexOf("Class<?> listener = Xp.findClass(");
        check(bridgeCreated >= 0 && autoRegister > bridgeCreated && autoRegister < listenerLookup,
                "transport install registers receiver before listener hooks");
        check(install.substring(Math.max(0, autoRegister - 80), autoRegister).contains("if (enabled)"),
                "automatic registration keeps enabled gate");
        check(receiverReady.contains("if (!enabled || tripReceiverRegistered || Build.VERSION.SDK_INT < 34)"),
                "receiver retry is enabled, idempotent and API gated");
        check(receiver.contains("if (tripReceiverRegistered || context == null || Build.VERSION.SDK_INT < 34)"),
                "registerTripReceiver remains idempotent and API gated");

        // 已有应用 Context 就立即尝试；未就绪时仅在主线程做有上限的延迟重试。
        int immediateAttempt = receiverReady.indexOf("registerTripReceiver(context);");
        int delayedAttempt = receiverReady.indexOf(
                "mainHandler.postDelayed(tripReceiverRetryTask, TRIP_RECEIVER_RETRY_MS);");
        check(receiverReady.contains("Context context = Targets.appContext();")
                        && immediateAttempt >= 0 && delayedAttempt > immediateAttempt,
                "receiver uses existing app context and retries only after immediate attempt");
        check(receiverReady.contains("tripReceiverRetryAttempt >= TRIP_RECEIVER_RETRY_MAX")
                        && receiverReady.contains("tripReceiverRetryAttempt++;")
                        && source.contains("TRIP_RECEIVER_RETRY_MAX = 24;")
                        && source.contains("TRIP_RECEIVER_RETRY_MS = 250L;"),
                "receiver retry count and delay are finite");
        for (String reflection : new String[]{"Class.forName", "getDeclaredMethod", "getMethod(",
                "getDeclaredField", "java.lang.reflect", "Xp.findClass"}) {
            check(!receiverReady.contains(reflection), "no new receiver reflection: " + reflection);
        }
        check(receiver.contains("getSentFromPackage()") && receiver.contains("getSentFromUid()")
                        && receiver.contains("getPackageUid(AMAP, 0)"),
                "sender package and uid verification remain");

        // listener 兜底仍保留，但必须早于 replay；同一实例成功一次后不再重复注册。
        String connected = section(install, "Xp.hookMethod(listener, \"onListenerConnected\"",
                "record(\"hooks posted=");
        int fallbackRegister = connected.indexOf("bridge.registerTripReceiver(service.getApplicationContext());");
        int replay = connected.indexOf("bridge.replayActiveNavigation(service, generation, 0);");
        check(fallbackRegister >= 0 && fallbackRegister < replay,
                "listener fallback registers receiver before replay");
        check(receiver.contains("tripReceiverRegistered = true;"),
                "successful receiver registration is recorded on instance");

        // 收到首个合法 TRANSIT 帧时记录无隐私指纹；后续 TRANSIT 不重复记录。
        check(receiver.contains("noteFirstTransitFrame(event);")
                        && receiver.indexOf("noteFirstTransitFrame(event);") < receiver.indexOf("queueFocus("),
                "first transit is noted on receipt before dispatch");
        check(firstTransit.contains("firstTransitFrame || event.type != AmapSceneSource.TRANSIT")
                        && firstTransit.contains("firstTransitFrame = true;")
                        && firstTransit.contains("record(\"amap_transit_first type=\" + event.type + \" end=\" + event.end);"),
                "first transit log contains only type and end");
        for (String privateField : new String[]{"event.title", "event.body", "event.details",
                "event.transitNodes", "event.transitIndex", "event.arrow", "event.meters",
                "event.seconds", "event.percent"}) {
            check(!firstTransit.contains(privateField), "first transit log excludes " + privateField);
        }

        // 失败不能因为结束帧或没有兼容通道而跳过有限重试。
        check(!publish.contains("if (t.end || post == null || remove == null) return;"),
                "retry skipped without compat channel");
        String failure = section(publish, "boolean firstFailure = nativePending == null;",
                "if (t.end) {");
        String startRetry = braceBlock(failure, "if (!t.end) {");
        check(failure.contains("nativePending = change;"), "failure keeps latest frame");
        check(failure.contains("if (nativeRetry.arm(now))"), "retry is armed before compat check");
        check(startRetry.contains("nativePending = change;")
                        && startRetry.contains("if (nativeRetry.arm(now))")
                        && startRetry.contains("mainHandler.postDelayed(nativeRetryTask, delay);"),
                "start retry and pending frame are inside non-end guard");
        int arm = failure.indexOf("if (nativeRetry.arm(now))");
        int pending = failure.indexOf("nativePending = change;");
        check(arm >= 0 && pending >= 0
                        && failure.indexOf("if (nativeRetry.arm(now))", arm + 1) < 0
                        && failure.indexOf("nativePending = change;", pending + 1) < 0,
                "end frames never arm or replace start retry");

        // 重试耗尽且无兼容通道：先返回，不清原生卡，不进入会锁死新帧的 compatFallback。
        int noCompat = failure.indexOf("if (post == null || remove == null) return;");
        int clear = failure.indexOf("NavigationDelegate.clear();");
        int fallback = failure.indexOf("compatFallback = true;");
        check(noCompat >= 0 && clear > noCompat && fallback > noCompat,
                "no channel exhaustion must return before clear/fallback");
        check(!failure.substring(0, noCompat).contains("NavigationDelegate.clear()"),
                "no clear before no-channel return");

        // 兼容回退只走专用公交卡；结束和轮次变化完整撤销兼容公交卡。
        check(failure.contains("compatTransitFallback = t.type == AmapSceneSource.TRANSIT && !t.end;"),
                "track transit compat fallback");
        String fallbackBranch = section(publish, "if (t.end) {", "} catch (ReflectiveOperationException");
        check(fallbackBranch.contains("if (t.type == AmapSceneSource.TRANSIT) {"),
                "transit branch exists");
        String transitBranch = section(fallbackBranch, "} else if (t.type == AmapSceneSource.TRANSIT) {",
                "} else {");
        check(transitBranch.contains("applyTripCard(t, null);"), "transit uses applyTripCard");
        check(!transitBranch.contains("applyNavigation("), "transit never uses drive navigation");
        check(!publish.contains("nativeTransit("), "publishNative never resets session via nativeTransit");
        check(publish.contains("if (compatTransitFallback) withdrawTrip(TRANSIT_CARD_ID, true);"),
                "round change withdraws compat transit card");
        String endBranch = section(fallbackBranch, "if (t.end) {", "} else if (t.type == AmapSceneSource.TRANSIT)");
        check(endBranch.contains("withdrawTrip(TRANSIT_CARD_ID, true);"),
                "transit end withdraws compat transit card");

        // 驾驶分支保留。
        String driveBranch = braceBlock(fallbackBranch, "} else {");
        check(driveBranch.contains("applyNavigation(NATIVE_DRIVE_KEY"), "drive compat preserved");

        // 原生发布始终优先，失败后才进入兼容回退。
        int localPublish = publish.indexOf("if (!compatFallback) {");
        int delegate = publish.indexOf("NavigationDelegate.publish(");
        int fallbackAssign = publish.indexOf("compatFallback = true;");
        check(localPublish >= 0 && delegate > localPublish && fallbackAssign > delegate,
                "NavigationDelegate.publish stays first");
        System.out.println("AmapNativePublishRegressionTest checks=" + checks);
    }
}
