package dev.ohealth.bridge.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * 精修矢量版 Omi 品牌图标。
 *
 * - 100% 保留原版手表（上下表带 + 圆表壳 + 右表冠镂空 + 心电波）+ 圆润 mi 主体轮廓
 * - 移除模糊径向光斑与 clipOutPath，改用精确同心圆弧几何构建表带内缘，边缘锐利无锯齿
 * - 后置偏移细线矢量描边层（HyperLight 风格矢量层次感）
 * - 心电波叠加动态流光高光扫描，i 顶部圆点保留锐利高光月牙
 */
public class OmiLogoView extends View {

    private static final float BASE_W = 304f;
    private static final float BASE_H = 176f;
    private static final float WATCH_CX = 78f;
    private static final float WATCH_CY = 88f;

    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokeBodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vectorEchoFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vectorEchoStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dialPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dialRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ecgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ecgGlintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Path topStrap = new Path();
    private final Path botStrap = new Path();
    private final Path watchOuter = new Path();
    private final Path crownBulge = new Path();
    private final Path ecgPath = new Path();
    private final Path mPath = new Path();
    private final RectF crownPill = new RectF(118.5f, 77f, 125.5f, 99f);
    private final RectF bezelSpecular = new RectF(34f, 44f, 122f, 132f);
    private final RectF strapGapOval = new RectF(
            WATCH_CX - 55.5f, WATCH_CY - 55.5f, WATCH_CX + 55.5f, WATCH_CY + 55.5f);

    private ValueAnimator scanAnim;
    private float scanPhase = 0f;

