package dev.ohealth.bridge.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

/**
 * 严格参照 Kyant0/AndroidLiquidGlass 的 LiquidBottomTabs + DampedDragAnimation 实现的
 * 底部液态玻璃悬浮双标签栏（全硬件加速）。
 *
 * - 尺寸：底座胶囊 212dp × 64dp，内边距 4dp，单个 tab 槽位 102dp × 56dp
 * - 物理：Choreographer 驱动二阶阻尼弹簧（DampedDragAnimation 同款参数）：
 *   - 按下/长按立刻弹出 78/56 ≈ 1.393× 放大液态玻璃水滴（高于底座！）
 *   - 拖拽中随速度轻微果冻拉伸/压缩，底座产生 ±4dp 弹性跟随偏移
 *   - 松手平滑吸附至最近标签并回落，点击另一标签会先弹起滑过再落回
 * - 分层绘制：API 33+ 由 BackdropHostLayout 按严格 Z 序合成 3 层 RenderNode，
 *   本视图负责交互、弹簧动画与图标绘制（支持常规底座图标 & 1.2× 主题色放大折射图标）。
 */
public class LiquidGlassNavBar extends View implements Choreographer.FrameCallback {

    public interface OnTabSelectedListener {
        void onTabSelected(int tabIndex);
    }

    public static final int TAB_HOME = 0;
    public static final int TAB_ABOUT = 1;

    private static final float DOCK_W_DP = 196f;
    private static final float DOCK_H_DP = 54f;
    private static final float DOCK_PAD_DP = 4f;
    private static final float TAB_H_DP = 46f;
    private static final float PRESSED_SCALE = 66f / 46f;

    private static final float VIEW_W_DP = 244f; // 预留悬浮水滴与阴影溢出空间
    private static final float VIEW_H_DP = 84f;

    /** 简单二阶阻尼弹簧（半隐式欧拉积分，稳定无抖动） */
    private static final class Spring {
        float value;
        float velocity;
        float target;
        final float damping;   // 阻尼比 ζ
        final float stiffness; // 刚度 k
        final float threshold;

        Spring(float initial, float damping, float stiffness, float threshold) {
            this.value = initial;
            this.target = initial;
            this.damping = damping;
            this.stiffness = stiffness;
            this.threshold = threshold;
        }

        void snap(float v) {
            value = v;
            target = v;
            velocity = 0f;
        }

        boolean step(float dt) {
            float omega = (float) Math.sqrt(stiffness);
            float c = 2f * damping * omega;
            float force = -stiffness * (value - target) - c * velocity;
            velocity += force * dt;
            value += velocity * dt;
            if (Math.abs(value - target) < threshold && Math.abs(velocity) < threshold * 10f) {
                value = target;
                velocity = 0f;
                return false;
            }
            return true;
        }
    }

    private int activeTab = TAB_HOME;
    private boolean liveBackdropActive = false;
    private boolean pointerDown = false;
    private boolean pendingRelease = false;
    private boolean dragging = false;
    private float downX = 0f;
    private float downY = 0f;
    private float lastX = 0f;
    private float dragOffsetAccum = 0f;
    private boolean pressPending = false;
    private long lastFrameNanos = 0L;
    private boolean running = false;

    private final Runnable pressDelayRunnable = new Runnable() {
        @Override
        public void run() {
            pressPending = false;
            if (pointerDown) {
                triggerPress();
            }
        }
    };

    // Kyant0 DampedDragAnimation 同款弹簧参数
    private final Spring valueSpring = new Spring(0f, 1.0f, 1000f, 0.001f);
    private final Spring velocitySpring = new Spring(0f, 0.5f, 300f, 0.01f);
    private final Spring pressSpring = new Spring(0f, 1.0f, 1000f, 0.001f);
    private final Spring scaleXSpring = new Spring(1f, 0.6f, 250f, 0.001f);
    private final Spring scaleYSpring = new Spring(1f, 0.7f, 250f, 0.001f);
    private final Spring panelOffsetSpring = new Spring(0f, 1.0f, 300f, 0.5f);

    private OnTabSelectedListener listener;

    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackShellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    public LiquidGlassNavBar(Context context) {
        super(context);
        setClickable(true);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        fallbackRimPaint.setStyle(Paint.Style.STROKE);
    }

    public void setOnTabSelectedListener(OnTabSelectedListener l) {
        this.listener = l;
    }

    public void setLiveBackdropActive(boolean active) {
        this.liveBackdropActive = active;
    }

    public float getPressProgress() {
        return clamp(pressSpring.value, 0f, 1f);
    }

    public boolean isDragging() {
        return dragging;
    }

