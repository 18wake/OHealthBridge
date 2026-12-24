package dev.ohealth.bridge.ui;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.ohealth.bridge.fluid.FluidCardStyleConfig.AppEntry;

/**
 * 流体云应用卡片对比详情页（第 3 级页面，纯 Java 8 原生 View + Canvas 绘制）。
 * 展示同一应用的「官方原生卡 (MiUMS Lite UPK)」与「兼容卡片 (MiUMS StandardTree)」
 * 手表端胶囊与展开卡片效果，点击任一卡片即选中并自动保存。
 */
final class FluidAppDetailBuilder {
    interface OnStyleSelectedListener {
        void onSelected(AppEntry app, boolean useCompat);
    }

    private static final class CardSample {
        final int bgStart;
        final int bgEnd;
        final String capLeft;
        final String capRight;
        final int capRightColor;
        final CharSequence title;
        final String sub;
        final String extra;
        final String posterLabel;
        final int accentColor;
        final int progressPct;
        final String[] nodes;
        final String footLeft;
        final String footRight;
        final int footRightColor;
        final boolean footMono;
        final String note;

        CardSample(int bgStart, int bgEnd, String capLeft, String capRight, int capRightColor,
                   CharSequence title, String sub, String extra, String posterLabel,
                   int accentColor, int progressPct, String[] nodes,
                   String footLeft, String footRight, int footRightColor, boolean footMono,
                   String note) {
            this.bgStart = bgStart;
            this.bgEnd = bgEnd;
            this.capLeft = capLeft;
            this.capRight = capRight;
            this.capRightColor = capRightColor;
            this.title = title;
            this.sub = sub;
            this.extra = extra;
            this.posterLabel = posterLabel;
            this.accentColor = accentColor;
            this.progressPct = progressPct;
            this.nodes = nodes;
            this.footLeft = footLeft;
            this.footRight = footRight;
            this.footRightColor = footRightColor;
            this.footMono = footMono;
            this.note = note;
        }
    }

    private FluidAppDetailBuilder() {
    }