    public OmiLogoView(Context context) {
        super(context);
        initPaths();

        strokeBodyPaint.setStyle(Paint.Style.STROKE);
        strokeBodyPaint.setStrokeWidth(24.5f);
        strokeBodyPaint.setStrokeCap(Paint.Cap.ROUND);
        strokeBodyPaint.setStrokeJoin(Paint.Join.ROUND);

        vectorEchoFill.setStyle(Paint.Style.STROKE);
        vectorEchoFill.setStrokeWidth(1.8f);
        vectorEchoFill.setStrokeJoin(Paint.Join.ROUND);

        vectorEchoStroke.setStyle(Paint.Style.STROKE);
        vectorEchoStroke.setStrokeWidth(26.5f);
        vectorEchoStroke.setStrokeCap(Paint.Cap.ROUND);
        vectorEchoStroke.setStrokeJoin(Paint.Join.ROUND);

        dialRingPaint.setStyle(Paint.Style.STROKE);
        dialRingPaint.setStrokeWidth(1.6f);

        ecgPaint.setStyle(Paint.Style.STROKE);
        ecgPaint.setStrokeWidth(5.0f);
        ecgPaint.setStrokeCap(Paint.Cap.ROUND);
        ecgPaint.setStrokeJoin(Paint.Join.ROUND);

        ecgGlintPaint.setStyle(Paint.Style.STROKE);
        ecgGlintPaint.setStrokeWidth(5.0f);
        ecgGlintPaint.setStrokeCap(Paint.Cap.ROUND);
        ecgGlintPaint.setStrokeJoin(Paint.Join.ROUND);

        highlightPaint.setStyle(Paint.Style.STROKE);
        highlightPaint.setStrokeWidth(2.2f);
        highlightPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void initPaths() {
        // 顶部表带：内缘严格沿 r=55.5 同心圆弧贴合表圈，避免 clipOutPath 锯齿
        // sin(36°) ≈ 0.588 -> dx ≈ 32.6, cos(36°) ≈ 0.809 -> dy ≈ 44.9
        topStrap.moveTo(WATCH_CX - 22f, 14f);
        topStrap.lineTo(WATCH_CX + 22f, 14f);
        topStrap.quadTo(WATCH_CX + 27f, 14f, WATCH_CX + 28.5f, 19f);
        topStrap.lineTo(WATCH_CX + 32.6f, WATCH_CY - 44.9f);
        topStrap.arcTo(strapGapOval, -54f, -72f, false);
        topStrap.lineTo(WATCH_CX - 28.5f, 19f);
        topStrap.quadTo(WATCH_CX - 27f, 14f, WATCH_CX - 22f, 14f);
        topStrap.close();

        // 底部表带：内缘严格沿 r=55.5 同心圆弧贴合表圈
        botStrap.moveTo(WATCH_CX - 32.6f, WATCH_CY + 44.9f);
        botStrap.arcTo(strapGapOval, 126f, -72f, false);
        botStrap.lineTo(WATCH_CX + 28.5f, 157f);
        botStrap.quadTo(WATCH_CX + 27f, 162f, WATCH_CX + 22f, 162f);
        botStrap.lineTo(WATCH_CX - 22f, 162f);
        botStrap.quadTo(WATCH_CX - 27f, 162f, WATCH_CX - 28.5f, 157f);
        botStrap.close();

        // 圆形表壳
        watchOuter.addCircle(WATCH_CX, WATCH_CY, 50f, Path.Direction.CW);

        // 右侧表冠凸起
        crownBulge.moveTo(125f, 71f);
        crownBulge.cubicTo(131f, 71f, 133.5f, 75f, 133.5f, 80f);
        crownBulge.lineTo(133.5f, 96f);
        crownBulge.cubicTo(133.5f, 101f, 131f, 105f, 125f, 105f);
        crownBulge.lineTo(118f, 105f);
        crownBulge.lineTo(118f, 71f);
        crownBulge.close();

        // 心电波
        ecgPath.moveTo(54f, WATCH_CY);
        ecgPath.lineTo(67.5f, WATCH_CY);
        ecgPath.lineTo(74.5f, 71f);
        ecgPath.lineTo(82.5f, 104f);
        ecgPath.lineTo(88.5f, WATCH_CY);
        ecgPath.lineTo(102f, WATCH_CY);

        // 圆润粗体 'm'（紧贴表冠但保留清晰负空间间隔）
        mPath.moveTo(150f, 124f);
        mPath.lineTo(150f, 86f);
        mPath.arcTo(new RectF(150f, 65f, 191f, 106f), 180f, 180f, false);
        mPath.lineTo(191f, 124f);
        mPath.moveTo(191f, 86f);
        mPath.arcTo(new RectF(191f, 65f, 232f, 106f), 180f, 180f, false);
        mPath.lineTo(232f, 124f);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (scanAnim == null) {
            scanAnim = ValueAnimator.ofFloat(0f, 1f);
            scanAnim.setDuration(2600L);
            scanAnim.setRepeatCount(ValueAnimator.INFINITE);
            scanAnim.setInterpolator(new LinearInterpolator());
            scanAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    scanPhase = (Float) animation.getAnimatedValue();
                    invalidate();
                }
            });
        }
        if (!scanAnim.isStarted()) {
            scanAnim.start();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (scanAnim != null) {
            scanAnim.cancel();
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        Context c = getContext();
        boolean dark = Miuix.dark(c);
        int primary = Miuix.primary(c);
        int ink1 = dark ? 0xFFF7F8FC : 0xFF14161D;
        int ink2 = dark ? 0xFFC8D0E0 : 0xFF2B3040;
        int dial = dark ? 0xFF111216 : 0xFFFFFFFF;

        float scale = Math.min(w / BASE_W, h / BASE_H);
        float dx = (w - BASE_W * scale) / 2f;
        float dy = (h - BASE_H * scale) / 2f;

        canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(scale, scale);

        // 1. 后置 HyperLight 风格锐利矢量偏移线框层（增强矢量立体感，不改变主体剪影）
        int echoColor = Color.argb(dark ? 96 : 74, Color.red(primary), Color.green(primary), Color.blue(primary));
        vectorEchoFill.setColor(echoColor);
        vectorEchoStroke.setColor(Color.argb(dark ? 54 : 38, Color.red(primary), Color.green(primary), Color.blue(primary)));
        canvas.save();
        canvas.translate(4.2f, -3.2f);
        canvas.drawPath(topStrap, vectorEchoFill);
        canvas.drawPath(botStrap, vectorEchoFill);
        canvas.drawPath(watchOuter, vectorEchoFill);
        canvas.drawPath(crownBulge, vectorEchoFill);
        canvas.drawPath(mPath, vectorEchoStroke);
        canvas.drawLine(270f, 79f, 270f, 124f, vectorEchoStroke);
        canvas.restore();

        // 2. 主体斜向矢量渐变（锋利几何填充，无模糊阴影）
        Shader bodyShader = new LinearGradient(18f, 14f, 282f, 158f, ink1, ink2, Shader.TileMode.CLAMP);
        bodyPaint.setShader(bodyShader);
        strokeBodyPaint.setShader(bodyShader);

        canvas.drawPath(topStrap, bodyPaint);
        canvas.drawPath(botStrap, bodyPaint);
        canvas.drawPath(crownBulge, bodyPaint);
        canvas.drawPath(watchOuter, bodyPaint);

        // 3. 表冠药丸镂空与内表盘
        dialPaint.setColor(dial);
        canvas.drawRoundRect(crownPill, 3.5f, 3.5f, dialPaint);
        canvas.drawCircle(WATCH_CX, WATCH_CY, 31f, dialPaint);

        // 内表盘极细主题色矢量刻度环
        dialRingPaint.setColor(Color.argb(dark ? 78 : 56, Color.red(primary), Color.green(primary), Color.blue(primary)));
        canvas.drawCircle(WATCH_CX, WATCH_CY, 31f, dialRingPaint);

        // 表圈左上角锐利高光弧
        highlightPaint.setColor(dark ? 0x55FFFFFF : 0x62FFFFFF);
        canvas.drawArc(bezelSpecular, 206f, 72f, false, highlightPaint);

        // 4. 心电波矢量折线 + 动态流光高光扫描
        ecgPaint.setColor(primary);
        canvas.drawPath(ecgPath, ecgPaint);

        float glintCenter = 40f + 78f * scanPhase;
        int glintPeak = dark ? 0xE6FFFFFF : 0xD8FFFFFF;
        ecgGlintPaint.setShader(new LinearGradient(
                glintCenter - 16f, 0f, glintCenter + 16f, 0f,
                new int[]{Color.TRANSPARENT, glintPeak, Color.TRANSPARENT},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawPath(ecgPath, ecgGlintPaint);

        // 5. 圆润粗体 'm' 与 'i' 竖干
        canvas.drawPath(mPath, strokeBodyPaint);
        canvas.drawLine(270f, 79f, 270f, 124f, strokeBodyPaint);

        // 6. 'i' 顶部主题色圆点 + 锐利高光点
        int primaryLight = Color.argb(255,
                Math.min(255, Color.red(primary) + 34),
                Math.min(255, Color.green(primary) + 30),
                Math.min(255, Color.blue(primary)));
        dotPaint.setShader(new LinearGradient(256f, 29f, 284f, 57f, primaryLight, primary, Shader.TileMode.CLAMP));
        canvas.drawCircle(270f, 43f, 13.5f, dotPaint);
        dotPaint.setShader(null);
        dotPaint.setColor(0x66FFFFFF);
        canvas.drawCircle(265.2f, 38.2f, 3.2f, dotPaint);

        canvas.restore();
    }
}
