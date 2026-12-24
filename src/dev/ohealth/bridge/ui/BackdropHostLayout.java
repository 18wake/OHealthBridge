package dev.ohealth.bridge.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 严格按 Kyant0/AndroidLiquidGlass LiquidBottomTabs 的 3 层 RenderNode 合成管线实现（API 33+）：
 *
 * Layer 1 (dockNode):        背景内容 → vibrancy(1.5) → blur(8dp) → RoundedRectRefraction(24dp, 24dp)
 *                            → 半透明 containerColor(0.4) → DefaultHighlight(45°) → 静止态滑块 + 常规图标
 * Layer 2 (tabsBackdropNode):（仅按压/拖拽时）背景内容 + 底座表面 + 主题色 1.2× 放大图标（模拟 rememberCombinedBackdrop）
 * Layer 3 (dropletNode):     （仅按压/拖拽时）tabsBackdropNode → 7 波段棱镜色散 RoundedRectRefractionWithDispersion
 *                            (10dp * p, 14dp * p, chromaticAberration = 1) → 内阴影 + DefaultHighlight(45°)
 *
 * 每个 RenderNode 均以自身局部坐标 (0, 0, pieceW, pieceH) 录制与执行着色器，保证与官方 Shaders.kt 1:1 匹配。
 */
public class BackdropHostLayout extends FrameLayout {

    private View contentLayer;
    private LiquidGlassNavBar navBar;

    private boolean shaderAvailable = false;
    private boolean shaderFailed = false;

    private Object contentNodeObj;
    private Object dockNodeObj;
    private Object tabsBackdropNodeObj;
    private Object dropletNodeObj;
    private Object dockLensShaderObj;
    private Object dropletLensShaderObj;
    private Object dockHighlightShaderObj;
    private Object dropletHighlightShaderObj;

    private final RectF dockRect = new RectF();
    private final RectF dropletRect = new RectF();
    private final RectF tmpRect = new RectF();

