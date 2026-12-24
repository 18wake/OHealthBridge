package dev.ohealth.bridge.ui;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.lang.reflect.Method;

import dev.ohealth.bridge.HookEntry;

/**
 * 「关于」页构建器：
 * - 精修 Omi 品牌矢量图标 + 名称/副标题/动态版本
 * - 平铺圆形头像「开发者」卡片（3 人）
 * - 「感谢名单」双标签分段卡片（「开源致谢」 / 「捐赠名单」）
 * - 「当前系统信息」（运行时真实读取）
 * - 「适配信息」（无「作用域覆盖」）
 * - 「引用与开源组件」及第三方版权声明
 */
final class AboutPageBuilder {

    private AboutPageBuilder() {
    }

    static LinearLayout build(final Context c, final Runnable onOpenDonate) {
        final LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(c, 58), 0, Miuix.dp(c, 116));

        // 大标题
        TextView largeTitle = Miuix.label(c, "关于", 31f, Miuix.textMain(c), true);
        largeTitle.setPadding(Miuix.dp(c, 24), Miuix.dp(c, 4), Miuix.dp(c, 24), Miuix.dp(c, 10));
        root.addView(largeTitle);

        // 居中品牌区
        LinearLayout hero = new LinearLayout(c);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(Miuix.dp(c, 24), Miuix.dp(c, 16), Miuix.dp(c, 24), Miuix.dp(c, 18));