    static View build(final Context ctx, final AppEntry app, String installedPkg,
                      boolean currentCompat, final OnStyleSelectedListener listener) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(ctx, 58), 0, Miuix.dp(ctx, 48));

        // 顶部应用头图：系统真实应用图标 + 标题 + 包名/ServiceId
        LinearLayout hero = new LinearLayout(ctx);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(Miuix.dp(ctx, 22), Miuix.dp(ctx, 6), Miuix.dp(ctx, 22), Miuix.dp(ctx, 16));

        View heroIcon = buildAppIconView(ctx, installedPkg, app.shortLabel, app.accentColor, 48, 12);
        LinearLayout.LayoutParams hiLp = new LinearLayout.LayoutParams(
                Miuix.dp(ctx, 48), Miuix.dp(ctx, 48));
        hiLp.rightMargin = Miuix.dp(ctx, 14);
        hero.addView(heroIcon, hiLp);

        LinearLayout heroTexts = new LinearLayout(ctx);
        heroTexts.setOrientation(LinearLayout.VERTICAL);
        heroTexts.addView(Miuix.label(ctx, app.title, 22f, Miuix.textMain(ctx), true));
        String meta = (installedPkg != null ? installedPkg : "")
                + " · MiUMS " + app.serviceId;
        TextView metaTv = Miuix.label(ctx, meta, 11.5f, Miuix.textSub(ctx), false);
        metaTv.setTypeface(Typeface.MONOSPACE);
        metaTv.setPadding(0, Miuix.dp(ctx, 3), 0, 0);
        heroTexts.addView(metaTv);

        LinearLayout pillWrap = new LinearLayout(ctx);
        pillWrap.setPadding(0, Miuix.dp(ctx, 6), 0, 0);
        pillWrap.addView(Miuix.pill(ctx, "两种卡片均统一接入 MiUMS",
                Miuix.primarySoft(ctx), Miuix.primary(ctx)));
        heroTexts.addView(pillWrap);

        hero.addView(heroTexts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(hero);

        TextView tip = Miuix.label(ctx, "点击下方任一卡片样式即可切换，修改自动保存",
                12.5f, Miuix.textSub(ctx), false);
        tip.setPadding(Miuix.dp(ctx, 24), 0, Miuix.dp(ctx, 24), Miuix.dp(ctx, 12));
        root.addView(tip);

        CardSample officialSample = sampleFor(app.id, false);
        CardSample compatSample = sampleFor(app.id, true);

        final OptionHolder offHolder = buildOptionCard(ctx, app, installedPkg,
                "官方原生卡", "Lite UPK", officialSample, !currentCompat);
        final OptionHolder cmpHolder = buildOptionCard(ctx, app, installedPkg,
                "兼容卡片", "StandardTree", compatSample, currentCompat);

        root.addView(offHolder.card);

        View spacer = new View(ctx);
        root.addView(spacer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(ctx, 14)));

        root.addView(cmpHolder.card);

        final boolean[] state = new boolean[]{currentCompat};
        offHolder.card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!state[0]) return;
                state[0] = false;
                offHolder.setSelected(ctx, true);
                cmpHolder.setSelected(ctx, false);
                if (listener != null) listener.onSelected(app, false);
            }
        });
        cmpHolder.card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (state[0]) return;
                state[0] = true;
                offHolder.setSelected(ctx, false);
                cmpHolder.setSelected(ctx, true);
                if (listener != null) listener.onSelected(app, true);
            }
        });

        return root;
    }

    private static final class OptionHolder {
        final LinearLayout card;
        final FrameLayout radio;
        final TextView activePill;
        final View checkView;

        OptionHolder(LinearLayout card, FrameLayout radio, TextView activePill, View checkView) {
            this.card = card;
            this.radio = radio;
            this.activePill = activePill;
            this.checkView = checkView;
        }

        void setSelected(Context ctx, boolean selected) {
            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(Miuix.cardBg(ctx));
            cardBg.setCornerRadius(Miuix.dp(ctx, 20));
            if (selected) {
                cardBg.setStroke(Miuix.dp(ctx, 2), Miuix.primary(ctx));
            }
            card.setBackground(cardBg);

            GradientDrawable rBg = new GradientDrawable();
            rBg.setShape(GradientDrawable.OVAL);
            if (selected) {
                rBg.setColor(Miuix.primary(ctx));
            } else {
                rBg.setColor(0x00000000);
                rBg.setStroke(Math.max(2, Math.round(Miuix.dpf(ctx, 1.8f))), Miuix.textTertiary(ctx));
            }
            radio.setBackground(rBg);
            checkView.setVisibility(selected ? View.VISIBLE : View.INVISIBLE);
            activePill.setVisibility(selected ? View.VISIBLE : View.GONE);
            card.setAlpha(selected ? 1f : 0.86f);
        }
    }

    private static OptionHolder buildOptionCard(Context ctx, AppEntry app, String installedPkg,
                                                String title, String tag, CardSample sample,
                                                boolean selected) {
        LinearLayout card = Miuix.card(ctx);
        card.setPadding(Miuix.dp(ctx, 16), Miuix.dp(ctx, 15), Miuix.dp(ctx, 16), Miuix.dp(ctx, 15));
        card.setClickable(true);

        // 顶部标题 + tag + 当前选中指示
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, 0, 0, Miuix.dp(ctx, 12));

        TextView titleTv = Miuix.label(ctx, title, 16f, Miuix.textMain(ctx), true);
        head.addView(titleTv);

        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tagLp.leftMargin = Miuix.dp(ctx, 8);
        head.addView(Miuix.pill(ctx, tag, Miuix.surfaceHigh(ctx), Miuix.textSub(ctx)), tagLp);

        TextView activePill = Miuix.pill(ctx, "使用中", Miuix.primarySoft(ctx), Miuix.primary(ctx));
        LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        apLp.leftMargin = Miuix.dp(ctx, 6);
        head.addView(activePill, apLp);

        View flex = new View(ctx);
        head.addView(flex, new LinearLayout.LayoutParams(0, 1, 1f));

        FrameLayout radio = new FrameLayout(ctx);
        Miuix.IconView check = new Miuix.IconView(ctx, Miuix.ICON_CHECK, 0xFFFFFFFF, 2.5f);
        FrameLayout.LayoutParams ckLp = new FrameLayout.LayoutParams(
                Miuix.dp(ctx, 12), Miuix.dp(ctx, 12), Gravity.CENTER);
        radio.addView(check, ckLp);
        head.addView(radio, new LinearLayout.LayoutParams(Miuix.dp(ctx, 22), Miuix.dp(ctx, 22)));
        card.addView(head);

        // 模拟手表顶部胶囊指示窗
        LinearLayout capsuleRow = new LinearLayout(ctx);
        capsuleRow.setOrientation(LinearLayout.HORIZONTAL);
        capsuleRow.setPadding(0, 0, 0, Miuix.dp(ctx, 8));

        LinearLayout capsule = new LinearLayout(ctx);
        capsule.setOrientation(LinearLayout.HORIZONTAL);
        capsule.setGravity(Gravity.CENTER_VERTICAL);
        capsule.setPadding(Miuix.dp(ctx, 8), Miuix.dp(ctx, 4), Miuix.dp(ctx, 11), Miuix.dp(ctx, 4));
        GradientDrawable capBg = new GradientDrawable();
        capBg.setColor(0xFF141416);
        capBg.setCornerRadius(Miuix.dp(ctx, 99));
        capBg.setStroke(Math.max(1, Math.round(Miuix.dpf(ctx, 0.8f))), 0x28FFFFFF);
        capsule.setBackground(capBg);

        View capIcon = buildAppIconView(ctx, installedPkg, app.shortLabel, app.accentColor, 16, 8);
        LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(
                Miuix.dp(ctx, 16), Miuix.dp(ctx, 16));
        ciLp.rightMargin = Miuix.dp(ctx, 6);
        capsule.addView(capIcon, ciLp);

        TextView capL = Miuix.label(ctx, sample.capLeft, 11.5f, 0xFFFFFFFF, true);
        capsule.addView(capL);

        if (sample.capRight != null && !sample.capRight.isEmpty()) {
            TextView capR = Miuix.label(ctx, sample.capRight, 11.5f, sample.capRightColor, true);
            capR.setPadding(Miuix.dp(ctx, 6), 0, 0, 0);
            capsule.addView(capR);
        }
        capsuleRow.addView(capsule);
        card.addView(capsuleRow);

        // 模拟手表展开流体云卡片
        LinearLayout watchCard = new LinearLayout(ctx);
        watchCard.setOrientation(LinearLayout.VERTICAL);
        watchCard.setPadding(Miuix.dp(ctx, 14), Miuix.dp(ctx, 14), Miuix.dp(ctx, 14), Miuix.dp(ctx, 13));
        GradientDrawable wcBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{sample.bgStart, sample.bgEnd});
        wcBg.setCornerRadius(Miuix.dp(ctx, 22));
        wcBg.setStroke(Math.max(1, Math.round(Miuix.dpf(ctx, 0.8f))), 0x24FFFFFF);
        watchCard.setBackground(wcBg);

        LinearLayout wcTop = new LinearLayout(ctx);
        wcTop.setOrientation(LinearLayout.HORIZONTAL);
        wcTop.setGravity(Gravity.CENTER_VERTICAL);

        if (sample.posterLabel != null && !sample.posterLabel.isEmpty()) {
            TextView poster = new TextView(ctx);
            poster.setText(sample.posterLabel);
            poster.setTextSize(11f);
            poster.setTypeface(Typeface.DEFAULT_BOLD);
            poster.setTextColor(0xF2FFFFFF);
            poster.setGravity(Gravity.CENTER);
            GradientDrawable pBg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{app.accentColor, 0xFF1F1F24});
            pBg.setCornerRadius(Miuix.dp(ctx, 8));
            pBg.setStroke(1, 0x33FFFFFF);
            poster.setBackground(pBg);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    Miuix.dp(ctx, 40), Miuix.dp(ctx, 52));
            pLp.rightMargin = Miuix.dp(ctx, 12);
            wcTop.addView(poster, pLp);
        } else {
            View wcIcon = buildAppIconView(ctx, installedPkg, app.shortLabel, app.accentColor, 38, 10);
            LinearLayout.LayoutParams wiLp = new LinearLayout.LayoutParams(
                    Miuix.dp(ctx, 38), Miuix.dp(ctx, 38));
            wiLp.rightMargin = Miuix.dp(ctx, 11);
            wcTop.addView(wcIcon, wiLp);
        }

        LinearLayout wcTexts = new LinearLayout(ctx);
        wcTexts.setOrientation(LinearLayout.VERTICAL);
        TextView wcTitle = new TextView(ctx);
        wcTitle.setText(sample.title);
        wcTitle.setTextSize(15f);
        wcTitle.setTypeface(Typeface.DEFAULT_BOLD);
        wcTitle.setTextColor(0xFFFFFFFF);
        wcTitle.setSingleLine(true);
        wcTitle.setEllipsize(TextUtils.TruncateAt.END);
        wcTexts.addView(wcTitle);

        if (sample.sub != null && !sample.sub.isEmpty()) {
            TextView wcSub = Miuix.label(ctx, sample.sub, 11.5f, 0xCCFFFFFF, false);
            wcSub.setSingleLine(true);
            wcSub.setEllipsize(TextUtils.TruncateAt.END);
            wcSub.setPadding(0, Miuix.dp(ctx, 2), 0, 0);
            wcTexts.addView(wcSub);
        }
        if (sample.extra != null && !sample.extra.isEmpty()) {
            TextView wcExtra = Miuix.label(ctx, sample.extra, 10.5f, 0xAAFFFFFF, false);
            wcExtra.setSingleLine(true);
            wcExtra.setPadding(0, Miuix.dp(ctx, 2), 0, 0);
            wcTexts.addView(wcExtra);
        }
        wcTop.addView(wcTexts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        watchCard.addView(wcTop);

        if (sample.nodes != null && sample.nodes.length >= 2) {
            WatchProgressView prog = new WatchProgressView(
                    ctx, sample.progressPct, sample.accentColor, sample.nodes);
            LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(ctx, 36));
            prLp.topMargin = Miuix.dp(ctx, 10);
            watchCard.addView(prog, prLp);
        } else if (sample.footLeft != null && !sample.footLeft.isEmpty()) {
            View line = new View(ctx);
            line.setBackgroundColor(0x22FFFFFF);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1);
            lLp.topMargin = Miuix.dp(ctx, 10);
            lLp.bottomMargin = Miuix.dp(ctx, 8);
            watchCard.addView(line, lLp);

            LinearLayout foot = new LinearLayout(ctx);
            foot.setOrientation(LinearLayout.HORIZONTAL);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            TextView fl = Miuix.label(ctx, sample.footLeft, 11.5f, 0xCCFFFFFF, false);
            foot.addView(fl, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView fr = Miuix.label(ctx, sample.footRight,
                    sample.footMono ? 14.5f : 12.5f, sample.footRightColor, true);
            if (sample.footMono) {
                fr.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            }
            foot.addView(fr);
            watchCard.addView(foot);
        }

        card.addView(watchCard);

        TextView noteTv = Miuix.label(ctx, sample.note, 11.5f, Miuix.textSub(ctx), false);
        noteTv.setLineSpacing(Miuix.dp(ctx, 2), 1f);
        noteTv.setPadding(Miuix.dp(ctx, 2), Miuix.dp(ctx, 10), Miuix.dp(ctx, 2), 0);
        card.addView(noteTv);

        OptionHolder holder = new OptionHolder(card, radio, activePill, check);
        holder.setSelected(ctx, selected);
        return holder;
    }

    /** 加载系统真实应用图标（圆角裁剪），失败时优雅回退为彩色首字徽章。 */
    static View buildAppIconView(Context ctx, String pkg, String shortLabel,
                                 int fallbackColor, int sizeDp, final int radiusDp) {
        if (pkg != null && !pkg.isEmpty()) {
            try {
                Drawable icon = ctx.getPackageManager().getApplicationIcon(pkg);
                if (icon != null) {
                    ImageView iv = new ImageView(ctx);
                    iv.setImageDrawable(icon);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    final float radiusPx = Miuix.dpf(ctx, radiusDp);
                    iv.setOutlineProvider(new ViewOutlineProvider() {
                        @Override
                        public void getOutline(View view, Outline outline) {
                            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                        }
                    });
                    iv.setClipToOutline(true);
                    return iv;
                }
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            }
        }
        TextView badge = new TextView(ctx);
        badge.setText(shortLabel == null || shortLabel.isEmpty() ? "应" : shortLabel);
        badge.setTextSize(sizeDp >= 40 ? 17f : (sizeDp <= 18 ? 9f : 13.5f));
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(0xFFFFFFFF);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Miuix.dp(ctx, radiusDp));
        bg.setColor(fallbackColor);
        badge.setBackground(bg);
        return badge;
    }

    private static CharSequence coloredText(String text, int color) {
        SpannableString ss = new SpannableString(text);
        ss.setSpan(new ForegroundColorSpan(color), 0, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    private static CharSequence jdTitleSpan() {
        String text = "预计 12:35 送达";
        SpannableString ss = new SpannableString(text);
        ss.setSpan(new ForegroundColorSpan(0xFFFF4F42), 3, 8,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    private static CardSample sampleFor(String appId, boolean compat) {
        if ("taobao".equals(appId)) {
            return compat
                    ? new CardSample(0xFF451E05, 0xFF1A0B03, "配送中", "12:35", 0xFFFF6200,
                            "骑手正在赶往您", "CoCo都可 · 距离 1.1km", "", "",
                            0xFFFF6200, 68, new String[]{"接单", "取货", "送达"},
                            null, null, 0, false,
                            "经典兼容卡片（MiUMS StandardTree），保留原橙色 2 段进度条。")
                    : new CardSample(0xFF451E05, 0xFF1A0B03, "配送中", "12:35", 0xFFFF9B42,
                            "骑手正在赶往您", "CoCo都可 · 预计 12:35 送达", "", "",
                            0xFFFFD166, 68, new String[]{"接单", "取货", "送达"},
                            null, null, 0, false,
                            "官方 536878642 Lite UPK，已过滤手机端「点击查看详情」提示。");
        }
        if ("meituan".equals(appId)) {
            return compat
                    ? new CardSample(0xFF3D3206, 0xFF171304, "配送中", "12:30", 0xFFFFD100,
                            "校外骑手正在送货", "肯德基宅急送 · 剩余 8 分钟", "", "",
                            0xFFFFD100, 75, new String[]{"接单", "取货", "送达"},
                            null, null, 0, false,
                            "经典兼容卡片黄色主题，统一经 MiUMS 生命周期驱动。")
                    : new CardSample(0xFF3E2908, 0xFF1A1103, "配送中", "12:30", 0xFFFFD61A,
                            coloredText("骑手距您 600m", 0xFFFFD61A), "肯德基宅急送 · 预计 12:30 送达", "", "",
                            0xFFFFD61A, 75, new String[]{"接单", "取餐", "送达"},
                            null, null, 0, false,
                            "官方 536878029 pages/index2（3 节点 2 段），自动适配主包与外卖包图标。");
        }
        if ("eleme".equals(appId)) {
            return compat
                    ? new CardSample(0xFF072D4A, 0xFF041320, "配送中", "12分", 0xFF009DFF,
                            "骑手已取餐", "茶百道 · 正在配送", "", "",
                            0xFF009DFF, 65, new String[]{"接单", "取货", "送达"},
                            null, null, 0, false,
                            "经典兼容卡片蓝色主题，与官方新版橙棕风格区分清晰。")
                    : new CardSample(0xFF3D1908, 0xFF1A0B03, "已取餐", "12:42", 0xFF7DD3FC,
                            "骑手已取餐", "茶百道 · 预计 12:42 送达", "", "",
                            0xFFFFD166, 60, new String[]{"接单", "取货", "送达"},
                            null, null, 0, false,
                            "官方 536878973 新版饿了么履约卡，已隐藏手表端按钮。");
        }
        if ("jd_takeout".equals(appId)) {
            return compat
                    ? new CardSample(0xFF421010, 0xFF1A0606, "配送中", "12:35", 0xFFFF3B30,
                            "京东外卖配送中", "汉堡王 · 骑手距您 900m", "", "",
                            0xFFFF3B30, 80, new String[]{"接单", "取货", "送达"},
                            null, null, 0, false,
                            "经典兼容卡片红色主题 + 2 段通用进度条。")
                    : new CardSample(0xFF3E120C, 0xFF1A0705, "配送中", "12:35", 0xFFFF6B6B,
                            jdTitleSpan(), "汉堡王 · 骑手距您 900m", "", "",
                            0xFFFF4F42, 80, new String[]{"接单", "取餐", "送达"},
                            null, null, 0, false,
                            "官方 536878631 3 段红标标题 + 3 态骑手图；严禁抢夺京东快递取件码。");
        }
        if ("pupu".equals(appId)) {
            return compat
                    ? new CardSample(0xFF07381C, 0xFF04170C, "配送中", "10分", 0xFF00C853,
                            "朴朴超市配送中", "鲜菜水果共 5 件", "", "",
                            0xFF00C853, 75, new String[]{"接单", "取货", "送达"},
                            null, null, 0, false,
                            "经典兼容卡片翠绿 3 节点进度条。")
                    : new CardSample(0xFF06383B, 0xFF03191B, "配送中", "18:10", 0xFF5EEAD4,
                            "配送中 · 预计18:10", "朴朴超市 · 鲜菜水果共 5 件", "", "",
                            0xFF2DD4BF, 88, new String[]{"待备货", "备货中", "准备", "配送中", "已送达"},
                            null, null, 0, false,
                            "官方 536878835 5 节点 4 步进度 + 3 态图标，已隐藏客服按钮。");
        }
        if ("didi".equals(appId)) {
            return compat
                    ? new CardSample(0xFF452306, 0xFF1A0E04, "粤B·D12345", "3分", 0xFFFF7A00,
                            "司机正在赶来", "粤B·D12345 · 白色比亚迪", "", "",
                            0xFFFF7A00, 48, new String[]{"接单", "上车点", "目的地"},
                            null, null, 0, false,
                            "经典兼容卡片，胶囊优先展示车牌与剩余分钟。")
                    : new CardSample(0xFF3E1906, 0xFF1A0A03, "接驾中", "3分钟", 0xFFFF9248,
                            coloredText("司机距您 1.2km", 0xFFFF6435), "粤B·D12345 · 白色比亚迪", "", "",
                            0xFFFF6435, 48, new String[]{"接单", "上车点", "目的地"},
                            null, null, 0, false,
                            "官方 536879187 Lite UPK，到达上车点自动停在 step=1, 100%。");
        }
        if ("amap_taxi".equals(appId)) {
            return compat
                    ? new CardSample(0xFF0B2E5C, 0xFF06152B, "京A·88888", "8分", 0xFF3883FD,
                            "前往目的地", "距目的地 2.1km · 约 8 分钟", "", "",
                            0xFF3883FD, 75, new String[]{"接单", "上车点", "目的地"},
                            null, null, 0, false,
                            "经典兼容卡片，与高德导航 (536879184) 按 serviceId 隔离。")
                    : new CardSample(0xFF0A3250, 0xFF041624, "行程中", "14:20", 0xFF7CC4FF,
                            "行程中 · 距终点 2.1km", "京A·88888 · 银色轩逸", "", "",
                            0xFF38BDF8, 75, new String[]{"接单", "上车点", "目的地"},
                            null, null, 0, false,
                            "官方 536879321 13 色车型图进度；广播来源免绑定通知 key 防误撤卡。");
        }
        if ("hellobike".equals(appId)) {
            return compat
                    ? new CardSample(0xFF072D4A, 0xFF041320, "骑行中", "12分", 0xFF00A6FF,
                            "哈啰单车骑行中", "已骑行 12 分钟", "", "",
                            0xFF00A6FF, 50, new String[]{"开锁", "还车"},
                            null, null, 0, false,
                            "经典兼容卡片 2 段蓝色骑行进度条。")
                    : new CardSample(0xFF0A3250, 0xFF041624, "骑行中", "12分钟", 0xFF38BDF8,
                            "哈啰单车骑行中", "已解锁 · 记得规范还车", "", "",
                            0xFF38BDF8, -1, null,
                            "骑行时长:", "12分钟", 0xFF38BDF8, false,
                            "官方 536878855 自动区分单车/助力车与骑行时长。");
        }
        if ("taopiaopiao".equals(appId)) {
            return compat
                    ? new CardSample(0xFF2B2B30, 0xFF141417, "19:30", "3号厅", 0xFFFF8FA3,
                            "流浪地球 3", "万达影城 · 3号厅 5排8座", "", "",
                            0xFFFF8FA3, -1, null,
                            null, null, 0, false,
                            "经典兼容卡片极简文字布局，保持品牌深灰背景。")
                    : new CardSample(0xFF2B2B30, 0xFF141417, "观影", "3号厅", 0xFFFF8FA3,
                            "流浪地球 3", "万达影城 · 19:30 开场", "5排8座 · 3号厅", "海 报",
                            0xFFFF8FA3, -1, null,
                            null, null, 0, false,
                            "官方 536878360 内嵌默认海报，takeCodeStatus=false 显示影厅。");
        }
        return compat
                ? new CardSample(0xFF3A1022, 0xFF18070F, "演出提醒", "19:30", 0xFFFF758F,
                        "周杰伦嘉年华演唱会", "19:30 开演 · 检票入场", "", "",
                        0xFFFF758F, -1, null,
                        null, null, 0, false,
                        "经典兼容卡片酒红渐变提醒卡。")
                : new CardSample(0xFF3A1022, 0xFF18070F, "开演", "19:30", 0xFFFF758F,
                        "周杰伦嘉年华演唱会", "2026-12-25 场次", "", "演 出",
                        0xFFFF758F, -1, null,
                        "距开演还剩", "01:24:36", 0xFFFF6B81, true,
                        "官方 536878300 实时倒计时格式，无时间自动兜底 emptyText。");
    }

    /** 原生 Canvas 绘制手表风格分段进度条与节点文字。 */
    private static final class WatchProgressView extends View {
        private final int percent;
        private final int accentColor;
        private final String[] nodes;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotOuterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotInnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        WatchProgressView(Context ctx, int percent, int accentColor, String[] nodes) {
            super(ctx);
            this.percent = Math.max(0, Math.min(100, percent));
            this.accentColor = accentColor;
            this.nodes = nodes;
            trackPaint.setColor(0x38FFFFFF);
            trackPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(accentColor);
            fillPaint.setStyle(Paint.Style.FILL);
            dotOuterPaint.setColor(0xFFFFFFFF);
            dotInnerPaint.setColor(accentColor);
            textPaint.setColor(0xAAFFFFFF);
            textPaint.setTextSize(Miuix.dpf(ctx, 10f));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float padX = Miuix.dpf(getContext(), 6f);
            float trackH = Miuix.dpf(getContext(), 4.5f);
            float trackTop = Miuix.dpf(getContext(), 6f);
            float trackBottom = trackTop + trackH;
            float r = trackH / 2f;
            float usable = Math.max(1f, w - padX * 2f);
            float fillEnd = padX + usable * (percent / 100f);

            canvas.drawRoundRect(padX, trackTop, w - padX, trackBottom, r, r, trackPaint);
            canvas.drawRoundRect(padX, trackTop, Math.max(padX + r * 2f, fillEnd), trackBottom, r, r, fillPaint);

            float cy = trackTop + r;
            float dotR = Miuix.dpf(getContext(), 6.5f);
            canvas.drawCircle(fillEnd, cy, dotR, dotOuterPaint);
            canvas.drawCircle(fillEnd, cy, dotR * 0.48f, dotInnerPaint);

            if (nodes != null && nodes.length >= 2) {
                float textY = trackBottom + Miuix.dpf(getContext(), 18f);
                for (int i = 0; i < nodes.length; i++) {
                    String label = nodes[i];
                    if (i == 0) {
                        textPaint.setTextAlign(Paint.Align.LEFT);
                        canvas.drawText(label, 0, textY, textPaint);
                    } else if (i == nodes.length - 1) {
                        textPaint.setTextAlign(Paint.Align.RIGHT);
                        canvas.drawText(label, w, textY, textPaint);
                    } else {
                        textPaint.setTextAlign(Paint.Align.CENTER);
                        float x = padX + usable * (i / (float) (nodes.length - 1));
                        canvas.drawText(label, x, textY, textPaint);
                    }
                }
            }
        }
    }
}