    public void setActiveTab(int tab, boolean animate) {
        int clamped = (tab == TAB_ABOUT) ? TAB_ABOUT : TAB_HOME;
        if (!animate) {
            activeTab = clamped;
            valueSpring.snap(clamped);
            velocitySpring.snap(0f);
            pressSpring.snap(0f);
            scaleXSpring.snap(1f);
            scaleYSpring.snap(1f);
            panelOffsetSpring.snap(0f);
            pendingRelease = false;
            invalidateAll();
            return;
        }
        if (clamped == activeTab && !pointerDown && !dragging) {
            return;
        }
        activeTab = clamped;
        triggerPress();
        valueSpring.target = clamped;
        pendingRelease = true;
        ensureAnimating();
    }

    private void triggerPress() {
        pressSpring.target = 1f;
        scaleXSpring.target = PRESSED_SCALE;
        scaleYSpring.target = PRESSED_SCALE;
        ensureAnimating();
    }

    private void triggerRelease() {
        pressSpring.target = 0f;
        scaleXSpring.target = 1f;
        scaleYSpring.target = 1f;
        panelOffsetSpring.target = 0f;
        ensureAnimating();
    }

    private void ensureAnimating() {
        if (!running) {
            running = true;
            lastFrameNanos = 0L;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        running = false;
        removeCallbacks(pressDelayRunnable);
        Choreographer.getInstance().removeFrameCallback(this);
        super.onDetachedFromWindow();
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) {
            return;
        }
        float dt;
        if (lastFrameNanos == 0L) {
            dt = 1f / 60f;
        } else {
            dt = (frameTimeNanos - lastFrameNanos) / 1_000_000_000f;
            dt = clamp(dt, 0.001f, 0.032f);
        }
        lastFrameNanos = frameTimeNanos;

        boolean more = false;
        more |= valueSpring.step(dt);
        velocitySpring.target = valueSpring.velocity;
        more |= velocitySpring.step(dt);
        more |= scaleXSpring.step(dt);
        more |= scaleYSpring.step(dt);
        more |= panelOffsetSpring.step(dt);

        if (pendingRelease && !pointerDown
                && Math.abs(valueSpring.value - valueSpring.target) < 0.035f) {
            pendingRelease = false;
            triggerRelease();
        }
        more |= pressSpring.step(dt);

        invalidateAll();
        if (more || pointerDown || pendingRelease) {
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            running = false;
            lastFrameNanos = 0L;
        }
    }

