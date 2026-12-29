package dev.ohealth.bridge.fluid;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Calendar;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dev.ohealth.bridge.fluid.HyperOsFocusParser.FocusData;
import dev.ohealth.bridge.fluid.OfficialLiteSeedlingData.Result;

/**
 * Verifies all 9 official signed OPPO WATCH Lite UPKs:
 * archive signatures, config.json metadata, notification template assets,
 * strict ui_data field alignment, coexistence guards, and noise filtering.
 */
public final class OfficialLiteSeedlingTest {
    private static int checks;

    private static void check(boolean ok, String msg) {
        if (!ok) {
            throw new AssertionError("OfficialLiteSeedlingTest failed (" + (checks + 1) + "): " + msg);
        }
        checks++;
    }

    public static void main(String[] args) throws Exception {
        verifyUpkArchivesAndAssets();
        testMeituan();
        testEleme();
        testJdTakeout();
        testPupu();
        testDidi();
        testAmapTaxi();
        testHellobike();
        testTaopiaopiao();
        testDamai();
        testChannelGradient();
        testCompatCardStyleConfigAndUpk();
        testPureMiumsAndKeepAliveAndRestart();
        testPickupWhitelistedPkgAndConcurrentSlots();
        System.out.println("OfficialLiteSeedlingTest checks=" + checks);
    }

    private static File upkDir() {
        File dir = new File("assets/miums/upk");
        if (!dir.isDirectory()) {
            dir = new File("OHealthBridge-taobao/assets/miums/upk");
        }
        check(dir.isDirectory(), "upk dir exists: " + dir.getAbsolutePath());
        return dir;
    }

    private static String readZipEntry(ZipFile zf, ZipEntry entry) throws Exception {
        try (InputStream in = zf.getInputStream(entry);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void verifyAssetsInUpk(File upkFile, JSONObject ui, String label) throws Exception {
        try (ZipFile zf = new ZipFile(upkFile)) {
            Set<String> entries = new HashSet<String>();
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                entries.add(en.nextElement().getName());
            }
            for (String key : ui.keySet()) {
                Object val = ui.get(key);
                if (val instanceof String) {
                    String s = (String) val;
                    if (s.startsWith("assets/images/")) {
                        check(entries.contains(s), label + " missing asset " + s + " for key " + key);
                    }
                }
            }
        }
    }

    private static void verifyUpkArchivesAndAssets() throws Exception {
        File dir = upkDir();
        Object[][] specs = new Object[][]{
                {"536878029_meituan_takeout.upk", "536878029", 10026015L, "pages/index2"},
                {"536878973_eleme_takeout.upk", "536878973", 1001018L, "pages/index"},
                {"536878631_jd_takeout.upk", "536878631", 1005015L, "pages/index"},
                {"536878835_pupu_fresh.upk", "536878835", 1007015L, "pages/index"},
                {"536879187_didi_ride.upk", "536879187", 1000005L, "pages/index"},
                {"536879321_amap_taxi.upk", "536879321", 1000002L, "pages/index"},
                {"536878855_hellobike.upk", "536878855", 1001018L, "pages/index"},
                {"536878360_taopiaopiao_movie.upk", "536878360", 1004015L, "pages/index"},
                {"536878300_damai.upk", "536878300", 1000023L, "pages/index"},
        };
        for (Object[] row : specs) {
            File f = new File(dir, (String) row[0]);
            check(f.isFile() && f.length() > 10000, "UPK exists: " + row[0]);
            try (ZipFile zf = new ZipFile(f)) {
                boolean hasRsa = false;
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    String name = en.nextElement().getName();
                    if (name.startsWith("META-INF/") && name.toUpperCase().endsWith(".RSA")) {
                        hasRsa = true;
                    }
                }
                check(hasRsa, row[0] + " retains RSA signature");
                ZipEntry cfgEntry = zf.getEntry("config.json");
                check(cfgEntry != null, row[0] + " has config.json");
                String cfgStr = readZipEntry(zf, cfgEntry);
                check(cfgStr.contains((String) row[1]), row[0] + " contains serviceId " + row[1]);
                check(cfgStr.toUpperCase().contains("WATCH"), row[0] + " supports WATCH");
                JSONObject cfg = new JSONObject(cfgStr);
                long ver = cfg.getJSONObject("identifier").getLong("versionCode");
                check(ver == ((Long) row[2]).longValue(), row[0] + " versionCode=" + ver);
                ZipEntry page = zf.getEntry(row[3] + ".json");
                check(page != null, row[0] + " contains " + row[3] + ".json");
            }
        }
    }

