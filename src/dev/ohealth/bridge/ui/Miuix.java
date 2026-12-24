package dev.ohealth.bridge.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Miuix / HyperLight 风格轻量组件库（纯 Java 8 程序化实现，无外部依赖）。
 * 提供 Light/Dark 设计 Token、圆角卡片、图标设置行、分体跳转行、
 * 信息行、胶囊标签、自绘弹性开关及纯 Canvas 矢量图标。
 */
public final class Miuix {

    /* ---------------- 图标常量 ---------------- */
    public static final int ICON_MOON = 1;
    public static final int ICON_ALARM = 2;
    public static final int ICON_BATTERY = 3;
    public static final int ICON_MUSIC = 4;
    public static final int ICON_CLOUD = 5;
    public static final int ICON_SPARKLE = 6;
    public static final int ICON_CAMERA = 7;
    public static final int ICON_PHONE = 8;
    public static final int ICON_WATCH = 9;
    public static final int ICON_BOLT = 10;
    public static final int ICON_CHART = 11;
    public static final int ICON_MIC = 12;
    public static final int ICON_HEART = 13;
    public static final int ICON_BACK = 14;
    public static final int ICON_CHEVRON = 15;
    public static final int ICON_CHECK = 16;
    public static final int ICON_WECHAT = 17;
    public static final int ICON_RESTART = 18;
    public static final int ICON_SHIELD = 19;

    /* ---------------- 主题 Token ---------------- */

    public static int primary(Context c) {
        return 0xFF5B7CFA;
    }

    public static int primarySoft(Context c) {
        return dark(c) ? 0x2E5B7CFA : 0x245B7CFA;
    }

    public static int accent(Context c) {
        return primary(c);
    }

    public static int pageBg(Context c) {
        return dark(c) ? 0xFF000000 : 0xFFF7F7F7;
    }

    public static int cardBg(Context c) {
        return dark(c) ? 0xFF1C1C1E : 0xFFFFFFFF;
    }

    public static int surfaceHigh(Context c) {
        return dark(c) ? 0xFF2C2C2E : 0xFFEFEFEF;
    }

    public static int textMain(Context c) {
        return dark(c) ? 0xFFF5F5F7 : 0xFF111114;
    }

    public static int textSub(Context c) {
        return dark(c) ? 0xFF8E8E93 : 0xFF7E8086;
    }

    public static int textTertiary(Context c) {
        return dark(c) ? 0xFF636366 : 0xFFA7A9B0;
    }

    public static int divider(Context c) {
        return dark(c) ? 0xFF2C2C2E : 0xFFECECEE;
    }

    public static int trackOff(Context c) {
        return dark(c) ? 0xFF3A3A3C : 0xFFE5E5EA;
    }

    public static int fieldBg(Context c) {
        return dark(c) ? 0xFF2C2C2E : 0xFFEFEFEF;
    }

    public static int heart(Context c) {
        return 0xFFF43F5E;
    }

    public static int heartSoft(Context c) {
        return dark(c) ? 0x2BF43F5E : 0x1CF43F5E;
    }

    public static int wechatGreen() {
        return 0xFF07C160;
    }

    public static int wechatGreenSoft() {
        return 0x1F07C160;
    }

    public static int statusOk() {
        return 0xFF10B981;
    }

    public static int statusOff() {
        return 0xFF9CA3AF;
    }

