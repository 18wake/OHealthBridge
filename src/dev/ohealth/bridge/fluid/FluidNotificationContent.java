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
        for (String key : HyperOsFocusParser.FOCUS_RV_KEYS) {
            Object value = extras.getParcelable(key);
            if (value instanceof RemoteViews && readRemoteViews(context, sbn.getPackageName(),
                    (RemoteViews) value, data)) {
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
        if (readRemoteViews(context, pkg, n.bigContentView, data)
                || readRemoteViews(context, pkg, n.contentView, data)) {
            if (!data.rvTexts.isEmpty()) {
                data.title = data.rvTexts.get(0);
            }
            return data;
        }
        return null;
    }

    private static boolean readRemoteViews(Context context, String pkg, RemoteViews views,
                                           HyperOsFocusParser.FocusData data) {
        if (views == null) {
            return false;
        }
        String rvPkg = views.getPackage();
        if (rvPkg == null || rvPkg.isEmpty()) {
            rvPkg = pkg;
        }
        try {
            Context pkgCtx = context;
            try {
                if (rvPkg != null && !rvPkg.isEmpty()) {
                    pkgCtx = context.createPackageContext(rvPkg, Context.CONTEXT_IGNORE_SECURITY);
                }
            } catch (Throwable ignored) {
            }
            readViews(views.apply(pkgCtx, new FrameLayout(pkgCtx)), data, 0);
            return data.hasText() || data.hasProgress() || data.mainIconPng != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void readViews(View view, HyperOsFocusParser.FocusData data, int depth) {
        if (view.getVisibility() != View.VISIBLE || depth > 16 || data.rvTexts.size() >= MAX_TEXTS) {
            return;
        }
        if (view instanceof TextView) {
            String text = AmapFluidBridge.clean(((TextView) view).getText());
            if (!text.isEmpty() && !data.rvTexts.contains(text)) {
                data.rvTexts.add(text);
            }
        } else if (view instanceof ProgressBar && !data.hasProgress()) {
            ProgressBar progress = (ProgressBar) view;
            if (!progress.isIndeterminate() && progress.getMax() > 0) {
                data.progress = 100 * progress.getProgress() / progress.getMax();
            }
        } else if (view instanceof ImageView && data.mainIconPng == null) {
            Drawable image = ((ImageView) view).getDrawable();
            if (image instanceof BitmapDrawable && image.getIntrinsicWidth() >= 32) {
                data.mainIconPng = bitmapToPng(((BitmapDrawable) image).getBitmap());
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                readViews(group.getChildAt(i), data, depth + 1);
            }
        }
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