    private static FocusData focus(String title, String content, String sub, int progress) {
        FocusData f = new FocusData();
        f.title = title;
        f.content = content;
        f.subTitle = sub;
        f.progress = progress;
        return f;
    }

    private static void testMeituan() throws Exception {
        FocusData f = focus("骑手配送中", "点击查看详情", "肯德基", 25);
        f.islandRightText = "12:30";
        check(OfficialLiteSeedlingData.SID_MEITUAN.equals(
                OfficialLiteSeedlingData.matchServiceId(OfficialLiteSeedlingData.PKG_MEITUAN, f, null)),
                "meituan matched");
        Result r1 = OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_MEITUAN, OfficialLiteSeedlingData.SID_MEITUAN,
                f, null, "k1", 1000L);
        JSONObject root1 = new JSONObject(r1.json);
        JSONObject ui1 = root1.getJSONObject("ui_data");
        check("pages/index2".equals(root1.getJSONObject("options").getString("pageId")), "meituan pages/index2");
        check("assets/images/meituan_icon.png".equals(ui1.getString("capsuleLogo")), "meituan main logo");
        check("assets/images/meituan_fluid_icon.png".equals(ui1.getString("cardLogo")), "meituan main fluid logo");
        check(!ui1.getBoolean("isShowFluidButton"), "meituan button hidden");
        check("assets/images/rider.png".equals(ui1.getString("fluidProgressRider")), "meituan rider asset");
        check(ui1.getInt("currStep") == 1 && ui1.getInt("fluidPercent") == 50, "meituan 25% -> step 1, 50%");
        check(!ui1.getString("cardStatusDesc").contains("点击查看详情"), "meituan noise filtered");
        verifyAssetsInUpk(new File(upkDir(), "536878029_meituan_takeout.upk"), ui1, "meituan-main");

