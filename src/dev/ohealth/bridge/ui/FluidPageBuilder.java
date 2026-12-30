package dev.ohealth.bridge.ui;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.ohealth.bridge.Config;
import dev.ohealth.bridge.feed.ExternalFeedClient;
import dev.ohealth.bridge.fluid.FluidCardStyleConfig;
import dev.ohealth.bridge.fluid.FluidCardStyleConfig.AppEntry;

/**
 * Miuix 风格的「多应用流体云」二级设置页：
 * - 顶部核心开关（启用多应用流体云 + 原生 Seedling 引擎）
 * - 非小米系统开关（默认关闭；开启后从 MiUMS 数据提供端获取流体云通知）
 * - 仅展示本地已安装且走我们流体云通道的应用（未安装自动隐藏）
 * - 左侧显示系统真实应用图标，右侧显示当前模式胶囊 + 箭头，点击跳转对比详情页
 */
final class FluidPageBuilder {
    interface Callbacks {
        void onFluidToggled(boolean checked);
        void onNonXiaomiOsToggled(boolean checked);
        void onCompatAppsChanged(String csv);
        void onOpenAppDetail(AppEntry app, String installedPkg);
    }

    static final class Controller {
        final Miuix.Switch swFluid;
        final Miuix.Switch swNonXiaomiOs;
        private final Context ctx;
        private final TextView providerStatusView;
        private final Handler mainHandler = new Handler(Looper.getMainLooper());
        private final Map<String, TextView> modePills = new LinkedHashMap<String, TextView>();
        private final Set<String> compatIds = new LinkedHashSet<String>();
        private final List<AppEntry> visibleApps = new ArrayList<AppEntry>();

        Controller(Context ctx, Miuix.Switch swFluid, Miuix.Switch swNonXiaomiOs,
                   TextView providerStatusView, String initialCsv) {
            this.ctx = ctx;
            this.swFluid = swFluid;
            this.swNonXiaomiOs = swNonXiaomiOs;
            this.providerStatusView = providerStatusView;
            this.compatIds.addAll(Config.parseCsvSet(initialCsv));
        }

