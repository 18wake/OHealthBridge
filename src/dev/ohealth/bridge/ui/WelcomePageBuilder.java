package dev.ohealth.bridge.ui;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.ohealth.bridge.HookEntry;
import dev.ohealth.bridge.miums.VirtualUmsKeepAliveService;
import dev.ohealth.bridge.util.SuShell;

/**
 * 首次启动与权限检测开始页（Recent.design 沉浸式 Bento 视觉 × Miuix 组件规范）。
 *
 * - 顶部柔光极光圆角舞台内嵌动态矢量 {@link OmiLogoView}
 * - 实时检测并支持一键获取：Root 权限、电池优化白名单、HyperOS 自启动、OPPO 健康勿扰访问
 * - 底部 LSPosed 激活状态胶囊与主操作按钮（全部就绪自动变绿）
 */
public final class WelcomePageBuilder {

    private static final String HEALTH_PKG = "com.heytap.health";
    private static final String PREF_AUTOSTART_VISITED = "miui_autostart_visited";
    private static final String PREF_HEALTH_DND_ROOT = "health_dnd_root_granted";
    private static final ExecutorService CHECK_EXEC = Executors.newSingleThreadExecutor();

    interface Callbacks {
        void onEnterHome();
        void onToast(String message);
    }

    static final class BuiltPage {
        final LinearLayout root;
        final Controller controller;

        BuiltPage(LinearLayout root, Controller controller) {
            this.root = root;
            this.controller = controller;
        }
    }

    private static final class PermRowRefs {
        final TextView statusPill;
        final TextView subtitle;

        PermRowRefs(TextView statusPill, TextView subtitle) {
            this.statusPill = statusPill;
            this.subtitle = subtitle;
        }
    }

    static final class Snapshot {
        final boolean hasRoot;
        final boolean batteryIgnored;
        final boolean autoStartOk;
        final boolean autoStartConfirmedByRoot;
        final boolean dndGranted;
        final boolean lsposedActive;
        final String frameworkSummary;

        Snapshot(boolean hasRoot, boolean batteryIgnored, boolean autoStartOk,
                 boolean autoStartConfirmedByRoot, boolean dndGranted,
                 boolean lsposedActive, String frameworkSummary) {
            this.hasRoot = hasRoot;
            this.batteryIgnored = batteryIgnored;
            this.autoStartOk = autoStartOk;
            this.autoStartConfirmedByRoot = autoStartConfirmedByRoot;
            this.dndGranted = dndGranted;
            this.lsposedActive = lsposedActive;
            this.frameworkSummary = frameworkSummary;
        }

        int readyCount() {
            int n = 0;
            if (hasRoot) n++;
            if (batteryIgnored) n++;
            if (autoStartOk) n++;
            if (dndGranted) n++;
            return n;
        }
    }

    static final class Controller {
        private final Activity activity;
        private final SharedPreferences uiPrefs;
        private final Callbacks callbacks;
        private final List<View> animTargets = new ArrayList<>();
        private final AtomicBoolean checking = new AtomicBoolean(false);

        private final TextView scoreLabel;
        private final View progressFill;
        private final View progressTrack;
        private final PermRowRefs rowRoot;
        private final PermRowRefs rowBattery;
        private final PermRowRefs rowAutoStart;
        private final PermRowRefs rowDnd;
        private final View lsposedDot;
        private final TextView lsposedText;
        private final Button btnEnter;
        private final Button btnOneKey;

        private volatile Snapshot lastSnapshot;

        Controller(Activity activity, SharedPreferences uiPrefs, Callbacks callbacks,
                   TextView scoreLabel, View progressFill, View progressTrack,
                   PermRowRefs rowRoot, PermRowRefs rowBattery,
                   PermRowRefs rowAutoStart, PermRowRefs rowDnd,
                   View lsposedDot, TextView lsposedText,
                   Button btnEnter, Button btnOneKey) {
            this.activity = activity;
            this.uiPrefs = uiPrefs;
            this.callbacks = callbacks;
            this.scoreLabel = scoreLabel;
            this.progressFill = progressFill;
            this.progressTrack = progressTrack;
            this.rowRoot = rowRoot;
            this.rowBattery = rowBattery;
            this.rowAutoStart = rowAutoStart;
            this.rowDnd = rowDnd;
            this.lsposedDot = lsposedDot;
            this.lsposedText = lsposedText;
            this.btnEnter = btnEnter;
            this.btnOneKey = btnOneKey;
        }