    private void invalidateAll() {
        invalidate();
        if (getParent() instanceof View) {
            ((View) getParent()).invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        Context c = getContext();
        setMeasuredDimension(Math.round(Miuix.dpf(c, VIEW_W_DP)),
                Math.round(Miuix.dpf(c, VIEW_H_DP)));
    }

    private float panelOffsetPx() {
        Context c = getContext();
        float dockW = Miuix.dpf(c, DOCK_W_DP);
        float frac = clamp(panelOffsetSpring.value / Math.max(1f, dockW), -1f, 1f);
        float easeOut = 1f - (1f - Math.abs(frac)) * (1f - Math.abs(frac));
        return Miuix.dpf(c, 4f) * Math.signum(frac) * easeOut;
    }

    /** 底座胶囊在父容器中的实时矩形（含 ±4dp 偏移及按压 1+16dp/width 微缩扩） */
    public void getDockRectInParent(RectF out) {
        Context c = getContext();
        float dockW = Miuix.dpf(c, DOCK_W_DP);
        float dockH = Miuix.dpf(c, DOCK_H_DP);
        float press = getPressProgress();
        float scale = 1f + (Miuix.dpf(c, 16f) / dockW) * press;
        float w = dockW * scale;
        float h = dockH * scale;
        float cx = getLeft() + getTranslationX() + getWidth() / 2f + panelOffsetPx();
        float cy = getTop() + getTranslationY() + getHeight() / 2f;
        out.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
    }

    /** 悬浮液态玻璃水滴在父容器中的实时矩形（含 78/56 放大与速度果冻拉伸） */
    public void getDropletRectInParent(RectF out) {
        Context c = getContext();
        float dockW = Miuix.dpf(c, DOCK_W_DP);
        float pad = Miuix.dpf(c, DOCK_PAD_DP);
        float tabW = (dockW - pad * 2f) / 2f;
        float tabH = Miuix.dpf(c, TAB_H_DP);

        float dockCenterX = getLeft() + getTranslationX() + getWidth() / 2f + panelOffsetPx();
        float dockCenterY = getTop() + getTranslationY() + getHeight() / 2f;
        float dockLeft = dockCenterX - dockW / 2f;

        float slotCx = dockLeft + pad + (valueSpring.value + 0.5f) * tabW;
        float slotCy = dockCenterY;

        float vel = velocitySpring.value / 10f;
        float sx = scaleXSpring.value / (1f - clamp(vel * 0.75f, -0.2f, 0.2f));
        float sy = scaleYSpring.value * (1f - clamp(vel * 0.25f, -0.2f, 0.2f));

        float hw = (tabW / 2f) * sx;
        float hh = (tabH / 2f) * sy;
        out.set(slotCx - hw, slotCy - hh, slotCx + hw, slotCy + hh);
    }

    /**
     * 在给定的 Canvas（父容器坐标系）上绘制双标签矢量图标。
     * @param accentMagnified true 时为主题色 + 1.2× 放大（供悬浮液态玻璃水滴折射采样）
     */
    public void drawDockIcons(Canvas canvas, boolean accentMagnified) {
        Context c = getContext();
        boolean dark = Miuix.dark(c);
        float dockW = Miuix.dpf(c, DOCK_W_DP);
        float pad = Miuix.dpf(c, DOCK_PAD_DP);
        float tabW = (dockW - pad * 2f) / 2f;

        float dockCenterX = getLeft() + getTranslationX() + getWidth() / 2f + panelOffsetPx();
        float dockCenterY = getTop() + getTranslationY() + getHeight() / 2f;
        float dockLeft = dockCenterX - dockW / 2f;

        float homeCx = dockLeft + pad + tabW * 0.5f;
        float aboutCx = dockLeft + pad + tabW * 1.5f;

        float scale = accentMagnified ? (1f + 0.2f * getPressProgress()) : 1f;
        int accent = Miuix.primary(c);
        int activeColor = accentMagnified ? accent : Miuix.textMain(c);
        int idleColor = accentMagnified ? accent : (dark ? 0x99F5F5F7 : 0x99111114);
        boolean aboutSelected = valueSpring.value >= 0.5f;

        drawListTabIcon(canvas, c, homeCx, dockCenterY, scale, !aboutSelected ? activeColor : idleColor);
        drawInfoTabIcon(canvas, c, aboutCx, dockCenterY, scale, aboutSelected ? activeColor : idleColor);
    }

    private boolean isInsideDock(float x, float y) {
        Context c = getContext();
        float dockW = Miuix.dpf(c, DOCK_W_DP);
        float dockH = Miuix.dpf(c, DOCK_H_DP);
        float cx = getWidth() / 2f + panelOffsetPx();
        float cy = getHeight() / 2f;
        float halfW = dockW / 2f;
        float halfH = dockH / 2f;
        return x >= (cx - halfW) && x <= (cx + halfW)
                && y >= (cy - halfH) && y <= (cy + halfH);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        Context c = getContext();
        int action = event.getActionMasked();
        float x = event.getX();
        float y = event.getY();
        float dockW = Miuix.dpf(c, DOCK_W_DP);
        float pad = Miuix.dpf(c, DOCK_PAD_DP);
        float tabW = (dockW - pad * 2f) / 2f;

        if (action == MotionEvent.ACTION_DOWN) {
            if (!isInsideDock(x, y)) {
                // 透明溢出区域直接透传给下层 ScrollView，避免上滑误触
                return false;
            }
            pointerDown = true;
            pendingRelease = false;
            dragging = false;
            downX = x;
            downY = y;
            lastX = x;
            dragOffsetAccum = 0f;
            pressPending = true;
            removeCallbacks(pressDelayRunnable);
            postDelayed(pressDelayRunnable, 45L);
            return true;
        }

        if (action == MotionEvent.ACTION_MOVE && pointerDown) {
            float dx = x - lastX;
            lastX = x;
            float totalDx = Math.abs(x - downX);
            float totalDy = Math.abs(y - downY);
            if (!dragging) {
                if (totalDy > Miuix.dpf(c, 10f) && totalDy > totalDx * 1.2f) {
                    // 判定为竖向滑动，立刻取消按压并交给上层 ScrollView
                    pressPending = false;
                    removeCallbacks(pressDelayRunnable);
                    pointerDown = false;
                    triggerRelease();
                    return false;
                }
                if (totalDx > Miuix.dpf(c, 6f) && totalDx >= totalDy) {
                    dragging = true;
                    if (pressPending) {
                        pressPending = false;
                        removeCallbacks(pressDelayRunnable);
                        triggerPress();
                    }
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
            }
            if (dragging) {
                float next = clamp(valueSpring.target + dx / Math.max(1f, tabW), 0f, 1f);
                valueSpring.target = next;
                dragOffsetAccum += dx;
                panelOffsetSpring.snap(dragOffsetAccum);
                ensureAnimating();
            }
            return true;
        }

        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && pointerDown) {
            pointerDown = false;
            boolean wasPressPending = pressPending;
            pressPending = false;
            removeCallbacks(pressDelayRunnable);
            if (action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                pendingRelease = false;
                triggerRelease();
                return true;
            }
            int targetTab;
            if (dragging) {
                dragging = false;
                targetTab = valueSpring.target < 0.5f ? TAB_HOME : TAB_ABOUT;
            } else {
                targetTab = (x < getWidth() / 2f) ? TAB_HOME : TAB_ABOUT;
            }
            boolean changed = (targetTab != activeTab);
            activeTab = targetTab;
            if (wasPressPending) {
                triggerPress();
            }
            valueSpring.target = targetTab;
            pendingRelease = true;
            panelOffsetSpring.target = 0f;
            ensureAnimating();

            if (changed && listener != null) {
                listener.onTabSelected(targetTab);
            } else {
                performClick();
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (liveBackdropActive) {
            // API 33+ 由 BackdropHostLayout 按严格 Z 序渲染 3 层真实 GPU 液态玻璃与图标
            return;
        }
        // API 26–32 优雅半透明玻璃兜底
        Context c = getContext();
        boolean dark = Miuix.dark(c);
        float dockW = Miuix.dpf(c, DOCK_W_DP);
        float dockH = Miuix.dpf(c, DOCK_H_DP);
        float press = getPressProgress();
        float dockScale = 1f + (Miuix.dpf(c, 16f) / dockW) * press;
        float w = dockW * dockScale;
        float h = dockH * dockScale;
        float cx = getWidth() / 2f + panelOffsetPx();
        float cy = getHeight() / 2f;
        tmpRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);

        fallbackShellPaint.setColor(dark ? 0xB3121216 : 0xB3FAFAFA);
        canvas.drawRoundRect(tmpRect, h / 2f, h / 2f, fallbackShellPaint);
        fallbackRimPaint.setStrokeWidth(Miuix.dpf(c, 0.8f));
        fallbackRimPaint.setColor(dark ? 0x33FFFFFF : 0x99FFFFFF);
        canvas.drawRoundRect(tmpRect, h / 2f, h / 2f, fallbackRimPaint);

        // 滑块
        float pad = Miuix.dpf(c, DOCK_PAD_DP);
        float tabW = (dockW - pad * 2f) / 2f;
        float tabH = Miuix.dpf(c, TAB_H_DP);
        float slotCx = (cx - dockW / 2f) + pad + (valueSpring.value + 0.5f) * tabW;
        float hw = (tabW / 2f) * scaleXSpring.value;
        float hh = (tabH / 2f) * scaleYSpring.value;
        tmpRect.set(slotCx - hw, cy - hh, slotCx + hw, cy + hh);
        fallbackPillPaint.setColor(dark ? 0x22FFFFFF : 0x1A000000);
        canvas.drawRoundRect(tmpRect, hh, hh, fallbackPillPaint);

        // 局部坐标绘制图标
        canvas.save();
        canvas.translate(-(getLeft() + getTranslationX()), -(getTop() + getTranslationY()));
        drawDockIcons(canvas, press > 0.35f);
        canvas.restore();
    }

    private void drawListTabIcon(Canvas canvas, Context c, float cx, float cy, float mult, int color) {
        float s = (Miuix.dpf(c, 22f) / 24f) * mult;
        canvas.save();
        canvas.translate(cx - 12f * s, cy - 12f * s);
        canvas.scale(s, s);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setColor(color);
        iconPaint.setStrokeWidth(2.0f);
        tmpRect.set(3f, 4f, 21f, 20f);
        canvas.drawRoundRect(tmpRect, 3f, 3f, iconPaint);
        canvas.drawLine(9f, 4f, 9f, 20f, iconPaint);
        canvas.drawLine(13f, 9f, 17f, 9f, iconPaint);
        canvas.drawLine(13f, 13f, 17f, 13f, iconPaint);
        canvas.restore();
    }

    private void drawInfoTabIcon(Canvas canvas, Context c, float cx, float cy, float mult, int color) {
        float s = (Miuix.dpf(c, 22f) / 24f) * mult;
        canvas.save();
        canvas.translate(cx - 12f * s, cy - 12f * s);
        canvas.scale(s, s);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setColor(color);
        iconPaint.setStrokeWidth(2.0f);
        canvas.drawCircle(12f, 12f, 9f, iconPaint);
        canvas.drawLine(12f, 11f, 12f, 16f, iconPaint);
        iconPaint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(12f, 8f, 1.1f, iconPaint);
        canvas.restore();
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