        f.progress = 75;
        Result r2 = OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_MEITUAN_TAKEOUT, OfficialLiteSeedlingData.SID_MEITUAN,
                f, null, "k2", 1000L);
        JSONObject ui2 = new JSONObject(r2.json).getJSONObject("ui_data");
        check("assets/images/meituan_out_icon.png".equals(ui2.getString("capsuleLogo")), "meituan takeout logo");
        check("assets/images/meituan_out_fluid_icon.png".equals(ui2.getString("cardLogo")), "meituan takeout fluid logo");
        check(ui2.getInt("currStep") == 2 && ui2.getInt("fluidPercent") == 50, "meituan 75% -> step 2, 50%");
        verifyAssetsInUpk(new File(upkDir(), "536878029_meituan_takeout.upk"), ui2, "meituan-out");

        // Pickup-code-only must NOT be stolen from ExpressPickup / access-code.
        FocusData pickup = focus("取餐码 A012", "请凭取餐码取餐", "", -1);
        check(OfficialLiteSeedlingData.matchServiceId(
                OfficialLiteSeedlingData.PKG_MEITUAN, pickup, null) == null,
                "meituan pickup code not stolen");
    }

    private static void testEleme() throws Exception {
        FocusData f = focus("骑手已取餐", "点击查看详情", "茶百道", 60);
        check(OfficialLiteSeedlingData.SID_ELEME.equals(
                OfficialLiteSeedlingData.matchServiceId(OfficialLiteSeedlingData.PKG_ELEME, f, null)),
                "eleme matched");
        Result r = OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_ELEME, OfficialLiteSeedlingData.SID_ELEME,
                f, null, "e1", 1000L);
        JSONObject ui = new JSONObject(r.json).getJSONObject("ui_data");
        check(!ui.getBoolean("isShowFluidButton"), "eleme button hidden");
        check(ui.getInt("currentStep") == 2 && ui.getInt("fluidProgress") == 20, "eleme 60% -> step 2, 20%");
        check(!ui.getString("fluidContent").contains("点击查看详情"), "eleme noise filtered");
    }

    private static void testJdTakeout() throws Exception {
        FocusData f = focus("京东外卖配送中", "点击查看详情", "汉堡王", 10);
        f.islandRightText = "12:35";
        check(OfficialLiteSeedlingData.SID_JD_TAKEOUT.equals(
                OfficialLiteSeedlingData.matchServiceId(OfficialLiteSeedlingData.PKG_JD, f, null)),
                "jd takeout matched");
        Result r1 = OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_JD, OfficialLiteSeedlingData.SID_JD_TAKEOUT,
                f, null, "j1", 1000L);
        JSONObject ui1 = new JSONObject(r1.json).getJSONObject("ui_data");
        check("预计".equals(ui1.getString("projected"))
                && "12:35".equals(ui1.getString("cardStatus"))
                && "送达".equals(ui1.getString("deliver")), "jd 3-span ETA title");
        check("assets/images/no_rider_96.png".equals(ui1.getString("progressRider")), "jd stage 1 rider");
        check(!ui1.getString("cardStatusDesc").contains("点击查看详情"), "jd noise filtered");
        verifyAssetsInUpk(new File(upkDir(), "536878631_jd_takeout.upk"), ui1, "jd-1");

        f.progress = 35;
        JSONObject ui2 = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_JD, OfficialLiteSeedlingData.SID_JD_TAKEOUT,
                f, null, "j2", 1000L).json).getJSONObject("ui_data");
        check("assets/images/rider_shop.png".equals(ui2.getString("progressRider")), "jd stage 2 rider");
        verifyAssetsInUpk(new File(upkDir(), "536878631_jd_takeout.upk"), ui2, "jd-2");

        f.progress = 80;
        JSONObject ui3 = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_JD, OfficialLiteSeedlingData.SID_JD_TAKEOUT,
                f, null, "j3", 1000L).json).getJSONObject("ui_data");
        check("assets/images/rider_jd.png".equals(ui3.getString("progressRider")), "jd stage 3 rider");
        verifyAssetsInUpk(new File(upkDir(), "536878631_jd_takeout.upk"), ui3, "jd-3");

        // JD express pickup code must NOT match JD takeout.
        FocusData express = focus("取件码 3-2-1045", "菜鸟驿站已到件", "", -1);
        check(OfficialLiteSeedlingData.matchServiceId(
                OfficialLiteSeedlingData.PKG_JD, express, null) == null,
                "jd express pickup not stolen");
    }

    private static void testPupu() throws Exception {
        int[] inputs = {10, 35, 60, 90};
        int[] expSteps = {1, 2, 3, 4};
        int[] expPcts = {40, 40, 40, 60};
        String[] expRiders = {
                "assets/images/dishes.png",
                "assets/images/dishes.png",
                "assets/images/deliver.png",
                "assets/images/riderInRoad.png",
        };
        for (int i = 0; i < inputs.length; i++) {
            FocusData f = focus("朴朴配送", "点击查看详情", "", inputs[i]);
            JSONObject ui = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                    OfficialLiteSeedlingData.PKG_PUPU, OfficialLiteSeedlingData.SID_PUPU,
                    f, null, "p" + i, 1000L).json).getJSONObject("ui_data");
            check(ui.getBoolean("showImage"), "pupu showImage=true hides E4 button");
            check(ui.getInt("currentStep") == expSteps[i] && ui.getInt("fluidPercent") == expPcts[i],
                    "pupu progress " + inputs[i]);
            check(expRiders[i].equals(ui.getString("progressRider")), "pupu rider " + inputs[i]);
            check(!ui.getString("bigCardDescription").contains("点击查看详情"), "pupu noise filtered");
            verifyAssetsInUpk(new File(upkDir(), "536878835_pupu_fresh.upk"), ui, "pupu-" + i);
        }
    }

    private static void testDidi() throws Exception {
        FocusData calling = focus("正在呼叫附近车辆", "点击查看详情", "", -1);
        JSONObject uiCall = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_DIDI, OfficialLiteSeedlingData.SID_DIDI,
                calling, null, "d1", 1000L).json).getJSONObject("ui_data");
        check(!uiCall.getBoolean("isShowFluidProgress"), "didi calling hides progress");

        FocusData arrived = focus("司机已到达上车点", "粤B12345", "", 50);
        JSONObject uiArr = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_DIDI, OfficialLiteSeedlingData.SID_DIDI,
                arrived, null, "d2", 1000L).json).getJSONObject("ui_data");
        check(uiArr.getBoolean("isShowFluidProgress")
                && uiArr.getInt("currentStep") == 1
                && uiArr.getInt("fluidProgress") == 100, "didi arrived pins step=1 progress=100");
        verifyAssetsInUpk(new File(upkDir(), "536879187_didi_ride.upk"), uiArr, "didi-arr");

        FocusData trip = focus("行程中 前往目的地", "预计15分钟", "", 70);
        JSONObject uiTrip = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_DIDI, OfficialLiteSeedlingData.SID_DIDI,
                trip, null, "d3", 1000L).json).getJSONObject("ui_data");
        check(uiTrip.getInt("currentStep") == 2 && uiTrip.getInt("fluidProgress") == 40, "didi in_trip step 2");

        FocusData done = focus("已到达目的地", "待支付车费", "", 100);
        Result rDone = OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_DIDI, OfficialLiteSeedlingData.SID_DIDI,
                done, null, "d4", 1000L);
        check(!rDone.ended && !new JSONObject(rDone.json).getJSONObject("ui_data")
                .getBoolean("isShowFluidProgress"), "didi completed keeps card without progress");

        FocusData cancel = focus("行程已取消", "", "", -1);
        cancel.cancelled = true;
        Result rCancel = OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_DIDI, OfficialLiteSeedlingData.SID_DIDI,
                cancel, null, "d5", 1000L);
        check(rCancel.ended, "didi cancelled ends card");
    }

    private static void testAmapTaxi() throws Exception {
        String[] colors = {"蓝", "棕", "金", "绿", "灰", "橙", "粉", "紫", "红", "银", "出租车", "白", "黄"};
        File upk = new File(upkDir(), "536879321_amap_taxi.upk");
        for (String c : colors) {
            FocusData f = focus("司机已接单 " + c + "色", "点击查看详情", "", 30);
            Result r = OfficialLiteSeedlingData.buildAmapTaxiFromFocus(f, null, "a-" + c, 1000L);
            JSONObject ui = new JSONObject(r.json).getJSONObject("ui_data");
            check(ui.has("isShowCasupleIcon"), "amap exact typo isShowCasupleIcon");
            check(ui.has("fluid_pnael_title"), "amap exact typo fluid_pnael_title");
            check(ui.has("fluid_pnael_detail_info"), "amap exact typo fluid_pnael_detail_info");
            check(!ui.getBoolean("isShowFluidButton"), "amap explicitly hides default-true button");
            check(!ui.getString("fluid_pnael_detail_info").contains("点击查看详情"), "amap noise filtered");
            verifyAssetsInUpk(upk, ui, "amap-" + c);
        }
        AmapSceneData scene = new AmapSceneData(
                AmapSceneSource.TAXI, false, "行程中", "距目的地 2.1km", -1, -1, 75);
        Result sr = OfficialLiteSeedlingData.buildAmapTaxiFromScene(scene, null, "amap-s", 1000L);
        JSONObject sui = new JSONObject(sr.json).getJSONObject("ui_data");
        check(sui.getInt("fluid_percent_step") == 2 && sui.getInt("fluid_percent") == 50,
                "amap scene in_trip step=2 percent=50");
        verifyAssetsInUpk(upk, sui, "amap-scene");
    }

    private static void testHellobike() throws Exception {
        FocusData bike = focus("哈啰单车骑行中", "已骑行 12分钟", "点击查看详情", -1);
        JSONObject uiBike = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_HELLOBIKE, OfficialLiteSeedlingData.SID_HELLOBIKE,
                bike, null, "h1", 1000L).json).getJSONObject("ui_data");
        check(uiBike.getBoolean("isBike"), "hellobike isBike=true");
        check("骑行时长:".equals(uiBike.getString("rideStart"))
                && "12分钟".equals(uiBike.getString("rideTime")), "hellobike duration parsed");
        check(!uiBike.getString("desc").contains("点击查看详情"), "hellobike noise filtered");
        verifyAssetsInUpk(new File(upkDir(), "536878855_hellobike.upk"), uiBike, "hellobike-bike");

        FocusData moto = focus("哈啰助力车骑行中", "点击查看详情", "", -1);
        JSONObject uiMoto = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_HELLOBIKE, OfficialLiteSeedlingData.SID_HELLOBIKE,
                moto, null, "h2", 1000L).json).getJSONObject("ui_data");
        check(!uiMoto.getBoolean("isBike"), "hellobike moto isBike=false");
        check("当前状态:".equals(uiMoto.getString("rideStart")), "hellobike fallback status label");
    }

    private static void testTaopiaopiao() throws Exception {
        FocusData f = focus("流浪地球3", "3号厅 5排8座 19:30", "点击查看详情", -1);
        f.brandName = "万达影城";
        JSONObject ui = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_TAOPIAOPAO, OfficialLiteSeedlingData.SID_TAOPIAOPAO,
                f, null, "t1", 1000L).json).getJSONObject("ui_data");
        check(!ui.getBoolean("takeCodeStatus"), "tpp takeCodeStatus=false");
        check("assets/images/movie_img.png".equals(ui.getString("posterUrl")), "tpp built-in poster");
        check("3号厅".equals(ui.getString("hallName")), "tpp hall extracted");
        check("5排8座".equals(ui.getString("seatText")), "tpp seat extracted");
        check("万达影城".equals(ui.getString("fluidCinemaName")), "tpp cinema");
        check(!ui.getString("fluidSecondaryText").contains("点击查看详情"), "tpp noise filtered");
        verifyAssetsInUpk(new File(upkDir(), "536878360_taopiaopiao_movie.upk"), ui, "tpp");
    }

    private static void testDamai() throws Exception {
        Calendar base = Calendar.getInstance();
        base.set(2026, Calendar.DECEMBER, 24, 12, 0, 0);
        base.set(Calendar.MILLISECOND, 0);
        long now = base.getTimeInMillis();

        FocusData f1 = focus("周杰伦演唱会", "2026-12-25 19:30 开演", "点击查看详情", -1);
        JSONObject ui1 = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_DAMAI, OfficialLiteSeedlingData.SID_DAMAI,
                f1, null, "dm1", now).json).getJSONObject("ui_data");
        check("[2026-12-25 19:30:00, end]".equals(ui1.getString("countDownFormatUPK")),
                "damai future countdown format");
        check("".equals(ui1.getString("emptyText")), "damai emptyText blank when countdown active");
        check("距开演还剩".equals(ui1.getString("trailingHint")), "damai hint");
        check(!ui1.getString("desc").contains("点击查看详情"), "damai noise filtered");
        verifyAssetsInUpk(new File(upkDir(), "536878300_damai.upk"), ui1, "damai-1");

        FocusData f2 = focus("话剧演出提醒", "大麦网 检票入场", "", -1);
        JSONObject ui2 = new JSONObject(OfficialLiteSeedlingData.buildFromFocus(
                OfficialLiteSeedlingData.PKG_DAMAI, OfficialLiteSeedlingData.SID_DAMAI,
                f2, null, "dm2", now).json).getJSONObject("ui_data");
        check("".equals(ui2.getString("countDownFormatUPK")), "damai no countdown");
        check(!ui2.getString("emptyText").isEmpty(), "damai fallback emptyText non-empty");
    }

    private static void testChannelGradient() {
        check(OfficialLiteSeedlingChannel.shouldApplyWatchGradient(
                OfficialLiteSeedlingData.SID_MEITUAN, false), "gradient enabled for meituan");
        check(!OfficialLiteSeedlingChannel.shouldApplyWatchGradient(
                OfficialLiteSeedlingData.SID_MEITUAN, true), "gradient skipped for compat notify level");
        check(!OfficialLiteSeedlingChannel.shouldApplyWatchGradient(
                "999999999", false), "gradient skipped for unknown serviceId");
    }

    private static void testCompatCardStyleConfigAndUpk() throws Exception {
        File compatUpk = new File(upkDir(), "536878999_compat_fluid_standard.upk");
        check(compatUpk.isFile() && compatUpk.length() > 1000, "536878999 compat UPK exists");
        try (ZipFile zf = new ZipFile(compatUpk)) {
            ZipEntry cfgEntry = zf.getEntry("config.json");
            check(cfgEntry != null, "536878999 has config.json");
            JSONObject cfg = new JSONObject(readZipEntry(zf, cfgEntry));
            check("536878999".equals(cfg.getJSONObject("identifier").getString("id")),
                    "536878999 identifier.id matches");
        }
        check(FluidCardStyleConfig.apps().size() == 10, "10 dual-mode apps registered");
        for (FluidCardStyleConfig.AppEntry entry : FluidCardStyleConfig.apps()) {
            check(entry.packages != null && entry.packages.length > 0,
                    "packages non-empty for " + entry.id);
        }
        FluidCardStyleConfig.AppEntry meituan = FluidCardStyleConfig.forServiceId("536878029");
        check(meituan != null && meituan.packages.length == 2, "meituan covers both packages");
        Set<String> empty = new HashSet<String>();
        Set<String> some = new HashSet<String>();
        some.add("meituan");
        some.add("536878642");
        check(!FluidCardStyleConfig.matchesCompatSet(empty, "536878029"), "default official for meituan");
        check(FluidCardStyleConfig.matchesCompatSet(some, "536878029"), "compat matched by appId");
        check(FluidCardStyleConfig.matchesCompatSet(some, "536878642"), "compat matched by serviceId");
        check(!FluidCardStyleConfig.matchesCompatSet(some, "536878973"), "eleme still official");
        check("__broadcast__amap_taxi".equals(OfficialLiteSeedlingChannel.BROADCAST_AMAP_TAXI_KEY),
                "broadcast amap taxi key sentinel defined");
    }

    private static File repoFile(String relPath) {
        File f = new File(relPath);
        if (!f.exists()) {
            f = new File("OHealthBridge-taobao/" + relPath);
        }
        return f;
    }

    private static void scanNoLegacyRefs(File dir) throws Exception {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File c : children) {
            if (c.isDirectory()) {
                scanNoLegacyRefs(c);
            } else if (c.getName().endsWith(".java")) {
                String text = new String(Files.readAllBytes(c.toPath()), StandardCharsets.UTF_8);
                check(!text.contains("resolveDoInject"),
                        "no resolveDoInject in " + c.getName());
                check(!text.contains("FluidCardPayload"),
                        "no FluidCardPayload in " + c.getName());
            }
        }
    }

    private static void testPureMiumsAndKeepAliveAndRestart() throws Exception {
        check(!repoFile("src/dev/ohealth/bridge/fluid/FluidCardPayload.java").exists(),
                "FluidCardPayload.java deleted");
        File srcDir = repoFile("src");
        check(srcDir.isDirectory(), "src dir exists");
        scanNoLegacyRefs(srcDir);

        Path manifestPath = repoFile("AndroidManifest.xml").toPath();
        String manifest = new String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8);
        check(manifest.contains("android.permission.RECEIVE_BOOT_COMPLETED"),
                "manifest declares RECEIVE_BOOT_COMPLETED");
        check(manifest.contains("VirtualUmsKeepAliveService"),
                "manifest declares VirtualUmsKeepAliveService");
        check(manifest.contains("VirtualUmsBootReceiver"),
                "manifest declares VirtualUmsBootReceiver");
        check(manifest.contains("VirtualUmsProvider") && manifest.contains("android:enabled=\"true\""),
                "manifest enables VirtualUmsProvider");
        int umsProcCount = manifest.split("android:process=\":ums\"", -1).length - 1;
        check(umsProcCount >= 2, "manifest isolates VirtualUmsProvider and keep-alive service in :ums");

        String keepAliveSvc = new String(Files.readAllBytes(
                repoFile("src/dev/ohealth/bridge/miums/VirtualUmsKeepAliveService.java").toPath()),
                StandardCharsets.UTF_8);
        check(keepAliveSvc.contains("START_NOT_STICKY") && !keepAliveSvc.contains("START_STICKY"),
                "VirtualUmsKeepAliveService returns START_NOT_STICKY");

        String nativeClient = new String(Files.readAllBytes(
                repoFile("src/dev/ohealth/bridge/miums/NativeSeedlingClient.java").toPath()),
                StandardCharsets.UTF_8);
        check(nativeClient.contains("sBindCooldownUntil")
                        && nativeClient.contains("sKeepAliveReconnectQueued"),
                "NativeSeedlingClient has bind backoff and reconnect dedupe");

        String bridgeApp = new String(Files.readAllBytes(
                repoFile("src/dev/ohealth/bridge/ui/BridgeApp.java").toPath()),
                StandardCharsets.UTF_8);
        check(bridgeApp.contains("\":ums\""), "BridgeApp short-circuits :ums process");

        check(manifest.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
                "manifest declares REQUEST_IGNORE_BATTERY_OPTIMIZATIONS");

        String miuix = new String(Files.readAllBytes(
                repoFile("src/dev/ohealth/bridge/ui/Miuix.java").toPath()), StandardCharsets.UTF_8);
        check(miuix.contains("ICON_RESTART"), "Miuix defines ICON_RESTART");
        check(miuix.contains("ICON_SHIELD"), "Miuix defines ICON_SHIELD");

        File welcomeFile = repoFile("src/dev/ohealth/bridge/ui/WelcomePageBuilder.java");
        check(welcomeFile.isFile(), "WelcomePageBuilder.java exists");
        String welcome = new String(Files.readAllBytes(welcomeFile.toPath()), StandardCharsets.UTF_8);
        check(welcome.contains("SuShell.available()")
                        && welcome.contains("isIgnoringBatteryOptimizations")
                        && welcome.contains("AutoStartManagementActivity")
                        && welcome.contains("allow_dnd"),
                "WelcomePageBuilder checks root, battery, autostart, and DND");

        String configAct = new String(Files.readAllBytes(
                repoFile("src/dev/ohealth/bridge/ui/ConfigActivity.java").toPath()), StandardCharsets.UTF_8);
        check(configAct.contains("PAGE_WELCOME") && configAct.contains("onboarding_done"),
                "ConfigActivity integrates PAGE_WELCOME and onboarding_done");
        check(configAct.contains("restartBtn"), "ConfigActivity has restartBtn");
        check(configAct.contains("restartAllScopeApps"), "ConfigActivity has restartAllScopeApps");
        check(configAct.contains("\"system\".equals(pkg)") && configAct.contains("\"android\".equals(pkg)"),
                "ConfigActivity skips system and android");
    }

    private static void testPickupWhitelistedPkgAndConcurrentSlots() throws Exception {
        String biz = new String(Files.readAllBytes(
                repoFile("src/dev/ohealth/bridge/miums/CompatFluidBusiness.java").toPath()),
                StandardCharsets.UTF_8);
        check(biz.contains("\"com.heytap.health:pickup\""), "CompatFluidBusiness uses com.heytap.health:pickup");
        check(!biz.contains("\"com.heytap.health:compat\""), "CompatFluidBusiness removed com.heytap.health:compat");
        check("com.heytap.health:pickup".equals(MiumsCompatBridge.GENERIC_DATA_SOURCE_PKG),
                "MiumsCompatBridge uses com.heytap.health:pickup");

        // Real HyperIsland report: Mixue pickup code 11111
        FocusData mixue = focus("11111", "取餐码", "蜜雪冰城", -1);
        mixue.islandLeftText = "取餐码";
        mixue.islandRightText = "11111";
        mixue.brandName = "蜜雪冰城";
        mixue.progressColor = 0xFFFF4856;
        check(!ExpressPickupData.isExpressPickup("com.miui.voiceassist", mixue, "11111", "取餐码"),
                "express pickup does not steal Mixue drink pickup code");
        FluidTemplateSpec mixueSpec = FluidTemplateRouter.route(
                "com.heytap.health:pickup", "11111", "取餐码", null, null, mixue);
        check(mixueSpec != null && "center:access-code".equals(mixueSpec.keyTypes),
                "Mixue routes to center:access-code");
        String b1 = "";
        String c1 = "";
        String c2 = "";
        for (FluidTemplateSpec.TextItem t : mixueSpec.texts) {
            if ("B1".equals(t.level)) b1 = t.text;
            if ("C1".equals(t.level)) c1 = t.text;
            if ("C2".equals(t.level)) c2 = t.text;
        }
        check("11111".equals(b1) && "蜜雪冰城".equals(c1) && "取餐码".equals(c2),
                "Mixue B1=11111 C1=蜜雪冰城 C2=取餐码");

        // Concurrent slots: slot 0 = Mixue 11111, slot 1 = Luckin A025
        FocusData luckin = focus("A025", "取餐码", "瑞幸咖啡", -1);
        luckin.islandLeftText = "取餐码";
        luckin.islandRightText = "A025";
        luckin.brandName = "瑞幸咖啡";
        FluidTemplateSpec luckinSpec = FluidTemplateRouter.route(
                "com.heytap.health:pickup", "A025", "取餐码", null, null, luckin);
        check(luckinSpec != null, "Luckin spec built");
        try {
            MiumsCompatBridge.putGenericSlotSpec(0, mixueSpec);
            MiumsCompatBridge.putGenericSlotSpec(1, luckinSpec);
            check(MiumsCompatBridge.findGenericSpecByText("11111", "蜜雪冰城", 1) == mixueSpec,
                    "concurrent slot lookup picks Mixue slot 0 even when fallbackSlot=1");
            check(MiumsCompatBridge.findGenericSpecByText("A025", "瑞幸咖啡", 0) == luckinSpec,
                    "concurrent slot lookup picks Luckin slot 1 even when fallbackSlot=0");
        } finally {
            MiumsCompatBridge.putGenericSlotSpec(0, null);
            MiumsCompatBridge.putGenericSlotSpec(1, null);
        }

        // access-code capsule image slot allow-list prevents left+right double icon
        check(MiumsCompatBridge.isAllowedAccessCodeImageLevel("A0"), "access-code allows A0");
        check(MiumsCompatBridge.isAllowedAccessCodeImageLevel("D1"), "access-code allows D1");
        check(MiumsCompatBridge.isAllowedAccessCodeImageLevel("D19"), "access-code allows D19");
        check(!MiumsCompatBridge.isAllowedAccessCodeImageLevel("A"), "access-code blocks A");
        check(!MiumsCompatBridge.isAllowedAccessCodeImageLevel("A1"), "access-code blocks A1");
        check(!MiumsCompatBridge.isAllowedAccessCodeImageLevel("A2"), "access-code blocks A2");
        check(!MiumsCompatBridge.isAllowedAccessCodeImageLevel("D20"), "access-code blocks D20");

        // WelcomePageBuilder DND parser avoids Notification listeners false positives
        String dumpsysGranted = "Condition providers:\n  mApproved:\n    0: com.heytap.health\nNotification listeners:\n";
        String dumpsysListenerOnly = "Condition providers:\n  mApproved:\n    0: com.other.app\n"
                + "Notification listeners:\n  com.heytap.health/.Listener\n";
        check(dev.ohealth.bridge.ui.WelcomePageBuilder.parseDndGrantFromDumpsys(
                dumpsysGranted, "com.heytap.health"), "DND parser detects granted package");
        check(!dev.ohealth.bridge.ui.WelcomePageBuilder.parseDndGrantFromDumpsys(
                dumpsysListenerOnly, "com.heytap.health"), "DND parser ignores Notification listeners");
    }
}
