package dev.ohealth.bridge.fluid;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;
import com.oplus.seedling.sdk.seedling.EngineTreeNodeData;

import static dev.ohealth.bridge.miums.TaobaoStandardTreeTest.child;
import static dev.ohealth.bridge.miums.TaobaoStandardTreeTest.render;

/** Sanitized Taobao flash-sale focus structure and custom UPK contract. */
public final class TaobaoSeedlingTest {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("taobao check " + (checks + 1));
        checks++;
    }

    private static FocusData parse(JSONObject payload) {
        return HyperOsFocusParser.parsePayload(payload.toString(),
                TaobaoSeedlingData.PACKAGE_NAME, null, null, null);
    }

    // 从通知 JSON 到 Standard SDK 节点，避免只验证手工拼装的 FocusData。
    private static JSONObject testIslandPayload() throws Exception {
        JSONObject base = new JSONObject().put("title", "预计<font color='#FFF'>5分钟</font>后可送出")
                .put("content", "骑士已到店").put("subContent", "请留意电话");
        JSONObject big = new JSONObject()
                .put("imageTextInfoLeft", new JSONObject().put("textInfo",
                        new JSONObject().put("title", "骑士到店")))
                .put("imageTextInfoRight", new JSONObject().put("textInfo",
                        new JSONObject().put("title", "12:21").put("content", "送达")));
        JSONObject island = new JSONObject().put("bigIslandArea", big);
        JSONObject v2 = new JSONObject().put("business", "food_delivery").put("baseInfo", base)
                .put("param_island", island).put("progressInfo", new JSONObject().put("progress", 50));
        JSONObject payload = new JSONObject().put("scene", "foodDelivery").put("param_v2", v2);
        FocusData original = parse(payload);
        check(original != null && original.isFoodDelivery());
        original.brandName = "测试品牌";
        TaobaoSeedlingData.Result result = TaobaoSeedlingData.buildPrivate(original, null, "key", 1L);
        check(result != null && !result.ended);
        EngineTreeNodeData tree = render(result.json);
        check("骑士到店".equals(child(tree, "B").props.get("text")));
        check("12:21".equals(child(tree, "B0").props.get("text")));
        check("预计5分钟后可送出".equals(child(tree, "B1").props.get("text")));
        check("骑士已到店 · 请留意电话 · 测试品牌".equals(child(tree, "C1").props.get("text")));
        check("骑士已到店 · 请留意电话 · 测试品牌".equals(child(tree, "C2").props.get("text")));
        check("2".equals(child(tree, "D13").props.get("current-step")));
        check("0".equals(child(tree, "D13").props.get("percent")));
        check(child(tree, "D12") != null && "image".equals(child(tree, "D12").type));
        check("assets/images/taobao_progress_rider.png".equals(
                child(tree, "D12").props.get("src")));
        JSONObject sample = new JSONObject(result.json).getJSONObject("ui_data");
        check("测试品牌".equals(sample.getString("brandName")));
        check("50%".equals(sample.getString("progressText")));
        FocusData old = new FocusData();
        old.scene = "foodDelivery";
        old.subTitle = "旧状态";
        check(result.fingerprint.equals(TaobaoSeedlingData.buildPrivate(original, old, "key", 2L).fingerprint));

        v2.remove("param_island");
        v2.remove("progressInfo");
        payload.put("progress", 10);
        tree = render(TaobaoSeedlingData.buildPrivate(parse(payload), null, "key", 3L).json);
        check("".equals(child(tree, "B0").props.get("text")));
        check("1".equals(child(tree, "D13").props.get("current-step")));
        check("20".equals(child(tree, "D13").props.get("percent")));
        base.put("content", "预计12：35送达");
        tree = render(TaobaoSeedlingData.buildPrivate(parse(payload), null, "key", 4L).json);
        check("12:35".equals(child(tree, "B0").props.get("text")));

        v2.remove("baseInfo");
        payload.remove("progress");
        payload.remove("scene");
        payload.put("param_island", island);
        tree = render(TaobaoSeedlingData.buildPrivate(parse(payload), null, "key", 5L).json);
        check("骑士到店".equals(child(tree, "B").props.get("text")));
        check("12:21".equals(child(tree, "B0").props.get("text")));
        check("骑士到店".equals(child(tree, "B1").props.get("text")));
        check("12:21送达".equals(child(tree, "C1").props.get("text")));
        check("12:21送达".equals(child(tree, "C2").props.get("text")));
        check(child(tree, "D13") == null);
        big.remove("imageTextInfoRight");
        tree = render(TaobaoSeedlingData.buildPrivate(parse(payload), null, "key", 6L).json);
        check("骑士到店".equals(child(tree, "B").props.get("text")));
        check("".equals(child(tree, "B0").props.get("text")));
        v2.put("business", "logistics").put("baseInfo", new JSONObject().put("title", "快递配送中"));
        check(TaobaoSeedlingData.buildPrivate(parse(payload), null, "key", 7L) == null);
        return sample;
    }

    private static void testDeliveryShopAndProgressText() throws Exception {
        // 与真机的字段结构一致，店名、时间均为合成数据。没有手工设置 brandName。
        JSONObject base = new JSONObject().put("type", 2)
                .put("title", "预计<font color='#0FAD50'>12:36</font>送达")
                .put("content", "骑士已接单").put("subContent", "小巷食堂(示例店)");
        JSONObject big = new JSONObject().put("imageTextInfoLeft", new JSONObject()
                .put("textInfo", new JSONObject().put("title", "骑士接单")))
                .put("textInfo", new JSONObject().put("title", "12:36").put("content", "送达"));
        JSONObject v2 = new JSONObject().put("baseInfo", base).put("business", "food_delivery")
                .put("param_island", new JSONObject().put("bigIslandArea", big))
                .put("progressInfo", new JSONObject().put("progress", 35));
        JSONObject payload = new JSONObject().put("scene", "foodDelivery").put("param_v2", v2);
        FocusData focus = parse(payload);
        check("小巷食堂".equals(focus.brandName));
        TaobaoSeedlingData.Result result = TaobaoSeedlingData.buildPrivate(focus, null, "test", 8L);
        JSONObject ui = new JSONObject(result.json).getJSONObject("ui_data");
        check("小巷食堂".equals(ui.getString("brandName")));
        check("骑士已接单 · 小巷食堂(示例店)".equals(ui.getString("subtitle")));
        EngineTreeNodeData tree = render(result.json);
        check("骑士接单".equals(child(tree, "B").props.get("text")));
        check("预计12:36送达".equals(child(tree, "B1").props.get("text")));
        check("12:36".equals(child(tree, "B0").props.get("text")));
        check("骑士已接单 · 小巷食堂(示例店)".equals(child(tree, "C1").props.get("text")));
        check("骑士已接单 · 小巷食堂(示例店)".equals(child(tree, "C2").props.get("text")));
        check(child(tree, "D12") != null && "70".equals(child(tree, "D13").props.get("percent")));
        // Full-title delivery card (sanitized)
        base.put("title", "骑士正在店内取货，请耐心等待")
                .put("content", "骑士已到店")
                .put("subContent", "青禾茶饮(示例店)");
        big.getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").put("title", "骑士到店");
        v2.getJSONObject("progressInfo").put("progress", 50);
        EngineTreeNodeData fullTree = render(TaobaoSeedlingData.buildPrivate(parse(payload), null, "test", 9L).json);
        check("骑士到店".equals(child(fullTree, "B").props.get("text")));
        check("骑士正在店内取货，请耐心等待".equals(child(fullTree, "B1").props.get("text")));
        check("骑士已到店 · 青禾茶饮(示例店)".equals(child(fullTree, "C1").props.get("text")));
        check("骑士已到店 · 青禾茶饮(示例店)".equals(child(fullTree, "C2").props.get("text")));
        check(child(fullTree, "D12") != null
                && "2".equals(child(fullTree, "D13").props.get("current-step"))
                && "0".equals(child(fullTree, "D13").props.get("percent")));
        base.put("title", "预计<font color='#0FAD50'>12:36</font>送达")
                .put("content", "骑士已接单");
        big.getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").put("title", "骑士接单");
        v2.getJSONObject("progressInfo").put("progress", 35);
        base.put("subContent", "青禾茶饮（中心店）");
        check("青禾茶饮".equals(parse(payload).brandName));
        base.put("subContent", "橙子面馆");
        check("橙子面馆".equals(parse(payload).brandName));
        for (String other : new String[]{"请留意电话", "订单尾号 1234", "骑士已取货",
                "预计12:36送达", "放在门口", "取餐码1234", "剩余3分钟", ""}) {
            base.put("subContent", other);
            check(parse(payload).brandName.isEmpty());
        }
        base.put("subContent", "山间茶社").put("shopName", "指定商家（示例店）");
        check("指定商家".equals(parse(payload).brandName));
        JSONObject otherApp = new JSONObject(payload.toString());
        check(!"指定商家".equals(HyperOsFocusParser.parsePayload(otherApp.toString(),
                "com.example.delivery", null, null, null).brandName));
    }

    private static void testWatchGradientGuardAndWiring() throws Exception {
        check(TaobaoSeedlingChannel.shouldApplyWatchGradient(
                "536878642", "com.taobao.taobao", "", false, false));
        check(TaobaoSeedlingChannel.shouldApplyWatchGradient(
                "", "com.taobao.taobao", "center:common", false, false));
        check(TaobaoSeedlingChannel.shouldApplyWatchGradient(
                "", "com.taobao.taobao", "", true, false));
        check(!TaobaoSeedlingChannel.shouldApplyWatchGradient(
                "536878642", "com.taobao.taobao", "center:common", true, true));
        check(!TaobaoSeedlingChannel.shouldApplyWatchGradient(
                "", "com.taobao.taobao", "center:logistics", false, false));
        check(!TaobaoSeedlingChannel.shouldApplyWatchGradient(
                "", "com.autonavi.minimap", "center:common", true, false));

        String hookEntry = new String(Files.readAllBytes(Paths.get(
                "src/dev/ohealth/bridge/HookEntry.java")), StandardCharsets.UTF_8);
        check(hookEntry.contains("dev.ohealth.bridge.fluid.TaobaoSeedlingChannel.install(cl, this);"));

        String channel = new String(Files.readAllBytes(Paths.get(
                "src/dev/ohealth/bridge/fluid/TaobaoSeedlingChannel.java")), StandardCharsets.UTF_8);
        check(channel.contains("NavigationTransport.registerModifier("));
        check(channel.contains("OHealthCompat.resolveConvertFluidNew(cl)"));
        check(channel.contains("data.putInt(\"F1_COLOR\", TaobaoStandardTree.BG_COLOR_START);"));
        check(channel.contains("data.putInt(\"F1_COLOR_START\", TaobaoStandardTree.BG_COLOR_START);"));
        check(channel.contains("data.putInt(\"F1_COLOR_END\", TaobaoStandardTree.BG_COLOR_END);"));
    }

    public static void main(String[] args) throws Exception {
        testWatchGradientGuardAndWiring();
        testDeliveryShopAndProgressText();
        JSONObject sample = testIslandPayload();
        FocusData focus = new FocusData();
        focus.title = "预计5分钟后可送出";
        focus.subTitle = "订单尾号 8152";
        focus.islandLeftText = "骑士到店";
        focus.islandRightText = "12:21 送达";
        focus.progress = 50;
        focus.scene = "foodDelivery";
        focus.brandName = "测试品牌";
        check(focus.isFoodDelivery());
        TaobaoSeedlingData.Result first = TaobaoSeedlingData.build(focus, "taobao|key-A", 100L);
        check(first != null && !first.ended);
        JSONObject root = new JSONObject(first.json);
        JSONObject ui = root.getJSONObject("ui_data");
        JSONObject options = root.getJSONObject("options");
        check("预计5分钟后可送出".equals(ui.getString("title")));
        check("订单尾号 8152".equals(ui.getString("subtitle")));
        check("骑士到店".equals(ui.getString("status")));
        check("测试品牌".equals(ui.getString("brandName")));
        check("12:21".equals(ui.getString("eta")));
        check(ui.getInt("progress") == 50);
        check(!ui.getBoolean("ended"));
        check("骑士到店 · 12:21送达 · 50%".equals(ui.getString("detail")));
        check("pages/index".equals(options.getString("pageId")));
        check("com.taobao.taobao".equals(options.getString("dataSourcePkgName")));
        check(root.getLong("timestamp") == 100L);

        FocusData unknown = new FocusData();
        unknown.title = "骑士已到店";
        unknown.islandLeftText = "骑士到店";
        unknown.islandRightText = "12:21送达";
        unknown.progress = -1;
        unknown.scene = "foodDelivery";
        TaobaoSeedlingData.Result unknownResult =
                TaobaoSeedlingData.build(unknown, "key-B", 200L);
        JSONObject unknownUi = new JSONObject(unknownResult.json).getJSONObject("ui_data");
        check(unknownUi.getInt("progress") == -1);
        check("骑士到店 · 12:21送达".equals(unknownUi.getString("detail")));
        check(!unknownUi.getString("detail").contains("-1"));
        check("".equals(unknownUi.getString("brandName")));
        EngineTreeNodeData unknownTree = render(unknownResult.json);
        check("骑士已到店".equals(child(unknownTree, "B1").props.get("text")));
        check("12:21送达".equals(child(unknownTree, "C1").props.get("text")));
        check("12:21送达".equals(child(unknownTree, "C2").props.get("text")));
        check(child(unknownTree, "D12") == null && child(unknownTree, "D13") == null);

        FocusData delivered = new FocusData();
        delivered.title = "已送达";
        delivered.islandLeftText = "已送达";
        delivered.islandRightText = "12:21送达";
        delivered.progress = 100;
        delivered.scene = "foodDelivery";
        TaobaoSeedlingData.Result deliveredResult =
                TaobaoSeedlingData.build(delivered, "key-C", 300L);
        check(deliveredResult != null && !deliveredResult.ended);
        check(TaobaoSeedlingData.isDelivered(delivered, 100));
        JSONObject deliveredUi = new JSONObject(deliveredResult.json).getJSONObject("ui_data");
        check(!deliveredUi.getBoolean("ended") && deliveredUi.getInt("progress") == 100);
        check("已送达".equals(deliveredUi.getString("detail")));
        FocusData cancelled = new FocusData();
        cancelled.cancelled = true;
        cancelled.scene = "foodDelivery";
        check(TaobaoSeedlingData.build(cancelled, "key-D", 400L).ended);
        check(!TaobaoSeedlingData.build(focus, "taobao|key-A", 100L).fingerprint
                .equals(TaobaoSeedlingData.build(focus, "taobao|key-B", 100L).fingerprint));
        FocusData notDelivery = new FocusData();
        notDelivery.title = "普通通知";
        notDelivery.progress = 10;
        check(!notDelivery.isFoodDelivery());
        check(!TaobaoSeedlingData.isTerminalText("订单可取消"));
        check(!TaobaoSeedlingData.isTerminalText("申请退款"));
        check(!TaobaoSeedlingData.isTerminalText("部分退款"));
        check(!TaobaoSeedlingData.isTerminalText("部分退款成功，骑士正在配送"));
        check(!TaobaoSeedlingData.isTerminalText("订单取消申请中"));
        check(!TaobaoSeedlingData.isTerminalText("已取消退款申请"));
        check(TaobaoSeedlingData.isTerminalText("订单已取消"));
        check(TaobaoSeedlingData.isTerminalText("全额退款成功"));
        FakePublisher fake = new FakePublisher();
        TaobaoSeedlingPolicy<String> policy = new TaobaoSeedlingPolicy<String>(fake);
        fake.next = TaobaoSeedlingPolicy.PUBLISHED;
        check(policy.handleFlash("taobao|order-A", 100L,
                new TaobaoSeedlingPolicy.Frame<String>("A50", "A50", false)));
        check("taobao|order-A".equals(policy.activeKeyForTests()));
        check(fake.published.equals(Arrays.asList("A50"))
                && "taobao|order-A".equals(fake.lastKey));
        // Replaying the same valid snapshot is a fingerprint dedup, not republish.
        policy.handleFlash("taobao|order-A", 101L,
                new TaobaoSeedlingPolicy.Frame<String>("A50", "A50", false));
        check(fake.published.size() == 1);
        // Same key, new state must refresh even without a reconnect.
        policy.handleFlash("taobao|order-A", 102L,
                new TaobaoSeedlingPolicy.Frame<String>("A75", "A75", false));
        check(fake.published.size() == 2 && "A75".equals(fake.lastData));
        // Same key, older snapshot (including terminal cancel) cannot regress.
        policy.handleFlash("taobao|order-A", 101L,
                new TaobaoSeedlingPolicy.Frame<String>("A50", "A50", false));
        check(fake.published.size() == 2 && "A75".equals(fake.lastData));
        // An older terminal snapshot of the same key cannot end the live card.
        policy.handleFlash("taobao|order-A", 101L,
                new TaobaoSeedlingPolicy.Frame<String>("A-end-old", "A-end-old", true));
        check(fake.published.size() == 2 && "A75".equals(fake.lastData));
        // Same timestamp with a real state change is still accepted.
        FakePublisher equalFake = new FakePublisher();
        equalFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        TaobaoSeedlingPolicy<String> equalPolicy =
                new TaobaoSeedlingPolicy<String>(equalFake);
        equalPolicy.handleFlash("taobao|order-E", 500L,
                new TaobaoSeedlingPolicy.Frame<String>("E50", "E50", false));
        equalPolicy.handleFlash("taobao|order-E", 500L,
                new TaobaoSeedlingPolicy.Frame<String>("E60", "E60", false));
        check(equalFake.published.size() == 2 && "E60".equals(equalFake.lastData));

        // New order B: publish returns false, fake native cache is still pending.
        fake.next = TaobaoSeedlingPolicy.PENDING;
        policy.handleFlash("taobao|order-B", 200L,
                new TaobaoSeedlingPolicy.Frame<String>("B10", "B10", false));
        long pendingB = policy.pendingVersion();
        check(pendingB > 0L && "taobao|order-B".equals(policy.activeKeyForTests()));
        check(fake.pendingWrite && "taobao|order-B".equals(fake.lastKey));
        int attemptsBeforeDuplicate = fake.published.size();
        policy.handleFlash("taobao|order-B", 200L,
                new TaobaoSeedlingPolicy.Frame<String>("B10", "B10", false));
        check(policy.pendingVersion() == pendingB
                && fake.published.size() == attemptsBeforeDuplicate);
        // Removing old A must neither clear B nor cancel B's pending retry.
        policy.remove("taobao|order-A");
        check(fake.clears == 0 && policy.pendingVersion() == pendingB);
        // A stale event cannot win the single slot.
        policy.handleFlash("taobao|order-A", 100L,
                new TaobaoSeedlingPolicy.Frame<String>("A-older", "A-older", false));
        check("taobao|order-B".equals(policy.activeKeyForTests())
                && fake.published.size() == 3);
        fake.next = TaobaoSeedlingPolicy.PUBLISHED;
        check(!policy.retryPending(pendingB));
        check(policy.pendingVersion() == 0L && !fake.pendingWrite);
        check("taobao|order-B".equals(policy.activeKeyForTests()));
        policy.remove("taobao|order-B");
        check(fake.clears == 1 && fake.pendingWrite == false);
        check(policy.activeKeyForTests() == null);
        // After B was removed, an older A still cannot resurrect in the slot.
        int beforeOldReplay = fake.published.size();
        policy.handleFlash("taobao|order-A", 100L,
                new TaobaoSeedlingPolicy.Frame<String>("A-older", "A-older", false));
        check(policy.activeKeyForTests() == null
                && fake.published.size() == beforeOldReplay);
        // Replay confirms B disappeared: drop its pending state and let the
        // still-active older A be selected again.
        fake.next = TaobaoSeedlingPolicy.PUBLISHED;
        policy.reconcileReplay(Arrays.asList("taobao|order-A"));
        // B was already removed by its notification callback, so the slot was
        // empty; reconcile only has to reset the ordering floor and does not
        // need to clear the slot a second time.
        check(fake.clears == 1);
        policy.handleFlash("taobao|order-A", 100L,
                new TaobaoSeedlingPolicy.Frame<String>("A80", "A80", false));
        check("taobao|order-A".equals(policy.activeKeyForTests())
                && "A80".equals(fake.lastData));
        // A genuinely newer order can still use the slot.
        fake.next = TaobaoSeedlingPolicy.PUBLISHED;
        policy.handleFlash("taobao|order-C", 300L,
                new TaobaoSeedlingPolicy.Frame<String>("C50", "C50", false));
        check("taobao|order-C".equals(policy.activeKeyForTests()));

        // Removing the pending owner cancels retry and clears its queued write.
        FakePublisher cancelFake = new FakePublisher();
        TaobaoSeedlingPolicy<String> cancelPolicy =
                new TaobaoSeedlingPolicy<String>(cancelFake);
        cancelFake.next = TaobaoSeedlingPolicy.PENDING;
        cancelPolicy.handleFlash("taobao|order-B", 200L,
                new TaobaoSeedlingPolicy.Frame<String>("B10", "B10", false));
        long canceledVersion = cancelPolicy.pendingVersion();
        cancelPolicy.remove("taobao|order-B");
        int sentBefore = cancelFake.published.size();
        cancelFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        check(!cancelPolicy.retryPending(canceledVersion));
        check(cancelFake.published.size() == sentBefore
                && cancelFake.clears == 1 && !cancelFake.pendingWrite);
        // Cancel without scene/lost focus/privacy use the same exact-owner path.
        check(cancelPolicy.handleLost("taobao|order-B", 200L) == false);
        cancelPolicy.handleFlash("taobao|order-D", 400L,
                new TaobaoSeedlingPolicy.Frame<String>("D50", "D50", false));
        int clearsBeforeLost = cancelFake.clears;
        check(cancelPolicy.handleLost("taobao|order-D", 399L));
        check(cancelFake.clears == clearsBeforeLost
                && "taobao|order-D".equals(cancelPolicy.activeKeyForTests()));
        check(cancelPolicy.handleLost("taobao|order-D", 400L));
        check(cancelFake.clears == clearsBeforeLost + 1
                && cancelPolicy.activeKeyForTests() == null);
        check(!cancelPolicy.handleLost("taobao|other", 999L));

        // Retry budget is finite; duplicates above joined the same pending.
        FakePublisher limitFake = new FakePublisher();
        TaobaoSeedlingPolicy<String> limitPolicy =
                new TaobaoSeedlingPolicy<String>(limitFake);
        limitPolicy.handleFlash("taobao|order-F", 600L,
                new TaobaoSeedlingPolicy.Frame<String>("F50", "F50", false));
        long limitVersion = limitPolicy.pendingVersion();
        for (int i = 1; i < TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS; i++) {
            check(limitPolicy.retryPending(limitVersion));
        }
        check(!limitPolicy.retryPending(limitVersion));
        check(limitPolicy.pendingVersion() == 0L
                && limitFake.published.size() == TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS + 1);

        // Duplicate pending callbacks interleaved with retries must not reset
        // the attempt budget (otherwise the queue could retry forever).
        FakePublisher dupLimitFake = new FakePublisher();
        TaobaoSeedlingPolicy<String> dupLimitPolicy =
                new TaobaoSeedlingPolicy<String>(dupLimitFake);
        dupLimitPolicy.handleFlash("taobao|order-G", 700L,
                new TaobaoSeedlingPolicy.Frame<String>("G50", "G50", false));
        long dupVersion = dupLimitPolicy.pendingVersion();
        for (int i = 1; i < TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS; i++) {
            dupLimitPolicy.handleFlash("taobao|order-G", 700L,
                    new TaobaoSeedlingPolicy.Frame<String>("G50", "G50", false));
            check(dupLimitPolicy.pendingVersion() == dupVersion);
            check(dupLimitPolicy.retryPending(dupVersion));
        }
        dupLimitPolicy.handleFlash("taobao|order-G", 700L,
                new TaobaoSeedlingPolicy.Frame<String>("G50", "G50", false));
        check(!dupLimitPolicy.retryPending(dupVersion));
        check(dupLimitPolicy.pendingVersion() == 0L);

        // A newer state for the same key replaces the old queued frame instead
        // of joining its fingerprint/attempt budget.
        FakePublisher replaceFake = new FakePublisher();
        TaobaoSeedlingPolicy<String> replacePolicy =
                new TaobaoSeedlingPolicy<String>(replaceFake);
        replacePolicy.handleFlash("taobao|order-H", 800L,
                new TaobaoSeedlingPolicy.Frame<String>("H10", "H10", false));
        long oldHVersion = replacePolicy.pendingVersion();
        replacePolicy.handleFlash("taobao|order-H", 801L,
                new TaobaoSeedlingPolicy.Frame<String>("H20", "H20", false));
        long newHVersion = replacePolicy.pendingVersion();
        check(newHVersion > 0L && newHVersion != oldHVersion);
        check(replaceFake.pendingWrite && "H20".equals(replaceFake.lastData));
        // Old snapshot/old pending version cannot win after the newer state.
        replacePolicy.handleFlash("taobao|order-H", 800L,
                new TaobaoSeedlingPolicy.Frame<String>("H10", "H10", false));
        check("H20".equals(replaceFake.lastData)
                && replacePolicy.pendingVersion() == newHVersion);
        replaceFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        check(!replacePolicy.retryPending(oldHVersion));
        check("H20".equals(replaceFake.lastData)
                && replacePolicy.pendingVersion() == newHVersion);
        check(!replacePolicy.retryPending(newHVersion));
        check(replacePolicy.pendingVersion() == 0L);

        // A newer snapshot that returns to the last published state must also
        // supersede an older queued state, not just clear the policy's pending.
        FakePublisher revertFake = new FakePublisher();
        revertFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        TaobaoSeedlingPolicy<String> revertPolicy =
                new TaobaoSeedlingPolicy<String>(revertFake);
        revertPolicy.handleFlash("taobao|order-R", 900L,
                new TaobaoSeedlingPolicy.Frame<String>("R10", "R10", false));
        revertFake.next = TaobaoSeedlingPolicy.PENDING;
        revertPolicy.handleFlash("taobao|order-R", 901L,
                new TaobaoSeedlingPolicy.Frame<String>("R20", "R20", false));
        long oldRVersion = revertPolicy.pendingVersion();
        revertPolicy.handleFlash("taobao|order-R", 902L,
                new TaobaoSeedlingPolicy.Frame<String>("R10", "R10", false));
        check("R10".equals(revertFake.lastData));
        check(revertPolicy.pendingVersion() != 0L
                && revertPolicy.pendingVersion() != oldRVersion);
        revertFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        check(!revertPolicy.retryPending(oldRVersion));
        check("R10".equals(revertFake.lastData));
        check(!revertPolicy.retryPending(revertPolicy.pendingVersion()));
        check(revertPolicy.pendingVersion() == 0L);

        // A fresh replay where the active owner vanished clears the slot and
        // permits an earlier still-active order to be selected again.
        FakePublisher goneFake = new FakePublisher();
        goneFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        TaobaoSeedlingPolicy<String> gonePolicy =
                new TaobaoSeedlingPolicy<String>(goneFake);
        gonePolicy.handleFlash("taobao|order-old", 100L,
                new TaobaoSeedlingPolicy.Frame<String>("old-50", "old-50", false));
        gonePolicy.handleFlash("taobao|order-new", 200L,
                new TaobaoSeedlingPolicy.Frame<String>("new-60", "new-60", false));
        check("taobao|order-new".equals(gonePolicy.activeKeyForTests()));
        int goneClears = goneFake.clears;
        gonePolicy.reconcileReplay(Arrays.asList("taobao|order-old"));
        check(goneFake.clears == goneClears + 1
                && gonePolicy.activeKeyForTests() == null);
        gonePolicy.handleFlash("taobao|order-old", 100L,
                new TaobaoSeedlingPolicy.Frame<String>("old-80", "old-80", false));
        check("taobao|order-old".equals(gonePolicy.activeKeyForTests())
                && "old-80".equals(goneFake.lastData));

        // Non-terminal after-sales wording stays live even at progress 100.
        FocusData partialRefund = new FocusData();
        partialRefund.title = "部分退款成功，骑士正在配送";
        partialRefund.progress = 100;
        partialRefund.scene = "foodDelivery";
        check(!TaobaoSeedlingData.isEnded(partialRefund, 100)
                && !TaobaoSeedlingData.isDelivered(partialRefund, 100));
        FocusData cancelPending = new FocusData();
        cancelPending.title = "订单取消申请中";
        cancelPending.progress = 100;
        check(!TaobaoSeedlingData.isEnded(cancelPending, 100)
                && !TaobaoSeedlingData.isDelivered(cancelPending, 100));
        FocusData refundCancelled = new FocusData();
        refundCancelled.title = "已取消退款申请";
        refundCancelled.progress = 100;
        check(!TaobaoSeedlingData.isEnded(refundCancelled, 100)
                && !TaobaoSeedlingData.isDelivered(refundCancelled, 100));
        // An explicit delivered state overrides ancillary after-sales wording,
        // stays visible on the watch (ended=false), and snaps progress to 100%.
        FocusData deliveredRefund = new FocusData();
        deliveredRefund.title = "已送达";
        deliveredRefund.subTitle = "申请退款";
        deliveredRefund.progress = 50;
        deliveredRefund.scene = "foodDelivery";
        check(!TaobaoSeedlingData.isEnded(deliveredRefund, 50)
                && TaobaoSeedlingData.isDelivered(deliveredRefund, 50));
        TaobaoSeedlingData.Result deliveredRefundRes =
                TaobaoSeedlingData.build(deliveredRefund, "key-del-refund", 500L);
        JSONObject deliveredRefundUi = new JSONObject(deliveredRefundRes.json).getJSONObject("ui_data");
        check(!deliveredRefundRes.ended && deliveredRefundUi.getInt("progress") == 100);
        FocusData completedPartialRefund = new FocusData();
        completedPartialRefund.title = "订单已完成";
        completedPartialRefund.subTitle = "部分退款成功";
        completedPartialRefund.progress = 100;
        check(!TaobaoSeedlingData.isEnded(completedPartialRefund, 100)
                && TaobaoSeedlingData.isDelivered(completedPartialRefund, 100));
        FocusData signedRefundCancelled = new FocusData();
        signedRefundCancelled.title = "已签收";
        signedRefundCancelled.subContent = "已取消退款申请";
        signedRefundCancelled.progress = 30;
        check(!TaobaoSeedlingData.isEnded(signedRefundCancelled, 30)
                && TaobaoSeedlingData.isDelivered(signedRefundCancelled, 30));
        // Delivered without progress must not fabricate a progress bar.
        FocusData deliveredNoProg = new FocusData();
        deliveredNoProg.title = "已送达";
        deliveredNoProg.progress = -1;
        deliveredNoProg.scene = "foodDelivery";
        check(new JSONObject(TaobaoSeedlingData.build(deliveredNoProg, "key-del-noprog", 501L).json)
                .getJSONObject("ui_data").getInt("progress") == -1);
        // True cancellations and full refunds keep 3-second short terminal TTL.
        FocusData cancelText = new FocusData();
        cancelText.title = "订单已取消";
        cancelText.scene = "foodDelivery";
        check(TaobaoSeedlingData.isEnded(cancelText, 20)
                && TaobaoSeedlingData.build(cancelText, "key-cancel-txt", 502L).ended);
        FocusData fullRefund = new FocusData();
        fullRefund.title = "全额退款成功";
        fullRefund.scene = "foodDelivery";
        check(TaobaoSeedlingData.isEnded(fullRefund, 100)
                && TaobaoSeedlingData.build(fullRefund, "key-full-refund", 503L).ended);
        // Refund prose is not delivery evidence, even at 100%.
        check(!TaobaoSeedlingData.isTerminalText("部分退款已完成，骑士仍在配送"));
        check(!TaobaoSeedlingData.isTerminalText("订单完成后可申请退款"));
        check(!TaobaoSeedlingData.isTerminalText("订单已完成后可申请退款"));
        check(!TaobaoSeedlingData.isTerminalText("配送完成后可申请退款"));
        FocusData refundProse = new FocusData();
        refundProse.title = "部分退款已完成，骑士仍在配送";
        refundProse.progress = 100;
        refundProse.scene = "foodDelivery";
        check(!TaobaoSeedlingData.isEnded(refundProse, 100)
                && !TaobaoSeedlingData.isDelivered(refundProse, 100));
        FocusData conditionalRefund = new FocusData();
        conditionalRefund.title = "订单完成后可申请退款";
        conditionalRefund.progress = 100;
        conditionalRefund.scene = "foodDelivery";
        check(!TaobaoSeedlingData.isEnded(conditionalRefund, 100)
                && !TaobaoSeedlingData.isDelivered(conditionalRefund, 100));

        // PRIVATE shows the same original focus details as a visible flash
        // notification; no publicVersion is required.  The fixtures are
        // synthetic and contain no real notification text.
        FocusData privateFlash = new FocusData();
        privateFlash.title = "预计5分钟后可送出";
        privateFlash.subTitle = "骑士已到店";
        privateFlash.content = "合成私有详情：放门口";
        privateFlash.subContent = "合成补充说明";
        privateFlash.islandLeftText = "骑士到店";
        privateFlash.islandRightText = "12:21";
        privateFlash.progress = 50;
        privateFlash.scene = "foodDelivery";
        privateFlash.brandName = "私有品牌";
        TaobaoSeedlingData.Result privateResult = TaobaoSeedlingData.buildPrivate(
                privateFlash, null, "taobao|private", 700L);
        check(privateResult != null && !privateResult.ended);
        JSONObject privateUi = new JSONObject(privateResult.json).getJSONObject("ui_data");
        check("预计5分钟后可送出".equals(privateUi.getString("title")));
        check("骑士已到店 · 合成私有详情：放门口 · 合成补充说明".equals(privateUi.getString("subtitle")));
        check("骑士到店".equals(privateUi.getString("status")));
        check("私有品牌".equals(privateUi.getString("brandName")));
        check("12:21".equals(privateUi.getString("eta")));
        check("12:21送达".equals(privateUi.getString("etaText")));
        check(privateUi.getInt("progress") == 50);
        check("预计5分钟后可送出".equals(privateUi.getString("primaryInfo")));
        check("12:21送达 · 进度 50%".equals(privateUi.getString("secondaryInfo")));
        check("骑士到店 · 12:21送达 · 50%".equals(privateUi.getString("detail")));

        FocusData privateContent = new FocusData();
        privateContent.subTitle = "预计5分钟后可送出";
        privateContent.content = "骑士已到店";
        privateContent.islandLeftText = "骑士到店";
        privateContent.islandRightText = "12:21";
        privateContent.progress = 50;
        privateContent.scene = "foodDelivery";
        JSONObject contentUi = new JSONObject(TaobaoSeedlingData.buildPrivate(
                privateContent, null, "taobao|content", 700L).json)
                .getJSONObject("ui_data");
        check("骑士已到店".equals(contentUi.getString("title")));
        check("预计5分钟后可送出".equals(contentUi.getString("subtitle")));
        FocusData privateSubContent = new FocusData();
        privateSubContent.subContent = "合成补充详情";
        privateSubContent.islandLeftText = "骑士到店";
        privateSubContent.islandRightText = "12:21";
        privateSubContent.progress = 50;
        privateSubContent.scene = "foodDelivery";
        JSONObject subContentUi = new JSONObject(TaobaoSeedlingData.buildPrivate(
                privateSubContent, null, "taobao|subcontent", 700L).json)
                .getJSONObject("ui_data");
        check("合成补充详情".equals(subContentUi.getString("subtitle")));

        // A same-key newer private frame replaces all visible details.
        privateFlash.title = "预计8分钟后可送出";
        privateFlash.subTitle = "骑士已取货";
        privateFlash.islandLeftText = "骑士已取货";
        privateFlash.islandRightText = "12:31";
        privateFlash.progress = 60;
        TaobaoSeedlingData.Result updated = TaobaoSeedlingData.buildPrivate(
                privateFlash, null, "taobao|private", 701L);
        JSONObject updatedUi = new JSONObject(updated.json).getJSONObject("ui_data");
        check("预计8分钟后可送出".equals(updatedUi.getString("title")));
        check("骑士已取货 · 合成私有详情：放门口 · 合成补充说明".equals(updatedUi.getString("subtitle")));
        check("骑士已取货".equals(updatedUi.getString("status")));
        check("12:31".equals(updatedUi.getString("eta")));
        check(updatedUi.getInt("progress") == 60);
        check(!privateResult.fingerprint.equals(updated.fingerprint));

        FocusData publicOld = new FocusData();
        publicOld.title = "公开旧标题";
        publicOld.subTitle = "公开旧副标题";
        publicOld.islandLeftText = "配送中";
        publicOld.islandRightText = "12:00";
        publicOld.progress = 40;
        publicOld.scene = "foodDelivery";
        publicOld.brandName = "公开品牌";
        final FocusData stalePublic = publicOld;
        FocusData privateFallback = new FocusData();
        privateFallback.title = "私有新标题";
        privateFallback.islandLeftText = "骑士已取货";
        privateFallback.progress = 60;
        privateFallback.scene = "foodDelivery";
        TaobaoSeedlingData.Result fallback = TaobaoSeedlingData.buildPrivate(
                privateFallback, publicOld, "taobao|private", 702L);
        JSONObject fallbackUi = new JSONObject(fallback.json).getJSONObject("ui_data");
        check("私有新标题".equals(fallbackUi.getString("title")));
        check("公开旧副标题".equals(fallbackUi.getString("subtitle")));
        check("骑士已取货".equals(fallbackUi.getString("status")));
        check("12:00".equals(fallbackUi.getString("eta")));
        check("公开品牌".equals(fallbackUi.getString("brandName")));
        check(fallbackUi.getInt("progress") == 60 && !fallback.ended);
        JSONObject priorityUi = new JSONObject(TaobaoSeedlingData.buildPrivate(
                privateFlash, publicOld, "taobao|private", 7025L).json).getJSONObject("ui_data");
        check("私有品牌".equals(priorityUi.getString("brandName")));

        FocusData privateOrdinary = new FocusData();
        privateOrdinary.title = "退款到账通知";
        check(!TaobaoSeedlingData.privateIsFlash(privateOrdinary, null));
        check(TaobaoSeedlingData.buildPrivate(
                privateOrdinary, null, "taobao|private", 702L) == null);
        check(TaobaoSeedlingData.privateIsFlash(privateFlash, null));
        FocusData privateEnded = new FocusData();
        privateEnded.title = "已送达";
        privateEnded.progress = 100;
        privateEnded.scene = "foodDelivery";
        TaobaoSeedlingData.Result privateEndedResult = TaobaoSeedlingData.buildPrivate(
                privateEnded, null, "taobao|private", 703L);
        check(privateEndedResult != null && !privateEndedResult.ended);
        JSONObject privateEndedUi = new JSONObject(privateEndedResult.json)
                .getJSONObject("ui_data");
        check("已送达".equals(privateEndedUi.getString("title")));
        check("已送达".equals(privateEndedUi.getString("detail")));
        check(privateEndedUi.getInt("progress") == 100);
        // A stale public live frame never overrides a private delivered/cancel state.
        TaobaoSeedlingData.Result terminalOverPublic =
                TaobaoSeedlingData.buildPrivate(privateEnded, stalePublic,
                        "taobao|private", 704L);
        check(terminalOverPublic != null && !terminalOverPublic.ended);
        JSONObject terminalOverUi = new JSONObject(terminalOverPublic.json)
                .getJSONObject("ui_data");
        check("已送达".equals(terminalOverUi.getString("title"))
                && "".equals(terminalOverUi.getString("subtitle"))
                && "已送达".equals(terminalOverUi.getString("status")));
        FocusData cancelledNoScene = new FocusData();
        cancelledNoScene.title = "订单已取消";
        cancelledNoScene.cancelled = true;
        cancelledNoScene.progress = 80;
        TaobaoSeedlingData.Result cancelOverPublic =
                TaobaoSeedlingData.buildPrivate(cancelledNoScene, stalePublic,
                        "taobao|private", 705L);
        check(cancelOverPublic != null && cancelOverPublic.ended);
        JSONObject cancelOverUi = new JSONObject(cancelOverPublic.json)
                .getJSONObject("ui_data");
        check("订单已取消".equals(cancelOverUi.getString("title"))
                && "".equals(cancelOverUi.getString("subtitle"))
                && "已取消".equals(cancelOverUi.getString("status")));
        TaobaoSeedlingData.Result publicOnly = TaobaoSeedlingData.buildPrivate(
                null, publicOld, "taobao|private", 706L);
        check(publicOnly != null && !publicOnly.ended);
        JSONObject publicOnlyUi = new JSONObject(publicOnly.json).getJSONObject("ui_data");
        check("公开旧标题".equals(publicOnlyUi.getString("title"))
                && "公开旧副标题".equals(publicOnlyUi.getString("subtitle"))
                && "公开品牌".equals(publicOnlyUi.getString("brandName"))
                && "配送中".equals(publicOnlyUi.getString("status"))
                && publicOnlyUi.getInt("progress") == 40);

        // A native compatibility replay must classify the freshly read
        // notification, not trust the first snapshot's handled-key set.  B is
        // absent from the first list, then arrives as PRIVATE; a same-key
        // logistics->flash update was never handled in the first list either.
        // Ordinary logistics and compatibility-only mode must still be allowed.
        String lateKey = "taobao|order-B";
        Set<String> firstSnapshotHandled = new HashSet<String>();
        check(!firstSnapshotHandled.contains(lateKey));
        check(AmapFluidBridge.excludeFromCompatibilityReplay(true,
                firstSnapshotHandled.contains(lateKey), true));
        String changedKey = "taobao|order-A";
        Set<String> sameKeyFirstSnapshot = new HashSet<String>();
        check(!sameKeyFirstSnapshot.contains(changedKey));
        check(AmapFluidBridge.excludeFromCompatibilityReplay(true,
                sameKeyFirstSnapshot.contains(changedKey), true));
        // Either the original focus or publicVersion can confirm flash.
        check(TaobaoSeedlingData.privateIsFlash(privateOrdinary, stalePublic));
        check(!AmapFluidBridge.excludeFromCompatibilityReplay(true, false, false));
        check(!AmapFluidBridge.excludeFromCompatibilityReplay(false, false, true));
        check(!AmapFluidBridge.excludeFromCompatibilityReplay(false, true, true));
        check(AmapFluidBridge.excludeFromCompatibilityReplay(true, true, false));

        // Exhausting B's five pending attempts must invalidate the old A
        // fingerprint.  A newer A replay may then restore it, while a replay of
        // the same failed B must not reopen another five-attempt budget.
        FakePublisher exhaustFake = new FakePublisher();
        exhaustFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        TaobaoSeedlingPolicy<String> exhaustPolicy =
                new TaobaoSeedlingPolicy<String>(exhaustFake);
        exhaustPolicy.handleFlash("taobao|order-X", 100L,
                new TaobaoSeedlingPolicy.Frame<String>("X10", "X10", false));
        exhaustFake.next = TaobaoSeedlingPolicy.PENDING;
        exhaustPolicy.handleFlash("taobao|order-X", 101L,
                new TaobaoSeedlingPolicy.Frame<String>("X20", "X20", false));
        long exhaustedVersion = exhaustPolicy.pendingVersion();
        for (int i = 1; i <= TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS; i++) {
            check(exhaustPolicy.retryPending(exhaustedVersion)
                    == (i < TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS));
        }
        check(exhaustPolicy.pendingVersion() == 0L);
        int afterExhaust = exhaustFake.published.size();
        exhaustPolicy.handleFlash("taobao|order-X", 102L,
                new TaobaoSeedlingPolicy.Frame<String>("X20", "X20", false));
        check(exhaustFake.published.size() == afterExhaust);
        exhaustFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        exhaustPolicy.handleFlash("taobao|order-X", 103L,
                new TaobaoSeedlingPolicy.Frame<String>("X10", "X10", false));
        check(exhaustFake.published.size() == afterExhaust + 1
                && "X10".equals(exhaustFake.lastData));
        exhaustFake.next = TaobaoSeedlingPolicy.PENDING;
        exhaustPolicy.handleFlash("taobao|order-X", 104L,
                new TaobaoSeedlingPolicy.Frame<String>("X30", "X30", false));
        long freshVersion = exhaustPolicy.pendingVersion();
        check(freshVersion != 0L && freshVersion != exhaustedVersion);
        exhaustFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        check(!exhaustPolicy.retryPending(freshVersion));
        check("X30".equals(exhaustFake.lastData));

        // A never-ready client never received the frame.  Exhaustion must not
        // permanently poison the same fingerprint; once ready, one controlled
        // probe publishes it, and ordinary replay/removal cannot republish.
        FakePublisher unreadyFake = new FakePublisher();
        unreadyFake.next = TaobaoSeedlingPolicy.NOT_READY;
        TaobaoSeedlingPolicy<String> unreadyPolicy =
                new TaobaoSeedlingPolicy<String>(unreadyFake);
        TaobaoSeedlingPolicy.Frame<String> unreadyFrame =
                new TaobaoSeedlingPolicy.Frame<String>("R10", "R10", false);
        unreadyPolicy.handleFlash("taobao|order-R", 100L, unreadyFrame);
        long unreadyVersion = unreadyPolicy.pendingVersion();
        check(unreadyVersion != 0L);
        for (int i = 0; i < 6; i++) {
            unreadyPolicy.handleFlash("taobao|order-R", 101L, unreadyFrame);
        }
        for (int i = 1; i <= TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS; i++) {
            check(unreadyPolicy.retryPending(unreadyVersion)
                    == (i < TaobaoSeedlingPolicy.MAX_PENDING_ATTEMPTS));
        }
        check(unreadyPolicy.pendingVersion() == 0L
                && unreadyFake.published.isEmpty());
        unreadyPolicy.handleFlash("taobao|order-R", 102L, unreadyFrame);
        check(unreadyFake.published.isEmpty()
                && unreadyPolicy.pendingVersion() == 0L);
        unreadyFake.next = TaobaoSeedlingPolicy.PUBLISHED;
        unreadyPolicy.handleFlash("taobao|order-R", 103L, unreadyFrame);
        check(unreadyFake.published.size() == 1
                && "R10".equals(unreadyFake.lastData));
        unreadyPolicy.handleFlash("taobao|order-R", 104L, unreadyFrame);
        check(unreadyFake.published.size() == 1);
        unreadyPolicy.remove("taobao|order-R");
        unreadyPolicy.handleFlash("taobao|order-R", 104L, unreadyFrame);
        check(unreadyFake.published.size() == 1
                && unreadyPolicy.activeKeyForTests() == null);

        // Periodic keepalive uses the same epoch guard; a stale snapshot is
        // skipped, a current one runs, and non-native mode needs no epoch.
        final int[] keepaliveRuns = new int[]{0};
        Runnable keepaliveWork = new Runnable() {
            @Override public void run() {
                keepaliveRuns[0]++;
            }
        };
        long keepaliveEpoch = TaobaoSeedlingChannel.eventEpoch();
        TaobaoSeedlingChannel.remove(null, "taobao|keepalive-epoch-test");
        check(!AmapFluidBridge.runKeepaliveReconcile(
                keepaliveEpoch, true, keepaliveWork) && keepaliveRuns[0] == 0);
        check(AmapFluidBridge.runKeepaliveReconcile(
                TaobaoSeedlingChannel.eventEpoch(), true, keepaliveWork)
                && keepaliveRuns[0] == 1);
        check(AmapFluidBridge.runKeepaliveReconcile(
                keepaliveEpoch, false, keepaliveWork) && keepaliveRuns[0] == 2);
        check(AmapFluidBridge.shouldRetryCompatibilityReplay(true, null, 0));
        check(AmapFluidBridge.shouldRetryCompatibilityReplay(true, null, 13));
        check(!AmapFluidBridge.shouldRetryCompatibilityReplay(true, null, 14));
        check(!AmapFluidBridge.shouldRetryCompatibilityReplay(true, "watch", 0));
        check(!AmapFluidBridge.shouldRetryCompatibilityReplay(false, null, 0));

        Path rootDir = Paths.get("").toAbsolutePath();
        Path upkPath = rootDir.resolve("assets/miums/upk/536878642_taobao_flash.upk");
        try (ZipFile zip = new ZipFile(upkPath.toFile())) {
            check(zip.getEntry("META-INF/TAOBAOSH.RSA") != null);
            String page = zipText(zip, "pages/index.json");
            JSONObject template = new JSONObject(page);
            JSONObject data = template.getJSONObject("data");
            for (String field : new String[]{
                    "fluidTitle", "fluidContent", "capsuleTitle", "capsuleContent",
                    "showCapsuleIcon", "fluidProgress", "currentStep",
                    "progressTabContent", "isShowFluidProgress", "isShowFluidButton"}) {
                check(data.has(field));
                check(page.contains("{{" + field + "}}"));
            }
            JSONObject config = new JSONObject(zipText(zip, "config.json"));
            JSONObject identifier = config.getJSONObject("identifier");
            check("536878642".equals(identifier.getString("id")));
            check(identifier.getLong("versionCode") == 1004017L);
            JSONArray devices = config.getJSONObject("runtime")
                    .getJSONObject("support-hardware").getJSONArray("device");
            boolean hasWatch = false;
            for (int i = 0; i < devices.length(); i++) {
                if ("WATCH".equals(devices.getJSONObject(i).getString("type"))) {
                    hasWatch = true;
                }
            }
            check(hasWatch);
        }
        // 官方 536878642 ui_data 字段映射：进行中(有ETA/无ETA)、已送达、已取消
        FocusData inProg = new FocusData();
        inProg.scene = "foodDelivery";
        inProg.title = "骑士正在配送";
        inProg.subTitle = "CoCo都可";
        inProg.islandLeftText = "正在配送";
        inProg.islandRightText = "12:35送达";
        inProg.progress = 75;
        TaobaoSeedlingData.Result rInProg = TaobaoSeedlingData.build(inProg, "tb-1", 100L);
        check(rInProg != null && !rInProg.ended);
        JSONObject uInProg = new JSONObject(rInProg.json).getJSONObject("ui_data");
        check("骑士正在配送".equals(uInProg.getString("fluidTitle")));
        check("CoCo都可".equals(uInProg.getString("fluidContent")));
        check("正在配送".equals(uInProg.getString("capsuleTitle")));
        check("12:35".equals(uInProg.getString("capsuleContent")));
        check(!uInProg.getBoolean("showCapsuleIcon"));
        check(uInProg.getBoolean("isShowFluidProgress"));
        check(uInProg.getInt("currentStep") == 2);
        check(uInProg.getInt("fluidProgress") == 50);
        check(!uInProg.getBoolean("isShowFluidButton"));
        JSONArray tabs = uInProg.getJSONArray("progressTabContent");
        check(tabs.length() == 3 && "接单".equals(tabs.getString(0))
                && "取货".equals(tabs.getString(1)) && "送达".equals(tabs.getString(2)));

        FocusData noEta = new FocusData();
        noEta.scene = "foodDelivery";
        noEta.title = "商家接单";
        noEta.islandLeftText = "商家接单";
        noEta.progress = 20;
        JSONObject uNoEta = new JSONObject(
                TaobaoSeedlingData.build(noEta, "tb-2", 100L).json).getJSONObject("ui_data");
        check(uNoEta.getBoolean("showCapsuleIcon"));
        check("商家接单".equals(uNoEta.getString("capsuleContent")));
        check(uNoEta.getInt("currentStep") == 1 && uNoEta.getInt("fluidProgress") == 40);

        FocusData deliveredOfficial = new FocusData();
        deliveredOfficial.scene = "foodDelivery";
        deliveredOfficial.title = "已送达";
        deliveredOfficial.progress = 100;
        TaobaoSeedlingData.Result rDel = TaobaoSeedlingData.build(deliveredOfficial, "tb-3", 100L);
        check(rDel != null && !rDel.ended);
        JSONObject uDel = new JSONObject(rDel.json).getJSONObject("ui_data");
        check(uDel.getBoolean("isShowFluidProgress")
                && uDel.getInt("currentStep") == 2 && uDel.getInt("fluidProgress") == 100);

        FocusData deliveredCta = new FocusData();
        deliveredCta.scene = "foodDelivery";
        deliveredCta.title = "订单已送达";
        deliveredCta.content = "点击查看详情";
        deliveredCta.subContent = "台式卤肉饭(林涛餐厅店)";
        deliveredCta.progress = 100;
        deliveredCta.islandRightText = "已送达";
        TaobaoSeedlingData.Result rDelCta = TaobaoSeedlingData.build(deliveredCta, "tb-3b", 100L);
        check(rDelCta != null && !rDelCta.ended);
        JSONObject uDelCta = new JSONObject(rDelCta.json).getJSONObject("ui_data");
        check("订单已送达".equals(uDelCta.getString("fluidTitle")));
        check("台式卤肉饭(林涛餐厅店)".equals(uDelCta.getString("fluidContent")));
        check(!uDelCta.getString("fluidContent").contains("点击查看详情"));
        check(!uDelCta.getString("subtitle").contains("点击查看详情"));
        check("".equals(uDelCta.getString("buttonText")));
        check(!uDelCta.getBoolean("isShowFluidButton"));

        FocusData deliveredCtaNoShop = new FocusData();
        deliveredCtaNoShop.scene = "foodDelivery";
        deliveredCtaNoShop.title = "订单已送达";
        deliveredCtaNoShop.content = "点击查看详情";
        deliveredCtaNoShop.subContent = "";
        deliveredCtaNoShop.progress = 100;
        deliveredCtaNoShop.islandRightText = "已送达";
        TaobaoSeedlingData.Result rDelCtaNoShop = TaobaoSeedlingData.build(deliveredCtaNoShop, "tb-3c", 100L);
        check(rDelCtaNoShop != null && !rDelCtaNoShop.ended);
        JSONObject uDelCtaNoShop = new JSONObject(rDelCtaNoShop.json).getJSONObject("ui_data");
        check("".equals(uDelCtaNoShop.getString("fluidContent")));
        check(!uDelCtaNoShop.getString("subtitle").contains("查看详情"));

        FocusData cancel = new FocusData();
        cancel.scene = "foodDelivery";
        cancel.title = "订单已取消";
        cancel.cancelled = true;
        TaobaoSeedlingData.Result rCancel = TaobaoSeedlingData.build(cancel, "tb-4", 100L);
        check(rCancel != null && rCancel.ended);
        check(!new JSONObject(rCancel.json).getJSONObject("ui_data")
                .getBoolean("isShowFluidProgress"));
        Path channel = rootDir.resolve(
                "src/dev/ohealth/bridge/fluid/TaobaoSeedlingChannel.java");
        Path policyPath = rootDir.resolve(
                "src/dev/ohealth/bridge/fluid/TaobaoSeedlingPolicy.java");
        Path bridge = rootDir.resolve(
                "src/dev/ohealth/bridge/fluid/AmapFluidBridge.java");
        Path focusCards = rootDir.resolve(
                "src/dev/ohealth/bridge/fluid/FocusFluidCards.java");
        String ch = new String(Files.readAllBytes(channel), StandardCharsets.UTF_8);
        String pl = new String(Files.readAllBytes(policyPath), StandardCharsets.UTF_8);
        String br = new String(Files.readAllBytes(bridge), StandardCharsets.UTF_8);
        String fc = new String(Files.readAllBytes(focusCards), StandardCharsets.UTF_8);
        check(ch.contains("NativeSeedlingClient.forSlot(TaobaoSeedlingData.SERVICE_ID, 0)"));
        check(ch.contains("client.setNotificationKey(key)"));
        check(ch.contains("client.clear()"));
        check(ch.contains("client.hasPendingWrite()"));
        check(ch.contains("TaobaoSeedlingPolicy") && ch.contains("POLICY.handleLost(key, postTime)"));
        check(ch.contains("synchronized (TaobaoSeedlingChannel.class)"));
        check(ch.contains("static ReplayResult replaySnapshot"));
        check(ch.contains("if (capturedEpoch != eventEpoch)"));
        check(ch.contains("return null;"));
        check(ch.contains("VISIBILITY_PRIVATE"));
        check(ch.contains("Notification.VISIBILITY_SECRET")
                && ch.contains("Notification.FLAG_GROUP_SUMMARY"));
        check(!ch.contains("Log.") && !ch.contains("System.out"));
        check(pl.contains("activePostTime") && pl.contains("frame.fingerprint.equals(activeFingerprint)"));
        check(br.contains("TaobaoSeedlingChannel.handle(service, sbn)"));
        check(br.contains("TaobaoSeedlingChannel.remove(service, sbn.getKey())"));
        check(ch.contains("static boolean isConfirmedFlash(Context context, StatusBarNotification sbn)"));
        check(ch.contains("notification.publicVersion"));
        check(ch.contains("TaobaoSeedlingData.privateIsFlash(privateFocus, publicFocus)"));
        check(fc.contains("TaobaoSeedlingChannel.isConfirmedFlash(context, sbn)"));
        check(fc.contains("withdraw(prefs(context), cardId(sbn.getKey()))"));
        check(br.contains("excludeTaobaoSeedlings(service, nativeMode"));
        check(br.contains("excludeFromCompatibilityReplay(nativeMode, previouslyHandled"));
        check(br.contains("TaobaoSeedlingChannel.isConfirmedFlash(context, sbn)"));
        check(br.contains("TaobaoSeedlingChannel.retryPending(version)"));
        check(br.contains("TaobaoSeedlingChannel.replaySnapshot(service, active, capturedEpoch)"));
        check(br.contains("TaobaoSeedlingChannel.ReplayResult replay"));
        check(br.contains("replay == null"));
        check(br.contains("connection == null && !nativeMode"));
        check(br.contains("TaobaoSeedlingChannel.runIfEpochCurrent(reconcileEpoch"));
        check(br.contains("runKeepaliveReconcile(capturedEpoch, nativeMode"));
        check(br.contains("shouldRetryCompatibilityReplay("));
        check(br.contains("retryCompatibilityReplay(service, generation"));
        check(br.contains("if (active != null || nativeMode)"));
        check(br.contains("return null;"));
        check(!br.contains("taobaoSeedlingKeys"));
        System.out.println("TaobaoSeedlingTest checks=" + checks);
    }

    private static String zipText(ZipFile zip, String name) throws Exception {
        ZipEntry entry = zip.getEntry(name);
        check(entry != null);
        try (InputStream in = zip.getInputStream(entry)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0;) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Executable fake: PENDING also models a native local queued write. */
    private static final class FakePublisher
            implements TaobaoSeedlingPolicy.Publisher<String> {
        int next = TaobaoSeedlingPolicy.PENDING;
        final List<String> published = new ArrayList<String>();
        String lastKey;
        String lastData;
        int clears;
        boolean pendingWrite;

        @Override public int publish(String key, String data, String fingerprint) {
            lastKey = key;
            lastData = data;
            if (next != TaobaoSeedlingPolicy.NOT_READY) {
                published.add(data);
            }
            pendingWrite = next == TaobaoSeedlingPolicy.PENDING;
            return next;
        }

        @Override public void clear() {
            clears++;
            pendingWrite = false;
        }
    }
}