    private final Paint surfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public BackdropHostLayout(Context context) {
        super(context);
        highlightPaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setStyle(Paint.Style.FILL);
        innerShadowPaint.setStyle(Paint.Style.STROKE);

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                contentNodeObj = new RenderNode("ohb_content");
                dockNodeObj = new RenderNode("ohb_dock");
                tabsBackdropNodeObj = new RenderNode("ohb_tabs_backdrop");
                dropletNodeObj = new RenderNode("ohb_droplet");
                dockLensShaderObj = new RuntimeShader(LiquidGlassShaders.ROUNDED_RECT_REFRACTION_AGSL);
                dropletLensShaderObj = new RuntimeShader(LiquidGlassShaders.ROUNDED_RECT_REFRACTION_DISPERSION_AGSL);
                dockHighlightShaderObj = new RuntimeShader(LiquidGlassShaders.DEFAULT_HIGHLIGHT_AGSL);
                dropletHighlightShaderObj = new RuntimeShader(LiquidGlassShaders.DEFAULT_HIGHLIGHT_AGSL);
                shaderAvailable = true;
            } catch (Throwable ignored) {
                shaderAvailable = false;
                shaderFailed = true;
            }
        }
    }

    public void setContentLayer(View layer) {
        this.contentLayer = layer;
    }

    public void setLiquidGlassNavBar(LiquidGlassNavBar bar) {
        this.navBar = bar;
        if (bar != null) {
            bar.setLiveBackdropActive(shaderAvailable && !shaderFailed);
        }
    }

    @Override
    public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        if (child == contentLayer && navBar != null && navBar.getVisibility() == View.VISIBLE) {
            invalidate();
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (Build.VERSION.SDK_INT < 33 || !shaderAvailable || shaderFailed
                || !canvas.isHardwareAccelerated()
                || contentLayer == null || navBar == null
                || navBar.getVisibility() != View.VISIBLE
                || navBar.getAlpha() <= 0.02f) {
            if (navBar != null) {
                navBar.setLiveBackdropActive(false);
            }
            super.dispatchDraw(canvas);
            return;
        }

        try {
            navBar.setLiveBackdropActive(true);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                super.dispatchDraw(canvas);
                return;
            }

            RenderNode contentNode = (RenderNode) contentNodeObj;
            RenderNode dockNode = (RenderNode) dockNodeObj;
            RenderNode tabsBackdropNode = (RenderNode) tabsBackdropNodeObj;
            RenderNode dropletNode = (RenderNode) dropletNodeObj;
            RuntimeShader dockLensShader = (RuntimeShader) dockLensShaderObj;
            RuntimeShader dropletLensShader = (RuntimeShader) dropletLensShaderObj;
            RuntimeShader dockHighlightShader = (RuntimeShader) dockHighlightShaderObj;
            RuntimeShader dropletHighlightShader = (RuntimeShader) dropletHighlightShaderObj;

            // 录制主页面层并正常绘制
            contentNode.setPosition(0, 0, w, h);
            Canvas rec = contentNode.beginRecording(w, h);
            try {
                drawChild(rec, contentLayer, getDrawingTime());
            } finally {
                contentNode.endRecording();
            }
            canvas.drawRenderNode(contentNode);

            Context c = getContext();
            boolean dark = Miuix.dark(c);
            float navAlpha = navBar.getAlpha();
            float press = navBar.getPressProgress();

            navBar.getDockRectInParent(dockRect);
            navBar.getDropletRectInParent(dropletRect);

            int dockW = Math.max(1, Math.round(dockRect.width()));
            int dockH = Math.max(1, Math.round(dockRect.height()));
            float dockR = dockH / 2f;
            int containerColor = dark ? 0x66121212 : 0x66FAFAFA; // Kyant0 containerColor = 0.4 alpha

            // ==================== Layer 1: Dock Bar ====================
            // 柔和外投影
            drawSoftShadow(canvas, dockRect, dockR, 0.10f * navAlpha, Miuix.dpf(c, 4f));

            float blurPx = Miuix.dpf(c, 8f);
            float dockRefrH = Miuix.dpf(c, 20f);
            float dockRefrAmt = Miuix.dpf(c, 20f);

            dockLensShader.setFloatUniform("size", (float) dockW, (float) dockH);
            dockLensShader.setFloatUniform("offset", 0f, 0f);
            dockLensShader.setFloatUniform("cornerRadii", new float[]{dockR, dockR, dockR, dockR});
            dockLensShader.setFloatUniform("refractionHeight", dockRefrH);
            dockLensShader.setFloatUniform("refractionAmount", -dockRefrAmt);
            dockLensShader.setFloatUniform("depthEffect", 0f);

            RenderEffect vibrancyEffect = LiquidGlassShaders.createVibrancyEffect();
            RenderEffect blurEffect = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP);
            RenderEffect dockLensEffect = RenderEffect.createRuntimeShaderEffect(dockLensShader, "content");
            // 注意：createChainEffect(outer, inner) 中 inner 先执行
            RenderEffect dockChain = RenderEffect.createChainEffect(
                    dockLensEffect, RenderEffect.createChainEffect(blurEffect, vibrancyEffect));

            Outline dockOutline = new Outline();
            dockOutline.setRoundRect(0, 0, dockW, dockH, dockR);

            dockNode.setPosition(0, 0, dockW, dockH);
            dockNode.setOutline(dockOutline);
            dockNode.setClipToOutline(true);
            dockNode.setAlpha(navAlpha);
            dockNode.setRenderEffect(dockChain);

            Canvas dRec = dockNode.beginRecording(dockW, dockH);
            try {
                dRec.translate(-dockRect.left, -dockRect.top);
                dRec.drawRenderNode(contentNode);
            } finally {
                dockNode.endRecording();
            }

            canvas.save();
            canvas.translate(dockRect.left, dockRect.top);
            canvas.drawRenderNode(dockNode);
            canvas.restore();

            // 叠加半透明玻璃底色
            surfacePaint.setColor(applyAlpha(containerColor, navAlpha));
            canvas.drawRoundRect(dockRect, dockR, dockR, surfacePaint);

            // 叠加 Kyant0 45° DefaultHighlight 边缘高光
            drawDefaultHighlight(canvas, dockHighlightShader, dockRect, dockR,
                    Miuix.dpf(c, 0.75f), (dark ? 0.42f : 0.62f) * navAlpha);

            // 静止态选中滑块（按压/拖拽时随着水滴弹起淡出）
            if (press < 0.995f) {
                float restAlpha = (1f - press) * navAlpha;
                int basePill = dark ? 0x1AFFFFFF : 0x1A000000;
                pillPaint.setColor(applyAlpha(basePill, restAlpha));
                canvas.save();
                canvas.clipRect(dockRect);
                canvas.drawRoundRect(dropletRect, dropletRect.height() / 2f, dropletRect.height() / 2f, pillPaint);
                canvas.restore();
            }

            // 常规底座图标
            canvas.save();
            if (navAlpha < 0.99f) {
                canvas.saveLayerAlpha(dockRect, Math.round(navAlpha * 255f));
                navBar.drawDockIcons(canvas, false);
                canvas.restore();
            } else {
                navBar.drawDockIcons(canvas, false);
            }
            canvas.restore();

            // ==================== Layer 2 & 3: Floating Liquid Droplet ====================
            if (press > 0.005f) {
                int dropW = Math.max(1, Math.round(dropletRect.width()));
                int dropH = Math.max(1, Math.round(dropletRect.height()));
                float dropR = dropH / 2f;

                // Layer 2: tabsBackdropNode（背景 + 底座玻璃 + 主题色 1.2× 放大图标）
                tabsBackdropNode.setPosition(0, 0, dropW, dropH);
                Canvas tRec = tabsBackdropNode.beginRecording(dropW, dropH);
                try {
                    tRec.translate(-dropletRect.left, -dropletRect.top);
                    tRec.drawRenderNode(contentNode);
                    tRec.save();
                    tRec.translate(dockRect.left, dockRect.top);
                    tRec.drawRenderNode(dockNode);
                    tRec.restore();
                    surfacePaint.setColor(containerColor);
                    tRec.drawRoundRect(dockRect, dockR, dockR, surfacePaint);
                    navBar.drawDockIcons(tRec, true);
                } finally {
                    tabsBackdropNode.endRecording();
                }

                // Layer 3: 悬浮水滴外投影 + 7 波段色散凸透镜折射
                drawSoftShadow(canvas, dropletRect, dropR, 0.16f * press * navAlpha, Miuix.dpf(c, 6f));

                float lRefrH = Miuix.dpf(c, 10f) * press;
                float lRefrAmt = Miuix.dpf(c, 14f) * press;
                RenderEffect dropEffect = null;
                if (lRefrH > 0.2f && lRefrAmt > 0.2f) {
                    dropletLensShader.setFloatUniform("size", (float) dropW, (float) dropH);
                    dropletLensShader.setFloatUniform("offset", 0f, 0f);
                    dropletLensShader.setFloatUniform("cornerRadii", new float[]{dropR, dropR, dropR, dropR});
                    dropletLensShader.setFloatUniform("refractionHeight", lRefrH);
                    dropletLensShader.setFloatUniform("refractionAmount", -lRefrAmt);
                    dropletLensShader.setFloatUniform("depthEffect", 0f);
                    dropletLensShader.setFloatUniform("chromaticAberration", 1.0f);
                    dropEffect = RenderEffect.createRuntimeShaderEffect(dropletLensShader, "content");
                }

                Outline dropOutline = new Outline();
                dropOutline.setRoundRect(0, 0, dropW, dropH, dropR);

                dropletNode.setPosition(0, 0, dropW, dropH);
                dropletNode.setOutline(dropOutline);
                dropletNode.setClipToOutline(true);
                dropletNode.setAlpha(navAlpha);
                dropletNode.setRenderEffect(dropEffect);

                Canvas lRec = dropletNode.beginRecording(dropW, dropH);
                try {
                    lRec.drawRenderNode(tabsBackdropNode);
                } finally {
                    dropletNode.endRecording();
                }

                canvas.save();
                canvas.translate(dropletRect.left, dropletRect.top);
                canvas.drawRenderNode(dropletNode);
                canvas.restore();

                // 水滴微弱暗面tint（Kyant0: Color.Black 3% * press）
                pillPaint.setColor(applyAlpha(0x08000000, press * navAlpha));
                canvas.drawRoundRect(dropletRect, dropR, dropR, pillPaint);

                // 水滴内阴影（模拟液体厚度）
                innerShadowPaint.setStrokeWidth(Miuix.dpf(c, 2.2f * press));
                innerShadowPaint.setColor(applyAlpha(dark ? 0x33000000 : 0x22000000, press * navAlpha));
                tmpRect.set(dropletRect.left + 1.5f, dropletRect.top + 1.5f,
                        dropletRect.right - 1.5f, dropletRect.bottom - 1.5f);
                canvas.drawRoundRect(tmpRect, Math.max(1f, dropR - 1.5f), Math.max(1f, dropR - 1.5f), innerShadowPaint);

                // 水滴 45° DefaultHighlight 晶莹高光边
                drawDefaultHighlight(canvas, dropletHighlightShader, dropletRect, dropR,
                        Miuix.dpf(c, 1.1f), (dark ? 0.60f : 0.85f) * press * navAlpha);
            }

            // 绘制其余叠加层（topBar、toastView、navBar 占位）
            int count = getChildCount();
            long drawingTime = getDrawingTime();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child == contentLayer) {
                    continue;
                }
                if (child.getVisibility() == View.VISIBLE) {
                    drawChild(canvas, child, drawingTime);
                }
            }
        } catch (Throwable t) {
            shaderFailed = true;
            if (navBar != null) {
                navBar.setLiveBackdropActive(false);
            }
            super.dispatchDraw(canvas);
        }
    }

    private void drawSoftShadow(Canvas canvas, RectF rect, float radius, float alpha, float yOffset) {
        if (alpha <= 0.004f) {
            return;
        }
        for (int i = 3; i >= 1; i--) {
            float spread = Miuix.dpf(getContext(), i * 2.2f);
            tmpRect.set(rect.left - spread * 0.5f, rect.top + yOffset - spread * 0.2f,
                    rect.right + spread * 0.5f, rect.bottom + yOffset + spread * 0.8f);
            shadowPaint.setColor(Color.argb(Math.round(alpha * 255f * (0.45f / i)), 0, 0, 0));
            canvas.drawRoundRect(tmpRect, radius + spread * 0.5f, radius + spread * 0.5f, shadowPaint);
        }
    }

    private void drawDefaultHighlight(Canvas canvas, RuntimeShader shader, RectF rect,
                                      float radius, float strokePx, float alpha) {
        if (alpha <= 0.01f) {
            return;
        }
        float w = rect.width();
        float h = rect.height();
        shader.setFloatUniform("size", w, h);
        shader.setFloatUniform("cornerRadii", new float[]{radius, radius, radius, radius});
        shader.setColorUniform("color", Color.WHITE);
        shader.setFloatUniform("angle", (float) (45.0 * Math.PI / 180.0));
        shader.setFloatUniform("falloff", 1.0f);

        highlightPaint.setShader(shader);
        highlightPaint.setStrokeWidth(strokePx);
        highlightPaint.setAlpha(Math.round(Math.max(0f, Math.min(1f, alpha)) * 255f));
        canvas.save();
        canvas.translate(rect.left, rect.top);
        tmpRect.set(0f, 0f, w, h);
        canvas.drawRoundRect(tmpRect, radius, radius, highlightPaint);
        canvas.restore();
    }

    private static int applyAlpha(int color, float factor) {
        int a = Math.round(Color.alpha(color) * Math.max(0f, Math.min(1f, factor)));
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color));
    }
}