    public static boolean dark(Context c) {
        int m = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return m == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static float dpf(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    /* ---------------- 文本 / 胶囊 / 卡片 ---------------- */

    public static TextView label(Context c, String text, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return t;
    }

    public static TextView pill(Context c, String text, int bgColor, int fgColor) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(10.5f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(fgColor);
        t.setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 2));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(c, 99));
        t.setBackground(bg);
        return t;
    }

    /** 20dp 圆角卡片容器（带 14dp 水平外边距） */
    public static LinearLayout card(Context c) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cardBg(c));
        bg.setCornerRadius(dp(c, 20));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        int h = dp(c, 14);
        lp.setMargins(h, 0, h, 0);
        card.setLayoutParams(lp);
        card.setClipToOutline(true);
        return card;
    }

    /** 卡片上方小节标题 */
    public static TextView sectionTitle(Context c, String text) {
        return smallTitle(c, text);
    }

    public static TextView smallTitle(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(13f);
        t.setTextColor(textSub(c));
        t.setPadding(dp(c, 26), dp(c, 16), dp(c, 26), dp(c, 9));
        return t;
    }

    /** 卡片内标准横向行 */
    public static LinearLayout row(Context c) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int h = dp(c, 16);
        row.setPadding(h, dp(c, 13), h, dp(c, 13));
        return row;
    }

    /** 卡片内分隔线 */
    public static void addDivider(Context c, LinearLayout card) {
        addDivider(c, card, 18);
    }

    public static void addDivider(Context c, LinearLayout card, int leftMarginDp) {
        View line = new View(c);
        int heightPx = Math.max(1, Math.round(dpf(c, 0.75f)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, heightPx);
        lp.setMargins(dp(c, leftMarginDp), 0, 0, 0);
        line.setBackgroundColor(divider(c));
        line.setLayoutParams(lp);
        card.addView(line);
    }

    /** 34dp 圆角彩色图标徽章 */
    public static View iconBadge(Context c, int iconType, int tintColor, int bgColor) {
        LinearLayout box = new LinearLayout(c);
        box.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(c, 10));
        box.setBackground(bg);
        int size = dp(c, 34);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        box.setLayoutParams(lp);
        IconView iv = new IconView(c, iconType, tintColor, 1.9f);
        int iconSize = dp(c, 18);
        box.addView(iv, new LinearLayout.LayoutParams(iconSize, iconSize));
        return box;
    }

    /** 圆形渐变字母头像（用于平铺开发者卡片） */
    public static TextView circleAvatar(Context c, String text, int startColor, int endColor, int sizeDp) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(15f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(0xFFFFFFFF);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{startColor, endColor});
        gd.setShape(GradientDrawable.OVAL);
        tv.setBackground(gd);
        int size = dp(c, sizeDp);
        tv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        return tv;
    }

    /* ---------------- 列表行 ---------------- */

    public interface SwitchRowListener {
        void onChanged(boolean checked);
    }

    /** 带标题/副标题的开关行 */
    public static View switchRow(Context c, String title, String sub,
                                 boolean checked, final SwitchRowListener l) {
        LinearLayout row = row(c);
        row.setClickable(true);
        LinearLayout texts = buildTitleSub(c, title, null, sub);
        row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final Switch sw = new Switch(c);
        sw.setCheckedChangeListener(new Switch.Listener() {
            @Override
            public void onCheckedChanged(Switch view, boolean isChecked) {
                if (l != null) {
                    l.onChanged(isChecked);
                }
            }
        });
        sw.setCheckedImmediate(checked);
        sw.setContentDescription(title);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(c, 48), dp(c, 28));
        swLp.leftMargin = dp(c, 12);
        row.addView(sw, swLp);
        row.setTag(sw);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.toggle();
            }
        });
        return row;
    }

    /** 带左侧彩色矢量图标徽章 + 可选实验标签的开关行 */
    public static View iconSwitchRow(Context c, int iconType, int iconTint, int iconBg,
                                     String title, String expTag, String subtitle,
                                     boolean checked, final SwitchRowListener l) {
        LinearLayout row = row(c);
        row.setClickable(true);
        row.setMinimumHeight(dp(c, 62));
        View badge = iconBadge(c, iconType, iconTint, iconBg);
        row.addView(badge);

        LinearLayout texts = buildTitleSub(c, title, expTag, subtitle);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = dp(c, 13);
        row.addView(texts, textLp);

        final Switch sw = new Switch(c);
        sw.setCheckedChangeListener(new Switch.Listener() {
            @Override
            public void onCheckedChanged(Switch view, boolean isChecked) {
                if (l != null) {
                    l.onChanged(isChecked);
                }
            }
        });
        sw.setCheckedImmediate(checked);
        sw.setContentDescription(title);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(c, 48), dp(c, 28));
        swLp.leftMargin = dp(c, 12);
        row.addView(sw, swLp);
        row.setTag(sw);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sw.toggle();
            }
        });
        return row;
    }

    /** 分体跳转开关行：左侧点击进入二级页，中间竖向细线，右侧独立开关 */
    public static View splitSwitchRow(Context c, int iconType, int iconTint, int iconBg,
                                      String title, String subtitle, boolean checked,
                                      View.OnClickListener onOpenDetail,
                                      final SwitchRowListener onToggle) {
        LinearLayout container = new LinearLayout(c);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        container.setMinimumHeight(dp(c, 62));

        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.HORIZONTAL);
        left.setGravity(Gravity.CENTER_VERTICAL);
        left.setPadding(dp(c, 16), dp(c, 13), dp(c, 10), dp(c, 13));
        left.setClickable(true);
        left.addView(iconBadge(c, iconType, iconTint, iconBg));

        LinearLayout texts = buildTitleSub(c, title, null, subtitle);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = dp(c, 13);
        left.addView(texts, textLp);

        IconView chevron = new IconView(c, ICON_CHEVRON, textTertiary(c), 2.0f);
        LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(dp(c, 16), dp(c, 16));
        chevLp.leftMargin = dp(c, 6);
        left.addView(chevron, chevLp);

        if (onOpenDetail != null) {
            left.setOnClickListener(onOpenDetail);
        }
        container.addView(left, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        View vLine = new View(c);
        vLine.setBackgroundColor(divider(c));
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                Math.max(1, Math.round(dpf(c, 0.75f))), dp(c, 26));
        container.addView(vLine, vLp);

        LinearLayout right = new LinearLayout(c);
        right.setGravity(Gravity.CENTER);
        right.setPadding(dp(c, 12), dp(c, 13), dp(c, 16), dp(c, 13));
        final Switch sw = new Switch(c);
        sw.setCheckedChangeListener(new Switch.Listener() {
            @Override
            public void onCheckedChanged(Switch view, boolean isChecked) {
                if (onToggle != null) {
                    onToggle.onChanged(isChecked);
                }
            }
        });
        sw.setCheckedImmediate(checked);
        sw.setContentDescription(title);
        right.addView(sw, new LinearLayout.LayoutParams(dp(c, 48), dp(c, 28)));
        container.addView(right, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        container.setTag(sw);
        return container;
    }

    /** 关于页通用信息行：上大粗值 + 下灰小标签 + 可选右侧胶囊/箭头 */
    public static LinearLayout infoRow(Context c, String value, String subLabel,
                                       String pillText, int pillBg, int pillFg,
                                       boolean showChevron, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 18), dp(c, 14), dp(c, 18), dp(c, 14));

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView v = label(c, value, 15f, textMain(c), true);
        texts.addView(v);
        if (subLabel != null && !subLabel.isEmpty()) {
            TextView s = label(c, subLabel, 12.5f, textSub(c), false);
            s.setLineSpacing(dp(c, 2), 1f);
            s.setPadding(0, dp(c, 3), 0, 0);
            texts.addView(s);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (pillText != null && !pillText.isEmpty()) {
            TextView p = pill(c, pillText, pillBg, pillFg);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            pLp.leftMargin = dp(c, 10);
            row.addView(p, pLp);
        }

        if (showChevron) {
            IconView chev = new IconView(c, ICON_CHEVRON, textTertiary(c), 2.0f);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18));
            cLp.leftMargin = dp(c, 8);
            row.addView(chev, cLp);
        }

        if (onClick != null) {
            row.setClickable(true);
            row.setOnClickListener(onClick);
        }
        return row;
    }

    private static LinearLayout buildTitleSub(Context c, String title, String expTag, String sub) {
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        if (expTag != null && !expTag.isEmpty()) {
            LinearLayout titleLine = new LinearLayout(c);
            titleLine.setOrientation(LinearLayout.HORIZONTAL);
            titleLine.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = label(c, title, 14.5f, textMain(c), true);
            titleLine.addView(t);
            TextView tag = pill(c, expTag, primarySoft(c), primary(c));
            tag.setTextSize(9.5f);
            tag.setPadding(dp(c, 6), dp(c, 1), dp(c, 6), dp(c, 1));
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            tagLp.leftMargin = dp(c, 6);
            titleLine.addView(tag, tagLp);
            texts.addView(titleLine);
        } else {
            TextView t = label(c, title, 14.5f, textMain(c), true);
            texts.addView(t);
        }
        if (sub != null && !sub.isEmpty()) {
            TextView s = label(c, sub, 12f, textSub(c), false);
            s.setLineSpacing(dp(c, 1), 1f);
            s.setPadding(0, dp(c, 2), 0, 0);
            texts.addView(s);
        }
        return texts;
    }

    public static TextView noteRow(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(12f);
        t.setTextColor(textSub(c));
        t.setLineSpacing(dp(c, 3), 1f);
        t.setPadding(dp(c, 18), dp(c, 12), dp(c, 18), dp(c, 14));
        return t;
    }

    /* ---------------- 输入框与按钮 ---------------- */

    public static EditText edit(Context c, String text) {
        EditText e = new EditText(c);
        e.setText(text);
        e.setTextSize(13f);
        e.setTextColor(textMain(c));
        e.setHintTextColor(textSub(c));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fieldBg(c));
        bg.setCornerRadius(dp(c, 12));
        e.setBackground(bg);
        e.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        e.setEllipsize(TextUtils.TruncateAt.END);
        return e;
    }

    public static Button primaryButton(Context c, String text) {
        Button b = mkBtn(c, text);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(primary(c));
        bg.setCornerRadius(dp(c, 12));
        b.setBackground(bg);
        b.setTextColor(0xFFFFFFFF);
        return b;
    }

    public static Button primaryTintedButton(Context c, String text) {
        Button b = mkBtn(c, text);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(primarySoft(c));
        bg.setCornerRadius(dp(c, 12));
        b.setBackground(bg);
        b.setTextColor(primary(c));
        return b;
    }

    public static Button secondaryButton(Context c, String text) {
        Button b = mkBtn(c, text);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(surfaceHigh(c));
        bg.setCornerRadius(dp(c, 12));
        b.setBackground(bg);
        b.setTextColor(dark(c) ? 0xFFF2F2F7 : 0xFF1A1A1E);
        return b;
    }

    public static Button button(Context c, String text) {
        return secondaryButton(c, text);
    }

    private static Button mkBtn(Context c, String text) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13.5f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        b.setMinHeight(dp(c, 44));
        b.setMinimumHeight(dp(c, 44));
        b.setStateListAnimator(null);
        return b;
    }

    public static LinearLayout buttonPair(Context c, Button first, Button second) {
        LinearLayout pair = new LinearLayout(c);
        pair.setOrientation(LinearLayout.HORIZONTAL);
        int h = dp(c, 16);
        pair.setPadding(h, dp(c, 10), h, dp(c, 14));
        LinearLayout.LayoutParams lp0 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pair.addView(first, lp0);
        View space = new View(c);
        space.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 10), 1));
        pair.addView(space);
        pair.addView(second, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return pair;
    }

    /* ---------------- 自绘弹性开关 ---------------- */

    public static class Switch extends View {

        public interface Listener {
            void onCheckedChanged(Switch view, boolean isChecked);
        }

        private boolean checked = false;
        private float pos = 0f;
        private ValueAnimator anim;
        private Listener listener;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean darkSurface;

        public Switch(Context c) {
            super(c);
            setLayoutParams(new LinearLayout.LayoutParams(dp(c, 48), dp(c, 28)));
            thumbPaint.setColor(0xFFFFFFFF);
            setClickable(true);
        }

        public void setCheckedChangeListener(Listener l) {
            listener = l;
        }

        public void setDarkSurface(boolean value) {
            darkSurface = value;
            invalidate();
        }

        public boolean isChecked() {
            return checked;
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(android.widget.Switch.class.getName());
            info.setCheckable(true);
            info.setChecked(checked);
        }

        public void setCheckedImmediate(boolean value) {
            if (anim != null && anim.isRunning()) {
                anim.cancel();
            }
            checked = value;
            pos = value ? 1f : 0f;
            invalidate();
        }

        public void setChecked(boolean value, boolean animate) {
            if (checked == value) {
                return;
            }
            checked = value;
            if (anim != null && anim.isRunning()) {
                anim.cancel();
            }
            float from = pos;
            float to = value ? 1f : 0f;
            if (animate) {
                anim = ValueAnimator.ofFloat(from, to);
                anim.setDuration(240);
                anim.setInterpolator(new OvershootInterpolator(1.1f));
                anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                    @Override
                    public void onAnimationUpdate(ValueAnimator animation) {
                        pos = (Float) animation.getAnimatedValue();
                        invalidate();
                    }
                });
                anim.start();
            } else {
                pos = to;
                invalidate();
            }
            if (listener != null) {
                listener.onCheckedChanged(this, checked);
            }
        }

        public void toggle() {
            setChecked(!checked, true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Context c = getContext();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float clamped = Math.max(0f, Math.min(1f, pos));
            int onColor = darkSurface ? primary(c) : primary(c);
            int offColor = darkSurface ? 0xFF55555C : trackOff(c);
            trackPaint.setColor(lerp(offColor, onColor, clamped));
            float r = h / 2f;
            canvas.drawRoundRect(0, 0, w, h, r, r, trackPaint);

            float margin = dpf(c, 3f);
            float d = h - margin * 2f;
            float travel = w - d - margin * 2f;
            float cx = margin + d / 2f + travel * pos;
            thumbPaint.setColor(0xFFFFFFFF);
            canvas.drawCircle(cx, h / 2f, d / 2f, thumbPaint);
        }

        private static int lerp(int from, int to, float t) {
            int a = Color.alpha(from) + (int) ((Color.alpha(to) - Color.alpha(from)) * t);
            int r = Color.red(from) + (int) ((Color.red(to) - Color.red(from)) * t);
            int g = Color.green(from) + (int) ((Color.green(to) - Color.green(from)) * t);
            int b = Color.blue(from) + (int) ((Color.blue(to) - Color.blue(from)) * t);
            return Color.argb(a, r, g, b);
        }

        @Override
        public boolean performClick() {
            toggle();
            super.performClick();
            return true;
        }
    }

    /* ---------------- 纯 Canvas 矢量图标 ---------------- */

    public static class IconView extends View {
        private final int type;
        private int tint;
        private final float strokeDp;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        public IconView(Context c, int type, int tint, float strokeDp) {
            super(c);
            this.type = type;
            this.tint = tint;
            this.strokeDp = strokeDp;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        public void setTint(int color) {
            this.tint = color;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float s = Math.min(w, h) / 24f;
            canvas.save();
            canvas.translate((w - 24f * s) / 2f, (h - 24f * s) / 2f);
            canvas.scale(s, s);
            p.setColor(tint);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(strokeDp);
            path.reset();

            switch (type) {
                case ICON_MOON:
                    path.moveTo(20.5f, 13.0f);
                    path.cubicTo(19.6f, 17.5f, 15.6f, 20.8f, 11.0f, 20.8f);
                    path.cubicTo(5.8f, 20.8f, 1.8f, 16.7f, 1.8f, 11.6f);
                    path.cubicTo(1.8f, 7.1f, 5.1f, 3.2f, 9.6f, 2.3f);
                    path.cubicTo(7.9f, 5.0f, 8.2f, 8.8f, 10.6f, 11.2f);
                    path.cubicTo(13.0f, 13.6f, 17.2f, 14.3f, 20.5f, 13.0f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case ICON_ALARM:
                    canvas.drawCircle(12f, 13f, 7.5f, p);
                    canvas.drawLine(12f, 9.2f, 12f, 13f, p);
                    canvas.drawLine(12f, 13f, 14.5f, 14.8f, p);
                    canvas.drawLine(5.5f, 4.5f, 3.5f, 6.5f, p);
                    canvas.drawLine(18.5f, 4.5f, 20.5f, 6.5f, p);
                    break;
                case ICON_BATTERY:
                    rect.set(2.5f, 7f, 18.5f, 17f);
                    canvas.drawRoundRect(rect, 2.2f, 2.2f, p);
                    canvas.drawLine(21.5f, 10.5f, 21.5f, 13.5f, p);
                    p.setStyle(Paint.Style.FILL);
                    rect.set(5.5f, 9.8f, 14.5f, 14.2f);
                    canvas.drawRoundRect(rect, 1f, 1f, p);
                    break;
                case ICON_MUSIC:
                    path.moveTo(9f, 17.5f);
                    path.lineTo(9f, 5.5f);
                    path.lineTo(19f, 3.5f);
                    path.lineTo(19f, 15.5f);
                    canvas.drawPath(path, p);
                    canvas.drawCircle(6.5f, 17.5f, 2.5f, p);
                    canvas.drawCircle(16.5f, 15.5f, 2.5f, p);
                    break;
                case ICON_CLOUD:
                    path.moveTo(7.2f, 18.5f);
                    path.lineTo(17.2f, 18.5f);
                    path.cubicTo(20.0f, 18.5f, 21.6f, 16.5f, 21.6f, 14.3f);
                    path.cubicTo(21.6f, 12.1f, 19.9f, 10.3f, 17.6f, 10.1f);
                    path.cubicTo(16.8f, 6.9f, 13.9f, 4.8f, 10.6f, 4.8f);
                    path.cubicTo(6.9f, 4.8f, 3.9f, 7.8f, 3.9f, 11.4f);
                    path.cubicTo(2.4f, 12.4f, 2.0f, 14.1f, 2.5f, 15.8f);
                    path.cubicTo(3.1f, 17.5f, 5.0f, 18.5f, 7.2f, 18.5f);
                    canvas.drawPath(path, p);
                    break;
                case ICON_SPARKLE:
                    path.moveTo(12f, 3f);
                    path.quadTo(12f, 12f, 21f, 12f);
                    path.quadTo(12f, 12f, 12f, 21f);
                    path.quadTo(12f, 12f, 3f, 12f);
                    path.quadTo(12f, 12f, 12f, 3f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case ICON_CAMERA:
                    path.moveTo(4f, 7.5f);
                    path.lineTo(7.5f, 7.5f);
                    path.lineTo(9.2f, 5f);
                    path.lineTo(14.8f, 5f);
                    path.lineTo(16.5f, 7.5f);
                    path.lineTo(20f, 7.5f);
                    path.quadTo(21.5f, 7.5f, 21.5f, 9f);
                    path.lineTo(21.5f, 17.5f);
                    path.quadTo(21.5f, 19f, 20f, 19f);
                    path.lineTo(4f, 19f);
                    path.quadTo(2.5f, 19f, 2.5f, 17.5f);
                    path.lineTo(2.5f, 9f);
                    path.quadTo(2.5f, 7.5f, 4f, 7.5f);
                    path.close();
                    canvas.drawPath(path, p);
                    canvas.drawCircle(12f, 13.2f, 3.3f, p);
                    break;
                case ICON_PHONE:
                    path.moveTo(6.5f, 3.5f);
                    path.lineTo(9.5f, 3.5f);
                    path.lineTo(11f, 8f);
                    path.lineTo(8.8f, 9.6f);
                    path.quadTo(10.6f, 13.4f, 14.4f, 15.2f);
                    path.lineTo(16f, 13f);
                    path.lineTo(20.5f, 14.5f);
                    path.lineTo(20.5f, 17.5f);
                    path.cubicTo(20.5f, 19.6f, 18.6f, 20.8f, 16.5f, 20.2f);
                    path.cubicTo(9.6f, 18.3f, 5.7f, 14.4f, 3.8f, 7.5f);
                    path.cubicTo(3.2f, 5.4f, 4.4f, 3.5f, 6.5f, 3.5f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case ICON_WATCH:
                    canvas.drawCircle(12f, 12f, 5.5f, p);
                    canvas.drawLine(12f, 9.2f, 12f, 12f, p);
                    canvas.drawLine(12f, 12f, 13.8f, 13.2f, p);
                    canvas.drawLine(9.5f, 3f, 14.5f, 3f, p);
                    canvas.drawLine(9.5f, 21f, 14.5f, 21f, p);
                    break;
                case ICON_BOLT:
                    path.moveTo(13f, 2.5f);
                    path.lineTo(4.5f, 13.5f);
                    path.lineTo(12f, 13.5f);
                    path.lineTo(11f, 21.5f);
                    path.lineTo(19.5f, 10.5f);
                    path.lineTo(12f, 10.5f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case ICON_CHART:
                    canvas.drawLine(4f, 4f, 4f, 20f, p);
                    canvas.drawLine(4f, 20f, 20f, 20f, p);
                    canvas.drawLine(8.5f, 16f, 8.5f, 12f, p);
                    canvas.drawLine(13f, 16f, 13f, 7f, p);
                    canvas.drawLine(17.5f, 16f, 17.5f, 10f, p);
                    break;
                case ICON_MIC:
                    rect.set(9f, 3.5f, 15f, 13.5f);
                    canvas.drawRoundRect(rect, 3f, 3f, p);
                    rect.set(6f, 6.5f, 18f, 16.5f);
                    canvas.drawArc(rect, 0f, 180f, false, p);
                    canvas.drawLine(12f, 16.5f, 12f, 20.5f, p);
                    canvas.drawLine(9f, 20.5f, 15f, 20.5f, p);
                    break;
                case ICON_HEART:
                    path.moveTo(12f, 20.2f);
                    path.cubicTo(6f, 15.8f, 3f, 12.2f, 3f, 8.6f);
                    path.cubicTo(3f, 5.8f, 5.2f, 3.8f, 7.8f, 3.8f);
                    path.cubicTo(9.6f, 3.8f, 11.2f, 4.8f, 12f, 6.3f);
                    path.cubicTo(12.8f, 4.8f, 14.4f, 3.8f, 16.2f, 3.8f);
                    path.cubicTo(18.8f, 3.8f, 21f, 5.8f, 21f, 8.6f);
                    path.cubicTo(21f, 12.2f, 18f, 15.8f, 12f, 20.2f);
                    path.close();
                    canvas.drawPath(path, p);
                    break;
                case ICON_BACK:
                    path.moveTo(15f, 5f);
                    path.lineTo(8f, 12f);
                    path.lineTo(15f, 19f);
                    canvas.drawPath(path, p);
                    break;
                case ICON_CHEVRON:
                    path.moveTo(9f, 6f);
                    path.lineTo(15f, 12f);
                    path.lineTo(9f, 18f);
                    canvas.drawPath(path, p);
                    break;
                case ICON_CHECK:
                    path.moveTo(5f, 12.5f);
                    path.lineTo(10f, 17.5f);
                    path.lineTo(19f, 6.5f);
                    canvas.drawPath(path, p);
                    break;
                case ICON_WECHAT:
                    p.setStyle(Paint.Style.FILL);
                    canvas.drawOval(new RectF(2.5f, 5f, 15.5f, 15.5f), p);
                    canvas.drawOval(new RectF(9.5f, 10f, 21.5f, 19f), p);
                    break;
                case ICON_RESTART:
                    rect.set(4.5f, 4.5f, 19.5f, 19.5f);
                    canvas.drawArc(rect, 20f, 295f, false, p);
                    path.moveTo(17.6f, 3.3f);
                    path.lineTo(17.6f, 7.0f);
                    path.lineTo(13.9f, 7.0f);
                    canvas.drawPath(path, p);
                    break;
                case ICON_SHIELD:
                    path.moveTo(12f, 2.8f);
                    path.lineTo(19.2f, 5.8f);
                    path.lineTo(19.2f, 11.6f);
                    path.cubicTo(19.2f, 16.4f, 16.0f, 19.8f, 12f, 21.4f);
                    path.cubicTo(8.0f, 19.8f, 4.8f, 16.4f, 4.8f, 11.6f);
                    path.lineTo(4.8f, 5.8f);
                    path.close();
                    canvas.drawPath(path, p);
                    path.reset();
                    path.moveTo(8.7f, 12.1f);
                    path.lineTo(11.1f, 14.5f);
                    path.lineTo(15.6f, 9.7f);
                    canvas.drawPath(path, p);
                    break;
                default:
                    break;
            }
            canvas.restore();
        }
    }

    private Miuix() {
    }
}
