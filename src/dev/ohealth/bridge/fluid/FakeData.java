/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.ohealth.bridge.Xp;

/**
 * 伪造流体云设置页所需的两份数据。
 */
final class FakeData {

    private static final String TAG = "OHealthBridge.Fluid";

    private static final String[][] FALLBACK = {
            {"com.baidu.BaiduMap", "百度地图", "10023", "0"},
            {"com.autonavi.minimap", "高德地图", "10041", "0"},
            {"com.sdu.didi.psnger", "滴滴出行", "10116", "0"},
            {"me.ele", "饿了么", "10054", "0"},
            {"com.sankuai.meituan", "美团", "10015", "0"},
            {"com.sankuai.meituan.takeoutnew", "美团外卖", "10177", "0"},
            {"com.jingdong.app.mall", "京东", "10019", "0"},
            {"com.taobao.taobao", "淘宝", "10035", "0"},
            {"com.umetrip.android.msky.app", "航旅纵横", "10049", "0"},
            {"com.crgt.ilife", "国铁吉讯", "10032", "0"},
            {"com.MobileTicket", "12306", "10137", "0"},
            {"com.eg.android.AlipayGphone", "支付宝", "10013", "0"},
            {"com.dianping.v1", "大众点评", "10074", "0"},
            {"com.jingyao.easybike", "哈啰", "10240", "0"},
            {"cn.damai", "大麦", "10191", "0"},
            {"com.taobao.movie.android", "淘票票", "10086", "0"},
            {"com.pupumall.customer", "朴朴超市", "10241", "0"},
            {"com.teamtalk.im", "TeamTalk", "10078", "0"},
            {"com.heytap.health:pickup", "取单码提醒", "", "1"},
            {"com.heytap.health:carlock", "离车安心提醒服务", "", "1"},
            {"com.heytap.health:safeguard", "出行守护", "268451926", "1"},
            {"com.heytap.health:touchwf", "一碰传表盘", "268452027", "1"},
    };

    /**
     * 暂时隐藏 OPPO 健康下属的私有子服务（carlock / express / pickup），
     * 仅在设置页列表中屏蔽；下属的 com.heytap.health:safeguard 保留不隐藏。
     */
    private static final Set<String> HIDDEN_SETTINGS_PKGS = new HashSet<>(Arrays.asList(
            "com.heytap.health:carlock",
            "com.heytap.health:express",
            "com.heytap.health:pickup"
    ));

    /** 根据 brandCode（如 10041）或 hostPkgName 解析 {hostPkgName, appName}。 */
    static String[] resolveByIdOrPkg(ClassLoader cl, String idOrPkg) {
        if (idOrPkg == null || idOrPkg.isEmpty()) {
            return new String[]{"", ""};
        }
        for (App app : resolveApps(cl)) {
            if (idOrPkg.equals(app.brandCode) || idOrPkg.equals(app.hostPkgName)) {
                final String name = app.appName.isEmpty() ? app.hostPkgName : app.appName;
                return new String[]{app.hostPkgName, name};
            }
        }
        return new String[]{idOrPkg, idOrPkg};
    }

    private FakeData() {
    }

    static String fluidAppListJson(ClassLoader cl) {
        final StringBuilder sb = new StringBuilder(2048).append('[');
        boolean first = true;

        for (App app : resolveApps(cl)) {
            if (HIDDEN_SETTINGS_PKGS.contains(app.hostPkgName)) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{')
                    .append("\"hostPkgName\":\"").append(esc(app.hostPkgName)).append('"')
                    .append(",\"appName\":\"").append(esc(app.appName)).append('"')
                    .append(",\"summaryId\":0")
                    .append(",\"summary\":\"\"").append(",\"summaryEn\":\"\"")
                    .append(",\"summaryTr\":\"\"")
                    .append(",\"brandCode\":\"").append(esc(app.brandCode)).append('"')
                    .append(",\"systemService\":").append(app.systemService)
                    .append(",\"iconId\":0")
                    .append(",\"iconUrl\":\"\"")
                    .append(",\"serviceIdList\":[]")
                    .append(",\"appVersion\":0")
                    .append('}');
        }
        return sb.append(']').toString();
    }

    static String brandListJson(ClassLoader cl) {
        final StringBuilder sb = new StringBuilder(2048).append('[');
        boolean first = true;

        for (App app : resolveApps(cl)) {
            if (HIDDEN_SETTINGS_PKGS.contains(app.hostPkgName)) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('{')
                    .append("\"systemApp\":").append(app.systemService == 1)
                    .append(",\"brandCode\":\"").append(esc(app.brandCode)).append('"')
                    .append(",\"brandSwitch\":1")
                    .append(",\"brandName\":\"").append(esc(app.appName)).append('"')
                    .append(",\"brandIcon\":\"\"")
                    .append(",\"hostPkgName\":\"").append(esc(app.hostPkgName)).append('"')
                    .append('}');
        }
        return sb.append(']').toString();
    }

    private static final class App {
        final String hostPkgName;
        final String appName;
        final String brandCode;
        final int systemService;

        App(String hostPkgName, String appName, String brandCode, int systemService) {
            this.hostPkgName = hostPkgName == null ? "" : hostPkgName;
            this.appName = appName == null ? "" : appName;
            this.brandCode = brandCode == null ? "" : brandCode;
            this.systemService = systemService;
        }
    }

    private static List<App> resolveApps(ClassLoader cl) {
        try {
            final Object raw = OHealthCompat.getDefaultApps(cl);
            if (!(raw instanceof List)) {
                throw new IllegalStateException("defaultApps() did not return a List");
            }

            @SuppressWarnings("unchecked")
            final List<Object> list = (List<Object>) raw;
            final ArrayList<App> out = new ArrayList<>(list.size());
            for (Object o : list) {
                if (o == null) {
                    continue;
                }
                final Class<?> c = o.getClass();
                out.add(new App(
                        str(call(c, o, "getHostPkgName")),
                        str(call(c, o, "getAppName")),
                        str(call(c, o, "getBrandCode")),
                        num(call(c, o, "getSystemService"))));
            }
            Xp.log(TAG, "FakeData: resolved " + out.size() + " apps from FluidConfigCenter.defaultApps()");
            return out;
        } catch (Throwable t) {
            Xp.log(TAG, "FakeData: defaultApps() unavailable (" + t.getClass().getSimpleName()
                    + "), using fallback list of " + FALLBACK.length);
            final ArrayList<App> out = new ArrayList<>(FALLBACK.length);
            for (String[] row : FALLBACK) {
                out.add(new App(row[0], row[1], row[2], Integer.parseInt(row[3])));
            }
            return Collections.unmodifiableList(out);
        }
    }

    private static Object call(Class<?> c, Object self, String name) {
        try {
            final Method m = c.getMethod(name);
            m.setAccessible(true);
            return m.invoke(self);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static int num(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }

    private static String esc(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            final char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.toString();
    }
}
