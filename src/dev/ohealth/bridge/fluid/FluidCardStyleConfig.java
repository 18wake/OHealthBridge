package dev.ohealth.bridge.fluid;

import android.content.Context;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.ui.CameraSettings;

/**
 * Per-app card style configuration for the 10 dual-mode adapted apps.
 *
 * <p>Both modes run inside MiUMS lifecycle (subscription ledger, orphan sweep,
 * removal sync, and 10-min keepalive): {@code 官方卡} uses the official signed
 * OPPO WATCH Lite UPK, while {@code 兼容卡} renders the classic
 * {@link FluidTemplateRouter} card through {@link MiumsCompatBridge}.</p>
 */
public final class FluidCardStyleConfig {
    public static final class AppEntry {
        public final String id;
        public final String serviceId;
        public final String title;
        public final String subtitle;
        public final String category;
        public final String shortLabel;
        public final int accentColor;
        public final String[] packages;

        AppEntry(String id, String serviceId, String title, String subtitle,
                 String category, String shortLabel, int accentColor, String[] packages) {
            this.id = id;
            this.serviceId = serviceId;
            this.title = title;
            this.subtitle = subtitle;
            this.category = category;
            this.shortLabel = shortLabel;
            this.accentColor = accentColor;
            this.packages = packages == null ? new String[0] : packages.clone();
        }
    }

    private static final List<AppEntry> APPS = Collections.unmodifiableList(Arrays.asList(
            new AppEntry("taobao", "536878642", "淘宝闪购",
                    "淘宝 App 内外卖与即时配送", "外卖与生鲜", "闪", 0xFFFF6A00,
                    new String[]{"com.taobao.taobao"}),
            new AppEntry("meituan", "536878029", "美团 / 美团外卖",
                    "美团主包与美团外卖独立包订单进度", "外卖与生鲜", "美", 0xFFF5B700,
                    new String[]{"com.sankuai.meituan.takeoutnew", "com.sankuai.meituan"}),
            new AppEntry("eleme", "536878973", "饿了么",
                    "饿了么餐饮与零售配送进度", "外卖与生鲜", "饿", 0xFF009DFF,
                    new String[]{"me.ele"}),
            new AppEntry("jd_takeout", "536878631", "京东外卖",
                    "京东秒送与餐饮外卖订单进度", "外卖与生鲜", "京", 0xFFFF3B30,
                    new String[]{"com.jingdong.app.mall"}),
            new AppEntry("pupu", "536878835", "朴朴生鲜",
                    "朴朴超市五节点备货与配送进度", "外卖与生鲜", "朴", 0xFF00B87C,
                    new String[]{"com.pupumall.customer"}),

            new AppEntry("didi", "536879187", "滴滴出行",
                    "呼叫、接驾、到达上车点与行程进度", "打车与骑行", "滴", 0xFFFF7A00,
                    new String[]{"com.sdu.didi.psnger"}),
            new AppEntry("amap_taxi", "536879321", "高德打车",
                    "高德原生广播与焦点通知打车履约", "打车与骑行", "高", 0xFF3883FD,
                    new String[]{"com.autonavi.minimap"}),
            new AppEntry("hellobike", "536878855", "哈啰单车",
                    "哈啰单车与助力车骑行时长及状态", "打车与骑行", "哈", 0xFF00A6FF,
                    new String[]{"com.jingyao.easybike"}),

            new AppEntry("taopiaopiao", "536878360", "淘票票",
                    "电影场次、影院影厅与座位提醒", "影音与票务", "票", 0xFFFF4D6D,
                    new String[]{"com.taobao.movie.android"}),
            new AppEntry("damai", "536878300", "大麦",
                    "演出抢票倒计时与开演入场提醒", "影音与票务", "麦", 0xFFFF2E63,
                    new String[]{"cn.damai"})
    ));

    private static final Map<String, AppEntry> BY_SERVICE_ID;
    static {
        Map<String, AppEntry> map = new LinkedHashMap<String, AppEntry>();
        for (AppEntry entry : APPS) {
            map.put(entry.serviceId, entry);
        }
        BY_SERVICE_ID = Collections.unmodifiableMap(map);
    }

    private FluidCardStyleConfig() {
    }

    public static List<AppEntry> apps() {
        return APPS;
    }

    /** Returns the first locally installed package from {@code packages}, or {@code null}. */
    public static String findInstalledPackage(Context context, String[] packages) {
        if (context == null || packages == null || packages.length == 0) {
            return null;
        }
        android.content.pm.PackageManager pm = context.getPackageManager();
        for (String pkg : packages) {
            if (pkg == null || pkg.isEmpty()) {
                continue;
            }
            try {
                pm.getApplicationInfo(pkg, 0);
                return pkg;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** Returns only dual-mode apps that are locally installed on this device. */
    public static List<AppEntry> installedApps(Context context) {
        List<AppEntry> out = new java.util.ArrayList<AppEntry>();
        for (AppEntry entry : APPS) {
            if (findInstalledPackage(context, entry.packages) != null) {
                out.add(entry);
            }
        }
        return out;
    }

    public static AppEntry forServiceId(String serviceId) {
        return serviceId == null ? null : BY_SERVICE_ID.get(serviceId);
    }

    public static boolean useCompatCard(Context context, String serviceId) {
        if (serviceId == null || serviceId.isEmpty()) {
            return false;
        }
        String remoteCsv = null;
        try {
            remoteCsv = CameraSettings.readFluidCompatApps(context);
        } catch (Throwable ignored) {
        }
        if (remoteCsv != null) {
            return matchesCompatSet(Config.parseCsvSet(remoteCsv), serviceId);
        }
        return useCompatCard(serviceId);
    }

    public static boolean useCompatCard(String serviceId) {
        if (serviceId == null || serviceId.isEmpty()) {
            return false;
        }
        try {
            return matchesCompatSet(Config.get().fluidCompatApps, serviceId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean matchesCompatSet(Set<String> compatSet, String serviceId) {
        if (compatSet == null || compatSet.isEmpty() || serviceId == null) {
            return false;
        }
        if (compatSet.contains(serviceId)) {
            return true;
        }
        AppEntry entry = BY_SERVICE_ID.get(serviceId);
        return entry != null && compatSet.contains(entry.id);
    }
}