        void refreshProviderStatusAsync() {
            if (providerStatusView == null) {
                return;
            }
            providerStatusView.setText("正在检测 MiUMS 数据提供端…");
            providerStatusView.setTextColor(Miuix.textSub(ctx));
            final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            Thread probe = new Thread(new Runnable() {
                @Override
                public void run() {
                    final Bundle caps = ExternalFeedClient.probeCapabilities(appCtx);
                    final boolean ok = caps != null && caps.getBoolean("ok", false);
                    final String version = caps == null ? "" : caps.getString("providerVersion", "");
                    final int activeCount = caps == null ? 0 : caps.getInt("activeCount", 0);
                    final String error = caps == null ? "no_response" : caps.getString("error", "");
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (ok) {
                                String verPart = (version == null || version.isEmpty()) ? "" : (" v" + version);
                                providerStatusView.setText(
                                        "已连接 MiUMS 提供端" + verPart + " · 活跃会话 " + activeCount + " 个");
                                providerStatusView.setTextColor(Miuix.dark(ctx) ? 0xFF34D399 : 0xFF0B875B);
                                return;
                            }
                            int warnColor = Miuix.dark(ctx) ? 0xFFFBBF24 : 0xFFD97706;
                            if ("provider_start_blocked".equals(error)) {
                                providerStatusView.setText("已安装 MiUmsVerifier，但无法拉起（请允许自启动/后台，点此重试）");
                                providerStatusView.setTextColor(warnColor);
                            } else if ("provider_outdated".equals(error)) {
                                providerStatusView.setText("已检测到 MiUmsVerifier，但版本过旧（需 v0.3.0+，点此重试）");
                                providerStatusView.setTextColor(warnColor);
                            } else if ("provider_unauthorized".equals(error)) {
                                providerStatusView.setText("MiUMS 提供端拒绝访问（请检查版本，点此重试）");
                                providerStatusView.setTextColor(warnColor);
                            } else if ("provider_untrusted".equals(error)) {
                                providerStatusView.setText("检测到非授信 MiUMS 提供端（已拦截，点此重试）");
                                providerStatusView.setTextColor(warnColor);
                            } else if ("provider_missing".equals(error)) {
                                providerStatusView.setText("未检测到 MiUMS 提供端（未安装或未启用，点此重试）");
                                providerStatusView.setTextColor(Miuix.textSub(ctx));
                            } else {
                                providerStatusView.setText("MiUMS 提供端连接失败：" + (error == null || error.isEmpty() ? "未知错误" : error) + "（点此重试）");
                                providerStatusView.setTextColor(warnColor);
                            }
                        }
                    });
                }
            }, "OHealthBridge-FeedProbe");
            probe.setDaemon(true);
            probe.start();
        }

        void registerAppRow(AppEntry app, TextView modePill) {
            visibleApps.add(app);
            modePills.put(app.id, modePill);
            refreshRow(app.id);
        }

        boolean isCompat(AppEntry app) {
            return compatIds.contains(app.id) || compatIds.contains(app.serviceId);
        }

        String setCompat(AppEntry app, boolean compat) {
            compatIds.remove(app.serviceId);
            if (compat) {
                compatIds.add(app.id);
            } else {
                compatIds.remove(app.id);
            }
            refreshRow(app.id);
            return Config.joinCsvSet(compatIds);
        }

        String setAllVisibleCompat(boolean compat) {
            for (AppEntry app : visibleApps) {
                compatIds.remove(app.serviceId);
                if (compat) {
                    compatIds.add(app.id);
                } else {
                    compatIds.remove(app.id);
                }
                refreshRow(app.id);
            }
            return Config.joinCsvSet(compatIds);
        }

        private void refreshRow(String appId) {
            TextView pill = modePills.get(appId);
            if (pill == null) return;
            boolean compat = compatIds.contains(appId);
            for (AppEntry app : visibleApps) {
                if (app.id.equals(appId) && compatIds.contains(app.serviceId)) {
                    compat = true;
                    break;
                }
            }
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(Miuix.dp(ctx, 99));
            if (compat) {
                bg.setColor(Miuix.primarySoft(ctx));
                pill.setText("兼容卡");
                pill.setTextColor(Miuix.primary(ctx));
            } else {
                bg.setColor(Miuix.dark(ctx) ? 0x2810B981 : 0x1F10B981);
                pill.setText("官方卡");
                pill.setTextColor(Miuix.dark(ctx) ? 0xFF34D399 : 0xFF0B875B);
            }
            pill.setBackground(bg);
        }
    }

    static final class BuiltPage {
        final LinearLayout root;
        final Controller controller;

        BuiltPage(LinearLayout root, Controller controller) {
            this.root = root;
            this.controller = controller;
        }
    }

    private FluidPageBuilder() {
    }

    static BuiltPage build(final Context ctx, boolean fluidEnabled, boolean nonXiaomiOs,
                           String initialCompatCsv, final Callbacks callbacks) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(ctx, 58), 0, Miuix.dp(ctx, 48));

        TextView largeTitle = Miuix.label(ctx, "多应用流体云", 31f, Miuix.textMain(ctx), true);
        largeTitle.setPadding(Miuix.dp(ctx, 24), Miuix.dp(ctx, 4), Miuix.dp(ctx, 24), Miuix.dp(ctx, 6));
        root.addView(largeTitle);

        TextView subtitle = Miuix.label(ctx,
                "仅展示本地已安装且接入 MiUMS 的流体云应用，点击查看卡片对比并切换样式",
                13f, Miuix.textSub(ctx), false);
        subtitle.setPadding(Miuix.dp(ctx, 24), 0, Miuix.dp(ctx, 24), Miuix.dp(ctx, 14));
        root.addView(subtitle);

        // 1) 核心开关卡片（统一 MiUMS 常驻驱动）
        LinearLayout coreCard = Miuix.card(ctx);
        View fluidRow = Miuix.switchRow(ctx, "启用多应用流体云",
                "所有官方卡与兼容卡统一由 MiUMS 驱动并常驻后台保活",
                fluidEnabled, new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        callbacks.onFluidToggled(checked);
                    }
                });
        Miuix.Switch swFluid = (Miuix.Switch) fluidRow.getTag();
        coreCard.addView(fluidRow);
        root.addView(coreCard);

        // 1b) 非小米系统开关卡片（单一开关，默认关闭）
        LinearLayout nonXiaomiCard = Miuix.card(ctx);
        ((LinearLayout.LayoutParams) nonXiaomiCard.getLayoutParams()).topMargin = Miuix.dp(ctx, 12);
        View nonXiaomiRow = Miuix.switchRow(ctx, "非小米系统",
                "经 MiUmsVerifier 获取流体云，小米系统请保持关闭",
                nonXiaomiOs, new Miuix.SwitchRowListener() {
                    @Override
                    public void onChanged(boolean checked) {
                        callbacks.onNonXiaomiOsToggled(checked);
                    }
                });
        Miuix.Switch swNonXiaomiOs = (Miuix.Switch) nonXiaomiRow.getTag();
        nonXiaomiCard.addView(nonXiaomiRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        Miuix.addDivider(ctx, nonXiaomiCard, 18);
        TextView providerStatusView = Miuix.label(ctx, "正在检测 MiUMS 数据提供端…",
                12f, Miuix.textSub(ctx), false);
        providerStatusView.setLineSpacing(Miuix.dp(ctx, 2), 1f);
        providerStatusView.setPadding(Miuix.dp(ctx, 18), Miuix.dp(ctx, 10),
                Miuix.dp(ctx, 18), Miuix.dp(ctx, 12));
        nonXiaomiCard.addView(providerStatusView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(nonXiaomiCard);

        final Controller controller = new Controller(
                ctx, swFluid, swNonXiaomiOs, providerStatusView, initialCompatCsv);
        providerStatusView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                controller.refreshProviderStatusAsync();
            }
        });

        // 2) 筛选本地已安装的双模式应用
        String[] groups = new String[]{"外卖与生鲜", "打车与骑行", "影音与票务"};
        Map<String, List<InstalledItem>> grouped = new LinkedHashMap<String, List<InstalledItem>>();
        int totalInstalled = 0;
        for (String group : groups) {
            List<InstalledItem> items = new ArrayList<InstalledItem>();
            for (AppEntry app : FluidCardStyleConfig.apps()) {
                if (!group.equals(app.category)) {
                    continue;
                }
                String installedPkg = FluidCardStyleConfig.findInstalledPackage(ctx, app.packages);
                if (installedPkg != null) {
                    items.add(new InstalledItem(app, installedPkg));
                    totalInstalled++;
                }
            }
            if (!items.isEmpty()) {
                grouped.put(group, items);
            }
        }

        if (totalInstalled > 0) {
            root.addView(Miuix.smallTitle(ctx, "已安装的可切换应用"));
            LinearLayout quickCard = Miuix.card(ctx);
            Button btnAllOfficial = Miuix.secondaryButton(ctx, "全部设为官方卡");
            Button btnAllCompat = Miuix.secondaryButton(ctx, "全部设为兼容卡");
            quickCard.addView(Miuix.buttonPair(ctx, btnAllOfficial, btnAllCompat));
            root.addView(quickCard);

            btnAllOfficial.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    callbacks.onCompatAppsChanged(controller.setAllVisibleCompat(false));
                }
            });
            btnAllCompat.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    callbacks.onCompatAppsChanged(controller.setAllVisibleCompat(true));
                }
            });

            for (Map.Entry<String, List<InstalledItem>> entry : grouped.entrySet()) {
                root.addView(Miuix.smallTitle(ctx, entry.getKey()));
                LinearLayout card = Miuix.card(ctx);
                List<InstalledItem> items = entry.getValue();
                for (int i = 0; i < items.size(); i++) {
                    if (i > 0) {
                        Miuix.addDivider(ctx, card, 64);
                    }
                    card.addView(buildInstalledAppRow(ctx, items.get(i), controller, callbacks));
                }
                root.addView(card);
            }
        } else {
            root.addView(Miuix.smallTitle(ctx, "已安装的可切换应用"));
            LinearLayout emptyCard = Miuix.card(ctx);
            emptyCard.addView(Miuix.infoRow(ctx,
                    "未检测到已安装的受支持应用",
                    "安装受支持的外卖、打车、骑行或票务应用后将自动显示在此处",
                    null, 0, 0, false, null));
            root.addView(emptyCard);
        }

        // 3) 固定专属原生模板（仅展示已安装的）
        String[][] fixedCandidates = new String[][]{
                {"高德地图导航", "536879184 · 原生导航与转向箭头", "com.autonavi.minimap"},
                {"百度地图导航与公交", "536879239 · 实时导航与多站进度", "com.baidu.BaiduMap"},
                {"铁路 12306 / 航班出行", "536877079 / 536872751 · 行程与检票口",
                        "com.MobileTicket,com.umetrip.android.msky.app,ctrip.android.view,com.Qunar"},
                {"快递取件码（超级岛）", "536878933 · 多槽位大码与 3D 包裹图",
                        "com.cainiao.wireless,com.miui.voiceassist,com.miui.personalassistant"}
        };
        List<FixedItem> visibleFixed = new ArrayList<FixedItem>();
        for (String[] item : fixedCandidates) {
            String pkg = FluidCardStyleConfig.findInstalledPackage(ctx, item[2].split(","));
            if (pkg != null) {
                visibleFixed.add(new FixedItem(item[0], item[1], pkg));
            }
        }
        root.addView(Miuix.smallTitle(ctx, "固定专属原生模板"));
        LinearLayout fixedCard = Miuix.card(ctx);
        for (int i = 0; i < visibleFixed.size(); i++) {
            if (i > 0) {
                Miuix.addDivider(ctx, fixedCard, 64);
            }
            FixedItem fi = visibleFixed.get(i);
            LinearLayout row = Miuix.row(ctx);
            View icon = FluidAppDetailBuilder.buildAppIconView(
                    ctx, fi.pkg, fi.title.substring(0, 1), Miuix.primary(ctx), 36, 10);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                    Miuix.dp(ctx, 36), Miuix.dp(ctx, 36));
            iLp.rightMargin = Miuix.dp(ctx, 12);
            row.addView(icon, iLp);

            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(Miuix.label(ctx, fi.title, 14.5f, Miuix.textMain(ctx), true));
            TextView sub = Miuix.label(ctx, fi.subtitle, 11.5f, Miuix.textSub(ctx), false);
            sub.setPadding(0, Miuix.dp(ctx, 2), 0, 0);
            texts.addView(sub);
            row.addView(texts, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(Miuix.pill(ctx, "MiUMS", Miuix.primarySoft(ctx), Miuix.primary(ctx)));
            fixedCard.addView(row);
        }
        if (!visibleFixed.isEmpty()) {
            Miuix.addDivider(ctx, fixedCard, 64);
        }
        LinearLayout genericRow = Miuix.row(ctx);
        View gIcon = Miuix.iconBadge(ctx, Miuix.ICON_CLOUD, Miuix.primary(ctx), Miuix.primarySoft(ctx));
        LinearLayout.LayoutParams giLp = new LinearLayout.LayoutParams(
                Miuix.dp(ctx, 36), Miuix.dp(ctx, 36));
        giLp.rightMargin = Miuix.dp(ctx, 12);
        genericRow.addView(gIcon, giLp);
        LinearLayout gTexts = new LinearLayout(ctx);
        gTexts.setOrientation(LinearLayout.VERTICAL);
        gTexts.addView(Miuix.label(ctx, "其他通用焦点通知", 14.5f, Miuix.textMain(ctx), true));
        TextView gSub = Miuix.label(ctx, "536878999 · 统一接入 MiUMS 兼容通道", 11.5f, Miuix.textSub(ctx), false);
        gSub.setPadding(0, Miuix.dp(ctx, 2), 0, 0);
        gTexts.addView(gSub);
        genericRow.addView(gTexts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        genericRow.addView(Miuix.pill(ctx, "MiUMS", Miuix.primarySoft(ctx), Miuix.primary(ctx)));
        fixedCard.addView(genericRow);
        root.addView(fixedCard);

        return new BuiltPage(root, controller);
    }

    private static View buildInstalledAppRow(Context ctx, final InstalledItem item,
                                             final Controller controller,
                                             final Callbacks callbacks) {
        final AppEntry app = item.app;
        LinearLayout row = Miuix.row(ctx);
        row.setClickable(true);
        row.setMinimumHeight(Miuix.dp(ctx, 60));

        View icon = FluidAppDetailBuilder.buildAppIconView(
                ctx, item.installedPkg, app.shortLabel, app.accentColor, 36, 10);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                Miuix.dp(ctx, 36), Miuix.dp(ctx, 36));
        iLp.rightMargin = Miuix.dp(ctx, 12);
        row.addView(icon, iLp);

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Miuix.label(ctx, app.title, 14.5f, Miuix.textMain(ctx), true));
        TextView sub = Miuix.label(ctx, app.subtitle, 11.5f, Miuix.textSub(ctx), false);
        sub.setPadding(0, Miuix.dp(ctx, 2), 0, 0);
        texts.addView(sub);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView modePill = Miuix.pill(ctx, "官方卡", 0x1F10B981, 0xFF0B875B);
        modePill.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mpLp.leftMargin = Miuix.dp(ctx, 8);
        row.addView(modePill, mpLp);

        Miuix.IconView chevron = new Miuix.IconView(
                ctx, Miuix.ICON_CHEVRON, Miuix.textTertiary(ctx), 2.0f);
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                Miuix.dp(ctx, 16), Miuix.dp(ctx, 16));
        chLp.leftMargin = Miuix.dp(ctx, 6);
        row.addView(chevron, chLp);

        controller.registerAppRow(app, modePill);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                callbacks.onOpenAppDetail(app, item.installedPkg);
            }
        });
        return row;
    }

    private static final class InstalledItem {
        final AppEntry app;
        final String installedPkg;

        InstalledItem(AppEntry app, String installedPkg) {
            this.app = app;
            this.installedPkg = installedPkg;
        }
    }

    private static final class FixedItem {
        final String title;
        final String subtitle;
        final String pkg;

        FixedItem(String title, String subtitle, String pkg) {
            this.title = title;
            this.subtitle = subtitle;
            this.pkg = pkg;
        }
    }
}