        void addAnimTarget(View v) {
            if (v != null) {
                animTargets.add(v);
            }
        }

        void playEntranceAnimation() {
            float offset = Miuix.dp(activity, 18);
            for (int i = 0; i < animTargets.size(); i++) {
                final View v = animTargets.get(i);
                v.animate().cancel();
                v.setAlpha(0f);
                v.setTranslationY(offset);
                v.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setStartDelay(i * 55L)
                        .setDuration(360L)
                        .start();
            }
        }

        void refreshAsync() {
            if (!checking.compareAndSet(false, true)) {
                return;
            }
            CHECK_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        final Snapshot snap = probePermissions(activity, uiPrefs);
                        lastSnapshot = snap;
                        activity.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!activity.isDestroyed()) {
                                    applySnapshot(snap);
                                }
                            }
                        });
                    } finally {
                        checking.set(false);
                    }
                }
            });
        }

        void onGrantAllByRoot() {
            callbacks.onToast("正在请求 Root 并配置全部保活与权限…");
            CHECK_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    boolean rootOk = SuShell.available();
                    if (!rootOk) {
                        callbacks.onToast("未获取到 Root 权限，可逐项手动开启");
                        refreshAsyncLater();
                        return;
                    }
                    SuShell.exec(VirtualUmsKeepAliveService.rootKeepAliveShellScript()
                            + "am startservice -n " + activity.getPackageName()
                            + "/dev.ohealth.bridge.miums.VirtualUmsKeepAliveService 2>/dev/null || true\n",
                            15L);
                    SuShell.Result dndRes = SuShell.exec("cmd notification allow_dnd " + HEALTH_PKG, 10L);
                    if (dndRes.success) {
                        uiPrefs.edit().putBoolean(PREF_HEALTH_DND_ROOT, true).apply();
                    }
                    callbacks.onToast("已应用 Root 保活与权限配置");
                    final Snapshot snap = probePermissions(activity, uiPrefs);
                    lastSnapshot = snap;
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!activity.isDestroyed()) {
                                applySnapshot(snap);
                            }
                        }
                    });
                }
            });
        }

        void onClickRoot() {
            callbacks.onToast("正在检测 Root 权限…");
            CHECK_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    boolean ok = SuShell.available();
                    if (ok) {
                        SuShell.exec(VirtualUmsKeepAliveService.rootKeepAliveShellScript()
                                + "am startservice -n " + activity.getPackageName()
                                + "/dev.ohealth.bridge.miums.VirtualUmsKeepAliveService 2>/dev/null || true\n",
                                10L);
                        callbacks.onToast("已获取 Root 权限并启用 :ums 保活");
                    } else {
                        callbacks.onToast("未获取到 Root 权限，请在管理器中授权");
                    }
                    refreshAsyncLater();
                }
            });
        }

        void onClickBattery() {
            CHECK_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    boolean hasRoot = lastSnapshot != null ? lastSnapshot.hasRoot : SuShell.available();
                    if (hasRoot) {
                        String pkg = activity.getPackageName();
                        SuShell.exec("dumpsys deviceidle whitelist +" + pkg + " 2>/dev/null || true\n"
                                + "am set-bg-restriction-level --user 0 " + pkg + " unrestricted 2>/dev/null || true\n"
                                + "am set-standby-bucket " + pkg + " active 2>/dev/null || true\n", 10L);
                    }
                    boolean ignored = isIgnoringBattery(activity);
                    if (ignored) {
                        callbacks.onToast("电池优化白名单已开启");
                        refreshAsyncLater();
                        return;
                    }
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            openBatterySettings(activity);
                        }
                    });
                }
            });
        }

        void onClickAutoStart() {
            uiPrefs.edit().putBoolean(PREF_AUTOSTART_VISITED, true).apply();
            CHECK_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    boolean hasRoot = lastSnapshot != null ? lastSnapshot.hasRoot : SuShell.available();
                    if (hasRoot) {
                        String pkg = activity.getPackageName();
                        SuShell.exec("cmd appops set " + pkg + " 10008 allow 2>/dev/null || true\n"
                                + "cmd appops set " + pkg + " 10021 allow 2>/dev/null || true\n"
                                + "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow 2>/dev/null || true\n"
                                + "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true\n",
                                10L);
                    }
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            openMiuiAutoStart(activity);
                        }
                    });
                }
            });
        }

        void onClickDnd() {
            CHECK_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    boolean hasRoot = lastSnapshot != null ? lastSnapshot.hasRoot : SuShell.available();
                    if (hasRoot) {
                        SuShell.Result r = SuShell.exec("cmd notification allow_dnd " + HEALTH_PKG, 10L);
                        if (r.success) {
                            uiPrefs.edit().putBoolean(PREF_HEALTH_DND_ROOT, true).apply();
                            callbacks.onToast("已为 OPPO 健康授权勿扰访问");
                            refreshAsyncLater();
                            return;
                        }
                    }
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            openDndSettings(activity);
                        }
                    });
                }
            });
        }

        private void refreshAsyncLater() {
            final Snapshot snap = probePermissions(activity, uiPrefs);
            lastSnapshot = snap;
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!activity.isDestroyed()) {
                        applySnapshot(snap);
                    }
                }
            });
        }

        private void applySnapshot(Snapshot s) {
            int ready = s.readyCount();
            boolean allReady = (ready == 4);
            scoreLabel.setText(ready + " / 4 已就绪");
            scoreLabel.setTextColor(allReady ? Miuix.statusOk() : Miuix.primary(activity));

            final float ratio = ready / 4f;
            GradientDrawable fillBg = new GradientDrawable();
            fillBg.setCornerRadius(Miuix.dp(activity, 99));
            fillBg.setColor(allReady ? Miuix.statusOk() : Miuix.primary(activity));
            progressFill.setBackground(fillBg);
            progressTrack.post(new Runnable() {
                @Override
                public void run() {
                    int w = progressTrack.getWidth();
                    if (w <= 0) return;
                    int targetW = Math.round(w * ratio);
                    if (ratio > 0f && targetW < Miuix.dp(activity, 12)) {
                        targetW = Miuix.dp(activity, 12);
                    }
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) progressFill.getLayoutParams();
                    if (lp.width != targetW) {
                        lp.width = targetW;
                        progressFill.setLayoutParams(lp);
                    }
                }
            });

            applyPill(rowRoot.statusPill, s.hasRoot ? "已授权" : "未授权", s.hasRoot ? STATE_OK : STATE_MISS);
            rowRoot.subtitle.setText(s.hasRoot
                    ? "已就绪 · 支持一键配置保活、勿扰与重启作用域"
                    : "点击请求 Root · 用于 :ums 保活与一键配置");

            applyPill(rowBattery.statusPill, s.batteryIgnored ? "已豁免" : "未豁免",
                    s.batteryIgnored ? STATE_OK : STATE_MISS);

            if (s.autoStartConfirmedByRoot) {
                applyPill(rowAutoStart.statusPill, "已放行", STATE_OK);
                rowAutoStart.subtitle.setText("已通过 AppOps 放行 · 建议同步确认系统无限制");
            } else if (s.autoStartOk) {
                applyPill(rowAutoStart.statusPill, "已确认", STATE_OK);
                rowAutoStart.subtitle.setText("已打开过自启动设置 · 确保省电策略为无限制");
            } else {
                applyPill(rowAutoStart.statusPill, "待确认", STATE_WARN);
                rowAutoStart.subtitle.setText("点击前往 HyperOS 自启动与后台无限制设置");
            }

            applyPill(rowDnd.statusPill, s.dndGranted ? "已授权" : "未授权",
                    s.dndGranted ? STATE_OK : STATE_MISS);

            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(s.lsposedActive ? Miuix.statusOk() : Miuix.statusOff());
            lsposedDot.setBackground(dotBg);
            String fw = s.frameworkSummary == null || s.frameworkSummary.isEmpty()
                    ? (s.lsposedActive ? "LSPosed 已激活" : "未检测到 Xposed 服务")
                    : s.frameworkSummary;
            lsposedText.setText(s.lsposedActive ? ("框架已激活 · " + fw) : ("框架状态 · " + fw));

            btnOneKey.setVisibility(allReady ? View.GONE : View.VISIBLE);
            GradientDrawable enterBg = new GradientDrawable();
            enterBg.setCornerRadius(Miuix.dp(activity, 16));
            enterBg.setColor(allReady ? Miuix.statusOk() : Miuix.primary(activity));
            btnEnter.setBackground(enterBg);
            btnEnter.setText(allReady ? "开始使用 OHealthBridge" : "先进入主页");
        }

        private static final int STATE_OK = 1;
        private static final int STATE_WARN = 2;
        private static final int STATE_MISS = 0;

        private void applyPill(TextView pill, String text, int state) {
            pill.setText(text);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(Miuix.dp(activity, 99));
            if (state == STATE_OK) {
                bg.setColor(Miuix.dark(activity) ? 0x2910B981 : 0x1F10B981);
                pill.setTextColor(Miuix.dark(activity) ? 0xFF34D399 : 0xFF0B875B);
            } else if (state == STATE_WARN) {
                bg.setColor(Miuix.dark(activity) ? 0x29F59E0B : 0x1FF59E0B);
                pill.setTextColor(Miuix.dark(activity) ? 0xFFFBBF24 : 0xFFB45309);
            } else {
                bg.setColor(Miuix.dark(activity) ? 0x29EF4444 : 0x1AEF4444);
                pill.setTextColor(Miuix.dark(activity) ? 0xFFF87171 : 0xFFDC2626);
            }
            pill.setBackground(bg);
        }
    }

    private WelcomePageBuilder() {
    }

    static BuiltPage build(final Activity activity, final SharedPreferences uiPrefs,
                           final Callbacks callbacks) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, Miuix.dp(activity, 52), 0, Miuix.dp(activity, 40));

        // 1) Recent.design 风格沉浸式柔光品牌舞台
        FrameLayout heroStage = new FrameLayout(activity);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hsLp.setMargins(Miuix.dp(activity, 16), Miuix.dp(activity, 4),
                Miuix.dp(activity, 16), Miuix.dp(activity, 16));
        heroStage.setLayoutParams(hsLp);

        HeroBackdropView backdrop = new HeroBackdropView(activity);
        heroStage.addView(backdrop, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout heroInner = new LinearLayout(activity);
        heroInner.setOrientation(LinearLayout.VERTICAL);
        heroInner.setGravity(Gravity.CENTER_HORIZONTAL);
        heroInner.setPadding(Miuix.dp(activity, 20), Miuix.dp(activity, 26),
                Miuix.dp(activity, 20), Miuix.dp(activity, 24));

        OmiLogoView logo = new OmiLogoView(activity);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Miuix.dp(activity, 184), Miuix.dp(activity, 102));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        heroInner.addView(logo, logoLp);

        TextView badge = Miuix.pill(activity,
                "MiUMS · API 102 · v" + HookEntry.MODULE_VERSION,
                Miuix.dark(activity) ? 0x2EFFFFFF : 0xCCFFFFFF,
                Miuix.dark(activity) ? 0xFFE6ECFF : 0xFF334155);
        badge.setTextSize(10.5f);
        badge.setPadding(Miuix.dp(activity, 11), Miuix.dp(activity, 4),
                Miuix.dp(activity, 11), Miuix.dp(activity, 4));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = Miuix.dp(activity, 10);
        heroInner.addView(badge, bLp);

        TextView headline = Miuix.label(activity, "欢迎使用 OHealthBridge",
                23f, Miuix.textMain(activity), true);
        headline.setGravity(Gravity.CENTER_HORIZONTAL);
        headline.setPadding(0, Miuix.dp(activity, 12), 0, 0);
        heroInner.addView(headline, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView desc = Miuix.label(activity,
                "完成权限检查，确保 MiUMS 流体云与跨端同步\n常驻运行、不被系统冻结",
                12.5f, Miuix.textSub(activity), false);
        desc.setGravity(Gravity.CENTER_HORIZONTAL);
        desc.setLineSpacing(Miuix.dp(activity, 3), 1f);
        desc.setPadding(0, Miuix.dp(activity, 6), 0, 0);
        heroInner.addView(desc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        heroStage.addView(heroInner, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        root.addView(heroStage);

        // 2) Bento 进度概览卡
        LinearLayout progressCard = Miuix.card(activity);
        progressCard.setPadding(Miuix.dp(activity, 18), Miuix.dp(activity, 14),
                Miuix.dp(activity, 14), Miuix.dp(activity, 15));

        LinearLayout pHead = new LinearLayout(activity);
        pHead.setOrientation(LinearLayout.HORIZONTAL);
        pHead.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout pTexts = new LinearLayout(activity);
        pTexts.setOrientation(LinearLayout.VERTICAL);
        pTexts.addView(Miuix.label(activity, "权限就绪状态", 12f, Miuix.textSub(activity), true));
        TextView scoreLabel = Miuix.label(activity, "正在检测…", 18f, Miuix.primary(activity), true);
        scoreLabel.setPadding(0, Miuix.dp(activity, 2), 0, 0);
        pTexts.addView(scoreLabel);
        pHead.addView(pTexts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnOneKey = Miuix.primaryTintedButton(activity, "一键 Root 授权");
        btnOneKey.setTextSize(12f);
        btnOneKey.setMinHeight(Miuix.dp(activity, 34));
        btnOneKey.setPadding(Miuix.dp(activity, 12), 0, Miuix.dp(activity, 12), 0);
        pHead.addView(btnOneKey, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Miuix.dp(activity, 34)));

        FrameLayout refreshBtn = new FrameLayout(activity);
        refreshBtn.setClickable(true);
        refreshBtn.setContentDescription("刷新权限状态");
        Miuix.IconView refreshIcon = new Miuix.IconView(
                activity, Miuix.ICON_RESTART, Miuix.textSub(activity), 2.0f);
        refreshBtn.addView(refreshIcon, new FrameLayout.LayoutParams(
                Miuix.dp(activity, 18), Miuix.dp(activity, 18), Gravity.CENTER));
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(
                Miuix.dp(activity, 36), Miuix.dp(activity, 36));
        rfLp.leftMargin = Miuix.dp(activity, 4);
        pHead.addView(refreshBtn, rfLp);
        progressCard.addView(pHead);

        FrameLayout progressTrack = new FrameLayout(activity);
        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setCornerRadius(Miuix.dp(activity, 99));
        trackBg.setColor(Miuix.surfaceHigh(activity));
        progressTrack.setBackground(trackBg);
        View progressFill = new View(activity);
        GradientDrawable fillBg = new GradientDrawable();
        fillBg.setCornerRadius(Miuix.dp(activity, 99));
        fillBg.setColor(Miuix.primary(activity));
        progressFill.setBackground(fillBg);
        progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                0, Miuix.dp(activity, 7)));
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(activity, 7));
        trLp.topMargin = Miuix.dp(activity, 12);
        trLp.rightMargin = Miuix.dp(activity, 4);
        progressCard.addView(progressTrack, trLp);
        root.addView(progressCard);

        // 3) 权限列表卡（4 项实时检测与一键授权）
        TextView listTitle = Miuix.smallTitle(activity, "必要与推荐权限");
        root.addView(listTitle);

        LinearLayout permCard = Miuix.card(activity);
        final Controller[] ref = new Controller[1];

        PermRowRefs rowRoot = addPermRow(activity, permCard,
                Miuix.ICON_SHIELD, 0xFF5B7CFA, 0x1F5B7CFA,
                "Root 权限", "用于 :ums 常驻保活、勿扰与一键重启作用域",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (ref[0] != null) ref[0].onClickRoot();
                    }
                });
        Miuix.addDivider(activity, permCard, 62);

        PermRowRefs rowBattery = addPermRow(activity, permCard,
                Miuix.ICON_BATTERY, 0xFF10B981, 0x2410B981,
                "电池优化白名单", "避免息屏后系统冻结虚拟 UMS 进程",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (ref[0] != null) ref[0].onClickBattery();
                    }
                });
        Miuix.addDivider(activity, permCard, 62);

        PermRowRefs rowAutoStart = addPermRow(activity, permCard,
                Miuix.ICON_CLOUD, 0xFF3482FF, 0x1F3482FF,
                "HyperOS 自启动与后台", "点击放行 AppOps 并前往系统设置确认无限制",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (ref[0] != null) ref[0].onClickAutoStart();
                    }
                });
        Miuix.addDivider(activity, permCard, 62);

        PermRowRefs rowDnd = addPermRow(activity, permCard,
                Miuix.ICON_MOON, 0xFF7C5CFC, 0x1F7C5CFC,
                "OPPO 健康勿扰访问", "允许手机与手表勿扰状态双向跟随",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (ref[0] != null) ref[0].onClickDnd();
                    }
                });
        root.addView(permCard);

        // 4) LSPosed 激活状态细条
        LinearLayout statusRow = new LinearLayout(activity);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER);
        statusRow.setPadding(Miuix.dp(activity, 14), Miuix.dp(activity, 9),
                Miuix.dp(activity, 14), Miuix.dp(activity, 9));
        GradientDrawable srBg = new GradientDrawable();
        srBg.setCornerRadius(Miuix.dp(activity, 99));
        srBg.setColor(Miuix.cardBg(activity));
        statusRow.setBackground(srBg);
        View lsposedDot = new View(activity);
        GradientDrawable ldBg = new GradientDrawable();
        ldBg.setShape(GradientDrawable.OVAL);
        ldBg.setColor(Miuix.statusOff());
        lsposedDot.setBackground(ldBg);
        LinearLayout.LayoutParams ldLp = new LinearLayout.LayoutParams(
                Miuix.dp(activity, 7), Miuix.dp(activity, 7));
        ldLp.rightMargin = Miuix.dp(activity, 7);
        statusRow.addView(lsposedDot, ldLp);
        TextView lsposedText = Miuix.label(activity, "正在检查 Xposed 框架状态…",
                11.5f, Miuix.textSub(activity), true);
        statusRow.addView(lsposedText);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srLp.gravity = Gravity.CENTER_HORIZONTAL;
        srLp.topMargin = Miuix.dp(activity, 14);
        root.addView(statusRow, srLp);

        // 5) 底部主操作区
        Button btnEnter = Miuix.primaryButton(activity, "先进入主页");
        btnEnter.setTextSize(15.5f);
        btnEnter.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Miuix.dp(activity, 50));
        eLp.setMargins(Miuix.dp(activity, 16), Miuix.dp(activity, 18),
                Miuix.dp(activity, 16), Miuix.dp(activity, 8));
        GradientDrawable enterBg = new GradientDrawable();
        enterBg.setCornerRadius(Miuix.dp(activity, 16));
        enterBg.setColor(Miuix.primary(activity));
        btnEnter.setBackground(enterBg);
        root.addView(btnEnter, eLp);

        TextView footerTip = Miuix.label(activity,
                "随时可在首页顶部「权限检测」胶囊处重新打开此页面",
                11.5f, Miuix.textTertiary(activity), false);
        footerTip.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(footerTip, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final Controller controller = new Controller(
                activity, uiPrefs, callbacks,
                scoreLabel, progressFill, progressTrack,
                rowRoot, rowBattery, rowAutoStart, rowDnd,
                lsposedDot, lsposedText, btnEnter, btnOneKey);
        ref[0] = controller;
        controller.addAnimTarget(heroStage);
        controller.addAnimTarget(progressCard);
        controller.addAnimTarget(permCard);
        controller.addAnimTarget(statusRow);
        controller.addAnimTarget(btnEnter);

        btnOneKey.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                controller.onGrantAllByRoot();
            }
        });
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                controller.refreshAsync();
                callbacks.onToast("正在重新检测权限…");
            }
        });
        btnEnter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                callbacks.onEnterHome();
            }
        });

        return new BuiltPage(root, controller);
    }

    private static PermRowRefs addPermRow(Context ctx, LinearLayout card,
                                          int iconType, int iconTint, int iconBg,
                                          String title, String subText,
                                          View.OnClickListener onClick) {
        LinearLayout row = Miuix.row(ctx);
        row.setClickable(true);
        row.setMinimumHeight(Miuix.dp(ctx, 64));
        row.addView(Miuix.iconBadge(ctx, iconType, iconTint, iconBg));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Miuix.label(ctx, title, 14.5f, Miuix.textMain(ctx), true));
        TextView sub = Miuix.label(ctx, subText, 11.5f, Miuix.textSub(ctx), false);
        sub.setPadding(0, Miuix.dp(ctx, 2), 0, 0);
        texts.addView(sub);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = Miuix.dp(ctx, 13);
        row.addView(texts, tLp);

        TextView pill = Miuix.pill(ctx, "检测中", Miuix.surfaceHigh(ctx), Miuix.textSub(ctx));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pLp.leftMargin = Miuix.dp(ctx, 8);
        row.addView(pill, pLp);

        Miuix.IconView chev = new Miuix.IconView(ctx, Miuix.ICON_CHEVRON, Miuix.textTertiary(ctx), 2.0f);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                Miuix.dp(ctx, 16), Miuix.dp(ctx, 16));
        cLp.leftMargin = Miuix.dp(ctx, 5);
        row.addView(chev, cLp);

        row.setOnClickListener(onClick);
        card.addView(row);
        return new PermRowRefs(pill, sub);
    }

    private static Snapshot probePermissions(Context ctx, SharedPreferences uiPrefs) {
        boolean hasRoot = false;
        try {
            hasRoot = SuShell.available();
        } catch (Throwable ignored) {
        }
        boolean batteryIgnored = isIgnoringBattery(ctx);
        boolean autoStartRoot = false;
        if (hasRoot) {
            try {
                SuShell.Result r = SuShell.exec(
                        "cmd appops get " + ctx.getPackageName() + " 10008 2>/dev/null || true", 5L);
                if (r.success && r.output != null && r.output.toLowerCase().contains("allow")) {
                    autoStartRoot = true;
                }
            } catch (Throwable ignored) {
            }
        }
        boolean autoStartOk = autoStartRoot || uiPrefs.getBoolean(PREF_AUTOSTART_VISITED, false);
        boolean dndGranted = isHealthDndGranted(ctx, uiPrefs, hasRoot);
        boolean lsposedActive = false;
        try {
            lsposedActive = RemoteSettings.awaitService() != null;
        } catch (Throwable ignored) {
        }
        String summary = "";
        try {
            summary = RemoteSettings.getFrameworkSummary();
        } catch (Throwable ignored) {
        }
        return new Snapshot(hasRoot, batteryIgnored, autoStartOk, autoStartRoot,
                dndGranted, lsposedActive, summary);
    }

    private static boolean isIgnoringBattery(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    public static boolean parseDndGrantFromDumpsys(String output, String pkg) {
        if (output == null || output.isEmpty() || pkg == null || pkg.isEmpty()) {
            return false;
        }
        boolean inPolicySection = false;
        String[] lines = output.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            String lower = line.toLowerCase();
            if (lower.startsWith("condition providers")
                    || lower.startsWith("policy access")
                    || lower.startsWith("notificationpolicy")) {
                inPolicySection = true;
                if (containsStandalonePackage(line, pkg)) {
                    return true;
                }
                continue;
            }
            if (lower.startsWith("notification listeners")
                    || lower.startsWith("notification assistants")
                    || lower.startsWith("zen mode")
                    || lower.startsWith("ranking")) {
                inPolicySection = false;
                continue;
            }
            if (inPolicySection && containsStandalonePackage(line, pkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsStandalonePackage(String text, String pkg) {
        int idx = 0;
        while ((idx = text.indexOf(pkg, idx)) >= 0) {
            boolean leftOk = idx == 0 || !isPkgChar(text.charAt(idx - 1));
            int end = idx + pkg.length();
            boolean rightOk = end >= text.length()
                    || (!isPkgChar(text.charAt(end)) && text.charAt(end) != '/');
            if (leftOk && rightOk) {
                return true;
            }
            idx = end;
        }
        return false;
    }

    private static boolean isPkgChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '.';
    }

    private static boolean isHealthDndGranted(Context ctx, SharedPreferences uiPrefs, boolean hasRoot) {
        try {
            String val = Settings.Secure.getString(
                    ctx.getContentResolver(), "enabled_notification_policy_access_packages");
            if (val != null && containsStandalonePackage(val, HEALTH_PKG)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        if (hasRoot) {
            try {
                SuShell.Result r = SuShell.exec(
                        "cmd notification list_dnd_packages 2>/dev/null || true; "
                                + "dumpsys notification --noredact 2>/dev/null "
                                + "| sed -n '/Condition providers/,/Notification listeners/p; /Policy access/,/Zen Mode/p' "
                                + "| head -n 120", 6L);
                if (r.success && r.output != null) {
                    if (parseDndGrantFromDumpsys(r.output, HEALTH_PKG)
                            || containsStandalonePackage(r.output, HEALTH_PKG)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return uiPrefs != null && uiPrefs.getBoolean(PREF_HEALTH_DND_ROOT, false);
    }

    private static void openBatterySettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + ctx.getPackageName()));
            ctx.startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        try {
            ctx.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (Throwable ignored) {
        }
    }

    private static void openMiuiAutoStart(Context ctx) {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return;
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + ctx.getPackageName()));
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private static void openDndSettings(Context ctx) {
        try {
            ctx.startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
        } catch (Throwable ignored) {
        }
    }

    /** Recent.design 风格的柔光极光渐变圆角舞台背景（纯 Canvas）。 */
    private static final class HeroBackdropView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow1 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final android.graphics.Path clip = new android.graphics.Path();

        HeroBackdropView(Context c) {
            super(c);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(Math.max(1f, Miuix.dpf(c, 0.9f)));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = Miuix.dpf(getContext(), 28);
            rect.set(0f, 0f, w, h);
            clip.reset();
            clip.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW);

            boolean isDark = Miuix.dark(getContext());
            bgPaint.setShader(new LinearGradient(0f, 0f, w, h,
                    isDark ? new int[]{0xFF12172A, 0xFF10131C, 0xFF0E1B1A}
                            : new int[]{0xFFEEF2FF, 0xFFF8FAFF, 0xFFECFDF5},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));

            glow1.setShader(new RadialGradient(w * 0.22f, h * 0.24f, Math.max(w, h) * 0.58f,
                    isDark ? 0x455B7CFA : 0x335B7CFA, 0x00000000, Shader.TileMode.CLAMP));
            glow2.setShader(new RadialGradient(w * 0.86f, h * 0.82f, Math.max(w, h) * 0.52f,
                    isDark ? 0x3810B981 : 0x2810B981, 0x00000000, Shader.TileMode.CLAMP));

            canvas.save();
            canvas.clipPath(clip);
            canvas.drawRect(rect, bgPaint);
            canvas.drawRect(rect, glow1);
            canvas.drawRect(rect, glow2);
            canvas.restore();

            borderPaint.setColor(isDark ? 0x24FFFFFF : 0x1A5B7CFA);
            rect.inset(0.5f, 0.5f);
            canvas.drawRoundRect(rect, r, r, borderPaint);
        }
    }
}