        OmiLogoView logo = new OmiLogoView(c);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Miuix.dp(c, 212), Miuix.dp(c, 118));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        logoLp.bottomMargin = Miuix.dp(c, 12);
        hero.addView(logo, logoLp);

        LinearLayout.LayoutParams centerTextLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);

        TextView appName = Miuix.label(c, "OHealthBridge", 27f, Miuix.textMain(c), true);
        appName.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.addView(appName, centerTextLp);

        TextView tagline = Miuix.label(c, "Bridge OPPO Watch to HyperOS", 14f, Miuix.textSub(c), false);
        tagline.setGravity(Gravity.CENTER_HORIZONTAL);
        tagline.setPadding(0, Miuix.dp(c, 6), 0, 0);
        hero.addView(tagline, new LinearLayout.LayoutParams(centerTextLp));

        TextView version = Miuix.label(c,
                "版本 " + HookEntry.MODULE_VERSION + " (API 102) - MiUMS",
                12.5f, Miuix.textSub(c), false);
        version.setGravity(Gravity.CENTER_HORIZONTAL);
        version.setPadding(0, Miuix.dp(c, 8), 0, 0);
        hero.addView(version, new LinearLayout.LayoutParams(centerTextLp));

        root.addView(hero, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        // 开发者（平铺圆形头像卡片）
        root.addView(Miuix.smallTitle(c, "开发者"));
        LinearLayout devCard = Miuix.card(c);
        devCard.addView(developerRow(c, "ui/avatar_18wake.png", "18", 0xFF6E8BFF, 0xFF4E6DF5,
                "18wake", "主开发者", "github.com/18wake · 维护与 MiUMS 集成",
                "https://github.com/18wake"));
        Miuix.addDivider(c, devCard, 78);
        devCard.addView(developerRow(c, "ui/avatar_edgeofendlessworld.png", "ED", 0xFF0EA5E9, 0xFF2563EB,
                "edgeofendlessworld", "主开发者", "流体云解析、手表相机与音乐控制兼容",
                "https://github.com/edgeofendlessworld"));
        Miuix.addDivider(c, devCard, 78);
        devCard.addView(developerRow(c, "ui/avatar_yumesemi.png", "YS", 0xFF10B981, 0xFF14B8A6,
                "@YumeSemi", "项目贡献者", "步数与消耗 24 小时分时柱状图恢复",
                "https://github.com/YumeSemi"));
        root.addView(devCard);

        // 感谢名单（双标签切换：开源致谢 / 捐赠名单）
        root.addView(Miuix.smallTitle(c, "感谢名单"));
        root.addView(buildThanksCard(c, onOpenDonate));

        // 当前系统信息
        root.addView(Miuix.smallTitle(c, "当前系统信息"));
        LinearLayout sysCard = Miuix.card(c);
        sysCard.addView(Miuix.infoRow(c, Build.MODEL == null ? "Unknown" : Build.MODEL, "机型",
                null, 0, 0, false, null));
        Miuix.addDivider(c, sysCard);
        sysCard.addView(Miuix.infoRow(c, resolveSystemVersion(), "系统版本",
                null, 0, 0, false, null));
        Miuix.addDivider(c, sysCard);
        sysCard.addView(Miuix.infoRow(c, resolveHostVersion(c), "宿主版本",
                null, 0, 0, false, null));
        Miuix.addDivider(c, sysCard);
        sysCard.addView(Miuix.infoRow(c, RemoteSettings.getFrameworkSummary(), "Xposed 框架",
                null, 0, 0, false, null));
        root.addView(sysCard);

        // 适配信息（已移除「作用域覆盖」）
        root.addView(Miuix.smallTitle(c, "适配信息"));
        LinearLayout adaptCard = Miuix.card(c);
        adaptCard.addView(Miuix.infoRow(c, "MiUMS + 原生 Seedling 引擎", "流体云架构",
                null, 0, 0, false, null));
        Miuix.addDivider(c, adaptCard);
        adaptCard.addView(Miuix.infoRow(c, "18wake/OHealthBridge", "开源仓库 · MIT 许可",
                null, 0, 0, true, openUrlListener(c, "https://github.com/18wake/OHealthBridge")));
        root.addView(adaptCard);

        // 引用与开源组件
        root.addView(Miuix.smallTitle(c, "引用与开源组件"));
        LinearLayout refCard = Miuix.card(c);
        int licBg = Miuix.surfaceHigh(c);
        int licFg = Miuix.textSub(c);
        refCard.addView(Miuix.infoRow(c, "OHealthBridge", "github.com/18wake/OHealthBridge",
                "MIT", licBg, licFg, false, openUrlListener(c, "https://github.com/18wake/OHealthBridge")));
        Miuix.addDivider(c, refCard);
        refCard.addView(Miuix.infoRow(c, "Miuix", "github.com/compose-miuix-ui/miuix · UI 组件库",
                "Apache-2.0", licBg, licFg, false, openUrlListener(c, "https://github.com/compose-miuix-ui/miuix")));
        Miuix.addDivider(c, refCard);
        refCard.addView(Miuix.infoRow(c, "AndroidLiquidGlass", "github.com/Kyant0/AndroidLiquidGlass · 液态玻璃底部悬浮栏",
                "Apache-2.0", licBg, licFg, false, openUrlListener(c, "https://github.com/Kyant0/AndroidLiquidGlass")));
        Miuix.addDivider(c, refCard);
        refCard.addView(Miuix.infoRow(c, "DexKit", "github.com/LuckyPray/DexKit · 运行时特征定位",
                "LGPL-3.0", licBg, licFg, false, openUrlListener(c, "https://github.com/LuckyPray/DexKit")));
        Miuix.addDivider(c, refCard);
        refCard.addView(Miuix.infoRow(c, "FlatBuffers", "github.com/google/flatbuffers · 序列化组件",
                "Apache-2.0", licBg, licFg, false, openUrlListener(c, "https://github.com/google/flatbuffers")));
        Miuix.addDivider(c, refCard);
        TextView rights = Miuix.noteRow(c,
                "本界面设计遵循 Miuix 与 AndroidLiquidGlass 开源组件规范。以上第三方开源组件版权归各自作者与组织所有，并按其对应开源协议分发使用。");
        rights.setBackgroundColor(Miuix.dark(c) ? 0x0AFFFFFF : 0x08000000);
        refCard.addView(rights);
        root.addView(refCard);

        return root;
    }

    private static View developerRow(final Context c, String avatarAsset, String initials,
                                     int startColor, int endColor,
                                     String name, String role, String desc, final String url) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Miuix.dp(c, 18), Miuix.dp(c, 15), Miuix.dp(c, 18), Miuix.dp(c, 15));
        row.setClickable(true);

        row.addView(loadAvatarView(c, avatarAsset, initials, startColor, endColor, 46));

        LinearLayout info = new LinearLayout(c);
        info.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.leftMargin = Miuix.dp(c, 14);

        LinearLayout nameLine = new LinearLayout(c);
        nameLine.setOrientation(LinearLayout.HORIZONTAL);
        nameLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView nameTv = Miuix.label(c, name, 16f, Miuix.textMain(c), true);
        nameLine.addView(nameTv);
        TextView roleTv = Miuix.pill(c, role, Miuix.primarySoft(c), Miuix.primary(c));
        LinearLayout.LayoutParams roleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        roleLp.leftMargin = Miuix.dp(c, 8);
        nameLine.addView(roleTv, roleLp);
        info.addView(nameLine);

        TextView descTv = Miuix.label(c, desc, 13f, Miuix.textSub(c), false);
        descTv.setLineSpacing(Miuix.dp(c, 2), 1f);
        descTv.setPadding(0, Miuix.dp(c, 3), 0, 0);
        info.addView(descTv);
        row.addView(info, infoLp);

        Miuix.IconView chev = new Miuix.IconView(c, Miuix.ICON_CHEVRON, Miuix.textTertiary(c), 2.0f);
        LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(Miuix.dp(c, 18), Miuix.dp(c, 18));
        chevLp.leftMargin = Miuix.dp(c, 8);
        row.addView(chev, chevLp);

        row.setOnClickListener(openUrlListener(c, url));
        return row;
    }

    private static View loadAvatarView(Context c, String assetPath, String initials,
                                       int startColor, int endColor, int sizeDp) {
        Bitmap bm = null;
        InputStream in = null;
        try {
            in = c.getAssets().open(assetPath);
            bm = BitmapFactory.decodeStream(in);
        } catch (Throwable ignored) {
            bm = null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (bm == null) {
            return Miuix.circleAvatar(c, initials, startColor, endColor, sizeDp);
        }
        ImageView iv = new ImageView(c);
        int size = Miuix.dp(c, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setImageBitmap(bm);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        iv.setClipToOutline(true);
        return iv;
    }

    private static View buildThanksCard(final Context c, final Runnable onOpenDonate) {
        LinearLayout card = Miuix.card(c);

        // 分段切换器
        LinearLayout segWrap = new LinearLayout(c);
        segWrap.setPadding(Miuix.dp(c, 14), Miuix.dp(c, 12), Miuix.dp(c, 14), Miuix.dp(c, 4));
        LinearLayout seg = new LinearLayout(c);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(Miuix.dp(c, 3), Miuix.dp(c, 3), Miuix.dp(c, 3), Miuix.dp(c, 3));
        GradientDrawable segBg = new GradientDrawable();
        segBg.setColor(Miuix.surfaceHigh(c));
        segBg.setCornerRadius(Miuix.dp(c, 12));
        seg.setBackground(segBg);

        final TextView tabAck = segTabButton(c, "开源致谢");
        final TextView tabDonate = segTabButton(c, "捐赠名单");
        seg.addView(tabAck, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        seg.addView(tabDonate, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        segWrap.addView(seg, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(segWrap);

        // 开源致谢面板
        final LinearLayout panelAck = new LinearLayout(c);
        panelAck.setOrientation(LinearLayout.VERTICAL);
        panelAck.addView(Miuix.infoRow(c, "酷安@无心者眠", "WatchBridge · 取餐码三态与融合手表卡",
                null, 0, 0, false, null));
        Miuix.addDivider(c, panelAck);
        panelAck.addView(Miuix.infoRow(c, "V0idream", "AutoSnoreOnSleep · 入睡自动鼾声监测参考",
                null, 0, 0, false, null));
        Miuix.addDivider(c, panelAck);
        panelAck.addView(Miuix.infoRow(c, "酷安@阿玥玥玥", "提供原生转发思路",
                null, 0, 0, false, null));
        card.addView(panelAck);

        // 捐赠名单面板
        final LinearLayout panelDonate = new LinearLayout(c);
        panelDonate.setOrientation(LinearLayout.VERTICAL);
        panelDonate.setVisibility(View.GONE);
        panelDonate.addView(Miuix.infoRow(c, "酷安@迷失在不见灯塔的爱尔兰", "感谢支持项目持续维护",
                "¥30", Miuix.heartSoft(c), Miuix.heart(c), false, null));
        Miuix.addDivider(c, panelDonate);

        LinearLayout footer = new LinearLayout(c);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(Miuix.dp(c, 18), Miuix.dp(c, 12), Miuix.dp(c, 18), Miuix.dp(c, 13));
        footer.setClickable(true);
        TextView hint = Miuix.label(c, "想支持项目开发？", 12.5f, Miuix.textSub(c), false);
        footer.addView(hint, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView go = Miuix.label(c, "查看捐赠页", 12.5f, Miuix.heart(c), true);
        footer.addView(go);
        Miuix.IconView chev = new Miuix.IconView(c, Miuix.ICON_CHEVRON, Miuix.heart(c), 2.0f);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(Miuix.dp(c, 15), Miuix.dp(c, 15));
        cLp.leftMargin = Miuix.dp(c, 2);
        footer.addView(chev, cLp);
        footer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (onOpenDonate != null) {
                    onOpenDonate.run();
                }
            }
        });
        panelDonate.addView(footer);
        card.addView(panelDonate);

        final Runnable selectAck = new Runnable() {
            @Override
            public void run() {
                applySegState(c, tabAck, true);
                applySegState(c, tabDonate, false);
                panelAck.setVisibility(View.VISIBLE);
                panelDonate.setVisibility(View.GONE);
            }
        };
        final Runnable selectDonate = new Runnable() {
            @Override
            public void run() {
                applySegState(c, tabAck, false);
                applySegState(c, tabDonate, true);
                panelAck.setVisibility(View.GONE);
                panelDonate.setVisibility(View.VISIBLE);
            }
        };
        tabAck.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectAck.run();
            }
        });
        tabDonate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectDonate.run();
            }
        });
        selectAck.run();
        return card;
    }

    private static TextView segTabButton(Context c, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Miuix.dp(c, 10), Miuix.dp(c, 7), Miuix.dp(c, 10), Miuix.dp(c, 7));
        tv.setClickable(true);
        return tv;
    }

    private static void applySegState(Context c, TextView tv, boolean active) {
        tv.setTextColor(active ? Miuix.textMain(c) : Miuix.textSub(c));
        if (active) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Miuix.cardBg(c));
            bg.setCornerRadius(Miuix.dp(c, 9));
            tv.setBackground(bg);
        } else {
            tv.setBackground(null);
        }
    }

    private static String resolveSystemVersion() {
        String androidVer = "Android " + Build.VERSION.RELEASE;
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            String hyperOs = (String) get.invoke(null, "ro.mi.os.version.name", "");
            if (hyperOs != null && !hyperOs.trim().isEmpty()) {
                return hyperOs.trim() + " (" + androidVer + ")";
            }
        } catch (Throwable ignored) {
        }
        return androidVer + " (API " + Build.VERSION.SDK_INT + ")";
    }

    private static String resolveHostVersion(Context c) {
        try {
            PackageInfo info = c.getPackageManager().getPackageInfo(HookEntry.TARGET_PKG, 0);
            if (info != null && info.versionName != null) {
                return "OPPO 健康 v" + info.versionName;
            }
        } catch (Throwable ignored) {
        }
        return "OPPO 健康（未安装）";
    }

    private static View.OnClickListener openUrlListener(final Context c, final String url) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(i);
                } catch (Throwable ignored) {
                }
            }
        };
    }
}
