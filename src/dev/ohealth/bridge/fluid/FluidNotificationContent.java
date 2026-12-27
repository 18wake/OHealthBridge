/* Adapted from OHealth Fluid Unlock, MIT License.
 * Copyright (c) 2026 OHealth Fluid Unlock contributors.
 * See META-INF/OHealthFluidUnlock-LICENSE.txt.
 */
package dev.ohealth.bridge.fluid;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

final class FluidNotificationContent {
    private static final int MAX_ICON_SIZE = 96;
    private static final int MAX_TEXTS = 18;

    private FluidNotificationContent() {
    }

    static String[] text(Notification n, HyperOsFocusParser.FocusData focus) {
        if (focus != null && focus.hasText()) {
            final String fTitle = !focus.title.isEmpty() ? focus.title
                    : (!focus.highlightTitle.isEmpty() ? focus.highlightTitle
                    : (!focus.rvTexts.isEmpty() ? focus.rvTexts.get(0) : ""));
            final StringBuilder fBody = new StringBuilder();
            appendUnique(fBody, focus.content);
            appendUnique(fBody, focus.subContent);
            if (!focus.highlightTitle.isEmpty() && !focus.highlightTitle.equals(fTitle)) {
                appendUnique(fBody, focus.highlightTitle);
            }
            appendUnique(fBody, focus.highlightContent);
            for (String t : focus.rvTexts) {
                if (t != null && !t.equals(fTitle)) {
                    appendUnique(fBody, t);
                }
            }
            return new String[]{fTitle, fBody.toString()};
        }
        Bundle b = n.extras;
        Set<String> parts = new LinkedHashSet<>();
        String title = "";
        if (b != null) {
            title = AmapFluidBridge.clean(b.getCharSequence(Notification.EXTRA_TITLE));
            if (title.isEmpty()) {
                title = AmapFluidBridge.clean(b.getCharSequence(Notification.EXTRA_TITLE_BIG));
            }
            add(parts, b.getCharSequence(Notification.EXTRA_TEXT));
            add(parts, b.getCharSequence(Notification.EXTRA_BIG_TEXT));
            add(parts, b.getCharSequence(Notification.EXTRA_SUB_TEXT));
            add(parts, b.getCharSequence(Notification.EXTRA_INFO_TEXT));
            add(parts, b.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        }
        add(parts, n.tickerText);
        if (title.isEmpty() && !parts.isEmpty()) {
            title = parts.iterator().next();
        }
        parts.remove(title);
        return new String[]{title, String.join(" · ", parts)};
    }

    private static void appendUnique(StringBuilder sb, String raw) {
        final String value = AmapFluidBridge.clean(raw);
        if (value.isEmpty() || sb.indexOf(value) >= 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("  ");
        }
        sb.append(value.length() > 200 ? value.substring(0, 200) : value);
    }

    private static void add(Set<String> parts, CharSequence text) {
        String value = AmapFluidBridge.clean(text);
        if (!value.isEmpty() && parts.size() < MAX_TEXTS) {
            parts.add(value.length() > 200 ? value.substring(0, 200) : value);
        }
    }

    static void enrichFromFocusRemoteViews(StatusBarNotification sbn, HyperOsFocusParser.FocusData data,
                                          Context context) {
        if (context == null || sbn == null || sbn.getNotification() == null || data == null) {
            return;
        }
        Bundle extras = sbn.getNotification().extras;
        if (extras == null) {
            return;
        }
        String pkg = sbn.getPackageName();
        for (String key : HyperOsFocusParser.FOCUS_RV_KEYS) {
            Object value = extras.getParcelable(key);
            if (!(value instanceof RemoteViews)) {
                continue;
            }
            RemoteViews rv = (RemoteViews) value;
            Context pkgCtx = resolvePackageContext(context, rv, pkg);
            int before = data.rvTexts.size();
            boolean ok = readRemoteViews(pkgCtx, rv, data);
            if (!ok || data.rvTexts.size() == before) {
                ok |= readRemoteViewsActions(rv, pkgCtx, data);
            }
            if (ok) {
                if (!data.rvTexts.isEmpty()) {
                    if (data.title.isEmpty()) {
                        data.title = data.rvTexts.get(0);
                    }
                    if (data.content.isEmpty() && data.rvTexts.size() > 1) {
                        data.content = data.rvTexts.get(1);
                    }
                    if (data.subContent.isEmpty() && data.rvTexts.size() > 2) {
                        final StringBuilder sb = new StringBuilder();
                        for (int i = 2; i < data.rvTexts.size(); i++) {
                            appendUnique(sb, data.rvTexts.get(i));
                        }
                        data.subContent = sb.toString();
                    }
                }
                return;
            }
        }
    }

    static HyperOsFocusParser.FocusData ongoingContent(StatusBarNotification sbn, Context context) {
        Notification n = sbn.getNotification();
        HyperOsFocusParser.FocusData data = new HyperOsFocusParser.FocusData();
        String pkg = sbn.getPackageName();
        if (readRemoteViews(resolvePackageContext(context, n.bigContentView, pkg), n.bigContentView, data)
                || readRemoteViews(resolvePackageContext(context, n.contentView, pkg), n.contentView, data)) {
            if (!data.rvTexts.isEmpty()) {
                data.title = data.rvTexts.get(0);
            }
            return data;
        }
        return null;
    }

    private static Context resolvePackageContext(Context context, RemoteViews views, String pkg) {
        if (context == null) {
            return null;
        }
        String rvPkg = views != null ? views.getPackage() : null;
        if (rvPkg == null || rvPkg.isEmpty()) {
            rvPkg = pkg;
        }
        if (rvPkg != null && !rvPkg.isEmpty()) {
            try {
                return context.createPackageContext(rvPkg, Context.CONTEXT_IGNORE_SECURITY);
            } catch (Throwable ignored) {
            }
        }
        return context;
    }

    private static boolean readRemoteViews(Context pkgCtx, RemoteViews views,
                                           HyperOsFocusParser.FocusData data) {
        if (views == null || pkgCtx == null) {
            return false;
        }
        try {
            readViews(views.apply(pkgCtx, new FrameLayout(pkgCtx)), pkgCtx, data, 0);
            return data.hasText() || data.hasProgress() || data.mainIconPng != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void readViews(View view, Context pkgCtx, HyperOsFocusParser.FocusData data,
                                  int depth) {
        if (view.getVisibility() != View.VISIBLE || depth > 16 || data.rvTexts.size() >= MAX_TEXTS) {
            return;
        }
        if (view instanceof TextView) {
            String text = AmapFluidBridge.clean(((TextView) view).getText());
            if (!text.isEmpty()) {
                String idName = entryName(pkgCtx, view.getId());
                if (isIgnoredActionTextView(idName, text)) {
                    return;
                }
                if (!data.rvTexts.contains(text)) {
                    data.rvTexts.add(text);
                }
                if (!"no_id".equals(idName) && !idName.startsWith("0x")
                        && !data.rvViews.containsKey(idName)) {
                    data.rvViews.put(idName, text);
                }
            }
        } else if (view instanceof ProgressBar && !data.hasProgress()) {
            ProgressBar progress = (ProgressBar) view;
            if (!progress.isIndeterminate() && progress.getMax() > 0) {
                data.progress = 100 * progress.getProgress() / progress.getMax();
            }
        } else if (view instanceof ImageView) {
            String idName = entryName(pkgCtx, view.getId());
            Drawable image = ((ImageView) view).getDrawable();
            if (image instanceof BitmapDrawable) {
                Bitmap bmp = ((BitmapDrawable) image).getBitmap();
                if (bmp != null && !bmp.isRecycled()) {
                    if (data.mainIconPng == null && image.getIntrinsicWidth() >= 32) {
                        data.mainIconPng = bitmapToPng(bmp);
                    }
                    if (data.productRawPng == null && !PickupCardHelper.isIgnoredProductViewId(idName)) {
                        int minSide = Math.min(bmp.getWidth(), bmp.getHeight());
                        float ratio = (float) Math.max(bmp.getWidth(), bmp.getHeight()) / Math.max(1, minSide);
                        boolean preferred = PickupCardHelper.isPreferredProductViewId(idName);
                        if (minSide >= 64 && (preferred || (ratio < 2.2f && !PickupCardHelper.isSolidColorBitmap(bmp)))) {
                            ByteArrayOutputStream out = new ByteArrayOutputStream();
                            if (bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                byte[] raw = out.toByteArray();
                                if (raw.length > 0) {
                                    data.productRawPng = raw;
                                }
                            }
                        }
                    }
                }
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                readViews(group.getChildAt(i), pkgCtx, data, depth + 1);
            }
        }
    }

    private static boolean readRemoteViewsActions(RemoteViews rv, Context pkgCtx,
                                                  HyperOsFocusParser.FocusData data) {
        if (rv == null) {
            return false;
        }
        boolean added = false;
        try {
            Object rawActions = readField(rv, "mActions");
            if (!(rawActions instanceof Collection)) {
                return false;
            }
            for (Object action : (Collection<?>) rawActions) {
                if (action == null) {
                    continue;
                }
                Object methodObj = readField(action, "methodName");
                Object viewIdObj = readField(action, "viewId");
                Object valueObj = readField(action, "value");
                String methodName = methodObj != null ? String.valueOf(methodObj) : "";
                int viewId = viewIdObj instanceof Integer ? (Integer) viewIdObj : View.NO_ID;
                String idName = entryName(pkgCtx, viewId);
                if (valueObj instanceof CharSequence) {
                    String text = AmapFluidBridge.clean((CharSequence) valueObj);
                    if (!text.isEmpty()) {
                        if (("setText".equals(methodName) || "setContentDescription".equals(methodName))) {
                            if (isIgnoredActionTextView(idName, text)) {
                                continue;
                            }
                            if (data.rvTexts.size() < MAX_TEXTS && !data.rvTexts.contains(text)) {
                                data.rvTexts.add(text);
                                added = true;
                            }
                            if (!"no_id".equals(idName) && !idName.startsWith("0x")
                                    && !data.rvViews.containsKey(idName)) {
                                data.rvViews.put(idName, text);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return added;
    }

    private static boolean isIgnoredActionTextView(String idName, String text) {
        if ("memory_scene_focus_action".equals(idName)
                || "memory_scene_rear_action".equals(idName)) {
            return true;
        }
        if (idName == null || text == null) {
            return false;
        }
        String lowerId = idName.toLowerCase(java.util.Locale.US);
        if (!lowerId.contains("action") && !lowerId.contains("btn") && !lowerId.contains("button")) {
            return false;
        }
        String t = text.trim();
        return "已取餐".equals(t) || "已取件".equals(t) || "已完成".equals(t)
                || "添加日程".equals(t) || "查看".equals(t) || "点击查看".equals(t)
                || "立即查看".equals(t) || "去查看".equals(t) || "查看详情".equals(t)
                || "知道了".equals(t) || "关闭".equals(t);
    }

    private static Object readField(Object target, String name) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String entryName(Context ctx, int id) {
        if (id == View.NO_ID || id == 0) {
            return "no_id";
        }
        if (ctx != null) {
            try {
                return ctx.getResources().getResourceEntryName(id);
            } catch (Throwable ignored) {
            }
        }
        return "0x" + Integer.toHexString(id);
    }

    static byte[] iconPng(Context context, Icon icon) {
        if (icon == null || icon.getType() == Icon.TYPE_URI || icon.getType() == Icon.TYPE_URI_ADAPTIVE_BITMAP) {
            return null;
        }
        try {
            return drawableToPng(icon.loadDrawable(context));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static byte[] drawableToPng(Drawable drawable) {
        if (drawable == null) {
            return null;
        }
        Bitmap bitmap = Bitmap.createBitmap(MAX_ICON_SIZE, MAX_ICON_SIZE, Bitmap.Config.ARGB_8888);
        try {
            drawable.setBounds(0, 0, MAX_ICON_SIZE, MAX_ICON_SIZE);
            drawable.draw(new Canvas(bitmap));
            return bitmapToPng(bitmap);
        } finally {
            bitmap.recycle();
        }
    }

    static byte[] bitmapToPng(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) {
            return null;
        }
        int size = Math.max(bitmap.getWidth(), bitmap.getHeight());
        Bitmap scaled = size <= MAX_ICON_SIZE ? bitmap : Bitmap.createScaledBitmap(bitmap,
                Math.max(1, bitmap.getWidth() * MAX_ICON_SIZE / size),
                Math.max(1, bitmap.getHeight() * MAX_ICON_SIZE / size), true);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.PNG, 100, bytes);
            return bytes.toByteArray();
        } finally {
            if (scaled != bitmap) {
                scaled.recycle();
            }
        }
    }
}
